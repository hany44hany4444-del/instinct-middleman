package com.instinct.middleman.bridge

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.instinct.middleman.MiddlemanApp
import com.instinct.middleman.R
import com.instinct.middleman.command.CommandRouter
import com.instinct.middleman.core.Arm
import com.instinct.middleman.core.State
import com.instinct.middleman.core.StopReceiver
import com.instinct.middleman.relay.RelayClient
import com.instinct.middleman.relay.RelayConfig
import com.instinct.middleman.ui.MainActivity
import org.json.JSONObject

/**
 * Owns the outbound channel and the persistent notification. The notification
 * always shows what is running right now and always carries the stop action.
 */
class BridgeService : Service() {

    private var client: RelayClient? = null

    /** Kept only while the channel is up, and released the moment it is stopped. */
    private var wakeLock: PowerManager.WakeLock? = null

    private val stateListener: () -> Unit = {
        runCatching { publishNotification() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        State.observe(stateListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Arm.save(this, false)
                com.instinct.middleman.keepalive.KeepAliveReceiver.cancel(this)
                cleanup()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> Arm.save(this, true) // the user asked for it, right now
            ACTION_RESTART -> {
                // The pairing code changed: drop the old socket and open a new one
                // with the new key. Nothing the old client sends can be read now.
                client?.stop()
                client = null
            }
            else -> {
                // A restart by the system must not re-arm a channel the user stopped.
                if (!Arm.load(this)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }
        start()
        return START_STICKY
    }

    private fun start() {
        if (client != null) {
            publishNotification()
            return
        }
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val config = RelayConfig.load(this)
        if (config == null) {
            releaseWakeLock()
            State.currentCommand = "محتاج عنوان الوسيط في الشاشة الرئيسية"
            State.changed()
            return
        }
        // Nothing to keep alive without a relay address, so the lock and the
        // alarm start only after this point.
        holdWakeLock()
        runCatching { com.instinct.middleman.keepalive.KeepAliveReceiver.schedule(this) }
        val relay = RelayClient(
            config,
            CommandRouter(applicationContext),
            getString(R.string.device_name)
        ) {
            Pairing.markUsed(applicationContext)
        }
        client = relay
        relay.start()
        instance = this
        isRunning = true
        State.changed()
    }

    private fun holdWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "instinct:bridge")
        lock.setReferenceCounted(false)
        runCatching { lock.acquire() }
        wakeLock = lock
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.release() }
        wakeLock = null
    }

    /**
     * Everything a stop has to put back. Runs on every real stop, including the
     * one the ROM performs itself, so no second screen or extended timeout is
     * left behind. It deliberately does not touch the kill switch and does not
     * cancel the keep-alive: a stop by the ROM is exactly the case the keep-alive
     * exists for.
     */
    private fun cleanup() {
        releaseWakeLock()
        runCatching { com.instinct.middleman.shizuku.SecondaryDisplay.close(this) }
        runCatching { com.instinct.middleman.wake.WorkTimeout.restore(this) }
        runCatching { com.instinct.middleman.shizuku.ShizukuClient.release() }
        runCatching { client?.stop() }
        client = null
        instance = null
        isRunning = false
        State.connected = false
        State.currentCommand = ""
        State.changed()
    }

    override fun onDestroy() {
        State.forget(stateListener)
        cleanup()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getBroadcast(
            this,
            2,
            Intent(this, StopReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, MiddlemanApp.BRIDGE_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(statusLine())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(null, getString(R.string.action_stop), stop).build()
            )
            .build()
    }

    private fun statusLine(): String {
        if (!State.armed) return getString(R.string.notif_stopped)
        if (!State.connected) return "بجرب أوصل بالوسيط…"
        val cmd = State.currentCommand
        return if (cmd.isEmpty()) getString(R.string.notif_idle) else cmd
    }

    private fun publishNotification() {
        val nm = getSystemService(android.app.NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification()) }
    }

    companion object {
        const val ACTION_START = "com.instinct.middleman.action.START"
        const val ACTION_STOP = "com.instinct.middleman.action.STOP"
        const val ACTION_RESTART = "com.instinct.middleman.action.RESTART"
        const val NOTIFICATION_ID = 4711

        @Volatile
        private var instance: BridgeService? = null

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, BridgeService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        /** Reconnects with a freshly rotated code. */
        fun restart(context: Context) {
            val intent = Intent(context, BridgeService::class.java).setAction(ACTION_RESTART)
            runCatching { context.startForegroundService(intent) }
                .onFailure { runCatching { context.startService(intent) } }
        }

        /** Comes back after a reboot or an update, without re-arming anything. */
        fun resume(context: Context) {
            val intent = Intent(context, BridgeService::class.java)
            runCatching { context.startForegroundService(intent) }
                .onFailure { runCatching { context.startService(intent) } }
        }

        /**
         * The one user stop path. Cancels the keep-alive here, not in onDestroy:
         * the service may already be gone, and a stop by the ROM must leave the
         * alarm in place so the channel can come back.
         */
        fun stop(context: Context) {
            com.instinct.middleman.keepalive.KeepAliveReceiver.cancel(context)
            // stopService is allowed from the background, unlike startService.
            context.stopService(Intent(context, BridgeService::class.java))
        }

        /** Called by the floating panel: what the user said, on its way to the agent. */
        fun sendChat(text: String): Boolean {
            if (!State.armed) return false
            return runCatching { instance?.client?.chat(text) ?: false }.getOrDefault(false)
        }

        /** Used by the notification relay to push events to the paired client. */
        fun broadcastEvent(event: JSONObject) {
            runCatching { instance?.client?.event(event) }
        }
    }
}
