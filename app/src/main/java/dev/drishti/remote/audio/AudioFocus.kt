package dev.drishti.remote.audio

/** Normalized audio-focus changes delivered to [SessionAudioController]. */
enum class AudioFocusChange {
    /** Audio focus granted or returned; playback volume can be restored. */
    Gain,

    /** Permanent focus loss (another app took over); playback pauses until the user re-enables it. */
    Loss,

    /** Transient loss (for example a phone call); playback pauses and resumes on [Gain]. */
    LossTransient,

    /** Transient loss where playback may keep running at a reduced ducked volume. */
    LossTransientCanDuck,
}

/** Requests and abandons system audio focus for host system audio playback. */
interface AudioFocusManager {
    /**
     * Requests permanent media audio focus. Returns true when granted; [onChange] is invoked for
     * later focus changes. Calling again replaces any previous request.
     */
    fun requestFocus(onChange: (AudioFocusChange) -> Unit): Boolean

    /** Releases any active focus request. Safe to call repeatedly. */
    fun abandonFocus()
}

/** Default for tests/non-platform use: grants focus and never sends loss events. */
class NoOpAudioFocusManager : AudioFocusManager {
    override fun requestFocus(onChange: (AudioFocusChange) -> Unit): Boolean = true

    override fun abandonFocus() = Unit
}
