package com.dns.sms.parse

import java.math.BigDecimal

/** What one bank SMS tells us. Any field may be missing. */
data class FinanceUpdate(
    val bank: String,
    val mask: String,
    val balance: BigDecimal?,
    val txnType: String?,
    val txnAmount: BigDecimal?,
)

/**
 * Bank SMS templates (Requirement.md section 7: regex templates, not ML). Versioned: bump [VERSION]
 * when templates change and stored accounts are re-parsed. Never throws.
 */
object FinanceParser {
    const val VERSION = 2
    private const val MAX_INPUT = 1000
    private const val AMT = """(?:rs\.?|inr|₹)\s*([\d,]+(?:\.\d{1,2})?)"""

    private val account = Regex(
        """\b(?:a/?c|acct|account|ac)\b\.?\s*(?:no\.?|number)?\s*[:\-]?\s*(?:ending\s*(?:with\s*)?)?([x*]{0,8}\d{3,6})\b""",
        RegexOption.IGNORE_CASE,
    )
    private val epfoMember = Regex("""\bagainst\s+([x*]{0,10}\d{3,6})\b""", RegexOption.IGNORE_CASE)
    private val balances = listOf(
        Regex("""\b(?:avbl|avl|available|avail|clr|clear|closing|total|net)\.?\s*(?:bal|balance|bal\.)\b\.?\s*(?:is|:|-|of|in .{0,30}? is)?\s*$AMT""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:bal|balance)\b\s*(?:is|:|-)?\s*$AMT""", RegexOption.IGNORE_CASE),
        Regex("""\bpassbook balance against\s+[x*]{0,10}\d{3,6}\s+is\s+$AMT""", RegexOption.IGNORE_CASE),
    )
    private val debitBefore = Regex("""$AMT\s*(?:has been|is|was)?\s*(debited|spent|withdrawn|paid|sent)\b""", RegexOption.IGNORE_CASE)
    private val creditBefore = Regex("""$AMT\s*(?:has been|is|was)?\s*(credited|received|deposited|added)\b""", RegexOption.IGNORE_CASE)
    private val debitAfter = Regex("""\b(debited)\b[^.]{0,40}?(?:\b(?:by|for|with|of)\s*)?$AMT""", RegexOption.IGNORE_CASE)
    private val creditAfter = Regex("""\b(credited)\b[^.]{0,40}?(?:\b(?:by|for|with|of)\s*)?$AMT""", RegexOption.IGNORE_CASE)
    private val notFinance = Regex("""\b(otp|offer|cashback|loan of up to|pre-?approved|win|reward points)\b""", RegexOption.IGNORE_CASE)

    // Wallets (Paytm, Amazon Pay, PhonePe...): no account number; shown as "<wallet> Wallet".
    private val walletName = Regex(
        """\b(paytm|amazon ?pay|phone ?pe|mobikwik|freecharge|airtel (?:payments|money)|jio ?money|ola money)\b""",
        RegexOption.IGNORE_CASE
    )
    private val walletContext = Regex("""\bwallet\b|\bamazon ?pay balance\b""", RegexOption.IGNORE_CASE)
    private val walletBalance = Regex(
        """\b(?:wallet|updated|available|current|closing)?\s*bal(?:ance)?\.?\s*(?:is|:|-|of|now)?\s*$AMT""",
        RegexOption.IGNORE_CASE
    )
    private val walletNames = mapOf(
        "paytm" to "Paytm", "amazonpay" to "Amazon Pay", "phonepe" to "PhonePe", "mobikwik" to "MobiKwik",
        "freecharge" to "Freecharge", "airtelpayments" to "Airtel Payments", "airtelmoney" to "Airtel Money",
        "jiomoney" to "JioMoney", "olamoney" to "Ola Money",
    )

