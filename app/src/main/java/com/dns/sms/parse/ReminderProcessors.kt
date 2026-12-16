package com.dns.sms.parse

import com.dns.sms.classify.OtpDetector
import com.dns.sms.data.*
import com.dns.sms.reminders.ReminderScheduler
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReminderProcessor @Inject constructor(
    private val dao: ReminderDao,
    private val scheduler: ReminderScheduler,
    @param:dagger.hilt.android.qualifiers.ApplicationContext private val ctx: android.content.Context,
    private val settings: com.dns.sms.settings.AppSettings,
) : MessageProcessor {
    override val key: String = "reminders"
    override val version: Int = ReminderParser.VERSION

    private var dirty = false

    override suspend fun process(sms: ScannedSms) {
        // "Payment received" from a biller: its earlier unpaid bills are done (shown as Paid in Past).
        if (ReminderParser.isBillPayment(sms.body)) {
            // Same biller, or a payment app / bank naming the bill's account digits or the biller.
            val key = com.dns.sms.classify.SenderKey.of(sms.address)
            dao.allUnpaidBills(sms.id).filter { BillPayments.pays(it, key, sms.body) }.forEach {
                dao.dismissWithStatus(it.id, Reminder.STATUS_PAID)
                dirty = true
            }
            return
        }
        if (!ReminderParser.mightMatch(sms.body)) return
        if (OtpDetector.isOtp(sms.body)) return
        val p = ReminderParser.parse(sms.address, sms.body, sms.date, ZoneId.systemDefault()) ?: return
        // The first scan covers years of SMS: long-past bills and trips would only clutter Past reminders.
        if (!p.cancelled && p.dueAt < System.currentTimeMillis() - PAST_LIMIT_MS) return
        // One trip per PNR: booking, chart-prepared and cancellation SMS all update the same reminder.
        val byRef = p.ref?.let { dao.forRef(p.kind, it) }
        if (p.cancelled) {
            if (byRef != null && !byRef.dismissed) { dao.dismiss(byRef.id); dirty = true }
            return
        }
        // Keep the user's "dismissed" across rescans (same SMS + kind is the same reminder).
        val existing = byRef ?: dao.forMessage(sms.id, p.kind)
        // A later SMS that gives only the date (DP:N.A.) must not drop a departure time we already have.
        val keptTime = existing?.takeIf { !p.timeKnown && it.timeKnown && sameDay(it.dueAt, p.dueAt) }
        val updated = Reminder(
            id = existing?.id ?: 0,
            kind = p.kind,
            title = p.title,
            detail = p.detail,
            dueAt = keptTime?.dueAt ?: p.dueAt,
            sourceMessageId = sms.id,
            threadId = sms.threadId,
            dismissed = existing?.dismissed ?: false,
            ref = p.ref,
            vehicleNo = p.vehicleNo ?: existing?.vehicleNo,
            fromCode = p.fromCode ?: existing?.fromCode,
            toCode = p.toCode ?: existing?.toCode,
            // A later SMS without a seat (e.g. a time change) keeps the one we already know.
            seat = p.seat ?: existing?.seat,
            timeKnown = p.timeKnown || keptTime != null,
            status = p.status ?: existing?.status,
            senderKey = p.senderKey ?: existing?.senderKey,
            amount = p.amount ?: existing?.amount,
            account = p.account ?: existing?.account,
            url = p.url ?: existing?.url,
            arriveAt = p.arriveAt ?: existing?.arriveAt,
            passenger = p.passenger ?: existing?.passenger,
            boarding = p.boarding ?: existing?.boarding,
            vehicleName = p.vehicleName ?: existing?.vehicleName,
        )
        val id = dao.upsert(updated).takeIf { it > 0 } ?: updated.id
        dirty = true
        // A trip that just got confirmed (waiting list -> seat) or its chart prepared: tell the user now,
        // with the seat. Only for fresh SMS, never while (re)scanning old ones.
        val now = System.currentTimeMillis()
        if (existing != null && !updated.dismissed && updated.dueAt > now && sms.date >= now - FRESH_MS &&
            ReminderUpdates.isNews(existing, updated) && settings.notifyReminders.value
        ) {
            runCatching {
                com.dns.sms.reminders.ReminderNotifier.post(
                    ctx,
                    updated.copy(id = id),
                    com.dns.sms.reminders.ReminderNotifier.Kind.UPDATED
                )
            }
        }
    }

    /** One alarm update per batch instead of one per reminder. */
    override suspend fun onBatchDone() {
        if (!dirty) return
        dirty = false
        scheduler.reschedule()
    }

    private fun sameDay(a: Long, b: Long): Boolean {
        val z = ZoneId.systemDefault()
        return java.time.Instant.ofEpochMilli(a).atZone(z).toLocalDate() == java.time.Instant.ofEpochMilli(b).atZone(z).toLocalDate()
    }

    private companion object {
        const val PAST_LIMIT_MS = 30L * 24 * 60 * 60 * 1000
        const val FRESH_MS = 6L * 60 * 60 * 1000
    }

    /** Parsed reminders are rebuilt on rescan, but dismissed ones stay so they never come back. */
    override suspend fun clear() = dao.clearParsedActive()
}

