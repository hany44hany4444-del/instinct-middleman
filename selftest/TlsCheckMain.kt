import com.instinct.middleman.relay.WebSocketClient

/**
 * Proves the client refuses a TLS peer it cannot trust: a self-signed certificate
 * on 127.0.0.1 must not be accepted, and plain ws:// must be refused outright.
 */
fun main(args: Array<String>) {
    val url = args[0]
    val allowInsecure = args.size > 1 && args[1] == "insecure"

    val listener = object : WebSocketClient.Listener {
        override fun onOpen() = println("OPENED (this would be a failure)")
        override fun onText(text: String) = println("text: $text")
        override fun onClosed(code: Int, reason: String) = println("closed $code")
        override fun onError(error: Throwable) = println("error: ${error.message}")
    }

    try {
        WebSocketClient(url, listener, allowInsecure).connect()
        println("RESULT: connected")
    } catch (t: Throwable) {
        println("RESULT: refused (${t.javaClass.simpleName}: ${t.message})")
    }
}
