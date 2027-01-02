package dev.drishti.core.crypto

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** A stored SRP verifier (salt + v = g^x mod N + KDF metadata). No plaintext password is retained. */
class SrpVerifier(
    val salt: ByteArray,
    val verifier: ByteArray,
    val kdf: String = Srp.KDF_SHA256_V1,
    val kdfIterations: Int = 0,
)

/**
 * SRP-6a over the RFC 3526 2048-bit MODP group (group 14) with SHA-256.
 *
 * Mirrors the Windows host implementation byte-for-byte: identity "drishti", 256-byte padded
 * public values, RFC 5054-style multiplier k = H(N | PAD(g)), and HKDF-SHA256 directional keys
 * with info strings "drishti/c2h/v1" and "drishti/h2c/v1".
 */
object Srp {
    const val DEFAULT_IDENTITY = "drishti"
    const val SALT_SIZE = 16
    const val KEY_SIZE = 32
    const val PUBLIC_KEY_SIZE = 256
    const val KDF_SHA256_V1 = "sha256-v1"
    const val KDF_PBKDF2_SHA256_V1 = "pbkdf2-sha256-v1"
    const val DEFAULT_PBKDF2_ITERATIONS = 210_000
    const val MIN_PBKDF2_ITERATIONS = 10_000
    const val MAX_PBKDF2_ITERATIONS = 1_000_000

    val SUPPORTED_KDFS: List<String> = listOf(KDF_PBKDF2_SHA256_V1, KDF_SHA256_V1)

    // RFC 3526, 2048-bit MODP Group (group 14).
    private const val PRIME_HEX =
        "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1" +
            "29024E088A67CC74020BBEA63B139B22514A08798E3404DD" +
            "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245" +
            "E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
            "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D" +
            "C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F" +
            "83655D23DCA3AD961C62F356208552BB9ED529077096966D" +
            "670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
            "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9" +
            "DE2BCBF6955817183995497CEA956AE515D2261898FA0510" +
            "15728E5A8AACAA68FFFFFFFFFFFFFFFF"

    private val nBytes: ByteArray = hexToBytes(PRIME_HEX)
    private val gBytes: ByteArray = byteArrayOf(2)
    private val random: SecureRandom = SecureRandom()

    val N: BigInteger = BigInteger(1, nBytes)
    val G: BigInteger = BigInteger.valueOf(2)

    private val kMultiplierBytes: ByteArray = sha256(nBytes, pad(G))
    private val generatorHashXor: ByteArray = xor(sha256(nBytes), sha256(gBytes))
    private val identityHash: ByteArray = sha256(DEFAULT_IDENTITY.toByteArray(Charsets.UTF_8))

    /** k = H(N | PAD(g)) as an integer. */
    val kMultiplier: BigInteger = BigInteger(1, kMultiplierBytes)

    /** Creates a verifier for a secret. For unattended access, prefer [KDF_PBKDF2_SHA256_V1] and persist only salt + verifier + KDF metadata. */
    fun createVerifier(
        identity: String,
        secret: String,
        salt: ByteArray? = null,
        kdf: String = KDF_SHA256_V1,
        kdfIterations: Int = 0,
    ): SrpVerifier {
        require(identity.isNotEmpty()) { "Identity must not be empty." }
        require(secret.isNotEmpty()) { "Secret must not be empty." }
        val normalizedKdf = normalizeKdf(kdf)
        val iterations = resolveKdfIterations(normalizedKdf, kdfIterations)
        val saltBytes = salt ?: randomBytes(SALT_SIZE)
        require(saltBytes.size >= 8) { "Salt must be at least 8 bytes." }
        val x = computeX(identity, secret, saltBytes, normalizedKdf, iterations)
        val v = G.modPow(x, N)
        return SrpVerifier(saltBytes.copyOf(), pad(v), normalizedKdf, iterations)
    }

