package io.github.tommo1818.t3talkie

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import io.github.tommo1818.t3talkie.core.Cue
import io.github.tommo1818.t3talkie.core.Tell
import io.github.tommo1818.t3talkie.core.Voice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** Android's own speech engines, routed to whatever headphones are connected. Use from the main thread. */
class PhoneVoice(private val context: Context, private val store: Store, private val presses: HeadphoneButton?) : Voice {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val ready = CompletableDeferred<Boolean>()
    private val speaking = mutableMapOf<String, CompletableDeferred<Unit>>()
    private var focus: AudioFocusRequest? = null
    /** Some speech engines can't take audio from another app, so remember that and let them record. */
    private var engineRecords = Build.VERSION.SDK_INT < 33
    private var feedFailures = 0
    /** Bluetooth needs a moment to go back from call audio, and would swallow the first words. */
    private var leavingCall = false
    private var cloudEngine = false
    /** The microphone used last, for the headphone test. */
    var lastMic: String = "phone"
        private set

    private val speechOut = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    private val tts: TextToSpeech = TextToSpeech(context) { ready.complete(it == TextToSpeech.SUCCESS) }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) = end(id)
            override fun onStop(id: String, interrupted: Boolean) = end(id)
            @Deprecated("Deprecated in Java") override fun onError(id: String) = end(id)
            override fun onError(id: String, code: Int) = end(id)
            private fun end(id: String) { synchronized(speaking) { speaking.remove(id) }?.complete(Unit) }
        })
    }

    /** Headphones came out mid-walk. Stay quiet until they are back or the user asks. */
    private var hushed = false

    override fun pressed() { hushed = false }

    /** Headphones just came out. Without this the sentence would finish on the loudspeaker. */
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            hushed = true
            hush()
        }
    }

    init {
        context.registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }

    private val natural = context.app.natural

    // In notification mode it may never speak, so it isn't worth the memory until it does.
    init { if (store.voice >= 0 && store.tell != Tell.Notifications) natural.load() }

    private fun hush() {
        tts.stop()
        natural.stop()
    }

    fun headphones(): AudioDeviceInfo? =
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type in HEADPHONES }

    override fun busy(): Boolean =
        audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_RINGTONE ||
            audio.mode == AudioManager.MODE_IN_COMMUNICATION || noOutput()

    private fun noOutput(): Boolean {
        if (headphones() != null) {
            hushed = false
            return false
        }
        return hushed || store.headphonesOnly
    }

    override suspend fun speak(text: String) = withContext(Dispatchers.Main) {
        if (store.voice >= 0) {
            val own = takeFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            try {
                val lead = if (leavingCall) 1_000 else 250
                if (natural.speak(text, store.voice, speechOut, lead)) {
                    leavingCall = false
                    return@withContext
                }
            } finally {
                if (own) dropFocus()
            }
        }
        if (withTimeoutOrNull(5_000) { ready.await() } != true) {
            Log.w(TAG, "No text-to-speech engine")
            return@withContext
        }
        tts.setAudioAttributes(speechOut)
        val own = takeFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        val id = UUID.randomUUID().toString()
        val done = CompletableDeferred<Unit>()
        synchronized(speaking) { speaking[id] = done }
        try {
            // Bluetooth links sleep when quiet and would swallow the first word.
            tts.playSilentUtterance(if (leavingCall) 1_000 else 250, TextToSpeech.QUEUE_FLUSH, null)
            leavingCall = false
            if (tts.speak(text, TextToSpeech.QUEUE_ADD, null, id) == TextToSpeech.SUCCESS) {
                withTimeoutOrNull(10_000L + text.length * 150L) { done.await() }
            }
        } finally {
            synchronized(speaking) { speaking.remove(id) }
            tts.stop()
            if (own) dropFocus()
        }
    }

    override suspend fun conversation(active: Boolean) = withContext(NonCancellable + Dispatchers.Main) {
        if (active) takeFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) else dropFocus()
        Unit
    }

    override fun pressWindow(openForMs: Long) { presses?.open(openForMs) }

    private fun takeFocus(gain: Int): Boolean {
        if (focus != null) return false
        val f = AudioFocusRequest.Builder(gain).setAudioAttributes(speechOut)
            // A call or another app needs the sound now.
            .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) hush() }
            .build()
        audio.requestAudioFocus(f)
        focus = f
        return true
    }

    private fun dropFocus() {
        focus?.let { audio.abandonAudioFocusRequest(it) }
        focus = null
    }

    // ---- Listening ----

    override suspend fun listen(waitMs: Long): String? = withContext(Dispatchers.Main) {
        val own = takeFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        try {
            val mic = openMic()
            var feed = !engineRecords
            for (attempt in 0 until 4) {
                tone(LISTENING, call = mic != null)
                val r = recognise(waitMs, mic, feed)
                if (r is Heard.Words) {
                    if (feed) feedFailures = 0
                    return@withContext r.text
                }
                val code = (r as Heard.Failed).code
                if (code in LANGUAGE_ERRORS && !cloudEngine) {
                    cloudEngine = true
                } else if (attempt > 0 && feed) {
                    // Failed twice with our audio, so let the engine record. Only a pattern makes that permanent.
                    feed = false
                    if (++feedFailures >= 2) engineRecords = true
                }
                delay(250)
            }
            throw IllegalStateException("Speech recognition isn't working on this phone")
        } finally {
            if (audio.communicationDevice?.type in HEADSET_MICS) {
                leavingCall = audio.communicationDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                audio.clearCommunicationDevice()
            }
            if (own) dropFocus()
        }
    }

    /** Switches to the headphones' microphone. Null means the phone's own is used. */
    private suspend fun openMic(): AudioDeviceInfo? {
        lastMic = "phone"
        if (store.mic == MicChoice.Phone) return null
        val device = HEADSET_MICS.firstNotNullOfOrNull { type -> audio.availableCommunicationDevices.firstOrNull { it.type == type } } ?: return null
        if (!audio.setCommunicationDevice(device)) return null
        // Bluetooth takes a moment to open its microphone link.
        val up = withTimeoutOrNull(4_000) {
            while (audio.communicationDevice?.id != device.id) delay(50)
            if (device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) delay(400)
            true
        }
        if (up == null) {
            audio.clearCommunicationDevice()
            return null
        }
        lastMic = device.productName?.toString() ?: "headphones"
        return device
    }

    private sealed class Heard(val text: String?) {
        class Words(text: String?) : Heard(text)
        class Failed(val code: Int) : Heard(null)
    }

    private suspend fun recognise(waitMs: Long, mic: AudioDeviceInfo?, feed: Boolean): Heard = coroutineScope {
        val onDevice = !cloudEngine && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(context)) throw IllegalStateException("This phone has no speech recognition")
        val engine = if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
        val result = CompletableDeferred<Heard>()
        var started = false
        var partial: String? = null
        engine.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() { started = true }
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(t: Int, p: Bundle?) {}
            override fun onPartialResults(p: Bundle?) { words(p)?.let { started = true; partial = it } }
            override fun onResults(p: Bundle?) { result.complete(Heard.Words(words(p) ?: partial)) }
            override fun onError(code: Int) {
                Log.i(TAG, "Recognition ended with $code (onDevice=$onDevice feed=$feed)")
                result.complete(
                    when (code) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> Heard.Words(partial)
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> Heard.Words(null)
                        else -> if (partial != null) Heard.Words(partial) else Heard.Failed(code)
                    },
                )
            }
            private fun words(p: Bundle?) =
                p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()?.ifEmpty { null }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, END_SILENCE_MS)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, END_SILENCE_MS)
        var pipe: ParcelFileDescriptor? = null
        try {
            if (feed && Build.VERSION.SDK_INT >= 33) {
                val (read, write) = ParcelFileDescriptor.createPipe()
                pipe = read
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
                // Starts at once, so the pipe is always closed even if this is cancelled straight away.
                val recorder = launch(Dispatchers.IO, start = CoroutineStart.ATOMIC) { record(write, mic, waitMs) }
                engine.startListening(intent)
                // Some engines never answer once the audio ends, so don't wait on them for long.
                val limit = launch {
                    recorder.join()
                    delay(4_000)
                    result.complete(Heard.Words(partial))
                }
                val r = withTimeoutOrNull(waitMs + MAX_SPEECH_MS) { result.await() }
                limit.cancel()
                recorder.cancel()
                r ?: Heard.Words(partial)
            } else {
                engine.startListening(intent)
                // Engines give up on silence at different times, so apply our own limit too.
                val early = withTimeoutOrNull(waitMs) { result.await() }
                val r = early ?: if (started) withTimeoutOrNull(MAX_SPEECH_MS) { result.await() } else null
                r ?: Heard.Words(partial)
            }
        } finally {
            engine.cancel()
            engine.destroy()
            pipe?.close()
        }
    }

    /** Streams the microphone to the speech engine until the user stops talking. */
    private suspend fun record(out: ParcelFileDescriptor, mic: AudioDeviceInfo?, waitMs: Long) {
        ParcelFileDescriptor.AutoCloseOutputStream(out).use { sink ->
            var rec: AudioRecord? = null
            try {
                val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE / 5)
                // Bluetooth microphones are only reachable through the call path.
                val source = if (mic != null) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
                @Suppress("MissingPermission") // Checked before a walk can start.
                rec = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size * 2)
                check(rec.state == AudioRecord.STATE_INITIALIZED) { "Microphone unavailable" }
                rec.startRecording()
                val buf = ByteArray(RATE / 50 * 2 * 2) // 40 ms
                val end = SpeechEnd(waitMs, END_SILENCE_MS)
                while (currentCoroutineContextActive()) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) break
                    sink.write(buf, 0, n)
                    if (end.done(loudness(buf, n), n * 1000L / (RATE * 2))) break
                }
            } catch (e: java.io.IOException) {
                Log.i(TAG, "Speech engine closed the audio early")
            } finally {
                rec?.let { runCatching { it.stop() }; it.release() }
            }
        }
    }

    private suspend fun currentCoroutineContextActive() = kotlin.coroutines.coroutineContext.isActive

    private fun loudness(b: ByteArray, n: Int): Double {
        var sum = 0.0
        for (i in 0 until n - 1 step 2) {
            val s = ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xff)).toDouble()
            sum += s * s
        }
        return sqrt(sum / (n / 2))
    }

    // ---- Tones ----

    override suspend fun cue(cue: Cue) = when (cue) {
        Cue.Listening -> Unit // Played by listen(), once the microphone is really open.
        Cue.Thinking -> tone(listOf(440.0 to 60), call = false)
        Cue.Sent -> tone(listOf(660.0 to 70, 880.0 to 110), call = false)
        Cue.Unanswered -> tone(listOf(520.0 to 140, 390.0 to 220), call = false)
    }

    private suspend fun tone(notes: List<Pair<Double, Int>>, call: Boolean) = withContext(Dispatchers.IO) {
        val rate = 24_000
        val lead = if (call) 0 else if (leavingCall) rate else rate / 8
        if (!call) leavingCall = false
        val pcm = ShortArray(lead) + notes.flatMap { (hz, ms) ->
            val n = rate * ms / 1000
            List(n) { i ->
                val fade = minOf(1.0, i / 240.0, (n - i) / 240.0)
                (sin(2 * PI * hz * i / rate) * fade * 7000).toInt().toShort()
            }
        }.toShortArray()
        val usage = if (call) AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING else AudioAttributes.USAGE_ASSISTANT
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            delay(pcm.size * 1000L / rate + 60)
        } finally {
            track.release()
        }
    }

    fun close() {
        runCatching { context.unregisterReceiver(unplugged) }
        audio.clearCommunicationDevice()
        dropFocus()
        tts.shutdown()
    }

    private companion object {
        const val TAG = "T3 Talkie"
        const val RATE = 16_000
        const val END_SILENCE_MS = 1_600L
        const val MAX_SPEECH_MS = 60_000L
        val LANGUAGE_ERRORS = setOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        val LISTENING = listOf(880.0 to 110)
        val HEADSET_MICS = listOf(
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
        )
        val HEADPHONES = HEADSET_MICS + listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_USB_DEVICE,
        )
    }
}
