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
        assertEquals(100 * h - 2 * h, ReminderTiming.notifyAt("FLIGHT", 100 * h))
        assertEquals(100 * h, ReminderTiming.notifyAt("MANUAL", 100 * h))
    }

    @Test fun nextAndDue() {
        fun r(kind: String, due: Long) =
            Reminder(kind = kind, title = kind, detail = null, dueAt = due, sourceMessageId = null, threadId = null)

        val items = listOf(r("MANUAL", 10 * h), r("FLIGHT", 20 * h), r("BILL", 50 * h))
        assertEquals(10 * h, ReminderTiming.next(items, 0))
        assertEquals(18 * h, ReminderTiming.next(items, 10 * h))
        assertNull(ReminderTiming.next(items, 30 * h))
        val due = ReminderTiming.due(items, lastFired = 5 * h, now = 19 * h)
        assertEquals(listOf("MANUAL", "FLIGHT"), due.map { it.kind })
        // Never fires twice: the next window starts where this one ended.
        assertEquals(emptyList<Reminder>(), ReminderTiming.due(items, 19 * h, 19 * h))
    }
}
