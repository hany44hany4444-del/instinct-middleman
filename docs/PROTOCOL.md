# Relay protocol v2

The phone connects outbound to a relay and holds one WebSocket. Nothing on the
phone listens on a port.

```
phone   ->  wss://<relay>/device/<room>?t=<token>
brain   ->  wss://<relay>/agent/<room>?t=<token>
```

The relay pairs the two sockets in the same room and forwards opaque text
frames. It has no key and no plaintext. It pins the first token it sees for a
room and refuses any later connection with a different one.

## Keys

The pairing code is `<salt>.<secret>`, both base64url without padding. The salt
is 16 random bytes generated per install; the secret is 32 random bytes.

```
key   = PBKDF2-SHA256(base64url(secret), salt, 100000 iterations, 32 bytes)
room  = base64url( HMAC-SHA256(secret, "room")[0..16] )
token = base64url( HMAC-SHA256(secret, "auth")[0..16] )
frame = base64url( nonce[12] || AES-256-GCM(plaintext) ),  AAD = room
```

A per-install salt means two installs never share a derived key even if someone
reuses a secret. The room id is derived, so the relay holds nothing an outsider
could guess, and the token is a second, separately derived value that the relay
can only compare, never compute.

## Framing

Every WebSocket text frame carries one base64 frame, nothing else. Plaintext is a
JSON object:

```json
{"id":"7","ts":1797595286746,"cmd":"screen.dump","args":{}}
{"id":"7","ok":true,"result":{...}}
{"id":"7","ok":false,"error":"screen-reading service is off"}
```

`id` is chosen by the caller and echoed in the answer, so a caller that was away
can match a held answer to the request it sent. `ts` is required: the send time
in milliseconds. The phone answers `missing ts` when it is absent, refuses a
command older than 120 seconds (`command expired`), and refuses a timestamp more
than 60 seconds in the future. A tap queued while the phone was offline could
otherwise hit a screen that has since changed.

## Store and forward

The agent side is a command-line tool, not a daemon: it connects, sends one
command, waits, disconnects. So the relay holds frames for a peer that is not
connected and hands them over on its next connect:

- direction: whichever side is missing (phone offline, or CLI already gone)
- limit: 50 frames per direction, one hour of age
- order: oldest first, dropped from the front when the limit is hit
- the relay stores ciphertext only; it cannot read or forge a held frame

A run of the CLI drains held frames first, prints them, and then sends its own
command.

## Relay limits

- 50 held frames per direction, one hour of age, oldest dropped first
- 256 KB per frame, larger frames close the socket (1009)
- 60 frames per socket per 10 seconds, beyond that the socket closes (1008)
- a missing or wrong token answers 403 before the upgrade

## Handshake

The first plaintext message from each side:

```json
{"cmd":"hello","role":"device","v":2}
```

A frame that does not decrypt is dropped. After 5 undecryptable frames the phone
closes the connection and retries with backoff (2s doubling to 60s).

### The `hello` frame

The device opens the channel with:

```json
{"cmd": "hello", "role": "device", "v": <protocol version>, "name": "<device name>"}
```

`name` is the flavour's own name ("تليفون هاني" / "تليفون تك تك"), so two installs
of the same app are told apart even though each has its own room anyway.

## Commands

| cmd | args | result |
|---|---|---|
| `ping` | – | `{pong: ms}` |
| `screen.dump` | `maxDepth`, `maxNodes` | node tree; `ref` per node, password fields redacted |
| `screen.current` | – | `{package, width, height}` |
| `screen.tap` | `x`, `y`, `durationMs` | `{done}` |
| `screen.longPress` | `x`, `y` | `{done}` |
| `screen.swipe` | `x1`,`y1`,`x2`,`y2`,`durationMs` | `{done}` |
| `screen.click` | `ref` | `{done}` (climbs to a clickable parent, else taps the center) |
| `screen.setText` | `ref`, `text` | `{done}` |
| `screen.scroll` | `ref?`, `forward` | `{done}` |
| `screen.wait` | `ms` (<= 10000) | `{waited}` |
| `system.global` | `action`: back/home/recents/notifications/quick_settings | `{done}` |
| `app.open` | `package` | `{opened}` |
| `app.list` | `query?` | `{apps:[{label,package}],count}` |
| `notify.list` | `sinceMs`, `limit` | `{notifications:[...]}` |
| `notify.dismiss` | `key` | `{done}` |
| `dial` | `number` | `{dialed}` — opens the dialer, does not place the call |
| `sms.compose` | `to`, `text` | `{composed}` — opens the message, does not send |
| `stop` | – | `{stopping:true}` — turns the kill switch on |
| `ui.tap` | `text` or `x`,`y`,`durationMs` | `{done}` — taps a control by its visible label, else by point |
| `ui.type` | `text`, `ref?` | `{done}` — types into the focused field, or into `ref` |
| `ui.open` | `app` | `{opened}` — opens an app by label or package |
| `ui.back` | – | `{done}` |
| `ui.home` | – | `{done}` |
| `screen.text` | – | `{text}` — every visible label and field, one string |
| `notif.list` | `sinceMs`, `limit` | alias of `notify.list` |
| `say` | `text`, `speak?` | `{said}` — shows the reply in the floating panel; speaks it only if the user's voice switch is on or `speak` is true (local TTS, off by default) |
| `say.audio` | `id`, `index`, `total`, `data` (base64) | `{ok, received, of}` per chunk; the last one answers `{ok, played, ms, bytes}` after playback |
| `say.audio.cancel` | `id` | `{ok}` — drops a half-sent clip |
| `shizuku.status` | – | `{ready, state, uid, version, note}` |
| `display.secondary.open` | `app`, `width?`, `height?`, `dpi?` | `{displayId, app}` — a second screen via Shizuku |
| `display.hidden` | same | alias of `display.secondary.open` |
| `display.secondary.list` | – | `{displays:[id]}` |
| `display.secondary.close` | – | `{done}` |
| `display.secondary.shot` | `displayId` | `{shot, total, index, data}` — first PNG chunk |
| `display.secondary.chunk` | `shot`, `index`, `total?` | `{index, data}` |

