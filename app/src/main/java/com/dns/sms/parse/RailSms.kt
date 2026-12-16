package com.dns.sms.parse

import java.time.LocalTime

/**
 * Indian Railways SMS services from a train card. Nothing is sent automatically: each opens the
 * compose screen with the number and text filled in (uppercase, single spaces), and the user taps
 * Send. Operator SMS charges apply. Pure (tested).
 *
 * Shortcodes and formats: 139 (Rail Madad / enquiry) for status, location, schedule and complaints;
 * 58888 (fallback 9200003232) for Coach Mitra services, active 06:00–22:00 IST; outside those hours the
 * request goes to 139 as a complaint. Deprecated numbers (138, 9717630982) are never used.
 */
object RailSms {
    const val ENQUIRY = "139"
    const val COACH_MITRA = "58888"
    const val COACH_MITRA_FALLBACK = "9200003232"
    const val RAIL_MADAD_URL = "https://railmadad.indianrailways.gov.in"
    private const val MAX_ISSUE = 120
    private val COACH_MITRA_OPEN: LocalTime = LocalTime.of(6, 0)
    private val COACH_MITRA_CLOSE: LocalTime = LocalTime.of(22, 0)

    /** One SMS to send: recipient, body, and an optional second number to try. */
    data class Sms(val to: String, val body: String, val fallback: String? = null)

    private val waiting = Regex("""^\s*(GNWL|RLWL|PQWL|TQWL|RSWL|RLGN|RAC|WL)\b""", RegexOption.IGNORE_CASE)
    private val tenDigits = Regex("""^\d{10}$""")
    private val fiveDigits = Regex("""^\d{5}$""")
    private val coachSeat = Regex("""^([A-Z]{1,2}\d{1,2})\s*[/ ,-]?\s*(\d{1,3})$""", RegexOption.IGNORE_CASE)
    private val spaces = Regex("""\s+""")

    /** True for a train PNR these services accept (10 digits). */
    fun validPnr(pnr: String?): Boolean = pnr != null && tenDigits.matches(pnr.trim())

    /** True for a 5-digit train number. */
    fun validTrain(no: String?): Boolean = no != null && fiveDigits.matches(no.trim())

    /** Still on a waiting list or RAC ("WL 12", "RLWL/5"); an unknown seat is not assumed waiting. */
    fun notConfirmed(seat: String?): Boolean = seat != null && waiting.containsMatchIn(seat)

    /** "S4 32" from a booked seat ("S4/32", "S4 32"); null for waiting list or anything else. */
    fun coachSeat(seat: String?): String? =
        seat?.trim()?.let { coachSeat.matchEntire(it) }?.let { "${it.groupValues[1].uppercase()} ${it.groupValues[2]}" }

    private fun clean(text: String) = text.uppercase().replace(spaces, " ").trim()

    fun pnrStatus(pnr: String) = Sms(ENQUIRY, "PNR ${pnr.trim()}")

