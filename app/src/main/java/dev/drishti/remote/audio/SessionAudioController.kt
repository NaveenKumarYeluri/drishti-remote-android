package dev.drishti.remote.audio

import dev.drishti.core.protocol.AudioRules
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** Viewer audio mute/button state mirroring the Windows viewer audio properties. */
data class AudioUiState(
    val isSupported: Boolean = false,
    val isMuted: Boolean = false,
) {
    val buttonText: String
        get() = if (isMuted) "Unmute" else "Mute"

    val buttonDescription: String
        get() = if (isMuted) {
            "Unmute the remote PC's system audio"
        } else {
            "Mute the remote PC's system audio"
        }
}

/**
 * Owns host-to-controller audio playback for the active viewer session. Playback starts lazily on
 * the first valid chunk at [AudioRules.DEFAULT_VOLUME]; muting drops chunks and sets volume 0,
 * unmuting restores the default volume. Audio works in view-only sessions and is never recorded.
 */
class SessionAudioController(
    private val playback: AudioPlayback,
) {
    private val lock = Any()

    private val _state = MutableStateFlow(AudioUiState())
    val state: StateFlow<AudioUiState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var supported: Boolean = false
    private var started: Boolean = false
    private var startFailed: Boolean = false
    private var muted: Boolean = false
    private var disposed: Boolean = false

    /** Marks a session connected and resets the per-session audio display state. */
    fun onConnected(supportsAudio: Boolean) {
        synchronized(lock) {
            if (disposed) return
            supported = supportsAudio
            started = false
            startFailed = false
            muted = false
            publishLocked()
        }
    }

    /** Handles one incoming PCM chunk, ignoring invalid, unsupported, muted, or post-dispose data. */
    fun onAudio(pcm: ByteArray) {
        if (!AudioRules.isValidChunk(pcm)) {
            return
        }
        synchronized(lock) {
            if (disposed || !supported || muted) {
                return
            }
            if (!started && !startFailed) {
                try {
                    playback.volume = AudioRules.DEFAULT_VOLUME
                } catch (_: Exception) {
                    // Playback failures are best effort.
                }
                val startedNow = try {
                    playback.start()
                } catch (_: Exception) {
                    false
                }
                if (startedNow) {
                    started = true
                } else {
                    startFailed = true
                    _messages.tryEmit(UNAVAILABLE_MESSAGE)
                    return
                }
            }
            if (started) {
                try {
                    playback.addPcm(pcm, 0, pcm.size)
                } catch (_: Exception) {
                    // Playback failures are best effort.
                }
            }
        }
    }

    /** Toggles mute for supported sessions; allowed in view-only sessions. */
    fun toggleMute() {
        synchronized(lock) {
            if (disposed || !supported) {
                return
            }
            muted = !muted
            publishLocked()
            try {
                playback.volume = if (muted) AudioRules.MIN_VOLUME else AudioRules.DEFAULT_VOLUME
            } catch (_: Exception) {
                // Playback failures are best effort.
            }
        }
    }

    /** Stops active playback when the session ends; keeps the controller reusable on reconnect. */
    fun onSessionClosed() {
        synchronized(lock) {
            stopLocked()
            supported = false
            muted = false
            publishLocked()
        }
    }

    fun dispose() {
        synchronized(lock) {
            if (disposed) return
            stopLocked()
            disposed = true
            supported = false
            muted = false
            publishLocked()
            try {
                playback.dispose()
            } catch (_: Exception) {
                // ignored
            }
        }
    }

    private fun stopLocked() {
        if (!started) {
            return
        }
        started = false
        try {
            playback.stop()
        } catch (_: Exception) {
            // ignored
        }
    }

    private fun publishLocked() {
        _state.value = AudioUiState(isSupported = supported, isMuted = muted)
    }

    companion object {
        const val UNAVAILABLE_MESSAGE = "Audio playback is unavailable on this PC."
    }
}
