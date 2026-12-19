package com.instinct.middleman.relay

import android.util.Log
import com.instinct.middleman.command.CommandRouter
import com.instinct.middleman.core.CommandException
import com.instinct.middleman.core.State
import com.instinct.middleman.crypto.Box
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import javax.crypto.spec.SecretKeySpec

/**
 * Holds one outbound WebSocket to the relay and speaks the encrypted protocol on
 * it. The phone never listens on a port: everything leaves from the inside, so it
 * works on mobile data behind any router.
 */
class RelayClient(
    private val config: RelayConfig,
    private val router: CommandRouter,
    /** The name this copy calls itself, so two installs are told apart. */
    private val deviceName: String = "device",
    /** Called once when the first frame of a client decrypts with this code. */
    private val onFirstContact: () -> Unit = {}
) {

    private val key: SecretKeySpec = Box.deriveKey(config.code)
    private val aad: String = config.roomId
    private val workers = Executors.newFixedThreadPool(2)

    @Volatile
    private var socket: WebSocketClient? = null

    @Volatile
    private var running = false

    @Volatile
    private var subscribed = false

    private var badFrames = 0

    @Volatile
    private var beat: Thread? = null

    fun start() {
        if (running) return
        running = true
        Thread({ loop() }, "relay-loop").also {
            it.isDaemon = true
            it.start()
        }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
        State.connected = false
        State.changed()
        workers.shutdownNow()
    }

    /** Send what the user said in the panel upstream, encrypted like everything else. */
    fun chat(text: String): Boolean {
        val ws = socket ?: return false
        val payload = JSONObject()
            .put("event", "chat")
            .put("id", java.util.UUID.randomUUID().toString().take(12))
            .put("ts", System.currentTimeMillis())
            .put("text", text)
        return runCatching {
            ws.send(Box.seal(key, payload.toString(), aad))
            true
        }.getOrDefault(false)
    }

    /** Push an event to the paired client, only if it asked for events. */
    fun event(payload: JSONObject) {
        if (!subscribed) return
        val ws = socket ?: return
        runCatching { ws.send(Box.seal(key, payload.toString(), aad)) }
    }

    private fun loop() {
        // Retries double up to three minutes: a phone that is offline or asleep
        // should not wake up every two seconds to find out it is still offline.
        var backoff = 2_000L
        while (running) {
            val closed = CountDownLatch(1)
            try {
                val ws = WebSocketClient(config.deviceUrl(), listener(closed))
                socket = ws
                ws.connect()
                backoff = 2_000L
                startHeartbeat()
                closed.await()
            } catch (t: Throwable) {
                if (running) Log.w(TAG, "relay connect failed: ${t.message}")
            } finally {
                stopHeartbeat()
                runCatching { socket?.close() }
                socket = null
                subscribed = false
                State.connected = false
                State.changed()
            }
            if (!running) break
            // A little jitter so a relay restart does not get every phone at once.
            val wait = (backoff * (0.8 + Math.random() * 0.4)).toLong()
            try {
                Thread.sleep(wait)
            } catch (e: InterruptedException) {
                break
            }
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    /** A ping every three minutes keeps the socket from being dropped as idle. */
    private fun startHeartbeat() {
        stopHeartbeat()
        val t = Thread({
            while (running && State.connected) {
                try {
                    Thread.sleep(HEARTBEAT_MS)
                } catch (e: InterruptedException) {
                    break
                }
                if (!running || !State.connected) break
                runCatching { socket?.ping() }
            }
        }, "relay-heartbeat")
        t.isDaemon = true
        t.start()
        beat = t
    }

    private fun stopHeartbeat() {
        beat?.interrupt()
        beat = null
    }

    private fun listener(closed: CountDownLatch) = object : WebSocketClient.Listener {

        override fun onOpen() {
            State.connected = true
            State.lastConnectedAt = System.currentTimeMillis()
            State.changed()
            send(
                JSONObject()
                    .put("cmd", "hello")
                    .put("role", "device")
                    .put("v", PROTOCOL_VERSION)
                    .put("name", deviceName)
            )
        }

        override fun onText(text: String) {
            handle(text)
        }

        override fun onClosed(code: Int, reason: String) {
            closed.countDown()
        }

        override fun onError(error: Throwable) {
            closed.countDown()
        }
    }

    private var contacted = false

    private fun handle(frame: String) {
        val plain = try {
            Box.open(key, frame, aad)
        } catch (t: Throwable) {
            badFrames++
            Log.w(TAG, "undecryptable frame ($badFrames)")
            if (badFrames >= MAX_BAD_FRAMES) {
                badFrames = 0
                runCatching { socket?.close() }
            }
            return
        }
        if (!contacted) {
            contacted = true
            runCatching { onFirstContact() }
        }
        val request = runCatching { JSONObject(plain) }.getOrNull() ?: return
        val cmd = request.optString("cmd", "")
        val id = request.optString("id", "")

        when (cmd) {
            "hello" -> reply(id, JSONObject().put("hello", true).put("v", PROTOCOL_VERSION), null)
            "subscribe" -> {
                subscribed = true
                reply(id, JSONObject().put("subscribed", true), null)
            }
            "unsubscribe" -> {
                subscribed = false
                reply(id, JSONObject().put("subscribed", false), null)
            }
            else -> {
                // The relay may hold a command while the phone was offline. An old
                // tap on a screen that has since changed is worse than no tap, so
                // the timestamp is required, not optional.
                val stamp = request.optLong("ts", 0L)
                if (stamp <= 0L) {
                    reply(id, null, "missing ts")
                    return
                }
                val age = System.currentTimeMillis() - stamp
                if (age > MAX_COMMAND_AGE_MS) {
                    reply(id, null, "command expired")
                    return
                }
                if (age < -MAX_CLOCK_SKEW_MS) {
                    reply(id, null, "timestamp in the future")
                    return
                }
                workers.execute {
                    try {
                        reply(id, router.dispatch(cmd, request.optJSONObject("args") ?: JSONObject()), null)
                    } catch (e: CommandException) {
                        reply(id, null, e.message ?: "command failed")
                    } catch (t: Throwable) {
                        reply(id, null, t.javaClass.simpleName + ": " + (t.message ?: ""))
                    }
                }
            }
        }
    }

    private fun reply(id: String, result: JSONObject?, error: String?) {
        val body = JSONObject().put("id", id)
        if (error == null) {
            body.put("ok", true).put("result", result ?: JSONObject())
        } else {
            body.put("ok", false).put("error", error)
        }
        send(body)
    }

    private fun send(payload: JSONObject) {
        val ws = socket ?: return
        runCatching { ws.send(Box.seal(key, payload.toString(), aad)) }
    }

    companion object {
        private const val TAG = "RelayClient"
        private const val MAX_BACKOFF_MS = 180_000L
        private const val HEARTBEAT_MS = 180_000L
        private const val PROTOCOL_VERSION = 2
        private const val MAX_BAD_FRAMES = 5
        private const val MAX_COMMAND_AGE_MS = 120_000L
        private const val MAX_CLOCK_SKEW_MS = 60_000L
    }
}
