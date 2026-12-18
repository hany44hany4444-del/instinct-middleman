package com.instinct.middleman.core

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Process-wide runtime state. The kill switch lives here: when [armed] is false
 * no command is executed, by design, until the user re-arms it from the app.
 */
object State {

    @Volatile
    var armed: Boolean = true

    @Volatile
    var currentCommand: String = ""

    @Volatile
    var connected: Boolean = false

    /** When the channel last reached the relay, and when a command last ran. */
    @Volatile
    var lastConnectedAt: Long = 0L

    @Volatile
    var lastCommandAt: Long = 0L

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun observe(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun forget(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun changed() {
        for (l in listeners) {
            runCatching { l() }
        }
    }
}
