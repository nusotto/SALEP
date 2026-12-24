package app.salep.editor.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/** Plays nicely with other apps, and falls silent when the headphones are pulled out. */
internal class AudioFocus(private val context: Context, private val onLost: () -> Unit) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var held = false

    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build(),
        )
        .setOnAudioFocusChangeListener { change ->
            // The system turns the volume down by itself where that is enough.
            val stop = change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
            if (stop) onLost()
        }
        .build()

    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onLost()
    }

    /** Returns false while a call or something like it has the speaker. */
    fun take(): Boolean {
        if (held) return true
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        context.registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        held = true
        return true
    }

    fun leave() {
        if (!held) return
        held = false
        context.unregisterReceiver(unplugged)
        manager.abandonAudioFocusRequest(request)
    }
}
