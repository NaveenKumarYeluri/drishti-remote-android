package dev.drishti.core.transfer

import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.FileChunkPacket
import dev.drishti.core.protocol.FileSessionEvent
import dev.drishti.core.protocol.FileTransferRules
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class FileTransferEngineTests {
    private val tempDirs = mutableListOf<File>()

    @AfterTest
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
    }

    private fun tempDir(): File =
        Files.createTempDirectory("drishti-transfer-test").toFile().also { tempDirs += it }

    private sealed interface Outgoing {
        data class Control(val message: ControlMessage) : Outgoing
        data class Chunk(val chunk: FileChunkPacket) : Outgoing
    }

    private class Harness(
        directory: File,
        scope: CoroutineScope,
        enabled: Boolean = true,
        offerTimeoutMs: Long = FileTransferEngine.DEFAULT_OFFER_TIMEOUT_MS,
        responseTimeoutMs: Long = 600L,
        private val wrapTarget: (FileTransferTarget) -> FileTransferTarget = { it },
    ) {
        val events = Channel<FileSessionEvent>(Channel.UNLIMITED)
        val outgoing = Channel<Outgoing>(Channel.UNLIMITED)
        val outgoingFlow = outgoing.receiveAsFlow()
        val targets = LocalFileReceiveTargets(directory)
        val engine = FileTransferEngine(
            eventsFlow = events.receiveAsFlow(),
            sendControl = { outgoing.trySend(Outgoing.Control(it)) },
            sendFileChunk = { outgoing.trySend(Outgoing.Chunk(it)) },
            createReceiveTarget = { name, resumeKey, expectedSize ->
                val target = targets.create(name, resumeKey, expectedSize)
                if (target == null) null else wrapTarget(target)
            },
            scope = scope,
            inspectResumeOffset = { resumeKey, expectedSize ->
                targets.inspectResumeOffset(resumeKey, expectedSize)
            },
            enabled = enabled,
            offerTimeoutMs = offerTimeoutMs,
            responseTimeoutMs = responseTimeoutMs,
        )

        suspend fun sendHostControl(message: ControlMessage) {
            events.send(FileSessionEvent.Control(message))
        }

        suspend fun sendHostChunk(chunk: FileChunkPacket) {
            events.send(FileSessionEvent.Chunk(chunk))
        }
    }

    private suspend fun sendHostOffer(
        harness: Harness,
        id: UUID,
        fileName: String,
        size: Long,
        resumeKey: String? = null,
        clipboardGroup: String? = null,
        clipboardLast: Boolean? = null,
    ) {
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_START,
                transferId = id.toString(),
                fileName = fileName,
                fileSize = size,
                resumeKey = resumeKey,
                clipboardGroup = clipboardGroup,
                clipboardLast = clipboardLast,
            ),
        )
    }

    private fun resumeKeyFor(bytes: ByteArray): String =
        FileTransferRules.computeResumeKey(ByteArrayInputStream(bytes))

    @Test
    fun sendStreamsSequentialChunksAndWaitsForDone() = runTest {
        val dir = tempDir()
        val payload = ByteArray(200 * 1024) { index -> ((index * 31) % 251).toByte() }
        val file = File(dir, "report.bin").apply { writeBytes(payload) }
        val harness = Harness(dir, backgroundScope)
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.engine.events.collect { events += it } }

        val reassembled = ByteArrayOutputStream()
        val chunks = mutableListOf<FileChunkPacket>()
        val hostJob = backgroundScope.launch {
            var expectedSize = -1L
            var received = 0L
            var renamed = ""
            for (item in harness.outgoing) {
                when (item) {
                    is Outgoing.Control -> when (item.message.type) {
                        ControlTypes.FILE_START -> {
                            assertEquals("report.bin", item.message.fileName)
                            expectedSize = item.message.fileSize ?: -1L
                            renamed = "host-${item.message.fileName}"
                            harness.sendHostControl(
                                ControlMessage(
                                    type = ControlTypes.FILE_ACCEPT,
                                    transferId = item.message.transferId,
                                    fileName = renamed,
                                ),
                            )
                        }

                        ControlTypes.FILE_COMPLETE -> {
                            assertEquals(expectedSize, received)
                            harness.sendHostControl(
                                ControlMessage(
                                    type = ControlTypes.FILE_DONE,
                                    transferId = item.message.transferId,
                                    fileName = renamed,
                                    fileSize = expectedSize,
                                ),
                            )
                            break
                        }

                        else -> error("Unexpected control ${item.message.type}")
                    }

                    is Outgoing.Chunk -> {
                        assertEquals(received, item.chunk.offset)
                        assertTrue(item.chunk.data.size in 1..FileTransferRules.CHUNK_SIZE)
                        chunks += item.chunk
                        reassembled.write(item.chunk.data)
                        received += item.chunk.data.size
                    }
                }
            }
        }
        runCurrent()

        val progressValues = mutableListOf<Long>()
        val result = harness.engine.send(LocalFileSource(file)) { progress ->
            progressValues += progress.bytesTransferred
        }
        hostJob.join()
        runCurrent()

        assertTrue(result.success, "Expected success but got ${result.errorMessage}")
        assertEquals("host-report.bin", result.savedFileName)
        assertContentEquals(payload, reassembled.toByteArray())
        assertEquals(4, chunks.size)
        assertEquals(listOf(0L, 65536L, 131072L, 196608L), chunks.map { it.offset })
        assertEquals(200 * 1024L, chunks.sumOf { it.data.size.toLong() })
        assertEquals(0L, progressValues.first())
        assertEquals(200 * 1024L, progressValues.last())
        assertTrue(events.any { it is FileTransferEvent.Started && it.progress.direction == FileTransferDirection.Send })
        val completed = events.filterIsInstance<FileTransferEvent.Completed>().single()
        assertEquals(FileTransferDirection.Send, completed.direction)
        assertEquals("host-report.bin", completed.fileName)
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun sendReportsPreparingProgressBeforeFileStart() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        runCurrent()

        val payload = ByteArray(100) { index -> index.toByte() }
        val key = resumeKeyFor(payload)
        val source = object : FileTransferSource {
            override val fileName: String = "prep.bin"
            override val fileSize: Long = payload.size.toLong()
            override fun open(): InputStream = ByteArrayInputStream(payload)
            override fun computeResumeKeyWithProgress(
                onProgress: (Long, Long) -> Unit,
                isCanceled: () -> Boolean,
            ): String {
                onProgress(0L, payload.size.toLong())
                onProgress(50L, payload.size.toLong())
                onProgress(100L, payload.size.toLong())
                return key
            }
        }
        var startControl: ControlMessage? = null
        val hostJob = backgroundScope.launch {
            for (item in harness.outgoing) {
                if (item !is Outgoing.Control) continue
                when (item.message.type) {
                    ControlTypes.FILE_START -> {
                        startControl = item.message
                        harness.sendHostControl(
                            ControlMessage(
                                type = ControlTypes.FILE_ACCEPT,
                                transferId = item.message.transferId,
                                fileName = "prep.bin",
                            ),
                        )
                    }

                    ControlTypes.FILE_COMPLETE -> {
                        harness.sendHostControl(
                            ControlMessage(
                                type = ControlTypes.FILE_DONE,
                                transferId = item.message.transferId,
                                fileName = "prep.bin",
                                fileSize = payload.size.toLong(),
                            ),
                        )
                        break
                    }
                }
            }
        }
        runCurrent()

        val result = harness.engine.send(source)
        hostJob.join()
        runCurrent()

        assertTrue(result.success, "Expected success but got ${result.errorMessage}")
        val start = assertNotNull(startControl)
        assertEquals(ControlTypes.FILE_START, start.type)
        assertEquals(key, start.resumeKey)
        val preparing = events.filterIsInstance<FileTransferEvent.Progress>()
            .map { it.progress }
            .filter { it.preparing }
        assertEquals(listOf(0L, 50L, 100L), preparing.map { it.bytesTransferred })
        assertTrue(
            preparing.all {
                it.direction == FileTransferDirection.Send &&
                    it.totalBytes == payload.size.toLong() &&
                    it.fileName == "prep.bin"
            },
        )
        assertTrue(events.any { it is FileTransferEvent.Started && it.progress.direction == FileTransferDirection.Send })
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun cancelSendDuringPreparingCancelsWithoutFileStart() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        runCurrent()

        var engineRef: FileTransferEngine? = null
        val source = object : FileTransferSource {
            override val fileName: String = "cancel-prep.bin"
            override val fileSize: Long = 100L
            override fun open(): InputStream = ByteArrayInputStream(ByteArray(100))
            override fun computeResumeKeyWithProgress(
                onProgress: (Long, Long) -> Unit,
                isCanceled: () -> Boolean,
            ): String {
                onProgress(0L, 100L)
                onProgress(50L, 100L)
                engineRef?.cancelSend()
                if (isCanceled()) throw FileTransferCanceledException()
                return resumeKeyFor(ByteArray(100))
            }
        }
        engineRef = harness.engine

        val result = harness.engine.send(source)
        runCurrent()

        assertTrue(result.canceled)
        assertFalse(result.success)
        assertTrue(forwarded.isEmpty(), "Cancel during hashing must not send file_start")
        val canceled = events.filterIsInstance<FileTransferEvent.Canceled>().single()
        assertEquals(FileTransferDirection.Send, canceled.direction)
        assertEquals("cancel-prep.bin", canceled.fileName)
        val preparing = events.filterIsInstance<FileTransferEvent.Progress>()
            .map { it.progress }
            .filter { it.preparing }
        assertEquals(listOf(0L, 50L), preparing.map { it.bytesTransferred })
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun sendRejectsOversizedFilesAndConcurrentTransfers() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        runCurrent()

        val huge = object : FileTransferSource {
            override val fileName: String = "huge.bin"
            override val fileSize: Long = FileTransferRules.MAX_FILE_SIZE + 1L
            override fun open(): InputStream = ByteArrayInputStream(ByteArray(0))
        }
        val rejected = harness.engine.send(huge)
        assertFalse(rejected.success)
        assertEquals("Files larger than 2 GB are not supported.", rejected.errorMessage)
        assertTrue(forwarded.isEmpty())

        val empty = File(dir, "empty.bin").apply { writeBytes(ByteArray(0)) }
        var first: FileTransferOutcome? = null
        val firstJob = launch { first = harness.engine.send(LocalFileSource(empty)) }
        runCurrent()

        val busy = harness.engine.send(LocalFileSource(empty))
        assertFalse(busy.success)
        assertEquals("Another file transfer is already in progress.", busy.errorMessage)

        val start = forwarded.filterIsInstance<Outgoing.Control>().single()
        assertEquals(ControlTypes.FILE_START, start.message.type)
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.FILE_ACCEPT,
                transferId = start.message.transferId,
                fileName = "empty.bin",
            ),
        )
        runCurrent()
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.FILE_DONE,
                transferId = start.message.transferId,
                fileName = "empty.bin",
                fileSize = 0L,
            ),
        )
        runCurrent()
        firstJob.join()
        assertTrue(first?.success == true, "First transfer failed: ${first?.errorMessage}")
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun hostFileErrorFailsSend() = runTest {
        val dir = tempDir()
        val file = File(dir, "denied.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val harness = Harness(dir, backgroundScope)
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        val hostJob = backgroundScope.launch {
            for (item in harness.outgoing) {
                if (item is Outgoing.Control && item.message.type == ControlTypes.FILE_START) {
                    harness.sendHostControl(
                        ControlMessage(
                            type = ControlTypes.FILE_ERROR,
                            transferId = item.message.transferId,
                            message = "The file name is not valid.",
                        ),
                    )
                    break
                }
            }
        }
        runCurrent()

        val result = harness.engine.send(LocalFileSource(file))
        runCurrent()
        hostJob.join()
        assertFalse(result.success)
        assertEquals("The file name is not valid.", result.errorMessage)
        val failed = events.filterIsInstance<FileTransferEvent.Failed>().single()
        assertEquals(FileTransferDirection.Send, failed.direction)
        assertEquals("The file name is not valid.", failed.message)
        harness.engine.close()
    }

    @Test
    fun sendOfferTimeoutSendsCancel() = runTest {
        val dir = tempDir()
        val file = File(dir, "timeout.bin").apply { writeBytes(byteArrayOf(9)) }
        val harness = Harness(dir, backgroundScope, responseTimeoutMs = 500L)
        val forwarded = mutableListOf<Outgoing>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        runCurrent()

        val pending = async { harness.engine.send(LocalFileSource(file)) }
        runCurrent()
        advanceTimeBy(600L)
        runCurrent()
        val result = pending.await()

        assertFalse(result.success)
        assertEquals("The host did not respond to the file offer.", result.errorMessage)
        val controls = forwarded.filterIsInstance<Outgoing.Control>()
        assertEquals(listOf(ControlTypes.FILE_START, ControlTypes.FILE_CANCEL), controls.map { it.message.type })
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun cancelSendSendsFileCancelAndEmitsCanceled() = runTest {
        val dir = tempDir()
        val file = File(dir, "slow.bin").apply { writeBytes(ByteArray(10) { 7 }) }
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        runCurrent()

        var result: FileTransferOutcome? = null
        val sendJob = launch { result = harness.engine.send(LocalFileSource(file)) }
        runCurrent()
        val start = forwarded.filterIsInstance<Outgoing.Control>().single()
        assertEquals(ControlTypes.FILE_START, start.message.type)

        harness.engine.cancelSend()
        runCurrent()
        sendJob.join()

        assertTrue(result?.canceled == true)
        assertFalse(result?.success == true)
        val controls = forwarded.filterIsInstance<Outgoing.Control>()
        assertEquals(listOf(ControlTypes.FILE_START, ControlTypes.FILE_CANCEL), controls.map { it.message.type })
        assertTrue(events.any { it is FileTransferEvent.Canceled && it.direction == FileTransferDirection.Send })
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun receiveHostFileWritesChunksAndAcknowledges() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        runCurrent()

        val id = UUID.randomUUID()
        val payload = "hello drishti file".toByteArray()
        sendHostOffer(harness, id, "..\\folder/report?.txt", payload.size.toLong())
        runCurrent()

        val offer = assertNotNull(harness.engine.pendingOffer.value)
        assertEquals(id, offer.transferId)
        assertEquals("report_.txt", offer.fileName)
        assertEquals(payload.size.toLong(), offer.fileSize)
        assertTrue(events.any { it is FileTransferEvent.Offered })

        harness.engine.acceptOffer(id)
        runCurrent()
        assertNull(harness.engine.pendingOffer.value)

        harness.sendHostChunk(FileChunkPacket(id, 0, payload.copyOfRange(0, 5)))
        harness.sendHostChunk(FileChunkPacket(id, 5, payload.copyOfRange(5, payload.size)))
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_COMPLETE,
                transferId = id.toString(),
                fileSize = payload.size.toLong(),
            ),
        )
        runCurrent()

        val controls = forwarded.filterIsInstance<Outgoing.Control>()
        assertEquals(
            listOf(ControlTypes.HOST_FILE_ACCEPT, ControlTypes.HOST_FILE_DONE),
            controls.map { it.message.type },
        )
        assertEquals("report_.txt", controls.first().message.fileName)
        assertEquals("report_.txt", controls.last().message.fileName)
        assertEquals(payload.size.toLong(), controls.last().message.fileSize)
        val saved = File(dir, "report_.txt")
        assertTrue(saved.exists())
        assertContentEquals(payload, saved.readBytes())
        assertTrue(events.any { it is FileTransferEvent.Started && it.progress.direction == FileTransferDirection.Receive })
        assertTrue(events.any { it is FileTransferEvent.Progress && it.progress.bytesTransferred == payload.size.toLong() })
        val completed = events.filterIsInstance<FileTransferEvent.Completed>().single()
        assertEquals(FileTransferDirection.Receive, completed.direction)
        assertEquals("report_.txt", completed.fileName)
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun receiveCreatesCollisionFreeNames() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        runCurrent()

        repeat(2) { index ->
            val id = UUID.randomUUID()
            val payload = byteArrayOf(index.toByte(), 2, 3)
            sendHostOffer(harness, id, "notes.txt", payload.size.toLong())
            runCurrent()
            assertNotNull(harness.engine.pendingOffer.value)
            harness.engine.acceptOffer(id)
            runCurrent()
            harness.sendHostChunk(FileChunkPacket(id, 0, payload))
            harness.sendHostControl(
                ControlMessage(
                    type = ControlTypes.HOST_FILE_COMPLETE,
                    transferId = id.toString(),
                    fileSize = payload.size.toLong(),
                ),
            )
            runCurrent()
        }

        val accepts = forwarded.filterIsInstance<Outgoing.Control>()
            .filter { it.message.type == ControlTypes.HOST_FILE_ACCEPT }
        assertEquals(listOf("notes.txt", "notes (1).txt"), accepts.map { it.message.fileName })
        assertTrue(File(dir, "notes.txt").exists())
        assertTrue(File(dir, "notes (1).txt").exists())
        harness.engine.close()
    }

    @Test
    fun acceptOfferWithAutoAcceptTrustsFutureRegularOffers() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        runCurrent()

        val firstId = UUID.randomUUID()
        sendHostOffer(harness, firstId, "first.txt", 3L)
        runCurrent()
        assertNotNull(harness.engine.pendingOffer.value)
        harness.engine.acceptOffer(firstId, autoAcceptForSession = true)
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(firstId, 0, byteArrayOf(1, 2, 3)))
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_COMPLETE,
                transferId = firstId.toString(),
                fileSize = 3L,
            ),
        )
        runCurrent()

        val secondId = UUID.randomUUID()
        sendHostOffer(harness, secondId, "second.txt", 2L)
        runCurrent()
        assertNull(harness.engine.pendingOffer.value)
        harness.sendHostChunk(FileChunkPacket(secondId, 0, byteArrayOf(4, 5)))
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_COMPLETE,
                transferId = secondId.toString(),
                fileSize = 2L,
            ),
        )
        runCurrent()

        val accepts = forwarded.filterIsInstance<Outgoing.Control>()
            .filter { it.message.type == ControlTypes.HOST_FILE_ACCEPT }
        assertEquals(listOf("first.txt", "second.txt"), accepts.map { it.message.fileName })
        assertTrue(File(dir, "first.txt").exists())
        assertTrue(File(dir, "second.txt").exists())
        harness.engine.close()
    }

    @Test
    fun receiveRejectsOutOfOrderChunkAndDeletesPartialFile() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        runCurrent()

        val id = UUID.randomUUID()
        sendHostOffer(harness, id, "partial.bin", 10L)
        runCurrent()
        harness.engine.acceptOffer(id)
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(id, 0, byteArrayOf(1, 2, 3, 4)))
        runCurrent()
        assertTrue(File(dir, "partial.bin").exists())

        harness.sendHostChunk(FileChunkPacket(id, 5, byteArrayOf(5, 6)))
        runCurrent()

        val controls = forwarded.filterIsInstance<Outgoing.Control>()
        assertEquals(
            listOf(ControlTypes.HOST_FILE_ACCEPT, ControlTypes.HOST_FILE_ERROR),
            controls.map { it.message.type },
        )
        assertEquals("The file data arrived out of order.", controls.last().message.message)
        assertTrue(dir.listFiles().isNullOrEmpty(), "Partial file should be deleted")
        val failed = events.filterIsInstance<FileTransferEvent.Failed>().single()
        assertEquals(FileTransferDirection.Receive, failed.direction)
        assertEquals("The file data arrived out of order.", failed.message)
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun receiveRejectsChunkLargerThanAnnouncedSize() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        runCurrent()

        val id = UUID.randomUUID()
        sendHostOffer(harness, id, "small.bin", 3L)
        runCurrent()
        harness.engine.acceptOffer(id)
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(id, 0, byteArrayOf(1, 2, 3, 4)))
        runCurrent()

        val error = forwarded.filterIsInstance<Outgoing.Control>().last()
        assertEquals(ControlTypes.HOST_FILE_ERROR, error.message.type)
        assertEquals("The file was larger than announced.", error.message.message)
        assertTrue(dir.listFiles().isNullOrEmpty(), "Partial file should be deleted")
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun receiveHostCancelDeletesPartialFile() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        runCurrent()

        val id = UUID.randomUUID()
        sendHostOffer(harness, id, "cancel.bin", 10L)
        runCurrent()
        harness.engine.acceptOffer(id)
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(id, 0, byteArrayOf(1, 2, 3, 4)))
        runCurrent()
        harness.sendHostControl(
            ControlMessage(type = ControlTypes.HOST_FILE_CANCEL, transferId = id.toString()),
        )
        runCurrent()

        val types = forwarded.filterIsInstance<Outgoing.Control>().map { it.message.type }
        assertEquals(listOf(ControlTypes.HOST_FILE_ACCEPT), types)
        assertTrue(dir.listFiles().isNullOrEmpty(), "Partial file should be deleted")
        val canceled = events.filterIsInstance<FileTransferEvent.Canceled>().single()
        assertEquals(FileTransferDirection.Receive, canceled.direction)
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun cancelReceiveSendsErrorAndDeletesPartialFile() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        runCurrent()

        val id = UUID.randomUUID()
        sendHostOffer(harness, id, "stop.bin", 10L)
        runCurrent()
        harness.engine.acceptOffer(id)
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(id, 0, byteArrayOf(1, 2)))
        runCurrent()
        assertTrue(File(dir, "stop.bin").exists())

        harness.engine.cancelReceive()
        runCurrent()

        val controls = forwarded.filterIsInstance<Outgoing.Control>()
        assertEquals(
            listOf(ControlTypes.HOST_FILE_ACCEPT, ControlTypes.HOST_FILE_ERROR),
            controls.map { it.message.type },
        )
        assertEquals("The file transfer was canceled.", controls.last().message.message)
        assertTrue(dir.listFiles().isNullOrEmpty(), "Partial file should be deleted")
        assertTrue(events.any { it is FileTransferEvent.Canceled && it.direction == FileTransferDirection.Receive })
        harness.sendHostChunk(FileChunkPacket(id, 2, byteArrayOf(3)))
        runCurrent()
        assertTrue(dir.listFiles().isNullOrEmpty(), "Stray chunk after cancel must be ignored")
        harness.engine.close()
    }

    @Test
    fun offerCanBeDeclinedAndExpiresAfterTimeout() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope, offerTimeoutMs = 1_000L)
        val forwarded = mutableListOf<Outgoing>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        runCurrent()

        val firstId = UUID.randomUUID()
        sendHostOffer(harness, firstId, "first.txt", 4L)
        runCurrent()
        assertNotNull(harness.engine.pendingOffer.value)

        val secondId = UUID.randomUUID()
        sendHostOffer(harness, secondId, "second.txt", 4L)
        runCurrent()
        val busyReject = forwarded.filterIsInstance<Outgoing.Control>().single()
        assertEquals(ControlTypes.HOST_FILE_REJECT, busyReject.message.type)
        assertEquals(secondId.toString(), busyReject.message.transferId)
        assertEquals("Another file transfer is already in progress.", busyReject.message.message)
        assertEquals(firstId, harness.engine.pendingOffer.value?.transferId)

        harness.engine.declineOffer(firstId)
        runCurrent()
        assertNull(harness.engine.pendingOffer.value)
        val declined = forwarded.filterIsInstance<Outgoing.Control>().last()
        assertEquals(firstId.toString(), declined.message.transferId)
        assertEquals("The file transfer was declined.", declined.message.message)

        val thirdId = UUID.randomUUID()
        sendHostOffer(harness, thirdId, "expire.txt", 4L)
        runCurrent()
        advanceTimeBy(1_001L)
        runCurrent()
        assertNull(harness.engine.pendingOffer.value)
        val expired = forwarded.filterIsInstance<Outgoing.Control>().last()
        assertEquals(thirdId.toString(), expired.message.transferId)
        assertEquals("The file offer timed out.", expired.message.message)
        assertTrue(dir.listFiles().isNullOrEmpty())
        harness.engine.close()
    }

    @Test
    fun viewOnlyEngineBlocksSendAndHostOffers() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope, enabled = false)
        val forwarded = mutableListOf<Outgoing>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        runCurrent()

        val file = File(dir, "blocked.bin").apply { writeBytes(byteArrayOf(1)) }
        val result = harness.engine.send(LocalFileSource(file))
        assertFalse(result.success)
        assertEquals("File transfer is disabled in view-only sessions.", result.errorMessage)

        val id = UUID.randomUUID()
        sendHostOffer(harness, id, "blocked.txt", 1L)
        runCurrent()
        assertNull(harness.engine.pendingOffer.value)
        val reject = forwarded.filterIsInstance<Outgoing.Control>().single()
        assertEquals(ControlTypes.HOST_FILE_REJECT, reject.message.type)
        assertEquals(id.toString(), reject.message.transferId)
        assertEquals("File transfer is disabled in view-only sessions.", reject.message.message)
        harness.engine.close()
    }

    @Test
    fun sendResumesFromHostResumeOffset() = runTest {
        val dir = tempDir()
        val payload = ByteArray(10) { index -> (index + 1).toByte() }
        val file = File(dir, "resume.bin").apply { writeBytes(payload) }
        val harness = Harness(dir, backgroundScope)
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        val chunks = mutableListOf<FileChunkPacket>()
        val starts = mutableListOf<ControlMessage>()
        val completedControls = mutableListOf<ControlMessage>()
        val hostJob = backgroundScope.launch {
            for (item in harness.outgoing) {
                when (item) {
                    is Outgoing.Control -> when (item.message.type) {
                        ControlTypes.FILE_START -> {
                            starts += item.message
                            harness.sendHostControl(
                                ControlMessage(
                                    type = ControlTypes.FILE_ACCEPT,
                                    transferId = item.message.transferId,
                                    fileName = "resume.bin",
                                    resumeOffset = 4L,
                                ),
                            )
                        }

                        ControlTypes.FILE_COMPLETE -> {
                            completedControls += item.message
                            harness.sendHostControl(
                                ControlMessage(
                                    type = ControlTypes.FILE_DONE,
                                    transferId = item.message.transferId,
                                    fileName = "resume.bin",
                                    fileSize = payload.size.toLong(),
                                ),
                            )
                            break
                        }

                        else -> Unit
                    }

                    is Outgoing.Chunk -> chunks += item.chunk
                }
            }
        }
        runCurrent()

        val progress = mutableListOf<FileTransferProgress>()
        val result = harness.engine.send(LocalFileSource(file)) { progress += it }
        hostJob.join()
        runCurrent()

        assertTrue(result.success, "Expected success but got ${result.errorMessage}")
        assertTrue(result.resumed)
        assertEquals("resume.bin", result.savedFileName)
        val start = starts.single()
        assertEquals(resumeKeyFor(payload), start.resumeKey)
        assertEquals(payload.size.toLong(), start.fileSize)
        assertEquals(1, chunks.size)
        assertEquals(4L, chunks.single().offset)
        assertContentEquals(payload.copyOfRange(4, payload.size), chunks.single().data)
        assertEquals(payload.size.toLong(), completedControls.single().fileSize)
        assertEquals(4L, progress.first().bytesTransferred)
        assertTrue(progress.first().resumed)
        val started = events.filterIsInstance<FileTransferEvent.Started>().single()
        assertTrue(started.progress.resumed)
        assertEquals(4L, started.progress.bytesTransferred)
        val completed = events.filterIsInstance<FileTransferEvent.Completed>().single()
        assertTrue(completed.resumed)
    }

    @Test
    fun sendRejectsInvalidResumeOffset() = runTest {
        val dir = tempDir()
        val file = File(dir, "small.bin").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        runCurrent()

        val pending = async { harness.engine.send(LocalFileSource(file)) }
        runCurrent()
        val start = forwarded.filterIsInstance<Outgoing.Control>().single()
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.FILE_ACCEPT,
                transferId = start.message.transferId,
                fileName = "small.bin",
                resumeOffset = 99L,
            ),
        )
        runCurrent()
        val result = pending.await()

        assertFalse(result.success)
        assertEquals("The remote PC sent an invalid resume position.", result.errorMessage)
        val controls = forwarded.filterIsInstance<Outgoing.Control>()
        assertEquals(listOf(ControlTypes.FILE_START, ControlTypes.FILE_CANCEL), controls.map { it.message.type })
        harness.engine.close()
    }

    @Test
    fun receiveResumableHostFileResumesPartialAndFinalizesUniqueName() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        runCurrent()

        val payload = "0123456789".toByteArray()
        val key = resumeKeyFor(payload)
        val partialDir = File(dir, FileTransferRules.PARTIAL_DIRECTORY_NAME).apply { mkdirs() }
        val partial = File(partialDir, "$key.part").apply { writeBytes(payload.copyOfRange(0, 5)) }
        File(dir, "resume.bin").writeBytes("existing".toByteArray())

        val id = UUID.randomUUID()
        sendHostOffer(harness, id, "resume.bin", payload.size.toLong(), resumeKey = key)
        runCurrent()
        val offer = assertNotNull(harness.engine.pendingOffer.value)
        assertEquals(key, offer.resumeKey)
        assertEquals(5L, offer.resumeOffset)
        assertTrue(offer.resumed)
        assertEquals(50, offer.resumePercent)

        harness.engine.acceptOffer(id)
        runCurrent()
        val accept = forwarded.filterIsInstance<Outgoing.Control>().single()
        assertEquals(ControlTypes.HOST_FILE_ACCEPT, accept.message.type)
        assertEquals(5L, accept.message.resumeOffset)

        harness.sendHostChunk(FileChunkPacket(id, 5, payload.copyOfRange(5, payload.size)))
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_COMPLETE,
                transferId = id.toString(),
                fileSize = payload.size.toLong(),
            ),
        )
        runCurrent()

        val controls = forwarded.filterIsInstance<Outgoing.Control>()
        assertEquals(listOf(ControlTypes.HOST_FILE_ACCEPT, ControlTypes.HOST_FILE_DONE), controls.map { it.message.type })
        assertEquals("resume (1).bin", controls.last().message.fileName)
        assertEquals("resume (1).bin", controls.last().message.fileName)
        assertContentEquals(payload, File(dir, "resume (1).bin").readBytes())
        assertFalse(partial.exists())
        val started = events.filterIsInstance<FileTransferEvent.Started>().single()
        assertTrue(started.progress.resumed)
        assertEquals(5L, started.progress.bytesTransferred)
        val completed = events.filterIsInstance<FileTransferEvent.Completed>().single()
        assertTrue(completed.resumed)
        assertEquals("resume (1).bin", completed.fileName)
        harness.engine.close()
    }

    @Test
    fun receiveResumableFinalizeReportsFinishingProgress() = runTest {
        val dir = tempDir()
        val payload = "0123456789".toByteArray()
        val key = resumeKeyFor(payload)
        val partial = File(
            File(dir, FileTransferRules.PARTIAL_DIRECTORY_NAME).apply { mkdirs() },
            "$key.part",
        )
        partial.writeBytes(payload.copyOfRange(0, 5))
        val harness = Harness(
            dir,
            backgroundScope,
            wrapTarget = { base ->
                object : FileTransferTarget by base {
                    override fun commitWithProgress(
                        onProgress: (Long, Long) -> Unit,
                        isCanceled: () -> Boolean,
                    ): String {
                        val total = partial.length()
                        onProgress(0L, total)
                        onProgress(total / 2, total)
                        if (isCanceled()) throw FileTransferCanceledException()
                        onProgress(total, total)
                        return base.commit()
                    }
                }
            },
        )
        val forwarded = mutableListOf<Outgoing>()
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        runCurrent()

        val id = UUID.randomUUID()
        sendHostOffer(harness, id, "finish.bin", payload.size.toLong(), resumeKey = key)
        runCurrent()
        harness.engine.acceptOffer(id)
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(id, 5, payload.copyOfRange(5, payload.size)))
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_COMPLETE,
                transferId = id.toString(),
                fileSize = payload.size.toLong(),
            ),
        )
        runCurrent()

        assertContentEquals(payload, File(dir, "finish.bin").readBytes())
        assertFalse(partial.exists())
        val finalizing = events.filterIsInstance<FileTransferEvent.Progress>()
            .map { it.progress }
            .filter { it.finalizing }
        assertEquals(listOf(0L, 5L, 10L), finalizing.map { it.bytesTransferred })
        assertTrue(
            finalizing.all {
                it.totalBytes == 10L &&
                    it.direction == FileTransferDirection.Receive &&
                    it.resumed
            },
        )
        assertEquals(
            listOf(ControlTypes.HOST_FILE_ACCEPT, ControlTypes.HOST_FILE_DONE),
            forwarded.filterIsInstance<Outgoing.Control>().map { it.message.type },
        )
        val completed = events.filterIsInstance<FileTransferEvent.Completed>().single()
        assertTrue(completed.resumed)
        assertEquals("finish.bin", completed.fileName)
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun cancelDuringResumableFinalizePreservesPartialAndEmitsCanceled() = runTest {
        val dir = tempDir()
        val payload = "0123456789".toByteArray()
        val key = resumeKeyFor(payload)
        val partial = File(
            File(dir, FileTransferRules.PARTIAL_DIRECTORY_NAME).apply { mkdirs() },
            "$key.part",
        )
        partial.writeBytes(payload.copyOfRange(0, 5))
        var engineRef: FileTransferEngine? = null
        var cancelTriggered = false
        val harness = Harness(
            dir,
            backgroundScope,
            wrapTarget = { base ->
                object : FileTransferTarget by base {
                    override fun commitWithProgress(
                        onProgress: (Long, Long) -> Unit,
                        isCanceled: () -> Boolean,
                    ): String {
                        onProgress(0L, partial.length())
                        onProgress(5L, partial.length())
                        cancelTriggered = true
                        engineRef?.cancelReceive()
                        if (isCanceled()) throw FileTransferCanceledException()
                        return base.commit()
                    }
                }
            },
        )
        engineRef = harness.engine
        val forwarded = mutableListOf<Outgoing>()
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        runCurrent()

        val id = UUID.randomUUID()
        sendHostOffer(harness, id, "cancel.bin", payload.size.toLong(), resumeKey = key)
        runCurrent()
        harness.engine.acceptOffer(id)
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(id, 5, payload.copyOfRange(5, payload.size)))
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_COMPLETE,
                transferId = id.toString(),
                fileSize = payload.size.toLong(),
            ),
        )
        runCurrent()

        assertTrue(cancelTriggered)
        assertTrue(partial.isFile, "Resumable partial should be preserved when finalizing is canceled")
        assertContentEquals(payload, partial.readBytes())
        assertFalse(File(dir, "cancel.bin").exists())
        val controls = forwarded.filterIsInstance<Outgoing.Control>()
        assertEquals(
            listOf(ControlTypes.HOST_FILE_ACCEPT, ControlTypes.HOST_FILE_ERROR),
            controls.map { it.message.type },
        )
        assertEquals("The file transfer was canceled.", controls.last().message.message)
        assertTrue(events.none { it is FileTransferEvent.Completed })
        val canceled = events.filterIsInstance<FileTransferEvent.Canceled>().single()
        assertEquals(FileTransferDirection.Receive, canceled.direction)
        assertEquals("cancel.bin", canceled.fileName)
        val finalizing = events.filterIsInstance<FileTransferEvent.Progress>()
            .map { it.progress }
            .filter { it.finalizing }
        assertEquals(listOf(0L, 5L), finalizing.map { it.bytesTransferred })
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun receiveResumableCancelPreservesPartialAndRetries() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        runCurrent()

        val payload = "abcdefghij".toByteArray()
        val key = resumeKeyFor(payload)
        val partial = File(File(dir, FileTransferRules.PARTIAL_DIRECTORY_NAME), "$key.part")

        val firstId = UUID.randomUUID()
        sendHostOffer(harness, firstId, "retry.txt", payload.size.toLong(), resumeKey = key)
        runCurrent()
        harness.engine.acceptOffer(firstId)
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(firstId, 0, payload.copyOfRange(0, 4)))
        runCurrent()

        harness.engine.cancelReceive()
        runCurrent()
        assertTrue(partial.isFile, "Resumable partial should be kept after cancel")
        assertContentEquals(payload.copyOfRange(0, 4), partial.readBytes())
        assertFalse(File(dir, "retry.txt").exists())
        val canceled = forwarded.filterIsInstance<Outgoing.Control>().last()
        assertEquals(ControlTypes.HOST_FILE_ERROR, canceled.message.type)
        assertEquals("The file transfer was canceled.", canceled.message.message)

        forwarded.clear()
        val secondId = UUID.randomUUID()
        sendHostOffer(harness, secondId, "retry.txt", payload.size.toLong(), resumeKey = key)
        runCurrent()
        val offer = assertNotNull(harness.engine.pendingOffer.value)
        assertEquals(4L, offer.resumeOffset)
        harness.engine.acceptOffer(secondId)
        runCurrent()
        val accept = forwarded.filterIsInstance<Outgoing.Control>().single()
        assertEquals(ControlTypes.HOST_FILE_ACCEPT, accept.message.type)
        assertEquals(4L, accept.message.resumeOffset)
        harness.sendHostChunk(FileChunkPacket(secondId, 4, payload.copyOfRange(4, payload.size)))
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_COMPLETE,
                transferId = secondId.toString(),
                fileSize = payload.size.toLong(),
            ),
        )
        runCurrent()
        assertContentEquals(payload, File(dir, "retry.txt").readBytes())
        assertFalse(partial.exists())
        harness.engine.close()
    }

    @Test
    fun receiveResumableProtocolErrorDeletesPartial() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        runCurrent()

        val payload = "0123456789".toByteArray()
        val key = resumeKeyFor(payload)
        val id = UUID.randomUUID()
        sendHostOffer(harness, id, "broken.bin", payload.size.toLong(), resumeKey = key)
        runCurrent()
        harness.engine.acceptOffer(id)
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(id, 0, payload.copyOfRange(0, 4)))
        runCurrent()
        val partial = File(File(dir, FileTransferRules.PARTIAL_DIRECTORY_NAME), "$key.part")
        assertTrue(partial.isFile)
        harness.sendHostChunk(FileChunkPacket(id, 6, payload.copyOfRange(6, 8)))
        runCurrent()
        assertFalse(partial.exists(), "Protocol error must delete the resumable partial")
        assertTrue(dir.listFiles().orEmpty().none { it.name == "broken.bin" })
        val error = forwarded.filterIsInstance<Outgoing.Control>().last()
        assertEquals(ControlTypes.HOST_FILE_ERROR, error.message.type)
        assertEquals("The file data arrived out of order.", error.message.message)
        harness.engine.close()
    }

    @Test
    fun receiveRejectsInvalidResumeKey() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        runCurrent()

        val id = UUID.randomUUID()
        sendHostOffer(harness, id, "bad.txt", 5L, resumeKey = "not-a-key")
        runCurrent()
        assertNull(harness.engine.pendingOffer.value)
        val reject = forwarded.filterIsInstance<Outgoing.Control>().single()
        assertEquals(ControlTypes.HOST_FILE_REJECT, reject.message.type)
        assertEquals("The resume key is not valid.", reject.message.message)
        harness.engine.close()
    }

    @Test
    fun closePreservesNonEmptyResumablePartial() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        backgroundScope.launch { harness.outgoingFlow.collect { } }
        runCurrent()

        val payload = "123456".toByteArray()
        val key = resumeKeyFor(payload)
        val id = UUID.randomUUID()
        sendHostOffer(harness, id, "closing.txt", payload.size.toLong(), resumeKey = key)
        runCurrent()
        harness.engine.acceptOffer(id)
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(id, 0, payload.copyOfRange(0, 3)))
        runCurrent()
        harness.engine.close()
        runCurrent()
        val partial = File(File(dir, FileTransferRules.PARTIAL_DIRECTORY_NAME), "$key.part")
        assertTrue(partial.isFile, "Session teardown keeps non-empty resumable partials")
        assertContentEquals(payload.copyOfRange(0, 3), partial.readBytes())
        assertFalse(File(dir, "closing.txt").exists())
    }

    @Test
    fun closeDeletesPartialIncomingFile() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        backgroundScope.launch { harness.outgoingFlow.collect { } }
        runCurrent()

        val id = UUID.randomUUID()
        sendHostOffer(harness, id, "closing.bin", 10L)
        runCurrent()
        harness.engine.acceptOffer(id)
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(id, 0, byteArrayOf(1, 2, 3)))
        runCurrent()
        assertTrue(File(dir, "closing.bin").exists())

        harness.engine.close()
        runCurrent()

        assertFalse(File(dir, "closing.bin").exists())
        assertNull(harness.engine.pendingOffer.value)
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
    }

    @Test
    fun sendClipboardBatchSetsGroupFieldsAndEnforcesClipboardLimits() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val starts = mutableListOf<ControlMessage>()
        val hostJob = backgroundScope.launch {
            for (item in harness.outgoing) {
                if (item !is Outgoing.Control) continue
                when (item.message.type) {
                    ControlTypes.FILE_START -> {
                        starts += item.message
                        harness.sendHostControl(
                            ControlMessage(
                                type = ControlTypes.FILE_ACCEPT,
                                transferId = item.message.transferId,
                                fileName = item.message.fileName,
                            ),
                        )
                    }

                    ControlTypes.FILE_COMPLETE -> {
                        harness.sendHostControl(
                            ControlMessage(
                                type = ControlTypes.FILE_DONE,
                                transferId = item.message.transferId,
                                fileName = item.message.fileName,
                            ),
                        )
                        break
                    }
                }
            }
        }
        runCurrent()

        val zeroGroup = UUID(0L, 0L)
        val invalidGroup = harness.engine.send(
            LocalFileSource(File(dir, "a.txt").apply { writeText("a") }),
            clipboardGroup = zeroGroup,
        )
        assertFalse(invalidGroup.success)
        assertEquals("The clipboard file group is not valid.", invalidGroup.errorMessage)

        val tooLarge = object : FileTransferSource {
            override val fileName: String = "big.bin"
            override val fileSize: Long = dev.drishti.core.protocol.ClipboardRules.MAX_FILE_BYTES + 1L
            override fun open(): InputStream = ByteArrayInputStream(ByteArray(0))
        }
        val rejected = harness.engine.send(tooLarge, clipboardGroup = UUID.randomUUID())
        assertFalse(rejected.success)
        assertEquals("Clipboard sync skips files larger than 16 MB.", rejected.errorMessage)

        val group = UUID.randomUUID()
        val sentFile = File(dir, "copied.txt").apply { writeText("clipboard payload") }
        val result = harness.engine.send(
            LocalFileSource(sentFile),
            clipboardGroup = group,
            clipboardLast = true,
        )
        hostJob.join()
        runCurrent()

        assertTrue(result.success, "Expected success but got ${result.errorMessage}")
        val start = starts.single()
        assertEquals(group.toString(), start.clipboardGroup)
        assertEquals(true, start.clipboardLast)
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun sendNormalFileOmitsClipboardFields() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        var start: ControlMessage? = null
        val hostJob = backgroundScope.launch {
            for (item in harness.outgoing) {
                if (item !is Outgoing.Control) continue
                when (item.message.type) {
                    ControlTypes.FILE_START -> {
                        start = item.message
                        harness.sendHostControl(
                            ControlMessage(
                                type = ControlTypes.FILE_ACCEPT,
                                transferId = item.message.transferId,
                            ),
                        )
                    }

                    ControlTypes.FILE_COMPLETE -> {
                        harness.sendHostControl(
                            ControlMessage(
                                type = ControlTypes.FILE_DONE,
                                transferId = item.message.transferId,
                            ),
                        )
                        break
                    }
                }
            }
        }
        runCurrent()
        val result = harness.engine.send(
            LocalFileSource(File(dir, "normal.txt").apply { writeText("x") }),
        )
        hostJob.join()
        runCurrent()
        assertTrue(result.success)
        assertNull(start?.clipboardGroup)
        assertNull(start?.clipboardLast)
        harness.engine.close()
    }

    @Test
    fun receiveClipboardBatchAutoAcceptsAndEmitsLocationsAfterLastFile() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        runCurrent()

        val group = UUID.randomUUID().toString()
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val firstBytes = "one".toByteArray()
        val secondBytes = "two!".toByteArray()

        sendHostOffer(
            harness,
            first,
            "one.txt",
            firstBytes.size.toLong(),
            clipboardGroup = group,
            clipboardLast = false,
        )
        runCurrent()
        assertNull(harness.engine.pendingOffer.value)
        assertTrue(events.none { it is FileTransferEvent.Offered })
        harness.sendHostChunk(FileChunkPacket(first, 0, firstBytes))
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_COMPLETE,
                transferId = first.toString(),
                fileSize = firstBytes.size.toLong(),
            ),
        )
        runCurrent()
        assertTrue(events.none { it is FileTransferEvent.ClipboardFilesReceived })
        assertTrue(events.none { it is FileTransferEvent.Started || it is FileTransferEvent.Completed })

        sendHostOffer(
            harness,
            second,
            "two.txt",
            secondBytes.size.toLong(),
            clipboardGroup = group,
            clipboardLast = true,
        )
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(second, 0, secondBytes))
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_COMPLETE,
                transferId = second.toString(),
                fileSize = secondBytes.size.toLong(),
            ),
        )
        runCurrent()

        assertContentEquals(firstBytes, File(dir, "one.txt").readBytes())
        assertContentEquals(secondBytes, File(dir, "two.txt").readBytes())
        val controls = forwarded.filterIsInstance<Outgoing.Control>().map { it.message }
        assertEquals(
            listOf(
                ControlTypes.HOST_FILE_ACCEPT,
                ControlTypes.HOST_FILE_DONE,
                ControlTypes.HOST_FILE_ACCEPT,
                ControlTypes.HOST_FILE_DONE,
            ),
            controls.map { it.type },
        )
        val received = events.filterIsInstance<FileTransferEvent.ClipboardFilesReceived>().single()
        assertEquals(
            listOf(File(dir, "one.txt").absolutePath, File(dir, "two.txt").absolutePath),
            received.locations,
        )
        assertTrue(events.none { it is FileTransferEvent.Completed || it is FileTransferEvent.Canceled })
        assertTrue(harness.engine.activeTransfers.value.isEmpty())
        harness.engine.close()
    }

    @Test
    fun receiveClipboardBatchRejectsInvalidGroupOversizedFileAndTooManyFiles() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        runCurrent()

        val invalidId = UUID.randomUUID()
        sendHostOffer(
            harness,
            invalidId,
            "bad.txt",
            3L,
            clipboardGroup = "not-a-guid",
            clipboardLast = true,
        )
        runCurrent()
        val zeroId = UUID.randomUUID()
        sendHostOffer(
            harness,
            zeroId,
            "zero.txt",
            3L,
            clipboardGroup = UUID(0L, 0L).toString(),
            clipboardLast = true,
        )
        runCurrent()
        val oversizedId = UUID.randomUUID()
        sendHostOffer(
            harness,
            oversizedId,
            "huge.bin",
            dev.drishti.core.protocol.ClipboardRules.MAX_FILE_BYTES + 1L,
            clipboardGroup = UUID.randomUUID().toString(),
            clipboardLast = true,
        )
        runCurrent()

        val group = UUID.randomUUID().toString()
        repeat(8) { index ->
            val id = UUID.randomUUID()
            val payload = byteArrayOf(index.toByte())
            sendHostOffer(
                harness,
                id,
                "file$index.txt",
                payload.size.toLong(),
                clipboardGroup = group,
                clipboardLast = false,
            )
            runCurrent()
            harness.sendHostChunk(FileChunkPacket(id, 0, payload))
            harness.sendHostControl(
                ControlMessage(
                    type = ControlTypes.HOST_FILE_COMPLETE,
                    transferId = id.toString(),
                    fileSize = payload.size.toLong(),
                ),
            )
            runCurrent()
        }
        val ninthId = UUID.randomUUID()
        sendHostOffer(
            harness,
            ninthId,
            "file8.txt",
            1L,
            clipboardGroup = group,
            clipboardLast = true,
        )
        runCurrent()

        val rejects = forwarded.filterIsInstance<Outgoing.Control>()
            .map { it.message }
            .filter { it.type == ControlTypes.HOST_FILE_REJECT }
        assertEquals(4, rejects.size)
        assertEquals("The clipboard file group is not valid.", rejects[0].message)
        assertEquals("The clipboard file group is not valid.", rejects[1].message)
        assertEquals("Clipboard sync skips files larger than 16 MB.", rejects[2].message)
        assertEquals("Clipboard sync supports at most 8 files at a time.", rejects[3].message)
        assertFalse(File(dir, "file8.txt").exists())
        harness.engine.close()
    }

    @Test
    fun receiveClipboardBatchCancelClearsGroupWithoutNotifications() = runTest {
        val dir = tempDir()
        val harness = Harness(dir, backgroundScope)
        val forwarded = mutableListOf<Outgoing>()
        val events = mutableListOf<FileTransferEvent>()
        backgroundScope.launch { harness.outgoingFlow.collect { forwarded += it } }
        backgroundScope.launch { harness.engine.events.collect { events += it } }
        runCurrent()

        val group = UUID.randomUUID().toString()
        val first = UUID.randomUUID()
        val firstBytes = "first".toByteArray()
        sendHostOffer(
            harness,
            first,
            "first.txt",
            firstBytes.size.toLong(),
            clipboardGroup = group,
            clipboardLast = false,
        )
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(first, 0, firstBytes))
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_COMPLETE,
                transferId = first.toString(),
                fileSize = firstBytes.size.toLong(),
            ),
        )
        runCurrent()

        val second = UUID.randomUUID()
        sendHostOffer(
            harness,
            second,
            "second.txt",
            10L,
            clipboardGroup = group,
            clipboardLast = true,
        )
        runCurrent()
        harness.sendHostChunk(FileChunkPacket(second, 0, byteArrayOf(1, 2, 3)))
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_CANCEL,
                transferId = second.toString(),
            ),
        )
        runCurrent()

        assertTrue(events.none { it is FileTransferEvent.ClipboardFilesReceived })
        assertTrue(events.none { it is FileTransferEvent.Canceled || it is FileTransferEvent.Failed })
        assertFalse(File(dir, "second.txt").exists())
        assertTrue(File(dir, "first.txt").exists())
        harness.engine.close()
    }
}
