package com.dns.sms.security

import android.content.Context
import com.dns.sms.classify.SenderKey
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The user's "Not spam" and "Report spam" senders and Gemini Nano's spam answers (message id -> yes/no). Small files in
 * no-backup storage: sender keys and ids only, never message text.
 */
@Singleton
class SpamStore @Inject constructor(@param:ApplicationContext private val ctx: Context) {
    private val notSpamFile get() = File(ctx.noBackupFilesDir, "not_spam.txt")
    private val nanoFile get() = File(ctx.noBackupFilesDir, "ai_spam.txt")
    private val reportedFile get() = File(ctx.noBackupFilesDir, "reported_spam.txt")

    @Volatile
    private var notSpam: Set<String>? = null
    @Volatile
    private var nano: Map<Long, Boolean>? = null

    @Volatile
    private var reported: Set<String>? = null
    private val changes = MutableStateFlow(0)

    /** Bumps on every change, so lists and banners update. */
    val version: StateFlow<Int> = changes.asStateFlow()

    fun isNotSpam(address: String): Boolean = SenderKey.of(address) in notSpamKeys()

    fun notSpamKeys(): Set<String> = notSpam ?: synchronized(this) {
        notSpam ?: runCatching { notSpamFile.takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }?.toSet() }
            .getOrNull().orEmpty().also { notSpam = it }
    }

    fun markNotSpam(address: String) = synchronized(this) {
        val key = SenderKey.of(address)
        // "Not spam" also takes the sender out of the Spam list (back to its folder).
        if (key in reportedKeys()) {
            val left = reportedKeys() - key
            runCatching { reportedFile.writeText(left.joinToString("") { "$it\n" }) }
            reported = left
            changes.value++
        }
        if (key in notSpamKeys()) return@synchronized
        runCatching { notSpamFile.appendText("$key\n") }
        notSpam = notSpamKeys() + key
        changes.value++
    }

    /** Senders the user reported as spam: the only conversations the Spam list shows. */
    fun isReported(address: String): Boolean = SenderKey.of(address) in reportedKeys()

    private fun reportedKeys(): Set<String> = reported ?: synchronized(this) {
        reported ?: runCatching {
            reportedFile.takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }?.toSet()
        }
            .getOrNull().orEmpty().also { reported = it }
    }

    fun markReported(address: String) = synchronized(this) {
        val key = SenderKey.of(address)
        if (key in reportedKeys()) return@synchronized
        runCatching { reportedFile.appendText("$key\n") }
        reported = reportedKeys() + key
        changes.value++
    }

    /** Undo "Not spam" (e.g. when the user later reports the sender). */
    fun clearNotSpam(address: String) = synchronized(this) {
        val key = SenderKey.of(address)
        if (key !in notSpamKeys()) return@synchronized
        val left = notSpamKeys() - key
        runCatching { notSpamFile.writeText(left.joinToString("") { "$it\n" }) }
        notSpam = left
        changes.value++
    }

    fun nanoVerdicts(): Map<Long, Boolean> = nano ?: synchronized(this) {
        nano ?: runCatching {
            nanoFile.takeIf { it.exists() }?.readLines()?.mapNotNull { line ->
                val (id, v) = line.split(',').takeIf { it.size == 2 } ?: return@mapNotNull null
                id.toLongOrNull()?.let { it to (v == "1") }
            }?.toMap()
        }.getOrNull().orEmpty().also { nano = it }
    }

    fun putNano(messageId: Long, spam: Boolean) = synchronized(this) {
        runCatching { nanoFile.appendText("$messageId,${if (spam) 1 else 0}\n") }
        nano = nanoVerdicts() + (messageId to spam)
        changes.value++
    }
}
