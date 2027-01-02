package dev.drishti.core.session

import dev.drishti.core.protocol.AudioAdpcmCodec
import dev.drishti.core.protocol.AudioRules
import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.DisplayInfo
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ControllerMicrophoneTests {
    private fun transports(): Pair<MemoryTransport, MemoryTransport> {
        val a = MemoryTransport()
        val b = MemoryTransport()
        a.link(b)
        return a to b
    }

    private fun micSessionInfo(
        viewOnly: Boolean = false,
        supportsMicrophone: Boolean = true,
        supportsAudio: Boolean = false,
        audioCodec: String? = null,
    ) = ControlMessage(
        type = ControlTypes.SESSION_INFO,
        hostName = "Host PC",
        viewOnly = viewOnly,
        supportsClipboard = !viewOnly,
        supportsFileTransfer = !viewOnly,
        supportsAudio = supportsAudio,
        supportsMicrophone = supportsMicrophone,
        audioCodec = audioCodec,
        displays = listOf(DisplayInfo(0, "Primary", 1920, 1080, 0, 0, true)),
    )

    private fun makePcmChunk(seed: Int): ByteArray {
        val pcm = ByteArray(AudioRules.CHUNK_BYTES)
        var i = 0
        while (i < pcm.size) {
            val sample = ((i * 29 + seed * 97) % 10000) - 5000
            pcm[i] = (sample and 0xFF).toByte()
            pcm[i + 1] = ((sample shr 8) and 0xFF).toByte()
            i += 2
        }
        return pcm
    }

    @Test
    fun microphonePcmChunksAreDeliveredIncludingViewOnly() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345", negotiateViewOnly = true)
        host.startSessionHost(
            backgroundScope,
            micSessionInfo(viewOnly = true, supportsMicrophone = true, supportsAudio = false),
        )

        val result = ControllerSession.connect(
            transport = controllerTransport,
            secret = "ABCD2345",
            authMode = ControlTypes.AUTH_CODE,
            viewOnly = true,
            scope = backgroundScope,
        )
        val session = assertNotNull(result.session)
        assertTrue(session.info.viewOnly)
        assertTrue(session.info.supportsMicrophone)
        assertFalse(session.info.supportsAudio)

        val mic = mutableListOf<ByteArray>()
        val sysAudio = mutableListOf<ByteArray>()
        backgroundScope.launch { session.microphoneChunks.collect { mic += it } }
        backgroundScope.launch { session.audioChunks.collect { sysAudio += it } }
        runCurrent()

        val first = makePcmChunk(1)
        val second = ByteArray(AudioRules.FRAME_BYTES) { 0x22 }
        host.sendMicrophoneAudio(first)
        host.sendMicrophoneAudio(second)
        runCurrent()

        assertEquals(2, mic.size)
        assertContentEquals(first, mic[0])
        assertContentEquals(second, mic[1])
        assertTrue(sysAudio.isEmpty())
        session.disconnect()
    }

    @Test
    fun microphoneAdpcmChunksAreDecodedWhenNegotiated() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHost(
            backgroundScope,
            micSessionInfo(
                supportsMicrophone = true,
                supportsAudio = false,
                audioCodec = AudioAdpcmCodec.CODEC_ADPCM,
            ),
        )

        val result = ControllerSession.connect(
            transport = controllerTransport,
            secret = "ABCD2345",
            authMode = ControlTypes.AUTH_CODE,
            scope = backgroundScope,
        )
        val session = assertNotNull(result.session)
        assertTrue(session.info.supportsMicrophone)
        assertTrue(session.info.supportsAdpcmAudio)

        val mic = mutableListOf<ByteArray>()
        backgroundScope.launch { session.microphoneChunks.collect { mic += it } }
        runCurrent()

        val source = makePcmChunk(7)
        val encoded = AudioAdpcmCodec.encodeChunk(source)
        val expected = assertNotNull(AudioAdpcmCodec.decodeChunk(encoded))
        host.sendMicrophoneAudioAdpcm(encoded)
        runCurrent()

        assertEquals(1, mic.size)
        assertContentEquals(expected, mic[0])
        session.disconnect()
    }

    @Test
    fun microphoneChunksAreIgnoredWhenHostDoesNotAdvertiseSupport() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHost(
            backgroundScope,
            micSessionInfo(supportsMicrophone = false, audioCodec = AudioAdpcmCodec.CODEC_ADPCM),
        )

        val result = ControllerSession.connect(
            transport = controllerTransport,
            secret = "ABCD2345",
            authMode = ControlTypes.AUTH_CODE,
            scope = backgroundScope,
        )
        val session = assertNotNull(result.session)
        assertFalse(session.info.supportsMicrophone)

        val mic = mutableListOf<ByteArray>()
        backgroundScope.launch { session.microphoneChunks.collect { mic += it } }
        runCurrent()

        val pcm = makePcmChunk(3)
        host.sendMicrophoneAudio(pcm)
        host.sendMicrophoneAudioAdpcm(AudioAdpcmCodec.encodeChunk(pcm))
        runCurrent()

        assertTrue(mic.isEmpty())
        session.disconnect()
    }
}
