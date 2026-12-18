package com.instinct.middleman.assistant

import android.content.Intent
import android.speech.RecognitionService

/**
 * The voice-interaction descriptor requires a recognition service name. This
 * build has no speech recognition on purpose: no audio is captured.
 */
class StubRecognitionService : RecognitionService() {

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) = Unit

    override fun onStopListening(listener: Callback?) = Unit

    override fun onCancel(listener: Callback?) = Unit
}
