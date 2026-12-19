package com.instinct.middleman

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.instinct.middleman.core.Arm
import com.instinct.middleman.core.State

class MiddlemanApp : Application() {

    override fun onCreate() {
        super.onCreate()
        State.armed = Arm.load(this)
        // Track Shizuku's binder from the first moment, not only when a screen asks.
        runCatching { com.instinct.middleman.shizuku.ShizukuClient.init() }
        val nm = getSystemService(NotificationManager::class.java)
        if (nm != null && nm.getNotificationChannel(BRIDGE_CHANNEL) == null) {
            val ch = NotificationChannel(
                BRIDGE_CHANNEL,
                getString(R.string.channel_bridge),
                NotificationManager.IMPORTANCE_LOW
            )
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
    }

    companion object {
        const val BRIDGE_CHANNEL = "bridge"
    }
}
