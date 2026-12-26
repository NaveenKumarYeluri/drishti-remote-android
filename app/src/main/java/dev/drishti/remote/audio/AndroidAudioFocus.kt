package dev.drishti.remote.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Android audio-focus adapter matching the playback attributes used by [AndroidAudioPlayback]
 * (`USAGE_MEDIA` / `CONTENT_TYPE_MUSIC`). Focus-change callbacks are delivered on the main looper
 * because session audio chunks arrive on a background dispatcher.
 */
class AndroidAudioFocusManager(context: Context) : AudioFocusManager {
    private val audioManager = context.applicationContext
        .getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private var request: AudioFocusRequest? = null

    override fun requestFocus(onChange: (AudioFocusChange) -> Unit): Boolean {
        val manager = audioManager ?: return false
        abandonFocus()
        val listener = AudioManager.OnAudioFocusChangeListener { focusChange ->
            when (focusChange) {
                AudioManager.AUDIOFOCUS_GAIN -> onChange(AudioFocusChange.Gain)
                AudioManager.AUDIOFOCUS_LOSS -> onChange(AudioFocusChange.Loss)
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> onChange(AudioFocusChange.LossTransient)
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                    onChange(AudioFocusChange.LossTransientCanDuck)
            }
        }
        val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setWillPauseWhenDucked(false)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener(listener, handler)
            .build()
        val result = try {
            manager.requestAudioFocus(focusRequest)
        } catch (_: Exception) {
            AudioManager.AUDIOFOCUS_REQUEST_FAILED
        }
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            request = focusRequest
            return true
        }
        return false
    }

    override fun abandonFocus() {
        val focusRequest = request
        request = null
        val manager = audioManager ?: return
        if (focusRequest != null) {
            try {
                manager.abandonAudioFocusRequest(focusRequest)
            } catch (_: Exception) {
                // Best effort; the system also releases focus when the process dies.
            }
        }
    }
}
