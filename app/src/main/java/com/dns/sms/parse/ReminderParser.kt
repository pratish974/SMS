package com.dns.sms.parse

import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

data class ParsedReminder(
    val kind: String,
    val title: String,
    val detail: String?,
    val dueAt: Long,
    /** Travel fields (trains): booking reference, vehicle number, route, seat or booking status. */
    val ref: String? = null,
    val vehicleNo: String? = null,
    val fromCode: String? = null,
    val toCode: String? = null,
    val seat: String? = null,
    /** False when the SMS gives only a date (IRCTC "DP:N.A."); [dueAt] is then the end of that day. */
    val timeKnown: Boolean = true,
    /** A cancellation for [ref]: the processor dismisses the trip instead of adding one. */
    val cancelled: Boolean = false,
    /** Travel: booking status this SMS reports, e.g. [com.dns.sms.data.Reminder.STATUS_CHART_PREPARED]. */
    val status: String? = null,
    /** Bills: the biller ([com.dns.sms.classify.SenderKey]), to match a later payment SMS. */
    val senderKey: String? = null,
    /** Bills: amount due, formatted ("₹ 1,535"). */
    val amount: String? = null,
    /** Bills: account / card / consumer number as written, masked to the last digits ("XX1234"). */
    val account: String? = null,
    /** Bills: payment link from the SMS (Pay button; always confirmed before opening). */
    val url: String? = null,
    /** Flights: arrival time, when the SMS gives one. */
    val arriveAt: Long? = null,
    /** Flights: passenger name as written ("MR. KUMAR"). */
    val passenger: String? = null,
    /** Trains: boarding station code when it differs from the origin ("Boarding at KKW"). */
    val boarding: String? = null,
    /** Trains: train name ("KARNATAKA EXP"). */
    val vehicleName: String? = null,
)

/**
 * Bills, movies, bus, flights and train tickets (IRCTC PNR SMS) from SMS.
 * Never throws. Ignores dates that are already in the past relative to the SMS.
 */
object ReminderParser {
    const val VERSION = 6
    private const val MAX_INPUT = 1000

