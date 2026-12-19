# تقرير مراجعة — نسخة 0.4.0

كل ملاحظات المراجعة الأمنية اتنفذت. تحت كل واحدة: مكانها وإزاي اتأكدنا منها.

## الإصلاحات

| # | الملاحظة | الإصلاح | التحقق |
|---|---|---|---|
| ١ | تحقق من اسم المضيف في TLS | `WebSocketClient.connect()`: بعد المصافحة بيتأكد من الشهادة بـ`HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session)`، ولو فشلت بيقفل السوكت ويرمي استثناء | شهادة موقّعة ذاتيًا على 127.0.0.1 → `SSLHandshakeException: PKIX path building failed` (مرفوضة) |
| ٢ | سقف لحجم الرسالة المجمّعة | `readLoop`: كل إطار أقصى 1 ميجا، ومجموع الأجزاء مقفول بنفس السقف قبل الإضافة، وأي تجاوز بيقفل الاتصال | مراجعة كود + البناء نضيف |
| ٣ | حد لمعدل الطلبات عند الوسيط | `worker.js`: 60 إطار لكل سوكت في 10 ثواني (العدّاد في `serializeAttachment` عشان يعيش مع الـhibernation)، وتجاوزه بيقفل بـ1008. وكمان سقف 256 كيلو للإطار (1009) | مراجعة كود |
| ٤ | توكن للغرفة مشتق من السر | `Box.authToken` = HMAC(secret,"auth")، والاتنين بيبعتوه في `?t=`. الوسيط بيثبّت أول توكن للغرفة ويرفض أي توكن تاني قبل الـupgrade | لا توكن → 403، توكن ملفّق → 403 (اختبار فعلي) |
| ٥ | إلزام الطابع الزمني | `RelayClient.handle`: `ts` مطلوب (`missing ts`)، وأقدم من دقيقتين (`command expired`)، وأكتر من دقيقة في المستقبل (`timestamp in the future`) | اختبار فعلي: `missing ts` و`command expired` اترفضوا |
| ٦ | مهلة كتابة على السوكت | `WebSocketClient.send`: الكتابة على ثريد واحد بمهلة 15 ثانية؛ التجاوز بيقفل السوكت ويرمي `IOException` | مراجعة كود + البناء نضيف |
| ٧ | ملح لكل تثبيت | كود الاقتران بقى `<salt>.<secret>`: الملح 16 بايت عشوائية لكل تثبيت، والمفتاح `PBKDF2(base64(secret), salt, 100000)` | Kotlin وPython بيشتقوا نفس الغرفة ونفس المفتاح من نفس الكود، وبيقراوا رسايل بعض |
| ٨ | منع `ws://` غير المشفّر | البرنامج بيرفض أي عنوان مش `wss://` في `RelayConfig.load` وفي الشاشة، والعميل بيرفض `ws://` إلا بـ`--allow-insecure` للتجارب المحلية | `RESULT: refused (IllegalArgumentException: plain ws:// is refused; use wss://)` + الأداة: exit 3 |
| ٩ | مفتاح الإيقاف بيتكتب من جديد | `BridgeService.onStartCommand`: `Arm.save(true)` بقت مربوطة بـ`ACTION_START` بس (طلب المستخدم). إعادة تشغيل من النظام و`armed=false` → الخدمة بتقفل نفسها | مراجعة كود |
| ١٠ | شيل `.pyc` من الشجرة | `__pycache__` اتشال، و`.gitignore` فيه `__pycache__/` و`*.pyc` | `ls client selftest` نضيف |

## نتائج التحقق (مخرجات فعلية)

