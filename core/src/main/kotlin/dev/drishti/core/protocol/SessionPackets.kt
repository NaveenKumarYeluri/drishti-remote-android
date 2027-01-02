package dev.drishti.core.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

enum class PacketKind(val code: Int) {
    VideoFrame(1),
    Control(2),
    Clipboard(3),
    FileChunk(4),
    ClipboardImage(5),
    Audio(6),
    AudioAdpcm(7),
    MicrophoneAudio(8),
    MicrophoneAudioAdpcm(9),
}

data class VideoFramePacket(
    val width: Int,
    val height: Int,
    val x: Int = 0,
    val y: Int = 0,
    val format: Int = FORMAT_JPEG,
    val frameId: Int = 0,
    val timestampMs: Long = 0L,
    val data: ByteArray = ByteArray(0),
) {
    companion object {
        const val FORMAT_JPEG = 0
        const val HEADER_SIZE = 29 // 4+4+4+4+1+4+8
        const val MAX_DIMENSION = 32768

        fun tryDecode(payload: ByteArray): VideoFramePacket? = tryDecode(payload, 0)

        internal fun tryDecode(payload: ByteArray, offset: Int): VideoFramePacket? {
            if (payload.size - offset < HEADER_SIZE) {
                return null
            }
            val buffer = ByteBuffer.wrap(payload, offset, payload.size - offset).order(ByteOrder.LITTLE_ENDIAN)
            val width = buffer.getInt(offset)
            val height = buffer.getInt(offset + 4)
            if (width <= 0 || height <= 0 || width > MAX_DIMENSION || height > MAX_DIMENSION) {
                return null
            }
            val x = buffer.getInt(offset + 8)
            val y = buffer.getInt(offset + 12)
            val format = payload[offset + 16].toInt() and 0xFF
            if (format != FORMAT_JPEG) {
                return null
            }
            val frameId = buffer.getInt(offset + 17)
            val timestampMs = buffer.getLong(offset + 21)
            val data = payload.copyOfRange(offset + HEADER_SIZE, payload.size)
            return VideoFramePacket(
                width = width,
                height = height,
                x = x,
                y = y,
                format = format,
                frameId = frameId,
                timestampMs = timestampMs,
                data = data,
            )
        }
    }

    fun encode(): ByteArray {
        require(width > 0 && height > 0) { "Frame dimensions must be positive." }
        if (format != FORMAT_JPEG) {
            throw UnsupportedOperationException("Unsupported frame format $format.")
        }
        val output = ByteArray(HEADER_SIZE + data.size)
        val buffer = ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(width)
        buffer.putInt(height)
        buffer.putInt(x)
        buffer.putInt(y)
        output[16] = format.toByte()
        buffer.position(17)
        buffer.putInt(frameId)
        buffer.putLong(timestampMs)
        data.copyInto(output, HEADER_SIZE)
        return output
    }
}

