package dev.drishti.remote.audio

/** Controller audio playback abstraction for 48 kHz, 16-bit stereo little-endian PCM. */
interface AudioPlayback {
    val isRunning: Boolean

    /** Playback volume from [dev.drishti.core.protocol.AudioRules.MIN_VOLUME] (muted) to MAX_VOLUME. */
    var volume: Int

    fun start(): Boolean

    fun addPcm(pcm: ByteArray, offset: Int, count: Int)

    fun stop()

    fun dispose()
}