```
=== بناء وتفحص ===
gradle clean assembleDebug   → BUILD SUCCESSFUL (JDK 17.0.21، Gradle 8.7، AGP 8.5.2، Kotlin 1.9.24، compileSdk 34)
gradle lintDebug (abortOnError=true) → 0 أخطاء، تحذير تجميلي واحد (overdraw)
تحذيرات Kotlin → ولا واحد

=== تشفير ===
AES-256 block (FIPS-197) → مطابق
GCM tc13 / tc14 (NIST)   → مطابق بايت ببايت
tamperRejected=true  wrongKeyRejected=true

=== تطابق الطرفين ===
kotlin room: aED5wpip4N8ZtaBCScoViA
python room: aED5wpip4N8ZtaBCScoViA
python→kotlin: {"cmd":"screen.dump"}
kotlin→python: {'cmd': 'ping', 'from': 'kotlin'}

=== القناة والطابور ===
جهاز مقفول → الأمر اتحفظ، الأداة exit=2
الجهاز اتصل → استلم الأمر المستني ورد
الأداة --wait → طبعت الرد، exit=0
أمر والتليفون متصل → رد فوري، exit=0
أمر غلط → unknown command، exit=1

=== الرفض ===
1) لا توكن        → 403 OK
2) توكن ملفّق     → 403 OK
3) بدون ts        → missing ts OK
4) أمر قديم       → command expired OK
FAILURES: 0

=== TLS ===
wss بشهادة موقّعة ذاتيًا → SSLHandshakeException: PKIX path building failed
ws:// بدون العلم        → IllegalArgumentException: plain ws:// is refused
```

## اللي **مااتحققش** منه (محتاج جهاز)

1. الاتصال الحقيقي بـCloudflare (`wss://…workers.dev`) من التليفون.
2. حالة الشهادة الصحيحة مع اسم مضيف غلط: الكود بيفحص الاسم، لكن إثباته محتاج شهادة
   من CA حقيقي، فاتغطّى بمراجعة الكود + إثبات رفض الشهادة غير الموثوقة.
3. الدوسة الطويلة على الهوم على أوبو/ColorOS.
4. خدمة الوصول جوّه واتساب وتليجرام والرسايل على أندرويد 13.
5. إعادة الاتصال بعد تغيير الشبكة، والإشعار الدايم مع توفير الطاقة.

## اللي لسه ناقص

النشر بس. `docs/DEPLOY.md` فيه الخطوات واللوج المتوقع، ومتنفذتش لحد موافقة صاحب
الحساب.

---

# نسخة 0.5.0 — الدايرة العايمة والبلاطة والصوت

## اللي اتضاف

| # | الحاجة | الملف | ملاحظة |
|---|---|---|---|
| ١ | دايرة عايمة فوق أي برنامج | `overlay/OverlayService.kt` + `res/layout/overlay_bubble.xml` | `TYPE_APPLICATION_OVERLAY`، تتسحب بالصبع، دوسة واحدة تفتح الشريحة |
| ٢ | شريحة: ميك + كتابة + إرسال | `res/layout/overlay_panel.xml` | `SpeechRecognizer` بـ`ar-EG`، والنص بيتبعت كـ`chat` على نفس القناة المشفّرة |
| ٣ | بلاطة في الإعدادات السريعة | `overlay/AssistTileService.kt` | `TileService`، دوسة واحدة تفتح نفس الشريحة |
| ٤ | أوامر نصية جديدة | `command/CommandRouter.kt` | `ui.tap`, `ui.type`, `ui.open`, `ui.back`, `ui.home`, `screen.text`, `notif.list` |
| ٥ | رسالة صوتية من الطرف التاني | `voice/AudioPlayer.kt` + `say.audio` | الملف بييجي أجزاء base64، بيتجمّع في ملف مؤقت، بيتشغّل مرة وبيتمسح؛ `AudioFocus` بيخفّض أي صوت تاني مؤقتًا |
| ٦ | رد صوتي محلي (اختياري) | `voice/Speaker.kt` | `TextToSpeech` عربي، **مقفول افتراضيًا**، المفتاح في الشريحة وبيتحفظ |
| ٧ | أمر `say` | `CommandRouter` | بيعرض الرد في الشريحة، وبينطقه بس لو مفتاح المستخدم مفتوح أو `speak:true` |
| ٨ | خطوة ٥ في شاشة التهيئة | `ui/MainActivity.kt` + `activity_main.xml` | إذن «الرسم فوق التطبيقات» + زرار تشغيل/إخفاء الدايرة، وحالة كل خطوة بتتعلّم |

