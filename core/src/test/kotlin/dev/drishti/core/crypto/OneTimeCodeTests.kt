package dev.drishti.core.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OneTimeCodeTests {
    @Test
    fun generateReturnsFormattedUnambiguousCode(): Unit {
        val code = OneTimeCode.generate()
        assertEquals(9, code.length)
        assertEquals('-', code[4])
        assertEquals(OneTimeCode.LENGTH, OneTimeCode.normalize(code).length)
        assertTrue(code.filter { it != '-' }.all { it in OneTimeCode.ALPHABET })
    }

    @Test
    fun normalizeStripsSeparatorsAndUppercases(): Unit {
        assertEquals("ABCDEFGH", OneTimeCode.normalize("abcd-efgh"))
        assertEquals("ABCDEFGH", OneTimeCode.normalize(" ABCD EFGH "))
        assertEquals("ABCD2345", OneTimeCode.normalize("ab-cd-23-45"))
        assertEquals("", OneTimeCode.normalize(""))
        assertEquals("", OneTimeCode.normalize(null))
    }

    @Test
    fun formatInputInsertsHyphenAndLimitsToEightCharacters(): Unit {
        assertEquals("", OneTimeCode.formatInput(""))
        assertEquals("A", OneTimeCode.formatInput("a"))
        assertEquals("ABCD", OneTimeCode.formatInput("abcd"))
        assertEquals("ABCD-2", OneTimeCode.formatInput("abcd2"))
        assertEquals("ABCD-2345", OneTimeCode.formatInput("abcd2345"))
        assertEquals("ABCD-2345", OneTimeCode.formatInput("abcd23456"))
        assertEquals("ABCD-2345", OneTimeCode.formatInput("abcd-2345"))
        assertEquals("ABCD-2345", OneTimeCode.formatInput(" abcd 2345 "))
        assertEquals("ABCD-2345", OneTimeCode.formatInput("ab!cd@2345"))
        assertEquals("ABCD-2345", OneTimeCode.formatInput("-abcd--2345-"))
    }
}
