package com.dns.sms.classify

import com.dns.sms.classify.Category.*
import org.junit.Assert.*
import org.junit.Test

class SmartModelTest {

    private val promoTexts = listOf(
        "Big Diwali sale! Flat 50% off on shoes. Shop now at myshop.in",
        "Get cashback of Rs 100 on your next order. Offer valid till Sunday",
        "Hurry! Mega sale ends tonight, upto 70% off on fashion",
        "Exclusive deal for you: buy 1 get 1 free on pizzas today",
        "Win exciting prizes! Shop for Rs.499 and get a free gift",
        "New arrivals are here. Use code NEW20 for extra discount",
    )
    private val txnTexts = listOf(
        "Rs 1,250.00 debited from a/c XX1234 on 12-08-24. Avl bal Rs 5,000",
        "Your a/c XX9876 is credited with INR 20,000 on 01/09/2024 by NEFT",
        "UPI txn of Rs 99 to merchant successful. Ref 123456789012",
        "Your electricity bill of Rs 1535 is due on 12-08-19. Pay now",
        "Payment of Rs 650 received for your mobile bill. Thank you",
        "Your OTP for login is 482913. Valid for 10 minutes",
    )
    private val personalTexts = listOf(
        "Hey, are we still meeting for dinner tonight?",
        "Call me when you reach home",
        "Happy birthday bhai! Party kab hai?",
        "Mummy said come early tomorrow",
        "Can you send me the photos from the trip",
        "Running late, will be there in 10 mins",
    )

    private fun dataset(copies: Int = 8): List<LabeledSms> = buildList {
        repeat(copies) { i ->
            promoTexts.forEach { add(LabeledSms("AD-SHOP$i", "$it $i", PROMOTIONS)) }
            txnTexts.forEach { add(LabeledSms("VM-BANK$i", "$it $i", TRANSACTIONS)) }
            personalTexts.forEach { add(LabeledSms("+91980001234$i", "$it $i", PERSONAL)) }
        }
    }

    @Test
    fun learnsTheThreeFolders() {
        val trained = SmartModel.train(dataset())
        val model = trained.model!!
        assertTrue("accuracy ${trained.accuracy}", trained.accuracy >= SmartModel.MIN_ACCURACY)
        // Unseen messages with the same kind of wording.
        assertEquals(PROMOTIONS, model.predict("XY-NEWBRAND", "Flat 40% off this weekend only, shop now").category)
        assertEquals(
            TRANSACTIONS,
            model.predict("XY-SOMEBK", "Rs 300 debited from a/c XX5555, avl bal Rs 900").category
        )
        assertEquals(PERSONAL, model.predict("+919811122233", "are you coming home for dinner tonight?").category)
    }

    @Test
    fun tooLittleDataGivesNoModel() {
        val few = dataset(1).take(10)
        assertNull(SmartModel.train(few).model)
        // Only one folder: nothing to tell apart.
        val oneFolder = List(60) { LabeledSms("AD-X", "sale $it", PROMOTIONS) }
        assertNull(SmartModel.train(oneFolder).model)
    }

    @Test
    fun inaccurateModelIsRejected() {
        // Labels that are pure noise cannot reach the accuracy bar.
        val rnd = java.util.Random(1)
        val noise = List(300) {
            LabeledSms(
                "AB-${rnd.nextInt(5)}",
                "message ${rnd.nextInt(5)}",
                Category.entries[rnd.nextInt(3)]
            )
        }
        assertNull(SmartModel.train(noise).model)
    }

    @Test
    fun saveAndLoadGiveTheSameAnswers() {
        val model = SmartModel.train(dataset()).model!!
        val copy = SmartModel.fromBytes(model.toBytes())!!
        val a = model.predict("VM-BANK", "Rs 10 debited")
        val b = copy.predict("VM-BANK", "Rs 10 debited")
        assertEquals(a.category, b.category)
        assertEquals(a.probability, b.probability, 1e-6f)
        assertNull(SmartModel.fromBytes(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun trainingIsDeterministic() {
        val a = SmartModel.train(dataset()).model!!.toBytes()
        val b = SmartModel.train(dataset()).model!!.toBytes()
        assertTrue(a.contentEquals(b))
    }

    @Test
    fun guessOnlyWhenSure() {
        val model = SmartModel.train(dataset()).model!!
        val strict = model.asGuess(threshold = 1.01f)
        assertNull(strict.guess("VM-BANK", "Rs 10 debited"))
        assertEquals(TRANSACTIONS, model.asGuess(0.0f).guess("VM-BANK", "Rs 10 debited from a/c"))
    }

    @Test
    fun placeholdersHideValues() {
        val n =
            SmartModel.normalize("Pay Rs. 1,535.50 by 12-08-19 at 10:30 AM on https://pay.example.com/x or call 98000 12345")
        assertTrue(n, n.contains("zamt"))
        assertTrue(n, n.contains("zdate"))
        assertTrue(n, n.contains("ztime"))
        assertTrue(n, n.contains("zurl"))
        assertTrue(n, n.contains("zphone"))
        assertTrue(n, !n.contains("1535") && !n.contains("98000"))
        assertTrue(SmartModel.normalize("Your PNR 4521 for 3 Oct 2019").contains("zdate"))
    }

    @Test
    fun hostileInputIsFast() {
        val model = SmartModel.train(dataset()).model!!
        val evil = "1".repeat(50_000) + "-".repeat(50_000) + "http://" + "a".repeat(50_000)
        val start = System.nanoTime()
        model.predict("X", evil)
        assertTrue((System.nanoTime() - start) < 500_000_000L)
    }

    @Test
    fun predictionIsFast() {
        val model = SmartModel.train(dataset()).model!!
        val body = "Rs 1,250.00 debited from a/c XX1234 on 12-08-24. Avl bal Rs 5,000. Not you? Call 18001234567"
        repeat(200) { model.predict("VM-HDFCBK", body) } // warm up
        val n = 2000
        val start = System.nanoTime()
        repeat(n) { model.predict("VM-HDFCBK", body) }
        val perMessageMs = (System.nanoTime() - start) / 1e6 / n
        assertTrue("per message $perMessageMs ms", perMessageMs < 1.0)
    }
}
