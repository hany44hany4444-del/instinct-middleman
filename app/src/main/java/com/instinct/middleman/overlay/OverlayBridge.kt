package com.instinct.middleman.overlay

/**
 * Small bridge so a command (or the tile) can push a reply into the floating
 * panel without the rest of the app holding a Service reference.
 */
object OverlayBridge {

    @Volatile
    var host: OverlayService? = null

    fun showReply(text: String) {
        host?.showReply(text)
    }

    fun isShowing(): Boolean = host != null
}
