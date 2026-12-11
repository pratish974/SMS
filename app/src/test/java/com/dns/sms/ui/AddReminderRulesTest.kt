package com.dns.sms.ui

import com.dns.sms.ui.reminders.AddReminderProblem
import com.dns.sms.ui.reminders.AddReminderRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AddReminderRulesTest {
    private val now = 1_000_000L
    private val otp = "703423 is your OTP to continue on BookMyShow. OTP is confidential. Do not share it with anyone."
    private val bill = "Your electricity bill of Rs 840 is due on 20 Dec 2026."

    @Test
    fun needsTitleAndFutureTime() {
        assertEquals(AddReminderProblem.NO_TITLE, AddReminderRules.problem(" ", now + 1, null, now))
        assertEquals(AddReminderProblem.NO_TIME, AddReminderRules.problem("Pay", null, null, now))
        assertEquals(AddReminderProblem.PAST_TIME, AddReminderRules.problem("Pay", now - 1, null, now))
        assertNull(AddReminderRules.problem("Pay", now + 1, null, now))
    }

    @Test
    fun otpCannotBeAttached() {
        assertEquals(AddReminderProblem.INVALID_SMS, AddReminderRules.problem("test", now + 1, otp, now))
        assertNull(AddReminderRules.problem("Pay bill", now + 1, bill, now))
    }
}
