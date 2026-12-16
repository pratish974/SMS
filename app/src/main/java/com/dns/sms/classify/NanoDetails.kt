package com.dns.sms.classify

import com.dns.sms.data.Reminder
import com.dns.sms.parse.Money
import com.dns.sms.parse.ReminderParser
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * Gemini Nano as a second reader for reminder cards (pure, tested). The regex parsers always run first
 * and work on every phone; when a card is still missing something (a movie's name, a flight's route or
 * arrival, a bill's amount or account), Nano reads the source SMS and fills in only the missing,
 * checked fields. Nothing is ever overwritten.
 */
object NanoDetails {
    private const val MAX_BODY = 500
    private val iata = Regex("""^[A-Z]{3}$""")
    private val hhmm = Regex("""^([01]?\d|2[0-3])[:.]([0-5]\d)$""")
    private val seatList =
        Regex("""^[A-Z]{1,2}\s?\d{1,3}(?:\s*,\s*[A-Z]{1,2}\s?\d{1,3}){0,9}$""", RegexOption.IGNORE_CASE)
    private val screenText = Regex("""^(?:screen|audi(?:torium)?)\s*\d{1,2}$""", RegexOption.IGNORE_CASE)

    /** True when [r] has a gap Nano could fill. */
    fun hasGaps(r: Reminder): Boolean = when (r.kind) {
        "MOVIE" -> r.title == "Movie show" || r.seat == null || r.vehicleNo == null
        "FLIGHT" -> r.fromCode == null || r.toCode == null || r.arriveAt == null
        "BILL" -> r.amount == null || r.account == null
        else -> false
    }

    fun prompt(r: Reminder, body: String): String? {
        val fields = when (r.kind) {
            "MOVIE" -> "MOVIE: the film's name\nSCREEN: the screen or audi, like Screen 3\nSEATS: seat numbers, like H12, H13"
            "FLIGHT" -> "FROM: 3-letter airport code of departure\nTO: 3-letter airport code of arrival\nARRIVAL: arrival time as HH:MM (24 hour)"
            "BILL" -> "AMOUNT: amount due as a number\nACCOUNT: account, card, consumer or customer number"
            else -> return null
        }
        return "Read this SMS and fill in these fields. Write NONE for anything the SMS does not say. " +
                "Answer only with the lines below.\n$fields\nSMS: ${body.take(MAX_BODY).replace('\n', ' ')}"
    }

    /** [r] with only its missing fields filled from Nano's [answer], each one checked. */
    fun apply(r: Reminder, answer: String?, zone: ZoneId = ZoneId.systemDefault()): Reminder {
        val f = parse(answer ?: return r)
        return when (r.kind) {
            "MOVIE" -> r.copy(
                title = if (r.title == "Movie show") f["MOVIE"]?.takeIf { it.length in 2..60 } ?: r.title else r.title,
                vehicleNo = r.vehicleNo ?: f["SCREEN"]?.takeIf { screenText.matches(it) }
                    ?.replaceFirstChar { it.uppercase() },
                seat = r.seat ?: f["SEATS"]?.takeIf { seatList.matches(it) }?.uppercase()?.split(',')
                    ?.joinToString(", ") { it.trim().replace(" ", "") },
            )

            "FLIGHT" -> {
                val from = r.fromCode ?: f["FROM"]?.uppercase()?.takeIf { iata.matches(it) }
                val to = r.toCode ?: f["TO"]?.uppercase()?.takeIf { iata.matches(it) && it != from }
                val arrive = r.arriveAt ?: f["ARRIVAL"]?.let { hhmm.matchEntire(it) }?.let { m ->
                    val dep = Instant.ofEpochMilli(r.dueAt).atZone(zone)
                    var a = dep.toLocalDate().atTime(LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt()))
                        .atZone(zone)
                    if (a.isBefore(dep)) a = a.plusDays(1)
                    a.toInstant().toEpochMilli()
                }
                val title = if (r.fromCode == null && from != null && to != null) "$from → $to" else r.title
                r.copy(fromCode = from, toCode = to, arriveAt = arrive, title = title)
            }

            "BILL" -> r.copy(
                amount = r.amount ?: f["AMOUNT"]?.let(Money::parse)?.let(Money::formatInr),
                account = r.account
                    ?: f["ACCOUNT"]?.takeIf { a -> a.length in 3..24 && a.any { it.isDigit() } && a.none { it.isWhitespace() } }
                        ?.let(ReminderParser::maskAccount),
            )

            else -> r
        }
    }

    private fun parse(answer: String): Map<String, String> = answer.lines().mapNotNull { line ->
        val i = line.indexOf(':').takeIf { it > 0 } ?: return@mapNotNull null
        val key = line.substring(0, i).trim().trimStart('-', '*', ' ').uppercase()
        val value = line.substring(i + 1).trim().trim('"', '*', '.')
        if (value.isEmpty() || value.equals("NONE", true) || value.equals("N/A", true)) null else key to value
    }.toMap()
}
