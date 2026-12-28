package dev.drishti.remote.host

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import dev.drishti.core.protocol.AudioRules

/**
 * Captures this device's media/game playback audio through Android 10+ AudioPlaybackCapture
 * (requires RECORD_AUDIO permission and the active host MediaProjection) and emits 20 ms
 * 48 kHz/16-bit/stereo PCM chunks matching [AudioRules]. Capture is best-effort: any failure
 * disables audio sharing without affecting screen capture or hosting.
 */
class HostAudioCapture(
    private val context: Context,
    private val projection: MediaProjection?,
    private val onChunk: (ByteArray) -> Unit,
) {
    @Volatile
    private var running = false

    @Volatile
    private var record: AudioRecord? = null

    private var thread: Thread? = null

    val isRunning: Boolean
        get() = running && record?.recordingState == AudioRecord.RECORDSTATE_RECORDING

    @RequiresApi(Build.VERSION_CODES.Q)
    fun start(): Boolean {
        if (running) {
            return true
        }
        val activeProjection = projection ?: return false
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val config = try {
            AudioPlaybackCaptureConfiguration.Builder(activeProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
        } catch (_: Exception) {
            return false
        }
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(AudioRules.SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val bufferSize = try {
            AudioRecord.getMinBufferSize(
                AudioRules.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(AudioRules.CHUNK_BYTES * 4)
        } catch (_: Exception) {
            AudioRules.CHUNK_BYTES * 4
        }
        val recorder = try {
            AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .build()
        } catch (_: Exception) {
            null
        } ?: return false
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            try {
                recorder.release()
            } catch (_: Exception) {
                // ignored
            }
            return false
        }
        try {
            recorder.startRecording()
        } catch (_: Exception) {
            try {
                recorder.release()
            } catch (_: Exception) {
                // ignored
            }
            return false
        }
        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            try {
                recorder.release()
            } catch (_: Exception) {
                // ignored
            }
            return false
        }
        record = recorder
        running = true
        try {
            thread = Thread({ captureLoop(recorder) }, "drishti-host-audio").apply {
                isDaemon = true
                start()
            }
        } catch (_: Exception) {
            running = false
            record = null
            try {
                recorder.stop()
            } catch (_: Exception) {
                // ignored
            }
            try {
                recorder.release()
            } catch (_: Exception) {
                // ignored
            }
            return false
        }
        return true
    }

    private fun captureLoop(recorder: AudioRecord) {
        val chunk = ByteArray(AudioRules.CHUNK_BYTES)
        var filled = 0
        try {
            while (running) {
                val read = try {
                    recorder.read(chunk, filled, chunk.size - filled)
                } catch (_: Exception) {
                    -1
                }
                if (read < 0) {
                    if (read == AudioRecord.ERROR_INVALID_OPERATION || read == AudioRecord.ERROR_BAD_VALUE) {
                        break
                    }
                    continue
                }
                if (read == 0) {
                    continue
                }
                filled += read
                if (filled >= chunk.size) {
                    val payload = chunk.copyOf()
                    try {
                        onChunk(payload)
                    } catch (_: Exception) {
                        // A slow/broken consumer must not stop capture.
                    }
                    filled = 0
                }
            }
        } catch (_: Exception) {
            // Capture is best effort.
        } finally {
            running = false
            if (record === recorder) {
                record = null
            }
            try {
                recorder.release()
            } catch (_: Exception) {
                // ignored
            }
        }
    }

    fun stop() {
        if (!running && record == null) {
            return
        }
        running = false
        val recorder = record
        record = null
        try {
            recorder?.stop()
        } catch (_: Exception) {
            // ignored
        }
        // captureLoop releases the AudioRecord once read() returns.
    }
}
