package io.github.tommo1818.t3talkie

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlin.math.abs

/** The natural voice's files: Supertonic 3, fetched once and then used offline. */
class VoiceFiles(val dir: File, private val base: String = BASE, private val files: List<Item> = ITEMS) {
    class Item(val name: String, val size: Long, val sha256: String)

    val totalBytes = files.sumOf { it.size }
    fun ready() = files.all { File(dir, it.name).length() == it.size }

    /** Fetches what is missing. A file only gets its real name once its contents are verified. */
    suspend fun download(progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        if (dir.usableSpace < totalBytes + 50_000_000) throw IOException("There isn't enough free space on this phone")
        var done = 0L
        for (f in files) {
            val target = File(dir, f.name)
            if (target.length() != f.size) {
                val part = File(dir, f.name + ".part")
                try {
                    val sum = MessageDigest.getInstance("SHA-256")
                    val c = URL("$base/${f.name}").openConnection() as HttpURLConnection
                    c.connectTimeout = 15_000
                    c.readTimeout = 30_000
                    try {
                        if (c.responseCode != 200) throw IOException("The voice download failed (${c.responseCode})")
                        c.inputStream.use { from ->
                            part.outputStream().use { to ->
                                val buf = ByteArray(64 * 1024)
                                var got = 0L
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val n = from.read(buf)
                                    if (n < 0) break
                                    got += n
                                    if (got > f.size) throw IOException("The voice download was not what was expected")
                                    sum.update(buf, 0, n)
                                    to.write(buf, 0, n)
                                    progress((done + got).toFloat() / totalBytes)
                                }
                            }
                        }
                    } finally {
                        c.disconnect()
                    }
                    val hex = sum.digest().joinToString("") { "%02x".format(it) }
                    if (hex != f.sha256) throw IOException("The voice download was damaged. Try again")
                    if (!part.renameTo(target)) throw IOException("Couldn't save the voice")
                } finally {
                    part.delete()
                }
            }
            done += f.size
            progress(done.toFloat() / totalBytes)
        }
    }

    private companion object {
        // Pinned to one revision, so the files can't change underneath the checksums.
        const val BASE = "https://huggingface.co/csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11/resolve/cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4"
        val ITEMS = listOf(
            Item("tts.json", 8_253, "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09"),
            Item("unicode_indexer.bin", 262_144, "8402ca48e5189a8950138580b0fff64db6f072f24ac07cd54ba8b2fbb9883b30"),
            Item("voice.bin", 517_168, "67d5209b0ee8ce6c74105ffbe12fe6a7628aea3b4ba2fcb308a4a67938a93ce8"),
            Item("duration_predictor.int8.onnx", 3_700_147, "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db"),
            Item("vocoder.int8.onnx", 25_991_073, "e923d60f53f95eb1ce235f1dc33ec56d9c057823c96fa6f8acf98f32b0da6152"),
            Item("text_encoder.int8.onnx", 36_416_150, "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff"),
            Item("vector_estimator.int8.onnx", 78_400_833, "20cd86fa5c6effedfda0e7cffe5b0569ca401c440a0c3a1d72bf39286c0db3fd"),
        )
    }
}

/** Splits speech so the first sentence can play while the next is being made. */
fun speechParts(text: String): List<String> {
    val parts = mutableListOf<String>()
    for (s in text.trim().split(Regex("(?<=[.!?…])\\s+")).filter { it.isNotBlank() }) {
        // A word or two alone sounds clipped, so it joins what follows.
        if (parts.isNotEmpty() && parts.last().length < 20) parts[parts.lastIndex] += " $s" else parts += s
    }
    return parts
}

