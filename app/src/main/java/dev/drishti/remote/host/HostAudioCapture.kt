package dev.drishti.remote.host

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import dev.drishti.core.protocol.AudioRules
import dev.drishti.remote.logging.AppLog

/**
 * Captures this device's media/game playback audio through Android 10+ AudioPlaybackCapture
 * (requires RECORD_AUDIO permission and the active host MediaProjection) and emits 20 ms
 * 48 kHz/16-bit/stereo PCM chunks matching [AudioRules]. Capture is best-effort: any failure
 * disables audio sharing without affecting screen capture or hosting. Devices whose playback
 * capture only supports mono or a non-48 kHz rate are converted/resampled to the wire format.
 */
class HostAudioCapture(
    private val context: Context,
    private val projection: MediaProjection?,
    private val onChunk: (ByteArray) -> Unit,
    private val onFailure: (String) -> Unit = {},
) {
    @Volatile
    private var running = false

    @Volatile
    private var record: AudioRecord? = null

    @Volatile
    var lastError: String? = null
        private set

    private var thread: Thread? = null

    val isRunning: Boolean
        get() = running && record != null

    @RequiresApi(Build.VERSION_CODES.Q)
    fun start(): Boolean {
        if (running) {
            return true
        }
        val activeProjection = projection ?: run {
            lastError = "no active screen projection"
            return false
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            lastError = "record-audio permission not granted"
            return false
        }
        val config = try {
            AudioPlaybackCaptureConfiguration.Builder(activeProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
        } catch (e: Exception) {
            lastError = "capture config failed (${e.javaClass.simpleName})"
            return false
        }

        val audioManager = context.getSystemService(AudioManager::class.java)
        val nativeRate = audioManager
            ?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
            ?.toIntOrNull()
            ?.takeIf { it in 8_000..192_000 }
        val candidates = LinkedHashSet<Pair<Int, Int>>()
        if (nativeRate != null) {
            candidates += nativeRate to 2
            candidates += nativeRate to 1
        }
        candidates += AudioRules.SAMPLE_RATE to 2
        candidates += AudioRules.SAMPLE_RATE to 1
        candidates += 44_100 to 2
        candidates += 44_100 to 1

        var lastFailure = "no supported capture format"
        for ((rate, channels) in candidates) {
            val channelMask = if (channels == 2) {
                AudioFormat.CHANNEL_IN_STEREO
            } else {
                AudioFormat.CHANNEL_IN_MONO
            }
            val minBuffer = try {
                AudioRecord.getMinBufferSize(rate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
            } catch (_: Exception) {
                AudioRecord.ERROR
            }
            val bufferBytes = maxOf(minBuffer, AudioRules.CHUNK_BYTES * 4)
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate)
                .setChannelMask(channelMask)
                .build()
            val recorder = try {
                AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(config)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
            } catch (e: Exception) {
                lastFailure = "AudioRecord ${rate}Hz/${channels}ch build failed (${e.javaClass.simpleName})"
                continue
            }
            val started = try {
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    lastFailure = "AudioRecord ${rate}Hz/${channels}ch not initialized"
                    false
                } else {
                    recorder.startRecording()
                    if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                        lastFailure = "AudioRecord ${rate}Hz/${channels}ch did not start"
                        false
                    } else {
                        true
                    }
                }
            } catch (e: Exception) {
                lastFailure = "AudioRecord ${rate}Hz/${channels}ch start failed (${e.javaClass.simpleName})"
                false
            }
            if (!started) {
                try {
                    recorder.release()
                } catch (_: Exception) {
                    // ignored
                }
                continue
            }

            val converter = HostAudioPcmConverter(rate, channels)
            record = recorder
            running = true
            lastError = null
            try {
                thread = Thread({ captureLoop(recorder, converter) }, "drishti-host-audio").apply {
                    isDaemon = true
                    start()
                }
            } catch (e: Exception) {
                running = false
                record = null
                lastFailure = "capture thread failed (${e.javaClass.simpleName})"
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
                continue
            }
            AppLog.info("Host", "Host audio capture started (${rate}Hz, ${channels}ch).")
            return true
        }
        lastError = lastFailure
        return false
    }

    private fun captureLoop(recorder: AudioRecord, converter: HostAudioPcmConverter) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        } catch (_: Exception) {
            // Best effort.
        }
        val buffer = ByteArray(AudioRules.CHUNK_BYTES * 2)
        try {
            while (running) {
                val read = try {
                    recorder.read(buffer, 0, buffer.size)
                } catch (_: Exception) {
                    AudioRecord.ERROR
                }
                if (read < 0) {
                    if (running) {
                        val reason = "capture read error $read"
                        lastError = reason
                        try {
                            onFailure(reason)
                        } catch (_: Exception) {
                            // ignored
                        }
                    }
                    break
                }
                if (read == 0) {
                    try {
                        Thread.sleep(5L)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }
                for (chunk in converter.convert(buffer, read)) {
                    if (!running) {
                        break
                    }
                    try {
                        onChunk(chunk)
                    } catch (_: Exception) {
                        // A slow/broken consumer must not stop capture.
                    }
                }
            }
        } finally {
            running = false
            if (record === recorder) {
                record = null
            }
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
