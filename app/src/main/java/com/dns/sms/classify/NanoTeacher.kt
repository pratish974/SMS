package com.dns.sms.classify

import android.content.ContentResolver
import android.content.Context
import android.provider.Telephony
import com.dns.sms.data.SenderOverrideDao
import com.dns.sms.sms.ContactNames
import com.dns.sms.sms.DefaultSmsGate
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds

/**
 * Gemini Nano (Android AICore, on the phone) as a quiet "teacher" for the sorting model.
 *
 * AICore only serves apps that are on screen, so this runs only while the app is open: a few unclear
 * messages (no rule decided them) per visit, at most every [MIN_GAP_MS]. Its answers are saved as
 * message id + folder only (no text) and become training labels for [SmartModel] at the next
 * charge-and-idle training; nothing on screen changes while the user looks at it.
 *
 * On phones without Gemini Nano this does nothing. If the model can be downloaded, Android downloads
 * it once (AICore's own download; the app never sends message text anywhere). Skipped in battery saver.
 */
@Singleton
class NanoTeacher @Inject constructor(
    @param:ApplicationContext private val ctx: Context,
    private val resolver: ContentResolver,
    private val overrides: SenderOverrideDao,
    private val contacts: ContactNames,
    private val gate: DefaultSmsGate,
    private val reminders: com.dns.sms.data.ReminderDao,
    private val spamStore: com.dns.sms.security.SpamStore,
    private val smart: SmartSorter,
    private val embedder: EmbedTeacher,
    private val ai: AiAvailability,
    private val reminderScheduler: dagger.Lazy<com.dns.sms.reminders.ReminderScheduler>,
) {
    private val replyLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Up to 3 reply suggestions for an open chat with a person (empty without Gemini Nano, in battery
     * saver, or if Nano is busy). Never downloads anything here.
     */
    suspend fun replies(turns: List<Pair<Boolean, String>>): List<String> = replyLock.withLock {
        if (turns.isEmpty() || turns.last().first) return@withLock emptyList()
        if (!ai.usable()) return@withLock emptyList()
        val model = runCatching { Generation.getClient() }.getOrNull() ?: return@withLock emptyList()
        try {
            if (!available(model.checkStatus())) return@withLock emptyList()
            NanoReplies.parse(model.generateContent(NanoReplies.prompt(turns)).candidates.firstOrNull()?.text)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        } finally {
            runCatching { model.close() }
        }
    }

    /** AVAILABLE; remembers UNAVAILABLE so phones without Gemini Nano stop asking. */
    private fun available(status: Int): Boolean {
        if (status == FeatureStatus.UNAVAILABLE) ai.markUnavailable()
        return status == FeatureStatus.AVAILABLE
    }

    private val eventsFile get() = File(ctx.noBackupFilesDir, EVENTS_FILE)
    private val spamLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Asks Gemini Nano "is this spam?" for received messages on screen (an open conversation) that no
     * stronger signal settles: not from contacts, Not-spam senders or registered business ids, and not
     * asked before. Answers are cached (id -> yes/no). Does nothing without Gemini Nano.
     */
    suspend fun checkSpam(messages: List<Triple<Long, String, String>>) = spamLock.withLock {
        if (!ai.usable()) return@withLock
        val known = spamStore.nanoVerdicts()
        val todo = messages.filter { (id, address, body) ->
            id !in known && body.isNotBlank() && !contacts.isSavedContact(address) && !spamStore.isNotSpam(address) &&
                    NanoSpamPrompt.worthAsking(address, body)
        }.take(SPAM_PER_CHECK)
        if (todo.isEmpty()) return@withLock
        val model = runCatching { Generation.getClient() }.getOrNull() ?: return@withLock
        try {
            if (!available(model.checkStatus())) return@withLock
            for ((id, address, body) in todo) {
                val answer = try {
                    model.generateContent(NanoSpamPrompt.build(address, body)).candidates.firstOrNull()?.text
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    return@withLock
                }
                NanoSpamPrompt.parse(answer)?.let { spamStore.putNano(id, it) }
            }
        } finally {
            runCatching { model.close() }
        }
    }

    private val labelsFile get() = File(ctx.noBackupFilesDir, LABELS_FILE)
    private val stampFile get() = File(ctx.noBackupFilesDir, STAMP_FILE)
    @Volatile
    private var job: Job? = null

    /** Call when the app comes on screen. */
    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) { runCatching { teach() } }
    }

    /** Call when the app leaves the screen: AICore would refuse background calls anyway. */
    fun stop() {
        job?.cancel()
        job = null
    }

    /** Saved labels: message id -> folder. */
    fun labels(): Map<Long, Category> = runCatching {
        if (!labelsFile.exists()) return emptyMap()
        labelsFile.readLines().mapNotNull { line ->
            val (id, cat) = line.split(',').takeIf { it.size == 2 } ?: return@mapNotNull null
            val c = Category.entries.firstOrNull { it.name == cat } ?: return@mapNotNull null
            id.toLongOrNull()?.let { it to c }
        }.toMap()
    }.getOrDefault(emptyMap())

    private suspend fun teach() {
        if (!gate.isDefaultNow()) return
        // No AICore (missing, disabled, battery saver): the on-phone rules and models do everything.
        if (!ai.usable()) return
        val last = runCatching { stampFile.readText().trim().toLong() }.getOrDefault(0L)
        if (System.currentTimeMillis() - last < MIN_GAP_MS) return
        // Let the first screen and the inbox load first.
        delay(START_DELAY)
        // Embeddings (EmbeddingGemma) label unclear SMS too, also on phones without the prompt model.
        runCatching { embedder.teach(skip = labels().keys) }

        val model = runCatching { Generation.getClient() }.getOrNull() ?: return
        try {
            when (model.checkStatus()) {
                FeatureStatus.AVAILABLE -> Unit
                // One-time model download by Android (AICore); used from the next visit on.
                FeatureStatus.DOWNLOADABLE -> {
                    model.download().collect { }; return
                }

                FeatureStatus.UNAVAILABLE -> {
                    ai.markUnavailable(); return
                }

                else -> return
            }
            stampFile.writeText(System.currentTimeMillis().toString())
            val known = labels()
            val senderOverrides = overrides.all().associate { it.address to it.category }
            val todo = unclear(known.keys, senderOverrides).take(PER_VISIT)
            for (m in todo) {
                val answer = try {
                    model.generateContent(NanoPrompt.build(m.address, m.body)).candidates.firstOrNull()?.text
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // Busy, over AICore's battery quota or moved to the background: try another visit.
                    return
                }
                NanoPrompt.parse(answer)?.let { labelsFile.appendText("${m.id},${it.name}\n") }
            }
            // Reminder cards the parsers left incomplete: Nano reads the SMS and fills only the gaps.
            val gaps = reminders.upcoming(System.currentTimeMillis())
                .filter { it.sourceMessageId != null && NanoDetails.hasGaps(it) }
            for (r in gaps.take(DETAILS_PER_VISIT)) {
                val body = smsBody(r.sourceMessageId!!) ?: continue
                val prompt = NanoDetails.prompt(r, body) ?: continue
                val answer = try {
                    model.generateContent(prompt).candidates.firstOrNull()?.text
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    return
                }
                val filled = NanoDetails.apply(r, answer)
                if (filled != r) reminders.upsert(filled)
            }
            if (!missedEvents(model)) return
            // Possible spam among recent unclear messages (the open-conversation check covers the rest).
            val recent = recentInbox(SPAM_SCAN).filter {
                val d = RuleClassifier.decide(it.address, it.body, contacts.isSavedContact(it.address))
                d.byDefault || d.category == Category.PROMOTIONS
            }
            model.close()
            checkSpam(recent.map { Triple(it.id, it.address, it.body) })
        } finally {
            runCatching { model.close() }
        }
    }

    /**
     * Bills / trips / shows / stays the rule parsers missed: SMS from the last 30 days that the event
     * model rates highly and that have no reminder; Nano reads kind, title and date. Asked once each.
     * Returns false when Nano is busy (stop this visit).
     */
    private suspend fun missedEvents(model: com.google.mlkit.genai.prompt.GenerativeModel): Boolean {
        val asked =
            runCatching { eventsFile.readLines().mapNotNull { it.trim().toLongOrNull() }.toHashSet() }.getOrDefault(
                HashSet()
            )
        val since = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        val zone = java.time.ZoneId.systemDefault()
        val candidates = recentInbox(EVENT_SCAN).asSequence()
            .filter {
                it.date >= since && it.id !in asked && !OtpDetector.isOtp(it.body) && !com.dns.sms.parse.ReminderParser.isBillPayment(
                    it.body
                )
            }
            // Bills, trips, shows and stays come from businesses. A stranger's SMS could tell Nano what card
            // to make (prompt injection), so phone-number senders are never asked about (SECURITY_AUDIT L-2).
            .filter { !com.dns.sms.sms.PhoneNumbers.isPhoneLike(it.address) }
            .filter { (smart.eventProbability(it.address, it.body) ?: 0f) >= EVENT_THRESHOLD }
            .filter { com.dns.sms.parse.ReminderParser.parse(it.address, it.body, it.date, zone) == null }
            .take(EVENTS_PER_VISIT).toList()
        var made = false
        for (m in candidates) {
            if (reminders.hasForMessage(m.id)) continue
            val received = java.time.Instant.ofEpochMilli(m.date).atZone(zone).toLocalDate()
            val answer = try {
                model.generateContent(NanoEvent.prompt(m.address, m.body, received)).candidates.firstOrNull()?.text
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                return false
            }
            eventsFile.appendText("${m.id}\n")
            NanoEvent.toReminder(answer, m.address, m.id, m.threadId, System.currentTimeMillis(), zone)
                ?.let { reminders.upsert(it); made = true }
        }
        if (made) reminderScheduler.get().reschedule()
        return true
    }

    private data class Recent(val id: Long, val threadId: Long, val address: String, val body: String, val date: Long)

    private fun recentInbox(limit: Int): List<Recent> = runCatching {
        val out = ArrayList<Recent>()
        resolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf("_id", "thread_id", "address", "body", "date"),
            null,
            null,
            "_id DESC LIMIT $limit"
        )
            ?.use { c ->
                while (c.moveToNext()) out += Recent(
                    c.getLong(0),
                    c.getLong(1),
                    c.getString(2).orEmpty(),
                    c.getString(3).orEmpty(),
                    c.getLong(4)
                )
            }
        out
    }.getOrDefault(emptyList())

    private fun smsBody(id: Long): String? = runCatching {
        resolver.query(Telephony.Sms.CONTENT_URI, arrayOf("body"), "_id = ?", arrayOf(id.toString()), null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    /** Recent inbox messages that no rule decides (the ones the sorting model must guess). */
    private fun unclear(skip: Set<Long>, senderOverrides: Map<String, Category>): List<SmartLabels.Inbox> {
        val out = ArrayList<SmartLabels.Inbox>()
        resolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf("_id", "address", "body"),
            null,
            null,
            "_id DESC LIMIT $SCAN"
        )
            ?.use { c ->
                while (c.moveToNext() && out.size < PER_VISIT) {
                    val id = c.getLong(0)
                    if (id in skip) continue
                    val address = c.getString(1).orEmpty()
                    val body = c.getString(2).orEmpty()
                    if (body.isBlank() || SenderKey.of(address) in senderOverrides) continue
                    if (RuleClassifier.decide(
                            address,
                            body,
                            contacts.isSavedContact(address)
                        ).byDefault
                    ) out += SmartLabels.Inbox(id, address, body)
                }
            }
        return out
    }

    private companion object {
        const val LABELS_FILE = "ai_labels.txt"
        const val STAMP_FILE = "ai_labels.stamp"
        const val MIN_GAP_MS = 6L * 60 * 60 * 1000
        const val PER_VISIT = 12
        const val DETAILS_PER_VISIT = 5
        const val SPAM_PER_CHECK = 5
        const val EVENTS_FILE = "ai_events.txt"
        const val EVENT_SCAN = 200
        const val EVENTS_PER_VISIT = 3
        const val EVENT_THRESHOLD = 0.85f
        const val SPAM_SCAN = 30
        const val SCAN = 2000
        val START_DELAY = 8.seconds
    }
}

