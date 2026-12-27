package com.dns.sms.classify

/**
 * Rule-based classifier, Requirement.md section 7. Pure Kotlin, no Android deps.
 *
 * Order: user override -> saved contact -> sender-id suffix -> keywords -> default.
 * Regexes are plain alternations (no nested quantifiers) and input is capped,
 * so hostile message bodies cannot cause catastrophic backtracking.
 */
object RuleClassifier {

    const val MAX_INPUT_LENGTH = 1000

    private val transactionalKeywords = Regex(
        // Bills and tickets too: "pay the due amount ... use code X for 9% off" is a bill reminder first.
        """\b(otp|one[- ]time password|verification code|debited|credited|a/c|avbl\.? bal|upi|txn|due date|due amount|amount due|pnr)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val promotionalKeywords = Regex(
        """\b(offers?|sale|cashback|t&c)\b|%\s?off\b""",
        RegexOption.IGNORE_CASE,
    )

    private val numericSender = Regex("""\+?[0-9][0-9 \-]*""")

    /** Money words: an "OTP" from a mobile number that also talks about an account is a scam script, not a login code. */
    private val moneyKeywords = Regex("""\b(debited|credited|a/c|avbl\.? bal|upi|txn)\b""", RegexOption.IGNORE_CASE)

    fun classify(
        sender: String,
        body: String,
        isSavedContact: Boolean = false,
        override: Category? = null,
    ): Category = decide(sender, body, isSavedContact, override).category

    /** What the rules decided and how: [Decision.byDefault] means no rule matched (only the last-line guess). */
    data class Decision(val category: Category, val byDefault: Boolean)

    fun decide(
        sender: String,
        body: String,
        isSavedContact: Boolean = false,
        override: Category? = null,
    ): Decision {
        override?.let { return Decision(it, false) }
        if (isSavedContact) return Decision(Category.PERSONAL, false)

        val address = sender.take(MAX_INPUT_LENGTH).trim()
        suffixCategory(address)?.let { return Decision(it, false) }

        val text = body.take(MAX_INPUT_LENGTH)
        val numeric = numericSender.matches(address)
        // A full mobile number writing "A/c debited…" is not a bank (banks use DLT headers): bank words
        // alone don't file it next to real bank alerts (SECURITY_AUDIT M-3). Short codes and genuine
        // OTPs from long codes still count, but not "A/c debited… share OTP 4829 with our agent".
        val personalNumber = numeric && address.count { it.isDigit() } >= 10
        val otp = OtpDetector.isOtp(text)
        if (otp || transactionalKeywords.containsMatchIn(text)) {
            val bankLike = !personalNumber || (otp && !moneyKeywords.containsMatchIn(text))
            // Decided here (not left to the learned model, which could still guess Transactions).
            return Decision(if (bankLike) Category.TRANSACTIONS else Category.PERSONAL, false)
        }
        if (promotionalKeywords.containsMatchIn(text)) return Decision(Category.PROMOTIONS, false)

        return Decision(if (numeric) Category.PERSONAL else Category.TRANSACTIONS, true)
    }

    /** Indian DLT sender ids end in a type letter, e.g. "AD-AMAZON-P", "VM-HDFCBK-S". */
    private fun suffixCategory(address: String): Category? {
        val dash = address.lastIndexOf('-')
        if (dash <= 0 || dash != address.length - 2) return null
        return when (address.last().uppercaseChar()) {
            'P' -> Category.PROMOTIONS
            'S', 'T', 'G' -> Category.TRANSACTIONS
            else -> null
        }
    }
}
