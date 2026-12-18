package com.instinct.middleman.bridge

import android.content.Context
import com.instinct.middleman.core.State
import java.security.SecureRandom
import java.util.Base64

/**
 * The pairing code, generated on the phone and shown on its screen. It is
 * `<salt>.<secret>`, both base64url without padding:
 *
 *  - the salt is random per install, so the same secret on another install would
 *    still produce a different key;
 *  - the secret is 32 random bytes and everything else is derived from it.
 *
 * The code is typed once into the client. It is never sent anywhere.
 */
object Pairing {

    private const val PREFS = "pairing"
    private const val KEY_SALT = "salt"
    private const val KEY_SECRET = "secret"
    private const val KEY_USED = "used"

    @Synchronized
    fun code(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val salt = prefs.getString(KEY_SALT, null) ?: fresh(16).also {
            prefs.edit().putString(KEY_SALT, it).apply()
        }
        val secret = prefs.getString(KEY_SECRET, null) ?: fresh(32).also {
            prefs.edit().putString(KEY_SECRET, it).apply()
        }
        return salt + "." + secret
    }

    /** New salt and new secret: the old key stops opening this device at all. */
    @Synchronized
    fun rotate(context: Context): String {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_SALT)
            .remove(KEY_SECRET)
            .putBoolean(KEY_USED, false)
            .apply()
        return code(context)
    }

    /** The code has left the phone: it is worth replacing once the client is in. */
    fun markUsed(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_USED, false)) return
        prefs.edit().putBoolean(KEY_USED, true).apply()
        State.changed()
    }

    fun needsRotation(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_USED, false)

    private fun fresh(bytes: Int): String {
        val raw = ByteArray(bytes)
        SecureRandom().nextBytes(raw)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }
}