## التحقق

```
gradle assembleRelease        → BUILD SUCCESSFUL
gradle lint                   → 0 أخطاء (15 تحذير تجميلي، مفيش خطأ)
aapt2 dump badging            → com.instinct.middleman versionCode 9 versionName 0.5.0، targetSdk 33
apksigner verify              → v1 + v2 + v3 صحيحة، نفس الشهادة 19fd550b…
```

## اللي مااتحققش منه (محتاج جهاز)

- إن الدايرة بتظهر فعلًا فوق شاشة برنامج تاني على ColorOS، وإن السحب مش بيتلخبط مع الدوسة.
- إن `SpeechRecognizer` بيرجّع نص عربي مصري مفهوم (الجهاز لازم يكون فيه خدمة تحويل كلام، و`queries` في المانيفست بتخلي النظام يلاقيها).
- إن `say.audio` بيشتغل مع opus/ogg بالتحديد، وإن `AudioFocus` بيخفّض الموسيقى على أندرويد ١٣.
- البلاطة: لازم تظهر في شريط الإعدادات السريع بعد ما تتضاف يدويًا من زرار التعديل.

---

# نسخة 0.6.0 — القناة تقوم لوحدها

## اللي اتضاف

| # | الحاجة | الملف | التفاصيل |
|---|---|---|---|
| ١ | رجوع بعد إعادة التشغيل وبعد التحديث | `core/BootReceiver.kt` | `BOOT_COMPLETED` + `QUICKBOOT_POWERON` + `MY_PACKAGE_REPLACED` → `BridgeService.resume()`، **بس لو المستخدم سايب القناة مسلّحة** (`Arm.load`)؛ الإيقاف الفوري بيفضل غالب |
| ٢ | الدايرة العايمة ترجع كمان | `overlay/OverlayService.kt` | بيتحفظ اختيار المستخدم (`wanted`)، والبوت بيشغّلها لو الإذن موجود |
| ٣ | إعادة محاولة أسّية | `relay/RelayClient.kt` | ٢ث → ×٢ لحد ١٨٠ث، مع jitter ±٢٠٪، وترجع ٢ث أول ما تتصل |
| ٤ | نبضة كل ٣ دقايق | `relay/RelayClient.kt` + `relay/WebSocketClient.kt` | إطار `PING` قياسي (مش أمر للطرف التاني) عشان الشبكة والوسيط ميقفلوش السوكت وهو ساكت |
| ٥ | wake lock خفيف | `bridge/BridgeService.kt` | `PARTIAL_WAKE_LOCK` بيتاخد مع تشغيل القناة وبيتساب أول ما تتوقف أو الخدمة تتقفل |
| ٦ | استثناء البطارية | `ui/MainActivity.kt` + `activity_main.xml` | خطوة ٦ في الشاشة: زرار `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`، وحالتها بتتعلّم من `isIgnoringBatteryOptimizations` |
| ٧ | تحذير في الشاشة | `activity_main.xml` (`warnText`) | شريط أحمر بيظهر لما تكون القناة مسلّحة والخدمة مش شغالة، والدوس عليه بيشغّلها |

## التحقق

```
gradle assembleRelease   → BUILD SUCCESSFUL
gradle lint              → 0 أخطاء (18 تحذير تجميلي)
aapt2 dump badging       → versionCode 10، versionName 0.6.0
apksigner verify         → v1 + v2 + v3، نفس الشهادة 19fd550b…
```

## اللي مااتحققش منه (محتاج جهاز)

- إن ColorOS بتسمح للـ`BOOT_COMPLETED` تشغّل الخدمة فعلًا (بعض إصدارات Oppo بتأجلها لحد ما المستخدم يفتح البرنامج مرة).
- إن استثناء البطارية بيمنع قطع السوكت في وضع Doze على أندرويد ١٣.
- استهلاك البطارية الحقيقي مع الـwake lock على مدار يوم.

---

# نسخة 0.7.0 — كود الاقتران

