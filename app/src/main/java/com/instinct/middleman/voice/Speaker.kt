package com.instinct.middleman.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale

/**
 * Arabic text to speech. Off by default until the user turns it on in the panel.
 * Nothing is spoken unless a command asks for it.
 */
object Speaker {

    private const val TAG = "Speaker"

    private const val PREFS = "speaker"
    private const val KEY_ON = "voice_on"

    private var prefs: android.content.SharedPreferences? = null

    /** The user's switch in the panel. Off until they turn it on. */
    var enabled: Boolean
        get() = prefs?.getBoolean(KEY_ON, false) ?: false
        set(value) {
            prefs?.edit()?.putBoolean(KEY_ON, value)?.apply()
        }

    private var tts: TextToSpeech? = null

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val result = tts?.setLanguage(Locale("ar", "EG"))
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    Log.w(TAG, "Arabic voice not available on this device")
                }
            } else {
                Log.w(TAG, "text to speech did not start")
            }
        }
    }

    fun speak(text: String, force: Boolean = false) {
        if (text.isBlank()) return
        if (!force && !enabled) return
        val engine = tts ?: return
        engine.speak(text, TextToSpeech.QUEUE_ADD, null, "instinct-${System.currentTimeMillis()}")
    }

    fun shutdown() {
        runCatching { tts?.shutdown() }
        tts = null
    }
}