    private val billDue = Regex(
        """\b(due date|due on|due by|is due|pay by|payment due|last date|due amount|amount due)\b""",
        RegexOption.IGNORE_CASE
    )
    private val billWord = Regex(
        """\b(bill|statement|emi|premium|dues|recharge|electricity|postpaid|credit card|invoice|due amount|amount due|outstanding)\b""",
        RegexOption.IGNORE_CASE
    )
    private val movie = Regex("""\b(movie|cinema|screen|show ?time|pvr|inox|cinepolis|bookmyshow|tickets? booked)\b""", RegexOption.IGNORE_CASE)
    private val bus = Regex("""\bbus\b|\b(redbus|abhibus|boarding point)\b""", RegexOption.IGNORE_CASE)
    private val flight = Regex("""\b(flight|departure|boarding gate|check-?in|e-?ticket)\b""", RegexOption.IGNORE_CASE)
    private val flightNo = Regex("""\b(6E|AI|UK|SG|IX|QP|I5|G8|EK|QR|SQ|LH|BA|EY)[\s-]?(\d{2,4})\b""")
    private val booking = Regex("""\b(booking (?:id|confirmed|ref)|booked|ticket|pnr|seat)\b""", RegexOption.IGNORE_CASE)
    private val amount = Regex("""(?:rs\.?|inr|₹)\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val train = Regex("""\b(train|irctc|coach|berth)\b""", RegexOption.IGNORE_CASE)
    private val notReminder = Regex("""\b(otp|paid successfully|payment (?:of .{0,20})?received|thank you for (?:your )?payment)\b""", RegexOption.IGNORE_CASE)

    /** A bill payment confirmation ("payment of Rs 500 received towards your bill"): dismisses that biller's bill. */
    private val paid = Regex(
        """\b(paid successfully|successfully paid|has been paid|payment (?:of .{0,40}?)?(?:received|successful|is successful|has been received|is received)|thank you for (?:your |the )?payment|received (?:your |the )?payment)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val paidContext = Regex(
        """\b(bill|statement|card|towards|emi|premium|recharge|electricity|postpaid|dues|invoice|due)\b""",
        RegexOption.IGNORE_CASE
    )

    // Movies: name, cinema, screen and seats (as in BookMyShow / PVR / INOX confirmations).
    private val screen =
        Regex("""\b(screen|audi(?:torium)?|scr)\s*[:\-#]?\s*(\d{1,2}|[A-Z])\b""", RegexOption.IGNORE_CASE)
    private val seats = Regex(
        """\bseats?\s*(?:no\.?|nos\.?|number)?\s*[:\-]?\s*(?:[A-Za-z]{2,12}\s*-\s*)?([A-Z]{1,2}\s?\d{1,3}(?:\s*,\s*[A-Z]{0,2}\s?\d{1,3}){0,9})""",
        RegexOption.IGNORE_CASE,
    )
    private val movieName = listOf(
        Regex(
            """\btickets?\s+(?:booked\s+)?for\s+(.{2,60}?)\s*(?:\(|\bon\b|\bat\b|\bin\b|,)""",
            RegexOption.IGNORE_CASE
        ),
        Regex(
            """\bbooking (?:id|ref)\s*[:\-]?\s*[A-Z0-9]{4,20}\s*[.:,]\s*(?:\d+\s+tickets?\s+for\s+)?(.{2,60}?)\s*(?:\(|\bon\b|\bat\b|,)""",
            RegexOption.IGNORE_CASE
        ),
        Regex("""\b(?:movie|film)\s*[:\-]\s*(.{2,60}?)\s*(?:\(|\bon\b|\bat\b|,|\.)""", RegexOption.IGNORE_CASE),
        // "Booking confirmed! Dune Part Three on 19 Dec ..." (name straight after the confirmation).
        Regex(
            """\b(?:booking|tickets?)\s+(?:is\s+)?confirmed\s*[!.:-]\s*(?:for\s+)?([A-Z0-9][^,.!]{1,60}?)\s+(?:on|at)\s+\d""",
            RegexOption.IGNORE_CASE
        ),
    )
    private val notAName = Regex(
        """^(?:(?:your|the|a)\s+)?(?:movie|show|film|tickets?|booking)$|^\d+\s+tickets?""",
        RegexOption.IGNORE_CASE
    )
    private val cinema = Regex(
        """\bat\s+([A-Za-z][A-Za-z0-9&'.: -]{2,50}?)\s*(?:,|\bscreen\b|\baudi|\bon\b|\.\s|$)""",
        RegexOption.IGNORE_CASE
    )

    // Bills: account / card / consumer number (masked), as on the reference bill card.
    private val accountNo = Regex(
        """\b(?:a/c|acct|account|card|consumer|customer|ca|k|bp|relationship|policy|loan)\s*(?:no\.?|number|id|#)?\s*(?:ending(?:\s+with)?\s*)?[:\-]?\s*([Xx*]*[0-9][0-9A-Za-z]{2,19})\b""",
        RegexOption.IGNORE_CASE,
    )
    private val endingIn = Regex("""\bending\s*(?:with|in)?\s*[:\-]?\s*([0-9]{4})\b""", RegexOption.IGNORE_CASE)

    // Flights: airline PNR (6 letters/digits), IATA route, arrival time, passenger.
    private val flightPnr = Regex(
        """\b(?:PNR|booking ref(?:erence)?|confirmation code)\s*(?:no\.?|is)?\s*[:\-]?\s*([A-Z0-9]{6})\b""",
        RegexOption.IGNORE_CASE
    )
    private val iataRoute = Regex("""(?<![A-Za-z])([A-Z]{3})\s*(?:-|–|→|>|\bto\b)\s*([A-Z]{3})(?![A-Za-z])""")
    private val depArr = Regex("""\b([01]\d|2[0-3]):?([0-5]\d)\s*(?:-|–|to)\s*([01]\d|2[0-3]):?([0-5]\d)\b""")
    private val arrival = Regex(
        """\b(?:arr(?:ival|ives?)?|ETA)\s*[:\-.]?\s*(?:at\s*)?([01]?\d|2[0-3])[:.]([0-5]\d)\b""",
        RegexOption.IGNORE_CASE
    )
    private val passengerName = Regex(
        """\b(?:dear|passenger|pax|name)\s*[:\-]?\s*((?:MR|MRS|MS|MISS|MSTR|DR)\.?\s+[A-Za-z]+(?:\s+[A-Za-z]+){0,2}?)(?=\s*[,:;.!]|\s+(?:your|has|is|pnr|for)\b)""",
        RegexOption.IGNORE_CASE,
    )

    /** Masks a long number to its last 4 digits ("XX1234"); short or already-masked ones are kept. */
    internal fun maskAccount(raw: String): String {
        val digits = raw.count { it.isDigit() }
        if (raw.any { it == 'X' || it == 'x' || it == '*' }) return "XX" + raw.trimStart('X', 'x', '*').takeLast(6)
        return if (digits > 6) "XX" + raw.takeLast(4) else raw
    }

    private fun billAccount(body: String): String? =
        endingIn.find(body)?.let { "XX" + it.groupValues[1] }
            ?: accountNo.find(body)?.groupValues?.get(1)?.let(::maskAccount)

    // Hotels: name, check-in / check-out dates, booking id.
    private val hotelWord = Regex(
        """\b(hotel|resort|homestay|guest ?house|oyo|treebo|fabhotel|airbnb|your stay|check-?in date|check-?out)\b""",
        RegexOption.IGNORE_CASE
    )
    private val checkIn = Regex("""\bcheck-?\s?in\s*(?:date|on|from)?\s*[:\-]?\s*""", RegexOption.IGNORE_CASE)
    private val checkOut = Regex("""\bcheck-?\s?out\s*(?:date|on|by)?\s*[:\-]?\s*""", RegexOption.IGNORE_CASE)
    private val hotelName = listOf(
        Regex(
            """\b(?:stay|booking|reservation)\s+at\s+([A-Z][A-Za-z0-9&'. -]{2,50}?)\s*(?:,|\bis\b|\bhas\b|\bfrom\b|\bon\b|\bfor\b|\.\s|\()""",
            RegexOption.IGNORE_CASE
        ),
        Regex(
            """\b((?:hotel|oyo|treebo|fabhotel)\s+[A-Z][A-Za-z0-9&'. -]{1,40}?)\s*(?:,|\bis\b|\bhas\b|\bfrom\b|\bon\b|\bfor\b|\.\s|\()""",
            RegexOption.IGNORE_CASE
        ),
    )
    private val bookingId = Regex(
        """\b(?:booking|reservation|confirmation|itinerary)\s*(?:id|no\.?|number|#|code)\s*[:\-]?\s*#?([A-Z0-9][A-Z0-9-]{4,20})\b""",
        RegexOption.IGNORE_CASE
    )
    private val creditCard = Regex("""\bcredit\s*card\b""", RegexOption.IGNORE_CASE)

    /** A hotel booking: name as title, check-in as the due time, check-out as [ParsedReminder.arriveAt]. */
    private fun hotel(body: String, knownBrand: String?, ref: ZonedDateTime, zone: ZoneId): ParsedReminder? {
        if (!hotelWord.containsMatchIn(body)) return null
        val inAt = checkIn.findAll(body).firstNotNullOfOrNull { m ->
            DateExtractor.findAll(body, ref).firstOrNull { it.start in (m.range.last + 1)..(m.range.last + 3) }
        }
            ?: return null
        val outAt = checkOut.findAll(body).firstNotNullOfOrNull { m ->
            DateExtractor.findAll(body, ref).firstOrNull { it.start in (m.range.last + 1)..(m.range.last + 3) }
        }
        // No time in the SMS: a date-only stay (shown without a time, announced the evening before).
        val start = inAt.date.atTime(inAt.time ?: com.dns.sms.reminders.ReminderTiming.DATE_ONLY_TIME).atZone(zone)
        val end = outAt?.takeIf { !it.date.isBefore(inAt.date) }?.let {
            it.date.atTime(it.time ?: com.dns.sms.reminders.ReminderTiming.DATE_ONLY_TIME).atZone(zone).toInstant()
                .toEpochMilli()
        }
        val name = hotelName.firstNotNullOfOrNull { it.find(body)?.groupValues?.get(1)?.trim()?.trimEnd('.', ',') }
        return result("HOTEL", name ?: "Hotel stay", knownBrand, start, ref)?.copy(
            ref = bookingId.find(body)?.groupValues?.get(1)?.uppercase(), arriveAt = end, timeKnown = inAt.time != null,
        )
    }

    /** True for a bill payment confirmation (never for OTP SMS). */
    fun isBillPayment(body: String): Boolean {
        val t = body.take(MAX_INPUT)
        if (!t.contains("pa", ignoreCase = true)) return false
        return paid.containsMatchIn(t) && paidContext.containsMatchIn(t) && !t.contains("otp", ignoreCase = true)
    }

    /** Words at least one of which every reminder template needs; lets the scanner skip the regexes for most SMS. */
    private val keywords = listOf(
        "due", "pay by", "last date", "flight", "departure", "boarding", "check", "ticket", "bus",
        "movie", "cinema", "screen", "show", "pvr", "inox", "cinepolis", "bookmyshow", "pnr",
        "hotel", "stay", "reservation", "check in", "check-in", "amount due", "due amount",
    )

    fun mightMatch(body: String): Boolean = keywords.any { body.contains(it, ignoreCase = true) }

    fun parse(sender: String, body: String, receivedAt: Long, zone: ZoneId): ParsedReminder? =
        runCatching { parseUnsafe(sender, body.take(MAX_INPUT), receivedAt, zone) }.getOrNull()

    private fun parseUnsafe(sender: String, body: String, receivedAt: Long, zone: ZoneId): ParsedReminder? {
        val ref = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(receivedAt), zone)
        TrainTicketParser.parse(body, ref)?.let { return it }
        if (notReminder.containsMatchIn(body) || train.containsMatchIn(body)) return null
        val brand = Banks.nameFor(sender)
        // Raw sender ids like "INDGOI" aren't helpful as a subtitle; only show names we know.
        val knownBrand = brand.takeIf { Banks.isKnown(sender) }

        billDue.find(body)?.let { kw ->
            if (!billWord.containsMatchIn(body)) return@let
            val d = DateExtractor.firstAfter(body, kw.range.first, ref) ?: return@let
            val amt = amount.find(body)?.groupValues?.get(1)?.let(Money::parse)?.let(Money::formatInr)
            val due = d.date.atTime(LocalTime.of(9, 0)).atZone(zone)
            return result(
                "BILL",
                listOfNotNull("$brand bill due", amt).joinToString(" · "),
                CREDIT_CARD.takeIf { creditCard.containsMatchIn(body) },
                due,
                ref
            )
                ?.copy(
                    senderKey = com.dns.sms.classify.SenderKey.of(sender), amount = amt,
                    account = billAccount(body), url = OrderParser.trackingUrl(body),
                )
        }
        if (!flightNo.containsMatchIn(body)) hotel(body, knownBrand, ref, zone)?.let { return it }
        val firstDate = DateExtractor.findAll(body, ref).firstOrNull { it.time != null } ?: return null
        val at = firstDate.date.atTime(firstDate.time).atZone(zone)
        return when {
            flight.containsMatchIn(body) && flightNo.containsMatchIn(body) -> flight(body, knownBrand, at, ref)
            bus.containsMatchIn(body) && booking.containsMatchIn(body) -> result("BUS", "Bus journey", knownBrand, at, ref)
            movie.containsMatchIn(body) && booking.containsMatchIn(body) -> movie(body, knownBrand, at, ref)
            else -> null
        }
    }

