package com.dns.sms.parse

import android.content.ContentResolver
import android.provider.Telephony
import androidx.room.withTransaction
import com.dns.sms.data.AppDatabase
import com.dns.sms.data.ScanState
import com.dns.sms.data.ScanStateDao
import com.dns.sms.send.StatusMapper
import com.dns.sms.sms.DefaultSmsGate
import javax.inject.Inject
import javax.inject.Singleton

/** One SMS handed to the processors; [inbox] is false for sent and other outgoing messages. */
data class ScannedSms(val id: Long, val threadId: Long, val address: String, val body: String, val date: Long, val inbox: Boolean = true)

/** A parser stage (finance, reminders, orders). Must be idempotent: the same SMS may be seen twice. */
interface MessageProcessor {
    /** Stable name for this stage's scan progress (kept across releases; not the class name, which R8 renames). */
    val key: String

    /** Bump to make the scanner rebuild this stage (only this one) from the whole inbox. */
    val version: Int
    /** False for processors that also want sent messages (the search index); parsers stay inbox-only. */
    val inboxOnly: Boolean get() = true
    suspend fun process(sms: ScannedSms)

    /** Whole batch inside one transaction; processors may override to write in bulk. */
    suspend fun processBatch(batch: List<ScannedSms>) {
        for (sms in batch) runCatching { process(sms) }.onFailure { com.dns.sms.util.Perf.log("$key: SMS ${sms.id} failed: $it") }
    }

    /** Called once before a scan starts (drop caches). */
    suspend fun onScanStart() {}

    /** Called after each batch (flush deferred work). */
    suspend fun onBatchDone() {}
    suspend fun clear()

    /** Called once a rebuild (after [clear]) has read the whole inbox, e.g. to compact. */
    suspend fun afterRebuild() {}
}

/**
 * Feeds new SMS to every [MessageProcessor], resuming from the last id it saw.
 * Each processor is wrapped: one bad message or parser can never stop the scan.
 */
