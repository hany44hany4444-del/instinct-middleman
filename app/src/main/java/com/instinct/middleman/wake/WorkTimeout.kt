package com.instinct.middleman.wake

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * A longer screen-off timeout, but only for the length of a piece of work.
 *
 * The screen is never kept on: it turns off as usual, just later than the user's
 * own setting while work is running. The original value is put back the moment
 * the window ends, when the app is stopped, or on the next launch.
 */
object WorkTimeout {

    private const val PREFS = "work_timeout"
    private const val KEY_OLD = "old"
    private const val KEY_UNTIL = "until"

    fun canWrite(context: Context): Boolean = Settings.System.canWrite(context)

    fun until(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_UNTIL, 0L)

    fun start(context: Context, minutes: Int): Long {
        if (!canWrite(context)) return 0L
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val resolver = context.contentResolver
        val current = runCatching {
            Settings.System.getInt(resolver, Settings.System.SCREEN_OFF_TIMEOUT, 30_000)
        }.getOrDefault(30_000)
        if (!prefs.contains(KEY_OLD)) prefs.edit().putInt(KEY_OLD, current).apply()
        val wanted = (minutes * 60_000).coerceAtLeast(current)
        runCatching { Settings.System.putInt(resolver, Settings.System.SCREEN_OFF_TIMEOUT, wanted) }

        val until = System.currentTimeMillis() + minutes * 60_000L
        prefs.edit().putLong(KEY_UNTIL, until).apply()
        scheduleRestore(context, until)
        return until
    }

    fun restore(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = prefs.getInt(KEY_OLD, -1)
        prefs.edit().remove(KEY_OLD).putLong(KEY_UNTIL, 0L).apply()
        if (old <= 0 || !canWrite(context)) return
        runCatching {
            Settings.System.putInt(
                context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, old
            )
        }
    }

    private fun scheduleRestore(context: Context, at: Long) {
        val alarm = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, TimeoutRestoreReceiver::class.java)
        val pending = PendingIntent.getBroadcast(
            context, 7, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        runCatching { alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending) }
    }
}