## اللي اتضاف

| # | الحاجة | الملف | التفاصيل |
|---|---|---|---|
| ١ | زرار «تدوير كود الاقتران» | `ui/MainActivity.kt` + `bridge/Pairing.kt` | ملح جديد + سر جديد (٣٢ بايت عشوائية)، فبيتغير المفتاح وغرفة الوسيط مع بعض؛ أي عميل قديم مش هيقدر يقرا ولا يبعت. القناة بتتقفل وتفتح من جديد بالمفتاح الجديد (`BridgeService.restart`) |
| ٢ | اقتراح التدوير بعد أول اقتران | `bridge/Pairing.markUsed` + `RelayClient.onFirstContact` | أول إطار بيتفك بالمفتاح = حد دخل فعلًا، فبيتحفظ `used` والشاشة بتعرض «حد دخل بكودك — الأفضل تدوّره دلوقتي» |
| ٣ | تحذير جانب الكود | `strings.xml` | «الكود ده مفتاح جهازك — ابعته مرة واحدة بس، ولو حد شافه غيره فورًا» |
| ٤ | QR محلي | `qr/QrCode.java` + `qr/QrBitmap.kt` | مُرمِّز QR مكتوب بالإيد (byte mode، ECC M، نسخة ٥) — مفيش مكتبة ولا إنترنت؛ الكود بيترسم على الجهاز |
| ٥ | شيل «مشاركة الكود» | `activity_main.xml` | الزرار اللي كان بيبعت الكود على واتساب/غيره اتشال: الكود ميتنقلش في شات |
| ٦ | مؤشر حالة كبير | `activity_main.xml` + `MainActivity` | دايرة ٢٢dp فوق: أخضر متصل، أصفر بيحاول، أحمر واقف، وجنبها كلمة الحالة |
| ٧ | وقت آخر اتصال وآخر أمر | `core/State.kt` | `lastConnectedAt` بيتكتب في `RelayClient.onOpen`، و`lastCommandAt` في `CommandRouter.dispatch`، والاتنين بيتعرضوا بالساعة والدقيقة والثانية |
| ٨ | تحديث لحظي | `MainActivity` | `State.changed()` بيرسم فورًا مع كل تغيير، وفيه ticker كل ثانية بيحدّث الأوقات والشاشة مفتوحة |
| ٩ | زرار «إعادة الاتصال الآن» | `MainActivity` + `BridgeService.restart` | بيقفل السوكت ويفتح واحد جديد فورًا |

## التحقق

```
gradle assembleRelease   → BUILD SUCCESSFUL
gradle lint              → 0 أخطاء
aapt2 dump badging       → versionCode 11، versionName 0.7.0
apksigner verify         → v1 + v2 + v3، نفس الشهادة
```

QR: المُرمِّز اتفحص بمُفكِّك zxing مستقل (في هارنس خارجي، مش جزء من التطبيق): ٣ نصوص
(٥٢ و٥٠ و٦٦ حرف) كلها رجعت للنص الأصلي بالحرف. الـ٦٦ حرف هو طول كود الاقتران الحقيقي.

## اللي مااتحققش منه (محتاج جهاز)

- قراءة الـQR بكاميرا تليفون تاني (الفك بالبرنامج أثبت إن الشبكة صحيحة، بس مش إن الكاميرا هتقراها من شاشة Oppo).
- إن العميل القديم فعلًا بيترفض بعد التدوير (منطقيًا: غرفة جديدة + مفتاح جديد، بس محتاج تجربة حقيقية).

---

# نسخة 0.9.0 — إصلاحات الشاشة والإذن + صحّي الشاشة

