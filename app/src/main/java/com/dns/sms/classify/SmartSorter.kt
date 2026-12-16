package com.dns.sms.classify

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Holds the on-device sorting model ([SmartModel]) for the rules' unclear cases. Silent: no UI,
 * no network. The model file lives in no-backup storage (rebuilt on a new phone, never in Drive
 * backups) and holds only hashed feature weights, no message text.
 */
@Singleton
class SmartSorter @Inject constructor(@param:ApplicationContext private val ctx: Context) : SmartGuess {
    private val file get() = File(ctx.noBackupFilesDir, FILE)
    private val spamFile get() = File(ctx.noBackupFilesDir, SPAM_FILE)
    private val eventFile get() = File(ctx.noBackupFilesDir, EVENT_FILE)
    @Volatile
    private var eventModel: SmartModel? = null

    @Volatile
    private var guessFn: SmartGuess? = null
    @Volatile
    private var spamModel: SmartModel? = null
    @Volatile
    private var loaded = false
    private val changes = MutableStateFlow(0)

    /** Bumps when a new model is installed, so the folder lists re-sort. */
    val version: StateFlow<Int> = changes.asStateFlow()

    /** Reads the saved model once (call off the main thread; about 400 KB). */
    fun load() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            guessFn = runCatching {
                file.takeIf { it.exists() }?.readBytes()?.let(SmartModel::fromBytes)?.takeIf { !it.isSpamModel }
                    ?.asGuess()
            }.getOrNull()
            spamModel = runCatching {
                spamFile.takeIf { it.exists() }?.readBytes()?.let(SmartModel::fromBytes)?.takeIf { it.isSpamModel }
            }.getOrNull()
            eventModel = runCatching {
                eventFile.takeIf { it.exists() }?.readBytes()?.let(SmartModel::fromBytes)?.takeIf { it.isSpamModel }
            }.getOrNull()
            loaded = true
        }
    }

    override fun guess(sender: String, body: String): Category? {
        if (!loaded) load()
        return guessFn?.guess(sender, body)
    }

    /** Probability that a message is spam, from the learned spam model; null while there is none. */
    fun spamProbability(sender: String, body: String): Float? {
        if (!loaded) load()
        return spamModel?.let { runCatching { it.spamProbability(sender, body) }.getOrNull() }
    }

    /** Probability that an SMS is a bill / trip / show / stay (yes-no model); null while there is none. */
    fun eventProbability(sender: String, body: String): Float? {
        if (!loaded) load()
        return eventModel?.let { runCatching { it.spamProbability(sender, body) }.getOrNull() }
    }

    /** Installs new models (or removes them when null). Written atomically. */
    fun install(model: SmartModel?, spam: SmartModel? = spamModel, event: SmartModel? = eventModel) {
        synchronized(this) {
            write(file, model)
            write(spamFile, spam)
            write(eventFile, event)
            eventModel = event
            guessFn = model?.asGuess()
            spamModel = spam
            loaded = true
        }
        changes.value++
    }

    private fun write(target: File, model: SmartModel?) {
        if (model == null) {
            target.delete(); return
        }
        val tmp = File(ctx.noBackupFilesDir, "${target.name}.tmp")
        tmp.writeBytes(model.toBytes())
        tmp.renameTo(target)
    }

    private companion object {
        const val FILE = "smart_sort.bin"
        const val SPAM_FILE = "smart_spam.bin"
        const val EVENT_FILE = "smart_event.bin"
    }
}
