package com.dns.sms.parse

import com.dns.sms.reminders.ReminderTiming
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * Indian Railways / IRCTC ticket SMS, e.g.
 * `PNR:4448503136,TRN:16338,DOJ:28-01-27,SL,KKW-BSR,DP:N.A.,Boarding at KKW only, NAME,S12 44, Fare:355,...`.
 * Booking, chart-prepared and cancellation SMS share the PNR, so the processor merges them into one trip.
 * Pure; called from [ReminderParser] (which catches any exception).
 */
internal object TrainTicketParser {
    private val pnr = Regex("""\bPNR\s*(?:NO\.?|NUMBER)?\s*[:\-]?\s*(\d{10})\b""", RegexOption.IGNORE_CASE)
    private val trainNo = Regex("""\b(?:TRN|TRAIN(?:\s*NO\.?)?)\s*[:\-#]?\s*(\d{4,5})\b""", RegexOption.IGNORE_CASE)
    private val doj = Regex("""\b(?:DOJ|DATE OF JOURNEY|JOURNEY DATE|DT)\s*[:\-]?\s*""", RegexOption.IGNORE_CASE)
    private val departure = Regex("""\b(?:DP|DEP|DEPT|DEPARTURE|TIME|ETD)\s*[:\-.]?\s*(\d{1,2})[:.](\d{2})\b""", RegexOption.IGNORE_CASE)

    // Station codes are upper-case in these SMS; case-sensitive so "28-01-27" and words never match.
    private val route = Regex("""(?<![A-Za-z0-9])([A-Z]{2,5})\s?-\s?([A-Z]{2,5})(?![A-Za-z0-9])""")
    private val fromTo = Regex("""\b(?:FRM|FROM)\s*[:\-]?\s*([A-Z]{2,5})\b[\s,]*\bTO\s*[:\-]?\s*([A-Z]{2,5})\b""", RegexOption.IGNORE_CASE)
    private val notStation = setOf("PNR", "TRN", "DOJ", "DP", "PG", "SC", "CNF", "WL", "RAC", "IRCTC", "FARE", "FEE")

    /** Coach + berth ("S12 44", "D6,67", "CNF/B2/33"), or a waiting-list / RAC position. */
    private val seat = Regex("""(?<![A-Za-z0-9])(?:CNF\s*/\s*)?([A-Z]{1,2}\d{1,2})\s*[ ,/]\s*(\d{1,3})(?![\d.])""")
    private val waiting = Regex("""\b(GNWL|RLWL|PQWL|TQWL|RSWL|RLGN|RAC|WL)\s*[/ ]?\s*(\d{1,3})\b""")
    private val cancelled = Regex("""\bcancell?ed\b""", RegexOption.IGNORE_CASE)

    /** "Boarding at KKW", "Boarding Station: KKW", "BRDG-KKW". */
    private val boardingAt = Regex(
        """\b(?:boarding(?:\s*(?:station|stn|pt|point))?|brdg|bdg)\s*(?:at|from|is)?\s*[:\-]?\s*([A-Z]{2,5})\b""",
        RegexOption.IGNORE_CASE
    )

    /** The train's name after its number: "TRN:12627 KARNATAKA EXP", "Train 12951 MUMBAI RAJDHANI". */
    private val trainName = Regex(
        """\b(?:TRN|TRAIN(?:\s*NO\.?)?)\s*[:\-#]?\s*\d{4,5}\s*[,\-/]?\s*([A-Z][A-Z .]{1,30}?(?:EXP(?:RESS)?|MAIL|SF|SUPERFAST|RAJDHANI|SHATABDI|DURONTO|GARIB RATH|JAN SHATABDI|VANDE BHARAT|HUMSAFAR|TEJAS|PASS(?:ENGER)?|SPL|SPECIAL|INTERCITY|SAMPARK KRANTI|AC EXP))\b""",
    )
    private val chartPrepared = Regex("""\bchart\s*(?:is\s*|has\s*been\s*)?prepared\b""", RegexOption.IGNORE_CASE)

    fun parse(body: String, ref: ZonedDateTime): ParsedReminder? {
        val pnrNo = pnr.find(body)?.groupValues?.get(1) ?: return null
        val train = trainNo.find(body)?.groupValues?.get(1)
        if (cancelled.containsMatchIn(body)) {
            return ParsedReminder("TRAIN", "PNR $pnrNo", null, 0, ref = pnrNo, vehicleNo = train, cancelled = true)
        }
        train ?: return null
        val dates = DateExtractor.findAll(body, ref)
        val date = doj.findAll(body).firstNotNullOfOrNull { m -> dates.firstOrNull { it.start == m.range.last + 1 } }
            ?: return null
        val time = departure.find(body)?.let { m ->
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            if (h in 0..23 && min in 0..59) LocalTime.of(h, min) else null
        }
        val (from, to) = stations(body)
        val seats = seat.findAll(body).map { "${it.groupValues[1]} ${it.groupValues[2]}" }.distinct().toList()
        val seatText = when {
            // Every booked berth as written in the SMS ("S1 6, S1 5"), not a "+1" that hides which seats.
            seats.isNotEmpty() -> seats.joinToString(", ")
            else -> waiting.find(body)?.let { "${it.groupValues[1]} ${it.groupValues[2]}" }
        }
        val at = date.date.atTime(time ?: ReminderTiming.DATE_ONLY_TIME).atZone(ref.zone)
        if (at.isBefore(ref.minusDays(1))) return null
        val title = if (from != null && to != null) "$from → $to" else "Train $train"
        return ParsedReminder(
            kind = "TRAIN", title = title,
            detail = listOfNotNull("Train $train".takeIf { from != null }, "PNR $pnrNo", seatText).joinToString(" · "),
            dueAt = at.toInstant().toEpochMilli(),
            ref = pnrNo, vehicleNo = train, fromCode = from, toCode = to, seat = seatText, timeKnown = time != null,
            status = com.dns.sms.data.Reminder.STATUS_CHART_PREPARED.takeIf { chartPrepared.containsMatchIn(body) },
            boarding = boardingAt.find(body)?.groupValues?.get(1)?.uppercase()
                ?.takeIf { it !in notStation && it != from },
            vehicleName = trainName.find(body)?.groupValues?.get(1)?.trim()?.replace(Regex(" +"), " "),
        )
    }

    private fun stations(body: String): Pair<String?, String?> {
        fromTo.find(body)?.let { return it.groupValues[1].uppercase() to it.groupValues[2].uppercase() }
        val m = route.findAll(body).firstOrNull { it.groupValues[1] !in notStation && it.groupValues[2] !in notStation }
        return m?.let { it.groupValues[1] to it.groupValues[2] } ?: (null to null)
    }
}
