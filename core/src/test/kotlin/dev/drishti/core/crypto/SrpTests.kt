package dev.drishti.core.crypto

import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SrpTests {
    @Test
    fun primeIsRfc3526Group14() {
        assertEquals(2048, Srp.N.bitLength())
        assertEquals(BigInteger.valueOf(2), Srp.G)
        assertTrue(Srp.N.toString(16).uppercase().startsWith("FFFFFFFFFFFFFFFFC90FDAA22168C234"))
        assertEquals(256, Srp.pad(Srp.N).size)
        assertEquals(256, Srp.pad(Srp.G).size)
        assertEquals(2, Srp.pad(Srp.G).last().toInt())
    }

    @Test
    fun clientAndHostAgreeOnSessionKey() {
        val verifier = Srp.createVerifier(Srp.DEFAULT_IDENTITY, "ABCD2345")
        val client = SrpClientSession(Srp.DEFAULT_IDENTITY, "ABCD2345")
        val host = SrpHostSession(verifier)

        val m1 = client.computeProof(host.salt, host.B)
        assertEquals(32, m1.size)
        assertTrue(host.verifyClientProof(client.A, m1))
        assertTrue(client.verifyHostProof(host.hostEvidence))
        assertContentEquals(host.sessionKey, client.sessionKey)

        val (c2h, h2c) = Srp.deriveSessionKeys(client.sessionKey)
        assertEquals(32, c2h.size)
        assertEquals(32, h2c.size)
        assertFalse(c2h.contentEquals(h2c))
        assertContentEquals(
            Srp.hkdfSha256(client.sessionKey, "drishti/c2h/v1".toByteArray(Charsets.UTF_8)),
            c2h,
        )
        assertContentEquals(
            Srp.hkdfSha256(client.sessionKey, "drishti/h2c/v1".toByteArray(Charsets.UTF_8)),
            h2c,
        )
    }

    @Test
    fun wrongSecretFailsHostVerification() {
        val verifier = Srp.createVerifier(Srp.DEFAULT_IDENTITY, "ABCD2345")
        val client = SrpClientSession(Srp.DEFAULT_IDENTITY, "WXYZ6789")
        val host = SrpHostSession(verifier)

        val m1 = client.computeProof(host.salt, host.B)
        assertFalse(host.verifyClientProof(client.A, m1))
    }

    @Test
    fun tamperedProofIsRejected() {
        val verifier = Srp.createVerifier(Srp.DEFAULT_IDENTITY, "CODE1234")
        val client = SrpClientSession(Srp.DEFAULT_IDENTITY, "CODE1234")
        val host = SrpHostSession(verifier)

        val m1 = client.computeProof(host.salt, host.B).copyOf()
        m1[0] = (m1[0].toInt() xor 0xFF).toByte()
        assertFalse(host.verifyClientProof(client.A, m1))
    }

    @Test
    fun invalidHostPublicKeyIsRejected() {
        val client = SrpClientSession(Srp.DEFAULT_IDENTITY, "CODE1234")
        val salt = ByteArray(16) { 1 }
        assertFailsWith<IllegalArgumentException> {
            client.computeProof(salt, ByteArray(256))
        }
    }

    @Test
    fun hostEvidenceMismatchIsRejected() {
        val verifier = Srp.createVerifier(Srp.DEFAULT_IDENTITY, "CODE1234")
        val client = SrpClientSession(Srp.DEFAULT_IDENTITY, "CODE1234")
        val host = SrpHostSession(verifier)
        val m1 = client.computeProof(host.salt, host.B)
        assertTrue(host.verifyClientProof(client.A, m1))

        assertFalse(client.verifyHostProof(ByteArray(32)))
        assertTrue(client.verifyHostProof(host.hostEvidence))
        val tampered = host.hostEvidence.copyOf()
        tampered[5] = (tampered[5].toInt() xor 0x01).toByte()
        assertFalse(client.verifyHostProof(tampered))
    }

    @Test
    fun proofCannotBeComputedTwice() {
        val verifier = Srp.createVerifier(Srp.DEFAULT_IDENTITY, "CODE1234")
        val client = SrpClientSession(Srp.DEFAULT_IDENTITY, "CODE1234")
        val host = SrpHostSession(verifier)
        client.computeProof(host.salt, host.B)
        assertFailsWith<IllegalStateException> {
            client.computeProof(host.salt, host.B)
        }
    }

    @Test
    fun verifierIsDeterministicForSameSalt() {
        val salt = ByteArray(16) { it.toByte() }
        val v1 = Srp.createVerifier("drishti", "secret", salt)
        val v2 = Srp.createVerifier("drishti", "secret", salt)
        assertContentEquals(v1.salt, v2.salt)
        assertContentEquals(v1.verifier, v2.verifier)
        assertEquals(256, v1.verifier.size)
        assertTrue(Srp.verifySecret(v1, "drishti", "secret"))
        assertFalse(Srp.verifySecret(v1, "drishti", "wrong"))
        assertFalse(Srp.verifySecret(v1, "drishti", ""))
    }

    @Test
    fun verifierRejectsInvalidInputs() {
        assertFailsWith<IllegalArgumentException> { Srp.createVerifier("", "secret") }
        assertFailsWith<IllegalArgumentException> { Srp.createVerifier("drishti", "") }
        assertFailsWith<IllegalArgumentException> { Srp.createVerifier("drishti", "secret", ByteArray(4)) }
        assertFailsWith<IllegalArgumentException> { SrpHostSession(SrpVerifier(ByteArray(16), ByteArray(10))) }
        assertFailsWith<IllegalArgumentException> { SrpHostSession(SrpVerifier(ByteArray(4), ByteArray(256))) }
    }

    @Test
    fun pbkdf2VerifierRoundTripsAndRejectsWrongKdfOrIterations() {
        val salt = ByteArray(16) { (it + 3).toByte() }
        val verifier = Srp.createVerifier(
            identity = "drishti",
            secret = "correct horse battery staple",
            salt = salt,
            kdf = Srp.KDF_PBKDF2_SHA256_V1,
            kdfIterations = Srp.MIN_PBKDF2_ITERATIONS,
        )
        assertEquals(Srp.KDF_PBKDF2_SHA256_V1, verifier.kdf)
        assertEquals(Srp.MIN_PBKDF2_ITERATIONS, verifier.kdfIterations)
        assertTrue(Srp.verifySecret(verifier, "drishti", "correct horse battery staple"))
        assertFalse(Srp.verifySecret(verifier, "drishti", "wrong"))

        val legacy = Srp.createVerifier("drishti", "correct horse battery staple", salt, Srp.KDF_SHA256_V1)
        assertFalse(verifier.verifier.contentEquals(legacy.verifier))

        val host = SrpHostSession(verifier)
        val client = SrpClientSession("drishti", "correct horse battery staple")
        val m1 = client.computeProof(host.salt, host.B, verifier.kdf, verifier.kdfIterations)
        assertTrue(host.verifyClientProof(client.A, m1))
        assertTrue(client.verifyHostProof(host.hostEvidence))
        assertContentEquals(client.sessionKey, host.sessionKey)

        assertFailsWith<IllegalArgumentException> {
            Srp.createVerifier("drishti", "secret", salt, Srp.KDF_PBKDF2_SHA256_V1, 100)
        }
        assertFailsWith<IllegalArgumentException> {
            Srp.createVerifier("drishti", "secret", salt, "unknown-kdf", 0)
        }
    }

    @Test
    fun hkdfMatchesRfc5869TestCase1() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = hex("000102030405060708090a0b0c")
        val info = hex("f0f1f2f3f4f5f6f7f8f9")
        val expected = hex(
            "3cb25f25faacd57a90434f64d0362f2a" +
                "2d2d0a90cf1a5a4c5db02d56ecc4c5bf" +
                "34007208d5b887185865",
        )
        assertContentEquals(expected, Srp.hkdfSha256(ikm, info, 42, salt))
    }

    private fun hex(value: String): ByteArray {
        val out = ByteArray(value.length / 2)
        for (i in out.indices) {
            out[i] = value.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}

class OneTimeCodeTests {
    @Test
    fun normalizeStripsSeparatorsAndUppercases() {
        assertEquals("ABCD2345", OneTimeCode.normalize("abcd-2345"))
        assertEquals("ABCD2345", OneTimeCode.normalize("  ab cd 23 45 "))
        assertEquals("ABCD2345", OneTimeCode.normalize("ABCD-2345"))
        assertEquals("", OneTimeCode.normalize(""))
        assertEquals("", OneTimeCode.normalize("   "))
        assertEquals("", OneTimeCode.normalize(null))
    }

    @Test
    fun formatAddsDash() {
        assertEquals("ABCD-2345", OneTimeCode.format("ABCD2345"))
        assertEquals("SHORT", OneTimeCode.format("SHORT"))
    }

    @Test
    fun generateProducesFormattedEightCharacterCodes() {
        val pattern = Regex("^[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{4}-[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{4}$")
        val seen = HashSet<String>()
        repeat(20) {
            val code = OneTimeCode.generate()
            assertTrue(pattern.matches(code), "Unexpected code format: $code")
            assertEquals(8, OneTimeCode.normalize(code).length)
            seen.add(code)
        }
        assertTrue(seen.size > 1)
    }

    @Test
    fun formatInputInsertsHyphenAndLimitsToEightCharacters() {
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
