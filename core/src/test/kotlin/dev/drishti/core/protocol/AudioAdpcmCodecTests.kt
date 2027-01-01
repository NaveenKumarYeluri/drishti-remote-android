package dev.drishti.core.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioAdpcmCodecTests {
    private fun hex(value: String): ByteArray =
        value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun knownVectorEncodesAndDecodesIdentically() {
        val pcm = hex("000018fce8030cfed0070000b80bf401d007e803e803dc050000d00718fcc409")
        val expectedAdpcm = hex("080000000000000018fc00007777e70e77777707")
        val expectedDecoded = hex("000018fc0b0023fc290041fc680080fcf00008fd15022dfef2ffa40027fcf105")

        val encoded = AudioAdpcmCodec.encodeChunk(pcm)
        assertContentEquals(expectedAdpcm, encoded)
        assertTrue(AudioAdpcmCodec.isValidEncodedChunk(encoded))
        assertContentEquals(expectedDecoded, AudioAdpcmCodec.decodeChunk(encoded))
    }

    @Test
    fun compressesStereoChunkAndRoundTripsWithinError() {
        val frames = AudioRules.CHUNK_BYTES / AudioRules.FRAME_BYTES
        val pcm = ByteArray(AudioRules.CHUNK_BYTES)
        val buffer = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until frames) {
            buffer.putShort((12000 * sin(2 * Math.PI * frame / 50)).roundToInt().toShort())
            buffer.putShort((9000 * cos(2 * Math.PI * frame / 80)).roundToInt().toShort())
        }

        val encoded = AudioAdpcmCodec.encodeChunk(pcm)
        assertEquals(972, encoded.size)
        assertTrue(pcm.size.toDouble() / encoded.size in 3.9..4.1)
        assertTrue(AudioAdpcmCodec.isValidEncodedChunk(encoded))

        val decoded = AudioAdpcmCodec.decodeChunk(encoded)
        assertEquals(pcm.size, decoded?.size)
        val source = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        val result = ByteBuffer.wrap(decoded).order(ByteOrder.LITTLE_ENDIAN)
        var totalError = 0L
        val samples = pcm.size / 2
        repeat(samples) {
            totalError += abs(source.short.toInt() - result.short.toInt())
        }
        assertTrue(totalError.toDouble() / samples < 500)
    }

    @Test
    fun packetCodecAndControlMessageRoundTrip() {
        val pcm = ByteArray(AudioRules.CHUNK_BYTES) { index -> ((index * 37) % 8000 - 4000).toByte() }
        val adpcm = AudioAdpcmCodec.encodeChunk(pcm)
        val packet = SessionPacketCodec.encodeAudioAdpcm(adpcm)
        assertEquals(PacketKind.AudioAdpcm.code.toByte(), packet[0])
        val decoded = SessionPacketCodec.decode(packet) as SessionPacket.AudioAdpcm
        assertContentEquals(adpcm, decoded.data)

        assertFailsWith<IllegalArgumentException> { AudioAdpcmCodec.encodeChunk(ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> { AudioAdpcmCodec.encodeChunk(ByteArray(3)) }
        assertFailsWith<IllegalArgumentException> {
            AudioAdpcmCodec.encodeChunk(ByteArray(AudioRules.MAX_CHUNK_BYTES + 4))
        }
        assertFailsWith<IllegalArgumentException> { SessionPacketCodec.encodeAudioAdpcm(byteArrayOf(1, 2, 3)) }
        assertNull(AudioAdpcmCodec.decodeChunk(ByteArray(0)))
        assertNull(AudioAdpcmCodec.decodeChunk(ByteArray(12)))
        assertNull(SessionPacketCodec.decode(byteArrayOf(PacketKind.AudioAdpcm.code.toByte(), 1, 2, 3)))

        val badStep = adpcm.copyOf()
        badStep[6] = 99
        assertNull(AudioAdpcmCodec.decodeChunk(badStep))
        assertNull(SessionPacketCodec.decode(byteArrayOf(PacketKind.AudioAdpcm.code.toByte()) + badStep))

        val json = ControlMessageCodec.serialize(
            ControlMessage(
                type = ControlTypes.SESSION_INFO,
                hostName = "Studio PC",
                supportsAudio = true,
                audioCodec = AudioAdpcmCodec.CODEC_ADPCM,
            ),
        )
        assertTrue(json.contains("\"supportsAudio\":true"))
        assertTrue(json.contains("\"audioCodec\":\"adpcm\""))
        val message = ControlMessageCodec.deserialize(json)
        assertEquals(AudioAdpcmCodec.CODEC_ADPCM, message?.audioCodec)
        val legacy = ControlMessageCodec.deserialize("{\"type\":\"session_info\",\"hostName\":\"Old PC\"}")
        assertNull(legacy?.audioCodec)
        assertFalse((legacy?.supportsAudio) ?: false)
    }
}
