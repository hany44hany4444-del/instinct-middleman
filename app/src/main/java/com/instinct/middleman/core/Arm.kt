package com.instinct.middleman.core

import android.content.Context

/**
 * The kill switch has to survive a process restart: if the user stopped the
 * app, a fresh start must not come back armed on its own.
 */
object Arm {

    private const val PREFS = "arm"
    private const val KEY = "armed"

    fun load(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun save(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY, value)
            .apply()
        State.armed = value
    }
}
