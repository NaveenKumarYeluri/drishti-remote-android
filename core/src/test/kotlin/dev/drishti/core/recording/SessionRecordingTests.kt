package dev.drishti.core.recording

import dev.drishti.core.protocol.VideoFramePacket
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionRecordingTests {
    private fun frame(width: Int, height: Int, data: ByteArray, id: Int = 1) = VideoFramePacket(
        width = width,
        height = height,
        data = data,
        frameId = id,
    )

    private fun withTempDir(block: (File) -> Unit) {
        val root = Files.createTempDirectory("drishti-recording-test").toFile()
        try {
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun createSampleRecording(
        directory: File,
        fileName: String? = null,
        hostName: String = "Office PC",
    ): String {
        var elapsed = 0L
        val startedUtcMs = Instant.parse("2026-12-26T10:00:00Z").toEpochMilli()
        val recorder = SessionRecorder.start(
            hostName = hostName,
            destinationDirectory = directory.path,
            appVersion = "0.1.0-test",
            startedUtcMs = startedUtcMs,
            elapsedMilliseconds = { elapsed },
            filePath = fileName,
        )
        assertEquals(
            SessionRecordingWriteStatus.Written,
            recorder.writeFrame(frame(320, 180, byteArrayOf(1, 2, 3))).status,
        )
        elapsed = 400
        assertEquals(
            SessionRecordingWriteStatus.Written,
            recorder.writeFrame(frame(640, 360, byteArrayOf(4, 5, 6, 7))).status,
        )
        elapsed = 1000
        val result = recorder.stop()
        assertTrue(result.saved, result.errorMessage)
        return result.filePath
    }

    @Test
    fun recorderWritesFramesMetadataFooterAndReaderVerifiesThem() = withTempDir { root ->
        val startedUtcMs = System.currentTimeMillis() - 5 * 60_000L
        var elapsed = 0L
        val recorder = SessionRecorder.start(
            hostName = "Office PC",
            destinationDirectory = root.path,
            appVersion = "0.1.0-test",
            startedUtcMs = startedUtcMs,
            elapsedMilliseconds = { elapsed },
        )

        assertTrue(recorder.isRecording)
        assertEquals("Office PC", recorder.hostName)
        assertEquals("0.1.0-test", recorder.appVersion)
        assertEquals(startedUtcMs, recorder.startedUtcMs)
        assertEquals(0, recorder.frameCount)
        assertTrue(recorder.filePath.endsWith(SessionRecordingConstants.FILE_EXTENSION))
        assertTrue(File(recorder.filePath).name.startsWith("session-"))
        assertTrue(File(recorder.filePath + SessionRecordingConstants.PARTIAL_EXTENSION).exists())
        assertFalse(File(recorder.filePath).exists())

        val frameA = byteArrayOf(10, 11, 12, 13, 14)
        val frameB = byteArrayOf(20, 21, 22, 23)
        val frameC = byteArrayOf(30, 31)
        assertEquals(
            SessionRecordingWriteStatus.Written,
            recorder.writeFrame(frame(320, 180, frameA, 1)).status,
        )
        elapsed = 100
        assertEquals(
            SessionRecordingWriteStatus.Written,
            recorder.writeFrame(frame(640, 360, frameB, 2)).status,
        )
        elapsed = 250
        assertEquals(
            SessionRecordingWriteStatus.Written,
            recorder.writeFrame(frame(320, 180, frameC, 3)).status,
        )
        assertEquals(3, recorder.frameCount)

        elapsed = 1200
        val result = recorder.stop()

        assertTrue(result.saved, result.errorMessage)
        assertEquals(recorder.filePath, result.filePath)
        assertEquals(3, result.frameCount)
        assertEquals(1200L, result.durationMs)
        assertTrue(File(result.filePath).exists())
        assertEquals(File(result.filePath).length(), result.sizeBytes)
        assertFalse(File(result.filePath + SessionRecordingConstants.PARTIAL_EXTENSION).exists())
        assertFalse(recorder.isRecording)

        // Verify the raw container header/magic matches the Windows .drishtirec format.
        val raw = File(result.filePath).readBytes()
        assertContentEquals(SessionRecordingConstants.MAGIC, raw.copyOfRange(0, 8))
        assertEquals(SessionRecordingConstants.RECORD_METADATA.toByte(), raw[8])
        val metadataJson = String(raw, 13, raw.size - 13, Charsets.UTF_8)
        assertTrue(metadataJson.startsWith("{\"format\":1,\"appVersion\":\"0.1.0-test\""))
        assertTrue(metadataJson.contains("\"hostName\":\"Office PC\""))
        assertTrue(metadataJson.contains("\"startedUtc\":\""))

        val recording = SessionRecordingFile.open(result.filePath)
        assertEquals("Office PC", recording.metadata.hostName)
        assertEquals("0.1.0-test", recording.metadata.appVersion)
        assertEquals(SessionRecordingConstants.FORMAT_VERSION, recording.metadata.format)
        assertEquals(startedUtcMs, recording.metadata.startedUtcMs)
        assertEquals(1200L, recording.durationMs)
        assertEquals(3, recording.frames.size)
        assertTrue(recording.endedUtcMs >= startedUtcMs)
        assertEquals(File(result.filePath).length(), recording.sizeBytes)
        assertEquals(listOf(0L, 100L, 250L), recording.frames.map { it.timestampMs })
        assertEquals(listOf(320, 640, 320), recording.frames.map { it.width })
        assertEquals(listOf(180, 360, 180), recording.frames.map { it.height })
        assertContentEquals(frameA, recording.readFrameData(0))
        assertContentEquals(frameB, recording.readFrameData(1))
        assertContentEquals(frameC, recording.readFrameData(2))
        assertFailsWith<IllegalArgumentException> { recording.readFrameData(3) }

        // Stopping twice returns the same finalized result.
        val secondStop = recorder.stop()
        assertTrue(secondStop.saved)
        assertEquals(result.filePath, secondStop.filePath)
        assertEquals(3, secondStop.frameCount)
        recorder.close()

        val summary = SessionRecordingFile.tryReadSummary(result.filePath)
        assertNotNull(summary)
        assertEquals(File(result.filePath).name, summary.fileName)
        assertEquals("Office PC", summary.hostName)
        assertEquals(startedUtcMs, summary.startedUtcMs)
        assertEquals(result.sizeBytes, summary.sizeBytes)
    }

    @Test
    fun recorderNoFramesRemovesPartialAndReportsNotSaved() = withTempDir { root ->
        var elapsed = 0L
        val recorder = SessionRecorder.start(
            hostName = "Empty PC",
            destinationDirectory = root.path,
            appVersion = "0.1.0-test",
            elapsedMilliseconds = { elapsed },
        )
        elapsed = 75
        val result = recorder.stop()

        assertFalse(result.saved)
        assertNull(result.errorMessage)
        assertEquals(0, result.frameCount)
        assertEquals(75L, result.durationMs)
        assertEquals("", result.filePath)
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun recorderRejectsInvalidFramesWhileStayingActive() = withTempDir { root ->
        val recorder = SessionRecorder.start(
            hostName = "PC",
            destinationDirectory = root.path,
            appVersion = "0.1.0-test",
        )
        val empty = recorder.writeFrame(frame(320, 180, ByteArray(0)))
        assertEquals(SessionRecordingWriteStatus.Failed, empty.status)
        assertTrue(empty.errorMessage.orEmpty().contains("could not be recorded"))
        assertEquals(
            SessionRecordingWriteStatus.Failed,
            recorder.writeFrame(frame(0, 180, byteArrayOf(1))).status,
        )
        assertEquals(
            SessionRecordingWriteStatus.Failed,
            recorder.writeFrame(frame(320, 0, byteArrayOf(1))).status,
        )
        assertEquals(0, recorder.frameCount)
        assertTrue(recorder.isRecording)

        assertEquals(
            SessionRecordingWriteStatus.Written,
            recorder.writeFrame(frame(320, 180, byteArrayOf(9, 8, 7))).status,
        )
        val result = recorder.stop()
        assertTrue(result.saved, result.errorMessage)
        assertEquals(1, result.frameCount)
    }

    @Test
    fun recorderUsesUniqueNamesAndExplicitExtension() = withTempDir { root ->
        val startedUtcMs = Instant.parse("2026-12-26T10:00:00Z").toEpochMilli()
        val first = SessionRecorder.start(
            hostName = "PC",
            destinationDirectory = root.path,
            appVersion = "0.1.0-test",
            startedUtcMs = startedUtcMs,
        )
        assertEquals(
            SessionRecordingWriteStatus.Written,
            first.writeFrame(frame(320, 180, byteArrayOf(1))).status,
        )
        val firstResult = first.stop()
        assertTrue(firstResult.saved)

        val second = SessionRecorder.start(
            hostName = "PC",
            destinationDirectory = root.path,
            appVersion = "0.1.0-test",
            startedUtcMs = startedUtcMs,
        )
        assertEquals(
            SessionRecordingWriteStatus.Written,
            second.writeFrame(frame(320, 180, byteArrayOf(2))).status,
        )
        val secondResult = second.stop()
        assertTrue(secondResult.saved)
        assertTrue(firstResult.filePath != secondResult.filePath)
        assertTrue(secondResult.filePath.endsWith("-2" + SessionRecordingConstants.FILE_EXTENSION))

        assertEquals("clip.drishtirec", SessionRecorder.ensureExtension("clip"))
        assertEquals("clip.DRISHTIREC", SessionRecorder.ensureExtension("clip.DRISHTIREC"))
        val explicitPath = File(root, "custom-name").path
        val explicitRecorder = SessionRecorder.start(
            hostName = "PC",
            destinationDirectory = root.path,
            appVersion = "0.1.0-test",
            startedUtcMs = startedUtcMs,
            filePath = SessionRecorder.ensureExtension(explicitPath),
        )
        assertEquals(explicitPath + SessionRecordingConstants.FILE_EXTENSION, explicitRecorder.filePath)
        assertEquals(
            SessionRecordingWriteStatus.Written,
            explicitRecorder.writeFrame(frame(320, 180, byteArrayOf(3))).status,
        )
        assertTrue(explicitRecorder.stop().saved)
        assertTrue(File(explicitPath + SessionRecordingConstants.FILE_EXTENSION).exists())

        assertFailsWith<IOException> {
            SessionRecorder.start(
                hostName = "PC",
                destinationDirectory = root.path,
                appVersion = "0.1.0-test",
                startedUtcMs = startedUtcMs,
                filePath = explicitPath + SessionRecordingConstants.FILE_EXTENSION,
            )
        }
        assertFalse(
            File(explicitPath + SessionRecordingConstants.FILE_EXTENSION + ".part").exists(),
        )
    }

    @Test
    fun recorderDisposeFinalizesActiveRecording() = withTempDir { root ->
        var elapsed = 0L
        val recorder = SessionRecorder.start(
            hostName = "PC",
            destinationDirectory = root.path,
            appVersion = "0.1.0-test",
            elapsedMilliseconds = { elapsed },
        )
        assertEquals(
            SessionRecordingWriteStatus.Written,
            recorder.writeFrame(frame(320, 180, byteArrayOf(1, 2))).status,
        )
        elapsed = 300
        val path = recorder.filePath
        recorder.close()

        assertFalse(recorder.isRecording)
        assertTrue(File(path).exists())
        assertFalse(File(path + ".part").exists())
        val recording = SessionRecordingFile.open(path)
        assertEquals(1, recording.frames.size)
        assertEquals(300L, recording.durationMs)
    }

    private fun writeRawHeader(path: File, metadataJson: String) {
        val json = metadataJson.toByteArray(Charsets.UTF_8)
        val out = File(path.path).outputStream()
        out.use { stream ->
            stream.write(SessionRecordingConstants.MAGIC)
            stream.write(SessionRecordingConstants.RECORD_METADATA)
            stream.write(json.size and 0xFF)
            stream.write((json.size ushr 8) and 0xFF)
            stream.write((json.size ushr 16) and 0xFF)
            stream.write((json.size ushr 24) and 0xFF)
            stream.write(json)
            stream.write(SessionRecordingConstants.RECORD_FOOTER)
            val ended = System.currentTimeMillis()
            for (shift in 0 until 64 step 8) {
                stream.write(((ended ushr shift) and 0xFF).toInt())
            }
            for (shift in 0 until 64 step 8) {
                stream.write(0)
            }
            stream.write(0)
            stream.write(0)
            stream.write(0)
            stream.write(0)
        }
    }

    @Test
    fun readerRejectsCorruptTruncatedAndUnsupportedFiles() = withTempDir { root ->
        val validPath = createSampleRecording(root)
        val valid = File(validPath).readBytes()

        val garbagePath = File(root, "garbage" + SessionRecordingConstants.FILE_EXTENSION)
        garbagePath.writeText("this is not a recording")
        assertFailsWith<InvalidRecordingException> { SessionRecordingFile.open(garbagePath.path) }
        assertNull(SessionRecordingFile.tryReadSummary(garbagePath.path))

        val emptyPath = File(root, "empty" + SessionRecordingConstants.FILE_EXTENSION)
        emptyPath.writeBytes(ByteArray(0))
        assertFailsWith<InvalidRecordingException> { SessionRecordingFile.open(emptyPath.path) }

        val badMagic = valid.copyOf()
        badMagic[0] = 'X'.code.toByte()
        val badMagicPath = File(root, "bad-magic" + SessionRecordingConstants.FILE_EXTENSION)
        badMagicPath.writeBytes(badMagic)
        val badMagicError = assertFailsWith<InvalidRecordingException> {
            SessionRecordingFile.open(badMagicPath.path)
        }
        assertTrue(badMagicError.message.orEmpty().contains("not a Drishti Remote recording"))
        assertNull(SessionRecordingFile.tryReadSummary(badMagicPath.path))

        val truncatedPath = File(root, "truncated" + SessionRecordingConstants.FILE_EXTENSION)
        truncatedPath.writeBytes(valid.copyOfRange(0, valid.size - 5))
        val truncatedError = assertFailsWith<InvalidRecordingException> {
            SessionRecordingFile.open(truncatedPath.path)
        }
        assertTrue(truncatedError.message.orEmpty().contains("incomplete or damaged"))

        val badCount = valid.copyOf()
        badCount[badCount.size - 4] = 99
        val badCountPath = File(root, "bad-count" + SessionRecordingConstants.FILE_EXTENSION)
        badCountPath.writeBytes(badCount)
        val badCountError = assertFailsWith<InvalidRecordingException> {
            SessionRecordingFile.open(badCountPath.path)
        }
        assertTrue(badCountError.message.orEmpty().contains("footer is not valid"))

        val trailingPath = File(root, "trailing" + SessionRecordingConstants.FILE_EXTENSION)
        trailingPath.writeBytes(valid + byteArrayOf(0))
        val trailingError = assertFailsWith<InvalidRecordingException> {
            SessionRecordingFile.open(trailingPath.path)
        }
        assertTrue(trailingError.message.orEmpty().contains("trailing data"))

        val unsupportedPath = File(root, "unsupported" + SessionRecordingConstants.FILE_EXTENSION)
        writeRawHeader(
            unsupportedPath,
            "{\"format\":99,\"hostName\":\"PC\",\"startedUtc\":\"2026-12-26T10:00:00Z\"}",
        )
        val unsupportedError = assertFailsWith<InvalidRecordingException> {
            SessionRecordingFile.open(unsupportedPath.path)
        }
        assertTrue(unsupportedError.message.orEmpty().contains("unsupported version"))
        assertNull(SessionRecordingFile.tryReadSummary(unsupportedPath.path))

        val badJsonPath = File(root, "bad-json" + SessionRecordingConstants.FILE_EXTENSION)
        writeRawHeader(badJsonPath, "{not json")
        val badJsonError = assertFailsWith<InvalidRecordingException> {
            SessionRecordingFile.open(badJsonPath.path)
        }
        assertTrue(badJsonError.message.orEmpty().contains("metadata is not valid"))

        assertFailsWith<FileNotFoundException> {
            SessionRecordingFile.open(File(root, "missing.drishtirec").path)
        }
    }

    @Test
    fun readerAcceptsWindowsOffsetTimestampMetadata() = withTempDir { root ->
        val path = File(root, "windows-offset.drishtirec")
        writeRawHeader(
            path,
            "{\"format\":1,\"appVersion\":\"1.0.0\",\"hostName\":\" Studio PC \"," +
                "\"startedUtc\":\"2026-12-26T10:00:00+00:00\"}",
        )

        val recording = SessionRecordingFile.open(path.path)
        assertEquals("Studio PC", recording.metadata.hostName)
        assertEquals("1.0.0", recording.metadata.appVersion)
        assertEquals(Instant.parse("2026-12-26T10:00:00Z").toEpochMilli(), recording.metadata.startedUtcMs)
        assertEquals(0, recording.frames.size)
        assertEquals(0L, recording.durationMs)

        val summary = SessionRecordingFile.tryReadSummary(path.path)
        assertNotNull(summary)
        assertEquals("Studio PC", summary.hostName)
        assertEquals(Instant.parse("2026-12-26T10:00:00Z").toEpochMilli(), summary.startedUtcMs)
    }
}
