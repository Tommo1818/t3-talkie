package io.github.tommo1818.sidetone

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import io.github.tommo1818.sidetone.core.*
import org.junit.Assert.assertEquals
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

    private fun show(name: String, ui: Ui, walk: WalkState? = null, scrollTo: String? = null, actions: Actions = object : Actions {}) {
        rule.activity.runOnUiThread { rule.activity.setContent { SidetoneScreen(ui, walk, actions) } }
        scrollTo?.let { rule.onNodeWithText(it).performScrollTo() }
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
        show("voice-get", signedIn, scrollTo = "Tell me when an agent finishes", actions = object : Actions { override fun getVoice() { got = true } })
        rule.onNodeWithText("Get the natural voice (145 MB)").performScrollTo().performClick()
        assertTrue(got)
        show("voice-pick", signedIn.copy(voiceReady = true), scrollTo = "Tell me when an agent finishes", actions = object : Actions { override fun pickVoice(v: Int) { picked = v } })
        rule.onNodeWithText("Oak").performScrollTo().performClick()
        assertTrue(picked == 5)
    }

    @Test fun walk() {
        var talks = 0; var tapped: Tap? = null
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
                Open("r", "q", "Multiplayer update", "Should trades need both players to confirm?", listOf("Yes, both", "Only the sender")), checkIns = 7,
            ),
            actions = object : Actions { override fun talk() { talks++ }; override fun tap(t: Tap) { tapped = t } },
        )
        rule.onNodeWithText("Multiplayer update is waiting for your answer").assertIsDisplayed()
        rule.onNodeWithText("Only the sender").performClick()
        assertEquals(Tap("r", "q", listOf(1)), tapped)
        rule.onNodeWithText("Stop").performClick()
        assertTrue(talks == 1)
    }

    @Test fun severalOptionsCanBeChosen() {
        var tapped: Tap? = null
        show(
            "choose", signedIn, WalkState(Phase.Watching, question = Open("r", "q", "Shop", "Which should I build?", listOf("Search", "Basket", "Reviews", "Wish list"), multi = true, more = 1)),
            actions = object : Actions { override fun tap(t: Tap) { tapped = t } },
        )
        rule.onNodeWithText("Reviews").performClick()
        rule.onNodeWithText("Search").performClick()
        rule.onNodeWithText("Send 2 chosen").performScrollTo().performClick()
        assertEquals(Tap("r", "q", listOf(0, 2)), tapped)
    }

    @Test fun notificationMode() {
        var chosen: Tell? = null
        show("tell", signedIn.copy(tell = Tell.Notifications, chosen = setOf("1")), actions = object : Actions { override fun setTell(v: Tell) { chosen = v } })
        rule.onNodeWithText("Both").performClick()
        assertEquals(Tell.Both, chosen)
    }

    @Test fun theRealAppOpens() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { assertTrue(!it.get().isFinishing) }
    }

    @Test fun talkButtonOpensTheAppWhenNoWalkIsOn() {
        Robolectric.buildActivity(TalkActivity::class.java).create().use { assertTrue(it.get().isFinishing) }
    }
}