@Singleton
class OrderProcessor @Inject constructor(private val dao: OrderDao) : MessageProcessor {
    override val key: String = "orders"
    override val version: Int = OrderParser.VERSION

    override suspend fun process(sms: ScannedSms) {
        val p = OrderParser.parse(sms.address, sms.body, sms.date, ZoneId.systemDefault()) ?: return
        val existing = dao.get(p.key)
        if (existing == null || existing.statusAt <= sms.date) {
            dao.upsert(
                ShopOrder(
                    key = p.key, merchant = p.merchant, title = p.title, orderId = p.orderId ?: existing?.orderId,
                    status = p.status, statusAt = sms.date, url = p.url ?: existing?.url,
                    expectedAt = p.expectedAt ?: existing?.expectedAt, threadId = sms.threadId,
                ),
            )
        }
        dao.upsertEvent(OrderEvent(p.key, sms.id, p.status, sms.date))
    }

    override suspend fun clear() {
        dao.clearOrders()
        dao.clearEvents()
    }
}

/** Which reminder changes deserve a notification (pure, tested). */
object ReminderUpdates {
    private val waiting = Regex("""^(GNWL|RLWL|PQWL|TQWL|RSWL|RLGN|RAC|WL)\b""")

    fun isWaiting(seat: String?): Boolean = seat != null && waiting.containsMatchIn(seat)

    /** A seat newly confirmed (from none or a waiting list), or the chart newly prepared. */
    fun isNews(before: Reminder, after: Reminder): Boolean {
        val confirmed = after.seat != null && !isWaiting(after.seat) && (before.seat == null || isWaiting(before.seat))
        val chart = after.status == Reminder.STATUS_CHART_PREPARED && before.status != Reminder.STATUS_CHART_PREPARED
        return confirmed || chart
    }
}

/** Does a payment SMS settle a bill? (pure, tested) */
object BillPayments {
    private val amount = Regex("""(?:rs\.?|inr|₹)\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)

    /**
     * Yes when the payment comes from the biller itself, or when it names the bill's account (its last
     * 4 digits), or names the biller and the amounts don't disagree. Paytm / PhonePe / bank SMS for a
     * BESCOM bill are matched this way.
     */
    fun pays(bill: Reminder, paymentSenderKey: String, body: String): Boolean {
        if (bill.senderKey != null && bill.senderKey == paymentSenderKey) return true
        val text = body.take(1000)
        val last4 = bill.account?.filter { it.isDigit() }?.takeLast(4)?.takeIf { it.length == 4 }
        if (last4 != null && Regex("""(?<!\d)\d*$last4(?!\d)""").containsMatchIn(text)) return true
        val biller = bill.senderKey?.takeIf { it.length >= 4 && it.any { c -> c.isLetter() } } ?: return false
        if (!text.contains(biller, ignoreCase = true)) return false
        val paid = amount.find(text)?.groupValues?.get(1)?.let(Money::parse)
        val due = bill.amount?.let { a -> Money.parse(a.filter { it.isDigit() || it == '.' || it == ',' }) }
        return paid == null || due == null || paid.compareTo(due) == 0
    }
}
