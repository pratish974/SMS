package com.dns.sms.classify

/**
 * Turns inbox messages into training examples. Pure (unit tested).
 *
 * - The user's own "Move To" choices (a message, or its whole sender) are strong labels.
 * - Gemini Nano's answers ([NanoTeacher]) for messages no rule decided are good labels.
 * - Messages a rule decided (saved contact, DLT suffix, keywords) are ordinary labels.
 * - Messages only the rules' last-line guess decided are skipped: learning them would just teach the guess.
 */
object SmartLabels {
    const val USER_WEIGHT = 3f
    const val AI_WEIGHT = 2f

    data class Inbox(val id: Long, val address: String, val body: String, val date: Long = 0)

    fun build(
        messages: List<Inbox>,
        senderOverrides: Map<String, Category>,
        messageMoves: Map<Long, Category>,
        aiLabels: Map<Long, Category> = emptyMap(),
        isContact: (String) -> Boolean,
    ): List<LabeledSms> = messages.mapNotNull { m ->
        if (m.body.isBlank()) return@mapNotNull null
        val user = messageMoves[m.id] ?: senderOverrides[SenderKey.of(m.address)]
        if (user != null) return@mapNotNull LabeledSms(m.address, m.body, user, USER_WEIGHT)
        val d = RuleClassifier.decide(m.address, m.body, isSavedContact = isContact(m.address))
        when {
            !d.byDefault -> LabeledSms(m.address, m.body, d.category)
            else -> aiLabels[m.id]?.let { LabeledSms(m.address, m.body, it, AI_WEIGHT) }
        }
    }
}

/**
 * Spam-model examples (pure, unit tested): the user's Report spam (blocked senders) and Not spam are
 * strong; Gemini Nano's answers are good; dangerous links / OTP-sharing scams are spam, and saved
 * contacts and registered business senders (DLT -S/-T/-G) are not. Everything else is skipped.
 */
object SpamLabels {
    private val registered = Regex("""^[A-Z]{2}-[A-Z0-9]{3,12}-[STG]$""", RegexOption.IGNORE_CASE)

    fun build(
        messages: List<SmartLabels.Inbox>,
        blockedKeys: Set<String>,
        notSpamKeys: Set<String>,
        nano: Map<Long, Boolean>,
        isContact: (String) -> Boolean,
    ): List<SpamExample> = messages.mapNotNull { m ->
        if (m.body.isBlank()) return@mapNotNull null
        val key = SenderKey.of(m.address)
        when {
            key in blockedKeys -> SpamExample(m.address, m.body, true, SmartLabels.USER_WEIGHT)
            key in notSpamKeys -> SpamExample(m.address, m.body, false, SmartLabels.USER_WEIGHT)
            nano[m.id] != null -> SpamExample(m.address, m.body, nano.getValue(m.id), SmartLabels.AI_WEIGHT)
            isContact(m.address) -> SpamExample(m.address, m.body, false)
            com.dns.sms.security.SpamCheck.assess(
                m.address,
                m.body,
                false,
                false
            ).specificWarning -> SpamExample(m.address, m.body, true)

            registered.matches(m.address.trim()) -> SpamExample(m.address, m.body, false)
            else -> null
        }
    }
}

/**
 * The paper's first level for reminders: "is this SMS a bill, trip, show or stay?" Labels come from
 * the rule parsers themselves (they are precise but miss unusual templates), so the model learns the
 * look of such SMS and can point Gemini Nano at ones the parsers missed. Pure.
 */
object EventLabels {
    val KINDS = setOf("BILL", "TRAIN", "FLIGHT", "BUS", "MOVIE", "HOTEL")

    /** [parsedKind] is the rule parsers' answer for a message (null: nothing found). */
    fun build(messages: List<SmartLabels.Inbox>, parsedKind: (SmartLabels.Inbox) -> String?): List<SpamExample> =
        messages.filter { it.body.isNotBlank() && !OtpDetector.isOtp(it.body) }
            .map { m -> SpamExample(m.address, m.body, parsedKind(m) in KINDS) }
}
