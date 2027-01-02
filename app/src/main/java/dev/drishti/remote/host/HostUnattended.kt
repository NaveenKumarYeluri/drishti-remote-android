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
        Srp.createVerifier(Srp.DEFAULT_IDENTITY, password)

    fun encodeSalt(verifier: SrpVerifier): String =
        Base64.getEncoder().encodeToString(verifier.salt)

    fun encodeVerifier(verifier: SrpVerifier): String =
        Base64.getEncoder().encodeToString(verifier.verifier)

    fun sanitizeStored(value: String?): String =
        value?.trim().orEmpty().take(MAX_STORED_LENGTH)

    fun parse(saltBase64: String?, verifierBase64: String?): SrpVerifier? {
        val saltText = saltBase64?.trim().orEmpty()
        val verifierText = verifierBase64?.trim().orEmpty()
        if (saltText.isEmpty() || verifierText.isEmpty()) {
            return null
        }
        return try {
            val salt = Base64.getDecoder().decode(saltText)
            val verifier = Base64.getDecoder().decode(verifierText)
            if (salt.size < 8 || verifier.size != Srp.PUBLIC_KEY_SIZE) {
                return null
            }
            SrpVerifier(salt, verifier)
        } catch (_: Exception) {
            null
        }
    }
}
