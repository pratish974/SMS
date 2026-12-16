package com.dns.sms.ui.reminders

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dns.sms.data.*
import com.dns.sms.parse.SmsScanner
import com.dns.sms.reminders.ReminderScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Emits "now" every minute so upcoming items move to Past without a restart. */
private fun minuteTicker(): Flow<Long> = flow {
    while (true) {
        emit(System.currentTimeMillis())
        delay(1.minutes)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class RemindersViewModel @Inject constructor(
    private val reminders: ReminderDao,
    orders: OrderDao,
    private val scheduler: ReminderScheduler,
    scanner: SmsScanner,
    private val scheduled: com.dns.sms.scheduled.ScheduledMessages,
    private val prefs: com.dns.sms.ui.AppPrefs,
) : ViewModel() {
    /** Reminders arrive late without "Alarms & reminders": ask once, the first time the tab opens. */
    val askAlarmAccess = MutableStateFlow(!prefs.askedAlarmAccess && !scheduled.canSendOnTime())
    fun alarmAccessIntent() = scheduled.exactTimingSettingsIntent()
    fun alarmAccessAsked() {
        prefs.askedAlarmAccess = true
        askAlarmAccess.value = false
    }

    // Trips, shows and events stay until their day ends; unpaid bills until paid or marked done.
    private val today =
        minuteTicker().map { com.dns.sms.reminders.ReminderTiming.startOfDay(it) }.distinctUntilChanged()

    /** "Now", ticking every minute: an unpaid bill turns red ("Due date passed") as soon as its time passes. */
    val now: StateFlow<Long> =
        minuteTicker().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), System.currentTimeMillis())

    val upcoming: StateFlow<List<Reminder>?> = today.flatMapLatest { reminders.observeUpcoming(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val past: StateFlow<List<Reminder>> = today.flatMapLatest { reminders.observePast(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val activeOrders: StateFlow<List<ShopOrder>> = minuteTicker().flatMapLatest { orders.observeActive(it - ACTIVE_ORDER_WINDOW_MS) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val allOrders: StateFlow<List<ShopOrder>> = orders.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** False until the first inbox scan finishes: shows "being set up" instead of "no reminders". */
    val ready = MutableStateFlow(true)

    init {
        viewModelScope.launch {
            ready.value = scanner.hasCompletedOnce()
            while (!ready.value) {
                delay(2.seconds); ready.value = scanner.hasCompletedOnce()
            }
        }
    }

    private companion object { const val ACTIVE_ORDER_WINDOW_MS = 21L * 24 * 60 * 60 * 1000 }

    fun dismiss(r: Reminder) = viewModelScope.launch {
        reminders.dismiss(r.id)
        scheduler.reschedule()
    }

    fun delete(r: Reminder) = viewModelScope.launch {
        reminders.delete(r.id)
        scheduler.reschedule()
    }
}

@HiltViewModel
class OrderViewModel @Inject constructor(saved: SavedStateHandle, dao: OrderDao) : ViewModel() {
    private val key: String = saved.get<String>("key").orEmpty()
    val order: StateFlow<ShopOrder?> = dao.observe(key).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val events: StateFlow<List<OrderEvent>> = (if (key.isEmpty()) flowOf(emptyList()) else dao.observeEvents(key))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}