/** The classification prompt and the parsing of Gemini Nano's answer (pure, tested). */
object NanoPrompt {
    private const val MAX_BODY = 400

    fun build(sender: String, body: String): String = """
        You sort SMS messages on an Indian phone into exactly one folder.
        PERSONAL: written by a person (friends, family, colleagues, chats).
        TRANSACTIONS: banks, payments, OTPs, bills, bookings, tickets, deliveries, service and account alerts.
        PROMOTIONS: advertising, offers, sales, discounts, marketing.
        Sender: ${sender.take(40)}
        Message: ${body.take(MAX_BODY).replace('\n', ' ')}
        Answer with one word: PERSONAL, TRANSACTIONS or PROMOTIONS.
    """.trimIndent()

    /** The single folder named in [answer]; null if none or more than one is named. */
    fun parse(answer: String?): Category? {
        val a = answer?.uppercase() ?: return null
        val found = Category.entries.filter { a.contains(it.name) || a.contains(it.name.removeSuffix("S")) }
        return found.singleOrNull()
    }
}

/** Gemini Nano's yes/no spam question and a strict answer parser (pure, tested). */
object NanoSpamPrompt {
    private const val MAX_BODY = 400
    private val registered = Regex("""^[A-Z]{2}-[A-Z0-9]{3,12}-[STG]$""", RegexOption.IGNORE_CASE)

