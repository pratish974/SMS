package com.dns.sms.security

import com.dns.sms.classify.OtpDetector
import com.dns.sms.sms.PhoneNumbers
import com.dns.sms.util.LinkFinder

/**
 * "Might this SMS be spam?" from everything the phone knows (pure, tested): the link and wording checks,
 * the on-device spam model and Gemini Nano's answer. Built to avoid false alarms on real bank and
 * service SMS, which use scary words too ("card blocked", "KYC", "expires"):
 *
 * - Never for saved contacts, senders the user marked "Not spam", or genuine OTP messages.
 * - Registered business senders (DLT -S / -T / -G) only for a dangerous link or an OTP-sharing scam,
 *   never for wording or a model's guess.
 * - Wording alone only counts for ordinary phone numbers, and only with a second signal.
 *
 * A verdict never silences or deletes a message; only the user's Report spam (a block) does that.
 */
object SpamCheck {
    enum class Level { NONE, POSSIBLE, LIKELY }

    /** [specificWarning]: the message already shows a dangerous-link or OTP-scam warning (it wins over the banner). */
    data class Verdict(val level: Level, val specificWarning: Boolean) {
        val showBanner: Boolean get() = level != Level.NONE && !specificWarning
        val isSpam: Boolean get() = level != Level.NONE
    }

    private val NONE = Verdict(Level.NONE, false)
    private const val MODEL_THRESHOLD = 0.9f
    private const val MAX_INPUT = 1000

    /** Lures that need no link: jobs, easy money, loans, prizes, threats, "reply on WhatsApp". */
    private val lure = Regex(
        """\b(part[- ]time job|work from home|earn (?:rs\.?|inr|₹)?\s?\d|daily (?:income|earning)|per day|investment (?:plan|scheme)|double your|loan (?:approved|sanctioned)|pre-?approved loan|instant loan|you have won|lucky draw|lottery|prize|gift card|electricity (?:will be |shall be )?(?:cut|disconnected)|account (?:will be|has been) (?:blocked|suspended)|whats ?app (?:me|us|on)|telegram|crypto|bitcoin|betting|casino)""",
        RegexOption.IGNORE_CASE,
    )
    private val registered = Regex("""^[A-Z]{2}-[A-Z0-9]{3,12}-[STG]$""", RegexOption.IGNORE_CASE)

    fun assess(
        sender: String,
        body: String,
        isContact: Boolean,
        notSpam: Boolean,
        nanoSaysSpam: Boolean? = null,
        modelSpamProbability: Float? = null,
    ): Verdict {
        val text = body.take(MAX_INPUT)
        val from = sender.trim()
        val links = LinkFinder.find(text).map { LinkFinder.toUrl(text.substring(it)) }
        val risks = links.map { UrlRisk.assess(from, text, it).level }
        val dangerous = UrlRisk.Level.DANGEROUS in risks || ScamSignals.otpScam(text)
        // The specific warnings (dangerous link, OTP scam) always stand: that is the existing behaviour.
        if (dangerous) return Verdict(Level.LIKELY, specificWarning = true)
        if (isContact || notSpam) return NONE
        if (OtpDetector.isOtp(text)) return NONE
        if (registered.matches(from)) return NONE

        val phone = PhoneNumbers.isPhoneLike(from)
        var signals = 0
        if (UrlRisk.Level.SUSPICIOUS in risks) signals++
        if (UrlRisk.hasScamWording(text)) signals++
        // Two different lures ("part-time job" + "earn Rs 5000 per day") count as two signals.
        signals += lure.findAll(text).map { it.value.lowercase() }.distinct().take(2).count()
        if (phone && links.isNotEmpty()) signals++
        val wordingSaysSpam = phone && signals >= 2

        val ai = nanoSaysSpam == true
        val model = (modelSpamProbability ?: 0f) >= MODEL_THRESHOLD
        return when {
            wordingSaysSpam && (ai || model) -> Verdict(Level.LIKELY, false)
            wordingSaysSpam || ai || model -> Verdict(Level.POSSIBLE, false)
            else -> NONE
        }
    }
}
