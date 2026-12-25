package dev.drishti.remote.recording

import dev.drishti.core.recording.SessionRecordingFile
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure playback state for a validated `.drishtirec` file: play/pause, seeking, binary-search
 * frame selection and display text. Mirrors the Windows `RecordingPlayerViewModel` timing rules.
 */
class RecordingPlayback(val recording: SessionRecordingFile) {
    var positionMs: Double = 0.0
        private set

    var isPlaying: Boolean = false
        private set

    var currentFrameIndex: Int = -1
        private set

    /** Invoked with the new frame index whenever the displayed frame changes. */
    var onFrameChanged: ((Int) -> Unit)? = null

    val filePath: String get() = recording.filePath

    val windowTitle: String
        get() = "Recording \u2014 ${File(recording.filePath).name}"

    val headerTitle: String
        get() = recording.metadata.hostName.ifBlank { "Session recording" }

    val headerSubtitle: String
        get() = "${formatLocalDateTime(recording.metadata.startedUtcMs)} \u2022 " +
            "${recording.frames.size} frames \u2022 ${formatTime(durationMs)}"

    val durationMs: Double get() = recording.durationMs.toDouble()

    val positionText: String
        get() = "${formatTime(positionMs)} / ${formatTime(durationMs)}"

    val playPauseButtonText: String
        get() = if (isPlaying) "Pause" else "Play"

    val frameInfoText: String
        get() {
            val frame = recording.frames.getOrNull(currentFrameIndex) ?: return ""
            return "${frame.width}\u00D7${frame.height}"
        }

    val hasFrames: Boolean get() = recording.frames.isNotEmpty()

    init {
        currentFrameIndex = frameIndexFor(0.0)
    }

    fun togglePlay() {
        if (isPlaying) {
            isPlaying = false
            return
        }
        if (recording.frames.isEmpty()) {
            return
        }
        if (positionMs >= durationMs) {
            seekTo(0.0)
        }
        isPlaying = true
    }

    fun pause() {
        isPlaying = false
    }

    fun seekTo(valueMs: Double) {
        val max = maxOf(0.0, durationMs)
        val requested = if (valueMs.isFinite()) valueMs else 0.0
        val clamped = requested.coerceIn(0.0, max)
        if (kotlin.math.abs(clamped - positionMs) < 0.001) {
            return
        }
        positionMs = clamped
        updateFrameForPosition()
    }

    /** Advances playback by a known interval (used by the ticker and deterministic tests). */
    fun advance(deltaMs: Double) {
        if (!isPlaying) {
            return
        }
        val next = positionMs + maxOf(0.0, deltaMs)
        if (next >= durationMs) {
            seekTo(durationMs)
            isPlaying = false
            return
        }
        seekTo(next)
    }

    private fun updateFrameForPosition() {
        val frames = recording.frames
        if (frames.isEmpty()) {
            return
        }
        val found = frameIndexFor(positionMs)
        if (found == currentFrameIndex) {
            return
        }
        currentFrameIndex = found
        onFrameChanged?.invoke(found)
    }

    /** Latest frame whose timestamp is <= [positionMs], or 0 for positions before frame 0. */
    private fun frameIndexFor(position: Double): Int {
        val frames = recording.frames
        if (frames.isEmpty()) {
            return -1
        }
        var low = 0
        var high = frames.size - 1
        var found = 0
        while (low <= high) {
            val mid = low + ((high - low) / 2)
            if (frames[mid].timestampMs <= position) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return found
    }

    companion object {
        private val localDateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

        fun formatTime(milliseconds: Double): String {
            val totalSeconds = maxOf(0L, (milliseconds / 1000.0).toLong())
            val minutes = totalSeconds / 60L
            val seconds = totalSeconds % 60L
            return "$minutes:${seconds.toString().padStart(2, '0')}"
        }

        fun formatLocalDateTime(epochMs: Long): String =
            localDateTimeFormatter.format(
                Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()),
            )
    }
}
