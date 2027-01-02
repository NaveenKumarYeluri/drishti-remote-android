package dev.drishti.remote.host

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts the stored unattended SRP verifier at rest using a hardware-backed (when available)
 * Android Keystore AES-256-GCM key. Values prefixed with [PREFIX] are encrypted; legacy plaintext
 * Base64 values are returned as-is on decrypt and upgraded on the next save.
 */
internal object HostVerifierCipher {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "drishti_host_unattended_verifier_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
    private const val PREFIX = "ks1:"

    fun encrypt(plaintext: String): String {
        val value = plaintext.trim()
        if (value.isEmpty()) {
            return ""
        }
        if (value.startsWith(PREFIX)) {
            return value
        }
        return try {
            val key = getOrCreateKey() ?: return value
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            val encoder = Base64.getEncoder()
            "$PREFIX${encoder.encodeToString(iv)}:${encoder.encodeToString(ciphertext)}"
        } catch (_: Exception) {
            value
        }
    }

    fun decrypt(stored: String): String {
        val value = stored.trim()
        if (value.isEmpty()) {
            return ""
        }
        if (!value.startsWith(PREFIX)) {
            return value
        }
        return try {
            val body = value.substring(PREFIX.length)
            val separator = body.indexOf(':')
            if (separator <= 0 || separator >= body.lastIndex) {
                return ""
            }
            val decoder = Base64.getDecoder()
            val iv = decoder.decode(body.substring(0, separator))
            val ciphertext = decoder.decode(body.substring(separator + 1))
            val key = loadKey() ?: return ""
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    private fun loadKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun getOrCreateKey(): SecretKey? {
        loadKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}
