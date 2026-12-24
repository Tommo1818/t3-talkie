package io.github.tommo1818.t3talkie

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** The Quick Settings tile: starts and stops a walk. */
class WalkTile : TileService() {
    private var watching: Job? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onStartListening() {
        watching?.cancel()
        watching = CoroutineScope(Dispatchers.Main).launch {
            WalkService.running.flatMapLatest { it?.state ?: flowOf(null) }.collect { s ->
                qsTile?.apply {
                    state = if (s == null) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
                    label = getString(R.string.app_name)
                    subtitle = if (s == null) "Off" else if (s.question != null) "Needs you" else "On"
                    updateTile()
                }
            }
        }
    }

    override fun onStopListening() { watching?.cancel() }

    override fun onDestroy() {
        watching?.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        if (WalkService.running.value != null) return WalkService.stop(this)
        // Android only lets a walk use the microphone if it starts from something on screen.
        val start = Intent(this, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, start, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(start)
        }
    }
}

/** Invisible, and only on screen long enough to start a walk. Opens the app if something is missing. */
class StartActivity : Activity() {
    private var begun = false

    override fun onResume() {
        super.onResume()
        if (begun) return
        begun = true
        val catchUp = intent.action == Notices.CATCH_UP
        if ((WalkService.running.value == null || catchUp) && readyToWalk()) {
            WalkService.start(this, catchUp)
            window.decorView.postDelayed(::finish, 600)
        } else {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
    }
}

fun Context.readyToWalk() = store.token != null && store.address != null && store.threadIds.isNotEmpty() && store.hostModel != null &&
    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