    /** Checks a candidate secret against a stored verifier without keeping SRP state. */
    fun verifySecret(verifier: SrpVerifier, identity: String, secret: String): Boolean {
        require(identity.isNotEmpty()) { "Identity must not be empty." }
        if (secret.isEmpty() || verifier.salt.size < 8 || verifier.verifier.size != PUBLIC_KEY_SIZE) {
            return false
        }
        val candidate = try {
            createVerifier(identity, secret, verifier.salt, verifier.kdf, verifier.kdfIterations)
        } catch (_: IllegalArgumentException) {
            return false
        }
        return MessageDigest.isEqual(candidate.verifier, verifier.verifier)
    }

    internal fun normalizeKdf(kdf: String?): String = when {
        kdf.isNullOrBlank() || kdf == KDF_SHA256_V1 -> KDF_SHA256_V1
        kdf == KDF_PBKDF2_SHA256_V1 -> KDF_PBKDF2_SHA256_V1
        else -> throw IllegalArgumentException("Unsupported SRP KDF.")
    }

    internal fun resolveKdfIterations(kdf: String, iterations: Int): Int = when (kdf) {
        KDF_SHA256_V1 -> 0
        KDF_PBKDF2_SHA256_V1 -> {
            val resolved = if (iterations == 0) DEFAULT_PBKDF2_ITERATIONS else iterations
            require(resolved in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
                "Invalid SRP KDF iteration count."
            }
            resolved
        }
        else -> throw IllegalArgumentException("Unsupported SRP KDF.")
    }

    /** Derives AES-256 keys for each direction from the SRP session key material. */
    fun deriveSessionKeys(srpKey: ByteArray): Pair<ByteArray, ByteArray> {
        val c2h = hkdfSha256(srpKey, "drishti/c2h/v1".toByteArray(Charsets.UTF_8))
        val h2c = hkdfSha256(srpKey, "drishti/h2c/v1".toByteArray(Charsets.UTF_8))
        return c2h to h2c
    }

    /** Derives a post-SRP 64-bit UDP P2P session token bound to the SRP session key and initial relay token. */
    fun deriveP2PToken(srpKey: ByteArray, previousToken: Long): Long {
        val prefix = "drishti/p2p-token/v1".toByteArray(Charsets.US_ASCII)
        val info = ByteArray(prefix.size + 8)
        prefix.copyInto(info, 0)
        for (i in 0 until 8) {
            info[prefix.size + i] = (previousToken ushr (56 - i * 8)).toByte()
        }
        val derived = hkdfSha256(srpKey, info, length = 8)
        var token = 0L
        for (i in 0 until 8) {
            token = (token shl 8) or (derived[i].toLong() and 0xFFL)
        }
        return token
    }

    internal fun computeX(
        identity: String,
        secret: String,
        salt: ByteArray,
        kdf: String = KDF_SHA256_V1,
        kdfIterations: Int = 0,
    ): BigInteger {
        val inner = sha256(
            identity.toByteArray(Charsets.UTF_8),
            byteArrayOf(0x3A),
            secret.toByteArray(Charsets.UTF_8),
        )
        val normalizedKdf = normalizeKdf(kdf)
        val outer = when (normalizedKdf) {
            KDF_SHA256_V1 -> sha256(salt, inner)
            KDF_PBKDF2_SHA256_V1 -> {
                val iterations = resolveKdfIterations(normalizedKdf, kdfIterations)
                val chars = toHexLower(inner).toCharArray()
                val spec = PBEKeySpec(chars, salt, iterations, KEY_SIZE * 8)
                try {
                    SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
                } finally {
                    spec.clearPassword()
                    chars.fill('\u0000')
                }
            }
            else -> throw IllegalArgumentException("Unsupported SRP KDF.")
        }
        return BigInteger(1, outer)
    }

