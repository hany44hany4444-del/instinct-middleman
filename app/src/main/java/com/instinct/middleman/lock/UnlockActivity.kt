package com.instinct.middleman.lock

import android.app.Activity
import android.app.KeyguardManager
import android.os.Build
import android.os.Bundle

/**
 * The window Android needs in order to dismiss the keyguard on the app's behalf.
 * It shows nothing, says the outcome, and closes.
 */
class UnlockActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        val manager = getSystemService(KeyguardManager::class.java)
        if (manager == null) {
            Keyguard.report(Keyguard.DISMISS_FAILED)
            finish()
            return
        }
        if (!manager.isKeyguardLocked) {
            Keyguard.report(Keyguard.NO_LOCK)
            finish()
            return
        }
        if (manager.isDeviceSecure) {
            Keyguard.report(Keyguard.SECURE_LOCK)
            finish()
            return
        }
        manager.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() {
                Keyguard.report(Keyguard.DISMISSED)
                finish()
            }

            override fun onDismissCancelled() {
                Keyguard.report(Keyguard.DISMISS_FAILED)
                finish()
            }

            override fun onDismissError() {
                Keyguard.report(Keyguard.DISMISS_FAILED)
                finish()
            }
        })
    }
}
