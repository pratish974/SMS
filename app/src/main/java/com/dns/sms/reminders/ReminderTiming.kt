package com.dns.sms.reminders

import com.dns.sms.data.Reminder
import java.time.LocalTime
import java.time.ZoneId

/** When to notify for a reminder, and how long it stays on the Reminders tab (pure, tested). */
object ReminderTiming {
    private const val HOUR = 60 * 60 * 1000L
    private const val DAY = 24 * HOUR

    /** The due time stored for a date-only trip ([Reminder.timeKnown] false): the end of that day. */
    val DATE_ONLY_TIME: LocalTime = LocalTime.of(23, 59)
    private val DATE_ONLY_OFFSET_MS = DATE_ONLY_TIME.toSecondOfDay() * 1000L

    private val TIMED_TRIPS = setOf("MOVIE", "BUS", "FLIGHT", "TRAIN", "HOTEL")

    /** One notification: [overdue] is the single "due date passed" reminder for an unpaid bill. */
    data class Firing(val reminder: Reminder, val at: Long, val overdue: Boolean)

    /**
     * Bills: 24 hours before the due time, and once more a day after it if still unpaid (never again).
     * Trips and shows: 24 hours before and 2 hours before. A date-only trip ([timeKnown] false, due at
     * [DATE_ONLY_TIME]) is announced at 8 PM the evening before. Anything else: at its time.
     */
    fun notifyTimes(kind: String, dueAt: Long, timeKnown: Boolean = true, notConfirmed: Boolean = false): List<Long> {
        val base = baseTimes(kind, dueAt, timeKnown)
        // A train ticket still on the waiting list: also remind 2 days before, to check the PNR status.
        return if (kind == "TRAIN" && notConfirmed) listOf(base.first() - DAY) + base else base
    }

    private fun baseTimes(kind: String, dueAt: Long, timeKnown: Boolean): List<Long> = when {
        !timeKnown -> listOf(dueAt - DATE_ONLY_OFFSET_MS - 4 * HOUR) // midnight of the day, minus 4 h
        kind == "BILL" -> listOf(dueAt - DAY, dueAt + DAY)
        kind in TIMED_TRIPS -> listOf(dueAt - DAY, dueAt - 2 * HOUR)
        else -> listOf(dueAt)
    }

    /** The first notification time (kept for callers that need one). */
    fun notifyAt(kind: String, dueAt: Long, timeKnown: Boolean = true): Long =
        notifyTimes(kind, dueAt, timeKnown).first()

    private fun times(r: Reminder) = notifyTimes(r.kind, r.dueAt, r.timeKnown, waitlisted(r))

    /** A train with a PNR whose seat isn't confirmed yet. */
    fun waitlisted(r: Reminder): Boolean =
        r.kind == "TRAIN" && r.ref != null && r.status != Reminder.STATUS_CHART_PREPARED && com.dns.sms.parse.RailSms.notConfirmed(
            r.seat
        )

    /** The earliest notify time strictly after [after], or null. */
    fun next(items: List<Reminder>, after: Long): Long? =
        items.asSequence().flatMap { times(it) }.filter { it > after }.minOrNull()

    /** Notifications whose time falls in (lastFired, now]: at most one per reminder (the latest). */
    fun firings(items: List<Reminder>, lastFired: Long, now: Long): List<Firing> = items.mapNotNull { r ->
        times(r).filter { it in (lastFired + 1)..now }.maxOrNull()?.let { Firing(r, it, overdue = it > r.dueAt) }
    }

    /** Reminders with a notification in (lastFired, now]. */
    fun due(items: List<Reminder>, lastFired: Long, now: Long): List<Reminder> =
        firings(items, lastFired, now).map { it.reminder }

    /**
     * Start of the day [now] falls in: a trip, show or event stays on the Reminders tab for the whole
     * of its day and moves to Past after the day ends. (Bills stay until paid or marked done.)
     */
    fun startOfDay(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

    /** An unpaid bill whose due time has passed: shown in red with a Done button. */
    fun isOverdue(r: Reminder, now: Long): Boolean = r.kind == "BILL" && !r.dismissed && r.dueAt < now
}
