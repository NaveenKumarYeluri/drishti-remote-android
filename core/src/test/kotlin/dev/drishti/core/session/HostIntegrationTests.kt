package dev.drishti.core.session

import dev.drishti.core.crypto.Srp
import dev.drishti.core.crypto.SrpVerifier
import dev.drishti.core.protocol.AudioAdpcmCodec
import dev.drishti.core.protocol.AudioRules
import dev.drishti.core.protocol.ClipboardRules
import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.DisplayInfo
import dev.drishti.core.protocol.FileTransferRules
import dev.drishti.core.protocol.VideoFramePacket
import dev.drishti.core.transfer.FileTransferEngine
import dev.drishti.core.transfer.FileTransferEvent
import dev.drishti.core.transfer.FileTransferOutcome
import dev.drishti.core.transfer.FileTransferProgress
import dev.drishti.core.transfer.LocalFileReceiveTargets
import dev.drishti.core.transfer.LocalFileSource
import dev.drishti.core.transport.HostTcpServer
import dev.drishti.core.transport.TcpTransport
import dev.drishti.core.transport.Transport
import dev.drishti.core.transport.TransportKind
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class HostIntegrationTests {
    private val code = "ABCD2345"
    private val displays = listOf(
        DisplayInfo(index = 0, name = "Android screen", x = 0, y = 0, width = 1080, height = 2400, primary = true),
    )

    private class RecordingInput : HostInputSink {
        val events = CopyOnWriteArrayList<String>()
        override fun onMouseMove(nx: Double, ny: Double) {
            events += "move:$nx:$ny"
        }

        override fun onMouseButton(button: String, down: Boolean, nx: Double?, ny: Double?) {
            events += "button:$button:$down:$nx:$ny"
        }

        override fun onMouseWheel(delta: Int) {
            events += "wheel:$delta"
        }

        override fun onKey(vk: Int, down: Boolean, extended: Boolean) {
            events += "key:$vk:$down:$extended"
        }

        override fun onText(text: String) {
            events += "text:$text"
        }
    }

    private class FakeClipboard(
        initial: String?,
        initialImagePng: ByteArray? = null,
    ) : HostClipboardSink {
        @Volatile
        var text: String? = initial
        val writes = CopyOnWriteArrayList<String>()

        @Volatile
        var imagePng: ByteArray? = initialImagePng?.copyOf()
        val imageWrites = CopyOnWriteArrayList<ByteArray>()

        @Volatile
        var fileBatch: HostClipboardFileBatch? = null
        val fileWrites = CopyOnWriteArrayList<List<String>>()

        override fun readText(): String? = text

        override fun writeText(text: String) {
            this.text = text
            writes += text
        }

        override fun readImagePng(): ByteArray? = imagePng?.copyOf()

        override fun writeImagePng(png: ByteArray) {
            imagePng = png.copyOf()
            imageWrites += png.copyOf()
        }

        override fun readFileBatch(): HostClipboardFileBatch? = fileBatch

        override fun writeFileBatch(locations: List<String>) {
            fileWrites += locations.toList()
            val files = locations.map { path ->
                HostClipboardFile(File(path).name, LocalFileSource(File(path)))
            }
            fileBatch = HostClipboardFileBatch(ClipboardRules.filesSignature(locations), files)
        }

        fun setFiles(files: List<File>) {
            val paths = files.map { it.absolutePath }
            fileBatch = HostClipboardFileBatch(
                ClipboardRules.filesSignature(paths),
                files.map { HostClipboardFile(it.name, LocalFileSource(it)) },
            )
        }
    }

    private data class HostFixture(
        val server: HostTcpServer,
        val scope: CoroutineScope,
        val consentRequests: CopyOnWriteArrayList<HostConsentRequest>,
        val input: RecordingInput,
        val clipboard: FakeClipboard,
        val chats: CopyOnWriteArrayList<String>,
        val hostSession: CompletableDeferred<HostSession>,
        val hostEnd: CompletableDeferred<HostSessionEnd>,
        val hostHandshake: CompletableDeferred<HostHandshakeResult>,
    ) : AutoCloseable {
        override fun close() {
            server.close()
            scope.cancel()
        }
    }

    private fun startHost(
        approve: suspend (HostConsentRequest) -> Boolean = { true },
        clipboardText: String? = "host initial",
        clipboardImagePng: ByteArray? = null,
        unattendedVerifier: SrpVerifier? = null,
        fileReceiver: HostFileReceiveSink? = null,
        audioSupported: Boolean = false,
        audioAdpcmSupported: Boolean = false,
    ): HostFixture {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val consentRequests = CopyOnWriteArrayList<HostConsentRequest>()
        val input = RecordingInput()
        val clipboard = FakeClipboard(clipboardText, clipboardImagePng)
        val chats = CopyOnWriteArrayList<String>()
        val hostSession = CompletableDeferred<HostSession>()
        val hostEnd = CompletableDeferred<HostSessionEnd>()
        val hostHandshake = CompletableDeferred<HostHandshakeResult>()
        val server = HostTcpServer(0, scope) { transport: Transport ->
            val result = HostHandshake.accept(
                transport = transport,
                oneTimeCode = code,
                approve = { request ->
                    consentRequests += request
                    approve(request)
                },
                unattendedVerifier = unattendedVerifier,
            )
            hostHandshake.complete(result)
            if (result.success) {
                val session = HostSession(
                    secure = result.session!!,
                    controllerName = result.controllerName,
                    viewOnly = result.viewOnly,
                    hostName = "Android Phone",
                    displays = displays,
                    input = input,
                    clipboard = clipboard,
                    fileReceiver = fileReceiver,
                    audioSupported = audioSupported,
                    audioAdpcmSupported = audioAdpcmSupported && result.supportsAdpcmAudio,
                    onChat = { chats += it },
                )
                hostSession.complete(session)
                hostEnd.complete(session.run())
            }
        }
        server.start()
        return HostFixture(
            server,
            scope,
            consentRequests,
            input,
            clipboard,
            chats,
            hostSession,
            hostEnd,
            hostHandshake,
        )
    }

    private suspend fun connect(
        fixture: HostFixture,
        viewOnly: Boolean = false,
        secret: String = code,
        authMode: String = ControlTypes.AUTH_CODE,
    ): ControllerSessionResult {
        val transport = TcpTransport.connect("127.0.0.1", fixture.server.localPort)
        return withTimeout(8_000) {
            ControllerSession.connect(
                transport = transport,
                secret = secret,
                authMode = authMode,
                controllerName = "Pixel",
                viewOnly = viewOnly,
                platform = "android",
                appVersion = "9.9.9",
            )
        }
    }

    @Test
    fun hostAndControllerCompleteDirectSessionWithVideoPingInputAndChat() = runBlocking {
        val fixture = startHost()
        try {
            val result = connect(fixture)
            assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
            val session = assertNotNull(result.session)
            val hostSession = withTimeout(5_000) { fixture.hostSession.await() }

            assertEquals("Android Phone", session.info.hostName)
            assertEquals("android", session.info.platform)
            assertEquals(displays, session.info.displays)
            assertFalse(session.info.viewOnly)
            assertTrue(session.info.supportsClipboard)
            assertFalse(session.info.supportsFileTransfer)
            assertFalse(session.info.supportsAudio)
            assertEquals(TransportKind.DirectTcp, session.transportKind)

            val consent = fixture.consentRequests.single()
            assertEquals("Pixel", consent.controllerName)
            assertFalse(consent.viewOnly)
            assertEquals(ControlTypes.AUTH_CODE, consent.authMode)
            assertEquals(TransportKind.DirectTcp, consent.transportKind)

            val frame = VideoFramePacket(
                width = 2,
                height = 2,
                frameId = 7,
                timestampMs = 1234L,
                data = byteArrayOf(1, 2, 3, 4),
            )
            hostSession.sendVideoFrame(frame)
            val receivedFrame = withTimeout(5_000) { session.videoFrames.first() }
            assertEquals(2, receivedFrame.width)
            assertEquals(2, receivedFrame.height)
            assertEquals(7, receivedFrame.frameId)
            assertTrue(receivedFrame.data.contentEquals(frame.data))

            val latencyJob = launch { session.latencyMs.collect { } }
            val latency = withTimeout(5_000) {
                session.latencyMs.filterNotNullValue()
            }
            latencyJob.cancel()
            assertTrue(latency >= 0L)

            session.sendControl(ControlMessage(type = ControlTypes.MOUSE_MOVE, nx = 0.25, ny = 0.75))
            session.sendControl(
                ControlMessage(type = ControlTypes.MOUSE_BUTTON, button = "left", down = true, nx = 0.5, ny = 0.5),
            )
            session.sendControl(ControlMessage(type = ControlTypes.MOUSE_WHEEL, delta = -120))
            session.sendControl(ControlMessage(type = ControlTypes.KEY, vk = 0x0D, down = true, extended = false))
            session.sendControl(ControlMessage(type = ControlTypes.TEXT, text = "hello"))
            session.sendControl(ControlMessage(type = ControlTypes.CHAT, chatText = "  hi   host  "))
            session.sendControl(
                ControlMessage(
                    type = ControlTypes.SET_STREAM,
                    quality = 60,
                    maxFps = 12,
                    scale = 0.5,
                    paused = true,
                ),
            )

            val config = withTimeout(5_000) {
                hostSession.streamConfig.first { it.quality == 60 }
            }
            assertEquals(12, config.maxFps)
            assertEquals(0.5, config.scale)
            assertTrue(config.paused)
            assertTrue(fixture.input.events.any { it == "move:0.25:0.75" })
            assertTrue(fixture.input.events.any { it.startsWith("button:left:true:") })
            assertTrue(fixture.input.events.any { it == "wheel:-120" })
            assertTrue(fixture.input.events.any { it == "key:13:true:false" })
            assertTrue(fixture.input.events.any { it == "text:hello" })
            assertEquals(listOf("hi   host".trim()), fixture.chats.toList())
            assertFalse(hostSession.sendChat("   ").success)
            val replyReceived = async { withTimeout(5_000) { session.chatMessages.first() } }
            delay(50)
            val replyResult = hostSession.sendChat("  host reply\r\nline2 ")
            assertTrue(replyResult.success)
            assertEquals("host reply\nline2", replyReceived.await().text)

            val controls = CopyOnWriteArrayList<ControlMessage>()
            val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val collector = collectorScope.launch {
                session.controlMessages.collect { controls += it }
            }
            delay(100)
            session.sendControl(
                ControlMessage(
                    type = ControlTypes.FILE_START,
                    transferId = "00000000-0000-0000-0000-000000000001",
                    fileName = "x.txt",
                    fileSize = 1L,
                ),
            )
            withTimeout(5_000) {
                while (controls.none { it.type == ControlTypes.FILE_ERROR }) {
                    delay(20)
                }
            }
            val fileError = controls.first { it.type == ControlTypes.FILE_ERROR }
            assertEquals("File transfer is not available on this Android host.", fileError.message)
            collector.cancel()
            collectorScope.cancel()

            session.disconnect()
            val end = withTimeout(5_000) { fixture.hostEnd.await() }
            assertEquals("disconnected", end.reason)
            val handshake = fixture.hostHandshake.await()
            assertTrue(handshake.success)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun hostClipboardTextSyncsBothWaysAndViewOnlyBlocksIt(): Unit = runBlocking {
        val fixture = startHost(clipboardText = "host initial")
        try {
            val result = connect(fixture)
            assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
            val session = assertNotNull(result.session)
            assertTrue(session.info.supportsClipboard)

            val received = CopyOnWriteArrayList<String>()
            val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val collector = collectorScope.launch { session.clipboard.collect { received += it } }
            delay(100)

            session.requestClipboard()
            withTimeout(5_000) {
                while (received.none { it == "host initial" }) {
                    delay(20)
                }
            }

            session.setClipboard("from controller")
            withTimeout(5_000) {
                while (fixture.clipboard.text != "from controller") {
                    delay(20)
                }
            }
            assertEquals(listOf("from controller"), fixture.clipboard.writes.toList())

            // Host-applied controller text must not be echoed back by the clipboard poller.
            delay(1_600)
            assertTrue(received.none { it == "from controller" })

            fixture.clipboard.text = "host changed"
            withTimeout(5_000) {
                while (received.none { it == "host changed" }) {
                    delay(20)
                }
            }

            collector.cancel()
            collectorScope.cancel()
            session.disconnect()
            withTimeout(5_000) { fixture.hostEnd.await() }
        } finally {
            fixture.close()
        }

        val viewOnlyFixture = startHost(clipboardText = "keep me")
        try {
            val result = connect(viewOnlyFixture, viewOnly = true)
            assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
            val session = assertNotNull(result.session)
            assertFalse(session.info.supportsClipboard)
            val received = CopyOnWriteArrayList<String>()
            val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val collector = collectorScope.launch { session.clipboard.collect { received += it } }
            delay(100)

            session.requestClipboard()
            session.setClipboard("blocked")
            delay(1_000)

            assertEquals("keep me", viewOnlyFixture.clipboard.text)
            assertTrue(viewOnlyFixture.clipboard.writes.isEmpty())
            assertTrue(received.isEmpty())

            collector.cancel()
            collectorScope.cancel()
            session.disconnect()
            withTimeout(5_000) { viewOnlyFixture.hostEnd.await() }
        } finally {
            viewOnlyFixture.close()
        }
    }

    private fun png(marker: Int): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, marker.toByte(),
    )

    @Test
    fun hostClipboardImageSyncsBothWaysAndViewOnlyBlocksIt(): Unit = runBlocking {
        val hostPng = png(1)
        val fixture = startHost(clipboardText = null, clipboardImagePng = hostPng)
        try {
            val result = connect(fixture)
            assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
            val session = assertNotNull(result.session)
            assertTrue(session.info.supportsClipboard)

            val receivedImages = CopyOnWriteArrayList<ByteArray>()
            val receivedTexts = CopyOnWriteArrayList<String>()
            val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val imageCollector = collectorScope.launch { session.clipboardImages.collect { receivedImages += it } }
            val textCollector = collectorScope.launch { session.clipboard.collect { receivedTexts += it } }
            delay(100)

            session.requestClipboard()
            withTimeout(5_000) {
                while (receivedImages.none { it.contentEquals(hostPng) }) {
                    delay(20)
                }
            }
            assertTrue(receivedTexts.isEmpty())

            val fromController = png(2)
            session.sendClipboardImage(fromController)
            withTimeout(5_000) {
                while (fixture.clipboard.imagePng?.contentEquals(fromController) != true) {
                    delay(20)
                }
            }
            assertEquals(1, fixture.clipboard.imageWrites.size)

            // Host-applied controller image must not be echoed back by the clipboard poller.
            delay(1_600)
            assertTrue(receivedImages.none { it.contentEquals(fromController) })

            val changed = png(3)
            fixture.clipboard.imagePng = changed
            withTimeout(5_000) {
                while (receivedImages.none { it.contentEquals(changed) }) {
                    delay(20)
                }
            }

            imageCollector.cancel()
            textCollector.cancel()
            collectorScope.cancel()
            session.disconnect()
            withTimeout(5_000) { fixture.hostEnd.await() }
        } finally {
            fixture.close()
        }

        val viewOnlyFixture = startHost(clipboardText = null, clipboardImagePng = png(4))
        try {
            val result = connect(viewOnlyFixture, viewOnly = true)
            assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
            val session = assertNotNull(result.session)
            assertFalse(session.info.supportsClipboard)
            val receivedImages = CopyOnWriteArrayList<ByteArray>()
            val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val collector = collectorScope.launch { session.clipboardImages.collect { receivedImages += it } }
            delay(100)

            session.requestClipboard()
            session.sendClipboardImage(png(5))
            delay(1_000)

            assertEquals(0, viewOnlyFixture.clipboard.imageWrites.size)
            assertContentEquals(png(4), viewOnlyFixture.clipboard.imagePng)
            assertTrue(receivedImages.isEmpty())

            collector.cancel()
            collectorScope.cancel()
            session.disconnect()
            withTimeout(5_000) { viewOnlyFixture.hostEnd.await() }
        } finally {
            viewOnlyFixture.close()
        }
    }

    private suspend fun kotlinx.coroutines.flow.StateFlow<Long?>.filterNotNullValue(): Long {
        while (true) {
            val value = value
            if (value != null) {
                return value
            }
            delay(20)
        }
    }

    @Test
    fun viewOnlyHostSessionAcceptsHandshakeButBlocksInput() = runBlocking {
        val fixture = startHost()
        try {
            val result = connect(fixture, viewOnly = true)
            assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
            val session = assertNotNull(result.session)
            val hostSession = withTimeout(5_000) { fixture.hostSession.await() }
            assertTrue(session.info.viewOnly)
            assertTrue(session.info.viewOnly)
            assertTrue(fixture.consentRequests.single().viewOnly)

            session.sendControl(ControlMessage(type = ControlTypes.MOUSE_MOVE, nx = 0.1, ny = 0.2))
            session.sendControl(ControlMessage(type = ControlTypes.MOUSE_BUTTON, button = "left", down = true))
            session.sendControl(ControlMessage(type = ControlTypes.MOUSE_WHEEL, delta = 120))
            session.sendControl(ControlMessage(type = ControlTypes.KEY, vk = 4, down = true))
            session.sendControl(ControlMessage(type = ControlTypes.TEXT, text = "blocked"))
            session.sendControl(ControlMessage(type = ControlTypes.SET_STREAM, quality = 55))
            withTimeout(5_000) {
                hostSession.streamConfig.first { it.quality == 55 }
            }
            assertTrue(fixture.input.events.isEmpty(), "View-only must not deliver input: ${fixture.input.events}")
            session.disconnect()
        } finally {
            fixture.close()
        }
    }

    @Test
    fun hostHandshakeRejectsWrongCodeAndDeclinedApproval() = runBlocking {
        val wrongFixture = startHost()
        try {
            val transport = TcpTransport.connect("127.0.0.1", wrongFixture.server.localPort)
            val result = withTimeout(8_000) {
                ControllerSession.connect(
                    transport = transport,
                    secret = "WXYZ6789",
                    authMode = ControlTypes.AUTH_CODE,
                    controllerName = "Pixel",
                )
            }
            assertFalse(result.success)
            assertEquals(HandshakeErrors.AUTH_FAILED, result.errorCode)
            val hostResult = withTimeout(5_000) { wrongFixture.hostHandshake.await() }
            assertFalse(hostResult.success)
            assertEquals(HandshakeErrors.AUTH_FAILED, hostResult.errorCode)
        } finally {
            wrongFixture.close()
        }

        val declinedFixture = startHost(approve = { false })
        try {
            val transport = TcpTransport.connect("127.0.0.1", declinedFixture.server.localPort)
            val result = withTimeout(8_000) {
                ControllerSession.connect(
                    transport = transport,
                    secret = code,
                    authMode = ControlTypes.AUTH_CODE,
                    controllerName = "Pixel",
                )
            }
            assertFalse(result.success)
            assertEquals(HandshakeErrors.REJECTED, result.errorCode)
            val hostResult = withTimeout(5_000) { declinedFixture.hostHandshake.await() }
            assertFalse(hostResult.success)
            assertEquals(HandshakeErrors.REJECTED, hostResult.errorCode)
            assertEquals("Pixel", hostResult.controllerName)
        } finally {
            declinedFixture.close()
        }
    }

    @Test
    fun hostReceivesResumableControllerFileAndRejectsViewOnly(): Unit = runBlocking {
        val receiveDir = Files.createTempDirectory("drishti-host-receive").toFile()
        val sourceDir = Files.createTempDirectory("drishti-host-source").toFile()
        try {
            val targets = LocalFileReceiveTargets(receiveDir)
            val fixture = startHost(
                clipboardText = null,
                fileReceiver = HostFileReceiveSink { name, resumeKey, expected ->
                    targets.create(name, resumeKey, expected)
                },
            )
            val payload = ByteArray(160 * 1024) { index -> ((index * 17) % 251).toByte() }
            val resumeKey = FileTransferRules.computeResumeKey(payload.inputStream())
            val partialDir = File(receiveDir, FileTransferRules.PARTIAL_DIRECTORY_NAME)
            partialDir.mkdirs()
            val partial = File(partialDir, "$resumeKey.part")
            partial.writeBytes(payload.copyOfRange(0, 64 * 1024))
            try {
                val result = connect(fixture)
                assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
                val session = assertNotNull(result.session)
                assertTrue(session.info.supportsFileTransfer)

                val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val engine = FileTransferEngine.forSession(
                    session = session,
                    createReceiveTarget = { _, _, _ -> null },
                    scope = engineScope,
                    responseTimeoutMs = 5_000,
                )
                try {
                    val source = File(sourceDir, "report.bin").apply { writeBytes(payload) }
                    val outcome = engine.send(LocalFileSource(source))
                    assertTrue(outcome.success, outcome.errorMessage)
                    assertEquals("report.bin", outcome.savedFileName)
                    assertTrue(outcome.resumed)
                    val saved = File(receiveDir, "report.bin")
                    assertTrue(saved.isFile)
                    assertContentEquals(payload, saved.readBytes())
                    assertFalse(partial.exists())
                } finally {
                    engine.close()
                    engineScope.cancel()
                }

                session.disconnect()
                withTimeout(5_000) { fixture.hostEnd.await() }
            } finally {
                fixture.close()
            }

            val viewOnlyFixture = startHost(
                clipboardText = null,
                fileReceiver = HostFileReceiveSink { name, resumeKey, expected ->
                    LocalFileReceiveTargets(receiveDir).create(name, resumeKey, expected)
                },
            )
            try {
                val result = connect(viewOnlyFixture, viewOnly = true)
                assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
                val session = assertNotNull(result.session)
                assertFalse(session.info.supportsFileTransfer)
                val controls = CopyOnWriteArrayList<ControlMessage>()
                val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val collector = collectorScope.launch { session.controlMessages.collect { controls += it } }
                delay(100)
                session.sendControl(
                    ControlMessage(
                        type = ControlTypes.FILE_START,
                        transferId = UUID.randomUUID().toString(),
                        fileName = "blocked.txt",
                        fileSize = 1L,
                    ),
                )
                withTimeout(5_000) {
                    while (controls.none { it.type == ControlTypes.FILE_ERROR }) {
                        delay(20)
                    }
                }
                assertEquals(
                    "File transfer is disabled in view-only sessions.",
                    controls.first { it.type == ControlTypes.FILE_ERROR }.message,
                )
                collector.cancel()
                collectorScope.cancel()
                session.disconnect()
                withTimeout(5_000) { viewOnlyFixture.hostEnd.await() }
            } finally {
                viewOnlyFixture.close()
            }
        } finally {
            receiveDir.deleteRecursively()
            sourceDir.deleteRecursively()
        }
    }

    @Test
    fun hostClipboardFilesSyncBothWaysAndViewOnlyBlocksIt(): Unit = runBlocking {
        val hostClipboardDir = Files.createTempDirectory("drishti-host-clip-files").toFile()
        val hostReceiveDir = Files.createTempDirectory("drishti-host-clip-receive").toFile()
        val controllerReceiveDir = Files.createTempDirectory("drishti-ctl-clip-receive").toFile()
        val controllerSourceDir = Files.createTempDirectory("drishti-ctl-clip-source").toFile()
        try {
            val hostFiles = listOf(
                File(hostClipboardDir, "host-a.txt").apply { writeText("alpha") },
                File(hostClipboardDir, "host-b.txt").apply { writeText("beta") },
            )
            val fixture = startHost(
                clipboardText = null,
                fileReceiver = HostFileReceiveSink { name, resumeKey, expected ->
                    LocalFileReceiveTargets(hostReceiveDir).create(name, resumeKey, expected)
                },
            )
            fixture.clipboard.setFiles(hostFiles)
            try {
                val result = connect(fixture)
                assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
                val session = assertNotNull(result.session)
                val targets = LocalFileReceiveTargets(controllerReceiveDir)
                val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val engine = FileTransferEngine.forSession(
                    session = session,
                    createReceiveTarget = { name, resumeKey, expectedSize ->
                        targets.create(name, resumeKey, expectedSize)
                    },
                    inspectResumeOffset = { resumeKey, expectedSize ->
                        targets.inspectResumeOffset(resumeKey, expectedSize)
                    },
                    scope = engineScope,
                    offerTimeoutMs = 5_000,
                    responseTimeoutMs = 5_000,
                )
                val clipboardEvents = CopyOnWriteArrayList<List<String>>()
                val eventsJob = engineScope.launch {
                    engine.events.collect { event ->
                        if (event is FileTransferEvent.ClipboardFilesReceived) {
                            clipboardEvents += event.locations
                        }
                    }
                }
                try {
                    delay(100)
                    session.requestClipboard()
                    withTimeout(5_000) {
                        while (clipboardEvents.isEmpty()) {
                            delay(20)
                        }
                    }
                    val hostSaved = clipboardEvents.first()
                    assertEquals(2, hostSaved.size)
                    assertTrue(hostSaved.all { File(it).isFile })
                    val savedNames = hostSaved.map { File(it).name }.toSet()
                    assertEquals(setOf("host-a.txt", "host-b.txt"), savedNames)
                    val initialEventCount = clipboardEvents.size

                    val payloadA = "from-controller-a".toByteArray()
                    val payloadB = "from-controller-b".toByteArray()
                    val fileA = File(controllerSourceDir, "phone-a.txt").apply { writeBytes(payloadA) }
                    val fileB = File(controllerSourceDir, "phone-b.txt").apply { writeBytes(payloadB) }
                    val group = UUID.randomUUID()
                    val first = engine.send(
                        LocalFileSource(fileA),
                        clipboardGroup = group,
                        clipboardLast = false,
                    )
                    assertTrue(first.success, first.errorMessage)
                    val second = engine.send(
                        LocalFileSource(fileB),
                        clipboardGroup = group,
                        clipboardLast = true,
                    )
                    assertTrue(second.success, second.errorMessage)
                    withTimeout(5_000) {
                        while (fixture.clipboard.fileWrites.isEmpty()) {
                            delay(20)
                        }
                    }
                    val written = fixture.clipboard.fileWrites.last()
                    assertEquals(2, written.size)
                    assertTrue(written.all { File(it).isFile })
                    assertContentEquals(payloadA, File(written[0]).readBytes())
                    assertContentEquals(payloadB, File(written[1]).readBytes())

                    // Host-applied controller files must not be echoed back by the clipboard poller.
                    delay(1_800)
                    assertEquals(initialEventCount, clipboardEvents.size)
                } finally {
                    eventsJob.cancel()
                    engine.close()
                    engineScope.cancel()
                }

                session.disconnect()
                withTimeout(5_000) { fixture.hostEnd.await() }
            } finally {
                fixture.close()
            }

            val viewOnlyFixture = startHost(
                clipboardText = null,
                fileReceiver = HostFileReceiveSink { name, resumeKey, expected ->
                    LocalFileReceiveTargets(hostReceiveDir).create(name, resumeKey, expected)
                },
            )
            viewOnlyFixture.clipboard.setFiles(hostFiles)
            try {
                val result = connect(viewOnlyFixture, viewOnly = true)
                assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
                val session = assertNotNull(result.session)
                assertFalse(session.info.supportsClipboard)
                val targets = LocalFileReceiveTargets(controllerReceiveDir)
                val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val engine = FileTransferEngine.forSession(
                    session = session,
                    createReceiveTarget = { name, resumeKey, expectedSize ->
                        targets.create(name, resumeKey, expectedSize)
                    },
                    scope = engineScope,
                    offerTimeoutMs = 5_000,
                    responseTimeoutMs = 5_000,
                )
                val clipboardEvents = CopyOnWriteArrayList<List<String>>()
                val eventsJob = engineScope.launch {
                    engine.events.collect { event ->
                        if (event is FileTransferEvent.ClipboardFilesReceived) {
                            clipboardEvents += event.locations
                        }
                    }
                }
                val controls = CopyOnWriteArrayList<ControlMessage>()
                val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val controlsJob = collectorScope.launch {
                    session.controlMessages.collect { controls += it }
                }
                delay(100)
                session.requestClipboard()
                val transferId = UUID.randomUUID()
                val group = UUID.randomUUID()
                session.sendControl(
                    ControlMessage(
                        type = ControlTypes.FILE_START,
                        transferId = transferId.toString(),
                        fileName = "blocked.txt",
                        fileSize = 1L,
                        clipboardGroup = group.toString(),
                        clipboardLast = true,
                    ),
                )
                withTimeout(5_000) {
                    while (controls.none { it.type == ControlTypes.FILE_ERROR }) {
                        delay(20)
                    }
                }
                assertEquals(
                    "File transfer is disabled in view-only sessions.",
                    controls.first { it.type == ControlTypes.FILE_ERROR }.message,
                )
                delay(1_000)
                assertTrue(clipboardEvents.isEmpty())
                assertTrue(viewOnlyFixture.clipboard.fileWrites.isEmpty())
                controlsJob.cancel()
                collectorScope.cancel()
                eventsJob.cancel()
                engine.close()
                engineScope.cancel()
                session.disconnect()
                withTimeout(5_000) { viewOnlyFixture.hostEnd.await() }
            } finally {
                viewOnlyFixture.close()
            }
        } finally {
            hostClipboardDir.deleteRecursively()
            hostReceiveDir.deleteRecursively()
            controllerReceiveDir.deleteRecursively()
            controllerSourceDir.deleteRecursively()
        }
    }

    @Test
    fun hostSendsFileToControllerWithResumeDeclineCancelAndViewOnly(): Unit = runBlocking {
        val receiveDir = Files.createTempDirectory("drishti-host-send-receive").toFile()
        val sourceDir = Files.createTempDirectory("drishti-host-send-source").toFile()
        try {
            val fixture = startHost(
                clipboardText = null,
                fileReceiver = HostFileReceiveSink { _, _, _ -> null },
            )
            try {
                val result = connect(fixture)
                assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
                val session = assertNotNull(result.session)
                val hostSession = withTimeout(5_000) { fixture.hostSession.await() }
                assertTrue(session.info.supportsFileTransfer)

                val targets = LocalFileReceiveTargets(receiveDir)
                val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val engine = FileTransferEngine.forSession(
                    session = session,
                    createReceiveTarget = { name, resumeKey, expectedSize ->
                        targets.create(name, resumeKey, expectedSize)
                    },
                    inspectResumeOffset = { resumeKey, expectedSize ->
                        targets.inspectResumeOffset(resumeKey, expectedSize)
                    },
                    scope = engineScope,
                    offerTimeoutMs = 5_000,
                    responseTimeoutMs = 5_000,
                )
                val autoResponder = engineScope.launch {
                    engine.events.collect { event ->
                        if (event is FileTransferEvent.Offered) {
                            if (event.offer.fileName == "decline.bin") {
                                engine.declineOffer(event.offer.transferId)
                            } else {
                                engine.acceptOffer(event.offer.transferId)
                            }
                        }
                    }
                }
                try {
                    val payload = ByteArray(160 * 1024) { index -> ((index * 13) % 251).toByte() }
                    val resumeKey = FileTransferRules.computeResumeKey(payload.inputStream())
                    val partialDir = File(receiveDir, FileTransferRules.PARTIAL_DIRECTORY_NAME)
                    partialDir.mkdirs()
                    val partial = File(partialDir, "$resumeKey.part")
                    partial.writeBytes(payload.copyOfRange(0, 64 * 1024))
                    val file = File(sourceDir, "photo.jpg").apply { writeBytes(payload) }
                    val progress = CopyOnWriteArrayList<FileTransferProgress>()
                    val outcome = hostSession.sendFile(LocalFileSource(file)) { progress += it }
                    assertTrue(outcome.success, outcome.errorMessage)
                    assertEquals("photo.jpg", outcome.savedFileName)
                    assertTrue(outcome.resumed)
                    assertContentEquals(payload, File(receiveDir, "photo.jpg").readBytes())
                    assertFalse(partial.exists())
                    assertTrue(progress.any { it.preparing })
                    assertTrue(progress.any { !it.preparing && it.bytesTransferred == payload.size.toLong() })

                    val declinedFile = File(sourceDir, "decline.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
                    val declinedOutcome = hostSession.sendFile(LocalFileSource(declinedFile))
                    assertFalse(declinedOutcome.success)
                    assertTrue(
                        declinedOutcome.errorMessage?.contains("declined", ignoreCase = true) == true,
                        "Unexpected error: ${declinedOutcome.errorMessage}",
                    )
                    assertFalse(File(receiveDir, "decline.bin").exists())

                    val cancelPayload = ByteArray(512 * 1024) { index -> ((index * 7) % 251).toByte() }
                    val cancelFile = File(sourceDir, "cancel.bin").apply { writeBytes(cancelPayload) }
                    val jobRef = AtomicReference<Job?>()
                    val cancelRequested = AtomicBoolean(false)
                    var cancelOutcome: FileTransferOutcome? = null
                    val cancelJob = launch(Dispatchers.IO) {
                        cancelOutcome = hostSession.sendFile(LocalFileSource(cancelFile)) { update ->
                            if (!update.preparing && update.bytesTransferred > 0L) {
                                val job = jobRef.get()
                                if (job != null) job.cancel() else cancelRequested.set(true)
                            }
                        }
                    }
                    jobRef.set(cancelJob)
                    if (cancelRequested.get()) {
                        cancelJob.cancel()
                    }
                    cancelJob.join()
                    assertTrue(cancelOutcome?.canceled == true, "Expected canceled outcome: $cancelOutcome")
                    assertFalse(File(receiveDir, "cancel.bin").exists())

                    // Cancel via HostSession.requestCancelOutgoingFile (used by the host Cancel/Dismiss UI)
                    // wakes the send loop, sends host_file_cancel, clears outgoing state and allows another send.
                    val hostCancelPayload = ByteArray(2 * 1024 * 1024) { index -> ((index * 11) % 251).toByte() }
                    val hostCancelFile = File(sourceDir, "host-cancel.bin").apply { writeBytes(hostCancelPayload) }
                    var hostCancelOutcome: FileTransferOutcome? = null
                    val hostCancelJob = launch(Dispatchers.IO) {
                        hostCancelOutcome = hostSession.sendFile(LocalFileSource(hostCancelFile)) { update ->
                            if (!update.preparing && update.bytesTransferred > 0L) {
                                hostSession.requestCancelOutgoingFile()
                            }
                        }
                    }
                    hostCancelJob.join()
                    assertFalse(hostCancelOutcome?.success ?: true)
                    assertEquals(HostSession.CANCELED_MESSAGE, hostCancelOutcome?.errorMessage)
                    assertFalse(File(receiveDir, "host-cancel.bin").exists())

                    val afterCancelFile = File(sourceDir, "after-cancel.txt").apply { writeText("ok") }
                    val afterCancelOutcome = hostSession.sendFile(LocalFileSource(afterCancelFile))
                    assertTrue(afterCancelOutcome.success, afterCancelOutcome.errorMessage)
                    assertContentEquals("ok".toByteArray(), File(receiveDir, "after-cancel.txt").readBytes())
                } finally {
                    autoResponder.cancel()
                    engine.close()
                    engineScope.cancel()
                }

                session.disconnect()
                withTimeout(5_000) { fixture.hostEnd.await() }
            } finally {
                fixture.close()
            }

            val viewOnlyFixture = startHost(
                clipboardText = null,
                fileReceiver = HostFileReceiveSink { _, _, _ -> null },
            )
            try {
                val result = connect(viewOnlyFixture, viewOnly = true)
                assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
                val hostSession = withTimeout(5_000) { viewOnlyFixture.hostSession.await() }
                val blocked = File(sourceDir, "blocked.txt").apply { writeText("x") }
                val outcome = hostSession.sendFile(LocalFileSource(blocked))
                assertFalse(outcome.success)
                assertEquals("File transfer is disabled in view-only sessions.", outcome.errorMessage)
                val session = assertNotNull(result.session)
                session.disconnect()
                withTimeout(5_000) { viewOnlyFixture.hostEnd.await() }
            } finally {
                viewOnlyFixture.close()
            }
        } finally {
            receiveDir.deleteRecursively()
            sourceDir.deleteRecursively()
        }
    }

    @Test
    fun hostReannouncesUpdatedDisplayLayout(): Unit = runBlocking {
        val fixture = startHost(clipboardText = null)
        try {
            val result = connect(fixture)
            assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
            val session = assertNotNull(result.session)
            val hostSession = withTimeout(5_000) { fixture.hostSession.await() }
            assertEquals(displays, session.displays.value)
            val updated = listOf(
                DisplayInfo(
                    index = 0,
                    name = "Android screen",
                    x = 0,
                    y = 0,
                    width = 720,
                    height = 1280,
                    primary = true,
                ),
            )
            hostSession.updateDisplays(updated)
            withTimeout(5_000) {
                while (session.displays.value != updated) {
                    delay(20)
                }
            }
            assertEquals(720, session.displays.value.single().width)
            assertEquals(1280, session.displays.value.single().height)
            session.disconnect()
            withTimeout(5_000) { fixture.hostEnd.await() }
        } finally {
            fixture.close()
        }
    }

    @Test
    fun hostAudioStreamsChunksAndWorksInViewOnly(): Unit = runBlocking {
        val chunk = ByteArray(AudioRules.CHUNK_BYTES) { index -> ((index * 5) % 251).toByte() }
        val fixture = startHost(clipboardText = null, audioSupported = true)
        try {
            val result = connect(fixture)
            assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
            val session = assertNotNull(result.session)
            assertTrue(session.info.supportsAudio)
            val hostSession = withTimeout(5_000) { fixture.hostSession.await() }
            val received = CopyOnWriteArrayList<ByteArray>()
            val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val collector = collectorScope.launch {
                session.audioChunks.collect { received += it }
            }
            delay(100)
            hostSession.sendAudio(chunk)
            hostSession.sendAudio(ByteArray(3))
            withTimeout(5_000) {
                while (received.isEmpty()) {
                    delay(20)
                }
            }
            assertEquals(1, received.size)
            assertContentEquals(chunk, received.first())
            collector.cancel()
            collectorScope.cancel()
            session.disconnect()
            withTimeout(5_000) { fixture.hostEnd.await() }
        } finally {
            fixture.close()
        }

        val viewOnlyFixture = startHost(clipboardText = null, audioSupported = true)
        try {
            val result = connect(viewOnlyFixture, viewOnly = true)
            assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
            val session = assertNotNull(result.session)
            assertTrue(session.info.viewOnly)
            assertTrue(session.info.supportsAudio)
            val hostSession = withTimeout(5_000) { viewOnlyFixture.hostSession.await() }
            val received = CopyOnWriteArrayList<ByteArray>()
            val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val collector = collectorScope.launch {
                session.audioChunks.collect { received += it }
            }
            delay(100)
            hostSession.sendAudio(chunk)
            withTimeout(5_000) {
                while (received.isEmpty()) {
                    delay(20)
                }
            }
            assertContentEquals(chunk, received.first())
            collector.cancel()
            collectorScope.cancel()
            session.disconnect()
            withTimeout(5_000) { viewOnlyFixture.hostEnd.await() }
        } finally {
            viewOnlyFixture.close()
        }
    }

    @Test
    fun adpcmAudioIsNegotiatedAndDecodedByController(): Unit = runBlocking {
        val pcm = ByteArray(AudioRules.CHUNK_BYTES)
        val buffer = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until AudioRules.CHUNK_BYTES / AudioRules.FRAME_BYTES) {
            buffer.putShort((10000 * kotlin.math.sin(2 * Math.PI * frame / 40)).toInt().toShort())
            buffer.putShort((7000 * kotlin.math.cos(2 * Math.PI * frame / 55)).toInt().toShort())
        }
        val fixture = startHost(clipboardText = null, audioSupported = true, audioAdpcmSupported = true)
        try {
            val result = connect(fixture)
            assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
            val session = assertNotNull(result.session)
            val handshake = withTimeout(5_000) { fixture.hostHandshake.await() }
            assertTrue(handshake.supportsAdpcmAudio)
            assertTrue(session.info.supportsAudio)
            assertEquals(AudioAdpcmCodec.CODEC_ADPCM, session.info.audioCodec)
            assertTrue(session.info.supportsAdpcmAudio)

            val hostSession = withTimeout(5_000) { fixture.hostSession.await() }
            val received = CopyOnWriteArrayList<ByteArray>()
            val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val collector = collectorScope.launch {
                session.audioChunks.collect { received += it }
            }
            delay(100)
            hostSession.sendAudio(pcm)
            withTimeout(5_000) {
                while (received.isEmpty()) delay(20)
            }
            val expected = AudioAdpcmCodec.decodeChunk(AudioAdpcmCodec.encodeChunk(pcm))
            assertContentEquals(expected!!, received.first())
            collector.cancel()
            collectorScope.cancel()
            session.disconnect()
            withTimeout(5_000) { fixture.hostEnd.await() }
        } finally {
            fixture.close()
        }
    }

    @Test
    fun unattendedPasswordConnectsWithoutConsentAndWrongPasswordFails(): Unit = runBlocking {
        val verifier = Srp.createVerifier(Srp.DEFAULT_IDENTITY, "password123")
        val fixture = startHost(unattendedVerifier = verifier)
        try {
            val result = connect(
                fixture,
                secret = "password123",
                authMode = ControlTypes.AUTH_PASSWORD,
            )
            assertTrue(result.success, "Expected success but got ${result.errorCode}: ${result.errorMessage}")
            val session = assertNotNull(result.session)
            assertTrue(fixture.consentRequests.isEmpty())
            val hostResult = withTimeout(5_000) { fixture.hostHandshake.await() }
            assertTrue(hostResult.success)
            assertEquals(ControlTypes.AUTH_PASSWORD, hostResult.authMode)
            assertEquals("Pixel", hostResult.controllerName)

            val wrongTransport = TcpTransport.connect("127.0.0.1", fixture.server.localPort)
            val wrong = withTimeout(8_000) {
                ControllerSession.connect(
                    transport = wrongTransport,
                    secret = "wrong-password",
                    authMode = ControlTypes.AUTH_PASSWORD,
                    controllerName = "Pixel",
                )
            }
            assertFalse(wrong.success)
            assertEquals(HandshakeErrors.AUTH_FAILED, wrong.errorCode)

            session.disconnect()
            withTimeout(5_000) { fixture.hostEnd.await() }
        } finally {
            fixture.close()
        }
    }

    @Test
    fun hostHandshakeRejectsUnattendedPassword() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transport = MemoryTransport()
        val clientTransport = MemoryTransport().also { it.link(transport) }
        val hostResult = CompletableDeferred<HostHandshakeResult>()
        try {
            val hostJob = scope.launch {
                hostResult.complete(
                    HostHandshake.accept(
                        transport = transport,
                        oneTimeCode = code,
                        approve = { true },
                    ),
                )
            }
            val controllerTransport = clientTransport
            val controller = withTimeout(5_000) {
                ControllerHandshake.connect(
                    transport = controllerTransport,
                    secret = "password123",
                    authMode = ControlTypes.AUTH_PASSWORD,
                    controllerName = "Pixel",
                )
            }
            assertFalse(controller.success)
            assertEquals(HandshakeErrors.UNATTENDED_DISABLED, controller.errorCode)
            val host = withTimeout(5_000) { hostResult.await() }
            assertFalse(host.success)
            assertEquals(HandshakeErrors.UNATTENDED_DISABLED, host.errorCode)
            hostJob.join()
        } finally {
            scope.cancel()
        }
    }
}