    private fun toHexLower(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = digits[v ushr 4]
            out[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(out)
    }

    /** Big-endian unsigned encoding left-padded with zeros to [length] bytes. */
    internal fun pad(value: BigInteger, length: Int = PUBLIC_KEY_SIZE): ByteArray {
        if (value.signum() == 0) {
            return ByteArray(length)
        }
        var raw = value.toByteArray()
        if (raw.size > 1 && raw[0] == 0.toByte()) {
            raw = raw.copyOfRange(1, raw.size)
        }
        if (raw.size >= length) {
            return raw.copyOfRange(raw.size - length, raw.size)
        }
        val result = ByteArray(length)
        raw.copyInto(result, length - raw.size)
        return result
    }

    internal fun randomScalar(): BigInteger {
        val bytes = ByteArray(32)
        while (true) {
            random.nextBytes(bytes)
            val value = BigInteger(1, bytes)
            if (value > BigInteger.ONE) {
                return value
            }
        }
    }

    internal fun randomBytes(length: Int): ByteArray = ByteArray(length).also(random::nextBytes)

    internal fun computeClientEvidence(
        salt: ByteArray,
        aBytes: ByteArray,
        bBytes: ByteArray,
        sessionKeyHash: ByteArray,
    ): ByteArray = sha256(generatorHashXor, identityHash, salt, aBytes, bBytes, sessionKeyHash)

    internal fun computeHostEvidence(aBytes: ByteArray, clientEvidence: ByteArray, sessionKeyHash: ByteArray): ByteArray =
        sha256(aBytes, clientEvidence, sessionKeyHash)

    internal fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in parts) {
            digest.update(part)
        }
        return digest.digest()
    }

    internal fun hkdfSha256(
        ikm: ByteArray,
        info: ByteArray,
        length: Int = KEY_SIZE,
        salt: ByteArray = ByteArray(KEY_SIZE),
    ): ByteArray {
        require(length in 1..(255 * KEY_SIZE)) { "Invalid HKDF output length." }
        val prk = hmacSha256(salt, ikm)
        val output = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            val block = mac.doFinal()
            val toCopy = minOf(block.size, length - offset)
            block.copyInto(output, offset, 0, toCopy)
            offset += toCopy
            previous = block
            counter++
        }
        return output
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun xor(a: ByteArray, b: ByteArray): ByteArray {
        val out = ByteArray(a.size)
        for (i in a.indices) {
            out[i] = (a[i].toInt() xor b[i].toInt()).toByte()
        }
        return out
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}

/** Controller-side SRP state. One instance per connection attempt. */
class SrpClientSession(
    private val identity: String,
    private val secret: String,
) {
    private val a: BigInteger
    private val aPublic: BigInteger
    private var expectedHostEvidence: ByteArray? = null
    private var sessionKeyBytes: ByteArray? = null

    init {
        require(identity.isNotEmpty()) { "Identity must not be empty." }
        require(secret.isNotEmpty()) { "Secret must not be empty." }
        a = Srp.randomScalar()
        aPublic = Srp.G.modPow(a, Srp.N)
    }

    /** A = g^a mod N, padded to 256 bytes. */
    val A: ByteArray
        get() = Srp.pad(aPublic)

    /** Computes M1 and the expected host proof M2 from the host's salt, public key B, and optional KDF params. */
    fun computeProof(
        salt: ByteArray,
        bBytes: ByteArray,
        kdf: String = Srp.KDF_SHA256_V1,
        kdfIterations: Int = 0,
    ): ByteArray {
        check(sessionKeyBytes == null) { "SRP proof was already computed for this session." }
        require(salt.size >= 8) { "Invalid SRP salt." }
        require(bBytes.isNotEmpty() && bBytes.size <= Srp.PUBLIC_KEY_SIZE + 8) { "Invalid SRP host public key." }

        val b = BigInteger(1, bBytes).mod(Srp.N)
        require(b != BigInteger.ZERO && b != BigInteger.ONE) { "Invalid SRP host public key value." }

        val x = Srp.computeX(identity, secret, salt, kdf, kdfIterations)
        val v = Srp.G.modPow(x, Srp.N)
        val aBytes = Srp.pad(aPublic)
        val bPadded = Srp.pad(b)
        val u = BigInteger(1, Srp.sha256(aBytes, bPadded))

        val diff = b.subtract(Srp.kMultiplier.multiply(v)).mod(Srp.N)
        check(diff != BigInteger.ZERO) { "Invalid SRP session." }

        // S = (B - k*g^x)^(a + u*x) mod N
        val exponent = a.add(u.multiply(x))
        val s = diff.modPow(exponent, Srp.N)
        val kHash = Srp.sha256(Srp.pad(s))
        val m1 = Srp.computeClientEvidence(salt, aBytes, bPadded, kHash)

        expectedHostEvidence = Srp.computeHostEvidence(aBytes, m1, kHash)
        sessionKeyBytes = kHash
        return m1
    }

    /** Verifies the host's M2 proof in constant time. */
    fun verifyHostProof(hostEvidence: ByteArray): Boolean {
        val expected = expectedHostEvidence ?: return false
        return MessageDigest.isEqual(expected, hostEvidence)
    }

    val sessionKey: ByteArray
        get() = (sessionKeyBytes ?: error("SRP proof has not been computed yet.")).copyOf()
}

