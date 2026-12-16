package com.dns.sms.util

import android.os.SystemClock
import android.util.Log

/**
 * Timing logs for performance testing (tag "Perf"), debug builds only: release builds compile the
 * no-op twin in src/release. Logs counts and milliseconds only, never message content.
 */
object Perf {
    const val ENABLED = true

    @Volatile
    var folderSwitchStartedAt = 0L

    fun now(): Long = SystemClock.elapsedRealtime()

    fun log(msg: String) {
        Log.w("Perf", msg)
    }

    inline fun <T> time(label: String, block: () -> T): T {
        val start = now()
        val r = block()
        log("$label: ${now() - start} ms")
        return r
    }
}
