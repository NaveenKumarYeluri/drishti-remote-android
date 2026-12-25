package dev.drishti.remote.recording

import dev.drishti.core.protocol.VideoFramePacket
import dev.drishti.core.recording.SessionRecorder
import dev.drishti.core.recording.SessionRecordingStopResult
import dev.drishti.core.recording.SessionRecordingWriteStatus
import dev.drishti.remote.BuildConfig
import dev.drishti.remote.logging.AppLog
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Viewer recording UI state mirroring the Windows viewer recording properties. */
data class RecordingUiState(
    val isRecording: Boolean = false,
    val canRecord: Boolean = false,
    val buttonText: String = "Record",
    val indicatorText: String = "",
    val path: String = "",
    val lastRecordingPath: String = "",
)

/**
 * Owns local session recording for the active viewer session. Recording is local-only (no host
 * notification or protocol change), captures video frames only, and works in view-only sessions.
 * Frames are written from the collector thread; finalization runs off the main thread.
 */
class SessionRecordingManager(
    private val recordingsDirectory: File,
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val elapsedMilliseconds: (() -> Long)? = null,
    private val logInfo: (String) -> Unit = { AppLog.info("Recording", it) },
    private val logWarn: (String) -> Unit = { AppLog.warn("Recording", it) },
) {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val _state = MutableStateFlow(RecordingUiState())
    val state: StateFlow<RecordingUiState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    @Volatile
    private var recorder: SessionRecorder? = null
    @Volatile
    private var disposed: Boolean = false
    @Volatile
    private var recordingLimitReached: Boolean = false

    private var connected: Boolean = false
    private var hostName: String = ""
    private var isRecording: Boolean = false
    private var recordingBusy: Boolean = false
    private var recordingPath: String = ""
    private var lastRecordingPath: String = ""
    private var recordingStopJob: Job? = null

    /** Marks a session connected and resets the per-session recording display state. */
    fun onConnected(hostName: String) {
        synchronized(lock) {
            if (disposed) return
            this.hostName = hostName
            connected = true
            recordingPath = ""
            recordingLimitReached = false
            publishLocked()
        }
    }

    /** Starts recording incoming video frames to a `.drishtirec` file. */
    fun start(filePath: String? = null): Boolean {
        var failed = false
        var startedPath = ""
        synchronized(lock) {
            if (disposed || !connected || recorder != null || recordingBusy) {
                return false
            }
            val created: SessionRecorder? = try {
                val explicitPath = if (filePath.isNullOrBlank()) {
                    null
                } else {
                    SessionRecorder.ensureExtension(File(filePath.trim()).absolutePath)
                }
                SessionRecorder.start(
                    hostName = hostName,
                    destinationDirectory = recordingsDirectory.path,
                    appVersion = appVersion,
                    elapsedMilliseconds = elapsedMilliseconds,
                    filePath = explicitPath,
                )
            } catch (_: Exception) {
                null
            }
            if (created == null) {
                recordingPath = ""
                recordingLimitReached = false
                failed = true
                publishLocked()
            } else {
                recorder = created
                isRecording = true
                recordingPath = created.filePath
                recordingLimitReached = false
                startedPath = created.filePath
                publishLocked()
            }
        }
        if (failed) {
            logWarn("Could not start recording.")
            _messages.tryEmit("Could not start recording. Check the recordings folder and try again.")
            return false
        }
        logInfo("Recording started.")
        if (!disposed) {
            _messages.tryEmit("Recording started: $startedPath")
        }
        return true
    }

    /** Stops the active recording and finalizes it in the background. */
    fun stop() {
        stopInternal()
    }

    fun toggle() {
        if (disposed) return
        if (state.value.isRecording) {
            stop()
        } else {
            start()
        }
    }

    /** Writes one incoming JPEG video frame while recording; stops on limit or write failure. */
    fun recordFrame(frame: VideoFramePacket) {
        val active = recorder ?: return
        if (frame.format != VideoFramePacket.FORMAT_JPEG ||
            frame.data.isEmpty() ||
            frame.width <= 0 ||
            frame.height <= 0 ||
            frame.width > 65535 ||
            frame.height > 65535
        ) {
            return
        }
        val result = active.writeFrame(frame)
        when (result.status) {
            SessionRecordingWriteStatus.Written -> Unit
            SessionRecordingWriteStatus.LimitReached -> {
                recordingLimitReached = true
                stop()
            }

            SessionRecordingWriteStatus.Failed -> stop()
        }
    }

    /** Refreshes the REC indicator text while recording (called from the stats ticker). */
    fun refreshIndicator() {
        synchronized(lock) {
            if (isRecording) {
                publishLocked()
            }
        }
    }

    /** Marks the session ended and waits until an active recording is finalized. */
    suspend fun endSession() {
        synchronized(lock) {
            connected = false
            publishLocked()
        }
        stopInternal()?.join()
    }

    /** Finalizes any active recording synchronously before the ViewModel is cleared. */
    fun dispose() {
        synchronized(lock) {
            if (disposed) return
            disposed = true
            connected = false
            publishLocked()
        }
        val job = stopInternal()
        if (job != null) {
            runBlocking { job.join() }
        }
        scope.cancel()
        synchronized(lock) {
            recorder = null
            recordingBusy = false
            recordingStopJob = null
        }
    }

    private fun stopInternal(): Job? {
        var job: Job? = null
        synchronized(lock) {
            val current = recorder
            if (current == null) {
                return recordingStopJob
            }
            val limitReached = recordingLimitReached
            recorder = null
            isRecording = false
            recordingBusy = true
            publishLocked()
            val launched = scope.launch(start = CoroutineStart.LAZY) {
                finalizeRecording(current, limitReached)
            }
            recordingStopJob = launched
            job = launched
            launched.start()
        }
        return job
    }

    private fun finalizeRecording(recordingFile: SessionRecorder, limitReached: Boolean) {
        val result = try {
            recordingFile.stop()
        } catch (_: Exception) {
            SessionRecordingStopResult(errorMessage = "The recording could not be saved.")
        }
        var notice: String? = null
        var savedLog: String? = null
        var warningLog: String? = null
        var infoLog: String? = null
        if (result.saved) {
            savedLog = "Recording saved (${result.frameCount} frames)."
            if (!disposed) {
                notice = if (limitReached) {
                    "Recording stopped at the maximum length: ${result.filePath}"
                } else {
                    "Recording saved: ${result.filePath}"
                }
            }
        } else if (!result.errorMessage.isNullOrBlank()) {
            warningLog = "Recording failed: ${result.errorMessage}"
            if (!disposed) {
                notice = "Recording failed: ${result.errorMessage}"
            }
        } else {
            infoLog = "Recording stopped with no frames."
            if (!disposed) {
                notice = "Recording stopped \u2014 no video frames were captured."
            }
        }
        synchronized(lock) {
            if (result.saved) {
                lastRecordingPath = result.filePath
                recordingPath = result.filePath
            }
            recordingBusy = false
            recordingStopJob = null
            publishLocked()
        }
        savedLog?.let(logInfo)
        warningLog?.let(logWarn)
        infoLog?.let(logInfo)
        if (!disposed) {
            notice?.let { _messages.tryEmit(it) }
        }
    }

    private fun publishLocked() {
        val activeRecorder = recorder
        val recordingNow = isRecording && activeRecorder != null
        _state.value = RecordingUiState(
            isRecording = recordingNow,
            canRecord = connected && !recordingBusy && !disposed,
            buttonText = if (recordingNow) "Stop recording" else "Record",
            indicatorText = if (recordingNow) {
                "REC ${formatIndicatorTime(activeRecorder?.elapsedMs ?: 0L)}"
            } else {
                ""
            },
            path = recordingPath,
            lastRecordingPath = lastRecordingPath,
        )
    }

    companion object {
        fun formatIndicatorTime(elapsedMs: Long): String {
            val totalSeconds = (elapsedMs / 1_000L).coerceAtLeast(0L)
            return String.format(
                Locale.US,
                "%02d:%02d",
                totalSeconds / 60L,
                totalSeconds % 60L,
            )
        }
    }
}
