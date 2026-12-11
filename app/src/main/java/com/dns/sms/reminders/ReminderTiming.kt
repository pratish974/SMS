package com.dns.sms.reminders

import com.dns.sms.data.Reminder
import java.time.LocalTime

/** When to notify for a reminder (pure, tested). */
object ReminderTiming {
    private const val HOUR = 60 * 60 * 1000L

    /** The due time stored for a date-only trip ([Reminder.timeKnown] false): the end of that day. */
    val DATE_ONLY_TIME: LocalTime = LocalTime.of(23, 59)
    private val DATE_ONLY_OFFSET_MS = DATE_ONLY_TIME.toSecondOfDay() * 1000L

    private val TIMED_TRIPS = setOf("MOVIE", "BUS", "FLIGHT", "TRAIN")

    /**
     * Bills: the day before. Trips and shows: 2 hours before. A date-only reminder ([timeKnown]
     * false, due at [DATE_ONLY_TIME]) is announced at 8 PM the evening before.
     */
    fun notifyAt(kind: String, dueAt: Long, timeKnown: Boolean = true): Long = when {
        !timeKnown -> dueAt - DATE_ONLY_OFFSET_MS - 4 * HOUR // midnight of the day, minus 4 h
        kind == "BILL" -> dueAt - 24 * HOUR
        kind in TIMED_TRIPS -> dueAt - 2 * HOUR
        else -> dueAt
    }

    private fun notifyAt(r: Reminder): Long = notifyAt(r.kind, r.dueAt, r.timeKnown)

    /** The earliest notify time strictly after [after], or null. */
    fun next(items: List<Reminder>, after: Long): Long? =
        items.asSequence().map(::notifyAt).filter { it > after }.minOrNull()

    /** Reminders whose notify time falls in (lastFired, now]. */
    fun due(items: List<Reminder>, lastFired: Long, now: Long): List<Reminder> =
        items.filter { notifyAt(it) in (lastFired + 1)..now }
}
