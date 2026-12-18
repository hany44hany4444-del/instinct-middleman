package com.instinct.middleman.ui

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.instinct.middleman.R
import com.instinct.middleman.access.ScreenService
import com.instinct.middleman.bridge.BridgeService
import com.instinct.middleman.bridge.Pairing
import com.instinct.middleman.core.Arm
import com.instinct.middleman.core.State
import com.instinct.middleman.notify.NotificationRelayService
import com.instinct.middleman.relay.RelayConfig

class MainActivity : Activity() {

    private val refresh: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
        }

        findViewById<EditText>(R.id.relayUrl).setText(RelayConfig.url(this))

        findViewById<Button>(R.id.btnSaveUrl).setOnClickListener {
            val value = findViewById<EditText>(R.id.relayUrl).text.toString().trim()
            if (value.isNotEmpty() && !value.startsWith("wss://")) {
                Toast.makeText(this, "العنوان لازم يبدأ بـ wss:// (الاتصال غير المشفّر مرفوض)", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            RelayConfig.saveUrl(this, value)
            Toast.makeText(this, "اتحفظ", Toast.LENGTH_SHORT).show()
            render()
        }
        findViewById<Button>(R.id.btnRole).setOnClickListener { requestAssistantRole() }
        findViewById<Button>(R.id.btnAccess).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnNotif).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Button>(R.id.btnStart).setOnClickListener {
            Arm.save(this, true)
            runCatching { BridgeService.start(this) }
                .onFailure { Toast.makeText(this, "مش قادر أشغل القناة", Toast.LENGTH_SHORT).show() }
            render()
        }
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            Arm.save(this, false)
            runCatching { BridgeService.stop(this) }
            runCatching { ScreenService.instance?.disableSelf() }
            runCatching { NotificationRelayService.instance?.requestUnbind() }
            Toast.makeText(this, "اتوقف", Toast.LENGTH_SHORT).show()
            render()
        }
    }

    override fun onResume() {
        super.onResume()
        State.observe(refresh)
        render()
    }

    override fun onPause() {
        State.forget(refresh)
        super.onPause()
    }

    private fun render() {
        val state = findViewById<TextView>(R.id.statusText)
        state.text = when {
            !State.armed -> "الحالة: متوقف (الإيقاف الفوري شغال)"
            State.connected -> "الحالة: متصل بالوسيط — القناة مفتوحة"
            BridgeService.isRunning -> "الحالة: شغال، بجرب أوصل بالوسيط…"
            else -> "الحالة: جاهز بس القناة مقفولة"
        }

        val perms = findViewById<TextView>(R.id.permText)
        perms.text = buildString {
            append(if (assistantRoleHeld()) "✅ " else "❌ ")
            append("مساعد الجهاز الافتراضي\n")
            append(if (accessibilityOn()) "✅ " else "❌ ")
            append("خدمة قراءة الشاشة\n")
            append(if (notificationAccessOn()) "✅ " else "❌ ")
            append("قراءة الإشعارات")
        }

        val config = RelayConfig.load(this)
        findViewById<TextView>(R.id.addrText).text = when {
            RelayConfig.url(this).isEmpty() -> "الوسيط: محتاج تحدد العنوان فوق"
            config == null -> "الوسيط: العنوان مش صح (لازم يبدأ بـ wss://)"
            else -> "الوسيط: " + config.baseUrl
        }
        findViewById<TextView>(R.id.roomText).text =
            if (config == null) "غرفة الجهاز: —" else "غرفة الجهاز: " + config.roomId
        findViewById<TextView>(R.id.tokenText).text = "كود الاقتران: " + Pairing.code(this)
        findViewById<TextView>(R.id.fpText).text = "بصمة المفتاح: " + keyFingerprint()
        findViewById<TextView>(R.id.lastCmdText).text =
            if (State.currentCommand.isEmpty()) "آخر أمر: —" else "آخر أمر: " + State.currentCommand
    }

    private fun keyFingerprint(): String = runCatching {
        val code = Pairing.code(this)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(com.instinct.middleman.crypto.Box.deriveKey(code).encoded)
        digest.take(8).joinToString(":") { String.format("%02X", it) }
    }.getOrDefault("—")

    private fun requestAssistantRole() {
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
                if (rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
                    Toast.makeText(this, "البرنامج مساعد الجهاز بالفعل", Toast.LENGTH_SHORT).show()
                    return
                }
                startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT), REQ_ROLE)
                return
            }
        }
        runCatching { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
            .onFailure {
                Toast.makeText(this, "افتح الإعدادات واختار البرنامج كمساعد افتراضي", Toast.LENGTH_LONG).show()
            }
    }

    private fun assistantRoleHeld(): Boolean {
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
                return rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)
            }
        }
        val current = Settings.Secure.getString(contentResolver, "voice_interaction_service") ?: return false
        return current.contains(packageName)
    }

    private fun accessibilityOn(): Boolean {
        if (ScreenService.instance != null) return true
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val component = packageName + "/" + ScreenService::class.java.name
        return enabled.split(':').any { it.equals(component, ignoreCase = true) }
    }

    private fun notificationAccessOn(): Boolean {
        if (NotificationRelayService.instance != null) return true
        if (Build.VERSION.SDK_INT < 27) return false
        val nm = getSystemService(NotificationManager::class.java) ?: return false
        return nm.isNotificationListenerAccessGranted(ComponentName(this, NotificationRelayService::class.java))
    }

    companion object {
        private const val REQ_NOTIFICATIONS = 11
        private const val REQ_ROLE = 12
    }
}
