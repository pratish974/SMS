package com.dns.sms.parse

import com.dns.sms.classify.OtpDetector
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * "Set reminder?" for a date in an SMS that didn't become a reminder by itself (a meeting, an
 * appointment, a renewal). Suggests the first date from now on, at its time or 9 AM. Pure.
 */
object DateSuggestion {
    private const val MAX_DAYS_AHEAD = 365L
    private val SUGGESTED_TIME: LocalTime = LocalTime.of(9, 0)

    fun suggest(
        sender: String,
        body: String,
        receivedAt: Long,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): Long? = runCatching {
        if (body.isBlank() || OtpDetector.isOtp(body)) return null
        // Bills, trips, shows and stays already become reminders on their own.
        if (ReminderParser.parse(sender, body, receivedAt, zone) != null) return null
        val ref = ZonedDateTime.ofInstant(Instant.ofEpochMilli(receivedAt), zone)
        val limit = now + MAX_DAYS_AHEAD * 24 * 60 * 60 * 1000
        DateExtractor.findAll(body.take(1000), ref).asSequence()
            .map { it.date.atTime(it.time ?: SUGGESTED_TIME).atZone(zone).toInstant().toEpochMilli() }
            .firstOrNull { it in (now + 1)..limit }
    }.getOrNull()
}
