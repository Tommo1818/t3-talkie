package io.github.tommo1818.t3talkie

import android.Manifest
import android.app.NotificationManager
import android.app.StatusBarManager
import android.app.UiModeManager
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
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.tommo1818.t3talkie.core.Buzz
import io.github.tommo1818.t3talkie.core.Host
import io.github.tommo1818.t3talkie.core.Model
import io.github.tommo1818.t3talkie.core.Outbox
import io.github.tommo1818.t3talkie.core.Project
import io.github.tommo1818.t3talkie.core.Recap
import io.github.tommo1818.t3talkie.core.SignedOutException
import io.github.tommo1818.t3talkie.core.T3Client
import io.github.tommo1818.t3talkie.core.Tap
import io.github.tommo1818.t3talkie.core.Tell
import io.github.tommo1818.t3talkie.core.ThreadInfo
import io.github.tommo1818.t3talkie.core.ThreadPage
import io.github.tommo1818.t3talkie.core.ThreadView
import io.github.tommo1818.t3talkie.core.Threads
import io.github.tommo1818.t3talkie.core.Unsent
import io.github.tommo1818.t3talkie.core.WalkState
import io.github.tommo1818.t3talkie.core.normaliseAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Where the user is, on top of the main screen. */
sealed interface Page {
    data object Settings : Page
    /** Who to follow, while on a walk. */
    data object Threads : Page
    data object NewThread : Page
    data class Thread(val id: String, val title: String) : Page
}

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
    val palette: Palette = Palette.Wallpaper,
    val brightness: Brightness = Brightness.Phone,
    val pages: List<Page> = emptyList(),
    val thread: ThreadView? = null,
    /** Null while they load. */
    val projects: List<Project>? = null,
    val starting: Boolean = false,
    val recap: Recap? = null,
    val speed: Float = 1f,
    val pauseMs: Long = 2_500,
    val between: Boolean = false,
    val morning: Int = -1,
    /** Waiting for a signal. */
    val unsent: List<Unsent> = emptyList(),
    val ramble: String? = null,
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
    fun startCatchUp() {}
    fun catchUp() {}
    fun ramble() {}
    fun setSpeed(v: Float) {}
    fun setPause(ms: Long) {}
    fun setBetween(v: Boolean) {}
    fun setMorning(hour: Int) {}
    fun discard(id: String) {}
    fun copyRamble() {}
    fun discardRamble() {}
    fun stop() {}
    fun talk() {}
    fun testHeadphones() {}
    fun getVoice() {}
    fun cancelVoice() {}
    fun pickVoice(v: Int) {}
    fun setPalette(v: Palette) {}
    fun setBrightness(v: Brightness) {}
    fun open(p: Page) {}
    fun back() {}
    /** An answer or message from a thread's own page. */
    fun write(t: Tap) {}
    fun earlier() {}
    fun stopAgent() {}
    fun startThread(p: Project, message: String) {}
    fun openInT3(link: String) {}
    fun closeRecap() {}
    fun openAssistantSettings() {}
    fun chooseLongPress() {}
}

class MainActivity : ComponentActivity(), Actions {
    companion object {
        /** Whether the user is looking at the app. */
        var onScreen = false
            private set
    }

    private var ui by mutableStateOf(Ui())
    private var signingIn: Job? = null
    private var afterPermission: (() -> Unit)? = null

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (granted(Manifest.permission.RECORD_AUDIO)) afterPermission?.invoke()
        else ui = ui.copy(error = "T3 Talkie needs the microphone to hear you. Allow it in Android's app settings.")
        afterPermission = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A walk that was cut off left its recap behind.
        Between.rescue(this, tell = false)
        Between.arrange(this)
        load()
        setContent {
            // The theme can change while the app is open, and the status bar icons have to follow it.
            val dark = isSystemInDarkTheme()
            LaunchedEffect(dark) {
                val clear = android.graphics.Color.TRANSPARENT
                val bars = SystemBarStyle.auto(clear, clear) { dark }
                enableEdgeToEdge(bars, bars)
            }
            val walk by WalkService.running.collectAsState()
            val state by (walk?.state ?: flowOf(null)).collectAsState(null)
            // The user can also change this by voice, and a walk's end leaves a recap.
            LaunchedEffect(walk == null, state?.threads?.map { it.id }) { load() }
            TalkieScreen(ui, if (walk == null) null else state ?: WalkState(), this)
        }
        if (ui.signedIn) refresh()
        if (savedInstanceState == null) openThread(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openThread(intent)
    }

