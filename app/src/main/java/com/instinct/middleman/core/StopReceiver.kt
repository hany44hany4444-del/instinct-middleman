package com.instinct.middleman.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.instinct.middleman.access.ScreenService
import com.instinct.middleman.bridge.BridgeService
import com.instinct.middleman.notify.NotificationRelayService

/**
 * The kill switch. One tap on the persistent notification and everything that
 * can act on the user's behalf is off: the channel closes, the screen-reading
 * service unbinds, the notification listener unbinds.
 */
class StopReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        Arm.save(context, false)
        State.currentCommand = ""
        runCatching { BridgeService.stop(context) }
        runCatching { ScreenService.instance?.disableSelf() }
        runCatching { NotificationRelayService.instance?.requestUnbind() }
        State.changed()
    }
}