/** Host-side SRP state. One instance per connection attempt. */
class SrpHostSession(verifier: SrpVerifier) {
    private val b: BigInteger
    private val bPublic: BigInteger
    private val v: BigInteger
    private val saltBytes: ByteArray
    private var hostEvidenceBytes: ByteArray? = null
    private var sessionKeyBytes: ByteArray? = null

    init {
        require(verifier.salt.size >= 8 && verifier.verifier.size == Srp.PUBLIC_KEY_SIZE) { "Invalid SRP verifier." }
        v = BigInteger(1, verifier.verifier)
        require(v != BigInteger.ZERO && v < Srp.N) { "Invalid SRP verifier value." }
        saltBytes = verifier.salt.copyOf()
        b = Srp.randomScalar()
        bPublic = Srp.kMultiplier.multiply(v).add(Srp.G.modPow(b, Srp.N)).mod(Srp.N)
        check(bPublic != BigInteger.ZERO && bPublic != BigInteger.ONE) { "Failed to generate SRP host challenge." }
    }

    val salt: ByteArray
        get() = saltBytes.copyOf()

    /** B = (k*v + g^b) mod N, padded to 256 bytes. */
    val B: ByteArray
        get() = Srp.pad(bPublic)

    /** Verifies the controller's evidence M1 and produces the host evidence M2. */
    fun verifyClientProof(aBytes: ByteArray, clientEvidence: ByteArray): Boolean {
        if (aBytes.isEmpty() || aBytes.size > Srp.PUBLIC_KEY_SIZE + 8 || clientEvidence.size != 32) {
            return false
        }
        val a = BigInteger(1, aBytes).mod(Srp.N)
        if (a == BigInteger.ZERO || a == BigInteger.ONE) {
            return false
        }
        val aPadded = Srp.pad(a)
        val bPadded = Srp.pad(bPublic)
        val u = BigInteger(1, Srp.sha256(aPadded, bPadded))

        // S = (A * v^u)^b mod N
        val vu = v.modPow(u, Srp.N)
        val sBase = a.multiply(vu).mod(Srp.N)
        val s = sBase.modPow(b, Srp.N)
        val kHash = Srp.sha256(Srp.pad(s))
        val expectedM1 = Srp.computeClientEvidence(saltBytes, aPadded, bPadded, kHash)
        if (!MessageDigest.isEqual(expectedM1, clientEvidence)) {
            return false
        }

        hostEvidenceBytes = Srp.computeHostEvidence(aPadded, expectedM1, kHash)
        sessionKeyBytes = kHash
        return true
    }

    val hostEvidence: ByteArray
        get() = (hostEvidenceBytes ?: error("Client proof has not been verified yet.")).copyOf()

    val sessionKey: ByteArray
        get() = (sessionKeyBytes ?: error("Client proof has not been verified yet.")).copyOf()
}
