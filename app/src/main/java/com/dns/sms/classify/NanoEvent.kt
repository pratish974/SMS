package com.dns.sms.classify

import com.dns.sms.data.Reminder
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Second level for SMS the rule parsers missed: the event model says "this looks like a bill, trip,
 * show or stay", and Gemini Nano reads the kind, a short title and the date. Everything is checked
 * before a reminder is made: known kind, a real date from today up to a year ahead, a short title.
 * Pure (tested).
 */
object NanoEvent {
    private const val MAX_BODY = 600
    private const val MAX_TITLE = 60
    private val kinds = setOf("BILL", "TRAIN", "FLIGHT", "BUS", "MOVIE", "HOTEL")
    private val date = Regex("""^(\d{4})-(\d{2})-(\d{2})$""")
    private val time = Regex("""^([01]?\d|2[0-3]):([0-5]\d)$""")

    fun prompt(sender: String, body: String, received: LocalDate): String = """
        Read this SMS received on $received in India. If it is about an upcoming bill payment, train, flight, bus,
        movie show or hotel stay, answer exactly four lines:
        KIND: BILL, TRAIN, FLIGHT, BUS, MOVIE or HOTEL
        TITLE: a short title (biller, movie name, hotel name or route)
        DATE: the due / travel / show / check-in date as YYYY-MM-DD
        TIME: HH:MM in 24 hours, or NONE
        Otherwise answer only: NONE. Payment confirmations, receipts, offers, ads and OTPs are NONE.
        Sender: ${sender.take(40)}
        SMS: ${body.take(MAX_BODY).replace('\n', ' ')}
    """.trimIndent()

    /** A reminder from Nano's answer, or null when it says NONE or anything fails the checks. */
    fun toReminder(
        answer: String?,
        sender: String,
        messageId: Long,
        threadId: Long?,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): Reminder? {
        val fields = answer?.lines()?.mapNotNull { line ->
            val i = line.indexOf(':')
            if (i <= 0) null else line.substring(0, i).trim().trimStart('*', '-', ' ')
                .uppercase() to line.substring(i + 1).trim().trim('*', ' ', '"')
        }?.toMap() ?: return null
        val kind = fields["KIND"]?.uppercase()?.takeIf { it in kinds } ?: return null
        val title = fields["TITLE"]?.takeIf { it.isNotBlank() && it.length <= MAX_TITLE && !it.equals("NONE", true) }
            ?: return null
        val d = fields["DATE"]?.let { date.matchEntire(it) }
            ?.let { m ->
                runCatching {
                    LocalDate.of(
                        m.groupValues[1].toInt(),
                        m.groupValues[2].toInt(),
                        m.groupValues[3].toInt()
                    )
                }.getOrNull()
            }
            ?: return null
        val today = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), zone).toLocalDate()
        if (d.isBefore(today) || d.isAfter(today.plusYears(1))) return null
        val t = fields["TIME"]?.let { time.matchEntire(it) }
            ?.let { LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
        val at = when {
            kind == "BILL" -> d.atTime(9, 0)
            t != null -> d.atTime(t)
            else -> d.atTime(com.dns.sms.reminders.ReminderTiming.DATE_ONLY_TIME)
        }.atZone(zone).toInstant().toEpochMilli()
        return Reminder(
            kind = kind, title = title, detail = null, dueAt = at, sourceMessageId = messageId, threadId = threadId,
            timeKnown = kind == "BILL" || t != null, aiMade = true,
            // A later payment SMS from the same biller marks it paid (see BillPayments).
            senderKey = SenderKey.of(sender).takeIf { kind == "BILL" },
        )
    }
}
