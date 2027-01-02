package dev.drishti.remote.host

import dev.drishti.core.crypto.Srp
import dev.drishti.core.crypto.SrpVerifier
import java.util.Base64

/**
 * Rules and verifier encoding for optional unattended Android host access. Only the salted SRP
 * verifier (salt + v = g^x mod N) is persisted; the plaintext password is never stored.
 */
object HostUnattended {
    const val MIN_PASSWORD_LENGTH = 8
    private const val MAX_STORED_LENGTH = 1024

    fun validate(password: String, confirm: String): String? {
        if (password.length < MIN_PASSWORD_LENGTH) {
            return "Unattended password must be at least 8 characters."
        }
        if (!password.contentEquals(confirm)) {
            return "The two passwords do not match."
        }
        return null
    }

    fun createVerifier(password: String): SrpVerifier =
        Srp.createVerifier(
            identity = Srp.DEFAULT_IDENTITY,
            secret = password,
            kdf = Srp.KDF_PBKDF2_SHA256_V1,
            kdfIterations = Srp.DEFAULT_PBKDF2_ITERATIONS,
        )

    fun encodeSalt(verifier: SrpVerifier): String =
        Base64.getEncoder().encodeToString(verifier.salt)

    fun encodeVerifier(verifier: SrpVerifier): String {
        val encoded = Base64.getEncoder().encodeToString(verifier.verifier)
        return if (verifier.kdf == Srp.KDF_PBKDF2_SHA256_V1) {
            "${verifier.kdf}:${verifier.kdfIterations}:$encoded"
        } else {
            encoded
        }
    }

    fun sanitizeStored(value: String?): String =
        value?.trim().orEmpty().take(MAX_STORED_LENGTH)

    fun parse(saltBase64: String?, verifierEncoded: String?): SrpVerifier? {
        val saltText = saltBase64?.trim().orEmpty()
        val verifierText = verifierEncoded?.trim().orEmpty()
        if (saltText.isEmpty() || verifierText.isEmpty()) {
            return null
        }
        return try {
            val salt = Base64.getDecoder().decode(saltText)
            if (salt.size < 8) {
                return null
            }
            val kdf: String
            val iterations: Int
            val base64Part: String
            if (verifierText.startsWith("${Srp.KDF_PBKDF2_SHA256_V1}:")) {
                val parts = verifierText.split(':', limit = 3)
                if (parts.size != 3) {
                    return null
                }
                kdf = parts[0]
                iterations = parts[1].toIntOrNull() ?: return null
                if (iterations !in Srp.MIN_PBKDF2_ITERATIONS..Srp.MAX_PBKDF2_ITERATIONS) {
                    return null
                }
                base64Part = parts[2]
            } else {
                kdf = Srp.KDF_SHA256_V1
                iterations = 0
                base64Part = verifierText
            }
            val verifier = Base64.getDecoder().decode(base64Part)
            if (verifier.size != Srp.PUBLIC_KEY_SIZE) {
                return null
            }
            SrpVerifier(salt, verifier, kdf, iterations)
        } catch (_: Exception) {
            null
        }
    }
}
