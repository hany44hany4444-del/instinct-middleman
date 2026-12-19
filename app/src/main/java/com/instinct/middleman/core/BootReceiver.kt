package com.instinct.middleman.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.instinct.middleman.bridge.BridgeService
import com.instinct.middleman.overlay.OverlayService

/**
 * Comes back after a reboot or an update.
 *
 * Only if the user left the channel armed: a phone that restarted is not an
 * instruction to turn the assistant back on. The kill switch still wins.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON" -> Unit
            else -> return
        }
        if (!Arm.load(context)) return

        runCatching { BridgeService.resume(context) }
        // Alarms do not survive a reboot; the keep-alive has to be armed again.
        runCatching { com.instinct.middleman.keepalive.KeepAliveReceiver.schedule(context) }
        if (OverlayService.isWanted(context) && Settings.canDrawOverlays(context)) {
            runCatching { OverlayService.start(context, showPanel = false) }
        }
    }
}
