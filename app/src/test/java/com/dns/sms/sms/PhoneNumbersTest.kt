package com.dns.sms.sms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumbersTest {
    @Test fun normalize() {
        assertEquals("+919800012345", PhoneNumbers.normalize(" +91 98000-12345 "))
        assertEquals("09800012345", PhoneNumbers.normalize("(0) 98000 12345"))
        assertEquals("VM-HDFCBK", PhoneNumbers.normalize(" VM-HDFCBK "))
    }

    @Test fun sameNumberAcrossPrefixes() {
        assertTrue(PhoneNumbers.same("+919800012345", "09800012345"))
        assertTrue(PhoneNumbers.same("+91 98000 12345", "9800012345"))
        assertTrue(PhoneNumbers.same("vm-hdfcbk", "VM-HDFCBK"))
        assertFalse(PhoneNumbers.same("+919800012345", "+919800012346"))
        assertFalse(PhoneNumbers.same("12345", "912345")) // short codes need exact match
    }

    @Test fun initials() {
        assertEquals("AB", PhoneNumbers.initials("asha  bhat"))
        assertEquals("R", PhoneNumbers.initials("Ravi"))
        assertEquals("#", PhoneNumbers.initials("+91 98000 12345"))
        assertEquals("अ", PhoneNumbers.initials("अमित"))
    }

    @Test fun colorIndexIsStableAndInRange() {
        val a = PhoneNumbers.colorIndex("+919800012345", 8)
        assertEquals(a, PhoneNumbers.colorIndex("+91 98000 12345", 8))
        assertTrue(a in 0 until 8)
    }

    // SECURITY_AUDIT M-2: a foreign number ending in the same 10 digits is a different person.
    @Test fun foreignNumberIsNotAnIndianContact() {
        assertFalse(PhoneNumbers.same("+19175550123", "+919175550123"))
        assertFalse(PhoneNumbers.same("+1 917 555 0123", "9175550123"))
        assertFalse(PhoneNumbers.same("0019175550123", "09175550123"))
        assertTrue(PhoneNumbers.same("00919175550123", "9175550123"))
        assertTrue(PhoneNumbers.same("+1 917 555 0123", "+19175550123"))
        assertFalse(PhoneNumbers.same("8001234", "+918008001234")) // 7 digits no longer match a longer number
        assertEquals("9175550123", PhoneNumbers.key("+91 91755 50123"))
        assertEquals("+19175550123", PhoneNumbers.key("+1 (917) 555-0123"))
        assertEquals(null, PhoneNumbers.key("VM-HDFCBK"))
        // Without "+", only the Indian 0 / 91 forms are trimmed; a US number sent bare keeps its 1.
        assertFalse(PhoneNumbers.same("19175550123", "9175550123"))
        assertTrue(PhoneNumbers.same("919175550123", "+91 91755 50123"))
        assertTrue(PhoneNumbers.same("022 2345 6789", "+91 22 2345 6789")) // landline with STD code
    }
}
