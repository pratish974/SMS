package com.dns.sms.ui.reminders

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dns.sms.R
import com.dns.sms.classify.OtpDetector
import com.dns.sms.data.Reminder
import com.dns.sms.data.ReminderDao
import com.dns.sms.parse.ReminderParser
import com.dns.sms.reminders.ReminderScheduler
import com.dns.sms.security.UrlRisk
import com.dns.sms.sms.ConversationRepository
import com.dns.sms.sms.ConversationThread
import com.dns.sms.sms.Message
import com.dns.sms.ui.Format
import com.dns.sms.ui.messages.CenteredText
import com.dns.sms.ui.messages.ThreadRow
import com.dns.sms.ui.theme.Cards
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.*
import javax.inject.Inject

/** Description limit on a manual reminder (it is a card title, not a note). */
const val MANUAL_TITLE_MAX = 30

/** Where the SMS picker leaves the chosen message id: the Add reminder entry's saved state. */
const val KEY_ATTACHED_SMS = "attached_sms_id"

/** Why a reminder can't be created yet; null when it can. */
enum class AddReminderProblem { NO_TITLE, NO_TIME, PAST_TIME, INVALID_SMS }

/**
 * Validation for a manual reminder (pure, tested). An attached SMS must be one a reminder can point at:
 * a one-time password is useless once the reminder fires, so it's refused ("Attach a valid SMS").
 */
object AddReminderRules {
    fun problem(title: String, dueAt: Long?, attachedBody: String?, now: Long): AddReminderProblem? = when {
        title.isBlank() -> AddReminderProblem.NO_TITLE
        dueAt == null -> AddReminderProblem.NO_TIME
        dueAt <= now -> AddReminderProblem.PAST_TIME
        attachedBody != null && !isUsable(attachedBody) -> AddReminderProblem.INVALID_SMS
        else -> null
    }