### Voice clips

`say.audio` sends a file in pieces so it fits in a frame: pick an `id`, send
`index` 0..`total`-1 with 16 KB of raw bytes per chunk (base64 in `data`), fresh
`id`/`ts` per command. The phone appends the pieces to a temp file, plays it once
on the speaker when the last piece lands, ducks other audio for the duration, and
deletes the file. Limit is 8 MB per clip. Nothing is kept: there is no history of
what was played.

`client/instinct_phone.py --audio note.ogg` does the chunking for you.

Node references (`n12`) are valid until the next `screen.dump`.

## Events

`{"cmd":"subscribe"}` turns on push for that connection:

```json
{"event":"notification","data":{"key":"...","package":"...","title":"...","text":"...","time":1700000000000,"ongoing":false}}
```

## Deliberately absent

No screenshot, screen-record, audio, clipboard, file, location or contact
command exists. Not disabled by a flag: there is no handler.


---

# نسخة 0.8.0 — Shizuku والشاشة التانية

## اللي اتضاف

| # | الحاجة | الملف | التفاصيل |
|---|---|---|---|
| ١ | دمج Shizuku | `libs/*.aar` + `ShizukuProvider` | مكتبة رسمية 13.1.5 (MIT)، محفوظة جوه الريبو مع sha256 في `docs/SHIZUKU.md` |
| ٢ | تنفيذ بصلاحية shell | `shizuku/ShellService.kt` + `IShellService.aidl` | ٣ دوال بس: تنفيذ أمر كنص، تنفيذ أمر كبايتات، وإنهاء؛ الأوامر نفسها مكتوبة في الكود |
| ٣ | عميل Shizuku | `shizuku/ShizukuClient.kt` | حالة واضحة: مش متسطّب / مش شغال / محتاج إذن / مرفوض / قديم / جاهز، وكل حالة ليها رسالة عربي |
| ٤ | شاشة تانية | `shizuku/SecondaryDisplay.kt` | `overlay_display_devices` + `am start --display` + `screencap -d`؛ **مش مخفية** ومسماة «شاشة تانية» في كل مكان |
| ٥ | أوامر جديدة | `CommandRouter` | `shizuku.status`, `display.secondary.open/list/close/shot/chunk` + `display.hidden` كاسم مستعار |
| ٦ | خطوة ٧ في الشاشة | `MainActivity` + `activity_main.xml` | حالة Shizuku + زرار طلب الإذن + زرار فتح Shizuku |
| ٧ | الإيقاف الفوري بيقفل كل حاجة | `BridgeService.shutdown` | بيقفل الشاشة التانية وبيفصل عن Shizuku وينادي `destroy` |

## التحقق

```
gradle assembleRelease   → BUILD SUCCESSFUL
gradle lint              → 0 أخطاء
aapt2 dump badging       → versionCode 12، versionName 0.8.0، إذن moe.shizuku.manager.permission.API_V23 موجود
xmltree                  → rikka.shizuku.ShizukuProvider متسجّل في المانيفست النهائي
apksigner verify         → v1 + v2 + v3، نفس الشهادة
```

## اللي مااتحققش منه (محتاج جهاز)
- إن Shizuku بيدي الإذن فعلًا وإن `bindUserService` بيشتغل على أندرويد ١٣ أوبو.
- إن `overlay_display_devices` مسموح على ColorOS، وإن التطبيقات بتفتح على الشاشة التانية.
- إن `screencap -d` بيرجّع صورة للشاشة المحاكاة على الجهاز ده.

## Keep-alive on strict ROMs

On ROMs that stop a foreground service when the screen locks (EMUI 8 among them)
the device schedules an inexact repeating alarm about every fifteen minutes that
restarts the channel if — and only if — the app is still armed. Inexact alarms are
deferred in Doze, so the interval is roughly fifteen minutes and never a promise.
The alarm is cancelled by every user stop path — the kill switch (`stop`), the
notification action, the in-app stop button and `BridgeService.stop()` — and by the
alarm itself when it finds the app disarmed. It is **not** cancelled when the
service is destroyed: a stop performed by the ROM is the exact case the alarm
exists for. From Android 12 a background receiver may not start a foreground
service at all, so the alarm only helps on older releases.
