package dev.drishti.remote.recording

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.drishti.core.recording.SessionRecordingFile
import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** UI state for the in-app recording player dialog. */
data class RecordingPlayerUiState(
    val title: String = "",
    val headerTitle: String = "",
    val headerSubtitle: String = "",
    val durationMs: Double = 0.0,
    val positionMs: Double = 0.0,
    val positionText: String = "",
    val isPlaying: Boolean = false,
    val playPauseButtonText: String = "Play",
    val frameInfoText: String = "",
    val hasFrames: Boolean = false,
    val frame: ImageBitmap? = null,
)

/**
 * Drives in-app playback of a validated recording: 50 ms ticker, frame-coalesced background JPEG
 * decode and play/pause/seek controls. The pure timing/frame-index logic lives in [RecordingPlayback].
 */
class RecordingPlayerController(
    recording: SessionRecordingFile,
    private val decode: (ByteArray) -> ImageBitmap? = ::decodeJpegFrame,
) : Closeable {
    private val gate = Any()
    private val decodeGate = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val playback: RecordingPlayback = RecordingPlayback(recording)

    private val _state = MutableStateFlow(buildState(playback, null))
    val state: StateFlow<RecordingPlayerUiState> = _state.asStateFlow()

    @Volatile
    private var disposed: Boolean = false
    private var pendingDecodeIndex: Int = -1
    private var decodeRunning: Boolean = false

    init {
        playback.onFrameChanged = { index -> requestDecode(index) }
        if (playback.currentFrameIndex >= 0) {
            requestDecode(playback.currentFrameIndex)
        }
        scope.launch {
            var lastTickNanos = System.nanoTime()
            while (isActive && !disposed) {
                delay(TICK_MS)
                val now = System.nanoTime()
                val deltaMs = ((now - lastTickNanos) / 1_000_000.0).coerceIn(0.0, 1000.0)
                lastTickNanos = now
                tick(deltaMs)
            }
        }
    }

    fun togglePlay() {
        if (disposed) return
        synchronized(gate) {
            playback.togglePlay()
            publishLocked()
        }
    }

    fun seekTo(positionMs: Double) {
        if (disposed) return
        synchronized(gate) {
            playback.seekTo(positionMs)
            publishLocked()
        }
    }

    private fun tick(deltaMs: Double) {
        if (disposed) return
        synchronized(gate) {
            if (!playback.isPlaying) return
            playback.advance(deltaMs)
            publishLocked()
        }
    }

    private fun publishLocked() {
        val snapshot = buildState(playback, null)
        _state.update { current -> snapshot.copy(frame = current.frame) }
    }

    private fun buildState(playback: RecordingPlayback, frame: ImageBitmap?): RecordingPlayerUiState =
        RecordingPlayerUiState(
            title = playback.windowTitle,
            headerTitle = playback.headerTitle,
            headerSubtitle = playback.headerSubtitle,
            durationMs = playback.durationMs,
            positionMs = playback.positionMs,
            positionText = playback.positionText,
            isPlaying = playback.isPlaying,
            playPauseButtonText = playback.playPauseButtonText,
            frameInfoText = playback.frameInfoText,
            hasFrames = playback.hasFrames,
            frame = frame,
        )

    private fun requestDecode(index: Int) {
        if (disposed) return
        synchronized(decodeGate) {
            pendingDecodeIndex = index
            if (decodeRunning) {
                return
            }
            decodeRunning = true
        }
        scope.launch { decodeLoop() }
    }

    private fun decodeLoop() {
        val recording = playback.recording
        while (true) {
            val index: Int
            synchronized(decodeGate) {
                index = pendingDecodeIndex
                pendingDecodeIndex = -1
                if (index < 0 || disposed) {
                    decodeRunning = false
                    return
                }
            }
            val image: ImageBitmap? = try {
                decode(recording.readFrameData(index))
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
            if (image == null) {
                continue
            }
            if (disposed) {
                synchronized(decodeGate) { decodeRunning = false }
                return
            }
            _state.update { current ->
                if (disposed) current else current.copy(frame = image)
            }
        }
    }

    override fun close() {
        if (disposed) return
        disposed = true
        synchronized(decodeGate) {
            pendingDecodeIndex = -1
            decodeRunning = false
        }
        scope.cancel()
        _state.update { it.copy(frame = null, isPlaying = false, playPauseButtonText = "Play") }
    }

    companion object {
        private const val TICK_MS = 50L
    }
}

private fun decodeJpegFrame(bytes: ByteArray): ImageBitmap? = try {
    val options = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
} catch (_: Exception) {
    null
} catch (_: OutOfMemoryError) {
    null
}