    fun isUsable(body: String): Boolean = body.isNotBlank() && !OtpDetector.isOtp(body)
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AddReminderViewModel @Inject constructor(
    private val saved: SavedStateHandle,
    private val repo: ConversationRepository,
    private val reminders: ReminderDao,
    private val scheduler: ReminderScheduler,
) : ViewModel() {
    /** Keep [id] (the SMS chosen in the picker) across process death; [attached] loads it. */
    fun attach(id: Long) {
        saved[KEY_ATTACHED_SMS] = id
    }

    val attached: StateFlow<Message?> = saved.getStateFlow(KEY_ATTACHED_SMS, -1L)
        .flatMapLatest { id -> flow { emit(if (id < 0) null else repo.loadByIds(listOf(id)).firstOrNull()) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** What the attached SMS itself says (a bill due date, a trip), to prefill the form; null if nothing. */
    fun suggestion(m: Message): Pair<String, Long>? =
        ReminderParser.parse(m.address.orEmpty(), m.body, m.dateMillis, ZoneId.systemDefault())
            ?.takeIf { !it.cancelled && it.dueAt > System.currentTimeMillis() }
            ?.let { it.title.take(MANUAL_TITLE_MAX) to it.dueAt }

    /** Set on the first Create: a double tap (or one during the exit animation) must not save twice or go back twice. */
    private var creating = false

    fun create(title: String, dueAt: Long, sms: Message?, onDone: () -> Unit) {
        if (creating) return
        creating = true
        viewModelScope.launch {
            // Same SMS attached twice is the same reminder (one per message and kind): update it instead.
            val existing = sms?.let { reminders.forMessage(it.id, KIND) }
            reminders.upsert(
                Reminder(
                    id = existing?.id ?: 0, kind = KIND, title = title.trim().take(MANUAL_TITLE_MAX), detail = null,
                    dueAt = dueAt, sourceMessageId = sms?.id, threadId = sms?.threadId,
                ),
            )
            scheduler.reschedule()
            onDone()
        }
    }

    private companion object {
        const val KIND = "MANUAL"
    }
}

/**
 * New reminder: a short description, a date and time, and optionally the SMS it's about (tapping the
 * card later opens that conversation). Attaching an SMS that describes a bill or trip fills in the rest.
 */
@Composable
fun AddReminderScreen(
    onBack: () -> Unit,
    onPickSms: () -> Unit,
    picked: Long = -1L,
    onPickedConsumed: () -> Unit = {},
    vm: AddReminderViewModel = hiltViewModel(),
) {
    val ctx = LocalContext.current
    // The picker's result arrives on the nav entry's own handle, which is not the ViewModel's.
    LaunchedEffect(picked) {
        if (picked >= 0) {
            vm.attach(picked); onPickedConsumed()
        }
    }
    val attached by vm.attached.collectAsStateWithLifecycle()
    var title by rememberSaveable { mutableStateOf("") }
    var dueAt by rememberSaveable { mutableLongStateOf(-1L) }
    var prefilledFrom by rememberSaveable { mutableLongStateOf(-1L) }
    attached?.let { m ->
        if (prefilledFrom != m.id) {
            prefilledFrom = m.id
            vm.suggestion(m)?.let { (t, at) ->
                if (title.isBlank()) title = t
                if (dueAt < 0) dueAt = at
            }
        }
    }
    val due = dueAt.takeIf { it >= 0 }
    val pickDateTime = {
        val start = due?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.systemDefault()) }
            ?: LocalDate.now().plusDays(1).atTime(9, 0)
        DatePickerDialog(ctx, { _, y, mo, d ->
            TimePickerDialog(ctx, { _, h, min ->
                dueAt =
                    LocalDate.of(y, mo + 1, d).atTime(LocalTime.of(h, min)).atZone(ZoneId.systemDefault()).toInstant()
                        .toEpochMilli()
            }, start.hour, start.minute, Format.force24h ?: DateFormat.is24HourFormat(ctx)).show()
        }, start.year, start.monthValue - 1, start.dayOfMonth).show()
    }
    SubScreen(stringResource(R.string.add_reminder), onBack) { m ->
        Column(m.fillMaxSize().imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedTextField(
                value = title, onValueChange = { title = it.take(MANUAL_TITLE_MAX) },
                label = { Text(pluralStringResource(R.plurals.reminder_description, MANUAL_TITLE_MAX, MANUAL_TITLE_MAX)) },
                supportingText = { Text("${title.length}/$MANUAL_TITLE_MAX") },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
            )
            TextButton(onClick = pickDateTime) {
                Text(
                    due?.let { Format.pattern(it, "d-MMM-yyyy") + " " + Format.time(ctx, it) }
                        ?: stringResource(R.string.set_date_time),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            Row(
                Modifier.fillMaxWidth().background(Cards, RoundedCornerShape(6.dp)).clickable(onClick = onPickSms)
                    .padding(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(Icons.Filled.AttachFile, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.attach_sms), style = MaterialTheme.typography.titleMedium)
                    Text(
                        attached?.body?.let(UrlRisk::displaySafe) ?: stringResource(R.string.select_a_message),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 6, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = {
                    when (AddReminderRules.problem(title, due, attached?.body, System.currentTimeMillis())) {
                        null -> vm.create(title, due!!, attached, onBack)
                        AddReminderProblem.NO_TITLE -> toast(ctx, R.string.reminder_need_title)
                        AddReminderProblem.NO_TIME -> toast(ctx, R.string.reminder_need_time)
                        AddReminderProblem.PAST_TIME -> toast(ctx, R.string.reminder_time_past)
                        AddReminderProblem.INVALID_SMS -> toast(ctx, R.string.attach_valid_sms)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.create), fontWeight = FontWeight.SemiBold) }
        }
    }
}

private fun toast(ctx: android.content.Context, res: Int) = Toast.makeText(ctx, res, Toast.LENGTH_SHORT).show()

@HiltViewModel
class SelectSmsViewModel @Inject constructor(saved: SavedStateHandle, repo: ConversationRepository) : ViewModel() {
    val threads: StateFlow<List<ConversationThread>?> = repo.observeThreads()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val threadId: Long = saved.get<Long>("threadId") ?: -1L
    val messages: StateFlow<List<Message>?> =
        (if (threadId < 0) flow { emit(emptyList()) } else repo.observeMessages(threadId, MESSAGES))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private companion object {
        const val MESSAGES = 200
    }
}

/** Step 1 of attaching: pick the conversation. */
@Composable
fun SelectSmsScreen(onBack: () -> Unit, onOpenThread: (Long) -> Unit, vm: SelectSmsViewModel = hiltViewModel()) {
    val threads by vm.threads.collectAsStateWithLifecycle()
    SubScreen(stringResource(R.string.select_sms), onBack) { m ->
        val list = threads
        when {
            list == null -> Box(m.fillMaxSize())
            list.isEmpty() -> CenteredText(stringResource(R.string.search_no_results), m)
            else -> LazyColumn(m.fillMaxSize()) {
                items(list, key = { it.id }) { t ->
                    ThreadRow(t, selected = false, pinned = false, onClick = { onOpenThread(t.id) }, onLongClick = null)
                    HorizontalDivider(Modifier.padding(start = 76.dp), color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

/** Step 2: pick the message, then Attach hands its id back to the Add reminder screen. */
@Composable
fun SelectSmsThreadScreen(onBack: () -> Unit, onAttach: (Long) -> Unit, vm: SelectSmsViewModel = hiltViewModel()) {
    val ctx = LocalContext.current
    val messages by vm.messages.collectAsStateWithLifecycle()
    var chosen by rememberSaveable { mutableLongStateOf(-1L) }
    SubScreen(
        stringResource(R.string.select_sms), onBack,
        actions = {
            TextButton(onClick = { onAttach(chosen) }, enabled = chosen >= 0) { Text(stringResource(R.string.attach)) }
        },
    ) { m ->
        val list = messages.orEmpty().sortedByDescending { it.dateMillis }
        LazyColumn(
            m.fillMaxSize().padding(horizontal = 12.dp),
            reverseLayout = true,
            verticalArrangement = CardSpacing
        ) {
            items(list, key = { it.key }) { msg ->
                val selected = msg.id == chosen
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        Modifier.weight(1f)
                            .background(
                                if (msg.outgoing) MaterialTheme.colorScheme.primaryContainer else Cards,
                                RoundedCornerShape(12.dp)
                            )
                            .clickable { chosen = if (selected) -1L else msg.id }
                            .padding(12.dp),
                    ) {
                        Text(UrlRisk.displaySafe(msg.body), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            Format.pattern(msg.dateMillis, "d MMM yyyy") + ", " + Format.time(ctx, msg.dateMillis),
                            Modifier.align(Alignment.End), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        if (selected) Icon(
                            Icons.Filled.CheckCircle,
                            stringResource(R.string.sms_selected),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}