@Singleton
class SmsScanner @Inject constructor(
    private val resolver: ContentResolver,
    private val gate: DefaultSmsGate,
    private val db: AppDatabase,
    private val state: ScanStateDao,
    private val processors: Set<@JvmSuppressWildcards MessageProcessor>,
) {
    private val progressState = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)

    /** 0-99 while the very first scan runs (the "Organizing your messages" screen); null otherwise. */
    val firstScanProgress: kotlinx.coroutines.flow.StateFlow<Int?> = progressState

    suspend fun scan(full: Boolean) {
        if (!gate.isDefaultNow()) return
        // Each stage keeps its own version and progress, so bumping one parser rebuilds only that
        // parser. (One shared version used to clear everything, including a search index of every SMS:
        // on a large inbox that DELETE alone outlasted the SMS receiver's time limit, the process was
        // killed, and the scan restarted the clear forever.)
        val upTo = HashMap<MessageProcessor, Long>()
        val rebuilt = ArrayList<MessageProcessor>()
        val legacyLastId = state.get(KEY_LAST_ID) ?: 0
        // Builds before per-stage state kept one combined version and a shared last id.
        val legacy = state.get(KEY_VERSION)
        val combinedNow = processors.sumOf { it.version * 31 }.toLong() + processors.size
        for (p in processors) {
            val versionKey = versionKey(p)
            val lastKey = lastIdKey(p)
            val storedVersion = state.get(versionKey)
            val stored = storedVersion ?: when (legacy) {
                LEGACY_V1_VERSION -> 1L // every stage at version 1, up to the shared last id
                combinedNow -> p.version.toLong()
                else -> -1L
            }
            val storedLast = state.get(lastKey)
            var last = storedLast ?: legacyLastId
            val rebuild = full || stored != p.version.toLong()
            if (rebuild) {
                state.put(ScanState(versionKey, -1)) // a kill mid-clear leaves it marked stale
                runCatching { p.clear() }
                rebuilt += p
                last = 0
                if (!p.inboxOnly) state.put(ScanState(KEY_INDEX_READY, 0)) // search falls back to LIKE
            }
            // Steady state writes nothing here: only a rebuild or the first per-stage run does.
            if (rebuild || storedLast != last) state.put(ScanState(lastKey, last))
            if (rebuild || storedVersion == null) state.put(ScanState(versionKey, p.version.toLong()))
            upTo[p] = last
        }
        processors.forEach { runCatching { it.onScanStart() } }
        var lastId = upTo.values.minOrNull() ?: 0
        val started = com.dns.sms.util.Perf.now()
        var scanned = 0
        // Only the first scan reports progress: counting the inbox on every incoming SMS would be waste.
        val total = if (hasCompletedOnce()) 0 else countAfter(lastId)
        if (total > 0) progressState.value = 0
        try {
            while (gate.isDefaultNow()) {
            val batch = readBatch(lastId)
            if (batch.isEmpty()) break
            lastId = batch.last().id
            // One transaction per batch: a commit (disk sync) per SMS made the first scan take minutes.
                val inbox = batch.filter { it.inbox }
            db.withTransaction {
                processors.forEach { p ->
                    val done = upTo.getValue(p)
                    if (done >= lastId) return@forEach
                    val all = if (p.inboxOnly) inbox else batch
                    // Only a stage that was ahead of the others (rare) needs its own copy.
                    val mine = if (done < batch.first().id) all else all.filter { it.id > done }
                    runCatching {
                        p.processBatch(mine)
                        p.onBatchDone()
                    }
                    upTo[p] = lastId
                    state.put(ScanState(lastIdKey(p), lastId))
                }
            }
            scanned += batch.size
            if (total > 0) progressState.value = (scanned * 100 / total).coerceAtMost(99)
            com.dns.sms.util.Perf.log("scan batch: ${batch.size} SMS up to id $lastId, $scanned so far")
            }
        } finally {
            progressState.value = null
        }
        com.dns.sms.util.Perf.log("scan(full=$full): $scanned SMS in ${com.dns.sms.util.Perf.now() - started} ms")
        state.put(ScanState(KEY_DONE_AT, System.currentTimeMillis()))
        state.put(ScanState(KEY_INDEX_READY, 1))
        // A rebuild frees most of the old data's pages, but SQLite keeps the file at its largest size
        // until VACUUM: reclaim it once, here in the background, rather than on every scan.
        if (rebuilt.isNotEmpty() && gate.isDefaultNow()) {
            rebuilt.forEach { p -> runCatching { com.dns.sms.util.Perf.time(p.key) { p.afterRebuild() } } }
            runCatching {
                com.dns.sms.util.Perf.time("vacuum") {
                    val sql = db.openHelper.writableDatabase
                    sql.execSQL("VACUUM")
                    // VACUUM goes through the write-ahead log, which would otherwise stay as big as the database.
                    sql.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
                }
            }
        }
    }

    private fun versionKey(p: MessageProcessor) = "$KEY_VERSION:${p.key}"
    private fun lastIdKey(p: MessageProcessor) = "$KEY_LAST_ID:${p.key}"

    suspend fun hasCompletedOnce(): Boolean = (state.get(KEY_DONE_AT) ?: 0) > 0

    private fun countAfter(afterId: Long): Int = runCatching {
        resolver.query(Telephony.Sms.CONTENT_URI, arrayOf("_id"), "_id > ?", arrayOf(afterId.toString()), null)
            ?.use { it.count }
    }.getOrNull() ?: 0

    private fun readBatch(afterId: Long): List<ScannedSms> = runCatching {
        resolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf("_id", "thread_id", "address", "body", "date", "type"),
            "_id > ?", arrayOf(afterId.toString()), "_id ASC LIMIT $BATCH",
        )?.use { c ->
            buildList {
                while (c.moveToNext()) add(ScannedSms(c.getLong(0), c.getLong(1), c.getString(2).orEmpty(), c.getString(3).orEmpty(), c.getLong(4), c.getInt(5) == StatusMapper.SMS_INBOX))
            }
        }
    }.getOrNull().orEmpty()

    companion object {
        private const val BATCH = 2000
        private const val KEY_LAST_ID = "scan_last_sms_id"
        private const val KEY_VERSION = "scan_version"
        const val KEY_DONE_AT = "scan_done_at"

        /** The shared version written by builds before per-stage versions: four stages, all version 1. */
        private const val LEGACY_V1_VERSION = 4L * 31 + 4

        /** 1 once the search index covers every SMS; 0 while a full rebuild runs. */
        const val KEY_INDEX_READY = "search_index_ready"
    }
}
