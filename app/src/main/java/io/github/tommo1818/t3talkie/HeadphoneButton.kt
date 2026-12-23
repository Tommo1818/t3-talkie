package io.github.tommo1818.t3talkie

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/**
 * Borrows the headphones' button from the music player for a short while.
 *
 * Android gives media buttons to whichever app with a media session started playing last. So this
 * opens a session and plays a moment of silence, and lets go when the window closes, after which
 * the button controls the music again. It works with anything that has a play/pause button.
 */
class HeadphoneButton(private val context: Context, private val onPress: () -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var session: MediaSession? = null
    private var reclaims = 0
    private val close = Runnable { close() }
    private val claim = Runnable { if (session != null) playSilence() }
    private var destroyed = false

    /** Music that starts again would take the button back, so claim it once more. */
    private val playback = object : AudioManager.AudioPlaybackCallback() {
        private var media = 0
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            val n = configs.count { it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA }
            if (n > media && session != null && reclaims < 3 && !ownSilence) {
                reclaims++
                main.removeCallbacks(claim)
                main.postDelayed(claim, 300)
            }
            media = n
        }
    }
    private var ownSilence = false

    fun open(ms: Long) = main.post {
        if (destroyed || context.store.press == PressMode.Off) return@post
        main.removeCallbacks(close)
        main.postDelayed(close, ms)
        reclaims = 0
        if (session == null) {
            session = MediaSession(context, "T3 Talkie").apply {
                setCallback(callback, main)
                setPlaybackState(
                    PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)
                        .setState(PlaybackState.STATE_PLAYING, 0, 1f).build(),
                )
                isActive = true
            }
            audio.registerAudioPlaybackCallback(playback, main)
        }
        main.removeCallbacks(claim)
        main.postDelayed(claim, 300)
        // Music resuming after a conversation starts at about the same moment, so claim again after it.
        main.postDelayed(claim, 1_500)
    }

    fun destroy() {
        destroyed = true
        close()
    }

    fun close() {
        main.removeCallbacks(close)
        main.removeCallbacks(claim)
        val s = session ?: return
        session = null
        audio.unregisterAudioPlaybackCallback(playback)
        s.isActive = false
        s.release()
        // Android only picks the next owner of the button when playback changes, so give it a change.
        playSilence()
    }

    private val callback = object : MediaSession.Callback() {
        override fun onMediaButtonEvent(intent: Intent): Boolean {
            @Suppress("DEPRECATION") val e = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) onPress()
            return true
        }
        override fun onPlay() = onPress()
        override fun onPause() = onPress()
    }

    private fun playSilence() {
        ownSilence = true
        val rate = 16_000
        val samples = ShortArray(rate / 4)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
        track.write(samples, 0, samples.size)
        track.play()
        main.postDelayed({ track.release(); ownSilence = false }, 500)
    }
}
