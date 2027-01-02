package dev.drishti.core.session

import dev.drishti.core.protocol.AudioAdpcmCodec
import dev.drishti.core.protocol.AudioRules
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
class ControllerToHostMicrophoneTests {
    private fun transports(): Pair<MemoryTransport, MemoryTransport> {
        val a = MemoryTransport()
        val b = MemoryTransport()
        a.link(b)
        return a to b
    }

    private fun makePcmChunk(seed: Int): ByteArray {
        val pcm = ByteArray(AudioRules.CHUNK_BYTES)
        var i = 0
        while (i < pcm.size) {
            val sample = ((i * 19 + seed * 73) % 10000) - 5000
            pcm[i] = (sample and 0xFF).toByte()
            pcm[i + 1] = ((sample shr 8) and 0xFF).toByte()
            i += 2
        }
        return pcm
    }

    @Test
    fun controllerSendsAdpcmMicWhenHostAccepts() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val received = mutableListOf<ByteArray>()
        val hostJob = backgroundScope.launch {
            val handshake = HostHandshake.accept(
                transport = hostTransport,
                oneTimeCode = "ABCD2345",
                approve = { true },
            )
            assertTrue(handshake.success)
            val secure = assertNotNull(handshake.session)
            val hostSession = HostSession(
                secure = secure,
                controllerName = handshake.controllerName,
                viewOnly = handshake.viewOnly,
                hostName = "Test Host",
                displays = listOf(DisplayInfo(0, "Primary", 1280, 720, 0, 0, true)),
                audioAdpcmSupported = handshake.supportsAdpcmAudio,
                controllerMicrophoneSupported = true,
                onControllerMicrophone = { pcm -> received += pcm },
            )
            hostSession.run()
        }

        val result = ControllerSession.connect(
            transport = controllerTransport,
            secret = "ABCD2345",
            authMode = ControlTypes.AUTH_CODE,
            scope = backgroundScope,
        )
        val session = assertNotNull(result.session)
        assertTrue(session.info.supportsControllerMicrophone)
        assertTrue(session.info.supportsAdpcmAudio)

        val pcm = makePcmChunk(5)
        val expected = assertNotNull(AudioAdpcmCodec.decodeChunk(AudioAdpcmCodec.encodeChunk(pcm)))
        session.sendMicrophoneAudio(pcm)
        runCurrent()

        assertEquals(1, received.size)
        assertContentEquals(expected, received[0])
        session.disconnect()
        runCurrent()
        hostJob.cancel()
    }

    @Test
    fun hostBlocksControllerMicInViewOnly() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val received = mutableListOf<ByteArray>()
        val hostJob = backgroundScope.launch {
            val handshake = HostHandshake.accept(
                transport = hostTransport,
                oneTimeCode = "ABCD2345",
                approve = { true },
            )
            assertTrue(handshake.success)
            val secure = assertNotNull(handshake.session)
            val hostSession = HostSession(
                secure = secure,
                controllerName = handshake.controllerName,
                viewOnly = true,
                hostName = "Test Host",
                displays = listOf(DisplayInfo(0, "Primary", 1280, 720, 0, 0, true)),
                audioAdpcmSupported = handshake.supportsAdpcmAudio,
                controllerMicrophoneSupported = true,
                onControllerMicrophone = { pcm -> received += pcm },
            )
            hostSession.run()
        }

        val result = ControllerSession.connect(
            transport = controllerTransport,
            secret = "ABCD2345",
            authMode = ControlTypes.AUTH_CODE,
            viewOnly = true,
            scope = backgroundScope,
        )
        val session = assertNotNull(result.session)
        assertTrue(session.info.viewOnly)
        assertFalse(session.info.supportsControllerMicrophone)

        session.sendMicrophoneAudio(makePcmChunk(9))
        runCurrent()
        assertTrue(received.isEmpty())
        session.disconnect()
        runCurrent()
        hostJob.cancel()
    }

    @Test
    fun hostIgnoresControllerMicWhenNotOptedIn() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val received = mutableListOf<ByteArray>()
        val hostJob = backgroundScope.launch {
            val handshake = HostHandshake.accept(
                transport = hostTransport,
                oneTimeCode = "ABCD2345",
                approve = { true },
            )
            assertTrue(handshake.success)
            val secure = assertNotNull(handshake.session)
            val hostSession = HostSession(
                secure = secure,
                controllerName = handshake.controllerName,
                viewOnly = false,
                hostName = "Test Host",
                displays = listOf(DisplayInfo(0, "Primary", 1280, 720, 0, 0, true)),
                audioAdpcmSupported = handshake.supportsAdpcmAudio,
                controllerMicrophoneSupported = false,
                onControllerMicrophone = { pcm -> received += pcm },
            )
            hostSession.run()
        }

        val result = ControllerSession.connect(
            transport = controllerTransport,
            secret = "ABCD2345",
            authMode = ControlTypes.AUTH_CODE,
            scope = backgroundScope,
        )
        val session = assertNotNull(result.session)
        assertFalse(session.info.supportsControllerMicrophone)

        session.sendMicrophoneAudio(makePcmChunk(11))
        runCurrent()
        assertTrue(received.isEmpty())
        session.disconnect()
        runCurrent()
        hostJob.cancel()
    }
}