    /**
     * A flight like the reference card: route, flight number, departure and arrival, PNR, passenger.
     * With a PNR, later SMS for the same booking (time change, check-in) update one trip.
     */
    private fun flight(body: String, knownBrand: String?, at: ZonedDateTime, ref: ZonedDateTime): ParsedReminder? {
        val no = flightNo.find(body)!!.let { "${it.groupValues[1]} ${it.groupValues[2]}" }
        val route = iataRoute.findAll(body).firstOrNull { m -> m.groupValues.drop(1).none { it in NOT_AIRPORT } }
        val from = route?.groupValues?.get(1)
        val to = route?.groupValues?.get(2)
        val arrive = (depArr.find(body)?.let { m -> m.groupValues[3].toInt() to m.groupValues[4].toInt() }
            ?: arrival.find(body)?.let { m -> m.groupValues[1].toInt() to m.groupValues[2].toInt() })
            ?.let { (h, min) ->
                var a = at.toLocalDate().atTime(h, min).atZone(at.zone)
                if (a.isBefore(at)) a = a.plusDays(1) // overnight flight
                a.toInstant().toEpochMilli()
            }
        val pnr =
            flightPnr.findAll(body).map { it.groupValues[1].uppercase() }.firstOrNull { p -> p.any { it.isLetter() } }
        val title = if (from != null && to != null) "$from → $to" else "Flight $no"
        return result("FLIGHT", title, knownBrand, at, ref)?.copy(
            ref = pnr, vehicleNo = no, fromCode = from, toCode = to, arriveAt = arrive,
            passenger = passengerName.find(body)?.groupValues?.get(1)?.trim()?.uppercase(),
        )
    }