| # | الحاجة | الملف | التفاصيل |
|---|---|---|---|
| ١ | المؤشر بيتحدّث | `ui/MainActivity.kt` | `refresh` بقى `handler.post { render() }`، و`render()` نفسه بيعيد توجيه نفسه للـmain لو اتندى من ثريد تاني، والـticker بيحدّث المؤشر والأوقات |
| ٢ | ألوان صريحة | `styles.xml` + `overlay_panel.xml` + `activity_main.xml` | `textColor`/`textColorHint` على كل نص فوق خلفية مخصصة، و`editTextColor`/`textColorHint`/`alertDialogTheme` في الثيم. النِسب: 15.3:1 للنص الأساسي، 6.3:1 للـhint |
| ٣ | إذن Shizuku | `shizuku/ShizukuClient.kt` | `addBinderReceivedListenerSticky` في `Application`، انتظار الـbinder لحد ثانيتين، `lastError` بدل بلع الاستثناء، متابعة `checkSelfPermission` ١٠ ثواني، وحالة `LIMITED_ADB` لما Shizuku يرفض يمنح الإذن |
| ٤ | صحّي الشاشة عند الطلب | `wake/WakeScreen.kt` + `lock/UnlockActivity.kt` | إشعار بـfull-screen intent بيوقّظ الشاشة، وبعده `requestDismissKeyguard`. القفل برقم/بصمة بيرجّع رسالة واضحة إنه مش ممكن |
| ٥ | مدة إطفاء أطول وقت الشغل | `wake/WorkTimeout.kt` | `screen.timeout` بيطوّل `SCREEN_OFF_TIMEOUT` بمقدار محدود، وبيرجّع القيمة الأصلية بالمنبّه أو عند الإيقاف. الشاشة مش بتفضل صاحية |
| ٦ | فك القفل | `lock/Keyguard.kt` | `screen.unlock` + رسائل: «الشاشة مش مقفولة»، «القفل برقم أو بصمة…»، «اتفتح»، «أندرويد رفض» |

## التحقق
```
gradle assembleRelease + lint → BUILD SUCCESSFUL، 0 أخطاء
aapt2 dump badging            → versionCode 14، versionName 0.9.0
```

## مااتحققش منه (محتاج جهاز)
- إن الإشعار بالـfull-screen intent بيوقّظ الشاشة فعلًا على ColorOS (محتاج إذن الإشعارات + عدم تحسين البطارية).
- إن `requestDismissKeyguard` بيفك قفل السحب.

---

# نسخة 0.9.0 — نكهة «تك تك» (هواوي Mate 10 Lite / EMUI 8)

| # | الحاجة | التفاصيل |
|---|---|---|
| ١ | هوية منفصلة | flavour `tiktik`: `applicationId com.instinct.middleman.tiktik`، اسم «إنستنكت مساعد — تك تك». تثبيت منفصل = إعدادات وكود اقتران وغرفة وسيط خاصة، مش بتلمس نسخة هاني |
| ٢ | اسم الجهاز | `device_name` لكل نكهة، وبيتبعت في إطار `hello` مع `role: device` عشان النسختين يتفرّقوا |
| ٣ | أندرويد ٨ | minSdk 26 أصلًا؛ `lint` (اللي بيبلّغ عن أي API أعلى من minSdk) **صفر أخطاء**، و`setShowWhenLocked` محمي بـ`SDK>=27`، و`startForeground(type)` محمي بـ`SDK>=34` |
| ٤ | البقاء على EMUI | `KeepAliveReceiver`: منبّه غير دقيق كل ~١٥ دقيقة بيعيد تشغيل الخدمة لو وقعت والبرنامج مسلّح، **وبيعيد جدولة نفسه** في كل مرة. بيتلغي مع كل مسار إيقاف للمستخدم (كلها بتمر على `BridgeService.stop()`) ومع الريسيفر نفسه لما يلاقي البرنامج متوقف — **مش** في `onDestroy`، لأن وقفة الروم هي الحالة اللي المنبّه موجود عشانها. على أندرويد ١٢+ الريسيفر مش يقدر يشغّل خدمة أمامية من الخلفية، فالمنبّه بيفيد على API 26 (هواوي) بس |
| ٥ | شاشة إعداد هواوي | مربع بيظهر لو `MANUFACTURER/BRAND` فيها huawei/honor: «إدارة التشغيل» + «إعدادات البرنامج» + شرح التشغيل التلقائي |
| ٦ | ملاحظة تسطيب | `docs/TIKTIK-EMUI8.md` — خطوات عربي كاملة للتسطيب والتهيئة وحل المشاكل |