    /** Someone tapped a notification about a thread. */
    private fun openThread(intent: Intent) {
        val id = intent.takeIf { it.action == Notices.OPEN }?.getStringExtra("thread") ?: return
        if (ui.signedIn && (ui.pages.lastOrNull() as? Page.Thread)?.id != id) open(Page.Thread(id, store.titles[id].orEmpty()))
    }

    override fun onResume() {
        super.onResume()
        onScreen = true
        // The rest may have been sent, or added to, in the background.
        load()
        // T3 may have signed us out during a walk.
        if (ui.signedIn && store.token == null) ui = ui.copy(signedIn = false, error = "T3 signed this phone out. Sign in again.")
    }

    private fun load() {
        ui = ui.copy(
            signedIn = store.token != null, address = store.address.orEmpty(), chosen = store.threadIds, model = store.hostModel,
            roundup = store.roundupMinutes, speakWhenFinished = store.speakWhenFinished, headphonesOnly = store.headphonesOnly,
            asides = store.asides, tell = store.tell, buzz = store.buzz, voice = store.voice, voiceReady = app.voiceFiles.ready(), mic = store.mic, press = store.press,
            palette = store.palette, brightness = store.brightness, recap = store.recap,
            speed = store.speed, pauseMs = store.pauseMs, between = store.between, morning = store.morning, unsent = store.unsent, ramble = store.ramble,
        )
    }

    private fun client(): T3Client? = store.address?.let { a -> store.token?.let { T3Client(a, it) } }

