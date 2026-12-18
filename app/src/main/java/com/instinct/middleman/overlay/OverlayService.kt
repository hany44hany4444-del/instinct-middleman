package com.instinct.middleman.overlay

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.instinct.middleman.MiddlemanApp
import com.instinct.middleman.R
import com.instinct.middleman.bridge.BridgeService
import com.instinct.middleman.core.State
import com.instinct.middleman.ui.MainActivity
import com.instinct.middleman.voice.Speaker

/**
 * The floating circle and the panel behind it. One tap on the circle (or the
 * quick-settings tile) opens a panel with a microphone and a text box; what the
 * user says goes up the encrypted channel as a chat event, and the answer comes
 * back as a `say` command which is shown here and spoken.
 *
 * Everything here is inert unless the app is armed: a stopped app sends nothing.
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager

    private var bubbleView: View? = null
    private var panelView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var speech: SpeechRecognizer? = null
    private var listening = false

    override fun onCreate() {
        super.onCreate()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_WANTED, true).apply()
        windowManager = getSystemService(WindowManager::class.java)
        OverlayBridge.host = this
        Speaker.init(this)
        startInForeground()
        showBubble()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_WANTED, false).apply()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SHOW_PANEL -> showPanel()
            else -> Unit
        }
        return START_STICKY
    }

    override fun onDestroy() {
        OverlayBridge.host = null
        stopListening()
        hidePanel()
        hideBubble()
        super.onDestroy()
    }

    // ---------------- foreground ----------------

    private fun startInForeground() {
        val nm = getSystemService(android.app.NotificationManager::class.java)
        if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                android.app.NotificationChannel(
                    CHANNEL,
                    getString(R.string.overlay_channel),
                    android.app.NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val open = PendingIntent.getActivity(
            this, 3, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val hide = PendingIntent.getService(
            this, 4, Intent(this, OverlayService::class.java).setAction(ACTION_HIDE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.overlay_title))
            .setContentText(getString(R.string.overlay_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, getString(R.string.overlay_hide), hide).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    // ---------------- bubble ----------------

    private fun showBubble() {
        if (bubbleView != null) return
        if (!android.provider.Settings.canDrawOverlays(this)) {
            Toast.makeText(this, getString(R.string.overlay_needs_permission), Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_bubble, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 320
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (Math.abs(dx) > 12 || Math.abs(dy) > 12) moved = true
                    params.x = startX + dx.toInt()
                    params.y = startY + dy.toInt()
                    runCatching { windowManager.updateViewLayout(view, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) togglePanel()
                    true
                }
                else -> false
            }
        }
        runCatching { windowManager.addView(view, params) }
            .onSuccess {
                bubbleView = view
                bubbleParams = params
            }
    }

    private fun hideBubble() {
        bubbleView?.let { runCatching { windowManager.removeView(it) } }
        bubbleView = null
    }

    // ---------------- panel ----------------

    private fun togglePanel() {
        if (panelView != null) hidePanel() else showPanel()
    }

    fun showPanel() {
        if (panelView != null) return
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_panel, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        runCatching { windowManager.addView(view, params) }.onSuccess {
            panelView = view
            bindPanel(view)
            hideBubble()
        }
    }

    private fun hidePanel() {
        panelView?.let { runCatching { windowManager.removeView(it) } }
        panelView = null
        stopListening()
        if (bubbleView == null) showBubble()
    }

    private fun bindPanel(view: View) {
        val reply = view.findViewById<TextView>(R.id.panelReply)
        val input = view.findViewById<EditText>(R.id.panelInput)
        val tts = view.findViewById<CheckBox>(R.id.panelTts)

        tts.isChecked = Speaker.enabled
        tts.setOnCheckedChangeListener { _, checked -> Speaker.enabled = checked }

        reply.text = when {
            !State.armed -> getString(R.string.panel_stopped)
            State.connected -> getString(R.string.panel_ready)
            else -> getString(R.string.panel_offline)
        }

        view.findViewById<Button>(R.id.panelClose).setOnClickListener { hidePanel() }
        view.findViewById<Button>(R.id.panelSend).setOnClickListener {
            sendText(input.text.toString(), reply, input)
        }
        view.findViewById<Button>(R.id.panelMic).setOnClickListener {
            if (listening) stopListening() else startListening(reply, input)
        }
    }

    private fun sendText(text: String, reply: TextView, input: EditText?) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (!State.armed) {
            reply.text = getString(R.string.panel_stopped)
            return
        }
        val sent = BridgeService.sendChat(clean)
        reply.text = if (sent) {
            getString(R.string.panel_sent) + " " + clean
        } else {
            getString(R.string.panel_offline)
        }
        input?.setText("")
    }

    /** Called when a `say` command comes back from the agent. */
    fun showReply(text: String) {
        val view = panelView
        if (view == null) {
            showPanel()
            panelView?.findViewById<TextView>(R.id.panelReply)?.text = text
        } else {
            view.findViewById<TextView>(R.id.panelReply)?.text = text
        }
    }

    // ---------------- microphone ----------------

    private fun startListening(reply: TextView, input: EditText) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            reply.text = getString(R.string.panel_need_mic)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            reply.text = getString(R.string.panel_no_speech)
            return
        }
        if (speech == null) {
            speech = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        reply.text = getString(R.string.panel_listening)
                    }

                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit

                    override fun onError(error: Int) {
                        listening = false
                        reply.text = getString(R.string.panel_not_heard)
                    }

                    override fun onResults(results: Bundle?) {
                        listening = false
                        val said = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?: ""
                        if (said.isBlank()) {
                            reply.text = getString(R.string.panel_not_heard)
                            return
                        }
                        input.setText(said)
                        sendText(said, reply, input)
                    }

                    override fun onPartialResults(partialResults: Bundle?) = Unit
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })
            }
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        runCatching {
            speech?.startListening(intent)
            listening = true
            reply.text = getString(R.string.panel_listening)
        }.onFailure {
            listening = false
            reply.text = getString(R.string.panel_no_speech)
        }
    }

    private fun stopListening() {
        runCatching { speech?.stopListening() }
        runCatching { speech?.cancel() }
        listening = false
    }

    companion object {
        private const val PREFS = "overlay"
        private const val KEY_WANTED = "wanted"
        const val CHANNEL = "overlay"
        const val NOTIFICATION_ID = 4712
        const val ACTION_SHOW_PANEL = "com.instinct.middleman.action.SHOW_PANEL"
        const val ACTION_HIDE = "com.instinct.middleman.action.HIDE_OVERLAY"

        /** Did the user leave the bubble on? Boot uses this, nothing else. */
        fun isWanted(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WANTED, false)

        fun start(context: Context, showPanel: Boolean) {
            val intent = Intent(context, OverlayService::class.java).apply {
                action = if (showPanel) ACTION_SHOW_PANEL else null
            }
            runCatching { context.startForegroundService(intent) }
                .onFailure { runCatching { context.startService(intent) } }
        }
    }
}
