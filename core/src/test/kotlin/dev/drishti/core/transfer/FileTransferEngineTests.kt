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
    ) {
        val events = Channel<FileSessionEvent>(Channel.UNLIMITED)
        val outgoing = Channel<Outgoing>(Channel.UNLIMITED)
        val outgoingFlow = outgoing.receiveAsFlow()
        val targets = LocalFileReceiveTargets(directory)
        val engine = FileTransferEngine(
            eventsFlow = events.receiveAsFlow(),
            sendControl = { outgoing.trySend(Outgoing.Control(it)) },
            sendFileChunk = { outgoing.trySend(Outgoing.Chunk(it)) },
            createReceiveTarget = { name -> targets.create(name) },
            scope = scope,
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
    ) {
        harness.sendHostControl(
            ControlMessage(
                type = ControlTypes.HOST_FILE_START,
                transferId = id.toString(),
                fileName = fileName,
                fileSize = size,
            ),
        )
    }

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
}
