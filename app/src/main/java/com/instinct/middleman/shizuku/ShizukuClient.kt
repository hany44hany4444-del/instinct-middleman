package com.instinct.middleman.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The app-side half of Shizuku: is it there, is it running, may we use it, and
 * the binding to the shell process when the answer is yes.
 *
 * Every failure is a value here, not an exception, so the screen and the channel
 * can say in Arabic what exactly is missing.
 */
object ShizukuClient {

    private const val TAG = "ShizukuClient"
    const val PERMISSION_REQUEST = 4713

    enum class State { NOT_INSTALLED, NOT_RUNNING, NEEDS_PERMISSION, DENIED, LIMITED_ADB, READY, TOO_OLD }

    class Status(val state: State, val uid: Int, val version: Int) {
        /** Arabic, ready to show or to send back over the channel. */
        fun message(): String = when (state) {
            State.NOT_INSTALLED ->
                "Shizuku مش متسطّب على التليفون — نزّله من shizuku.rikka.app وسطّبه"
            State.NOT_RUNNING ->
                "Shizuku متسطّب بس مش شغال — افتحه وشغّله (بعد كل ريستارت لازم يتشغّل بكابل أو Wireless debugging)"
            State.NEEDS_PERMISSION ->
                "محتاج إذن Shizuku للبرنامج ده — افتح البرنامج ووافق"
            State.DENIED ->
                "الإذن مرفوض في Shizuku — افتح Shizuku وامنح الإذن للبرنامج"
            State.TOO_OLD ->
                "إصدار Shizuku قديم ($version) — لازم ١١ أو أحدث"
            State.LIMITED_ADB ->
                "Shizuku رافض يمنح الإذن لأن صلاحيات ADB محدودة على الجهاز ده (قيد الشركة المصنّعة). " +
                    "جرّب تشغّل Shizuku بكابل USB بدل الـWireless debugging، أو بـroot لو متاح"
            State.READY ->
                "Shizuku جاهز (uid=$uid)"
        }

        fun asJson(): Map<String, Any> = mapOf(
            "ready" to (state == State.READY),
            "state" to state.name,
            "uid" to uid,
            "version" to version,
            "binderReady" to binderReady,
            "limitedAdb" to (state == State.LIMITED_ADB),
            "serverPatchVersion" to serverPatch,
            "lastError" to lastError,
            "note" to message()
        )
    }

    private var service: IShellService? = null
    private var binding: ServiceConnection? = null
    private var args: Shizuku.UserServiceArgs? = null

    @Volatile
    private var latch: CountDownLatch? = null

    private var permissionListener: Shizuku.OnRequestPermissionResultListener? = null

    @Volatile
    private var binderReady = false

    @Volatile
    private var serverPatch = -1

    /** The last thing that actually went wrong, kept so it can be shown. */
    @Volatile
    var lastError: String = ""
        private set

    /** When the user last asked for the permission, so we can tell "limited" apart. */
    @Volatile
    private var requestedAt = 0L

    private var binderListener: Shizuku.OnBinderReceivedListener? = null

    /** Called once, from the Application, so the binder is tracked from the start. */
    fun init() {
        if (binderListener != null) return
        val listener = Shizuku.OnBinderReceivedListener {
            binderReady = true
            serverPatch = runCatching { Shizuku.getServerPatchVersion() }.getOrDefault(-1)
        }
        binderListener = listener
        runCatching { Shizuku.addBinderReceivedListenerSticky(listener) }
            .onFailure { lastError = it.message ?: it.javaClass.simpleName }
    }

