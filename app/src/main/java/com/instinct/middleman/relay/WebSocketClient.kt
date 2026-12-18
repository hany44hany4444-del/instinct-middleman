package com.instinct.middleman.relay

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Minimal RFC 6455 client: one text stream, ping/pong, close, fragmentation.
 * No dependencies, no extensions, no compression.
 *
 * TLS is mandatory (wss://) and the host name is verified against the peer
 * certificate after the handshake, because a plain SSLSocket does not do that on
 * its own. Writes run on one thread with a deadline, so a stalled socket cannot
 * block the caller for ever.
 */
class WebSocketClient(
    private val url: String,
    private val listener: Listener,
    private val allowInsecure: Boolean = false
) {

    interface Listener {
        fun onOpen()
        fun onText(text: String)
        fun onClosed(code: Int, reason: String)
        fun onError(error: Throwable)
    }

    private val writeLock = Any()
    private val random = SecureRandom()
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ws-writer").also { it.isDaemon = true }
    }

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var output: OutputStream? = null

    @Volatile
    private var closed = false

    private var reader: Thread? = null

    /** Performs TCP + TLS + the HTTP upgrade. Blocks until the server answers 101. */
    fun connect() {
        val uri = URI(url)
        val secure = uri.scheme.equals("wss", ignoreCase = true)
        if (!secure && !allowInsecure) {
            throw IllegalArgumentException("plain ws:// is refused; use wss://")
        }
        val host = uri.host ?: throw IllegalArgumentException("no host in url")
        val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
        val path = buildString {
            append(if (uri.rawPath.isNullOrEmpty()) "/" else uri.rawPath)
            if (!uri.rawQuery.isNullOrEmpty()) append("?").append(uri.rawQuery)
        }

        val raw = Socket()
        raw.tcpNoDelay = true
        raw.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        raw.soTimeout = HANDSHAKE_TIMEOUT_MS

        val sock: Socket
        if (secure) {
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(raw, host, port, true) as SSLSocket
            ssl.startHandshake()
            val session = ssl.session
            if (session == null || !HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session)) {
                runCatching { ssl.close() }
                throw IllegalStateException("certificate does not match host '$host'")
            }
            sock = ssl
        } else {
            sock = raw
        }
        socket = sock

        val keyBytes = ByteArray(16)
        random.nextBytes(keyBytes)
        val key = Base64.getEncoder().encodeToString(keyBytes)

        val request = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(host).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(key).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            append("User-Agent: instinct-middleman/1\r\n")
            append("\r\n")
        }
        val out = sock.getOutputStream()
        out.write(request.toByteArray(Charsets.ISO_8859_1))
        out.flush()

        val input = sock.getInputStream()
        val head = readHttpHead(input)
        val statusLine = head.lineSequence().firstOrNull() ?: ""
        if (!statusLine.contains(" 101")) {
            throw IllegalStateException("handshake rejected: $statusLine")
        }
        val expected = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1")
                .digest((key + WEBSOCKET_GUID).toByteArray(Charsets.ISO_8859_1))
        )
        val accept = head.lineSequence()
            .firstOrNull { it.startsWith("sec-websocket-accept:", ignoreCase = true) }
            ?.substringAfter(":")?.trim()
        if (accept != expected) {
            throw IllegalStateException("bad Sec-WebSocket-Accept")
        }

        sock.soTimeout = 0
        output = out
        closed = false
        listener.onOpen()

        reader = Thread({ readLoop(sock, input) }, "ws-reader").also {
            it.isDaemon = true
            it.start()
        }
    }

    fun send(text: String) {
        val out = output ?: throw IllegalStateException("not connected")
        val payload = text.toByteArray(Charsets.UTF_8)
        val task = writer.submit {
            synchronized(writeLock) { writeFrame(out, OP_TEXT, payload) }
        }
        try {
            task.get(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            close()
            throw java.io.IOException("write timed out after ${WRITE_TIMEOUT_MS}ms")
        } catch (e: ExecutionException) {
            throw (e.cause ?: e)
        }
    }

    /** Keeps NAT and the relay awake without sending anything the peer must answer. */
    fun ping() {
        val out = output ?: return
        val task = writer.submit { synchronized(writeLock) { writeFrame(out, OP_PING, ByteArray(0)) } }
        runCatching { task.get(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching {
            val out = output
            if (out != null) synchronized(writeLock) { writeFrame(out, OP_CLOSE, ByteArray(0)) }
        }
        runCatching { socket?.close() }
        output = null
        writer.shutdownNow()
    }

    // ---------- reading ----------

    private fun readLoop(sock: Socket, input: InputStream) {
        val pending = ByteArrayOutputStream()
        var pendingOpcode = -1
        try {
            while (!closed) {
                val b0 = input.read()
                if (b0 < 0) throw EOFException("stream ended")
                val b1 = input.read()
                if (b1 < 0) throw EOFException("stream ended")

                val fin = (b0 and 0x80) != 0
                val opcode = b0 and 0x0F
                val masked = (b1 and 0x80) != 0
                var length = (b1 and 0x7F).toLong()

                if (length == 126L) {
                    length = ((input.read() shl 8) or input.read()).toLong()
                } else if (length == 127L) {
                    length = 0
                    for (i in 0 until 8) length = (length shl 8) or input.read().toLong()
                }
                if (length < 0 || length > MAX_MESSAGE_BYTES) {
                    throw IllegalStateException("frame too large")
                }

                val mask = if (masked) ByteArray(4).also { input.readFully(it) } else null
                val payload = ByteArray(length.toInt())
                input.readFully(payload)
                if (mask != null) {
                    for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                }

                when (opcode) {
                    OP_PING -> runCatching {
                        synchronized(writeLock) { writeFrame(sock.getOutputStream(), OP_PONG, payload) }
                    }
                    OP_PONG -> Unit
                    OP_CLOSE -> {
                        runCatching {
                            synchronized(writeLock) { writeFrame(sock.getOutputStream(), OP_CLOSE, ByteArray(0)) }
                        }
                        closed = true
                        listener.onClosed(1000, "closed by server")
                        break
                    }
                    OP_TEXT, OP_BINARY, OP_CONT -> {
                        if (opcode != OP_CONT) pendingOpcode = opcode
                        // A peer must not be able to grow this buffer without bound
                        // by sending an endless run of continuation frames.
                        if (pending.size() + payload.size > MAX_MESSAGE_BYTES) {
                            throw IllegalStateException("reassembled message too large")
                        }
                        pending.write(payload)
                        if (fin) {
                            val bytes = pending.toByteArray()
                            pending.reset()
                            if (pendingOpcode == OP_TEXT) {
                                listener.onText(String(bytes, Charsets.UTF_8))
                            }
                        }
                    }
                    else -> Unit
                }
            }
        } catch (t: Throwable) {
            if (!closed) {
                closed = true
                listener.onError(t)
            }
        } finally {
            runCatching { sock.close() }
            writer.shutdownNow()
        }
    }

    private fun InputStream.readFully(target: ByteArray) {
        var offset = 0
        while (offset < target.size) {
            val read = read(target, offset, target.size - offset)
            if (read < 0) throw EOFException("stream ended")
            offset += read
        }
    }

    private fun readHttpHead(input: InputStream): String {
        val buffer = StringBuilder()
        var last4 = 0
        while (buffer.length < MAX_HEAD_BYTES) {
            val b = input.read()
            if (b < 0) throw EOFException("stream ended during handshake")
            buffer.append(b.toChar())
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) return buffer.toString()
        }
        throw IllegalStateException("handshake head too large")
    }

    // ---------- writing ----------

    private fun writeFrame(out: OutputStream, opcode: Int, payload: ByteArray) {
        val header = ByteArrayOutputStream(14)
        header.write(0x80 or opcode)
        when {
            payload.size < 126 -> header.write(0x80 or payload.size)
            payload.size <= 0xFFFF -> {
                header.write(0x80 or 126)
                header.write((payload.size shr 8) and 0xFF)
                header.write(payload.size and 0xFF)
            }
            else -> {
                header.write(0x80 or 127)
                var len = payload.size.toLong()
                val bytes = ByteArray(8)
                for (i in 7 downTo 0) {
                    bytes[i] = (len and 0xFF).toByte()
                    len = len shr 8
                }
                header.write(bytes)
            }
        }
        val mask = ByteArray(4)
        random.nextBytes(mask)
        header.write(mask)
        val masked = ByteArray(payload.size)
        for (i in payload.indices) masked[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        out.write(header.toByteArray())
        out.write(masked)
        out.flush()
    }

    companion object {
        private const val OP_CONT = 0x0
        private const val OP_TEXT = 0x1
        private const val OP_BINARY = 0x2
        private const val OP_CLOSE = 0x8
        private const val OP_PING = 0x9
        private const val OP_PONG = 0xA

        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val HANDSHAKE_TIMEOUT_MS = 20_000
        private const val WRITE_TIMEOUT_MS = 15_000L
        private const val MAX_MESSAGE_BYTES = 1_000_000
        private const val MAX_HEAD_BYTES = 16_384
        private const val WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    }
}
