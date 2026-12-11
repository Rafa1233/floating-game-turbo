package id.floatingturbo

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

internal class AudioFocusHelper(
    context: Context,
    private val onGain: () -> Unit,
    private val onPause: (permanent: Boolean) -> Unit,
    private val onDuck: (duck: Boolean) -> Unit
) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var hasFocus = false
    private var focusRequest: AudioFocusRequest? = null

    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                onDuck(false)
                onGain()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                onPause(true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasFocus = false
                onPause(false)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                onDuck(true)
            }
        }
    }

    fun request(): Boolean {
        val manager = audioManager ?: return false
        if (hasFocus) return true
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener(listener, handler)
            .build()
        focusRequest = req
        val result = manager.requestAudioFocus(req)
        hasFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return hasFocus
    }

    fun abandon() {
        val manager = audioManager ?: return
        focusRequest?.let { req ->
            try {
                manager.abandonAudioFocusRequest(req)
            } catch (_: RuntimeException) {
            }
        }
        focusRequest = null
        hasFocus = false
    }
}
