package com.instinct.middleman.relay

import android.content.Context
import com.instinct.middleman.bridge.Pairing
import com.instinct.middleman.crypto.Box

/**
 * Where the relay lives and how this phone identifies itself on it.
 * The room id and the auth token are both derived from the pairing code, so the
 * relay learns nothing it could use to read a message, and a stranger who only
 * knows the room id cannot take the other side of the room.
 */
class RelayConfig(val baseUrl: String, val code: String) {

    val roomId: String = Box.roomId(code)

    private val token: String = Box.authToken(code)

    fun deviceUrl(): String =
        baseUrl.trimEnd('/') + "/device/" + roomId + "?t=" + token

    companion object {
        private const val PREFS = "relay"
        private const val KEY_URL = "url"

        fun url(context: Context): String =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_URL, "") ?: ""

        fun saveUrl(context: Context, url: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_URL, url.trim())
                .apply()
        }

        /** Null when the user has not set a usable relay yet. */
        fun load(context: Context): RelayConfig? {
            val url = url(context)
            if (url.isEmpty()) return null
            // Unencrypted ws:// is refused: the channel carries the pairing token
            // and everything the phone sees.
            if (!url.startsWith("wss://")) return null
            return RelayConfig(url, Pairing.code(context))
        }
    }
}
