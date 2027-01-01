package dev.drishti.remote.ui

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import dev.drishti.core.protocol.VideoFramePacket
import dev.drishti.core.recording.SessionRecorder
import dev.drishti.remote.data.SettingsStore
import dev.drishti.remote.recording.RecordingMp4ExportCancelledException
import dev.drishti.remote.recording.RecordingMp4ExportOptions
import dev.drishti.remote.recording.RecordingMp4ExportRunner
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
private class RecordingTestDataStore : DataStore<Preferences> {
    private val state = MutableStateFlow(emptyPreferences())
    override val data: Flow<Preferences> = state
    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val updated = transform(state.value)
        state.value = updated
        return updated
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelRecordingsTests {
    private fun createSample(directory: File, fileName: String, hostName: String = "Office PC"): String {
        val recorder = SessionRecorder.start(
            hostName = hostName,
            destinationDirectory = directory.path,
            appVersion = "0.1.0",
            startedUtcMs = Instant.parse("2026-12-26T10:00:00Z").toEpochMilli(),
            elapsedMilliseconds = { 500L },
            filePath = File(directory, fileName).path,
        )
        recorder.writeFrame(
            VideoFramePacket(width = 320, height = 180, data = byteArrayOf(1, 2, 3)),
        )
        val result = recorder.stop()
        assertTrue(result.saved)
        return result.filePath
    }

    @Test
    fun refreshListsValidRecordingsAndClearsStatus(): Unit = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val root = Files.createTempDirectory("drishti-settings-recordings").toFile()
        try {
            val recordingsDir = File(root, "Recordings").apply { mkdirs() }
            val valid = createSample(recordingsDir, "session-1.drishtirec")
            File(recordingsDir, "broken.drishtirec").writeText("nope")
            val viewModel = SettingsViewModel(
                store = SettingsStore(RecordingTestDataStore()),
                recordingsDirectory = recordingsDir,
                recordingsDispatcher = dispatcher,
            )
            assertEquals(recordingsDir.path, viewModel.recordingsState.value.directoryPath)
            viewModel.refreshRecordings()
            advanceUntilIdle()
            val state = viewModel.recordingsState.value
            assertEquals(recordingsDir.path, state.directoryPath)
            assertEquals(1, state.items.size)
            assertEquals(valid, state.items.first().filePath)
            assertTrue(state.items.first().detailText.startsWith("Office PC"))
            assertFalse(state.hasStatus)
            assertFalse(state.isStatusError)

            viewModel.reportPlaybackError("The file is not a Drishti Remote recording.")
            assertEquals("The file is not a Drishti Remote recording.", viewModel.recordingsState.value.statusMessage)
            assertTrue(viewModel.recordingsState.value.isStatusError)

            viewModel.refreshRecordings()
            advanceUntilIdle()
            assertFalse(viewModel.recordingsState.value.hasStatus)
            advanceUntilIdle()
        } finally {
            Dispatchers.resetMain()
            root.deleteRecursively()
        }
    }

