package com.dns.sms.parse

import com.dns.sms.classify.NanoDetails
import com.dns.sms.data.Reminder
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** The paper's per-type extractors (Fig. 2) and card fields (Fig. 3), without Gemini Nano. */
class CardDetailsTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private val received = ZonedDateTime.of(2026, 11, 19, 10, 0, 0, 0, ist).toInstant().toEpochMilli()
    private fun at(m: Int, d: Int, h: Int, min: Int) =
        ZonedDateTime.of(2026, m, d, h, min, 0, 0, ist).toInstant().toEpochMilli()

    @Test
    fun billAmountAccountAndPayLink() {
        val r = ReminderParser.parse(
            "VM-TGGASP",
            "Dear customer, your gas bill of Rs 1535.00 for consumer no 500001261234 is due on 05 Dec 2026. Pay at tggas.in/pay",
            received, ist,
        )!!
        assertEquals("BILL", r.kind)
        assertEquals("₹ 1,535", r.amount)
        assertEquals("XX1234", r.account)
        assertEquals("https://tggas.in/pay", r.url)
    }

    @Test
    fun cardEndingDigits() {
        val r = ReminderParser.parse(
            "VM-HDFCBK",
            "Your HDFC Bank Credit Card ending 4321 statement: total due Rs 12,340.00. Payment due date 05-Dec-26.",
            received,
            ist
        )!!
        assertEquals("XX4321", r.account)
    }

    @Test
    fun flightLikeThePaper() {
        val r = ReminderParser.parse(
            "AD-SPJETT",
            "Dear MR. KUMAR: Your SpiceJet PNR is B59PGI for SG 722 on 03 Dec 2026 (VNS-BLR: 09:10-11:40). Web check-in is open. Your e-ticket is confirmed.",
            received, ist,
        )!!
        assertEquals("FLIGHT", r.kind)
        assertEquals("VNS → BLR", r.title)
        assertEquals("SG 722", r.vehicleNo)
        assertEquals("B59PGI", r.ref)
        assertEquals(at(12, 3, 9, 10), r.dueAt)
        assertEquals(at(12, 3, 11, 40), r.arriveAt)
        assertEquals("MR. KUMAR", r.passenger)
    }

    @Test
    fun overnightArrivalIsNextDay() {
        val r = ReminderParser.parse(
            "AD-INDGOI",
            "Booking confirmed! Flight 6E 2134 DEL-BOM, departure 25 Nov 2026 23:30, arrival 01:45. PNR XYZ12A",
            received,
            ist
        )!!
        assertEquals(at(11, 26, 1, 45), r.arriveAt)
        assertEquals("XYZ12A", r.ref)
    }

    @Test
    fun trainBoardingAndName() {
        val r = ReminderParser.parse(
            "VM-IRCTCI",
            "PNR:4448503136,TRN:12627 KARNATAKA EXP,DOJ:28-01-27,SL,SBC-NDLS,DP:20:00,Boarding at YPR only,NAME,S12 44,Fare:855",
            received, ist,
        )!!
        assertEquals("KARNATAKA EXP", r.vehicleName)
        assertEquals("YPR", r.boarding)
        assertEquals("12627", r.vehicleNo)
    }

    @Test
    fun accountMasking() {
        assertEquals("XX1234", ReminderParser.maskAccount("500001261234"))
        assertEquals("XX1234", ReminderParser.maskAccount("XXXX1234"))
        assertEquals("12345", ReminderParser.maskAccount("12345"))
    }

    // ---- Gemini Nano fill-in: only gaps, only checked values ----

    private fun reminder(kind: String, title: String = "x") =
        Reminder(kind = kind, title = title, detail = null, dueAt = at(12, 3, 9, 10), sourceMessageId = 1, threadId = 1)

    @Test
    fun nanoFillsMovieGaps() {
        val r =
            NanoDetails.apply(reminder("MOVIE", "Movie show"), "MOVIE: Pushpa 2\nSCREEN: Audi 3\nSEATS: H12, H13", ist)
        assertEquals("Pushpa 2", r.title)
        assertEquals("Audi 3", r.vehicleNo)
        assertEquals("H12, H13", r.seat)
    }

    @Test
    fun nanoNeverOverwritesOrAcceptsJunk() {
        val known = reminder("MOVIE", "Dune").copy(seat = "A1")
        assertEquals(known, NanoDetails.apply(known, "MOVIE: Something else\nSEATS: Z9\nSCREEN: NONE", ist))
        val flight = NanoDetails.apply(reminder("FLIGHT"), "FROM: Mumbai\nTO: DEL\nARRIVAL: 25:99", ist)
        assertNull(flight.fromCode)
        assertNull(flight.arriveAt)
        assertEquals("DEL", flight.toCode)
        assertEquals(reminder("BILL"), NanoDetails.apply(reminder("BILL"), null, ist))
    }

    @Test
    fun nanoFillsFlightAndBill() {
        val f = NanoDetails.apply(reminder("FLIGHT", "Flight SG 722"), "FROM: VNS\nTO: BLR\nARRIVAL: 11:40", ist)
        assertEquals("VNS → BLR", f.title)
        assertEquals(at(12, 3, 11, 40), f.arriveAt)
        val b = NanoDetails.apply(reminder("BILL"), "AMOUNT: 1535.00\nACCOUNT: 500001261234", ist)
        assertEquals("₹ 1,535", b.amount)
        assertEquals("XX1234", b.account)
    }

    @Test
    fun gapsDetected() {
        assertTrue(NanoDetails.hasGaps(reminder("MOVIE", "Movie show")))
        assertTrue(NanoDetails.hasGaps(reminder("BILL")))
        assertFalse(NanoDetails.hasGaps(reminder("BILL").copy(amount = "₹ 1", account = "XX1")))
        assertFalse(NanoDetails.hasGaps(reminder("TRAIN")))
    }
}
