package io.github.tommo1818.sidetone

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Where the phone sends a long press on a headphone button. Shows nothing and starts listening. */
class TalkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val walk = WalkService.running.value
        if (walk != null) walk.talk() else startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
