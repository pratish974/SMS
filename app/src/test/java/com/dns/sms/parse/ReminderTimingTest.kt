package com.dns.sms.parse

import com.dns.sms.data.Reminder
import com.dns.sms.reminders.ReminderTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReminderTimingTest {
    private val h = 3_600_000L

    @Test fun leadTimes() {
        assertEquals(100 * h - 24 * h, ReminderTiming.notifyAt("BILL", 100 * h))
        assertEquals(listOf(100 * h - 24 * h, 100 * h - 2 * h), ReminderTiming.notifyTimes("FLIGHT", 100 * h))
        assertEquals(100 * h, ReminderTiming.notifyAt("MANUAL", 100 * h))
    }

    @Test fun nextAndDue() {
        fun r(kind: String, due: Long) =
            Reminder(kind = kind, title = kind, detail = null, dueAt = due, sourceMessageId = null, threadId = null)

        val items = listOf(r("MANUAL", 10 * h), r("FLIGHT", 20 * h), r("BILL", 50 * h))
        assertEquals(10 * h, ReminderTiming.next(items, 0))
        assertEquals(18 * h, ReminderTiming.next(items, 10 * h))
        // Bill: a day before (26 h) and once more a day after its due time if unpaid (74 h); then never.
        assertEquals(26 * h, ReminderTiming.next(items, 20 * h))
        assertEquals(74 * h, ReminderTiming.next(items, 30 * h))
        assertNull(ReminderTiming.next(items, 74 * h))
        val due = ReminderTiming.due(items, lastFired = 5 * h, now = 19 * h)
        assertEquals(listOf("MANUAL", "FLIGHT"), due.map { it.kind })
        // Never fires twice: the next window starts where this one ended.
        assertEquals(emptyList<Reminder>(), ReminderTiming.due(items, 19 * h, 19 * h))
    }

    private fun r(kind: String, due: Long, timeKnown: Boolean = true) =
        Reminder(
            kind = kind,
            title = kind,
            detail = null,
            dueAt = due,
            sourceMessageId = null,
            threadId = null,
            timeKnown = timeKnown
        )

    @Test
    fun tripsNotify24hAnd2hBefore() {
        assertEquals(listOf(76 * h, 98 * h), ReminderTiming.notifyTimes("TRAIN", 100 * h))
        assertEquals(listOf(76 * h, 98 * h), ReminderTiming.notifyTimes("MOVIE", 100 * h))
    }

    @Test
    fun overdueBillFiresOnceAsOverdue() {
        val bill = r("BILL", 50 * h)
        val before = ReminderTiming.firings(listOf(bill), 0, 30 * h).single()
        assertEquals(false, before.overdue)
        val after = ReminderTiming.firings(listOf(bill), 30 * h, 80 * h).single()
        assertEquals(true, after.overdue)
        assertEquals(emptyList<ReminderTiming.Firing>(), ReminderTiming.firings(listOf(bill), 80 * h, 1000 * h))
    }

    @Test
    fun missedFiringsCollapseToOne() {
        // Phone off for both a trip's 24 h and 2 h notifications: only one notification.
        assertEquals(1, ReminderTiming.firings(listOf(r("FLIGHT", 100 * h)), 0, 99 * h).size)
    }

    @Test
    fun overdueOnlyForUnpaidBills() {
        assertEquals(true, ReminderTiming.isOverdue(r("BILL", 10 * h), 11 * h))
        assertEquals(false, ReminderTiming.isOverdue(r("BILL", 10 * h), 9 * h))
        assertEquals(false, ReminderTiming.isOverdue(r("BILL", 10 * h).copy(dismissed = true), 11 * h))
        assertEquals(false, ReminderTiming.isOverdue(r("TRAIN", 10 * h), 11 * h))
    }

    @Test
    fun startOfDay() {
        val ist = java.time.ZoneId.of("Asia/Kolkata")
        val t = java.time.ZonedDateTime.of(2026, 12, 15, 18, 30, 0, 0, ist)
        assertEquals(
            t.toLocalDate().atStartOfDay(ist).toInstant().toEpochMilli(),
            ReminderTiming.startOfDay(t.toInstant().toEpochMilli(), ist)
        )
    }
}
