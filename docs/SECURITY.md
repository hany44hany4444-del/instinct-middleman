# Security notes

## Guarantees the code enforces

1. **End to end, not transport level.** Every frame is AES-256-GCM encrypted
   before it reaches the relay. The relay sees a room id, a token and a base64
   blob; it cannot read, forge or replay a message (the nonce is random per frame
   and the room id is bound in as AAD).
2. **The room id and the token are derived, not shared.** `room` and `token` are
   separate HMAC outputs of the secret. The relay pins the first token it sees for
   a room and refuses any other, so knowing a room id is not enough to take the
   other side.
3. **TLS is mandatory and the host name is verified.** `ws://` is refused in the
   app and in the CLI, and after the handshake the peer certificate is checked
   against the host with `HttpsURLConnection.getDefaultHostnameVerifier()`,
   because a plain `SSLSocket` does not do that on its own.
4. **Per-install salt.** The key is `PBKDF2(secret, salt)` with a random 16-byte
   salt generated on the phone, so two installs never derive the same key.
5. **No listening port.** The phone opens one outbound WSS connection. Nothing on
   the device accepts inbound connections, so there is no port to scan.
6. **Bounded input.** Frames are capped at 1 MB when read and when reassembled
   from fragments, writes have a 15-second deadline, the relay caps frames at
   256 KB and rate-limits a socket to 60 frames per 10 seconds.
4. **The kill switch is real.** One tap on the persistent notification sets the
   armed flag to false and it stays false: it is persisted, and a service restart
   by the system is refused while it is off. The socket closes, the accessibility
   service unbinds and the notification listener unbinds.
5. **Password fields are redacted.** `AccessibilityNodeInfo.isPassword` nodes are
   returned as bullets; their text is never serialized.
6. **No other network traffic.** The only socket in the app is the relay
   connection. No HTTP client, no analytics, no crash reporter, no third-party
   SDK.
7. **Nothing is stored.** Notifications live in an in-memory ring buffer of 300
   entries. Only the pairing code, the relay URL and the armed flag are persisted,
   all in app-private preferences.
8. **Settings are off limits.** `com.android.settings` is blocked in `Policy`.
9. **Stale commands are refused.** A command without a timestamp, older than two
   minutes, or more than a minute in the future is rejected before it is executed.

## What the relay can still do

- Drop or delay messages, and observe their size and timing.
- Close the connection, which the phone retries with backoff.
- See which room ids are active.

It cannot read or modify content, cannot compute a token, and cannot impersonate
either side without the secret.

## Limits worth knowing

- The pairing code is a bearer secret: whoever has it and the relay address can
  command the phone. Rotating it is `Pairing.rotate` plus updating the client.
- The relay's token pinning is first-come: whoever connects to an unused room
  first sets the token for it. Room ids come from the secret, so this only matters
  for a room nobody has used yet, and a wrong pin is visible as a 403 to the
  rightful owner.
- An accessibility service cannot read `FLAG_SECURE` surfaces (banking apps, some
  password managers) and cannot read system dialogs.
- There is no per-command confirmation prompt by design: the user's confirmation
  is the persistent notification plus the kill switch. A confirm-before-send
  policy would be a product decision in `CommandRouter`, not a channel fix.
- PBKDF2 with 100,000 iterations runs once per connection, on the phone. It is
  cheap enough to keep, expensive enough to slow a guess against the secret.
