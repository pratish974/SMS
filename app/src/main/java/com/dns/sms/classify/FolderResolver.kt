package com.dns.sms.classify

/**
 * Decides which folders a conversation shows in (Requirement.md section 7 order):
 * user override -> saved contact -> rules -> on-device model (only when no rule matched). Groups default to Personal.
 * A conversation also appears in any folder that one of its messages was moved to.
 */
object FolderResolver {

    fun threadCategory(
        threadId: Long,
        addresses: List<String>,
        snippet: String,
        overrides: Map<String, Category>,
        isContact: (String) -> Boolean,
        learned: SmartGuess? = null,
    ): Category {
        if (addresses.size > 1) return overrides[SenderKey.ofGroup(threadId)] ?: Category.PERSONAL
        val address = addresses.firstOrNull().orEmpty()
        val d = RuleClassifier.decide(
            sender = address,
            body = snippet,
            isSavedContact = isContact(address),
            override = overrides[SenderKey.of(address)],
        )
        // Rules decide first; the on-device model only replaces the rules' last-line guess.
        if (!d.byDefault || learned == null) return d.category
        // A person's number stays in Personal: the model learns from rule-sorted SMS, which hold almost no
        // chats from unsaved numbers, so it would push those chats into Transactions or Promotions.
        // (Found on a 10 lakh SMS emulator inbox: 1,003 of 1,007 personal threads moved.)
        if (d.category == Category.PERSONAL && com.dns.sms.sms.PhoneNumbers.isPhoneLike(address)) return d.category
        return learned.guess(address, snippet) ?: d.category
    }

    fun folders(threadCategory: Category, movedMessageCategories: Collection<Category>): Set<Category> =
        linkedSetOf(threadCategory) + movedMessageCategories
}