/** Speaks with a neural voice that runs on the phone. One instance serves the whole app. */
class NaturalVoice(private val files: VoiceFiles) {
    /** The engine isn't thread-safe, so loading, speaking and freeing all happen on this thread. */
    private val scope = CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor { Thread(it, "voice") }.asCoroutineDispatcher())
    private var engine: Deferred<OfflineTts?>? = null
    @Volatile private var stops = 0

    /** Starts loading, which takes a second or two, ahead of the first words. */
    @Synchronized fun load(): Deferred<OfflineTts?> = engine ?: scope.async {
        if (!files.ready()) return@async null
        try {
            fun path(name: String) = File(files.dir, name).path
            OfflineTts(
                config = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        supertonic = OfflineTtsSupertonicModelConfig(
                            durationPredictor = path("duration_predictor.int8.onnx"), textEncoder = path("text_encoder.int8.onnx"),
                            vectorEstimator = path("vector_estimator.int8.onnx"), vocoder = path("vocoder.int8.onnx"),
                            ttsJson = path("tts.json"), unicodeIndexer = path("unicode_indexer.bin"), voiceStyle = path("voice.bin"),
                        ),
                        numThreads = 4,
                    ),
                ),
            )
        } catch (e: Throwable) { // A native library that won't load is an Error, not an Exception.
            Log.w("T3 Talkie", "The natural voice didn't load", e)
            null
        }
    }.also { engine = it }

    @Synchronized fun unload() {
        val old = engine ?: return
        engine = null
        stops++
        scope.launch { old.await()?.release() }
    }

    /** Cuts off speech at once. */
    fun stop() { stops++ }

    /** Returns false if nothing was spoken, so the caller can use the basic voice. */
    suspend fun speak(text: String, voice: Int, speed: Float, out: AudioAttributes, leadMs: Int): Boolean {
        val tts = withTimeoutOrNull(8_000) { load().await() } ?: return false
        val mine = stops
        val audio = Channel<FloatArray>(2)
        // Not a child of the caller: a sentence can't be abandoned half-made, and a press shouldn't wait for it.
        val maker = scope.launch {
            try {
                for (part in speechParts(text)) {
                    if (!isActive || stops != mine) break
                    val config = GenerationConfig(sid = voice, speed = SPEED * speed, numSteps = 8, extra = mapOf("lang" to "en"))
                    audio.send(tts.generateWithConfigAndCallback(part, config) { if (isActive && stops == mine) 1 else 0 }.samples)
                }
                audio.close()
            } catch (e: Throwable) {
                audio.close(IOException("The natural voice failed", e))
            }
        }
        var started = false
        return try {
            withContext(Dispatchers.IO) { play(tts.sampleRate(), audio, out, leadMs, { stops == mine }) { started = true } }
            started || stops != mine
        } catch (e: IOException) {
            Log.w("T3 Talkie", "Speaking failed", e)
            started
        } finally {
            maker.cancel()
            audio.cancel()
        }
    }

    private suspend fun play(rate: Int, audio: Channel<FloatArray>, out: AudioAttributes, leadMs: Int, wanted: () -> Boolean, onStart: () -> Unit) {
        val step = rate / 20
        val track = AudioTrack.Builder().setAudioAttributes(out)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT), step * 4 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        var written = 0L
        suspend fun write(samples: FloatArray) {
            var at = 0
            while (at < samples.size && wanted()) {
                currentCoroutineContext().ensureActive()
                val n = track.write(samples, at, minOf(step, samples.size - at), AudioTrack.WRITE_BLOCKING)
                if (n <= 0) throw IOException("Sound output failed ($n)")
                at += n
                written += n
            }
        }
        try {
            for (samples in audio) {
                if (!wanted()) break
                if (written == 0L) {
                    track.play()
                    write(FloatArray(rate * leadMs / 1000))
                    onStart()
                }
                write(level(samples))
                write(FloatArray(rate * PAUSE_MS / 1000))
            }
            if (written == 0L || !wanted()) return
            // Let what is buffered play out. Short clips need the stop() to start at all.
            track.stop()
            val until = System.nanoTime() + 3_000_000_000L
            while (track.playbackHeadPosition < written && wanted() && System.nanoTime() < until) delay(20)
        } finally {
            runCatching { track.pause(); track.flush() }
            track.release()
        }
    }

    companion object {
        /** In the model's own order: five higher voices, then five lower. */
        val NAMES = listOf("Birch", "Willow", "Hazel", "Juniper", "Rowan", "Oak", "Cedar", "Ash", "Elm", "Alder")
        private const val SPEED = 1.1f
        private const val PAUSE_MS = 120

        /** Brings quiet sentences up so they carry over music and traffic. */
        internal fun level(samples: FloatArray): FloatArray {
            val peak = samples.maxOfOrNull { abs(it) } ?: 0f
            val gain = if (peak < 0.01f) 1f else (0.95f / peak).coerceAtMost(3f)
            return FloatArray(samples.size) { samples[it] * gain }
        }
    }
}
