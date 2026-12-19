package com.instinct.middleman.ui

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
import com.instinct.middleman.overlay.OverlayBridge
import com.instinct.middleman.overlay.OverlayService
import com.instinct.middleman.relay.RelayConfig

/**
 * The setup screen. Four steps, in the order Android and ColorOS require, each
 * with a button that opens the exact system page. Every step shows its state, and
 * the banner says what is still missing, so nothing fails silently.
 */
class MainActivity : Activity() {

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    // State changes arrive from the relay and the command workers, never from the
    // UI thread, so every redraw is posted instead of touched in place.
    private val refresh: () -> Unit = { handler.post { render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val wanted = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            wanted.add(Manifest.permission.RECORD_AUDIO)
        }
        if (wanted.isNotEmpty()) {
            requestPermissions(wanted.toTypedArray(), REQ_NOTIFICATIONS)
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

        findViewById<Button>(R.id.btnCopyCode).setOnClickListener { copyCode() }
        findViewById<Button>(R.id.btnShowQr).setOnClickListener { showQr() }
        findViewById<Button>(R.id.btnRotateCode).setOnClickListener { rotatePairing() }
        findViewById<Button>(R.id.btnReconnect).setOnClickListener {
            BridgeService.restart(this)
            Toast.makeText(this, "بجرب أوصل تاني…", Toast.LENGTH_SHORT).show()
            render()
        }

        findViewById<Button>(R.id.btnStep1).setOnClickListener { openAppInfo() }
        findViewById<Button>(R.id.btnStep5).setOnClickListener { openOverlaySettings() }
        findViewById<Button>(R.id.btnStep6).setOnClickListener { askBatteryExemption() }
        val emui = isEmui()
        findViewById<android.view.View>(R.id.emuiBox).visibility =
            if (emui) android.view.View.VISIBLE else android.view.View.GONE
        findViewById<Button>(R.id.btnEmuiStartup).setOnClickListener { openStartupManager() }
        findViewById<Button>(R.id.btnEmuiAppInfo).setOnClickListener { openAppInfo() }
        findViewById<Button>(R.id.btnKeepAwakePerm).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:$packageName")
            )
            runCatching { startActivity(intent) }.onFailure { toastSettings() }
        }
        findViewById<Button>(R.id.btnShizukuPerm).setOnClickListener {
            val client = com.instinct.middleman.shizuku.ShizukuClient
            client.listenForPermission { granted ->
                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (granted) "الإذن اتقبل" else "الإذن اترفض",
                        Toast.LENGTH_SHORT
                    ).show()
                    render()
                }
            }
            val error = client.requestPermission(this)
            if (error != null) {
                Toast.makeText(this, error, Toast.LENGTH_LONG).show()
            } else {
                client.awaitPermission(10) { granted ->
                    runOnUiThread {
                        if (!granted) {
                            Toast.makeText(this, client.status(this).message(), Toast.LENGTH_LONG).show()
                        }
                        render()
                    }
                }
            }
        }
        findViewById<Button>(R.id.btnShizukuOpen).setOnClickListener {
            val open = packageManager.getLaunchIntentForPackage("moe.shizuku.manager")
            if (open == null) {
                Toast.makeText(this, "Shizuku مش متسطّب", Toast.LENGTH_SHORT).show()
            } else {
                runCatching { startActivity(open) }
            }
        }
        findViewById<TextView>(R.id.warnText).setOnClickListener {
            BridgeService.start(this)
            render()
        }
        findViewById<Button>(R.id.btnOverlay).setOnClickListener {
            if (OverlayBridge.isShowing()) {
                startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_HIDE))
                Toast.makeText(this, "اتخفت", Toast.LENGTH_SHORT).show()
            } else {
                OverlayService.start(this, showPanel = false)
                Toast.makeText(this, "شغالة — هتلاقي الدايرة على الشمال", Toast.LENGTH_SHORT).show()
            }
            render()
        }
        findViewById<Button>(R.id.btnStep2).setOnClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                .onFailure { toastSettings() }
        }
        findViewById<Button>(R.id.btnStep3).setOnClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                .onFailure { toastSettings() }
        }
        findViewById<Button>(R.id.btnStep4).setOnClickListener { requestAssistantRole() }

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
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onPause() {
        State.forget(refresh)
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    private fun render() {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            handler.post { render() }
            return
        }
        val accessibility = accessibilityOn()
        val notifications = notificationAccessOn()
        val assistant = assistantRoleHeld()

        val missing = mutableListOf<String>()
        if (!accessibility) missing.add("خدمة قراءة الشاشة")
        if (!notifications) missing.add("الوصول للإشعارات")
        if (!assistant) missing.add("تعيينه مساعد الجهاز")

        val banner = findViewById<TextView>(R.id.bannerText)
        banner.text = when {
            !State.armed -> getString(R.string.banner_stopped)
            missing.isEmpty() -> getString(R.string.banner_all_ready)
            else -> getString(R.string.banner_missing_prefix) + missing.joinToString("، ")
        }

        showStatus()
        showTimes()

        val state = findViewById<TextView>(R.id.statusText)
        state.text = when {
            !State.armed -> "القناة: متوقفة"
            State.connected -> "القناة: متصلة بالوسيط"
            BridgeService.isRunning -> "القناة: شغالة، بجرب أوصل بالوسيط…"
            else -> "القناة: مقفولة — اضغط «تشغيل القناة»"
        }

        // Step 1 has no readable system flag of its own: it is the gate that lets
        // steps 2 and 3 be granted at all, so it counts as done once either works.
        markStep(R.id.step1State, R.string.step1_title, accessibility || notifications || assistant)
        markStep(R.id.step2State, R.string.step2_title, accessibility)
        findViewById<TextView>(R.id.step2Help).text =
            getString(R.string.step2_help, getString(R.string.accessibility_label))
        findViewById<TextView>(R.id.step3Help).text =
            getString(R.string.step3_help, getString(R.string.app_name))
        markStep(R.id.step3State, R.string.step3_title, notifications)
        markStep(R.id.step4State, R.string.step4_title, assistant)
        markStep(R.id.step5State, R.string.step5_title, android.provider.Settings.canDrawOverlays(this))
        markStep(R.id.step6State, R.string.step6_title, batteryUnrestricted())
        val shizuku = com.instinct.middleman.shizuku.ShizukuClient.status(this)
        markStep(R.id.step7State, R.string.step7_title,
            shizuku.state == com.instinct.middleman.shizuku.ShizukuClient.State.READY)
        findViewById<TextView>(R.id.shizukuNote).text = shizuku.message()
        findViewById<TextView>(R.id.rotateSuggest).visibility =
            if (Pairing.needsRotation(this)) android.view.View.VISIBLE else android.view.View.GONE
        findViewById<TextView>(R.id.warnText).visibility =
            if (State.armed && !BridgeService.isRunning) android.view.View.VISIBLE
            else android.view.View.GONE
        findViewById<Button>(R.id.btnOverlay).text =
            if (OverlayBridge.isShowing()) getString(R.string.btn_overlay_off) else getString(R.string.btn_overlay_on)

        val config = RelayConfig.load(this)
        findViewById<TextView>(R.id.addrText).text = when {
            RelayConfig.url(this).isEmpty() -> "الوسيط: محتاج تحدد العنوان فوق"
            config == null -> "الوسيط: العنوان مش صح (لازم يبدأ بـ wss://)"
            else -> "الوسيط: " + config.baseUrl
        }
        findViewById<TextView>(R.id.roomText).text =
            if (config == null) "غرفة الجهاز: —" else "غرفة الجهاز: " + config.roomId
        val code = Pairing.code(this)
        val parts = code.split(".", limit = 2)
        findViewById<TextView>(R.id.codeSaltText).text =
            getString(R.string.code_salt_prefix) + parts.getOrElse(0) { code }
        findViewById<TextView>(R.id.codeSecretText).text =
            getString(R.string.code_secret_prefix) + parts.getOrElse(1) { "" }
        findViewById<TextView>(R.id.lastCmdText).text =
            if (State.currentCommand.isEmpty()) "آخر أمر: —" else "آخر أمر: " + State.currentCommand
    }

    private fun showStatus() {
        val dot = findViewById<android.view.View>(R.id.statusDot)
        val big = findViewById<TextView>(R.id.statusBig)
        when {
            !State.armed || !BridgeService.isRunning -> {
                dot.setBackgroundResource(R.drawable.dot_red)
                big.text = getString(R.string.status_stopped)
            }
            State.connected -> {
                dot.setBackgroundResource(R.drawable.dot_green)
                big.text = getString(R.string.status_connected)
            }
            else -> {
                dot.setBackgroundResource(R.drawable.dot_yellow)
                big.text = getString(R.string.status_trying)
            }
        }
    }

    private fun showTimes() {
        val fmt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
        val connect = State.lastConnectedAt
        findViewById<TextView>(R.id.lastConnectText).text = "آخر اتصال: " +
            if (connect == 0L) getString(R.string.never) else fmt.format(java.util.Date(connect))
        val command = State.lastCommandAt
        val what = State.currentCommand
        findViewById<TextView>(R.id.lastCommandText).text = "آخر أمر: " +
            if (command == 0L || what.isEmpty()) getString(R.string.never)
            else fmt.format(java.util.Date(command)) + " — " + what
    }

    /** Keeps the times honest while the screen is open. */
    private val ticker = object : Runnable {
        override fun run() {
            showStatus()
            showTimes()
            handler.postDelayed(this, 1000L)
        }
    }

    private fun markStep(viewId: Int, titleId: Int, done: Boolean) {
        val state = if (done) getString(R.string.state_on) else getString(R.string.state_off)
        findViewById<TextView>(viewId).text = getString(titleId) + " — " + state
    }

    private fun copyCode() {
        val code = Pairing.code(this)
        val clipboard = getSystemService(ClipboardManager::class.java)
        if (clipboard == null) {
            Toast.makeText(this, "مش قادر أفتح الحافظة", Toast.LENGTH_SHORT).show()
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("instinct pairing code", code))
        Toast.makeText(this, getString(R.string.copied), Toast.LENGTH_SHORT).show()
    }

    private fun showQr() {
        val grid = com.instinct.middleman.qr.QrCode.encode(Pairing.code(this))
        if (grid == null) {
            Toast.makeText(this, getString(R.string.qr_unavailable), Toast.LENGTH_SHORT).show()
            return
        }
        val image = android.widget.ImageView(this)
        image.setImageBitmap(com.instinct.middleman.qr.QrBitmap.render(grid))
        val help = TextView(this).apply {
            text = getString(R.string.qr_help)
            setPadding(24, 24, 24, 0)
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(image)
            addView(help)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.qr_title))
            .setView(box)
            .setPositiveButton("تمام", null)
            .show()
    }

    /**
     * A new salt and a new secret: the room and the key both change, so a code
     * that leaked stops working the moment the channel reconnects.
     */
    private fun rotatePairing() {
        Pairing.rotate(this)
        BridgeService.restart(this)
        Toast.makeText(this, getString(R.string.rotated), Toast.LENGTH_LONG).show()
        render()
    }

    /** Huawei and Honor ROMs stop foreground services after the screen locks. */
    private fun isEmui(): Boolean {
        val maker = (android.os.Build.MANUFACTURER + " " + android.os.Build.BRAND).lowercase()
        return maker.contains("huawei") || maker.contains("honor")
    }

    private fun openStartupManager() {
        val intents = listOf(
            ComponentName(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
            ),
            ComponentName(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.optimize.process.ProtectActivity"
            )
        )
        for (component in intents) {
            val intent = android.content.Intent().setComponent(component)
            if (runCatching { startActivity(intent) }.isSuccess) return
        }
        openAppInfo()
    }

    private fun batteryUnrestricted(): Boolean {
        val pm = getSystemService(android.os.PowerManager::class.java) ?: return true
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun askBatteryExemption() {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName")
        )
        runCatching { startActivity(direct) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure { toastSettings() }
        }
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        runCatching { startActivity(intent) }.onFailure { toastSettings() }
    }

    private fun openAppInfo() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.parse("package:$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }.onFailure { toastSettings() }
        Toast.makeText(
            this,
            "من معلومات التطبيق: النقط الثلاثة فوق يمين ← «السماح بالإعدادات المقيدة»",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun toastSettings() {
        Toast.makeText(this, "افتح الإعدادات يدويًا واختار البرنامج", Toast.LENGTH_LONG).show()
    }

    private fun requestAssistantRole() {
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
                if (rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
                    Toast.makeText(this, "البرنامج مساعد الجهاز بالفعل", Toast.LENGTH_SHORT).show()
                    return
                }
                runCatching {
                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT), REQ_ROLE)
                }.onFailure { toastSettings() }
                return
            }
        }
        runCatching { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
            .onFailure { toastSettings() }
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
