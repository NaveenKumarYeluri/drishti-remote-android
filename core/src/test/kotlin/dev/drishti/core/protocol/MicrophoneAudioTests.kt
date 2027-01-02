package dev.drishti.core.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophoneAudioTests {
    private fun makeValidPcm(): ByteArray {
        val pcm = ByteArray(AudioRules.CHUNK_BYTES)
        var i = 0
        while (i < pcm.size) {
            val sample = ((i * 37) % 12000) - 6000
            pcm[i] = (sample and 0xFF).toByte()
            pcm[i + 1] = ((sample ushr 8) and 0xFF).toByte()
            i += 2
        }
        return pcm
    }

    @Test
    fun microphonePcmRoundTripsAndRejectsInvalid() {
        val pcm = makeValidPcm()
        val wire = SessionPacketCodec.encodeMicrophoneAudio(pcm)
        assertEquals(PacketKind.MicrophoneAudio.code, wire[0].toInt() and 0xFF)

        val decoded = SessionPacketCodec.decode(wire)
        assertTrue(decoded is SessionPacket.MicrophoneAudio)
        assertArrayEquals(pcm, (decoded as SessionPacket.MicrophoneAudio).pcm)

        assertNull(SessionPacketCodec.decode(byteArrayOf(PacketKind.MicrophoneAudio.code.toByte())))
        assertNull(SessionPacketCodec.decode(byteArrayOf(PacketKind.MicrophoneAudio.code.toByte(), 1, 2, 3)))
    }

    @Test
    fun microphoneAdpcmRoundTripsAndRejectsInvalid() {
        val pcm = makeValidPcm()
        val adpcm = AudioAdpcmCodec.encodeChunk(pcm)
        val wire = SessionPacketCodec.encodeMicrophoneAudioAdpcm(adpcm)
        assertEquals(PacketKind.MicrophoneAudioAdpcm.code, wire[0].toInt() and 0xFF)

        val decoded = SessionPacketCodec.decode(wire)
        assertTrue(decoded is SessionPacket.MicrophoneAudioAdpcm)
        assertArrayEquals(adpcm, (decoded as SessionPacket.MicrophoneAudioAdpcm).data)

        val decodedPcm = AudioAdpcmCodec.decodeChunk((decoded).data)
        assertNotNull(decodedPcm)
        assertEquals(pcm.size, decodedPcm!!.size)

        assertNull(SessionPacketCodec.decode(byteArrayOf(PacketKind.MicrophoneAudioAdpcm.code.toByte())))
        assertNull(SessionPacketCodec.decode(byteArrayOf(PacketKind.MicrophoneAudioAdpcm.code.toByte(), 0, 1, 2)))
    }

    @Test
    fun supportsMicrophoneSerializesAndOmitsWhenNull() {
        val msg = ControlMessage(
            type = ControlTypes.SESSION_INFO,
            supportsMicrophone = true,
            audioCodec = AudioAdpcmCodec.CODEC_ADPCM,
        )
        val json = ControlMessageCodec.serialize(msg)
        assertTrue(json.contains("\"supportsMicrophone\":true"))

        val parsed = ControlMessageCodec.deserialize(json)
        assertNotNull(parsed)
        assertEquals(true, parsed!!.supportsMicrophone)
        assertEquals(AudioAdpcmCodec.CODEC_ADPCM, parsed.audioCodec)

        val legacyJson = ControlMessageCodec.serialize(ControlMessage(type = ControlTypes.SESSION_INFO))
        assertFalse(legacyJson.contains("supportsMicrophone"))
        assertNull(ControlMessageCodec.deserialize(legacyJson)?.supportsMicrophone)
    }
}
