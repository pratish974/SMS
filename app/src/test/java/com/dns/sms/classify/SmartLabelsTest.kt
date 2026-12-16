package com.dns.sms.classify

import com.dns.sms.classify.Category.*
import org.junit.Assert.*
import org.junit.Test

class SmartLabelsTest {
    private fun inbox(id: Long, addr: String, body: String) = SmartLabels.Inbox(id, addr, body)

    @Test
    fun ruleDecidedMessagesBecomeLabels() {
        val out = SmartLabels.build(
            listOf(
                inbox(1, "AD-SHOP-P", "hello"),             // DLT suffix
                inbox(2, "VM-BANK", "Rs 5 debited"),         // keyword
                inbox(3, "+919800012345", "hi"),             // saved contact
            ),
            emptyMap(), emptyMap(), isContact = { it.startsWith("+91") },
        )
        assertEquals(listOf(PROMOTIONS, TRANSACTIONS, PERSONAL), out.map { it.category })
        assertTrue(out.all { it.weight == 1f })
    }

    @Test
    fun defaultGuessesAreNotLearned() {
        val out =
            SmartLabels.build(listOf(inbox(1, "VM-SHOP", "new arrivals this week")), emptyMap(), emptyMap()) { false }
        assertTrue(out.isEmpty())
    }

    @Test
    fun userChoicesWinAndWeighMore() {
        val out = SmartLabels.build(
            listOf(inbox(1, "VM-SHOP", "Rs 5 debited"), inbox(2, "AX-SHOP-S", "x"), inbox(3, "VM-OTHER", "y")),
            senderOverrides = mapOf("SHOP" to PROMOTIONS),
            messageMoves = mapOf(3L to PERSONAL),
        ) { false }
        assertEquals(listOf(PROMOTIONS, PROMOTIONS, PERSONAL), out.map { it.category })
        assertTrue(out.all { it.weight == SmartLabels.USER_WEIGHT })
    }

    @Test
    fun blankBodiesSkipped() {
        assertTrue(SmartLabels.build(listOf(inbox(1, "AD-X-P", "  ")), emptyMap(), emptyMap()) { false }.isEmpty())
    }

    @Test
    fun resolverUsesModelOnlyForDefaultCases() {
        val alwaysPromo = SmartGuess { _, _ -> PROMOTIONS }
        // Rules decided (keyword): model ignored.
        assertEquals(
            TRANSACTIONS,
            FolderResolver.threadCategory(1, listOf("VM-BANK"), "Rs 5 debited", emptyMap(), { false }, alwaysPromo)
        )
        // Saved contact: model ignored.
        assertEquals(
            PERSONAL,
            FolderResolver.threadCategory(1, listOf("+919800012345"), "hello", emptyMap(), { true }, alwaysPromo)
        )
        // Override: model ignored.
        assertEquals(
            TRANSACTIONS,
            FolderResolver.threadCategory(
                1,
                listOf("VM-SHOP"),
                "new stuff",
                mapOf("SHOP" to TRANSACTIONS),
                { false },
                alwaysPromo
            )
        )
        // Groups: model ignored.
        assertEquals(
            PERSONAL,
            FolderResolver.threadCategory(1, listOf("1", "2"), "new stuff", emptyMap(), { false }, alwaysPromo)
        )
        // Unsaved person's number, plain chat: stays Personal whatever the model says.
        assertEquals(
            PERSONAL,
            FolderResolver.threadCategory(
                1,
                listOf("9800012345"),
                "Parent teacher meeting on 20 Dec",
                emptyMap(),
                { false },
                alwaysPromo
            )
        )
        // No rule matched: model decides.
        assertEquals(
            PROMOTIONS,
            FolderResolver.threadCategory(1, listOf("VM-SHOP"), "new stuff", emptyMap(), { false }, alwaysPromo)
        )
        // Model not sure: the rules' guess stays.
        assertEquals(
            TRANSACTIONS,
            FolderResolver.threadCategory(1, listOf("VM-SHOP"), "new stuff", emptyMap(), { false }) { _, _ -> null })
        assertNull(SmartGuess { _, _ -> null }.guess("a", "b"))
    }
}

class NanoPromptTest {
    @Test
    fun parsesOneFolder() {
        assertEquals(PROMOTIONS, NanoPrompt.parse("PROMOTIONS"))
        assertEquals(TRANSACTIONS, NanoPrompt.parse(" Transactions.\n"))
        assertEquals(PERSONAL, NanoPrompt.parse("personal"))
        assertEquals(TRANSACTIONS, NanoPrompt.parse("TRANSACTION"))
        assertNull(NanoPrompt.parse("PERSONAL or PROMOTIONS"))
        assertNull(NanoPrompt.parse("I don't know"))
        assertNull(NanoPrompt.parse(null))
    }

    @Test
    fun promptIsBounded() {
        val p = NanoPrompt.build("VM-SHOP", "x".repeat(5000))
        assertTrue(p.length < 1200)
        assertTrue(p.contains("VM-SHOP"))
    }

    @Test
    fun aiLabelsOnlyForUndecidedMessages() {
        val out = SmartLabels.build(
            listOf(SmartLabels.Inbox(1, "VM-SHOP", "new arrivals"), SmartLabels.Inbox(2, "VM-BANK", "Rs 5 debited")),
            emptyMap(), emptyMap(), aiLabels = mapOf(1L to PROMOTIONS, 2L to PROMOTIONS),
        ) { false }
        assertEquals(listOf(PROMOTIONS, TRANSACTIONS), out.map { it.category })
        assertEquals(listOf(SmartLabels.AI_WEIGHT, 1f), out.map { it.weight })
    }
}