    @Test
    fun openRecordingReportsInvalidFileAndReturnsValidRecording(): Unit = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val root = Files.createTempDirectory("drishti-settings-open").toFile()
        try {
            val bad = File(root, "bad.drishtirec").apply { writeText("NOTREC01broken") }
            val valid = createSample(root, "good.drishtirec")
            val viewModel = SettingsViewModel(
                store = SettingsStore(RecordingTestDataStore()),
                recordingsDirectory = root,
                recordingsDispatcher = dispatcher,
            )

            assertNull(viewModel.openRecording(bad.path))
            val errorState = viewModel.recordingsState.value
            assertTrue(errorState.isStatusError)
            assertEquals("The file is not a Drishti Remote recording.", errorState.statusMessage)

            assertNull(viewModel.openRecording(File(root, "missing.drishtirec").path))
            assertTrue(viewModel.recordingsState.value.isStatusError)
            assertEquals("Could not open the recording file.", viewModel.recordingsState.value.statusMessage)

            val opened = viewModel.openRecording(valid)
            assertNotNull(opened)
            assertEquals("Office PC", opened?.metadata?.hostName)
            assertEquals(1, opened?.frames?.size)
            advanceUntilIdle()
        } finally {
            Dispatchers.resetMain()
            root.deleteRecursively()
        }
    }

    @Test
    fun deleteRecordingRemovesFileInsideFolderAndRejectsOutsidePaths(): Unit = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val root = Files.createTempDirectory("drishti-settings-delete").toFile()
        try {
            val recordingsDir = File(root, "Recordings").apply { mkdirs() }
            val valid = createSample(recordingsDir, "session-delete.drishtirec")
            val outside = createSample(root, "outside.drishtirec")
            val viewModel = SettingsViewModel(
                store = SettingsStore(RecordingTestDataStore()),
                recordingsDirectory = recordingsDir,
                recordingsDispatcher = dispatcher,
            )
            viewModel.refreshRecordings()
            advanceUntilIdle()
            assertEquals(1, viewModel.recordingsState.value.items.size)

            viewModel.deleteRecording(outside)
            advanceUntilIdle()
            assertTrue(File(outside).exists())
            assertEquals("Could not delete the recording.", viewModel.recordingsState.value.statusMessage)
            assertTrue(viewModel.recordingsState.value.isStatusError)

            viewModel.refreshRecordings()
            advanceUntilIdle()
            viewModel.deleteRecording(valid)
            advanceUntilIdle()
            assertFalse(File(valid).exists())
            assertTrue(viewModel.recordingsState.value.items.isEmpty())
            assertEquals("Recording deleted.", viewModel.recordingsState.value.statusMessage)
            assertFalse(viewModel.recordingsState.value.isStatusError)

            viewModel.deleteRecording(valid)
            advanceUntilIdle()
            assertEquals("Could not delete the recording.", viewModel.recordingsState.value.statusMessage)
            assertTrue(viewModel.recordingsState.value.isStatusError)
            advanceUntilIdle()
        } finally {
            Dispatchers.resetMain()
            root.deleteRecursively()
        }
    }

    @Test
    fun exportRecordingMp4WritesFileAndUpdatesStatus(): Unit = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val root = Files.createTempDirectory("drishti-settings-mp4-success").toFile()
        try {
            val recordingsDir = File(root, "Recordings").apply { mkdirs() }
            val valid = createSample(recordingsDir, "session-export.drishtirec")
            val output = File(root, "exported.mp4")
            var capturedPath = ""
            var capturedOptions: RecordingMp4ExportOptions? = null
            val progressSeen = ArrayList<Int>()
            val runner = RecordingMp4ExportRunner { recordingPath, outputFile, options, onProgress, isCancelled ->
                capturedPath = recordingPath
                capturedOptions = options
                assertFalse(isCancelled())
                onProgress(25)
                progressSeen.add(25)
                onProgress(100)
                progressSeen.add(100)
                outputFile.writeBytes(byteArrayOf(1, 2, 3, 4))
            }
            val viewModel = SettingsViewModel(
                store = SettingsStore(RecordingTestDataStore()),
                recordingsDirectory = recordingsDir,
                recordingsDispatcher = dispatcher,
                mp4Exporter = runner,
            )

            viewModel.exportRecordingMp4(valid, output)
            advanceUntilIdle()

            assertEquals(valid, capturedPath)
            assertEquals(RecordingMp4ExportOptions(), capturedOptions)
            assertEquals(listOf(25, 100), progressSeen)
            assertTrue(output.exists())
            assertTrue(output.readBytes().contentEquals(byteArrayOf(1, 2, 3, 4)))
            val state = viewModel.recordingsState.value
            assertEquals("Exported MP4.", state.statusMessage)
            assertFalse(state.isStatusError)
            assertFalse(state.isExporting)
            assertEquals("", state.exportingPath)
            assertEquals(0, state.exportProgressPercent)
        } finally {
            Dispatchers.resetMain()
            root.deleteRecursively()
        }
    }

    @Test
    fun exportRecordingMp4ReportsFailuresCancellationAndRejectsOutsidePaths(): Unit = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val root = Files.createTempDirectory("drishti-settings-mp4-fail").toFile()
        try {
            val recordingsDir = File(root, "Recordings").apply { mkdirs() }
            val valid = createSample(recordingsDir, "session-error.drishtirec")
            val outside = createSample(root, "outside.drishtirec")
            var mode = "fail"
            var runnerCalls = 0
            val runner = RecordingMp4ExportRunner { _, _, _, onProgress, _ ->
                runnerCalls++
                when (mode) {
                    "fail" -> throw IOException("disk full")
                    "cancel" -> {
                        onProgress(50)
                        throw RecordingMp4ExportCancelledException()
                    }
                    else -> Unit
                }
            }
            val viewModel = SettingsViewModel(
                store = SettingsStore(RecordingTestDataStore()),
                recordingsDirectory = recordingsDir,
                recordingsDispatcher = dispatcher,
                mp4Exporter = runner,
            )

            val outsideOutput = File(root, "outside.mp4")
            viewModel.exportRecordingMp4(outside, outsideOutput)
            advanceUntilIdle()
            assertEquals(0, runnerCalls)
            assertFalse(outsideOutput.exists())
            assertEquals("Could not export the recording.", viewModel.recordingsState.value.statusMessage)
            assertTrue(viewModel.recordingsState.value.isStatusError)

            val failedOutput = File(root, "failed.mp4")
            viewModel.exportRecordingMp4(valid, failedOutput)
            advanceUntilIdle()
            assertEquals(1, runnerCalls)
            assertFalse(failedOutput.exists())
            assertEquals("Could not export MP4.", viewModel.recordingsState.value.statusMessage)
            assertTrue(viewModel.recordingsState.value.isStatusError)
            assertFalse(viewModel.recordingsState.value.isExporting)

            mode = "cancel"
            val canceledOutput = File(root, "canceled.mp4")
            viewModel.exportRecordingMp4(valid, canceledOutput)
            advanceUntilIdle()
            assertEquals(2, runnerCalls)
            assertFalse(canceledOutput.exists())
            assertEquals("Export canceled.", viewModel.recordingsState.value.statusMessage)
            assertFalse(viewModel.recordingsState.value.isStatusError)
            assertFalse(viewModel.recordingsState.value.isExporting)

            val holder = arrayOfNulls<SettingsViewModel>(1)
            val cancelFlagRunner = RecordingMp4ExportRunner { _, _, _, onProgress, isCancelled ->
                onProgress(30)
                holder[0]?.cancelRecordingExport()
                if (!isCancelled()) {
                    throw IllegalStateException("Cancel flag was not propagated to the exporter.")
                }
                throw RecordingMp4ExportCancelledException()
            }
            val cancelViewModel = SettingsViewModel(
                store = SettingsStore(RecordingTestDataStore()),
                recordingsDirectory = recordingsDir,
                recordingsDispatcher = dispatcher,
                mp4Exporter = cancelFlagRunner,
            )
            holder[0] = cancelViewModel
            cancelViewModel.exportRecordingMp4(valid, File(root, "flag-canceled.mp4"))
            advanceUntilIdle()
            assertEquals("Export canceled.", cancelViewModel.recordingsState.value.statusMessage)
            assertFalse(cancelViewModel.recordingsState.value.isStatusError)
            assertFalse(cancelViewModel.recordingsState.value.isExporting)
        } finally {
            Dispatchers.resetMain()
            root.deleteRecursively()
        }
    }

    @Test
    fun exportRecordingMp4PassesSelectedTimingAndResolutionOptions(): Unit = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val root = Files.createTempDirectory("drishti-settings-mp4-options").toFile()
        try {
            val recordingsDir = File(root, "Recordings").apply { mkdirs() }
            val valid = createSample(recordingsDir, "session-options.drishtirec")
            var captured: RecordingMp4ExportOptions? = null
            val runner = RecordingMp4ExportRunner { _, outputFile, options, _, _ ->
                captured = options
                outputFile.writeBytes(byteArrayOf(9))
            }
            val viewModel = SettingsViewModel(
                store = SettingsStore(RecordingTestDataStore()),
                recordingsDirectory = recordingsDir,
                recordingsDispatcher = dispatcher,
                mp4Exporter = runner,
            )
            val options = RecordingMp4ExportOptions(variableFrameRate = false, maxDimension = 720)
            viewModel.exportRecordingMp4(valid, File(root, "options.mp4"), options)
            advanceUntilIdle()
            assertEquals(options, captured)
            assertEquals(720, captured?.normalizedMaxDimension)
            assertEquals("Exported MP4.", viewModel.recordingsState.value.statusMessage)
        } finally {
            Dispatchers.resetMain()
            root.deleteRecursively()
        }
    }

    @Test
    fun ensureRecordingsDirectoryCreatesFolder(): Unit = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val root = Files.createTempDirectory("drishti-settings-ensure").toFile()
        try {
            val target = File(File(root, "Movies"), "Recordings")
            val viewModel = SettingsViewModel(
                store = SettingsStore(RecordingTestDataStore()),
                recordingsDirectory = target,
                recordingsDispatcher = dispatcher,
            )
            assertFalse(target.exists())
            val ensured = viewModel.ensureRecordingsDirectory()
            assertEquals(target, ensured)
            assertTrue(target.isDirectory)
            advanceUntilIdle()
        } finally {
            Dispatchers.resetMain()
            root.deleteRecursively()
        }
    }
}