## التحقق
```
assembleHanyRelease + assembleTiktikRelease → BUILD SUCCESSFUL
aapt2 dump badging (tiktik) → com.instinct.middleman.tiktik، label «إنستنكت مساعد — تك تك»، sdkVersion 26، targetSdk 33
lint → 0 أخطاء
```

## مااتحققش منه
- إن الخدمة تفضل شغالة على EMUI 8 بعد قفل الشاشة (المنبّه بيحاول، بس الجهاز لازم يجرّب).
- إن أزرار «إدارة التشغيل» بتفتح شاشة هواوي على EMUI 8 تحديدًا (فيها fallback لإعدادات البرنامج).


## الأذونات: كل واحد ليه إيه وفين محكوم
| الإذن | ليه | بيتفتح إمتى |
|---|---|---|
| `INTERNET` | القناة المشفّرة للوسيط | دايمًا (محتاجه أساسي) |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_SPECIAL_USE` | خدمة القناة بإشعار دائم | لما المستخدم يشغّل القناة |
| `POST_NOTIFICATIONS` | إشعار الخدمة + إشعار «صحّي الشاشة» | طلب مرة واحدة عند أول فتح |
| `SYSTEM_ALERT_WINDOW` | الدايرة العايمة | خطوة ٥ في الشاشة، والخدمة بتقفل نفسها لو الإذن مش موجود |
| `RECORD_AUDIO` | ميك الشريحة | طلب مرة واحدة، والميك بيقول «محتاج إذن» لو مرفوض |
| `WAKE_LOCK` | `PARTIAL_WAKE_LOCK` عشان السوكت يفضل حي | **بس** وهو شغال بقناة فعلية: بيتاخد بعد التأكد إن فيه عنوان وسيط، وبيتساب في `cleanup()` اللي بتتنادى من `onDestroy` ومن `ACTION_STOP` |
| `RECEIVE_BOOT_COMPLETED` | رجوع القناة بعد الريستارت/التحديث | `BootReceiver` بيفحص `Arm.load` الأول؛ لو البرنامج متوقف مبيعملش حاجة |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | استثناء البطارية | زرار خطوة ٦ بس |
| `WRITE_SETTINGS` | تطويل مدة إطفاء الشاشة وقت الشغل | كل استخدام ورا `Settings.System.canWrite`، وبيترجّع القيمة الأصلية |
| `moe.shizuku.manager.permission.API_V23` | الشاشة التانية | إذن منفصل من Shizuku نفسه |


## تحديث التحقق (البناء اللي بيتسلّم)
```
assembleHanyRelease + assembleTiktikRelease + lint → BUILD SUCCESSFUL
lint                                                → 0 أخطاء
aapt2 dump badging (tiktik)                         → com.instinct.middleman.tiktik،
                                                      label «إنستنكت مساعد — تك تك»،
                                                      sdkVersion 26، targetSdk 33
apksigner verify                                    → v1 + v2 + v3، الشهادة 19fd550b…
sha256sum -c على ملف البصمة المنشور                → OK
```
الكوميت والبصمة بيتكتبوا في تقرير التسليم نفسه، لأن أي ملف توثيق بيتحط هنا بيبقى جوه
كوميت جديد — فكتابة الهاش هنا كانت هتخلّيه يشاور على كوميت أقدم من اللي اتبنى منه الـAPK.

## ملاحظة معروفة (مش في البناء ده)
`cleanup()` بتنادي `SecondaryDisplay.close` على الـmain thread جوه `onDestroy`، ودي بتمر على
`ShizukuClient.bind` اللي ممكن يستنى لحد ٨ ثواني لو Shizuku متسطّب وجاهز بس مش مربوط في
البروسيس. مستحيل على هواوي (مفيش Shizuku)، وممكن يأثر على تليفون هاني لو الشاشة التانية
مفتوحة وقت الإيقاف — يتصلح في نسخة جاية بنقل التنضيف لثريد.