    /** Sender-id starts of each wallet's own SMS ("VM-PAYTMB-S" -> PAYTMB). Others never update a wallet. */
    private val walletSenders = mapOf(
        "Paytm" to listOf("PAYTM"),
        "Amazon Pay" to listOf("AMAZON", "AMZPAY", "AMAZPY", "APAY"),
        "PhonePe" to listOf("PHONPE", "PHONEPE", "PHNPE"),
        "MobiKwik" to listOf("MOBIKW", "MBKWIK"),
        "Freecharge" to listOf("FCHRGE", "FRCHRG", "FREECH"),
        "Airtel Payments" to listOf("AIRBNK", "AIRTEL"),
        "Airtel Money" to listOf("AIRTEL"),
        "JioMoney" to listOf("JIOMNY", "JIOMON"),
        "Ola Money" to listOf("OLAMNY", "OLAMON"),
    )

    /** Mask used for wallets (no account number). */
    const val WALLET = "Wallet"

    private fun wallet(sender: String, body: String): FinanceUpdate? {
        if (!walletContext.containsMatchIn(body)) return null
        val name = walletName.find(body)?.groupValues?.get(1)?.lowercase()?.replace(" ", "")?.let { walletNames[it] }
            ?: return null
        val key = com.dns.sms.classify.SenderKey.of(sender).uppercase()
        if (walletSenders[name].orEmpty().none { key.startsWith(it) }) return null
        val balance = walletBalance.find(body)?.groupValues?.get(1)?.let(Money::parse) ?: return null
        val txn = txnOf(body)
        return FinanceUpdate(name, WALLET, balance, txn?.first, txn?.second)
    }

    /** Cheap pre-filter: every balance and transaction template needs an amount ("rs", "inr" or the rupee sign). */
    fun mightMatch(body: String): Boolean =
        body.contains("rs", ignoreCase = true) || body.contains("inr", ignoreCase = true) || body.contains('₹')

    fun parse(sender: String, body: String): FinanceUpdate? = runCatching { parseUnsafe(sender, body) }.getOrNull()

    private fun parseUnsafe(sender: String, raw: String): FinanceUpdate? {
        val body = raw.take(MAX_INPUT)
        val balance = balances.firstNotNullOfOrNull { it.find(body)?.groupValues?.get(1) }?.let(Money::parse)
        val txn = txnOf(body)
        if (balance == null && txn == null) return null
        if (balance == null && notFinance.containsMatchIn(body)) return null
        val digits = (account.find(body) ?: epfoMember.find(body))?.groupValues?.get(1)?.filter { it.isDigit() }
        // No account number: a wallet's own SMS ("Paytm Wallet balance Rs 250") is its balance.
            ?: return if (body.contains("otp", ignoreCase = true)) null else wallet(sender, body)
        val mask = "X".repeat(if (digits.length >= 4) 2 else 3) + digits.takeLast(4).takeLast(maxOf(3, minOf(4, digits.length)))
        return FinanceUpdate(Banks.nameFor(sender), mask, balance, txn?.first, txn?.second)
    }

    /** "DEBIT"/"CREDIT" and the amount, without needing an account number (e.g. card spends). Never throws. */
    fun transaction(body: String): Pair<String, BigDecimal>? = runCatching {
        val b = body.take(MAX_INPUT)
        if (notFinance.containsMatchIn(b)) null else txnOf(b)
    }.getOrNull()

    private fun txnOf(body: String): Pair<String, BigDecimal>? {
        debitBefore.find(body)?.let { m -> Money.parse(m.groupValues[1])?.let { return "DEBIT" to it } }
        creditBefore.find(body)?.let { m -> Money.parse(m.groupValues[1])?.let { return "CREDIT" to it } }
        debitAfter.find(body)?.let { m -> Money.parse(m.groupValues[2])?.let { return "DEBIT" to it } }
        creditAfter.find(body)?.let { m -> Money.parse(m.groupValues[2])?.let { return "CREDIT" to it } }
        return null
    }
}
