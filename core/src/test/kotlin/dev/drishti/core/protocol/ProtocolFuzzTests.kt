package dev.drishti.core.protocol

import dev.drishti.core.net.PairingLink
import dev.drishti.core.transport.ProxyRules
import dev.drishti.core.transport.RelaySession
import java.util.Random
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic seeded fuzzing/property checks for wire-facing protocol, signaling, and URI
 * parsers. Verifies no untrusted input triggers unhandled exceptions or violates bounds.
 */
class ProtocolFuzzTests {
    @Test
    fun sessionPacketCodecFuzzInputsNeverThrowAndEnforceBounds() {
        val rng = Random(0x5EED1001L)
        val kinds = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, (-1).toByte())

        for (i in 0 until 4000) {
            val len = when (i) {
                0 -> 0
                1 -> 1
                2 -> 2
                3 -> VideoFramePacket.HEADER_SIZE
                4 -> VideoFramePacket.HEADER_SIZE + 1
                5 -> FileChunkPacket.HEADER_SIZE + 1
                else -> rng.nextInt(512)
            }
            val buf = ByteArray(len)
            rng.nextBytes(buf)
            if (buf.isNotEmpty()) {
                buf[0] = kinds[rng.nextInt(kinds.size)]
            }

            SessionPacketCodec.decode(buf)

            val frame = VideoFramePacket.tryDecode(buf)
            if (frame != null) {
                assertTrue(frame.width in 1..VideoFramePacket.MAX_DIMENSION)
                assertTrue(frame.height in 1..VideoFramePacket.MAX_DIMENSION)
                assertEquals(VideoFramePacket.FORMAT_JPEG, frame.format)
            }

            val chunk = FileChunkPacket.tryDecode(buf)
            if (chunk != null) {
                assertTrue(chunk.transferId != UUID(0L, 0L))
                assertTrue(chunk.offset >= 0L)
                assertTrue(chunk.data.size in 1..FileTransferRules.CHUNK_SIZE)
            }

            val pcm = AudioAdpcmCodec.decodeChunk(buf)
            if (pcm != null) {
                assertTrue(AudioRules.isValidChunk(pcm))
            }
        }
    }

    @Test
    fun udpReflectionAndSignalingAndControlJsonFuzzInputsNeverThrow() {
        val rng = Random(0x5EED2002L)
        val expectedNonce = ByteArray(UdpReflection.NONCE_SIZE)
        rng.nextBytes(expectedNonce)
        val magics = arrayOf(
            "DRR1".toByteArray(Charsets.US_ASCII),
            "DRA1".toByteArray(Charsets.US_ASCII),
            "DRA6".toByteArray(Charsets.US_ASCII),
            "XXXX".toByteArray(Charsets.US_ASCII),
        )

        for (i in 0 until 3000) {
            val buf = ByteArray(rng.nextInt(64))
            rng.nextBytes(buf)
            if (buf.size >= 4 && i % 2 == 0) {
                val magic = magics[rng.nextInt(magics.size)]
                magic.copyInto(buf, 0)
            }
            val parsedReq = UdpReflection.tryParseRequest(buf)
            if (parsedReq != null) {
                assertEquals(UdpReflection.NONCE_SIZE, parsedReq.size)
            }
            val parsedResp = UdpReflection.tryParseResponse(buf, expectedNonce)
            if (parsedResp != null) {
                assertTrue(parsedResp.port in 1..65535)
            }
        }

        val fragments = arrayOf(
            "{", "}", "[", "]", "\"", "\\", ":", ",", "null", "true", "false",
            "0", "-1", "99999999999999999999", "\"t\"", "\"type\"", "\"chat\"",
            "\"viewOnly\"", "\"x\"", "\"y\"", "\"width\"", "\"height\"", "\"data\"",
            "\\u0000", "\\u202E", "\\uD800", "\u0000", "\n", "\r", "\t", "A", " ",
        )
        for (i in 0 until 2000) {
            val sb = StringBuilder(64)
            val count = rng.nextInt(18)
            for (j in 0 until count) {
                sb.append(fragments[rng.nextInt(fragments.size)])
            }
            val text = sb.toString()
            ControlMessageCodec.deserialize(text)
            SignalMessageCodec.deserialize(text)
            ChatRules.normalize(text)
        }
    }

    @Test
    fun pairingAndRelayAndProxyFuzzInputsNeverThrow() {
        val rng = Random(0x5EED3003L)
        val tokens = arrayOf(
            "drishti-pair://v1?", "drishti-pair://v2?", "http://", "https://", "ws://", "wss://",
            "tcp://", "id=", "name=", "relay=", "direct=", "code=", "password=", "pass=", "secret=",
            "123456789", "ABCD2345", "192.168.1.1:47821", "[::1]:47821", "[fe80::1]:80",
            "&", "=", "%20", "%ZZ", "%00", ":", "/", "?", "@", "#", " ", "\u202E", "\r\n",
            "a".repeat(64),
        )
        for (i in 0 until 3000) {
            val sb = StringBuilder(80)
            val count = rng.nextInt(12)
            for (j in 0 until count) {
                sb.append(tokens[rng.nextInt(tokens.size)])
            }
            val input = sb.toString()
            val info = PairingLink.tryParse(input)
            if (info != null) {
                assertTrue(input.trim().length <= PairingLink.MAX_URI_LENGTH)
                assertTrue(info.deviceId != null || info.directAddress != null)
            }
            try {
                RelaySession.buildControlUrl(input)
            } catch (_: IllegalArgumentException) {
                // Expected for malformed relay URLs.
            }
            ProxyRules.normalizeProxyUrl(input)
        }
    }

    @Test
    fun adpcmMutationAndVideoFrameFormatValidation() {
        val rng = Random(0x5EED4004L)
        val validAudio = ByteArray(AudioRules.CHUNK_BYTES)
        var offset = 0
        while (offset < validAudio.size) {
            val sample = rng.nextInt(32000) - 16000
            validAudio[offset] = (sample and 0xFF).toByte()
            validAudio[offset + 1] = ((sample ushr 8) and 0xFF).toByte()
            offset += 2
        }
        val encoded = AudioAdpcmCodec.encodeChunk(validAudio)
        val decoded = AudioAdpcmCodec.decodeChunk(encoded)
        assertNotNull(decoded)
        assertEquals(validAudio.size, decoded!!.size)

        for (i in 0 until 1000) {
            val mutated = encoded.clone()
            val flips = 1 + rng.nextInt(4)
            for (f in 0 until flips) {
                val idx = rng.nextInt(mutated.size)
                mutated[idx] = (mutated[idx].toInt() xor (1 shl rng.nextInt(8))).toByte()
            }
            val mutatedPcm = AudioAdpcmCodec.decodeChunk(mutated)
            if (mutatedPcm != null) {
                assertTrue(AudioRules.isValidChunk(mutatedPcm))
            }
        }

        val validFrame = VideoFramePacket(
            width = 640,
            height = 360,
            data = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()),
        ).encode()
        val badFormat = validFrame.clone()
        badFormat[16] = 1
        assertNull(VideoFramePacket.tryDecode(badFormat))

        for (len in 0 until validFrame.size) {
            val prefix = validFrame.copyOfRange(0, len)
            if (len < VideoFramePacket.HEADER_SIZE) {
                assertNull(VideoFramePacket.tryDecode(prefix))
            }
        }

        // Relay framing rejects short frames.
        assertNull(RelayFraming.tryUnwrap(ByteArray(0)))
        assertNull(RelayFraming.tryUnwrap(ByteArray(15)))
        assertFalse(RelayFraming.wrap(UUID.randomUUID(), byteArrayOf(1, 2, 3)).size < RelayFraming.SESSION_ID_LENGTH)
    }
}
