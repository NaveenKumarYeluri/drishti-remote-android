package dev.drishti.remote.recording

import dev.drishti.core.protocol.VideoFramePacket
import dev.drishti.core.recording.SessionRecorder
import dev.drishti.core.recording.SessionRecordingFile
import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingPlaybackTests {
    private inline fun withTempDir(block: (File) -> Unit) {
        val root = Files.createTempDirectory("drishti-app-recording-test").toFile()
        try {
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun frame(width: Int, height: Int, byte: Byte = 1) = VideoFramePacket(
        width = width,
        height = height,
        data = byteArrayOf(byte),
        frameId = 1,
    )

    private fun writeSample(
        directory: File,
        fileName: String = "sample.drishtirec",
        hostName: String = "Office PC",
    ): String {
        var elapsed = 0L
        val startedUtcMs = Instant.parse("2026-12-26T10:00:00Z").toEpochMilli()
        val recorder = SessionRecorder.start(
            hostName = hostName,
            destinationDirectory = directory.path,
            appVersion = "0.1.0",
            startedUtcMs = startedUtcMs,
            elapsedMilliseconds = { elapsed },
            filePath = File(directory, fileName).path,
        )
        recorder.writeFrame(frame(640, 360, 1))
        elapsed = 500
        recorder.writeFrame(frame(1280, 720, 2))
        elapsed = 1500
        recorder.writeFrame(frame(1280, 720, 3))
        elapsed = 2000
        val result = recorder.stop()
        assertTrue(result.saved)
        return result.filePath
    }

    @Test
    fun initialPlaybackShowsMetadataAndFirstFrame(): Unit = withTempDir { dir ->
        val path = writeSample(dir)
        val recording = SessionRecordingFile.open(path)
        val playback = RecordingPlayback(recording)
        assertEquals("Recording \u2014 sample.drishtirec", playback.windowTitle)
        assertEquals("Office PC", playback.headerTitle)
        assertEquals(3, recording.frames.size)
        assertEquals(2000.0, playback.durationMs, 0.0)
        assertEquals("0:00 / 0:02", playback.positionText)
        assertEquals("Play", playback.playPauseButtonText)
        assertEquals("640\u00D7360", playback.frameInfoText)
        assertEquals(0, playback.currentFrameIndex)
        assertFalse(playback.isPlaying)
        assertTrue(playback.hasFrames)
        assertTrue(playback.headerSubtitle.endsWith("3 frames \u2022 0:02"))
    }

    @Test
    fun headerFallsBackWhenHostNameBlank(): Unit = withTempDir { dir ->
        val path = writeSample(dir, hostName = "")
        val playback = RecordingPlayback(SessionRecordingFile.open(path))
        assertEquals("Session recording", playback.headerTitle)
    }

    @Test
    fun advanceStopsAtEndAndPlayRestartsFromZero(): Unit = withTempDir { dir ->
        val path = writeSample(dir)
        val playback = RecordingPlayback(SessionRecordingFile.open(path))
        playback.togglePlay()
        assertTrue(playback.isPlaying)
        assertEquals("Pause", playback.playPauseButtonText)
        playback.advance(600.0)
        assertEquals(600.0, playback.positionMs, 0.0)
        assertEquals(1, playback.currentFrameIndex)
        assertEquals("1280\u00D7720", playback.frameInfoText)
        playback.advance(5000.0)
        assertEquals(2000.0, playback.positionMs, 0.0)
        assertFalse(playback.isPlaying)
        assertEquals("Play", playback.playPauseButtonText)
        assertEquals(2, playback.currentFrameIndex)
        playback.togglePlay()
        assertEquals(0.0, playback.positionMs, 0.0)
        assertEquals(0, playback.currentFrameIndex)
        assertTrue(playback.isPlaying)
    }

    @Test
    fun seekClampsAndIgnoresNonFiniteValues(): Unit = withTempDir { dir ->
        val path = writeSample(dir)
        val playback = RecordingPlayback(SessionRecordingFile.open(path))
        playback.seekTo(1000.0)
        assertEquals(1000.0, playback.positionMs, 0.0)
        assertEquals(1, playback.currentFrameIndex)
        playback.seekTo(5000.0)
        assertEquals(2000.0, playback.positionMs, 0.0)
        assertEquals(2, playback.currentFrameIndex)
        playback.seekTo(-50.0)
        assertEquals(0.0, playback.positionMs, 0.0)
        assertEquals(0, playback.currentFrameIndex)
        playback.seekTo(900.0)
        playback.seekTo(Double.NaN)
        assertEquals(0.0, playback.positionMs, 0.0)
        playback.seekTo(Double.POSITIVE_INFINITY)
        assertEquals(0.0, playback.positionMs, 0.0)
        assertEquals("0:00 / 0:02", playback.positionText)
    }

    @Test
    fun formatTimeRoundsDownAndPadsSeconds(): Unit = withTempDir { _ ->
        assertEquals("0:00", RecordingPlayback.formatTime(0.0))
        assertEquals("0:00", RecordingPlayback.formatTime(999.0))
        assertEquals("0:09", RecordingPlayback.formatTime(9_999.0))
        assertEquals("1:01", RecordingPlayback.formatTime(61_999.0))
        assertEquals("10:00", RecordingPlayback.formatTime(600_000.0))
    }

    @Test
    fun recordingsListSortsNewestFirstAndSkipsInvalidFiles(): Unit = withTempDir { dir ->
        val first = writeSample(dir, "session-b.drishtirec")
        val second = writeSample(dir, "session-a.drishtirec")
        File(dir, "notes.txt").writeText("not a recording")
        File(dir, "broken.drishtirec").writeText("DRIREC01bad")
        val page = RecordingsList.load(dir)
        val rows = page.items
        assertEquals(2, page.totalCount)
        assertEquals(2, rows.size)
        assertTrue(rows.any { it.filePath == first })
        assertTrue(rows.any { it.filePath == second })
        assertTrue(rows.all { it.detailText.contains("\u2022") })
        assertNotNull(rows.first().startedText)

        val limited = RecordingsList.load(dir, limit = 1)
        assertEquals(1, limited.items.size)
        assertEquals(2, limited.totalCount)
    }

    @Test
    fun recordingsListHandlesMissingDirectory(): Unit = withTempDir { dir ->
        val missing = File(dir, "missing")
        assertTrue(RecordingsList.load(missing).items.isEmpty())
    }

    @Test
    fun managerStartStopSavesRecordingAndEmitsNotices(): Unit = runTest {
        withTempDir { dir ->
            var elapsed = 0L
            val infos = mutableListOf<String>()
            val warns = mutableListOf<String>()
            val manager = SessionRecordingManager(
                recordingsDirectory = dir,
                appVersion = "0.1.0",
                ioDispatcher = Dispatchers.Unconfined,
                elapsedMilliseconds = { elapsed },
                logInfo = { infos.add(it) },
                logWarn = { warns.add(it) },
            )
            assertFalse(manager.state.value.canRecord)
            assertFalse(manager.start())

            manager.onConnected("Office PC")
            assertTrue(manager.state.value.canRecord)
            assertFalse(manager.state.value.isRecording)
            assertEquals("Record", manager.state.value.buttonText)
            assertTrue(manager.start())

            val started = manager.state.value
            assertTrue(started.isRecording)
            assertEquals("Stop recording", started.buttonText)
            assertTrue(started.path.endsWith(".drishtirec"))
            assertEquals("REC 00:00", started.indicatorText)

            elapsed = 65_000
            manager.refreshIndicator()
            assertEquals("REC 01:05", manager.state.value.indicatorText)

            // Non-JPEG and invalid frames are ignored without stopping the recording.
            manager.recordFrame(frame(640, 360).copy(format = 1))
            manager.recordFrame(frame(0, 360))
            assertTrue(manager.state.value.isRecording)

            manager.recordFrame(frame(640, 360))
            elapsed = 1200
            manager.recordFrame(frame(1280, 720, 2))
            manager.stop()
            assertFalse(manager.state.value.isRecording)
            assertEquals("Record", manager.state.value.buttonText)
            manager.endSession()

            val finalState = manager.state.value
            assertFalse(finalState.canRecord)
            assertTrue(finalState.lastRecordingPath.endsWith(".drishtirec"))
            assertEquals(finalState.lastRecordingPath, finalState.path)
            val recording = SessionRecordingFile.open(finalState.lastRecordingPath)
            assertEquals("Office PC", recording.metadata.hostName)
            assertEquals(2, recording.frames.size)
            assertTrue(infos.contains("Recording started."))
            assertTrue(infos.any { it.startsWith("Recording saved (2 frames)") })
            assertTrue(warns.isEmpty())
            manager.dispose()
        }
    }

    @Test
    fun managerEndSessionStopsActiveRecording(): Unit = runTest {
        withTempDir { dir ->
            val manager = SessionRecordingManager(
                recordingsDirectory = dir,
                appVersion = "0.1.0",
                ioDispatcher = Dispatchers.Unconfined,
                elapsedMilliseconds = { 0L },
                logInfo = {},
                logWarn = {},
            )
            manager.onConnected("PC")
            assertTrue(manager.start())
            manager.recordFrame(frame(320, 180))
            manager.endSession()
            val state = manager.state.value
            assertFalse(state.isRecording)
            assertFalse(state.canRecord)
            assertTrue(state.lastRecordingPath.endsWith(".drishtirec"))
            assertEquals(1, SessionRecordingFile.open(state.lastRecordingPath).frames.size)
            manager.dispose()
        }
    }

    @Test
    fun managerDisposeFinalizesRecordingAndIsIdempotent(): Unit = runTest {
        withTempDir { dir ->
            val manager = SessionRecordingManager(
                recordingsDirectory = dir,
                appVersion = "0.1.0",
                ioDispatcher = Dispatchers.Unconfined,
                elapsedMilliseconds = { 0L },
                logInfo = {},
                logWarn = {},
            )
            manager.onConnected("PC")
            assertTrue(manager.start())
            manager.recordFrame(frame(320, 180))
            val path = manager.state.value.path
            manager.dispose()
            manager.dispose()
            assertFalse(manager.state.value.isRecording)
            assertTrue(File(path).exists())
            assertFalse(File("$path.part").exists())
        }
    }

    @Test
    fun managerStartFailureReportsFriendlyNotice(): Unit = runTest {
        withTempDir { dir ->
            val notADirectory = File(dir, "blocker")
            notADirectory.writeText("x")
            val warns = mutableListOf<String>()
            val manager = SessionRecordingManager(
                recordingsDirectory = File(notADirectory, "child"),
                appVersion = "0.1.0",
                ioDispatcher = Dispatchers.Unconfined,
                elapsedMilliseconds = { 0L },
                logInfo = {},
                logWarn = { warns.add(it) },
            )
            manager.onConnected("PC")
            assertFalse(manager.start())
            assertFalse(manager.state.value.isRecording)
            assertEquals("", manager.state.value.path)
            assertTrue(warns.contains("Could not start recording."))
            manager.dispose()
        }
    }

    @Test
    fun managerStopsWithNoFramesAndDeletesPartial(): Unit = runTest {
        withTempDir { dir ->
            val infos = mutableListOf<String>()
            val manager = SessionRecordingManager(
                recordingsDirectory = dir,
                appVersion = "0.1.0",
                ioDispatcher = Dispatchers.Unconfined,
                elapsedMilliseconds = { 0L },
                logInfo = { infos.add(it) },
                logWarn = {},
            )
            manager.onConnected("PC")
            assertTrue(manager.start())
            val path = manager.state.value.path
            manager.stop()
            manager.endSession()
            assertFalse(File(path).exists())
            assertFalse(File("$path.part").exists())
            assertEquals("", manager.state.value.lastRecordingPath)
            assertTrue(infos.contains("Recording stopped with no frames."))
            manager.dispose()
        }
    }
}
