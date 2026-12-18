import com.instinct.middleman.crypto.Box
import com.instinct.middleman.relay.WebSocketClient
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

fun main() {
    val salt = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16) { 7 })
    val secretBytes = "test-secret-123".toByteArray(Charsets.UTF_8)
    val secret = salt + "." + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(secretBytes)
    val key = Box.deriveKey(secret)
    val room = Box.roomId(secret)
    val plain = "{\"cmd\":\"ping\"}"
    val sealed = Box.seal(key, plain, room)
    val opened = Box.open(key, sealed, room)
    check(opened == plain) { "crypto round trip failed" }
    val tampered = sealed.dropLast(3) + (if (sealed.last() == 'A') "B" else "A")
    val tamperRejected = runCatching { Box.open(key, tampered, room) }.isFailure
    check(tamperRejected) { "tampered frame was accepted" }
    val wrongKeyRejected = runCatching { Box.open(Box.deriveKey("other-secret"), sealed, room) }.isFailure
    check(wrongKeyRejected) { "wrong key accepted" }
    val roomStable = Box.roomId(secret) == room
    check(roomStable)
    println("crypto ok: roundtrip=$opened room=$room tamperRejected=$tamperRejected wrongKeyRejected=$wrongKeyRejected")

    val latch = CountDownLatch(1)
    var received = ""
    val ws = WebSocketClient("ws://127.0.0.1:8765/device/$room", object : WebSocketClient.Listener {
        override fun onOpen() = println("ws open")
        override fun onText(text: String) {
            received = text
            latch.countDown()
        }
        override fun onClosed(code: Int, reason: String) = println("ws closed $code $reason")
        override fun onError(error: Throwable) = println("ws error ${error.message}")
    }, allowInsecure = true)
    ws.connect()
    ws.send(sealed)
    check(latch.await(10, TimeUnit.SECONDS)) { "no echo within 10s" }
    check(received == sealed) { "echo mismatch: $received" }
    ws.close()
    println("websocket ok: echoed ${received.length} chars")
    println("ALL OK")
}
