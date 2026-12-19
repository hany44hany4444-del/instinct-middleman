package com.instinct.middleman.wake

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.instinct.middleman.R
import com.instinct.middleman.lock.UnlockActivity

/**
 * Turns the screen on when work needs it, and only then.
 *
 * Android wakes a sleeping screen for a notification that carries a full-screen
 * intent, which is the supported way to do this without holding the screen awake.
 * The notification removes itself, and [UnlockActivity] takes over to dismiss a
 * swipe-only keyguard.
 */
object WakeScreen {

    private const val CHANNEL = "wake"
    private const val ID = 4714

    fun wake(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    context.getString(R.string.wake_channel),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
            )
        }
        val open = PendingIntent.getActivity(
            context,
            11,
            Intent(context, UnlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.wake_title))
            .setContentText(context.getString(R.string.wake_text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(open, true)
            .setAutoCancel(true)
            .setTimeoutAfter(15_000)
            .build()
        runCatching { nm.notify(ID, notification) }
    }
}
