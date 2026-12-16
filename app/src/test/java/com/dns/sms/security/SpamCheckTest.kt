package com.dns.sms.security

import com.dns.sms.classify.*
import com.dns.sms.security.SpamCheck.Level
import org.junit.Assert.*
import org.junit.Test

class SpamCheckTest {
    private fun check(
        sender: String,
        body: String,
        contact: Boolean = false,
        notSpam: Boolean = false,
        nano: Boolean? = null,
        model: Float? = null
    ) =
        SpamCheck.assess(sender, body, contact, notSpam, nano, model)

    // ---- Real alerts must never get the banner ----

    @Test
    fun genuineBankAndServiceAlertsAreNotSpam() {
        val genuine = listOf(
            "VM-HDFCBK-S" to "Your HDFC Bank Credit Card XX1234 is blocked due to 3 wrong PIN attempts. Call 1800-202-6161 if not you.",
            "AD-SBIINB-S" to "Dear customer, complete your KYC before 31 Dec to avoid account suspension. Visit your nearest branch.",
            "VK-AIRTEL-S" to "Your Airtel pack expires today. Recharge now to continue enjoying benefits.",
            "VM-ICICIB-T" to "Rs 5,000 debited from A/c XX123 on 12-Dec. Not you? Call 18001080 urgently.",
            "VM-HDFCBK" to "Your OTP for transaction of Rs 500 is 482913. Do not share it with anyone.",
            "+919800012345" to "Hey, are we still meeting tonight? Call me when free",
        )
        genuine.forEach { (s, b) -> assertEquals("$s: $b", Level.NONE, check(s, b).level) }
    }

    @Test
    fun contactsAndNotSpamSendersAreTrusted() {
        val lure = "You have won a lottery of Rs 25 lakh! Claim now on whatsapp me 9876543210"
        assertEquals(Level.NONE, check("+919876543210", lure, contact = true).level)
        assertEquals(Level.NONE, check("+919876543210", lure, notSpam = true).level)
        assertEquals(Level.NONE, check("+919876543210", lure, contact = true, nano = true, model = 0.99f).level)
    }

    @Test
    fun registeredSendersIgnoreWordingAndGuesses() {
        assertEquals(
            Level.NONE,
            check("VM-HDFCBK-S", "Claim your reward points before they expire", nano = true, model = 0.99f).level
        )
    }

    // ---- Spam ----

    @Test
    fun phoneNumberScamsWithoutLinks() {
        val v = check("+917000012345", "Part time job! Earn Rs 5000 per day from home. Whatsapp me now")
        assertTrue(v.showBanner)
        assertEquals(Level.POSSIBLE, v.level)
        // One weak signal alone is not enough.
        assertEquals(Level.NONE, check("+917000012345", "Your parcel is waiting, reply urgent").level)
    }

    @Test
    fun nanoOrModelRaiseTheWarning() {
        assertEquals(Level.POSSIBLE, check("+917000012345", "hello sir", nano = true).level)
        assertEquals(Level.POSSIBLE, check("AX-RANDOM", "hello sir", model = 0.95f).level)
        assertEquals(Level.NONE, check("AX-RANDOM", "hello sir", model = 0.5f).level)
        assertEquals(
            Level.LIKELY,
            check("+917000012345", "You have won a lottery prize! Claim urgent, whatsapp me", nano = true).level
        )
    }

    @Test
    fun dangerousLinksKeepTheirOwnWarning() {
        val v = check("+917000012345", "Your SBI account is blocked. Update KYC now: http://sbi-kyc-update.xyz/login")
        assertTrue(v.isSpam)
        assertTrue(v.specificWarning)
        assertFalse(v.showBanner) // the red link warning already shows
    }

    // ---- Gemini Nano yes/no ----

    @Test
    fun nanoAnswerParsingIsStrict() {
        assertEquals(true, NanoSpamPrompt.parse("YES"))
        assertEquals(true, NanoSpamPrompt.parse(" yes, it is a scam"))
        assertEquals(false, NanoSpamPrompt.parse("No"))
        assertEquals(false, NanoSpamPrompt.parse("NOT SPAM"))
        assertNull(NanoSpamPrompt.parse("Maybe"))
        assertNull(NanoSpamPrompt.parse(null))
        assertFalse(NanoSpamPrompt.worthAsking("VM-HDFCBK-S", "anything"))
        assertFalse(NanoSpamPrompt.worthAsking("+919800012345", "Your OTP is 123456"))
        assertTrue(NanoSpamPrompt.worthAsking("+919800012345", "hello"))
    }

    // ---- Spam model ----

    @Test
    fun spamLabelsFromUserChoicesAndSignals() {
        val inbox = listOf(
            SmartLabels.Inbox(1, "+917000000001", "Earn daily from home"),
            SmartLabels.Inbox(2, "+919800012345", "dinner?"),
            SmartLabels.Inbox(3, "+917000000003", "hi"),
            SmartLabels.Inbox(4, "VM-HDFCBK-S", "Rs 5 debited"),
            SmartLabels.Inbox(5, "AX-RANDOM", "hello"),
        )
        val out = SpamLabels.build(
            inbox,
            blockedKeys = setOf("7000000001"),
            notSpamKeys = setOf("9800012345"),
            nano = mapOf(3L to true)
        ) { false }
        assertEquals(listOf(true, false, true, false), out.map { it.spam })
        assertEquals(
            listOf(SmartLabels.USER_WEIGHT, SmartLabels.USER_WEIGHT, SmartLabels.AI_WEIGHT, 1f),
            out.map { it.weight })
    }

    @Test
    fun spamModelLearnsAndSavesAsSpamModel() {
        val spam = listOf(
            "Earn 5000 daily from home whatsapp me",
            "You won a lottery claim prize now",
            "Loan approved instantly call now",
            "Part time job earn per day"
        )
        val ham = listOf(
            "Are we meeting for dinner",
            "Call me when you reach",
            "Happy birthday bro",
            "Send the photos please"
        )
        val data = buildList {
            repeat(8) { i ->
                spam.forEach { add(SpamExample("+91700000$i", "$it $i", true)) }
                ham.forEach { add(SpamExample("+91980000$i", "$it $i", false)) }
            }
        }
        val m = assertNotNull(SmartModel.trainSpam(data).model).let { SmartModel.trainSpam(data).model!! }
        assertTrue(m.isSpamModel)
        assertTrue(m.spamProbability("+919999999999", "earn money daily from home, whatsapp me") > 0.5f)
        assertTrue(m.spamProbability("+919999999999", "are we meeting for dinner tonight") < 0.5f)
        assertTrue(SmartModel.fromBytes(m.toBytes())!!.isSpamModel)
        // Too few examples: no model.
        assertNull(SmartModel.trainSpam(data.take(10)).model)
    }
}
