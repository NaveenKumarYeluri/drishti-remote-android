package dev.drishti.remote.host

import dev.drishti.core.crypto.Srp
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostUnattendedTests {
    @Test
    fun passwordValidationChecksLengthAndConfirmation() {
        assertTrue(HostUnattended.validate("short", "short")!!.contains("8 characters"))
        assertTrue(HostUnattended.validate("password123", "password124")!!.contains("do not match"))
        assertNull(HostUnattended.validate("password123", "password123"))
    }

    @Test
    fun verifierRoundTripsAndVerifiesOnlyTheCorrectPassword() {
        val verifier = HostUnattended.createVerifier("password123")
        val salt = HostUnattended.encodeSalt(verifier)
        val value = HostUnattended.encodeVerifier(verifier)
        assertTrue(salt.isNotEmpty())
        assertTrue(value.isNotEmpty())
        assertFalse(salt.contains("password123"))
        assertFalse(value.contains("password123"))

        val parsed = HostUnattended.parse(salt, value)
        assertNotNull(parsed)
        assertTrue(Srp.verifySecret(parsed!!, Srp.DEFAULT_IDENTITY, "password123"))
        assertFalse(Srp.verifySecret(parsed, Srp.DEFAULT_IDENTITY, "wrong-password"))
    }

    @Test
    fun invalidStoredValuesAreRejected() {
        assertNull(HostUnattended.parse("", ""))
        assertNull(HostUnattended.parse("not base64!", "also bad!"))
        assertNull(
            HostUnattended.parse(
                Base64.getEncoder().encodeToString(ByteArray(4)),
                Base64.getEncoder().encodeToString(ByteArray(256)),
            ),
        )
        assertNull(
            HostUnattended.parse(
                Base64.getEncoder().encodeToString(ByteArray(16)),
                Base64.getEncoder().encodeToString(ByteArray(32)),
            ),
        )
        assertEquals("", HostUnattended.sanitizeStored(null))
        assertEquals("abc", HostUnattended.sanitizeStored("  abc  "))
        assertEquals(1024, HostUnattended.sanitizeStored("x".repeat(1200)).length)
    }
}