    /** Waits for the binder when Shizuku is still starting, then gives up quietly. */
    private fun awaitBinder(millis: Long): Boolean {
        if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            binderReady = true
            return true
        }
        val deadline = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(150)
            if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
                binderReady = true
                return true
            }
        }
        return false
    }

    fun isInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo("moe.shizuku.manager", 0)
        true
    }.getOrDefault(false)

    fun status(context: Context): Status {
        val installed = isInstalled(context)
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) {
            return Status(if (installed) State.NOT_RUNNING else State.NOT_INSTALLED, -1, 0)
        }
        val version = runCatching { Shizuku.getVersion() }.getOrDefault(0)
        val uid = runCatching { Shizuku.getUid() }.getOrDefault(-1)
        if (runCatching { Shizuku.isPreV11() }.getOrDefault(true)) {
            return Status(State.TOO_OLD, uid, version)
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (granted) return Status(State.READY, uid, version)
        val denied = runCatching { Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)
        if (denied) return Status(State.DENIED, uid, version)
        // We asked, Shizuku is alive, and nothing came back: that is its "ADB
        // permissions are limited" state, where it refuses to grant anything.
        if (requestedAt > 0L && System.currentTimeMillis() - requestedAt > LIMIT_AFTER_MS) {
            return Status(State.LIMITED_ADB, uid, version)
        }
        return Status(State.NEEDS_PERMISSION, uid, version)
    }

    /**
     * Asks Shizuku for the permission. Returns null when the request went out, or
     * the reason it could not, so the screen can say what happened.
     */
    fun requestPermission(context: Context): String? {
        if (!awaitBinder(2000)) {
            val why = if (isInstalled(context)) "Shizuku مش شغال" else "Shizuku مش متسطّب"
            lastError = why
            return why
        }
        return try {
            Shizuku.requestPermission(PERMISSION_REQUEST)
            requestedAt = System.currentTimeMillis()
            lastError = ""
            null
        } catch (t: Throwable) {
            val why = t.message ?: t.javaClass.simpleName
            lastError = why
            why
        }
    }

    /** Watches for the grant for a few seconds; calls back on the main thread. */
    fun awaitPermission(seconds: Int, onResult: (Boolean) -> Unit) {
        Thread({
            val deadline = System.currentTimeMillis() + seconds * 1000L
            var granted = false
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(300)
                granted = runCatching {
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
                if (granted) break
            }
            onResult(granted)
        }, "shizuku-permission-wait").also { it.isDaemon = true }.start()
    }

    fun listenForPermission(onResult: (Boolean) -> Unit) {
        permissionListener?.let { runCatching { Shizuku.removeRequestPermissionResultListener(it) } }
        val listener = Shizuku.OnRequestPermissionResultListener { code, result ->
            if (code == PERMISSION_REQUEST) onResult(result == PackageManager.PERMISSION_GRANTED)
        }
        permissionListener = listener
        runCatching { Shizuku.addRequestPermissionResultListener(listener) }
    }

    /** Binds the shell process; returns null and keeps quiet when it is not possible. */
    private fun bind(context: Context): IShellService? {
        service?.let { return it }
        if (status(context).state != State.READY) return null
        val app = context.applicationContext
        val userArgs = args ?: Shizuku.UserServiceArgs(
            ComponentName(app.packageName, ShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shell")
            .debuggable(false)
            .version(1)
            .also { args = it }

        val gate = CountDownLatch(1)
        latch = gate
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                service = if (binder != null && binder.pingBinder()) {
                    IShellService.Stub.asInterface(binder)
                } else {
                    null
                }
                gate.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
            }
        }
        binding = connection
        return try {
            Shizuku.bindUserService(userArgs, connection)
            if (gate.await(8, TimeUnit.SECONDS)) service else null
        } catch (t: Throwable) {
            Log.w(TAG, "bind failed: ${t.message}")
            null
        }
    }

    fun execText(context: Context, cmd: List<String>): String? {
        val shell = bind(context) ?: return null
        return runCatching { shell.execText(cmd.toTypedArray()) }.getOrNull()
    }

    fun execBytes(context: Context, cmd: List<String>): ByteArray? {
        val shell = bind(context) ?: return null
        return runCatching { shell.execBytes(cmd.toTypedArray()) }.getOrNull()
    }

    /** Called by the kill switch: nothing of ours keeps running under Shizuku. */
    fun release() {
        val userArgs = args
        val connection = binding
        if (userArgs != null && connection != null) {
            runCatching { Shizuku.unbindUserService(userArgs, connection, true) }
        }
        runCatching { service?.destroy() }
        service = null
        binding = null
        permissionListener?.let { runCatching { Shizuku.removeRequestPermissionResultListener(it) } }
        permissionListener = null
    }

    private const val LIMIT_AFTER_MS = 8_000L
}
