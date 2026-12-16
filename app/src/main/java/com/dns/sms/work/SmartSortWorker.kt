package com.dns.sms.work

import android.content.ContentResolver
import android.content.Context
import android.provider.Telephony
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.dns.sms.classify.SmartLabels
import com.dns.sms.classify.SmartModel
import com.dns.sms.classify.SmartSorter
import com.dns.sms.data.MessageMetaDao
import com.dns.sms.data.ScanState
import com.dns.sms.data.ScanStateDao
import com.dns.sms.data.SenderOverrideDao
import com.dns.sms.sms.ContactNames
import com.dns.sms.sms.DefaultSmsGate
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/**
 * Trains the on-device sorting model ([SmartSorter]) from the user's own inbox. Invisible and cheap:
 * runs only while the phone is charging and idle, at most daily, and skips the work entirely when
 * nothing changed since the last training. Message text is read into memory only; nothing is stored
 * or sent anywhere.
 */
@HiltWorker
class SmartSortWorker @AssistedInject constructor(
    @Assisted ctx: Context,
    @Assisted params: WorkerParameters,
    private val gate: DefaultSmsGate,
    private val resolver: ContentResolver,
    private val overrides: SenderOverrideDao,
    private val metas: MessageMetaDao,
    private val contacts: ContactNames,
    private val state: ScanStateDao,
    private val sorter: SmartSorter,
    private val nano: com.dns.sms.classify.NanoTeacher,
    private val spamStore: com.dns.sms.security.SpamStore,
    private val blockList: com.dns.sms.sms.BlockList,
    private val embedder: com.dns.sms.classify.EmbedTeacher,
) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        if (!gate.isDefaultNow()) return Result.success()
        val senderOverrides = overrides.all().associate { it.address to it.category }
        // Gemini Nano's answers win over the embedding labels for the same message.
        val ai = embedder.labels() + nano.labels()
        val blockedKeys =
            runCatching { blockList.load() }.getOrDefault(emptyList()).map { com.dns.sms.classify.SenderKey.of(it) }
                .toSet()
        val notSpam = spamStore.notSpamKeys()
        val nanoSpam = spamStore.nanoVerdicts()
        val moves =
            metas.moved().filter { it.kind == "sms" }.mapNotNull { m -> m.category?.let { m.messageId to it } }.toMap()

        val messages = ArrayList<SmartLabels.Inbox>()
        runCatching {
            resolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf("_id", "address", "body", "date"),
                null,
                null,
                "_id DESC LIMIT $MAX_MESSAGES",
            )?.use { c ->
                while (c.moveToNext()) messages += SmartLabels.Inbox(
                    c.getLong(0),
                    c.getString(1).orEmpty(),
                    c.getString(2).orEmpty(),
                    c.getLong(3)
                )
            }
        }.onFailure { return Result.success() }

        // Nothing new (same newest message, count and corrections): keep the current model, do no work.
        val fingerprint = listOf(
            SmartModel.FORMAT.toLong(), MODELS_VERSION, messages.size.toLong(), messages.firstOrNull()?.id ?: 0L,
            senderOverrides.hashCode().toLong(), moves.hashCode().toLong(), ai.hashCode().toLong(),
            blockedKeys.hashCode().toLong(), notSpam.hashCode().toLong(), nanoSpam.hashCode().toLong(),
        ).fold(17L) { acc, v -> acc * 31 + v }
        if (state.get(KEY_FINGERPRINT) == fingerprint) return Result.success()

        val examples = SmartLabels.build(messages, senderOverrides, moves, ai, contacts::isSavedContact)
        // Oldest first, so the held-out tenth is spread across time.
        val trained = SmartModel.train(examples.asReversed())
        val spam = SmartModel.trainSpam(
            com.dns.sms.classify.SpamLabels.build(messages, blockedKeys, notSpam, nanoSpam, contacts::isSavedContact)
                .asReversed(),
        )
        // Bills / trips / shows / stays, labelled by the rule parsers (see EventLabels).
        val zone = java.time.ZoneId.systemDefault()
        val event = SmartModel.trainSpam(
            com.dns.sms.classify.EventLabels.build(messages) { m ->
                com.dns.sms.parse.ReminderParser.parse(m.address, m.body, m.date, zone)?.kind
            }.asReversed(),
        )
        sorter.install(trained.model, spam.model, event.model)
        state.put(ScanState(KEY_FINGERPRINT, fingerprint))
        com.dns.sms.util.Perf.log("smartSort: ${trained.examples} examples, accuracy=${trained.accuracy}, used=${trained.model != null}; spam: ${spam.examples} examples, accuracy=${spam.accuracy}, used=${spam.model != null}; events: accuracy=${event.accuracy}, used=${event.model != null}")
        return Result.success()
    }

    companion object {
        private const val PERIODIC = "smart-sort"
        private const val SOON = "smart-sort-soon"
        private const val KEY_FINGERPRINT = "smart_sort_fp"
        private const val MAX_MESSAGES = 20_000

        /** Bump when a model is added or its labels change, so the next run retrains. */
        private const val MODELS_VERSION = 3L

        private val quiet = Constraints.Builder()
            .setRequiresCharging(true)
            .setRequiresDeviceIdle(true)
            .setRequiresBatteryNotLow(true)
            .build()

        /** Daily, only while charging and idle. Safe to call on every start. */
        fun schedule(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SmartSortWorker>(1, TimeUnit.DAYS).setConstraints(quiet).build(),
            )
        }

        /** After a "Move To": learn from it at the next charge-and-idle window (not right away). */
        fun learnSoon(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                SOON, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<SmartSortWorker>().setConstraints(quiet).build(),
            )
        }
    }
}
