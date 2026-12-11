package com.dns.sms.util

/** Release twin of the debug-only timing logs (src/debug): does nothing and compiles away. */
object Perf {
    const val ENABLED = false

    @Suppress("UNUSED_PARAMETER")
    var folderSwitchStartedAt: Long
        get() = 0L
        set(value) {}

    @Suppress("NOTHING_TO_INLINE")
    inline fun now(): Long = 0L

    @Suppress("NOTHING_TO_INLINE", "UNUSED_PARAMETER")
    inline fun log(msg: String) {
    }

    @Suppress("UNUSED_PARAMETER")
    inline fun <T> time(label: String, block: () -> T): T = block()
}
