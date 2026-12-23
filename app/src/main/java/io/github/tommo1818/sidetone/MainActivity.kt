package io.github.tommo1818.sidetone

import android.Manifest
import android.app.NotificationManager
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import io.github.tommo1818.sidetone.core.Buzz
import io.github.tommo1818.sidetone.core.Host
import io.github.tommo1818.sidetone.core.Model
import io.github.tommo1818.sidetone.core.SignedOutException
import io.github.tommo1818.sidetone.core.T3Client
import io.github.tommo1818.sidetone.core.Tap
import io.github.tommo1818.sidetone.core.Tell
import io.github.tommo1818.sidetone.core.ThreadInfo
import io.github.tommo1818.sidetone.core.Threads
import io.github.tommo1818.sidetone.core.WalkState
import io.github.tommo1818.sidetone.core.normaliseAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** Everything the screens show, so they can be drawn without a phone or a server. */
data class Ui(
    val signedIn: Boolean = false,
    val address: String = "",
    val busy: String? = null,
    val error: String? = null,
    val threads: List<ThreadInfo> = emptyList(),
    val chosen: Set<String> = emptySet(),
    val models: List<Model> = emptyList(),
    val model: Model? = null,
    val roundup: Int = 10,
    val speakWhenFinished: Boolean = true,
    val headphonesOnly: Boolean = false,
    val asides: Boolean = true,
    val tell: Tell = Tell.Voice,
    val buzz: Boolean = true,
    /** Whether Android lets the app offer its Quick Settings tile. */
    val canAddTile: Boolean = Build.VERSION.SDK_INT >= 33,
    val mic: MicChoice = MicChoice.Headphones,
    val press: PressMode = PressMode.Smart,
    val testResult: String? = null,
    /** -1 is the phone's basic voice. */
    val voice: Int = 0,
    val voiceReady: Boolean = false,
    val voiceProgress: Float? = null,
    val voiceError: String? = null,
)

interface Actions {
    fun signIn(address: String) {}
    fun cancelSignIn() {}
    fun signOut() {}
    fun refresh() {}
    fun toggleThread(id: String) {}
    fun setModel(m: Model) {}
    fun setRoundup(minutes: Int) {}
    fun setSpeakWhenFinished(v: Boolean) {}
    fun setHeadphonesOnly(v: Boolean) {}
    fun setAsides(v: Boolean) {}
    fun setTell(v: Tell) {}
    fun setBuzz(v: Boolean) {}
    fun addTile() {}
    fun notificationSettings() {}
    fun tap(t: Tap) {}
    fun setMic(v: MicChoice) {}
    fun setPress(v: PressMode) {}
    fun start() {}
    fun stop() {}
    fun talk() {}
    fun testHeadphones() {}
    fun getVoice() {}
    fun cancelVoice() {}
    fun pickVoice(v: Int) {}
    fun openAssistantSettings() {}
    fun chooseLongPress() {}
}

