package com.dns.sms.classify

import com.dns.sms.data.Reminder
import com.dns.sms.parse.RailSms
import com.dns.sms.reminders.ReminderTiming
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

class MissedEventTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private val now = ZonedDateTime.of(2026, 12, 15, 10, 0, 0, 0, ist).toInstant().toEpochMilli()
    private fun local(ms: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ist)

    @Test
    fun nanoAnswerBecomesAReminder() {
        val r = NanoEvent.toReminder(
            "KIND: MOVIE\nTITLE: Dune Part Three\nDATE: 2026-12-20\nTIME: 18:30",
            "VM-BESCOM",
            7,
            3,
            now,
            ist
        )!!
        assertEquals("MOVIE", r.kind)
        assertEquals("Dune Part Three", r.title)
        assertEquals(LocalDateTime.of(2026, 12, 20, 18, 30), local(r.dueAt))
        assertTrue(r.aiMade)
        assertEquals(7L, r.sourceMessageId)
        // Markdown-ish answers still read; no time -> date-only.
        val h = NanoEvent.toReminder(
            "**KIND:** HOTEL\n**TITLE:** Lemon Tree Pune\n**DATE:** 2026-12-24\n**TIME:** NONE",
            "VM-BESCOM",
            8,
            3,
            now,
            ist
        )!!
        assertFalse(h.timeKnown)
        assertNull(h.senderKey)
        val bill = NanoEvent.toReminder(
            "KIND: BILL\nTITLE: BESCOM\nDATE: 2026-12-20\nTIME: NONE",
            "VM-BESCOM-S",
            9,
            3,
            now,
            ist
        )!!
        assertEquals(SenderKey.of("VM-BESCOM-S"), bill.senderKey)
    }

    @Test
    fun badAnswersMakeNothing() {
        assertNull(NanoEvent.toReminder("NONE", "VM-BESCOM", 1, 1, now, ist))
        assertNull(NanoEvent.toReminder(null, "VM-X", 1, 1, now, ist))
        assertNull(
            NanoEvent.toReminder(
                "KIND: PARTY\nTITLE: x\nDATE: 2026-12-20\nTIME: NONE",
                "VM-BESCOM",
                1,
                1,
                now,
                ist
            )
        ) // unknown kind
        assertNull(
            NanoEvent.toReminder(
                "KIND: BILL\nTITLE: BESCOM\nDATE: 2026-12-01\nTIME: NONE",
                "VM-BESCOM",
                1,
                1,
                now,
                ist
            )
        ) // in the past
        assertNull(
            NanoEvent.toReminder(
                "KIND: BILL\nTITLE: BESCOM\nDATE: 2029-01-01\nTIME: NONE",
                "VM-BESCOM",
                1,
                1,
                now,
                ist
            )
        ) // too far
        assertNull(
            NanoEvent.toReminder(
                "KIND: BILL\nTITLE: BESCOM\nDATE: 20/12/2026\nTIME: NONE",
                "VM-BESCOM",
                1,
                1,
                now,
                ist
            )
        ) // wrong format
        assertNull(NanoEvent.toReminder("KIND: BILL\nDATE: 2026-12-20", "VM-BESCOM", 1, 1, now, ist)) // no title
    }

    @Test
    fun eventLabelsComeFromTheParsers() {
        val inbox = listOf(
            SmartLabels.Inbox(1, "VM-BESCOM", "Bill due on 05 Dec"),
            SmartLabels.Inbox(2, "+919800012345", "dinner?"),
            SmartLabels.Inbox(3, "VM-HDFCBK", "Your OTP is 123456"),
        )
        val out = EventLabels.build(inbox) { if (it.id == 1L) "BILL" else null }
        assertEquals(listOf(true, false), out.map { it.spam })
    }

    @Test
    fun railSmsFormats() {
        val pnr = "1234567890"
        RailSms.pnrStatus(pnr) shouldBe RailSms.Sms("139", "PNR 1234567890")
        RailSms.spot("12627") shouldBe RailSms.Sms("139", "SPOT 12627")
        RailSms.schedule("12627") shouldBe RailSms.Sms("139", "TIME 12627")
        RailSms.meal(pnr) shouldBe RailSms.Sms("139", "MEAL 1234567890")
        RailSms.seatOccupied(pnr, "S4 32") shouldBe RailSms.Sms(
            "139",
            "SEAT 1234567890 S4 32 OCCUPIED BY UNKNOWN PASSENGER"
        )
        RailSms.complaint(pnr, "Overcharging  for food in coach B2") shouldBe RailSms.Sms(
            "139",
            "OVERCHARGING FOR FOOD IN COACH B2 PNR 1234567890"
        )
        assertEquals("PNR 1234567890", RailSms.complaint(pnr, "").body)
        // Coach Mitra 06:00-22:00 IST, else a 139 complaint.
        RailSms.coachService(
            pnr,
            RailSms.CoachService.LIGHT_AC,
            java.time.LocalTime.of(14, 0)
        ) shouldBe RailSms.Sms("58888", "CLEAN 1234567890 E", "9200003232")
        RailSms.coachService(
            pnr,
            RailSms.CoachService.CLEANING,
            java.time.LocalTime.of(6, 0)
        ) shouldBe RailSms.Sms("58888", "CLEAN 1234567890 C", "9200003232")
        RailSms.coachService(pnr, RailSms.CoachService.WATER, java.time.LocalTime.of(22, 0)) shouldBe RailSms.Sms(
            "139",
            "WATER REFILL NEEDED PNR 1234567890"
        )
        assertEquals("S4 32", RailSms.coachSeat("S4/32"))
        assertNull(RailSms.coachSeat("WL 12"))
        assertTrue(RailSms.validPnr(pnr))
        assertFalse(RailSms.validPnr("AB12CD"))
        assertTrue(RailSms.validTrain("12627"))
        assertFalse(RailSms.validTrain("6E 2134"))
        assertTrue(RailSms.notConfirmed("WL 12"))
        assertTrue(RailSms.notConfirmed("RLWL/5"))
        assertFalse(RailSms.notConfirmed("S12 44"))
        assertFalse(RailSms.notConfirmed(null))
    }

    @Test
    fun smartRepliesParsing() {
        assertEquals(
            listOf("Sure, see you at 6", "Running late", "Can we do 7?"),
            NanoReplies.parse("1. Sure, see you at 6\n- Running late\n\"Can we do 7?\"\nOkay")
        )
        NanoReplies.parse(null) shouldBe emptyList<String>()
        assertEquals(listOf("Ok"), NanoReplies.parse("Here are replies:\nOk\nMe: hi"))
        assertTrue(NanoReplies.prompt(listOf(false to "Are you coming?")).contains("Them: Are you coming?"))
    }

    @Test
    fun setReminderSuggestion() {
        val received = now - 3_600_000
        // A meeting date that no parser turns into a reminder: suggested at 9 AM, or its time.
        val at = com.dns.sms.parse.DateSuggestion.suggest(
            "+919800012345",
            "Parent teacher meeting on 20 Dec 2026, please come",
            received,
            now,
            ist
        )!!
        assertEquals(LocalDateTime.of(2026, 12, 20, 9, 0), local(at))
        val t = com.dns.sms.parse.DateSuggestion.suggest(
            "+919800012345",
            "Dentist appointment 18/12/2026 at 5:30 PM",
            received,
            now,
            ist
        )!!
        assertEquals(LocalDateTime.of(2026, 12, 18, 17, 30), local(t))
        // Past dates, OTPs and bills (already automatic) get no suggestion.
        assertNull(
            com.dns.sms.parse.DateSuggestion.suggest(
                "+919800012345",
                "Meeting was on 01 Dec 2026",
                received,
                now,
                ist
            )
        )
        assertNull(
            com.dns.sms.parse.DateSuggestion.suggest(
                "VM-HDFCBK",
                "OTP 123456 valid till 20 Dec 2026",
                received,
                now,
                ist
            )
        )
        assertNull(
            com.dns.sms.parse.DateSuggestion.suggest(
                "VM-BESCOM",
                "Your electricity bill of Rs 1,535 is due on 20 Dec 2026.",
                received,
                now,
                ist
            )
        )
    }

    @Test
    fun waitlistedTrainsGetATwoDaysBeforeReminder() {
        val h = 3_600_000L
        val due = 1000 * h
        val wl = Reminder(
            kind = "TRAIN",
            title = "x",
            detail = null,
            dueAt = due,
            sourceMessageId = 1,
            threadId = 1,
            ref = "1234567890",
            seat = "WL 12"
        )
        assertTrue(ReminderTiming.waitlisted(wl))
        assertEquals(
            listOf(due - 48 * h, due - 24 * h, due - 2 * h),
            ReminderTiming.notifyTimes("TRAIN", due, true, notConfirmed = true)
        )
        assertFalse(ReminderTiming.waitlisted(wl.copy(seat = "S12 44")))
        assertFalse(ReminderTiming.waitlisted(wl.copy(status = Reminder.STATUS_CHART_PREPARED)))
    }

    private infix fun <T> T.shouldBe(expected: T) = assertEquals(expected, this)
}
