package com.instinct.middleman.wake

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Puts the user's own screen-off timeout back when the work window ends. */
class TimeoutRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        WorkTimeout.restore(context)
    }
}
