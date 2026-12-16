package com.dns.sms.parse

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class HotelWalletCardTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private val received = ZonedDateTime.of(2026, 11, 19, 10, 0, 0, 0, ist).toInstant().toEpochMilli()
    private fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(ist).toLocalDate()

    @Test
    fun hotelBookingBecomesAStay() {
        val r = ReminderParser.parse(
            "VM-MMTRIP",
            "Your booking at Taj Malabar, Kochi is confirmed. Check-in: 12 Dec 2026, Check-out: 14 Dec 2026. Booking ID: NH7812345.",
            received, ist,
        )!!
        assertEquals("HOTEL", r.kind)
        assertEquals("Taj Malabar", r.title)
        assertEquals("NH7812345", r.ref)
        assertEquals(LocalDate.of(2026, 12, 12), day(r.dueAt))
        assertEquals(LocalDate.of(2026, 12, 14), day(r.arriveAt!!))
        assertFalse(r.timeKnown)
    }

    @Test
    fun hotelWithCheckInTimeAndBrandName() {
        val r = ReminderParser.parse(
            "AD-OYOROM",
            "Hi, your stay at OYO 1234 Sunrise Residency is booked. Check-in 05/12/2026 12:00 PM. Reservation ID OYO-ABC123",
            received,
            ist,
        )!!
        assertEquals("HOTEL", r.kind)
        assertTrue(r.timeKnown)
        assertEquals("OYO-ABC123", r.ref)
    }

    @Test
    fun notAHotel() {
        // No check-in date: an offer, not a booking.
        assertNull(
            ReminderParser.parse(
                "VM-OYOROM",
                "Flat 50% off on hotels this weekend! Book now on OYO.",
                received,
                ist
            )
        )
        // Flights stay flights even when the SMS mentions web check-in.
        val f = ReminderParser.parse(
            "VM-INDIGO",
            "PNR AB12CD: 6E 2134 BOM-DEL on 12 Dec 2026 06:15. Web check-in open now.",
            received,
            ist
        )
        assertNotEquals("HOTEL", f?.kind)
    }

    @Test
    fun creditCardBillsAreTaggedAsCardDues() {
        val card = ReminderParser.parse(
            "VM-HDFCBK",
            "Your HDFC Bank Credit Card XX4321 statement: total amount due Rs 12,340 is due on 05 Dec 2026.",
            received,
            ist
        )!!
        assertEquals("BILL", card.kind)
        assertEquals(ReminderParser.CREDIT_CARD, card.detail)
        val power = ReminderParser.parse(
            "VM-BESCOM",
            "Your electricity bill of Rs 1,535 is due on 05 Dec 2026.",
            received,
            ist
        )!!
        assertNull(power.detail)
    }

    @Test
    fun walletBalanceOnlyFromTheWalletItself() {
        val w = FinanceParser.parse(
            "VM-PAYTMB-S",
            "Rs 200 paid to Swiggy from Paytm Wallet. Updated wallet balance: Rs 1,250.50"
        )!!
        assertEquals("Paytm", w.bank)
        assertEquals(FinanceParser.WALLET, w.mask)
        assertEquals("1250.50", w.balance!!.toPlainString())
        // A bank SMS that mentions a wallet top-up updates the bank account, never the wallet.
        val bank =
            FinanceParser.parse("VM-HDFCBK", "Rs 500 debited from A/c XX1234 to Paytm wallet. Avl bal Rs 10,000")!!
        assertEquals("XX1234", bank.mask)
        assertNotEquals("Paytm", bank.bank)
        // Wallet named by someone else (no account number): ignored.
        assertNull(
            FinanceParser.parse(
                "VM-SWIGGY",
                "Refund of Rs 120 added to your Paytm Wallet. Wallet balance Rs 300"
            )
        )
    }

    @Test
    fun movieNameAfterConfirmation() {
        val r = ReminderParser.parse(
            "VM-PVRCIN",
            "Booking confirmed! Dune Part Three on 19 Dec 2026 at 06:30 PM, PVR Phoenix, Screen 3, Seats: H12,H13. Booking ID 77812.",
            received,
            ist
        )!!
        assertEquals("MOVIE", r.kind)
        assertEquals("Dune Part Three", r.title)
    }
}
