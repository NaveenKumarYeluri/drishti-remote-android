package dev.drishti.core.crypto

import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Thrown when an encrypted frame cannot be authenticated or the channel is misused. */
class SecureChannelException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Authenticated encryption for one session direction pair. Uses AES-256-GCM with an implicit
 * nonce (4 zero bytes + 8-byte big-endian counter). Transport is ordered, so both peers must
 * observe frames in exactly the same order; replay/out-of-order frames fail.
 */
class SecureChannel(sendKey: ByteArray, receiveKey: ByteArray) : AutoCloseable {
    companion object {
        const val KEY_SIZE = 32
        const val NONCE_SIZE = 12
        const val TAG_SIZE = 16
        const val TAG_BITS = TAG_SIZE * 8

        /** Creates matched channel instances for both ends from the SRP-derived directional keys. */
        fun createPair(
            controllerToHostKey: ByteArray,
            hostToControllerKey: ByteArray,
        ): Pair<SecureChannel, SecureChannel> =
            SecureChannel(controllerToHostKey, hostToControllerKey) to
                SecureChannel(hostToControllerKey, controllerToHostKey)
    }

    private val sendKeyBytes: ByteArray = sendKey.copyOf()
    private val receiveKeyBytes: ByteArray = receiveKey.copyOf()
    private val sendKeySpec: SecretKeySpec
    private val receiveKeySpec: SecretKeySpec
    private val sealCipher: Cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private val openCipher: Cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private val sendNonce = ByteArray(NONCE_SIZE)
    private val receiveNonce = ByteArray(NONCE_SIZE)
    private val sealLock = Any()
    private val openLock = Any()
    private var sent: ULong = 0uL
    private var received: ULong = 0uL

    @Volatile
    private var closed = false

    init {
        require(sendKey.size == KEY_SIZE) { "Send key must be $KEY_SIZE bytes." }
        require(receiveKey.size == KEY_SIZE) { "Receive key must be $KEY_SIZE bytes." }
        sendKeySpec = SecretKeySpec(sendKeyBytes, "AES")
        receiveKeySpec = SecretKeySpec(receiveKeyBytes, "AES")
    }

    val sendCounter: ULong
        get() = synchronized(sealLock) { sent }

    val receiveCounter: ULong
        get() = synchronized(openLock) { received }

    fun sealedLength(plaintextLength: Int): Int = Math.addExact(plaintextLength, TAG_SIZE)

    fun seal(plaintext: ByteArray): ByteArray {
        synchronized(sealLock) {
            check(!closed) { "Secure channel is closed." }
            check(sent != ULong.MAX_VALUE) { "Secure channel nonce space exhausted." }
            writeNonce(sendNonce, sent)
            val output = try {
                sealCipher.init(
                    Cipher.ENCRYPT_MODE,
                    sendKeySpec,
                    GCMParameterSpec(TAG_BITS, sendNonce),
                )
                // SunJCE returns ciphertext || tag for GCM; do not append the tag again.
                sealCipher.doFinal(plaintext)
            } catch (e: GeneralSecurityException) {
                throw SecureChannelException("Failed to encrypt frame.", e)
            }
            sent += 1uL
            return output
        }
    }

    fun open(sealedData: ByteArray): ByteArray {
        if (sealedData.size < TAG_SIZE) {
            throw SecureChannelException("Encrypted frame is too short.")
        }
        synchronized(openLock) {
            check(!closed) { "Secure channel is closed." }
            check(received != ULong.MAX_VALUE) { "Secure channel nonce space exhausted." }
            writeNonce(receiveNonce, received)
            val plaintext = try {
                openCipher.init(
                    Cipher.DECRYPT_MODE,
                    receiveKeySpec,
                    GCMParameterSpec(TAG_BITS, receiveNonce),
                )
                openCipher.doFinal(sealedData)
            } catch (e: GeneralSecurityException) {
                throw SecureChannelException(
                    "Encrypted frame failed authentication or was replayed/out of order.",
                    e,
                )
            }
            received += 1uL
            return plaintext
        }
    }

    override fun close() {
        synchronized(sealLock) {
            synchronized(openLock) {
                closed = true
                sendKeyBytes.fill(0)
                receiveKeyBytes.fill(0)
                sendNonce.fill(0)
                receiveNonce.fill(0)
            }
        }
    }

    private fun writeNonce(dest: ByteArray, counter: ULong) {
        val value = counter.toLong()
        dest[4] = (value ushr 56).toByte()
        dest[5] = (value ushr 48).toByte()
        dest[6] = (value ushr 40).toByte()
        dest[7] = (value ushr 32).toByte()
        dest[8] = (value ushr 24).toByte()
        dest[9] = (value ushr 16).toByte()
        dest[10] = (value ushr 8).toByte()
        dest[11] = value.toByte()
    }
}
