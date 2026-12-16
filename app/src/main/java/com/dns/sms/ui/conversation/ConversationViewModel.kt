package com.dns.sms.ui.conversation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dns.sms.R
import com.dns.sms.classify.Category
import com.dns.sms.classify.Folders
import com.dns.sms.classify.Mover
import com.dns.sms.data.MessageMeta
import com.dns.sms.data.MessageMetaDao
import com.dns.sms.data.ScheduledDao
import com.dns.sms.data.ScheduledMessage
import com.dns.sms.notify.MessageNotifier
import com.dns.sms.scheduled.ScheduleLogic
import com.dns.sms.scheduled.ScheduledMessages
import com.dns.sms.send.Outbox
import com.dns.sms.settings.AppSettings
import com.dns.sms.sms.ConversationActions
import com.dns.sms.sms.ConversationRepository
import com.dns.sms.sms.ConversationThread
import com.dns.sms.sms.Message
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ConversationViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val repo: ConversationRepository,
    private val outbox: Outbox,
    private val notifier: MessageNotifier,
    private val mover: Mover,
    private val actions: ConversationActions,
    private val settings: AppSettings,
    private val scheduledMessages: ScheduledMessages,
    scheduledDao: ScheduledDao,
    folders: Folders,
    metas: MessageMetaDao,
    private val threadMetas: com.dns.sms.data.ThreadMetaDao,
    private val sims: com.dns.sms.sms.SimCards,
    private val reminders: com.dns.sms.data.ReminderDao,
    private val reminderScheduler: com.dns.sms.reminders.ReminderScheduler,
    private val spamStore: com.dns.sms.security.SpamStore,
    private val smart: com.dns.sms.classify.SmartSorter,
    private val contacts: com.dns.sms.sms.ContactNames,
    private val nano: com.dns.sms.classify.NanoTeacher,
) : ViewModel() {
    val threadId: Long = checkNotNull(saved["threadId"])


    private val spamCache =
        java.util.concurrent.ConcurrentHashMap<String, Pair<Int, com.dns.sms.security.SpamCheck.Verdict>>()

    /** Possible-spam verdict for a received message (cached per message and store version). Off the main thread. */
    private fun spamVerdict(m: Message): com.dns.sms.security.SpamCheck.Verdict? {
        if (m.outgoing) return null
        val v = spamStore.version.value
        spamCache[m.key]?.takeIf { it.first == v }?.let { return it.second }
        val address = m.address.orEmpty()
        val verdict = com.dns.sms.security.SpamCheck.assess(
            address, m.body, contacts.isSavedContact(address), spamStore.isNotSpam(address),
            nanoSaysSpam = spamStore.nanoVerdicts()[m.id],
            modelSpamProbability = smart.spamProbability(address, m.body),
        )
        spamCache[m.key] = v to verdict
        return verdict
    }

    /** Report spam: blocks the sender (calls too, for a phone number) and leaves the conversation. */
    fun reportSpam(m: Message) {
        val address = m.address ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { actions.reportSpam(address, threadId) }
    }

    fun notSpam(m: Message) {
        val address = m.address ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { actions.markNotSpam(address) }
    }

    private val limit = MutableStateFlow(PAGE)
    val pageSize: StateFlow<Int> = limit.asStateFlow()

    private val threadState = MutableStateFlow<ConversationThread?>(null)
    val thread: StateFlow<ConversationThread?> = threadState.asStateFlow()

    val messages: StateFlow<List<Message>?> = limit
        .flatMapLatest { repo.observeMessages(threadId, it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    data class ThreadFlags(val category: Category?, val overridden: Boolean, val archived: Boolean, val blocked: Boolean, val pinned: Boolean)

    /** This conversation's folder (and whether the user chose it), plus archive/block state. */
    val flags: StateFlow<ThreadFlags?> = folders.observe()
        .map { st ->
            ThreadFlags(
                category = st.threadCategory[threadId],
                overridden = threadId in st.overridden,
                archived = st.archived.any { it.id == threadId },
                blocked = st.blocked.any { it.id == threadId },
                pinned = threadId in st.pinned,
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Per-message extras (moved folder, star), keyed by [Message.key]. */
    val messageMeta: StateFlow<Map<String, MessageMeta>> = metas.observeThread(threadId)
        .map { rows -> rows.associateBy { "${it.kind.uppercase()}-${it.messageId}" } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val showQuickReplies: StateFlow<Boolean> = settings.showQuickReplies.flow
    val quickReplies: StateFlow<List<String>> = settings.quickReplies.flow

    /** Unsent text; saved (encrypted DB) so it survives leaving the conversation. */
    val draft = MutableStateFlow("")

    val muted: StateFlow<Boolean> = threadMetas.observeOne(threadId).map { it?.muted == true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    fun setMuted(muted: Boolean) {
        viewModelScope.launch {
            threadMetas.setMuted(threadId, muted)
            if (muted) notifier.cancel(threadId)
        }
    }

    // ---- Dual SIM
    val multiSim: Boolean = sims.isMultiSim()
    private val chosenSub = MutableStateFlow<Int?>(null)
    /** "SIM 1" / "SIM 2" for the composer button; null when unknown (no permission yet) or single SIM. */
    val simLabel = MutableStateFlow<String?>(null)
    fun simCards(): List<com.dns.sms.sms.SimCards.Sim> = sims.active()
    fun hasPhonePermission() = sims.hasPermission()
    fun chooseSim(subId: Int) {
        chosenSub.value = subId
        viewModelScope.launch { threadMetas.setSubId(threadId, subId); refreshSimLabel() }
    }
    fun refreshSimLabel() {
        if (!multiSim) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val sub = chosenSub.value ?: threadMetas.one(threadId)?.subId ?: repo.lastSubId(threadId)
                ?: sims.preferredSubId(settings.defaultSubId.value)
            simLabel.value = sims.shortLabel(sub)
        }
    }

    /** FEAT-1: time picked in the composer; Send then schedules instead of sending now. */
    val scheduledAt = MutableStateFlow<Long?>(null)
    val scheduled: StateFlow<List<ScheduledMessage>> = scheduledDao.observeForThread(threadId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val scheduleNotice = Channel<Long>(Channel.BUFFERED)
    fun canSendOnTime() = scheduledMessages.canSendOnTime()
    fun exactTimingIntent() = scheduledMessages.exactTimingSettingsIntent()

    fun scheduledSendNow(m: ScheduledMessage) { viewModelScope.launch { scheduledMessages.sendNow(m.id) } }
    fun scheduledChangeTime(m: ScheduledMessage, at: Long) { viewModelScope.launch { scheduledMessages.changeTime(m.id, at) } }
    fun scheduledCancel(m: ScheduledMessage) { viewModelScope.launch { scheduledMessages.cancel(m.id) } }
    /** Puts the text back in the composer with the same time, and removes the pending one. */
    fun scheduledEdit(m: ScheduledMessage) {
        draft.value = m.body
        scheduledAt.value = m.sendAt.takeIf { it > System.currentTimeMillis() }
        viewModelScope.launch { scheduledMessages.cancel(m.id) }
    }

    private val errorChannel = Channel<Int>(Channel.BUFFERED)
    val errors = errorChannel.receiveAsFlow()

    /** Messages that already have a reminder, and suggestions the user closed this visit. */
    private val remindedIds: StateFlow<Set<Long>> = reminders.observeMessageIds(threadId).map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    private val closedSuggestions = MutableStateFlow<Set<String>>(emptySet())

    /** Per-message extras for the bubbles, computed off the main thread; composition only looks them up. */
    data class Annotations(
        val spam: Map<String, com.dns.sms.security.SpamCheck.Verdict> = emptyMap(),
        val reminderAt: Map<String, Long> = emptyMap(),
    )

    val annotations: StateFlow<Annotations> = combine(
        messages.filterNotNull(), spamStore.version, remindedIds, closedSuggestions,
    ) { list, _, reminded, closed ->
        val now = System.currentTimeMillis()
        val spam = HashMap<String, com.dns.sms.security.SpamCheck.Verdict>()
        val at = HashMap<String, Long>()
        for (m in list) {
            if (m.outgoing) continue
            spamVerdict(m)?.takeIf { it.showBanner }?.let { spam[m.key] = it }
            if (m.key !in closed && m.id !in reminded) reminderSuggestion(m, now)?.let { at[m.key] = it }
        }
        Annotations(spam, at)
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Annotations())
    private val suggestionCache = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** "Set reminder?" time for a received message with a date that didn't become a reminder; else null. */
    private fun reminderSuggestion(m: Message, now: Long): Long? {
        val at = suggestionCache.getOrPut(m.key) {
            com.dns.sms.parse.DateSuggestion.suggest(m.address.orEmpty(), m.body, m.dateMillis, now) ?: -1L
        }
        return at.takeIf { it > now }
    }

    fun closeSuggestion(m: Message) {
        closedSuggestions.value = closedSuggestions.value + m.key
    }

    /** Gemini Nano reply suggestions for the newest received message from a person (empty otherwise). */
    private val smartRepliesState = MutableStateFlow<List<String>>(emptyList())
    val smartReplies: StateFlow<List<String>> = smartRepliesState.asStateFlow()
    private var repliesFor: String? = null

    private fun refreshSmartReplies(list: List<Message>) {
        val newest = list.maxByOrNull { it.dateMillis } ?: return
        if (newest.key == repliesFor) return
        repliesFor = newest.key
        smartRepliesState.value = emptyList()
        val address = newest.address.orEmpty()
        if (newest.outgoing || !com.dns.sms.sms.PhoneNumbers.isPhoneLike(address) || com.dns.sms.classify.OtpDetector.isOtp(
                newest.body
            )
        ) return
        val turns = list.sortedBy { it.dateMillis }.takeLast(6).map { it.outgoing to it.body }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val r = runCatching { nano.replies(turns) }.getOrDefault(emptyList())
            if (repliesFor == newest.key) smartRepliesState.value = r
        }
    }

    init {
        viewModelScope.launch { threadState.value = repo.thread(threadId) }
        // Gemini Nano (if the phone has it) checks the newest received messages here while on screen.
        viewModelScope.launch {
            showQuickReplies.collectLatest { on ->
                if (on) messages.filterNotNull().collect { refreshSmartReplies(it) }
            }
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.delay(1_500.milliseconds)
            val recent = messages.filterNotNull().first().filter { !it.outgoing }.takeLast(5)
            runCatching { nano.checkSpam(recent.map { Triple(it.id, it.address.orEmpty(), it.body) }) }
        }
        viewModelScope.launch {
            threadMetas.one(threadId)?.draft?.let { saved -> if (draft.value.isEmpty()) draft.value = saved }
            // Save while typing (debounced); an empty box clears the draft.
            @OptIn(kotlinx.coroutines.FlowPreview::class)
            draft.drop(1).debounce(400.milliseconds).collect { threadMetas.setDraft(threadId, it) }
        }
        refreshSimLabel()
    }

    override fun onCleared() {
        // Leaving the screen: save the latest text right away (viewModelScope is already cancelled).
        val text = draft.value
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { threadMetas.setDraft(threadId, text) }
    }

    fun loadEarlier() { limit.value += PAGE }


    fun send() {
        val text = draft.value.trim()
        if (text.isEmpty()) return
        when (ScheduleLogic.sendMode(scheduledAt.value, System.currentTimeMillis())) {
            ScheduleLogic.SendMode.TIME_PASSED -> {
                viewModelScope.launch { errorChannel.send(R.string.schedule_time_passed) }
                return
            }
            ScheduleLogic.SendMode.SCHEDULE -> {
                val at = scheduledAt.value ?: return
                val to = thread.value?.addresses ?: return
                draft.value = ""
                scheduledAt.value = null
                viewModelScope.launch {
                    scheduledMessages.schedule(to, text, at, threadId)
                    scheduleNotice.send(at)
                }
                return
            }
            ScheduleLogic.SendMode.NOW -> Unit
        }
        draft.value = ""
        viewModelScope.launch {
            when (outbox.sendToThread(threadId, text)) {
                is Outbox.Result.Sent, is Outbox.Result.SentBulk -> Unit
                Outbox.Result.Failed -> {
                    draft.value = text
                    errorChannel.send(R.string.send_failed)
                }
            }
        }
    }

    fun moveConversation(category: Category?) {
        val t = thread.value ?: return
        viewModelScope.launch { mover.moveConversation(t, category) }
    }

    /** Selection "Move to": moves the messages; with [future], new SMS from this sender go there too. */
    fun moveMessages(ms: Collection<Message>, category: Category, future: Boolean) {
        val t = thread.value
        viewModelScope.launch {
            ms.forEach { mover.moveMessage(it, category) }
            if (future && t != null) mover.moveConversation(t, category)
        }
    }

    /** Starting time for "Add Reminder": the due date found in the SMS, if any and still ahead. */
    fun suggestedReminderAt(m: Message, now: Long = System.currentTimeMillis()): Long? =
        com.dns.sms.parse.ReminderParser.parse(m.address.orEmpty(), m.body, m.dateMillis, java.time.ZoneId.systemDefault())
            ?.dueAt?.takeIf { it > now }

    /** Selection "Add Reminder": a manual reminder that links back to the message. */
    fun addReminder(m: Message, title: String, dueAt: Long) {
        viewModelScope.launch {
            reminders.upsert(
                com.dns.sms.data.Reminder(
                    kind = "MANUAL", title = title.trim().take(120), detail = null,
                    dueAt = dueAt, sourceMessageId = m.id, threadId = threadId,
                ),
            )
            reminderScheduler.reschedule()
        }
    }

    fun setStarred(m: Message, starred: Boolean) { viewModelScope.launch { actions.setStarred(m, starred) } }
    fun deleteMessage(m: Message) { viewModelScope.launch { actions.deleteMessage(m) } }
    fun setPinned(pinned: Boolean) { viewModelScope.launch { actions.setPinned(listOf(threadId), pinned) } }
    fun setArchived(archived: Boolean) { viewModelScope.launch { actions.setArchived(listOf(threadId), archived) } }
    fun block() { thread.value?.let { t -> viewModelScope.launch { actions.block(listOf(t)) } } }
    fun unblock() { thread.value?.addresses?.firstOrNull()?.let(actions::unblock) }

    fun retry(m: Message) { viewModelScope.launch { outbox.retry(m) } }

    fun markRead() {
        viewModelScope.launch {
            repo.markThreadRead(threadId)
            notifier.cancel(threadId)
        }
    }

    fun delete(onDone: () -> Unit) {
        viewModelScope.launch {
            actions.delete(listOf(threadId))
            onDone()
        }
    }

    companion object {
        const val PAGE = 300
    }
}
