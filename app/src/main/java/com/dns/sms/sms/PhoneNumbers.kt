package com.dns.sms.sms

/** Pure helpers for addresses. Alphanumeric sender ids ("VM-HDFCBK") are kept as-is. */
object PhoneNumbers {
    private const val INDIA = "91"

    fun isPhoneLike(address: String): Boolean {
        val t = address.trim()
        return t.isNotEmpty() && t.all { it.isDigit() || it in "+-() ." } && t.any { it.isDigit() }
    }

    /** Strips formatting from phone numbers; leaves other addresses trimmed. */
    fun normalize(address: String): String {
        val t = address.trim()
        if (!isPhoneLike(t)) return t
        val digits = t.filter { it.isDigit() }
        return if (t.startsWith("+")) "+$digits" else digits
    }

    /**
     * Identity of a phone number (SECURITY_AUDIT M-2). Indian numbers ("+91 98000 12345", "09800012345",
     * "919800012345", "9800012345") collapse to their 10 digits. A number with any other country code keeps it
     * ("+19175550123"), so a foreign number never matches an Indian one that ends in the same 10 digits.
     * Short codes stay whole. Null for alphanumeric senders.
     */
    fun key(address: String): String? {
        val t = address.trim()
        if (!isPhoneLike(t)) return null
        val digits = t.filter { it.isDigit() }
        val international = when {
            t.startsWith("+") -> digits
            digits.startsWith("00") -> digits.drop(2)
            else -> null
        }
        return when {
            // No "+": only the Indian forms "0" + 10 digits and "91" + 10 digits are trimmed. Any other long
            // number stays whole, so "19175550123" (a US number sent without "+") is not "9175550123".
            international == null -> when {
                digits.length == 11 && digits.startsWith("0") -> digits.drop(1)
                digits.length == INDIA.length + 10 && digits.startsWith(INDIA) -> digits.drop(INDIA.length)
                else -> digits
            }
            international.startsWith(INDIA) && international.length == INDIA.length + 10 -> international.takeLast(10)
            else -> "+$international"
        }
    }

    /** Same person? Phone numbers compare by [key]; anything else by its trimmed text, case ignored. */
    fun same(a: String, b: String): Boolean {
        val ka = key(a)
        val kb = key(b)
        if (ka != null && kb != null) return ka == kb
        return normalize(a).equals(normalize(b), ignoreCase = true)
    }

    /** Up to two initials for a display name; "#" for bare numbers. */
    fun initials(displayName: String): String {
        if (isPhoneLike(displayName)) return "#"
        val words = displayName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val letters = words.mapNotNull { w -> w.firstOrNull { it.isLetterOrDigit() } }.take(2)
        return letters.joinToString("").uppercase().ifEmpty { "#" }
    }

    /** Stable index into an avatar palette of [size] colors. */
    fun colorIndex(key: String, size: Int): Int = Math.floorMod(normalize(key).hashCode(), size)
}
