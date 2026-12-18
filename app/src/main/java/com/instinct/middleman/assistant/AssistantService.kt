package com.instinct.middleman.assistant

import android.service.voice.VoiceInteractionService

/**
 * Registered as the device assistant. Android binds this when the user holds the
 * home button (or the assistant gesture), and it starts a session that shows the
 * status panel.
 */
class AssistantService : VoiceInteractionService()
