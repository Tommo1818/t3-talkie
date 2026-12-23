package io.github.tommo1818.sidetone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import io.github.tommo1818.sidetone.core.Host
import io.github.tommo1818.sidetone.core.Phase
import io.github.tommo1818.sidetone.core.T3Client
import io.github.tommo1818.sidetone.core.Threads
import io.github.tommo1818.sidetone.core.Walk
import io.github.tommo1818.sidetone.core.WalkState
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
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> stopSelf()
            TALK -> walk?.talk() ?: stopSelf()
            START -> if (walk == null) begin()
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        val address = store.address
        val token = store.token
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Walk", NotificationManager.IMPORTANCE_LOW))
        // Started from the open app, which is what lets the microphone keep working in a pocket.
        startForeground(1, notification(WalkState()), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        if (address == null || token == null || store.threadIds.isEmpty()) return stopSelf()
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sidetone:walk").apply { acquire(12 * 60 * 60_000L) }
        val b = HeadphoneButton(this) { walk?.talk() }.also { button = it }
        val v = PhoneVoice(this, store, b).also { voice = it }
        val t3 = T3Client(address, token)
        val w = Walk(Threads(t3), Host(t3, store), v, store.walkSettings()).also { walk = it }
        _running.value = w
        scope.launch {
            w.state.distinctUntilChangedBy { it.phase to it.waiting }.collect {
                getSystemService(NotificationManager::class.java).notify(1, notification(it))
            }
        }
        scope.launch {
            w.run()
            if (w.state.value.phase == Phase.SignedOut) store.token = null
            stopSelf()
        }
    }

    private fun notification(s: WalkState): Notification {
        fun service(action: String) = PendingIntent.getForegroundService(
            this, action.hashCode(), Intent(this, WalkService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(if (s.waiting != null) "Waiting for your answer" else s.phase.label)
            .setContentText(s.waiting)
            .setContentIntent(open)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null, "Talk", service(TALK)).build())
            .addAction(Notification.Action.Builder(null, "Stop", service(STOP)).build())
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        button?.destroy()
        voice?.close()
        app.natural.unload()
        wake?.let { if (it.isHeld) it.release() }
        walk = null
        _running.value = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "walk"
        private const val START = "start"
        private const val STOP = "stop"
        private const val TALK = "talk"
        private val _running = MutableStateFlow<Walk?>(null)
        val running: StateFlow<Walk?> = _running

        fun start(c: Context) { c.startForegroundService(Intent(c, WalkService::class.java).setAction(START)) }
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
