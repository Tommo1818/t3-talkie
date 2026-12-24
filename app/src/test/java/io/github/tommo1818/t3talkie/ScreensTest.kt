package io.github.tommo1818.t3talkie

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import io.github.tommo1818.t3talkie.core.*
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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

    private val settings = signedIn.copy(pages = listOf(Page.Settings))

    private fun show(name: String, ui: Ui, walk: WalkState? = null, scrollTo: String? = null, actions: Actions = object : Actions {}) {
        rule.activity.runOnUiThread { rule.activity.setContent { TalkieScreen(ui, walk, actions) } }
        scrollTo?.let { rule.onNodeWithText(it).performScrollTo() }
        shot(name)
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val v = rule.activity.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.activity.runOnUiThread { v.draw(Canvas(b)) }
        val f = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun connect() {
        show("connect", Ui(palette = Palette.Amber))
        rule.onNodeWithText("Sign in to T3").assertIsNotEnabled()
    }

    @Test fun setup() {
        var started = false
        show("setup", signedIn.copy(palette = Palette.Moss), actions = object : Actions { override fun start() { started = true } })
        rule.onNodeWithText("Start walk").performClick()
        assertTrue(started)
    }

    @Test fun voices() {
        var got = false; var picked = -2
        show("voice-get", settings, scrollTo = "Tell me when an agent finishes", actions = object : Actions { override fun getVoice() { got = true } })
        rule.onNodeWithText("Get the natural voice (145 MB)").performScrollTo().performClick()
        assertTrue(got)
        show("voice-pick", settings.copy(voiceReady = true), scrollTo = "Tell me when an agent finishes", actions = object : Actions { override fun pickVoice(v: Int) { picked = v } })
        rule.onNodeWithText("Oak").performScrollTo().performClick()
        assertTrue(picked == 5)
    }

    @Test fun walk() {
        var talks = 0; var tapped: Tap? = null
        show(
            "walk", signedIn.copy(palette = Palette.Heather),
            WalkState(
                Phase.Listening,
                listOf(
                    Line(Line.Who.Host, "Two movement bugs are fixed and the tests pass. Trading is still being built.", 0),
                    Line(Line.Who.You, "Ask it to add a test for the ledge jump", 0),
                    Line(Line.Who.Note, "Sent to Multiplayer update: Please add a test for the ledge jump.", 0),
                    Line(Line.Who.Host, "Multiplayer update has a question.", 0),
                ),
                Open("r", "q", "Multiplayer update", "Should trades need both players to confirm?", listOf("Yes, both", "Only the sender")), checkIns = 7,
                threads = listOf(Followed("1", "Multiplayer update", waiting = true), Followed("2", "Website")),
            ),
            actions = object : Actions { override fun talk() { talks++ }; override fun tap(t: Tap) { tapped = t } },
        )
        rule.onNodeWithText("Multiplayer update is waiting for your answer").assertIsDisplayed()
        rule.onNodeWithText("Only the sender").performClick()
        assertEquals(Tap("r", "q", listOf(1)), tapped)
        rule.onNodeWithText("Done").performClick()
        assertTrue(talks == 1)
    }

    @Test fun threadPage() {
        val done = mutableListOf<String>()
        val view = ThreadView(
            "1", "Multiplayer update", "running", running = true, link = "https://x", loaded = true, earlier = 4,
            said = listOf(Said(5, true, "Can you fix the ledge jump?"), Said(6, false, "Found it. The jump used the wrong height. I'm adding a test now.")),
        )
        val ui = signedIn.copy(palette = Palette.Sky, pages = listOf(Page.Thread("1", "Multiplayer update")), thread = view)
        show("thread", ui, actions = object : Actions {
            override fun write(t: Tap) { done += t.text }
            override fun stopAgent() { done += "stopped" }
            override fun back() { done += "back" }
        })
        rule.onNode(hasSetTextAction()).performTextInput("Nice")
        rule.onNodeWithText("Send").performClick()
        rule.onNodeWithText("Stop agent").performClick()
        rule.onNodeWithText("Keep going").performClick()
        assertEquals(listOf("Nice"), done)
        rule.onNodeWithText("Stop agent").performClick()
        rule.onAllNodesWithText("Stop agent").onLast().performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("Nice", "stopped", "back"), done)
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals("back", done.last()); assertEquals(4, done.size)
    }

    @Test fun newThread() {
        var started: Pair<Project, String>? = null
        val ui = signedIn.copy(pages = listOf(Page.NewThread), projects = listOf(Project("p", "Shop"), Project("s", "No project", true)))
        show("new-thread", ui, actions = object : Actions { override fun startThread(p: Project, message: String) { started = p to message } })
        rule.onNodeWithText("Start thread").assertIsNotEnabled()
        rule.onNodeWithText("Choose a project").performClick()
        rule.onNodeWithText("Shop").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("Fix the login")
        rule.onNodeWithText("Start thread").performClick()
        assertEquals(Project("p", "Shop") to "Fix the login", started)
    }

    @Test fun recap() {
        var closed = false; var opened: Page? = null
        val r = Recap(
            0, 32 * 60_000, 6,
            listOf(
                Recap.Item("1", "Multiplayer update", needs = "Should trades need both players to confirm?"), Recap.Item("2", "Website", news = "The new footer is live. All tests pass."),
                Recap.Item("3", "Database upgrade", working = true),
            ),
            listOf(Recap.Sent("Website", "Make the footer smaller")),
        )
        show("recap", signedIn.copy(palette = Palette.Moss, recap = r), actions = object : Actions { override fun closeRecap() { closed = true }; override fun open(p: Page) { opened = p } })
        rule.onNodeWithText("The new footer is live. All tests pass.").assertExists()
        rule.onNodeWithText("Database upgrade").performClick()
        assertEquals(Page.Thread("3", "Database upgrade"), opened)
        rule.onNodeWithText("Done").performClick()
        assertTrue(closed)
    }

    @Test fun approvalAndThreadsOnAWalk() {
        val done = mutableListOf<Any>()
        val actions = object : Actions { override fun openInT3(link: String) { done += link }; override fun open(p: Page) { done += p }; override fun toggleThread(id: String) { done += id } }
        show("approval", signedIn, WalkState(Phase.Watching, threads = listOf(Followed("1", "Shop", approval = true, link = "https://x"))), actions = actions)
        rule.onNodeWithText("Open in T3").performClick()
        rule.onNodeWithText("Threads").performClick()
        show("walk-threads", signedIn.copy(pages = listOf(Page.Threads)), WalkState(Phase.Watching), actions = actions)
        rule.onNodeWithText("Tidy the website").performClick()
        rule.onNodeWithContentDescription("Open Tidy the website").performClick()
        assertEquals(listOf("https://x", Page.Threads, "2", Page.Thread("2", "Tidy the website")), done)
    }

    @Test fun icon() {
        for (n in listOf(R.mipmap.ic_launcher, R.drawable.ic_mark_mono, R.drawable.ic_note, R.drawable.ic_settings, R.drawable.ic_refresh)) {
            val b = Bitmap.createBitmap(432, 432, Bitmap.Config.ARGB_8888)
            rule.activity.getDrawable(n)!!.run { setBounds(0, 0, 432, 432); draw(Canvas(b).also { if (n != R.mipmap.ic_launcher) it.drawColor(0xFF305070.toInt()) }) }
            File("build/screens/icon-${rule.activity.resources.getResourceEntryName(n)}.png").apply { parentFile!!.mkdirs() }.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun messagesCanBeTyped() {
        val sent = mutableListOf<Tap>()
        val actions = object : Actions { override fun tap(t: Tap) { sent += t } }
        val quiet = WalkState(
            Phase.Watching, listOf(Line(Line.Who.Host, "The tests pass.", 0)), threads = listOf(Followed("a", "Shop"), Followed("b", "Game")), latest = "b",
        )
        var walk by mutableStateOf(quiet)
        rule.activity.runOnUiThread { rule.activity.setContent { TalkieScreen(signedIn, walk, actions) } }
        val box = rule.onNode(hasSetTextAction())
        box.performTextInput("Add a te")
        // A question arrives half-way through typing.
        walk = quiet.copy(question = Open("r", "q", "Shop", "Which colour?", listOf("Red", "Blue")), threads = listOf(Followed("a", "Shop", waiting = true), Followed("b", "Game")))
        rule.waitForIdle()
        box.performTextInput("st")
        rule.onNodeWithText("Send").performClick()
        assertEquals(Tap(threadId = "b", text = "Add a test"), sent.last())
        // The next words answer the question.
        box.performTextInput("Green")
        shot("message")
        // It gets answered elsewhere, and another takes its place: neither may receive this.
        walk = walk.copy(question = Open("r2", "q", "Shop", "Which size?"))
        rule.waitForIdle()
        rule.onNodeWithText("Send").assertIsNotEnabled()
        rule.onNode(hasText("Message Game") and isSelectable().or(isToggleable())).performClick()
        rule.onNodeWithText("Send").performClick()
        assertEquals(Tap(threadId = "b", text = "Green"), sent.last())
        assertEquals(2, sent.size)
    }

    @Test fun theKeyboardLeavesRoomToType() {
        val walk = WalkState(
            Phase.Watching, listOf(Line(Line.Who.Host, "The tests pass.", 0)), Open("r", "q", "Shop", "Which should I build?", listOf("Search", "Basket", "Reviews", "Wish list")),
            threads = listOf(Followed("a", "Shop", waiting = true), Followed("b", "Game")),
        )
        show("no-keyboard", signedIn, walk)
        rule.activity.runOnUiThread {
            val ime = WindowInsetsCompat.Type.ime()
            val content = rule.activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
            ViewCompat.dispatchApplyWindowInsets(content, WindowInsetsCompat.Builder().setInsets(ime, Insets.of(0, 0, 0, 640)).setVisible(ime, true).build())
        }
        shot("keyboard")
        rule.onNodeWithText("Talk").assertDoesNotExist()
        rule.onNode(hasSetTextAction()).assertIsDisplayed()
        rule.onNodeWithText("Search").assertIsDisplayed()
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

    @Test fun coloursAndThemeCanBeChosen() {
        var palette: Palette? = null; var brightness: Brightness? = null
        show("colours", settings, scrollTo = "Test my headphones", actions = object : Actions {
            override fun setPalette(v: Palette) { palette = v }
            override fun setBrightness(v: Brightness) { brightness = v }
        })
        rule.onNodeWithText("Heather").performScrollTo().performClick()
        rule.onNodeWithText("Dark").performScrollTo().performClick()
        assertEquals(Palette.Heather, palette)
        assertEquals(Brightness.Dark, brightness)
    }

    private fun everyPalette(suffix: String) {
        val poor = mutableListOf<String>()
        rule.activity.runOnUiThread {
            rule.activity.setContent {
                Palette.entries.forEach { p ->
                    TalkieTheme(p) {
                        for (highlight in listOf(true, false)) rowColours(highlight).run {
                            listOf(
                                "row" to (contentColor to containerColor), "detail" to (supportingContentColor to containerColor),
                                "selected row" to (selectedContentColor to selectedContainerColor),
                                "selected detail" to (selectedSupportingContentColor to selectedContainerColor),
                            ).forEach { (what, c) ->
                                val (a, b) = listOf(c.first.luminance(), c.second.luminance()).sorted()
                                if (c.second.alpha < 1f || (b + .05f) / (a + .05f) < 4.5f) poor += "$p $what $highlight"
                            }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        assertEquals(emptyList<String>(), poor)
        val walk = WalkState(
            Phase.Thinking, listOf(Line(Line.Who.Host, "The tests pass.", 0), Line(Line.Who.You, "Ship it", 0)),
            Open("r", "q", "Shop", "Which should I build?", listOf("Search", "Basket")),
        )
        Palette.entries.forEach { p ->
            show("setup-$p-$suffix", signedIn.copy(palette = p))
            show("walk-$p-$suffix", signedIn.copy(palette = p), walk)
        }
    }
    @Test fun everyPaletteInTheLight() = everyPalette("light")
    @Test @Config(qualifiers = "+night") fun everyPaletteInTheDark() = everyPalette("dark")
    @Test fun largeText() {
        RuntimeEnvironment.setFontScale(1.6f)
        show("large-setup", signedIn)
        show("large-colours", settings, scrollTo = "Dark")
    }
    @Test fun colourChoicesAreKept() {
        val store = Store(RuntimeEnvironment.getApplication())
        assertEquals(Palette.Wallpaper, store.palette)
        store.palette = Palette.Moss
        store.brightness = Brightness.Light
        val again = Store(RuntimeEnvironment.getApplication())
        assertEquals(Palette.Moss to Brightness.Light, again.palette to again.brightness)
    }

    @Test fun whatIsKeptCanBeSeenAndDropped() {
        val done = mutableListOf<String>()
        val ui = signedIn.copy(
            palette = Palette.Sky, unsent = listOf(Unsent("1", "Multiplayer update", "Add a test for the ledge jump", 0, id = "u")),
            ramble = "So I've been thinking about the trading screen, and I reckon both players should see the other's offer change live.",
        )
        val actions = object : Actions {
            override fun discard(id: String) { done += id }
            override fun startCatchUp() { done += "catch up" }
        }
        show("kept", ui, scrollTo = "For Multiplayer update, when T3 is back", actions = actions)
        rule.onAllNodesWithText("Discard")[0].performScrollTo().performClick()
        rule.onNodeWithText("Catch me up").performClick()
        assertEquals(listOf("u", "catch up"), done)
    }

    @Test fun talkingSettings() {
        val done = mutableListOf<Any>()
        val actions = object : Actions {
            override fun setSpeed(v: Float) { done += v }
            override fun setPause(ms: Long) { done += ms }
            override fun setBetween(v: Boolean) { done += v }
            override fun setMorning(hour: Int) { done += hour }
        }
        show("settings-talk", settings, scrollTo = "Roundup", actions = actions)
        for (s in listOf("Fast", "Longer", "Notify me without a walk", "8 am")) rule.onNodeWithText(s).performScrollTo().performClick()
        assertEquals(listOf<Any>(1.2f, 4_000L, true, 8), done)
        show("settings-between", settings, scrollTo = "Notification settings", actions = actions)
    }

    @Test fun theRealAppOpens() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { assertTrue(!it.get().isFinishing) }
    }

    @Test fun talkButtonOpensTheAppWhenNoWalkIsOn() {
        Robolectric.buildActivity(TalkActivity::class.java).create().use { assertTrue(it.get().isFinishing) }
    }
}
