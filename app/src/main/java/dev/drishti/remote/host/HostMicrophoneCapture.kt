package dev.drishti.remote.host

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import androidx.core.content.ContextCompat
import dev.drishti.core.protocol.AudioRules
import dev.drishti.remote.logging.AppLog

/**
 * Opt-in microphone capture for Android hosts. Captures from [MediaRecorder.AudioSource.MIC]
 * (requires explicit user opt-in and RECORD_AUDIO permission) and emits 20 ms 48 kHz/16-bit/stereo
 * PCM chunks via [HostAudioPcmConverter]. Audio stays strictly in memory and is never recorded
 * or logged.
 */
class HostMicrophoneCapture(
    private val context: Context,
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

    fun start(): Boolean {
        if (running) {
            return true
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            lastError = "microphone permission not granted"
            return false
        }

        val candidates = listOf(
            AudioRules.SAMPLE_RATE to 1,
            AudioRules.SAMPLE_RATE to 2,
            44_100 to 1,
            16_000 to 1,
        )

        var lastFailure = "no supported microphone format"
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
            if (minBuffer <= 0) {
                continue
            }
            val bufferBytes = maxOf(minBuffer, AudioRules.CHUNK_BYTES * 4)
            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    rate,
                    channelMask,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
            } catch (e: Exception) {
                lastFailure = "AudioRecord MIC ${rate}Hz/${channels}ch failed (${e.javaClass.simpleName})"
                continue
            }
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                lastFailure = "AudioRecord MIC ${rate}Hz/${channels}ch not initialized"
                continue
            }
            val started = try {
                recorder.startRecording()
                recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING
            } catch (e: Exception) {
                lastFailure = "AudioRecord MIC start failed (${e.javaClass.simpleName})"
                false
            }
            if (!started) {
                try {
                    recorder.stop()
                } catch (_: Exception) {
                    // ignored
                }
                recorder.release()
                continue
            }

            record = recorder
            running = true
            lastError = null
            val converter = HostAudioPcmConverter(rate, channels)
            thread = Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                val readBuffer = ByteArray(maxOf(AudioRules.CHUNK_BYTES, bufferBytes / 2))
                try {
                    while (running) {
                        val read = recorder.read(readBuffer, 0, readBuffer.size)
                        if (read > 0) {
                            for (chunk in converter.convert(readBuffer, read)) {
                                if (!running) break
                                onChunk(chunk)
                            }
                        } else if (read < 0 && running) {
                            val msg = "microphone read error ($read)"
                            lastError = msg
                            AppLog.warn("Host", "Microphone capture stopped: $msg")
                            onFailure(msg)
                            break
                        }
                    }
                } catch (e: Exception) {
                    if (running) {
                        val msg = "microphone loop failed (${e.javaClass.simpleName})"
                        lastError = msg
                        AppLog.warn("Host", "Microphone capture stopped: $msg")
                        onFailure(msg)
                    }
                } finally {
                    running = false
                }
            }, "DrishtiHostMicCapture").apply {
                isDaemon = true
                start()
            }
            AppLog.info("Host", "Microphone capture started (${rate}Hz/${channels}ch).")
            return true
        }

        lastError = lastFailure
        AppLog.warn("Host", "Could not start microphone capture: $lastFailure")
        return false
    }

    fun stop() {
        running = false
        val active = record
        record = null
        if (active != null) {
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
        val activeThread = thread
        thread = null
        if (activeThread != null && activeThread !== Thread.currentThread()) {
            try {
                activeThread.join(500L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }
}
