package io.github.tommo1818.t3talkie

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import io.github.tommo1818.t3talkie.core.Alert
import io.github.tommo1818.t3talkie.core.Host
import io.github.tommo1818.t3talkie.core.Phase
import io.github.tommo1818.t3talkie.core.T3Client
import io.github.tommo1818.t3talkie.core.Threads
import io.github.tommo1818.t3talkie.core.Walk
import io.github.tommo1818.t3talkie.core.WalkState
import io.github.tommo1818.t3talkie.core.marksToJson
import io.github.tommo1818.t3talkie.core.parseMarks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

/** Keeps a walk going with the screen off. */
class WalkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var walk: Walk? = null
    private var voice: PhoneVoice? = null
    private var button: HeadphoneButton? = null
    private var notices: Notices? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    /** Set before every way of ending a walk that is meant. */
    private var meant = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            Notices.STOP -> end()
            Notices.TALK -> walk?.talk() ?: end()
            Notices.TAP -> walk?.tap(Notices.readTap(intent)) ?: run { Between.tap(this, Notices.readTap(intent)); end() }
            Notices.READ -> {
                intent.getStringExtra("key")?.let { key -> (notices ?: Notices(this, store)).clear(key) }
                if (walk == null) end()
            }
            Notices.START -> {
                if (walk == null) begin()
                if (intent.getBooleanExtra(Notices.CATCH_UP, false)) walk?.catchUp()
            }
            // Android closed the app during a walk and has now brought it back. The microphone can only start from the screen.
            null -> { Between.rescue(this); end() }
        }
        return START_STICKY
    }

    private fun end() {
        meant = true
        stopSelf()
    }

    private fun begin() {
        val address = store.address
        val token = store.token
        val n = Notices(this, store).also { notices = it }
        n.clear(Walk.ENDED)
        n.clear(Notices.CATCH_UP)
        store.recap = null
        store.live = null
        // Started from the open app, which is what lets the microphone keep working in a pocket.
        startForeground(Notices.ID, n.card(WalkState()), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        if (address == null || token == null || store.threadIds.isEmpty()) return end()
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "t3talkie:walk").apply { acquire(12 * 60 * 60_000L) }
        val b = HeadphoneButton(this) { walk?.talk() }.also { button = it }
        val v = PhoneVoice(this, store, b).also { voice = it }
        val t3 = T3Client(address, token)
        val w = Walk(Threads(t3), Host(t3, store), v, store.walkSettings(), n, onFollowing = { store.threadIds = it }, shelf = store).also { walk = it }
        _running.value = w
        Between.arrange(this, walking = true)
        scope.launch {
            // Android may close the app without a word, so there is always a recent recap.
            while (true) {
                delay(20_000)
                keepNotes(w)
            }
        }
        scope.launch {
            // A tap counts as a change, or a typed reply would keep its spinner.
            w.state.distinctUntilChangedBy { listOf(it.phase, it.question, it.working, it.taps, it.recipients) }.collect(n::update)
        }
        scope.launch {
            w.run()
            if (w.state.value.phase == Phase.SignedOut) store.token = null
            end()
        }
    }

    private fun keepNotes(w: Walk) {
        store.live = w.recap()
        store.marks = marksToJson(parseMarks(store.marks) + w.marks())
        store.titles += w.state.value.threads.associate { it.id to it.title }
    }

    override fun onDestroy() {
        val w = walk
        w?.let(::keepNotes)
        store.recap = store.live ?: store.recap
        store.live = null
        scope.cancel()
        button?.destroy()
        voice?.close()
        app.natural.unload()
        notices?.close()
        wake?.let { if (it.isHeld) it.release() }
        walk = null
        _running.value = null
        if (w != null) {
            if (!meant && !stopping) Notices(this, store).alert(Alert(Alert.Kind.Problem, Walk.ENDED, "Your walk was cut off", "Android stopped it. Tap to see what happened up to then, and to start again."))
            Between.arrange(this, walking = false)
        }
        stopping = false
        super.onDestroy()
    }

    companion object {
        private val _running = MutableStateFlow<Walk?>(null)
        val running: StateFlow<Walk?> = _running

        private var stopping = false

        fun start(c: Context, catchUp: Boolean = false) {
            c.startForegroundService(Intent(c, WalkService::class.java).setAction(Notices.START).putExtra(Notices.CATCH_UP, catchUp))
        }
        fun stop(c: Context) { stopping = running.value != null; c.stopService(Intent(c, WalkService::class.java)) }
    }
}

val Phase.label get() = when (this) {
    Phase.Connecting -> "Connecting"
    Phase.Watching -> "Following your threads"
    Phase.Speaking -> "Speaking"
    Phase.Listening -> "Listening"
    Phase.Thinking -> "Thinking"
    Phase.Offline -> "Can't reach T3, retrying"
    Phase.SignedOut -> "Signed out of T3"
}
