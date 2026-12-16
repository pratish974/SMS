package com.dns.sms.classify

import android.content.ContentResolver
import com.dns.sms.data.MessageMetaDao
import com.dns.sms.data.SenderOverrideDao
import com.dns.sms.data.ThreadMetaDao
import com.dns.sms.sms.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.*
import javax.inject.Inject
import javax.inject.Singleton

data class FolderState(
    /** Visible conversations per folder: archived and blocked removed, pinned first. */
    val byCategory: Map<Category, List<ConversationThread>>,
    /** The folder each conversation belongs to (ignoring individually moved messages). */
    val threadCategory: Map<Long, Category>,
    /** Conversations whose folder the user chose ("Move To"), so "Automatic" can undo it. */
    val overridden: Set<Long>,
    val pinned: Set<Long>,
    /** Unsent text per conversation ("Draft: ..." in the list). */
    val drafts: Map<Long, String> = emptyMap(),
    val muted: Set<Long> = emptySet(),
    val archived: List<ConversationThread>,
    val blocked: List<ConversationThread>,
    /** Conversations the user reported as spam (moved out of their folder; "Not spam" moves them back). */
    val spam: List<ConversationThread> = emptyList(),
    val spamThreads: Set<Long> = emptySet(),
)

/** Live folder contents: provider threads + overrides + moved messages + contacts + pins/archive + blocks. */
@Singleton
class Folders @Inject constructor(
    private val repo: ConversationRepository,
    private val contacts: ContactNames,
    private val overrides: SenderOverrideDao,
    private val metas: MessageMetaDao,
    private val threadMetas: ThreadMetaDao,
    private val blockList: BlockList,
    private val resolver: ContentResolver,
    private val smart: SmartSorter,
    private val spamStore: com.dns.sms.security.SpamStore,
) {
    private data class Inputs(
        val threads: List<ConversationThread>,
        val overrides: Map<String, Category>,
        val moved: Map<Long, List<Category>>,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * One shared computation for every screen (list, conversation, search, archived, blocked):
     * replays the latest state and stops 2 min after the last subscriber leaves.
     */
    private val shared: SharedFlow<FolderState> by lazy {
        // Kept alive 2 minutes after the last screen leaves, so reopening the app (or coming back
        // from another app) shows the inbox instantly instead of reloading it (perf 2026-11-22).
        build().shareIn(scope, SharingStarted.WhileSubscribed(stopTimeoutMillis = 120_000), replay = 1)
    }

    fun observe(): Flow<FolderState> = shared

    /** One thread's last sorting answer, reused while its snippet and sender are unchanged. */
    private class Memo(val snippet: String, val addresses: List<String>, val category: Category, val spam: Boolean)

    private val memo = HashMap<Long, Memo>()
    private var memoGeneration = 0L
    private val contactsTick = java.util.concurrent.atomic.AtomicLong()

    private fun build(): Flow<FolderState> = combine(
        combine(
            repo.observeThreads(),
            overrides.observeAll(),
            metas.observeMoved(),
            spamStore.version
        ) { threads, o, moved, _ ->
            Inputs(
                threads,
                o.associate { it.address to it.category },
                moved.groupBy { it.threadId }.mapValues { (_, v) -> v.mapNotNull { it.category } },
            )
        },
        // A counter, so a contacts change (someone saved) invalidates the cached sorting.
        contacts.changes().map { contactsTick.incrementAndGet() },
        threadMetas.observeAll(),
        blockList.observe(),
        // A newly trained sorting model re-sorts the lists (rare: at most daily, while charging).
        smart.version,
    ) { inputs, contactsVersion, flags, blockedNumbers, modelVersion ->
        smart.load()
        val started = com.dns.sms.util.Perf.now()
        // Sorting and the spam check depend only on a thread's own snippet and sender plus these
        // inputs: when none of them changed, last run's answer is reused, so a new message or a pin
        // re-sorts one thread instead of all of them (3,024 threads: ~250 ms -> ~1 ms).
        val generation = listOf(
            inputs.overrides.hashCode(),
            contactsVersion.hashCode(),
            modelVersion,
            spamStore.version.value,
            blockedNumbers.hashCode()
        )
            .fold(17L) { acc, v -> acc * 31 + v }
        if (generation != memoGeneration) {
            memo.clear(); memoGeneration = generation
        }
        var computed = 0
        val pinned = flags.filter { it.pinned }.map { it.threadId }.toSet()
        val archivedIds = flags.filter { it.archived }.map { it.threadId }.toSet()
        val isBlocked = { t: ConversationThread ->
            !t.isGroup && t.addresses.firstOrNull()?.let { blockList.matches(blockedNumbers, it) } == true
        }

        val byCategory = Category.entries.associateWith { ArrayList<ConversationThread>() }
        val threadCategory = HashMap<Long, Category>()
        val overridden = HashSet<Long>()
        val archived = ArrayList<ConversationThread>()
        val blocked = ArrayList<ConversationThread>()
        val spam = ArrayList<ConversationThread>()
        val seen = HashSet<Long>(inputs.threads.size * 2)
        for (t in inputs.threads) {
            seen += t.id
            val blockedNow = isBlocked(t)
            val m = memo[t.id]?.takeIf { it.snippet == t.snippet && it.addresses == t.addresses } ?: run {
                computed++
                val cat = FolderResolver.threadCategory(
                    t.id,
                    t.addresses,
                    t.snippet,
                    inputs.overrides,
                    contacts::isSavedContact,
                    smart
                )
                // Only the user's own Report spam puts a conversation in Spam, never a guess, and never a
                // saved contact or a sender marked "Not spam" (the spam banner inside still warns).
                val isSpam = !t.isGroup && t.addresses.firstOrNull().orEmpty().let { address ->
                    spamStore.isReported(address) && !contacts.isSavedContact(address) && !spamStore.isNotSpam(address)
                }
                Memo(t.snippet, t.addresses, cat, isSpam).also { memo[t.id] = it }
            }
            val cat = m.category
            threadCategory[t.id] = cat
            if (keyFor(t) in inputs.overrides) overridden += t.id
            when {
                m.spam -> spam += t
                blockedNow -> blocked += t
                t.id in archivedIds -> archived += t
                else -> FolderResolver.folders(cat, inputs.moved[t.id].orEmpty()).forEach { byCategory.getValue(it) += t }
            }
        }
        if (memo.size > seen.size) memo.keys.retainAll(seen)
        com.dns.sms.util.Perf.log("folders: ${inputs.threads.size} threads ($computed re-sorted) in ${com.dns.sms.util.Perf.now() - started} ms")
        FolderState(
            byCategory = byCategory.mapValues { (_, v) -> ThreadList.sort(v, pinned) },
            threadCategory = threadCategory,
            overridden = overridden,
            pinned = pinned,
            drafts = flags.mapNotNull { f -> f.draft?.let { f.threadId to it } }.toMap(),
            muted = flags.filter { it.muted }.map { it.threadId }.toSet(),
            archived = archived,
            blocked = blocked,
            spam = ThreadList.sort(spam, pinned),
            spamThreads = spam.map { it.id }.toSet(),
        )
    }.flowOn(Dispatchers.IO)

    /**
     * Starred messages, newest first, [limit] at a time. Loading every starred message at once
     * built one huge "_id IN (...)" query and failed with 2 lakh stars (perf test 2026-11-21).
     */
    fun observeStarred(limit: Int): Flow<List<Message>> =
        combine(metas.observeStarredPage(limit), resolver.messageChanges()) { stars, _ ->
            com.dns.sms.util.Perf.time("starred page ($limit)") {
                stars.map { it.messageId }.chunked(500).flatMap { repo.loadByIds(it) }.sortedByDescending { it.dateMillis }
            }
        }.flowOn(Dispatchers.IO)

    fun observeStarredCount(): Flow<Int> = metas.observeStarredCount()

    companion object {
        fun keyFor(t: ConversationThread): String =
            if (t.isGroup) SenderKey.ofGroup(t.id) else SenderKey.of(t.addresses.firstOrNull().orEmpty())
    }
}
