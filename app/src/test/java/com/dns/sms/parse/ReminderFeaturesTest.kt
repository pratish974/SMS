package com.dns.sms.parse

import com.dns.sms.classify.Category
import com.dns.sms.classify.RuleClassifier
import com.dns.sms.data.Reminder
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ReminderFeaturesTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private val received = ZonedDateTime.of(2026, 11, 19, 10, 0, 0, 0, ist).toInstant().toEpochMilli()

    @Test
    fun billsRememberTheirBiller() {
        val r = ReminderParser.parse(
            "VM-BESCOM",
            "Your electricity bill of Rs 1,535 is due on 05 Dec 2026.",
            received,
            ist
        )!!
        assertEquals("BILL", r.kind)
        assertEquals("BESCOM", r.senderKey)
    }

    @Test
    fun billPaymentConfirmations() {
        assertTrue(ReminderParser.isBillPayment("Payment of Rs 1535 received towards your electricity bill. Thank you."))
        assertTrue(ReminderParser.isBillPayment("Thank you for your payment of Rs.12,340 for HDFC Bank Credit Card XX1234"))
        assertTrue(ReminderParser.isBillPayment("Your Airtel postpaid bill has been paid successfully."))
        // Money received in a bank account is not a bill payment.
        assertFalse(ReminderParser.isBillPayment("Rs 500 credited to a/c XX12 by UPI. Payment received from RAHUL"))
        assertFalse(ReminderParser.isBillPayment("Your OTP for bill payment is 123456"))
        assertFalse(ReminderParser.isBillPayment("Your bill of Rs 500 is due on 5 Dec"))
    }

    @Test
    fun mixedBillAndOfferIsABill() {
        val body = "Please pay the due amount of Rs.97 by 03 Dec 2026. You can use Paytm to avail a discount of 9%"
        assertEquals("BILL", ReminderParser.parse("VM-ACTFBR", body, received, ist)!!.kind)
        assertEquals(Category.TRANSACTIONS, RuleClassifier.classify("VM-ACTFBR", body))
    }

    @Test
    fun movieNameScreenAndSeats() {
        val r = ReminderParser.parse(
            "VM-BMSHOW",
            "Booking ID: WXYZ123. Pushpa 2 (UA) Hindi on Fri, 04 Dec 2026 09:45 PM at PVR Phoenix Mall, Audi 3. Seats: GOLD-H12,H13 (2 Tickets)",
            received, ist,
        )!!
        assertEquals("MOVIE", r.kind)
        assertEquals("Pushpa 2", r.title)
        assertEquals("PVR Phoenix Mall", r.detail)
        assertEquals("Audi 3", r.vehicleNo)
        assertEquals("H12, H13", r.seat)
    }

    @Test
    fun movieWithoutNameKeepsGenericTitle() {
        val r = ReminderParser.parse(
            "BMSHOW",
            "Booking ID ABC123: 2 tickets for your movie at PVR Screen 3 on 22 Nov 2026 9:45 PM",
            received,
            ist
        )!!
        assertEquals("Movie show", r.title)
        assertEquals("Screen 3", r.vehicleNo)
    }

    @Test
    fun ticketConfirmationIsNews() {
        fun trip(seat: String?, status: String? = null) =
            Reminder(
                kind = "TRAIN",
                title = "A → B",
                detail = null,
                dueAt = 1,
                sourceMessageId = 1,
                threadId = 1,
                ref = "1234567890",
                seat = seat,
                status = status
            )
        assertTrue(ReminderUpdates.isNews(trip("WL 12"), trip("S12 44")))
        assertTrue(ReminderUpdates.isNews(trip(null), trip("B2 33")))
        assertTrue(ReminderUpdates.isNews(trip("S12 44"), trip("S12 44", Reminder.STATUS_CHART_PREPARED)))
        assertFalse(ReminderUpdates.isNews(trip("S12 44"), trip("S12 44")))
        assertFalse(ReminderUpdates.isNews(trip("WL 12"), trip("WL 5")))
        assertNull(trip(null).seat)
    }

    @Test
    fun trackingLinksWithoutScheme() {
        assertEquals(
            "https://amzn.in/d/abc12",
            OrderParser.trackingUrl("Your order has shipped. Track: amzn.in/d/abc12.")
        )
        assertEquals("https://example.com/t/9", OrderParser.trackingUrl("Track at https://example.com/t/9"))
        assertNull(OrderParser.trackingUrl("Your order has shipped. Call us at help@shop.in"))
        val o = OrderParser.parse(
            "AX-FLPKRT",
            "Your order for Bluetooth Speaker has been shipped. Track: fkrt.it/Xy12ab",
            received,
            ist
        )!!
        assertEquals("https://fkrt.it/Xy12ab", o.url)
    }
}

class BillPaymentsTest {
    private fun bill(senderKey: String?, account: String? = null, amount: String? = null) = Reminder(
        kind = "BILL", title = "x", detail = null, dueAt = 1, sourceMessageId = 1, threadId = 1,
        senderKey = senderKey, account = account, amount = amount,
    )

    @Test
    fun matchesSameBillerAccountDigitsOrBillerName() {
        assertTrue(BillPayments.pays(bill("BESCOM"), "BESCOM", "Payment received, thank you"))
        assertTrue(
            BillPayments.pays(
                bill("HDFCBK", account = "XX4321"),
                "PAYTMB",
                "Payment of Rs 12,340 for credit card ending 4321 successful"
            )
        )
        assertTrue(
            BillPayments.pays(
                bill("BESCOM", amount = "₹ 1,535"),
                "PHONPE",
                "Payment of Rs 1535 to BESCOM for electricity bill is successful"
            )
        )
        // Biller named but a different amount: not this bill.
        assertFalse(
            BillPayments.pays(
                bill("BESCOM", amount = "₹ 1,535"),
                "PHONPE",
                "Payment of Rs 99 to BESCOM is successful"
            )
        )
        // Nothing in common.
        assertFalse(
            BillPayments.pays(
                bill("BESCOM", account = "XX1234"),
                "AIRTEL",
                "Payment of Rs 499 received for your postpaid bill"
            )
        )
        // Digits must stand alone: 14321 is not ...4321's neighbour 43210.
        assertFalse(BillPayments.pays(bill("X1", account = "XX4321"), "OTHER", "Paid Rs 5 to card 43210 successfully"))
    }
}
