package dev.drishti.remote.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import dev.drishti.core.protocol.AudioRules

/** Plays streamed 48 kHz, 16-bit stereo PCM through the Android default audio output. */
class AndroidAudioPlayback : AudioPlayback {
    private val lock = Any()
    private var track: AudioTrack? = null
    private var currentVolume: Int = AudioRules.DEFAULT_VOLUME

    override val isRunning: Boolean
        get() = synchronized(lock) {
            track?.playState == AudioTrack.PLAYSTATE_PLAYING
        }

    override var volume: Int
        get() = synchronized(lock) { currentVolume }
        set(value) {
            val clamped = value.coerceIn(AudioRules.MIN_VOLUME, AudioRules.MAX_VOLUME)
            synchronized(lock) {
                currentVolume = clamped
                val active = track ?: return
                try {
                    active.setVolume(clamped / 100f)
                } catch (_: Exception) {
                    // Playback failures are best effort.
                }
            }
        }

    override fun start(): Boolean {
        synchronized(lock) {
            if (track != null) {
                return true
            }
            var created: AudioTrack? = null
            try {
                val minBuffer = AudioTrack.getMinBufferSize(
                    AudioRules.SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                if (minBuffer <= 0) {
                    return false
                }
                // Match the Windows 500 ms buffer so bursts are smoothed and overflow is dropped.
                val targetBuffer = AudioRules.BYTES_PER_SECOND / 2
                val output = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(AudioRules.SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build(),
                    )
                    .setBufferSizeInBytes(maxOf(minBuffer, targetBuffer))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                created = output
                output.setVolume(currentVolume / 100f)
                output.play()
                track = output
                return true
            } catch (_: Exception) {
                created?.let { output ->
                    try {
                        output.release()
                    } catch (_: Exception) {
                        // ignored
                    }
                }
                track = null
                return false
            }
        }
    }

    override fun addPcm(pcm: ByteArray, offset: Int, count: Int) {
        synchronized(lock) {
            val active = track ?: return
            if (count <= 0 || offset < 0 || offset + count > pcm.size) {
                return
            }
            try {
                active.write(pcm, offset, count, AudioTrack.WRITE_NON_BLOCKING)
            } catch (_: Exception) {
                // Playback failures are best effort.
            }
        }
    }

    override fun stop() {
        synchronized(lock) {
            val active = track ?: return
            track = null
            try {
                active.stop()
            } catch (_: Exception) {
                // ignored
            }
            try {
                active.release()
            } catch (_: Exception) {
                // ignored
            }
        }
    }

    override fun dispose() {
        stop()
    }
}
