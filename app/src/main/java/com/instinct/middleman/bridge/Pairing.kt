package com.instinct.middleman.bridge

import android.content.Context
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

    @Synchronized
    fun rotate(context: Context): String {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_SALT)
            .remove(KEY_SECRET)
            .apply()
        return code(context)
    }

    private fun fresh(bytes: Int): String {
        val raw = ByteArray(bytes)
        SecureRandom().nextBytes(raw)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }
}
