package com.instinct.middleman.keepalive

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.instinct.middleman.bridge.BridgeService
import com.instinct.middleman.core.Arm

/**
 * Some ROMs (EMUI 8 among them) stop a foreground service once the screen locks,
 * notification and all. This wakes up every fifteen minutes and puts the channel
 * back if the user left it armed. It never re-arms anything by itself.
 */
class KeepAliveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (!Arm.load(context)) return
        if (!BridgeService.isRunning) runCatching { BridgeService.resume(context) }
        schedule(context)
    }

    companion object {
        private const val INTERVAL = 15 * 60 * 1000L

        fun schedule(context: Context) {
            val alarm = context.getSystemService(AlarmManager::class.java) ?: return
            val pending = PendingIntent.getBroadcast(
                context,
                21,
                Intent(context, KeepAliveReceiver::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            runCatching {
                alarm.setInexactRepeating(
                    AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + INTERVAL,
                    INTERVAL,
                    pending
                )
            }
        }

        fun cancel(context: Context) {
            val alarm = context.getSystemService(AlarmManager::class.java) ?: return
            val pending = PendingIntent.getBroadcast(
                context,
                21,
                Intent(context, KeepAliveReceiver::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            runCatching { alarm.cancel(pending) }
        }
    }
}
