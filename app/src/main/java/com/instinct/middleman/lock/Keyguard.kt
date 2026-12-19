package com.instinct.middleman.lock

import android.content.Context
import android.content.Intent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Dismisses a lock screen that has nothing secret on it.
 *
 * Android only lets an app do this when the device has no PIN, pattern, password
 * or biometric enrolled; with one of those the keyguard can only be opened by the
 * person. That case is reported as a clear sentence, not as a silent failure.
 */
object Keyguard {

    const val NO_LOCK = "الشاشة مش مقفولة أصلًا"
    const val SECURE_LOCK =
        "القفل برقم أو بصمة — لازم تشيله من إعدادات التليفون (شاشة القفل) عشان البرنامج يقدر يفتحها"
    const val DISMISSED = "القفل اتفتح"
    const val DISMISS_FAILED = "أندرويد رفض فتح القفل"

    @Volatile
    var lastResult: String = ""

    /**
     * Asks the system to dismiss the keyguard and waits for the answer. Runs on a
     * worker thread; the activity reports back through [report].
     */
    fun request(context: Context, seconds: Long = 5): String {
        val latch = CountDownLatch(1)
        gate = latch
        val intent = Intent(context, UnlockActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure {
                lastResult = "مش قادر أفتح شاشة القفل: ${it.message ?: it.javaClass.simpleName}"
                return lastResult
            }
        latch.await(seconds, TimeUnit.SECONDS)
        return lastResult
    }

    fun report(result: String) {
        lastResult = result
        gate?.countDown()
    }

    @Volatile
    private var gate: CountDownLatch? = null
}
