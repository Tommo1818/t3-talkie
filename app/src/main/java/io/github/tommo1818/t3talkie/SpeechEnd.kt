package io.github.tommo1818.t3talkie

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/** Decides when someone has stopped talking, or never started. */
class SpeechEnd(private val waitMs: Long, private val silenceMs: Long) {
    private var floor = Double.NaN
    private var elapsed = 0L
    private var talkRun = 0L
    private var quiet = 0L
    var spoke = false
        private set

    /** From loudness alone, for when speech can't be told from noise. */
    fun done(loudness: Double, ms: Long): Boolean {
        // Follows the background down quickly and up slowly, so wind or traffic doesn't count as speech.
        floor = when {
            floor.isNaN() -> loudness
            loudness < floor -> floor * 0.7 + loudness * 0.3
            // Slower still once talking, or a long steady sentence would become the background.
            spoke -> floor * 0.9985 + loudness * 0.0015
            else -> floor * 0.995 + loudness * 0.005
        }
        return heard(loudness > maxOf(floor * 2.2, 180.0), ms)
    }

    fun heard(speech: Boolean, ms: Long): Boolean {
        elapsed += ms
        if (speech) {
            talkRun += ms
            quiet = 0
            if (talkRun >= 160) spoke = true
        } else {
            talkRun = 0
            quiet += ms
        }
        return if (spoke) quiet >= silenceMs else elapsed >= waitMs
    }
}

/** Turns microphone audio into speech or not-speech, in the steps a [chance] model wants. */
class SpeechSpotter(private val chance: (FloatArray) -> Float) {
    private val window = FloatArray(512)
    private var filled = 0
    private var speaking = false

    /** Whether the latest whole window was speech. */
    fun feed(pcm: ByteArray, n: Int): Boolean {
        for (i in 0 until n - 1 step 2) {
            window[filled++] = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xff)) / 32768f
            if (filled == window.size) {
                filled = 0
                // Harder to start than to carry on, so quiet word endings still count.
                speaking = chance(window.copyOf()) > if (speaking) 0.35f else 0.5f
            }
        }
        return speaking
    }
}

/** Silero's small speech model, which knows a voice from wind. Null if this phone can't run it. */
class SpeechModel private constructor(private val vad: Vad) {
    fun fresh(): SpeechSpotter {
        vad.reset()
        return SpeechSpotter(vad::compute)
    }

    companion object {
        fun load(context: Context): SpeechModel? = try {
            SpeechModel(Vad(context.assets, VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = "silero_vad.onnx", windowSize = 512), sampleRate = 16_000, numThreads = 1)))
        } catch (e: Throwable) { // A native library that won't load is an Error, not an Exception.
            Log.w("T3 Talkie", "The speech model didn't load", e)
            null
        }
    }
}