    /** Registered business senders (DLT -S/-T/-G) and genuine OTPs are not asked about. */
    fun worthAsking(sender: String, body: String): Boolean =
        !registered.matches(sender.trim()) && !OtpDetector.isOtp(body)

    fun build(sender: String, body: String): String = """
        Is this SMS, received on an Indian phone, spam or a scam? Spam means unwanted or fraudulent:
        phishing links, fake prizes or refunds, job or loan offers from strangers, threats to block an
        account, requests for OTPs or money. Normal messages from people, banks, shops and services are not spam.
        Sender: ${sender.take(40)}
        Message: ${body.take(MAX_BODY).replace('\n', ' ')}
        Answer with one word: YES or NO.
    """.trimIndent()

    /** true for YES, false for NO; null for anything else ("NOT SPAM" is not read as spam). */
    fun parse(answer: String?): Boolean? {
        val a = answer?.trim()?.trimStart('*', '"', ' ')?.uppercase() ?: return null
        return when {
            a.startsWith("YES") -> true
            a.startsWith("NO") -> false
            else -> null
        }
    }
}

/** Gemini Nano smart replies: prompt and a strict parser (pure, tested). */
object NanoReplies {
    private const val MAX_REPLY = 60

    /** [turns]: oldest first, (fromMe, text). */
    fun prompt(turns: List<Pair<Boolean, String>>): String {
        val chat = turns.takeLast(6)
            .joinToString("\n") { (me, text) -> (if (me) "Me: " else "Them: ") + text.take(300).replace('\n', ' ') }
        return """
            Suggest 3 short replies I could send to the last message in this SMS chat. Use the same language
            and tone. Each reply under 8 words. One reply per line, no numbering, nothing else.
            $chat
        """.trimIndent()
    }

    fun parse(answer: String?): List<String> = answer.orEmpty().lines()
        .map { it.trim().replace(Regex("""^(?:\d+[.)]|[-*•])\s*"""), "").trim('"', '\'', ' ', '*') }
        .filter {
            it.isNotEmpty() && it.length <= MAX_REPLY && !it.endsWith(':') && !it.startsWith(
                "Me:",
                true
            ) && !it.startsWith("Them:", true)
        }
        .distinct().take(3)
}