data class FileChunkPacket(
    val transferId: UUID,
    val offset: Long,
    val data: ByteArray,
) {
    companion object {
        const val HEADER_SIZE = 24 // 16-byte .NET GUID + 8-byte offset

        fun tryDecode(payload: ByteArray): FileChunkPacket? = tryDecode(payload, 0)

        internal fun tryDecode(payload: ByteArray, offset: Int): FileChunkPacket? {
            if (payload.size - offset < HEADER_SIZE) {
                return null
            }
            val transferId = UuidWire.fromDotNetBytes(payload, offset)
            if (transferId.mostSignificantBits == 0L && transferId.leastSignificantBits == 0L) {
                return null
            }
            val chunkOffset = ByteBuffer.wrap(payload, offset + 16, 8).order(ByteOrder.LITTLE_ENDIAN).getLong()
            if (chunkOffset < 0) {
                return null
            }
            val data = payload.copyOfRange(offset + HEADER_SIZE, payload.size)
            if (data.isEmpty() || data.size > FileTransferRules.CHUNK_SIZE) {
                return null
            }
            return FileChunkPacket(transferId, chunkOffset, data)
        }
    }

    fun encode(): ByteArray {
        require(transferId.mostSignificantBits != 0L || transferId.leastSignificantBits != 0L) {
            "Transfer id must not be empty."
        }
        require(offset >= 0) { "Offset must not be negative." }
        val output = ByteArray(HEADER_SIZE + data.size)
        UuidWire.toDotNetBytes(transferId).copyInto(output, 0)
        ByteBuffer.wrap(output, 16, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(offset)
        data.copyInto(output, HEADER_SIZE)
        return output
    }
}

sealed interface SessionPacket {
    data class Video(val frame: VideoFramePacket) : SessionPacket
    data class Control(val message: ControlMessage) : SessionPacket
    data class ClipboardText(val text: String) : SessionPacket
    data class ClipboardImage(val png: ByteArray) : SessionPacket
    data class FileChunk(val chunk: FileChunkPacket) : SessionPacket
    data class Audio(val pcm: ByteArray) : SessionPacket
    data class AudioAdpcm(val data: ByteArray) : SessionPacket
    data class MicrophoneAudio(val pcm: ByteArray) : SessionPacket
    data class MicrophoneAudioAdpcm(val data: ByteArray) : SessionPacket
}

object SessionPacketCodec {
    const val MAX_PLAINTEXT_BYTES = 16 * 1024 * 1024

    fun encode(message: ControlMessage): ByteArray {
        val payload = ControlMessageCodec.serializeToUtf8(message)
        return wrap(PacketKind.Control, payload)
    }

    fun encodeClipboard(text: String): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_PLAINTEXT_BYTES - 1) { "Clipboard text is too large." }
        return wrap(PacketKind.Clipboard, bytes)
    }

    fun encodeClipboardImage(png: ByteArray): ByteArray {
        require(ClipboardRules.isValidImage(png)) { "Clipboard image is not a valid PNG or is too large." }
        return wrap(PacketKind.ClipboardImage, png)
    }

    fun encode(frame: VideoFramePacket): ByteArray = wrap(PacketKind.VideoFrame, frame.encode())

    fun encode(chunk: FileChunkPacket): ByteArray = wrap(PacketKind.FileChunk, chunk.encode())

    fun encodeAudio(pcm: ByteArray): ByteArray {
        require(AudioRules.isValidChunk(pcm)) { "Audio chunk is not valid PCM." }
        return wrap(PacketKind.Audio, pcm)
    }

    fun encodeAudioAdpcm(adpcm: ByteArray): ByteArray {
        require(AudioAdpcmCodec.isValidEncodedChunk(adpcm)) {
            "Audio ADPCM chunk is not a valid compressed block."
        }
        return wrap(PacketKind.AudioAdpcm, adpcm)
    }

    fun encodeMicrophoneAudio(pcm: ByteArray): ByteArray {
        require(AudioRules.isValidChunk(pcm)) { "Microphone audio chunk is not valid PCM." }
        return wrap(PacketKind.MicrophoneAudio, pcm)
    }

    fun encodeMicrophoneAudioAdpcm(adpcm: ByteArray): ByteArray {
        require(AudioAdpcmCodec.isValidEncodedChunk(adpcm)) {
            "Microphone ADPCM chunk is not a valid compressed block."
        }
        return wrap(PacketKind.MicrophoneAudioAdpcm, adpcm)
    }

    fun decode(plaintext: ByteArray): SessionPacket? {
        if (plaintext.isEmpty() || plaintext.size > MAX_PLAINTEXT_BYTES) {
            return null
        }
        val kind = plaintext[0].toInt() and 0xFF
        val payloadLength = plaintext.size - 1
        return when (kind) {
            PacketKind.Control.code ->
                ControlMessageCodec.deserialize(String(plaintext, 1, payloadLength, Charsets.UTF_8))
                    ?.let { SessionPacket.Control(it) }
            PacketKind.Clipboard.code ->
                SessionPacket.ClipboardText(String(plaintext, 1, payloadLength, Charsets.UTF_8))
            PacketKind.ClipboardImage.code -> {
                val payload = plaintext.copyOfRange(1, plaintext.size)
                if (ClipboardRules.isValidImage(payload)) SessionPacket.ClipboardImage(payload) else null
            }
            PacketKind.VideoFrame.code -> VideoFramePacket.tryDecode(plaintext, 1)?.let { SessionPacket.Video(it) }
            PacketKind.FileChunk.code -> FileChunkPacket.tryDecode(plaintext, 1)?.let { SessionPacket.FileChunk(it) }
            PacketKind.Audio.code -> {
                val payload = plaintext.copyOfRange(1, plaintext.size)
                if (AudioRules.isValidChunk(payload)) SessionPacket.Audio(payload) else null
            }
            PacketKind.AudioAdpcm.code -> {
                val payload = plaintext.copyOfRange(1, plaintext.size)
                if (AudioAdpcmCodec.isValidEncodedChunk(payload)) SessionPacket.AudioAdpcm(payload) else null
            }
            PacketKind.MicrophoneAudio.code -> {
                val payload = plaintext.copyOfRange(1, plaintext.size)
                if (AudioRules.isValidChunk(payload)) SessionPacket.MicrophoneAudio(payload) else null
            }
            PacketKind.MicrophoneAudioAdpcm.code -> {
                val payload = plaintext.copyOfRange(1, plaintext.size)
                if (AudioAdpcmCodec.isValidEncodedChunk(payload)) SessionPacket.MicrophoneAudioAdpcm(payload) else null
            }
            else -> null
        }
    }

    private fun wrap(kind: PacketKind, payload: ByteArray): ByteArray {
        require(payload.size <= MAX_PLAINTEXT_BYTES - 1) { "Session packet is too large." }
        val output = ByteArray(1 + payload.size)
        output[0] = kind.code.toByte()
        payload.copyInto(output, 1)
        return output
    }
}
