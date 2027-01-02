package dev.drishti.core.session

import dev.drishti.core.crypto.SecureChannel
import dev.drishti.core.crypto.SecureChannelException
import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.FileChunkPacket
import dev.drishti.core.protocol.SessionPacket
import dev.drishti.core.protocol.SessionPacketCodec
import dev.drishti.core.protocol.VideoFramePacket
import dev.drishti.core.transport.Transport
import dev.drishti.core.transport.TransportFrame
import dev.drishti.core.transport.TransportKind
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * An authenticated, end-to-end encrypted remote session. Wraps a transport plus the AES-GCM
 * channel and exposes typed send/receive helpers. All sends are serialized so the channel's
 * nonce counter order always matches the transport's frame order.
 */
class SecureSession internal constructor(
    internal val transport: Transport,
    private val channel: SecureChannel,
) : AutoCloseable {
    private val sendMutex = Mutex()
    private val closed = AtomicBoolean(false)
    private val disposed = AtomicBoolean(false)

    val transportKind: TransportKind
        get() = transport.kind

    val isClosed: Boolean
        get() = closed.get()

    suspend fun sendControl(message: ControlMessage) {
        sendPlaintext(SessionPacketCodec.encode(message))
    }

    suspend fun sendVideoFrame(frame: VideoFramePacket) {
        sendPlaintext(SessionPacketCodec.encode(frame))
    }

    suspend fun sendClipboard(text: String) {
        sendPlaintext(SessionPacketCodec.encodeClipboard(text))
    }

    suspend fun sendClipboardImage(png: ByteArray) {
        sendPlaintext(SessionPacketCodec.encodeClipboardImage(png))
    }

    suspend fun sendAudio(pcm: ByteArray) {
        sendPlaintext(SessionPacketCodec.encodeAudio(pcm))
    }

    suspend fun sendAudioAdpcm(adpcm: ByteArray) {
        sendPlaintext(SessionPacketCodec.encodeAudioAdpcm(adpcm))
    }

    suspend fun sendMicrophoneAudio(pcm: ByteArray) {
        sendPlaintext(SessionPacketCodec.encodeMicrophoneAudio(pcm))
    }

    suspend fun sendMicrophoneAudioAdpcm(adpcm: ByteArray) {
        sendPlaintext(SessionPacketCodec.encodeMicrophoneAudioAdpcm(adpcm))
    }

    suspend fun sendFileChunk(chunk: FileChunkPacket) {
        sendPlaintext(SessionPacketCodec.encode(chunk))
    }

    private suspend fun sendPlaintext(plaintext: ByteArray) {
        if (closed.get()) {
            throw IOException("Secure session is closed.")
        }
        sendMutex.withLock {
            if (closed.get()) {
                throw IOException("Secure session is closed.")
            }
            val sealedFrame = channel.seal(plaintext)
            transport.sendBinary(sealedFrame)
        }
    }

    /**
     * Reads and authenticates the next session packet. Returns null when the peer closed the
     * transport. Unknown/forward-compatible packet kinds are skipped. Throws
     * [SecureChannelException] if a frame fails authentication.
     */
    suspend fun receive(): SessionPacket? {
        var unexpectedTextFrames = 0
        while (true) {
            val frame = transport.receive() ?: return null
            when (frame) {
                is TransportFrame.Text -> {
                    unexpectedTextFrames += 1
                    if (unexpectedTextFrames > MAX_POST_HANDSHAKE_TEXT_FRAMES) {
                        throw SecureChannelException("Too many unexpected plaintext frames after handshake.")
                    }
                    continue // No plaintext is accepted after the handshake.
                }
                is TransportFrame.Binary -> {
                    unexpectedTextFrames = 0
                    val plaintext = channel.open(frame.data)
                    val packet = SessionPacketCodec.decode(plaintext) ?: continue
                    return packet
                }
            }
        }
    }

    private companion object {
        const val MAX_POST_HANDSHAKE_TEXT_FRAMES = 16
    }

    /** Best-effort graceful close: sends an encrypted disconnect notice, then closes the transport. */
    suspend fun closeGracefully(reason: String = "disconnect") {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        try {
            withTimeoutOrNull(1500L) {
                sendMutex.withLock {
                    val plaintext = SessionPacketCodec.encode(
                        ControlMessage(type = ControlTypes.DISCONNECT, reason = reason),
                    )
                    transport.sendBinary(channel.seal(plaintext))
                }
            }
        } catch (_: Exception) {
            // Best effort only; the transport is closed below regardless.
        }
        try {
            transport.close()
        } catch (_: Exception) {
            // ignored
        }
    }

    /** Immediately closes the transport and marks the session closed. Safe to call from any thread. */
    fun abort() {
        closed.set(true)
        try {
            transport.close()
        } catch (_: Exception) {
            // ignored
        }
    }

    override fun close() {
        dispose()
    }

    fun dispose() {
        if (!disposed.compareAndSet(false, true)) {
            return
        }
        abort()
        channel.close()
    }
}