class MainActivity : ComponentActivity(), Actions {
    private var ui by mutableStateOf(Ui())
    private var signingIn: Job? = null
    private var afterPermission: (() -> Unit)? = null

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (granted(Manifest.permission.RECORD_AUDIO)) afterPermission?.invoke()
        else ui = ui.copy(error = "Sidetone needs the microphone to hear you. Allow it in Android's app settings.")
        afterPermission = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so the status bar icons have to be light whatever the phone's theme.
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        load()
        setContent {
            val walk by WalkService.running.collectAsState()
            val state by (walk?.state ?: flowOf(null)).collectAsState(null)
            SidetoneScreen(ui, if (walk == null) null else state ?: WalkState(), this)
        }
        if (ui.signedIn) refresh()
    }

    override fun onResume() {
        super.onResume()
        // T3 may have signed us out during a walk.
        if (ui.signedIn && store.token == null) ui = ui.copy(signedIn = false, error = "T3 signed this phone out. Sign in again.")
    }

    private fun load() {
        ui = ui.copy(
            signedIn = store.token != null, address = store.address.orEmpty(), chosen = store.threadIds, model = store.hostModel,
            roundup = store.roundupMinutes, speakWhenFinished = store.speakWhenFinished, headphonesOnly = store.headphonesOnly,
            asides = store.asides, tell = store.tell, buzz = store.buzz, voice = store.voice, voiceReady = app.voiceFiles.ready(), mic = store.mic, press = store.press,
        )
    }

    private fun client(): T3Client? = store.address?.let { a -> store.token?.let { T3Client(a, it) } }

    override fun signIn(address: String) {
        signingIn?.cancel()
        signingIn = lifecycleScope.launch {
            try {
                val origin = normaliseAddress(address)
                ui = ui.copy(busy = "Approve Sidetone in the browser, then come back here", error = null)
                val token = signInWithBrowser(this@MainActivity, origin)
                if (origin != store.address) store.forgetServer()
                store.address = origin
                store.token = token
                load()
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui = ui.copy(error = e.message ?: "Sign-in failed")
            } finally {
                ui = ui.copy(busy = null)
            }
        }
    }

    override fun cancelSignIn() { signingIn?.cancel() }

    override fun signOut() {
        stop()
        val c = client()
        store.forgetServer()
        ui = Ui(address = store.address.orEmpty())
        lifecycleScope.launch { runCatching { c?.signOut() } }
    }

    override fun refresh() {
        val c = client() ?: return
        lifecycleScope.launch {
            ui = ui.copy(error = null)
            try {
                val t = Threads(c)
                val list = t.list().filter { it.id != store.hostThread }
                // Threads that were settled or deleted since would only cause errors on a walk.
                val chosen = store.threadIds.intersect(list.map { it.id }.toSet())
                store.threadIds = chosen
                val models = t.models()
                if (store.hostModel == null || models.none { it.key == store.hostModel?.key }) store.hostModel = Host.pickModel(models)
                ui = ui.copy(threads = list, chosen = chosen, models = models, model = store.hostModel)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignedOutException) {
                store.token = null
                ui = ui.copy(signedIn = false, error = "T3 signed this phone out. Sign in again.")
            } catch (e: Exception) {
                ui = ui.copy(error = "Can't reach T3. ${e.message.orEmpty()}")
            }
        }
    }

    override fun toggleThread(id: String) {
        store.threadIds = if (id in store.threadIds) store.threadIds - id else store.threadIds + id
        load()
    }
    override fun setModel(m: Model) { store.hostModel = m; load() }
    override fun setRoundup(minutes: Int) { store.roundupMinutes = minutes; load() }
    override fun setSpeakWhenFinished(v: Boolean) { store.speakWhenFinished = v; load() }
    override fun setHeadphonesOnly(v: Boolean) { store.headphonesOnly = v; load() }
    override fun setAsides(v: Boolean) { store.asides = v; load() }
    override fun setTell(v: Tell) { store.tell = v; load() }
    override fun setBuzz(v: Boolean) {
        store.buzz = v
        load()
        if (v) Notices(this, store).buzz(Buzz.NeedsYou)
    }
    override fun addTile() {
        if (Build.VERSION.SDK_INT < 33) return
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, WalkTile::class.java), getString(R.string.app_name), Icon.createWithResource(this, R.drawable.ic_note), mainExecutor,
        ) {}
    }
    override fun notificationSettings() =
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    override fun tap(t: Tap) { WalkService.running.value?.tap(t) }
    override fun setMic(v: MicChoice) { store.mic = v; load() }
    override fun setPress(v: PressMode) { store.press = v; load() }

    override fun start() = withPermission(notifications = true) {
        if (store.tell == Tell.Notifications && !getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            ui = ui.copy(error = "Notifications are off for Sidetone. Allow them in Notification settings below, or choose Voice.")
        } else {
            ui = ui.copy(error = null)
            WalkService.start(this)
        }
    }
    override fun stop() = WalkService.stop(this)
    override fun talk() { WalkService.running.value?.talk() }

    override fun testHeadphones() = withPermission {
        lifecycleScope.launch {
            val voice = PhoneVoice(this@MainActivity, store, null)
            try {
                ui = ui.copy(testResult = "Listen, then say something after the tone.")
                voice.speak("This is Sidetone. After the tone, say what you had for breakfast.")
                val said = voice.listen(8_000)
                ui = ui.copy(
                    testResult = if (said == null) "I didn't hear anything through the ${voice.lastMic} microphone. Try the other microphone setting."
                    else "Heard “$said” through the ${voice.lastMic} microphone.",
                )
                voice.speak(if (said == null) "I didn't hear anything." else "I heard: $said")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui = ui.copy(testResult = "The test failed: ${e.message}")
            } finally {
                voice.close()
            }
        }
    }

    private var fetching: Job? = null
    private var preview: Job? = null

    override fun getVoice() {
        if (fetching?.isActive == true) return
        fetching = lifecycleScope.launch {
            ui = ui.copy(voiceProgress = 0f, voiceError = null)
            try {
                var shown = 0f
                app.voiceFiles.download { p ->
                    if (p - shown >= .01f || p == 1f) {
                        shown = p
                        runOnUiThread { if (ui.voiceProgress != null) ui = ui.copy(voiceProgress = p) }
                    }
                }
                // The engine may have looked before the files were there.
                app.natural.unload()
                load()
                pickVoice(maxOf(store.voice, 0))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui = ui.copy(voiceError = e.message ?: "The voice download failed")
            } finally {
                ui = ui.copy(voiceProgress = null)
            }
        }
    }

    override fun cancelVoice() { fetching?.cancel() }

    override fun pickVoice(v: Int) {
        store.voice = v
        load()
        val before = preview
        preview = lifecycleScope.launch {
            before?.cancel()
            before?.join()
            val voice = PhoneVoice(this@MainActivity, store, null)
            try {
                val name = NaturalVoice.NAMES.getOrNull(v)
                voice.speak(if (name == null) "This is the basic voice. It has other qualities." else "Hi, I'm $name. Two bugs are fixed, and all 312 tests pass. Shall we keep walking?")
            } finally {
                voice.close()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        preview?.cancel()
        // It holds a few hundred megabytes, so don't keep it for a screen nobody is looking at.
        if (WalkService.running.value == null && !isChangingConfigurations) app.natural.unload()
    }

    override fun openAssistantSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
            .onFailure { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
    }

    /** Android asks which app should answer. A headset sends this same request on a long press. */
    override fun chooseLongPress() {
        runCatching { startActivity(Intent(Intent.ACTION_VOICE_COMMAND)) }
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun withPermission(notifications: Boolean = false, then: () -> Unit) {
        val wanted = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filterNot(::granted)
        val must = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (notifications && Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (must.none { it in wanted }) {
            then()
        } else {
            afterPermission = then
            ask.launch(wanted.toTypedArray())
        }
    }
}
