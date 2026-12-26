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
 *
 * Audio focus is requested before playback starts and abandoned when muting, stopping, or
 * disposing. Transient focus loss pauses playback and resumes on gain; can-duck loss lowers the
 * volume to [DUCK_VOLUME] and restores it on gain; permanent focus loss pauses until the user
 * toggles mute off again (or a new session starts).
 */
class SessionAudioController(
    private val playback: AudioPlayback,
    private val audioFocus: AudioFocusManager = NoOpAudioFocusManager(),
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
    private var focusHeld: Boolean = false
    private var focusBlocked: Boolean = false
    private var ducked: Boolean = false

    /** Marks a session connected and resets the per-session audio display state. */
    fun onConnected(supportsAudio: Boolean) {
        synchronized(lock) {
            if (disposed) return
            if (focusHeld) {
                abandonFocusLocked()
            }
            supported = supportsAudio
            started = false
            startFailed = false
            muted = false
            focusBlocked = false
            ducked = false
            publishLocked()
        }
    }

    /** Handles one incoming PCM chunk, ignoring invalid, unsupported, muted, or post-dispose data. */
    fun onAudio(pcm: ByteArray) {
        if (!AudioRules.isValidChunk(pcm)) {
            return
        }
        synchronized(lock) {
            if (disposed || !supported || muted || focusBlocked) {
                return
            }
            if (!started && !startFailed) {
                if (!ensureFocusLocked()) {
                    return
                }
                applyVolumeLocked()
                val startedNow = try {
                    playback.start()
                } catch (_: Exception) {
                    false
                }
                if (startedNow) {
                    started = true
                } else {
                    startFailed = true
                    abandonFocusLocked()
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
            if (muted) {
                ducked = false
                abandonFocusLocked()
            } else {
                focusBlocked = false
                ensureFocusLocked()
            }
            applyVolumeLocked()
        }
    }

    /** Stops active playback when the session ends; keeps the controller reusable on reconnect. */
    fun onSessionClosed() {
        synchronized(lock) {
            stopPlaybackLocked()
            abandonFocusLocked()
            supported = false
            muted = false
            focusBlocked = false
            ducked = false
            publishLocked()
        }
    }

    fun dispose() {
        synchronized(lock) {
            if (disposed) return
            stopPlaybackLocked()
            abandonFocusLocked()
            disposed = true
            supported = false
            muted = false
            focusBlocked = false
            ducked = false
            publishLocked()
            try {
                playback.dispose()
            } catch (_: Exception) {
                // ignored
            }
        }
    }

    private fun ensureFocusLocked(): Boolean {
        if (focusHeld) {
            return true
        }
        val granted = try {
            audioFocus.requestFocus { change -> onFocusChange(change) }
        } catch (_: Exception) {
            false
        }
        if (granted) {
            focusHeld = true
            focusBlocked = false
        } else {
            focusHeld = false
            focusBlocked = true
        }
        return granted
    }

    private fun abandonFocusLocked() {
        focusHeld = false
        try {
            audioFocus.abandonFocus()
        } catch (_: Exception) {
            // Audio focus failures are best effort.
        }
    }

    private fun onFocusChange(change: AudioFocusChange) {
        synchronized(lock) {
            if (disposed || !supported) {
                return
            }
            when (change) {
                AudioFocusChange.Gain -> {
                    focusHeld = true
                    focusBlocked = false
                    ducked = false
                    applyVolumeLocked()
                }

                AudioFocusChange.LossTransientCanDuck -> {
                    ducked = true
                    applyVolumeLocked()
                }

                AudioFocusChange.LossTransient -> {
                    ducked = false
                    focusBlocked = true
                    stopPlaybackLocked()
                    applyVolumeLocked()
                }

                AudioFocusChange.Loss -> {
                    ducked = false
                    focusBlocked = true
                    stopPlaybackLocked()
                    abandonFocusLocked()
                    applyVolumeLocked()
                }
            }
        }
    }

    private fun volumeForStateLocked(): Int = when {
        muted || focusBlocked -> AudioRules.MIN_VOLUME
        ducked -> DUCK_VOLUME
        else -> AudioRules.DEFAULT_VOLUME
    }

    private fun applyVolumeLocked() {
        try {
            playback.volume = volumeForStateLocked()
        } catch (_: Exception) {
            // Playback failures are best effort.
        }
    }

    private fun stopPlaybackLocked() {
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

        /** Reduced volume used while another app requests transient ducking (20% of default). */
        const val DUCK_VOLUME = 16
    }
}
