package com.dns.sms.classify

import com.dns.sms.parse.RailSms
import com.dns.sms.parse.RailSms.Enquiry
import com.dns.sms.parse.RailSms.EnquiryInput
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class EmbedAndEnquiryTest {
    private val c = mapOf(
        Category.PERSONAL to floatArrayOf(1f, 0f, 0f),
        Category.TRANSACTIONS to floatArrayOf(0f, 1f, 0f),
        Category.PROMOTIONS to floatArrayOf(0f, 0f, 1f),
    )

    @Test
    fun nearestFolderOnlyWhenClear() {
        assertEquals(Category.TRANSACTIONS, EmbedLabels.nearest(floatArrayOf(0.1f, 0.9f, 0.1f), c))
        assertNull(EmbedLabels.nearest(floatArrayOf(1f, 1f, 0f), c)) // a tie
        assertNull(EmbedLabels.nearest(floatArrayOf(0f, 0f, 0f), c)) // nothing similar
        assertNull(
            EmbedLabels.nearest(
                floatArrayOf(1f, 0f, 0f),
                mapOf(Category.PERSONAL to floatArrayOf(1f, 0f, 0f))
            )
        ) // one folder only
    }

    @Test
    fun centroidsAreNormalizedAverages() {
        val out = EmbedLabels.centroids(mapOf(Category.PERSONAL to listOf(floatArrayOf(2f, 0f), floatArrayOf(0f, 2f))))
        val v = out.getValue(Category.PERSONAL)
        assertEquals(0.7071f, v[0], 1e-3f)
        assertEquals(0.7071f, v[1], 1e-3f)
    }

    @Test
    fun userChoicesArePickedFirst() {
        val ex = listOf(
            LabeledSms("a", "rule 1", Category.PERSONAL), LabeledSms("b", "user", Category.PERSONAL, 3f),
            LabeledSms("c", "rule 2", Category.PERSONAL), LabeledSms("d", "bank", Category.TRANSACTIONS),
        )
        val picked = EmbedLabels.pick(ex, 2)
        assertEquals(listOf("user", "rule 1", "bank"), picked.map { it.body })
        assertTrue(EmbedLabels.clean("Pay at https://x.co/a now").contains("zurl"))
    }

    @Test
    fun trainEnquiries() {
        val i = EnquiryInput(
            trainNo = "12262",
            date = RailSms.ddMMyy(LocalDate.of(2026, 12, 20)),
            fromStd = "022",
            toStd = "011",
            travelClass = "3A",
            quota = "GN"
        )
        assertEquals(
            RailSms.Sms("139", "SEAT 12262 201226 022 011 3A GN"),
            RailSms.enquiry(Enquiry.SEAT_AVAILABILITY, i)
        )
        assertEquals(RailSms.Sms("139", "FARE 12262 201226 022 011 3A GN"), RailSms.enquiry(Enquiry.FARE, i))
        assertEquals(
            RailSms.Sms("139", "AD 12262 022"),
            RailSms.enquiry(Enquiry.ARRIVAL_DEPARTURE, i.copy(stationStd = "022"))
        )
        assertEquals(RailSms.Sms("139", "TN DURONTO"), RailSms.enquiry(Enquiry.TRAIN_LOOKUP, i.copy(query = "duronto")))
        assertEquals(
            RailSms.Sms("8860622020", "FNR 12345678901"),
            RailSms.enquiry(Enquiry.FREIGHT, i.copy(fnr = "12345678901"))
        )
        // Missing / wrong fields are named and nothing is built.
        assertEquals(listOf("FROM_STD", "CLASS"), RailSms.missing(Enquiry.FARE, i.copy(fromStd = "", travelClass = "")))
        assertNull(RailSms.enquiry(Enquiry.FARE, i.copy(travelClass = "")))
        assertEquals(
            listOf("TRAIN_NO"),
            RailSms.missing(Enquiry.ARRIVAL_DEPARTURE, i.copy(trainNo = "1226", stationStd = "022"))
        )
        assertEquals(listOf("FNR"), RailSms.missing(Enquiry.FREIGHT, i.copy(fnr = "123")))
    }
}

class TravelDayTest {
    private val ist = java.time.ZoneId.of("Asia/Kolkata")
    private fun at(d: Int, h: Int) = java.time.ZonedDateTime.of(2026, 12, d, h, 0, 0, 0, ist).toInstant().toEpochMilli()

    @Test
    fun travelDaySpansUntilArrival() {
        val dep = at(20, 22)
        assertTrue(RailSms.isTravelDay(dep, at(21, 14), at(20, 6), ist))
        assertTrue(RailSms.isTravelDay(dep, at(21, 14), at(21, 10), ist)) // overnight, still on board
        assertFalse(RailSms.isTravelDay(dep, at(21, 14), at(21, 15), ist))
        assertFalse(RailSms.isTravelDay(dep, null, at(19, 23), ist))
        assertFalse(RailSms.isTravelDay(dep, null, at(21, 1), ist))
    }
}
