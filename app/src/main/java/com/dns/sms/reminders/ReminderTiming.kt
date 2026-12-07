package com.dns.sms.reminders

/** When to notify for a reminder (pure, tested). */
object ReminderTiming {
    private const val HOUR = 60 * 60 * 1000L
    private const val MINUTE = 60 * 1000L

    /**
     * Bills: the day before. Trips and shows: 2 hours before. A date-only trip ([timeKnown] false,
     * due at 23:59) is announced at 8 PM the evening before.
     */
    fun notifyAt(kind: String, dueAt: Long, timeKnown: Boolean = true): Long = when {
        kind == "BILL" -> dueAt - 24 * HOUR
        kind == "TRAIN" && !timeKnown -> dueAt - 27 * HOUR - 59 * MINUTE
        kind in TIMED_TRIPS -> dueAt - 2 * HOUR
        else -> dueAt
    }

    private val TIMED_TRIPS = setOf("MOVIE", "BUS", "FLIGHT", "TRAIN")

    /** The earliest notify time strictly after [after], or null. */
    fun next(items: List<Pair<String, Long>>, after: Long, timeKnown: (Int) -> Boolean = { true }): Long? =
        items.mapIndexed { i, (kind, due) -> notifyAt(kind, due, timeKnown(i)) }.filter { it > after }.minOrNull()

    /** Reminders whose notify time falls in (lastFired, now]. */
    fun <T> due(
        items: List<T>, kindOf: (T) -> String, dueOf: (T) -> Long, lastFired: Long, now: Long,
        timeKnownOf: (T) -> Boolean = { true },
    ): List<T> = items.filter { val n = notifyAt(kindOf(it), dueOf(it), timeKnownOf(it)); n in (lastFired + 1)..now }
}