    /** From the start of the departure day until arrival (or the end of the departure day). */
    fun isTravelDay(
        departAt: Long,
        arriveAt: Long?,
        now: Long,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault()
    ): Boolean {
        val day = java.time.Instant.ofEpochMilli(departAt).atZone(zone).toLocalDate()
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = maxOf(arriveAt ?: 0L, day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
        return now in start until end
    }

    /** Live train location. */
    fun spot(trainNo: String) = Sms(ENQUIRY, "SPOT ${trainNo.trim()}")

    /** Train schedule / time table. */
    fun schedule(trainNo: String) = Sms(ENQUIRY, "TIME ${trainNo.trim()}")

    fun meal(pnr: String) = Sms(ENQUIRY, "MEAL ${pnr.trim()}")

    fun seatOccupied(pnr: String, coachSeat: String) =
        Sms(ENQUIRY, clean("SEAT ${pnr.trim()} $coachSeat OCCUPIED BY UNKNOWN PASSENGER"))

    /** General / medical / security / staff / catering complaint; the user finishes the description. */
    fun complaint(pnr: String, issue: String) = Sms(ENQUIRY, clean("${issue.take(MAX_ISSUE)} PNR ${pnr.trim()}"))

    // ---- Enquiries the user fills in (Category B of the 139 list) ----

    /** Quotas and classes 139 accepts. */
    val CLASSES = listOf("1A", "2A", "3A", "SL", "CC", "2S")
    val QUOTAS = listOf("GN", "TQ", "LD", "SS")
    private val ddmmyy = Regex("""^\d{6}$""")
    private val std = Regex("""^\d{2,5}$""")
    private val elevenDigits = Regex("""^\d{11}$""")

    enum class Enquiry { SEAT_AVAILABILITY, FARE, ARRIVAL_DEPARTURE, TRAIN_LOOKUP, FREIGHT }

    /** What the user typed for an enquiry; blanks are missing. */
    data class EnquiryInput(
        val trainNo: String = "",
        val date: String = "",
        val fromStd: String = "",
        val toStd: String = "",
        val travelClass: String = "",
        val quota: String = "GN",
        val stationStd: String = "",
        val query: String = "",
        val fnr: String = "",
    )

    /** Names of fields that are missing or the wrong length for [type] (empty: ready to send). */
    fun missing(type: Enquiry, i: EnquiryInput): List<String> = buildList {
        fun need(ok: Boolean, name: String) {
            if (!ok) add(name)
        }
        when (type) {
            Enquiry.SEAT_AVAILABILITY, Enquiry.FARE -> {
                need(validTrain(i.trainNo), "TRAIN_NO"); need(ddmmyy.matches(i.date.trim()), "DATE")
                need(std.matches(i.fromStd.trim()), "FROM_STD"); need(std.matches(i.toStd.trim()), "TO_STD")
                need(i.travelClass.trim().uppercase() in CLASSES, "CLASS"); need(
                    i.quota.trim().uppercase() in QUOTAS,
                    "QUOTA"
                )
            }

            Enquiry.ARRIVAL_DEPARTURE -> {
                need(validTrain(i.trainNo), "TRAIN_NO"); need(std.matches(i.stationStd.trim()), "STATION_STD")
            }

            Enquiry.TRAIN_LOOKUP -> need(i.query.trim().length in 2..40, "TRAIN_QUERY")
            Enquiry.FREIGHT -> need(elevenDigits.matches(i.fnr.trim()), "FNR")
        }
    }

    /** The SMS for a complete enquiry, or null while something is [missing]. */
    fun enquiry(type: Enquiry, i: EnquiryInput): Sms? {
        if (missing(type, i).isNotEmpty()) return null
        val t = i.trainNo.trim()
        val tail = "${i.date.trim()} ${i.fromStd.trim()} ${i.toStd.trim()} ${i.travelClass.trim()} ${i.quota.trim()}"
        return when (type) {
            Enquiry.SEAT_AVAILABILITY -> Sms(ENQUIRY, clean("SEAT $t $tail"))
            Enquiry.FARE -> Sms(ENQUIRY, clean("FARE $t $tail"))
            Enquiry.ARRIVAL_DEPARTURE -> Sms(ENQUIRY, clean("AD $t ${i.stationStd.trim()}"))
            Enquiry.TRAIN_LOOKUP -> Sms(ENQUIRY, clean("TN ${i.query}"))
            Enquiry.FREIGHT -> Sms(FREIGHT, "FNR ${i.fnr.trim()}")
        }
    }

    /** Freight / parcel tracking number. */
    const val FREIGHT = "8860622020"

    /** Journey date as 139 wants it (DDMMYY). */
    fun ddMMyy(date: java.time.LocalDate): String =
        "%02d%02d%02d".format(date.dayOfMonth, date.monthValue, date.year % 100)

    enum class CoachService(val code: String, val words: String) {
        CLEANING("C", "COACH AND TOILET CLEANING NEEDED"),
        WATER("W", "WATER REFILL NEEDED"),
        LINEN("B", "BEDROLL LINEN ISSUE"),
        PEST_CONTROL("P", "PEST CONTROL NEEDED"),
        LIGHT_AC("E", "AC ELECTRICAL FAULT"),
        REPAIR("R", "REPAIR NEEDED"),
    }

    /** Coach Mitra "CLEAN <PNR> <code>" to 58888 during 06:00–22:00 IST; otherwise a 139 complaint. */
    fun coachService(pnr: String, service: CoachService, nowIst: LocalTime): Sms =
        if (!nowIst.isBefore(COACH_MITRA_OPEN) && nowIst.isBefore(COACH_MITRA_CLOSE)) {
            Sms(COACH_MITRA, "CLEAN ${pnr.trim()} ${service.code}", COACH_MITRA_FALLBACK)
        } else {
            complaint(pnr, service.words)
        }
}
