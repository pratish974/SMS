package com.dns.sms.parse

import com.dns.sms.classify.OtpDetector
import com.dns.sms.reminders.ReminderTiming
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class TrainTicketParserTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private val received = ZonedDateTime.of(2026, 11, 19, 10, 0, 0, 0, ist).toInstant().toEpochMilli()
    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int) = ZonedDateTime.of(y, m, d, h, min, 0, 0, ist).toInstant().toEpochMilli()

    // Verbatim from the user's phone.
    private val dateOnly = "PNR:4448503136,TRN:16338,DOJ:28-01-27,SL,KKW-BSR,DP:N.A.,Boarding at KKW only, SNEHA BIRJE,S12 44, Fare:355,C Fee:11.8+PG -IRCTC"

    @Test fun irctcBookingWithoutDepartureTime() {
        assertTrue(ReminderParser.mightMatch(dateOnly))
        assertFalse(OtpDetector.isOtp(dateOnly))
        val r = ReminderParser.parse("AD-IRCTCI", dateOnly, received, ist)!!
        assertEquals("TRAIN", r.kind)
        assertEquals("4448503136", r.ref)
        assertEquals("16338", r.vehicleNo)
        assertEquals("KKW", r.fromCode)
        assertEquals("BSR", r.toCode)
        assertEquals("S12 44", r.seat)
        assertFalse(r.timeKnown)
        assertEquals(at(2027, 1, 28, 23, 59), r.dueAt)
        assertEquals("KKW → BSR", r.title)
    }

    @Test fun irctcBookingWithDepartureTime() {
        val r = ReminderParser.parse(
            "VM-IRCTCI",
            "PNR:7005588237,TRN:22105,DOJ:09-12-26,2S,DR-PUNE,DP:05:53,Boarding at DR only, PRATISH,D6 67, Fare:150,C Fee:11.8+PG -IRCTC",
            received, ist,
        )!!
        assertEquals("DR", r.fromCode)
        assertEquals("PUNE", r.toCode)
        assertEquals("D6 67", r.seat)
        assertTrue(r.timeKnown)
        assertEquals(at(2026, 12, 9, 5, 53), r.dueAt)
    }

    @Test fun waitlistAndSeveralPassengers() {
        val wl = ReminderParser.parse("IRCTCI", "PNR:1234567890,TRN:12127,DOJ:05-12-26,3A,CSMT-PUNE,DP:06:40,Boarding at CSMT only, A KUMAR,WL 12, Fare:900", received, ist)!!
        assertEquals("WL 12", wl.seat)
        val two = ReminderParser.parse("IRCTCI", "PNR:1234567891,TRN:12127,DOJ:05-12-26,3A,CSMT-PUNE,DP:06:40,Boarding at CSMT only, A KUMAR+1,B2 33,B2 34, Fare:1800", received, ist)!!
        assertEquals("B2 33, B2 34", two.seat)
    }

    @Test fun cancellationAndPast() {
        val c = ReminderParser.parse("IRCTCI", "PNR:4448503136,TRN:16338 ticket has been cancelled. Refund of Rs 300 will be credited.", received, ist)!!
        assertTrue(c.cancelled)
        assertEquals("4448503136", c.ref)
        assertNull(ReminderParser.parse("IRCTCI", "PNR:4448503136,TRN:16338,DOJ:01-10-26,SL,KKW-BSR,DP:N.A.,S12 44", received, ist))
        // Running-status style messages without a PNR are still ignored.
        assertNull(ReminderParser.parse("IRCTCI", "Train 12345 coach B2 berth 33 on 25 Nov 2026 07:05", received, ist))
    }

    // Status word after the route (assumed variant).
    @Test
    fun chartPrepared() {
        val r = ReminderParser.parse(
            "VM-IRCTCI",
            "PNR:5007996984,TRN:19412,DOJ:11-12-26,3A,CDG-GNC,DP:17:55,Chart Prepared,P1-B5,42",
            received, ist,
        )!!
        assertEquals(com.dns.sms.data.Reminder.STATUS_CHART_PREPARED, r.status)
        assertEquals("CDG", r.fromCode)
        assertEquals(at(2026, 12, 11, 17, 55), r.dueAt)
        assertNull(ReminderParser.parse("IRCTCI", dateOnly, received, ist)!!.status)
        // IRCTC's chart SMS puts the status first.
        val chart = ReminderParser.parse(
            "IRCTCI",
            "Chart Prepared. PNR:4448503136,TRN:16338,DOJ:28-01-27,SL,KKW-BSR,DP:N.A., SNEHA BIRJE,S12 45 -IRCTC",
            received,
            ist,
        )!!
        assertEquals(com.dns.sms.data.Reminder.STATUS_CHART_PREPARED, chart.status)
        assertEquals("S12 45", chart.seat)
    }

    @Test fun trainLeadTimes() {
        val h = 3_600_000L
        val due = at(2027, 1, 28, 23, 59)
        assertEquals(at(2027, 1, 27, 20, 0), ReminderTiming.notifyAt("TRAIN", due, timeKnown = false))
        assertEquals(listOf(100 * h - 24 * h, 100 * h - 2 * h), ReminderTiming.notifyTimes("TRAIN", 100 * h))
    }
}