    override fun signIn(address: String) {
        signingIn?.cancel()
        signingIn = lifecycleScope.launch {
            try {
                val origin = normaliseAddress(address)
                ui = ui.copy(busy = "Approve T3 Talkie in the browser, then come back here", error = null)
                val token = signInWithBrowser(this@MainActivity, origin) {
                    lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                }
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
        Between.arrange(this)
        showing?.cancel()
        ui = Ui(address = store.address.orEmpty(), palette = store.palette, brightness = store.brightness)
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
                store.titles = list.associate { it.id to it.title }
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
        val walk = WalkService.running.value
        ui = ui.copy(error = null)
        if (id !in store.threadIds) {
            store.threadIds += id
            walk?.follow(id)
        } else if (walk == null || walk.unfollow(id)) {
            store.threadIds -= id
        } else {
            ui = ui.copy(error = "T3 Talkie needs at least one thread while it's on. Follow another first, or turn it off.")
        }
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
    override fun setPalette(v: Palette) { store.palette = v; load() }
    override fun setBrightness(v: Brightness) {
        store.brightness = v
        load()
        // Android remembers this, and uses it for the launch screen too.
        getSystemService(UiModeManager::class.java).setApplicationNightMode(v.mode)
    }
    override fun setPress(v: PressMode) { store.press = v; load() }

    override fun setSpeed(v: Float) { store.speed = v; load(); sample("This is how fast I'll talk. Two bugs are fixed, and all 312 tests pass.") }
    override fun setPause(ms: Long) { store.pauseMs = ms; load() }
    override fun setBetween(v: Boolean) = notifying(v) {
        store.between = v
        // Only what happens from now on is news.
        if (v) store.marks = null
        Between.arrange(this)
        load()
    }
    override fun setMorning(hour: Int) = notifying(hour >= 0) {
        store.morning = hour
        Between.setMorning(this)
        load()
    }
    override fun discard(id: String) { Outbox(store).remove(id); load() }
    override fun copyRamble() {
        store.ramble?.let { getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Ramble", it)) }
    }
    override fun discardRamble() { store.ramble = null; load() }
    override fun catchUp() { WalkService.running.value?.catchUp() }
    override fun ramble() { WalkService.running.value?.ramble() }

    private val askToNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) afterNotify?.invoke() else ui = ui.copy(error = "Notifications are off for T3 Talkie. Allow them in Android's app settings.")
        afterNotify = null
    }
    private var afterNotify: (() -> Unit)? = null

    private fun notifying(needed: Boolean, then: () -> Unit) {
        if (!needed || Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)) return then()
        afterNotify = then
        askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun start() = begin(catchUp = false)
    override fun startCatchUp() = begin(catchUp = true)

    private fun begin(catchUp: Boolean) = withPermission(notifications = true) {
        if (store.tell == Tell.Notifications && !getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            ui = ui.copy(error = "Notifications are off for T3 Talkie. Allow them in Settings, or choose Voice.")
        } else {
            ui = ui.copy(error = null)
            WalkService.start(this, catchUp)
        }
    }
    override fun stop() = WalkService.stop(this)
    override fun talk() { WalkService.running.value?.talk() }

    override fun testHeadphones() = withPermission {
        lifecycleScope.launch {
            val voice = PhoneVoice(this@MainActivity, store, null)
            try {
                ui = ui.copy(testResult = "Listen, then say something after the tone.")
                voice.speak("This is T3 Talkie. After the tone, say what you had for breakfast.")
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

    private var showing: Job? = null
    private var page: ThreadPage? = null

    override fun open(p: Page) = go(ui.pages + p)
    override fun back() = go(ui.pages.dropLast(1))

    private fun go(to: List<Page>) {
        showing?.cancel()
        page = null
        ui = ui.copy(pages = to, thread = null, error = null)
        val c = client() ?: return
        when (val top = to.lastOrNull()) {
            is Page.Thread -> {
                val t = ThreadPage(Threads(c), top.id, top.title, Outbox(store)).also { page = it }
                showing = lifecycleScope.launch {
                    launch { t.view.collect { ui = ui.copy(thread = it) } }
                    // Only while it's on screen.
                    repeatOnLifecycle(Lifecycle.State.STARTED) {
                        while (true) {
                            signedIn { t.refresh() }
                            delay(4_000)
                        }
                    }
                }
            }
            Page.NewThread -> showing = lifecycleScope.launch {
                try {
                    signedIn { ui = ui.copy(projects = Threads(c).projects()) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ui = ui.copy(error = "Can't read your projects. ${e.message.orEmpty()}")
                }
            }
            Page.Threads, null -> refresh()
            Page.Settings -> {}
        }
    }

    private suspend fun signedIn(block: suspend () -> Unit) = try {
        block()
    } catch (e: SignedOutException) {
        store.token = null
        ui = ui.copy(signedIn = false, pages = emptyList(), thread = null, error = "T3 signed this phone out. Sign in again.")
        showing?.cancel()
        Unit
    }

    override fun write(t: Tap) {
        val p = page ?: return
        val title = p.view.value.title
        lifecycleScope.launch {
            signedIn { if (p.tap(t) && t.requestId == null) WalkService.running.value?.wrote(title, t.text.trim()) }
            Between.arrange(this@MainActivity)
            load()
        }
    }
    override fun earlier() { page?.let { lifecycleScope.launch { signedIn { it.earlier() } } } }
    override fun stopAgent() { page?.let { lifecycleScope.launch { signedIn { it.stop() } } } }

    override fun startThread(p: Project, message: String) {
        val c = client() ?: return
        if (ui.starting) return
        ui = ui.copy(starting = true, error = null)
        lifecycleScope.launch {
            try {
                signedIn {
                    val id = Threads(c).launch(p, message.trim())
                    store.threadIds += id
                    WalkService.running.value?.run {
                        follow(id, fromStart = true)
                        wrote("a new thread", message.trim())
                    }
                    load()
                    // Leaves the form behind, unless the user already did.
                    if (ui.pages.lastOrNull() == Page.NewThread) go(ui.pages.dropLast(1) + Page.Thread(id, "New thread")) else refresh()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui = ui.copy(error = "It didn't start. ${e.message.orEmpty()}")
            } finally {
                ui = ui.copy(starting = false)
            }
        }
    }

    override fun openInT3(link: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link))) }
    }
    override fun closeRecap() { store.recap = null; load() }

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
        val name = NaturalVoice.NAMES.getOrNull(v)
        sample(if (name == null) "This is the basic voice. It has other qualities." else "Hi, I'm $name. Two bugs are fixed, and all 312 tests pass. Shall we keep going?")
    }

    private fun sample(words: String) {
        val before = preview
        preview = lifecycleScope.launch {
            before?.cancel()
            before?.join()
            val voice = PhoneVoice(this@MainActivity, store, null)
            try {
                voice.speak(words)
            } finally {
                voice.close()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        onScreen = false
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
