package dev.drishti.core.session

import dev.drishti.core.protocol.AudioRules
import dev.drishti.core.protocol.ChatRules
import dev.drishti.core.protocol.ClipboardRules
import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.DisplayInfo
import dev.drishti.core.protocol.FileChunkPacket
import dev.drishti.core.protocol.FileSessionEvent
import dev.drishti.core.protocol.VideoFramePacket
import dev.drishti.core.transport.TransportKind
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class ControllerSessionTests {
    private fun transports(): Pair<MemoryTransport, MemoryTransport> {
        val controller = MemoryTransport()
        val host = MemoryTransport()
        controller.link(host)
        return controller to host
    }

    private fun sessionInfo(
        viewOnly: Boolean = false,
        supportsClipboard: Boolean = true,
        supportsFileTransfer: Boolean = true,
        supportsAudio: Boolean = false,
        displays: List<DisplayInfo> = listOf(
            DisplayInfo(index = 0, name = "DISPLAY1", x = 0, y = 0, width = 1920, height = 1080, primary = true),
        ),
    ) = ControlMessage(
        type = ControlTypes.SESSION_INFO,
        hostName = "Office PC",
        platform = "windows",
        version = "0.1.0",
        protocolVersion = 1,
        displays = displays,
        viewOnly = viewOnly,
        supportsClipboard = supportsClipboard,
        supportsFileTransfer = supportsFileTransfer,
        supportsAudio = supportsAudio,
    )

    @Test
    fun connectAnnouncesHelloAndResolvesSessionInfo() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHost(
            backgroundScope,
            sessionInfo(
                displays = listOf(
                    DisplayInfo(index = 5, name = "SECOND", x = 1920, y = 0, width = 1280, height = 720),
                    DisplayInfo(index = 2, name = "PRIMARY", x = 0, y = 0, width = 1920, height = 1080, primary = true),
                ),
            ),
        )

        val result = ControllerSession.connect(
            transport = controllerTransport,
            secret = "ABCD2345",
            authMode = ControlTypes.AUTH_CODE,
            controllerName = "Pixel",
            platform = "android",
            appVersion = "9.9.9",
            scope = backgroundScope,
        )

        assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
        val session = assertNotNull(result.session)
        assertEquals("Pixel", host.hello?.name)
        assertEquals("android", host.hello?.platform)
        assertEquals("9.9.9", host.hello?.version)
        assertEquals("Office PC", session.info.hostName)
        assertEquals("windows", session.info.platform)
        assertFalse(session.info.viewOnly)
        assertTrue(session.info.supportsClipboard)
        assertTrue(session.info.supportsFileTransfer)
        assertFalse(session.info.supportsAudio)
        assertEquals(listOf("PRIMARY", "SECOND"), session.info.displays.map { it.name })
        assertEquals(listOf(0, 1), session.info.displays.map { it.index })
        assertEquals(ControllerConnectionState.Connected, session.state.value)
        assertEquals(TransportKind.DirectTcp, session.transportKind)

        session.disconnect()
    }

    @Test
    fun viewOnlySessionDisablesInputCapabilities() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHost(backgroundScope, sessionInfo())

        val result = ControllerSession.connect(
            controllerTransport,
            "ABCD2345",
            ControlTypes.AUTH_CODE,
            viewOnly = true,
            scope = backgroundScope,
        )

        val session = assertNotNull(result.session)
        assertTrue(session.info.viewOnly)
        assertFalse(session.info.supportsClipboard)
        assertFalse(session.info.supportsFileTransfer)

        session.disconnect()
    }

    @Test
    fun hostErrorDuringSessionSetupIsReported() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHostWithError(
            backgroundScope,
            ControlMessage(
                type = ControlTypes.ERROR,
                reason = "connections_disabled",
                message = "Host is busy.",
            ),
        )

        val result = ControllerSession.connect(controllerTransport, "ABCD2345", ControlTypes.AUTH_CODE, scope = backgroundScope)

        assertFalse(result.success)
        assertNull(result.session)
        assertEquals("connections_disabled", result.errorCode)
        assertEquals("Host is busy.", result.errorMessage)
    }

    @Test
    fun missingSessionInfoTimesOut() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHostWithoutInfo(backgroundScope)

        val result = ControllerSession.connect(
            controllerTransport,
            "ABCD2345",
            ControlTypes.AUTH_CODE,
            sessionInfoTimeoutMs = 50L,
            scope = backgroundScope,
        )

        assertFalse(result.success)
        assertEquals(HandshakeErrors.TIMEOUT, result.errorCode)
        assertEquals("Connected, but the remote device did not describe its session in time.", result.errorMessage)
    }

    @Test
    fun failedHandshakeClosesTransport() = runTest {
        val (controllerTransport, hostTransport) = transports()
        FakeHost(hostTransport, code = "ABCD2345").start(backgroundScope)

        val result = ControllerSession.connect(controllerTransport, "WXYZ6789", ControlTypes.AUTH_CODE, scope = backgroundScope)

        assertFalse(result.success)
        assertEquals(HandshakeErrors.AUTH_FAILED, result.errorCode)
        assertTrue(controllerTransport.closed)
    }

    @Test
    fun sessionTrafficIsDeliveredOnFlows() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHost(backgroundScope, sessionInfo())

        val result = ControllerSession.connect(controllerTransport, "ABCD2345", ControlTypes.AUTH_CODE, scope = backgroundScope)
        val session = assertNotNull(result.session)

        val controls = mutableListOf<ControlMessage>()
        val clips = mutableListOf<String>()
        val chunks = mutableListOf<FileChunkPacket>()
        backgroundScope.launch { session.controlMessages.collect { controls += it } }
        backgroundScope.launch { session.clipboard.collect { clips += it } }
        backgroundScope.launch { session.fileChunks.collect { chunks += it } }
        runCurrent()

        host.sendControl(ControlMessage(type = ControlTypes.NOTICE, message = "Hello from host"))
        host.sendClipboard("copied text")
        val transferId = UUID.randomUUID()
        host.sendFileChunk(FileChunkPacket(transferId, 0, byteArrayOf(1, 2, 3)))
        host.sendVideo(VideoFramePacket(width = 2, height = 2, data = byteArrayOf(9, 8, 7)))
        runCurrent()

        assertEquals(1, controls.size)
        assertEquals(ControlTypes.NOTICE, controls.single().type)
        assertEquals("Hello from host", controls.single().message)
        assertEquals(listOf("copied text"), clips)
        assertEquals(1, chunks.size)
        assertEquals(transferId, chunks.single().transferId)
        val frame = session.videoFrames.first()
        assertEquals(2, frame.width)
        assertEquals(3, frame.data.size)

        session.disconnect()
    }

    @Test
    fun fileEventsDeliverControlsAndChunksInArrivalOrder() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHost(backgroundScope, sessionInfo())

        val result = ControllerSession.connect(controllerTransport, "ABCD2345", ControlTypes.AUTH_CODE, scope = backgroundScope)
        val session = assertNotNull(result.session)
        val events = mutableListOf<FileSessionEvent>()
        backgroundScope.launch { session.fileEvents.collect { events += it } }
        runCurrent()

        val transferId = UUID.randomUUID()
        host.sendControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_START,
                transferId = transferId.toString(),
                fileName = "a.txt",
                fileSize = 3L,
            ),
        )
        host.sendFileChunk(FileChunkPacket(transferId, 0, byteArrayOf(1, 2)))
        host.sendFileChunk(FileChunkPacket(transferId, 2, byteArrayOf(3)))
        host.sendControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_COMPLETE,
                transferId = transferId.toString(),
                fileSize = 3L,
            ),
        )
        runCurrent()

        assertEquals(4, events.size)
        val first = events[0] as FileSessionEvent.Control
        assertEquals(ControlTypes.HOST_FILE_START, first.message.type)
        val chunk1 = events[1] as FileSessionEvent.Chunk
        assertEquals(0L, chunk1.chunk.offset)
        assertEquals(2, chunk1.chunk.data.size)
        val chunk2 = events[2] as FileSessionEvent.Chunk
        assertEquals(2L, chunk2.chunk.offset)
        assertEquals(1, chunk2.chunk.data.size)
        val last = events[3] as FileSessionEvent.Control
        assertEquals(ControlTypes.HOST_FILE_COMPLETE, last.message.type)

        session.disconnect()
    }

    @Test
    fun chatMessagesAreValidatedAndRoundTripIncludingViewOnly() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345", negotiateViewOnly = true)
        host.startSessionHost(backgroundScope, sessionInfo(viewOnly = true, supportsClipboard = false, supportsFileTransfer = false))

        val result = ControllerSession.connect(
            transport = controllerTransport,
            secret = "ABCD2345",
            authMode = ControlTypes.AUTH_CODE,
            viewOnly = true,
            scope = backgroundScope,
        )
        val session = assertNotNull(result.session)
        assertTrue(session.info.viewOnly)
        val chat = mutableListOf<String>()
        backgroundScope.launch { session.chatMessages.collect { chat += it.text } }
        runCurrent()

        assertFalse(session.sendChat("   \r\n\t ").success)
        val sent = session.sendChat("  Hello\r\nworld\rnext\u0007\tline  ")
        assertTrue(sent.success)
        runCurrent()
        val received = host.receivedControls.receive()
        assertEquals(ControlTypes.CHAT, received.type)
        assertEquals("Hello\nworld\nnext\tline", received.chatText)

        host.sendControl(
            ControlMessage(type = ControlTypes.CHAT, chatText = "  From PC \u0001 "),
        )
        host.sendControl(ControlMessage(type = ControlTypes.CHAT, chatText = "   "))
        host.sendControl(
            ControlMessage(type = ControlTypes.CHAT, chatText = "a".repeat(ChatRules.MAX_MESSAGE_CHARS + 1)),
        )
        runCurrent()
        assertEquals(listOf("From PC"), chat)
        session.disconnect()
    }

    @Test
    fun clipboardImagesAreDeliveredAndValidated() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHost(backgroundScope, sessionInfo())

        val result = ControllerSession.connect(
            transport = controllerTransport,
            secret = "ABCD2345",
            authMode = ControlTypes.AUTH_CODE,
            scope = backgroundScope,
        )
        val session = assertNotNull(result.session)
        val images = mutableListOf<ByteArray>()
        backgroundScope.launch { session.clipboardImages.collect { images += it } }
        runCurrent()

        val png = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3,
        )
        assertTrue(ClipboardRules.isValidImage(png))
        host.sendClipboardImage(png)
        runCurrent()
        assertEquals(1, images.size)
        assertContentEquals(png, images[0])

        var rejected = false
        try {
            session.sendClipboardImage(byteArrayOf(1, 2, 3))
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
        session.disconnect()
    }

    @Test
    fun audioChunksAreDeliveredWhenHostSupportsAudioIncludingViewOnly() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345", negotiateViewOnly = true)
        host.startSessionHost(
            backgroundScope,
            sessionInfo(
                viewOnly = true,
                supportsClipboard = false,
                supportsFileTransfer = false,
                supportsAudio = true,
            ),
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
        assertTrue(session.info.supportsAudio)
        val audio = mutableListOf<ByteArray>()
        backgroundScope.launch { session.audioChunks.collect { audio += it } }
        runCurrent()

        val first = ByteArray(AudioRules.CHUNK_BYTES) { 0x11 }
        val second = ByteArray(AudioRules.FRAME_BYTES) { 0x22 }
        host.sendAudio(first)
        host.sendAudio(second)
        runCurrent()
        assertEquals(2, audio.size)
        assertContentEquals(first, audio[0])
        assertContentEquals(second, audio[1])
        session.disconnect()
    }

    @Test
    fun audioChunksAreIgnoredWhenHostDoesNotAdvertiseSupport() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHost(backgroundScope, sessionInfo(supportsAudio = false))

        val result = ControllerSession.connect(
            transport = controllerTransport,
            secret = "ABCD2345",
            authMode = ControlTypes.AUTH_CODE,
            scope = backgroundScope,
        )
        val session = assertNotNull(result.session)
        assertFalse(session.info.supportsAudio)
        val audio = mutableListOf<ByteArray>()
        backgroundScope.launch { session.audioChunks.collect { audio += it } }
        runCurrent()

        host.sendAudio(ByteArray(AudioRules.CHUNK_BYTES) { 0x33 })
        runCurrent()
        assertTrue(audio.isEmpty())
        session.disconnect()
    }

    @Test
    fun pingLoopMeasuresLatency() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHost(backgroundScope, sessionInfo())

        val result = ControllerSession.connect(
            controllerTransport,
            "ABCD2345",
            ControlTypes.AUTH_CODE,
            pingIntervalMs = 100L,
            scope = backgroundScope,
        )
        val session = assertNotNull(result.session)
        runCurrent()
        assertNull(session.latencyMs.value)

        advanceTimeBy(150L)
        runCurrent()

        assertTrue(host.pingCount >= 1)
        assertNotNull(session.latencyMs.value)

        session.disconnect()
    }

    @Test
    fun hostDisconnectClosesSessionWithReason() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHost(backgroundScope, sessionInfo())

        val result = ControllerSession.connect(controllerTransport, "ABCD2345", ControlTypes.AUTH_CODE, scope = backgroundScope)
        val session = assertNotNull(result.session)
        runCurrent()

        host.sendControl(ControlMessage(type = ControlTypes.DISCONNECT, reason = "host_shutdown"))
        runCurrent()

        assertEquals(ControllerConnectionState.Closed("host_shutdown"), session.state.value)
        assertTrue(session.isClosed)
        assertTrue(controllerTransport.closed)
    }

    @Test
    fun disconnectSendsControlAndClosesTransport() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHost(backgroundScope, sessionInfo())

        val result = ControllerSession.connect(controllerTransport, "ABCD2345", ControlTypes.AUTH_CODE, scope = backgroundScope)
        val session = assertNotNull(result.session)
        runCurrent()

        session.disconnect()
        runCurrent()

        assertEquals(ControllerConnectionState.Closed(ControllerCloseReasons.DISCONNECTED), session.state.value)
        assertEquals("disconnect", host.disconnectReason)
        assertTrue(controllerTransport.closed)
        assertTrue(session.isClosed)
    }

    @Test
    fun streamAndDisplayHelpersSendControlMessages() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHost(backgroundScope, sessionInfo())

        val result = ControllerSession.connect(controllerTransport, "ABCD2345", ControlTypes.AUTH_CODE, scope = backgroundScope)
        val session = assertNotNull(result.session)
        runCurrent()

        session.setStream(quality = 80, maxFps = 30, scale = 0.5, paused = false)
        session.selectDisplay(2)
        runCurrent()

        val stream = host.receivedControls.receive()
        assertEquals(ControlTypes.SET_STREAM, stream.type)
        assertEquals(80, stream.quality)
        assertEquals(30, stream.maxFps)
        assertEquals(0.5, stream.scale)
        assertEquals(false, stream.paused)
        val display = host.receivedControls.receive()
        assertEquals(ControlTypes.SELECT_DISPLAY, display.type)
        assertEquals(2, display.display)

        session.disconnect()
    }

    @Test
    fun connectReportsStagesInOrder() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD2345")
        host.startSessionHost(backgroundScope, sessionInfo())

        val stages = mutableListOf<ControllerConnectStage>()
        val result = ControllerSession.connect(
            controllerTransport,
            "ABCD2345",
            ControlTypes.AUTH_CODE,
            scope = backgroundScope,
            onStage = { stages += it },
        )
        val session = assertNotNull(result.session)

        assertEquals(
            listOf(
                ControllerConnectStage.Authenticating,
                ControllerConnectStage.WaitingForApproval,
                ControllerConnectStage.NegotiatingSession,
            ),
            stages,
        )
        session.disconnect()
    }
}