    /** [ParsedReminder.detail] of a credit-card bill: the Finance tab lists these as card dues. */
    const val CREDIT_CARD = "Credit card"

    private val NOT_AIRPORT = setOf(
        "PNR",
        "AIR",
        "THE",
        "AND",
        "FOR",
        "YOU",
        "DEP",
        "ARR",
        "ETA",
        "ETD",
        "NEW",
        "WEB",
        "APP",
        "SMS",
        "OTP",
        "GST",
        "INR",
        "USD"
    )

    /** Title is the movie's name (else "Movie show"); the cinema below it; screen and seats like a train's seat. */
    private fun movie(body: String, knownBrand: String?, at: ZonedDateTime, ref: ZonedDateTime): ParsedReminder? {
        val name = movieName.firstNotNullOfOrNull { re ->
            re.find(body)?.groupValues?.get(1)?.trim()?.trimEnd('.', ',', ':', '-')
                ?.takeIf { it.length >= 2 && !notAName.matches(it) }
        }
        val screenText = screen.find(body)?.let { m ->
            val word = m.groupValues[1].lowercase().let { if (it.startsWith("audi")) "Audi" else "Screen" }
            "$word ${m.groupValues[2].uppercase()}"
        }
        val seatText = seats.find(body)?.groupValues?.get(1)
            ?.split(',')?.map { it.replace(" ", "").uppercase() }?.filter { it.isNotEmpty() }?.joinToString(", ")
        val hall = cinema.find(body)?.groupValues?.get(1)?.trim()?.trimEnd('.', ',', ':', '-')
            ?.takeIf { it.isNotEmpty() && !it.equals(name, ignoreCase = true) }
        return result("MOVIE", name ?: "Movie show", hall ?: knownBrand, at, ref)
            ?.copy(vehicleNo = screenText, seat = seatText)
    }

    private fun result(kind: String, title: String, detail: String?, due: ZonedDateTime, ref: ZonedDateTime): ParsedReminder? {
        if (due.isBefore(ref.minusDays(1))) return null
        return ParsedReminder(kind, title, detail, due.toInstant().toEpochMilli())
    }
}
