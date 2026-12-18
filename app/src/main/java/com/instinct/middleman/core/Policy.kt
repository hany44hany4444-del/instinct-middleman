package com.instinct.middleman.core

/**
 * What this app will not do, by construction:
 *  - there is no screenshot command, no MediaProjection, no screen recording;
 *  - there is no audio/video capture;
 *  - no command uploads anything to a third-party server: the only network
 *    peer is the paired client on the encrypted channel;
 *  - no credentials are stored; password fields are redacted when the screen
 *    is read.
 *
 * This file holds the parts that are checked at runtime.
 */
object Policy {

    /** Packages this build refuses to drive, even if a command asks. */
    private val blockedPackages = setOf(
        "com.android.settings" // settings changes must be made by the user, not by a command
    )

    fun assertPackageAllowed(pkg: String) {
        if (pkg in blockedPackages) {
            throw CommandException("package '$pkg' is blocked by policy")
        }
    }

    fun assertArmed() {
        if (!State.armed) {
            throw CommandException("stopped by the user")
        }
    }
}

class CommandException(message: String) : Exception(message)
