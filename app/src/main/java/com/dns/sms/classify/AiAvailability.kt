package com.dns.sms.classify

import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether Google's on-device AI (Android AICore: Gemini Nano, EmbeddingGemma) can be used right now.
 *
 * Checked before any ML Kit call: AICore must be installed and enabled, and battery saver off. When
 * it isn't, every AI step is skipped and the app's own on-phone code does the work (rules, the
 * learned sorting and spam models, the parsers). A model that AICore reports as unavailable is
 * remembered for [UNAVAILABLE_TTL_MS], so phones without Gemini Nano never ask again on each new
 * message or conversation. Cheap: a package lookup, no binder call into AICore.
 */
@Singleton
class AiAvailability @Inject constructor(@param:ApplicationContext private val ctx: Context) {
    @Volatile
    private var unavailableUntil = 0L

    /** AICore installed, enabled and not in battery saver, and not recently reported unavailable. */
    fun usable(now: Long = System.currentTimeMillis()): Boolean {
        if (now < unavailableUntil) return false
        if (ctx.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) return false
        return aiCoreEnabled()
    }

    /** AICore said the feature is unavailable (device not supported, disabled, or not downloadable). */
    fun markUnavailable(now: Long = System.currentTimeMillis()) {
        unavailableUntil = now + UNAVAILABLE_TTL_MS
    }

    private fun aiCoreEnabled(): Boolean = try {
        ctx.packageManager.getApplicationInfo(AICORE_PACKAGE, 0).enabled
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: RuntimeException) {
        false
    }

    companion object {
        const val AICORE_PACKAGE = "com.google.android.aicore"
        const val UNAVAILABLE_TTL_MS = 24L * 60 * 60 * 1000
    }
}
