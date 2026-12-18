package com.instinct.middleman.assistant

import android.content.Context
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import com.instinct.middleman.R
import com.instinct.middleman.access.ScreenService
import com.instinct.middleman.bridge.BridgeService
import com.instinct.middleman.core.State
import com.instinct.middleman.notify.NotificationRelayService

/**
 * What the user sees when they open the assistant: one panel with the current
 * state. It never speaks, never records, and cannot do anything on its own.
 */
class AssistantSession(context: Context) : VoiceInteractionSession(context) {

    private var panel: View? = null

    override fun onCreateContentView(): View {
        @Suppress("InflateParams")
        val view = LayoutInflater.from(context).inflate(R.layout.session_panel, null)
        panel = view
        return view
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        render()
    }

    private fun render() {
        val text = panel?.findViewById<TextView>(R.id.sessionText) ?: return
        val missing = buildList {
            if (ScreenService.instance == null) add("خدمة قراءة الشاشة")
            if (NotificationRelayService.instance == null) add("الوصول للإشعارات")
        }
        text.text = when {
            !State.armed -> "متوقف. افتح البرنامج وشغّل القناة تاني."
            missing.isNotEmpty() -> "شغال، بس ناقص: " + missing.joinToString("، ") + ". افتح البرنامج."
            BridgeService.isRunning -> "شغال. المساعد المرتبط بيبعت أوامره على القناة المشفّرة."
            else -> "القناة مقفولة. افتح البرنامج واضغط «تشغيل القناة»."
        }
    }
}
