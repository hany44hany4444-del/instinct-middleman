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
