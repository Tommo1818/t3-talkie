package io.github.tommo1818.t3talkie

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import io.github.tommo1818.t3talkie.core.Host
import io.github.tommo1818.t3talkie.core.Phase
import io.github.tommo1818.t3talkie.core.T3Client
import io.github.tommo1818.t3talkie.core.Threads
import io.github.tommo1818.t3talkie.core.Walk
import io.github.tommo1818.t3talkie.core.WalkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            Notices.STOP -> stopSelf()
            Notices.TALK -> walk?.talk() ?: stopSelf()
            Notices.TAP -> walk?.tap(Notices.readTap(intent)) ?: stopSelf()
            Notices.START -> if (walk == null) begin()
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        val address = store.address
        val token = store.token
        val n = Notices(this, store).also { notices = it }
        n.clear(Walk.ENDED)
        store.recap = null
        // Started from the open app, which is what lets the microphone keep working in a pocket.
        startForeground(Notices.ID, n.card(WalkState()), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        if (address == null || token == null || store.threadIds.isEmpty()) return stopSelf()
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "t3talkie:walk").apply { acquire(12 * 60 * 60_000L) }
        val b = HeadphoneButton(this) { walk?.talk() }.also { button = it }
        val v = PhoneVoice(this, store, b).also { voice = it }
        val t3 = T3Client(address, token)
        val w = Walk(Threads(t3), Host(t3, store), v, store.walkSettings(), n, onFollowing = { store.threadIds = it }).also { walk = it }
        _running.value = w
        scope.launch {
            // A tap counts as a change, or a typed reply would keep its spinner.
            w.state.distinctUntilChangedBy { listOf(it.phase, it.question, it.working, it.taps, it.recipients) }.collect(n::update)
        }
        scope.launch {
            w.run()
            if (w.state.value.phase == Phase.SignedOut) store.token = null
            stopSelf()
        }
    }

    override fun onDestroy() {
        walk?.recap()?.let { store.recap = it }
        scope.cancel()
        button?.destroy()
        voice?.close()
        app.natural.unload()
        notices?.close()
        wake?.let { if (it.isHeld) it.release() }
        walk = null
        _running.value = null
        super.onDestroy()
    }

    companion object {
        private val _running = MutableStateFlow<Walk?>(null)
        val running: StateFlow<Walk?> = _running

        fun start(c: Context) { c.startForegroundService(Intent(c, WalkService::class.java).setAction(Notices.START)) }
        fun stop(c: Context) { c.stopService(Intent(c, WalkService::class.java)) }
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
