package io.github.tommo1818.sidetone

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import io.github.tommo1818.sidetone.core.*
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val haiku = Model("claudeAgent", "claude-haiku-5-5", "Claude Haiku 5.5")
    private val signedIn = Ui(
        signedIn = true, address = "https://example.com", chosen = setOf("1"), models = listOf(haiku), model = haiku,
        threads = listOf(ThreadInfo("1", "Multiplayer update", "running"), ThreadInfo("2", "Tidy the website", "idle"), ThreadInfo("3", "Upgrade the database", "waiting")),
    )

    private fun show(name: String, ui: Ui, walk: WalkState? = null, actions: Actions = object : Actions {}) {
        rule.activity.runOnUiThread { rule.activity.setContent { SidetoneScreen(ui, walk, actions) } }
        rule.waitForIdle()
        val v = rule.activity.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.activity.runOnUiThread { v.draw(Canvas(b)) }
        val f = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun connect() {
        show("connect", Ui())
        rule.onNodeWithText("Sign in to T3").assertIsNotEnabled()
    }

    @Test fun setup() {
        var started = false
        show("setup", signedIn, actions = object : Actions { override fun start() { started = true } })
        rule.onNodeWithText("Start walk").performClick()
        assertTrue(started)
    }

    @Test fun voices() {
        var got = false; var picked = -2
        show("voice-get", signedIn, actions = object : Actions { override fun getVoice() { got = true } })
        rule.onNodeWithText("Get the natural voice (145 MB)").performClick()
        assertTrue(got)
        show("voice-pick", signedIn.copy(voiceReady = true), actions = object : Actions { override fun pickVoice(v: Int) { picked = v } })
        rule.onNodeWithText("Oak").performClick()
        assertTrue(picked == 5)
    }

    @Test fun walk() {
        var talks = 0
        show(
            "walk", signedIn,
            WalkState(
                Phase.Listening,
                listOf(
                    Line(Line.Who.Host, "Two movement bugs are fixed and the tests pass. Trading is still being built.", 0),
                    Line(Line.Who.You, "Ask it to add a test for the ledge jump", 0),
                    Line(Line.Who.Note, "Sent to Multiplayer update: Please add a test for the ledge jump.", 0),
                    Line(Line.Who.Host, "Multiplayer update has a question.", 0),
                ),
                "Should trades need both players to confirm?", checkIns = 7,
            ),
            object : Actions { override fun talk() { talks++ } },
        )
        rule.onNodeWithText("Waiting for your answer").assertIsDisplayed()
        rule.onNodeWithText("Stop").performClick()
        assertTrue(talks == 1)
    }

    @Test fun theRealAppOpens() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { assertTrue(!it.get().isFinishing) }
    }

    @Test fun talkButtonOpensTheAppWhenNoWalkIsOn() {
        Robolectric.buildActivity(TalkActivity::class.java).create().use { assertTrue(it.get().isFinishing) }
    }
}
