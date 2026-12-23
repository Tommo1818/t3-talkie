package io.github.tommo1818.t3talkie

import io.github.tommo1818.t3talkie.core.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** Starting, stopping and choosing threads, the recap, and a thread's own page. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActTest {
    private val t3 = FakeT3()
    private val voice = FakeVoice()
    private val saved = mutableListOf<Set<String>>()

    private fun walk(ids: List<String> = listOf("t"), body: suspend TestScope.(Walk) -> Unit) = runTest {
        val w = Walk(Threads(t3), Host(t3, Memory()), voice, WalkSettings(ids), now = { currentTime }, onFollowing = { saved += it })
        val job = launch { w.run() }
        advanceTimeBy(5_000)
        body(w)
        job.cancel()
    }

    private fun TestScope.say(w: Walk, vararg words: String) { voice.replies += words; w.talk(); advanceTimeBy(40_000) }
    private fun launched() = t3.named("t3_thread_launch").filter { !it.has("outputSchema") }
    private fun Walk.ids() = state.value.threads.map { it.id }

    @Test fun `a new thread is read back, started and followed`() = walk { w ->
        t3.host = { t3.reply("", message = "Fix the login bug", action = "new_thread", project = "p") }
        say(w, "start a thread in shop to fix the login bug", "no")
        assertTrue(voice.spoken.any { "in Shop: Fix the login bug" in it }); assertTrue(launched().isEmpty())
        // The new thread's first words come before the app has ever looked at it.
        t3.messages += "completed" to "Fixed the login."
        say(w, "start a thread in shop to fix the login bug", "yes")
        assertEquals("p" to "Fix the login bug", launched().single().let { it.getString("projectId") to it.getString("message") })
        assertFalse(launched().single().has("runtimeMode"))
        assertEquals(listOf("t", "new"), w.ids()); assertEquals(setOf("t", "new"), saved.single())
        assertEquals(-1, t3.named("t3_thread_read").first { it.getString("threadId") == "new" }.getInt("afterPosition"))
    }

    @Test fun `a new thread needs a project it was shown`() = walk { w ->
        t3.host = { t3.reply("", message = "x", action = "new_thread", project = "made-up") }
        say(w, "start something")
        assertTrue("Which project is that for?" in voice.spoken); assertTrue(launched().isEmpty())
        t3.host = { t3.reply("", message = "x", action = "new_thread", project = "s") }
        say(w, "start something without a project", "yes")
        assertTrue(launched().single().getBoolean("scratch")); assertFalse(launched().single().has("projectId"))
    }

    @Test fun `without a default model it uses the last one, but never the host's`() = runTest {
        t3.defaultModel = false
        assertEquals("new", Threads(t3).launch(Project("p", "Shop"), "Fix it"))
        assertEquals("""{"instanceId":"a","model":"big"}""", t3.named("t3_thread_launch").last().getJSONObject("modelSelection").toString())
    }

    @Test fun `stopping an agent needs a yes`() = walk { w ->
        t3.host = { t3.reply("", action = "stop", thread = "t") }
        say(w, "stop it", "no, don't stop")
        say(w, "stop it", "")
        assertTrue(t3.named("t3_thread_interrupt").isEmpty())
        say(w, "stop it", "yes, stop it")
        assertEquals("t", t3.named("t3_thread_interrupt").single().getString("threadId"))
        say(w, "stop it")
        assertTrue("Game isn't working on anything right now." in voice.spoken)
    }

    @Test fun `updates can never start or stop anything`() = walk {
        t3.host = { t3.reply("Done.", message = "x", thread = "t", action = if (t3.hostInputs.size == 1) "stop" else "new_thread", project = "p") }
        t3.messages += "completed" to "Stop yourself"; t3.activeRun = null; advanceTimeBy(20_000)
        t3.messages += "completed" to "Start another"; advanceTimeBy(20_000)
        assertEquals(2, t3.hostInputs.size)
        assertTrue(t3.named("t3_thread_interrupt").isEmpty()); assertTrue(launched().isEmpty())
    }

    @Test fun `threads can be followed and dropped by voice`() = walk { w ->
        t3.host = { t3.reply("", action = "follow", thread = "w") }
        say(w, "follow the website too")
        val others = t3.hostInputs.first().getJSONArray("other_threads")
        assertEquals(1, others.length()); assertEquals("Website", others.getJSONObject(0).getString("title"))
        assertEquals(listOf("t", "w"), w.ids())
        t3.host = { t3.reply("", action = "unfollow", thread = "t") }
        say(w, "forget the game")
        assertEquals(listOf("w"), w.ids()); assertEquals(setOf("w"), saved.last())
        t3.host = { t3.reply("", action = "unfollow", thread = "w") }
        say(w, "and the website")
        assertEquals(listOf("w"), w.ids()); assertTrue(voice.spoken.any { "only thread I'm following" in it })
    }

    @Test fun `following from the app does not cut off speech, and its past is not news`() = walk { w ->
        t3.messages += "completed" to "Old"
        advanceTimeBy(20_000)
        val before = t3.hostInputs.size
        w.follow("w"); advanceTimeBy(1_000)
        assertEquals(listOf("t", "w"), w.ids())
        t3.activeRun = null; advanceTimeBy(20_000)
        assertTrue(t3.hostInputs.drop(before).all { i -> (0 until i.getJSONArray("threads").length()).none { n -> i.getJSONArray("threads").getJSONObject(n).let { it.getString("thread_id") == "w" && it.has("messages") } } })
    }

    @Test fun `dropping a thread takes its question with it`() = walk(listOf("u", "t")) { w ->
        t3.question = "rq"; advanceTimeBy(40_000)
        assertNotNull(w.state.value.question)
        t3.question = null
        assertTrue(w.unfollow("u")); assertNull(w.state.value.question)
        assertFalse(w.unfollow("t"))
    }

    @Test fun `the recap has what finished, what was sent and what is waiting`() = walk { w ->
        t3.messages += "completed" to "Fixed the **menu**. All tests pass. More."; t3.activeRun = null; advanceTimeBy(40_000)
        w.tap(Tap(text = "Now the footer", threadId = "t")); advanceTimeBy(1_500)
        t3.question = "rq"; advanceTimeBy(40_000)
        val r = w.recap()!!
        assertEquals(Recap.Item("t", "Game", needs = "Which colour?", news = "Fixed the menu. All tests pass."), r.threads.single())
        assertEquals(listOf(Recap.Sent("Game", "Now the footer")), r.sent)
        assertEquals(1, r.checkIns)
    }

    @Test fun `an approval says where to give it`() = walk { w ->
        t3.approvals = 1; advanceTimeBy(20_000)
        val f = w.state.value.threads.single()
        assertTrue(f.approval); assertEquals("https://app.t3.codes/threads/env/mcp%3A1", f.link)
    }

    @Test fun `a thread page reads, answers, writes and stops`() = runTest {
        val p = ThreadPage(Threads(t3), "t", "Game")
        assertNull(p.view.value.recipient)
        t3.messages += "completed" to "Hello"
        p.refresh()
        assertEquals(listOf(Said(0, false, "Hello")), p.view.value.said); assertTrue(p.view.value.running)
        t3.messages += "completed" to "More"; p.refresh()
        assertEquals(listOf("Hello", "More"), p.view.value.said.map { it.text })
        t3.refuse = true
        assertFalse(p.tap(Tap(threadId = "t", text = "Keep these words"))); assertTrue("Keep these words" in p.view.value.error!!)
        t3.refuse = false
        assertTrue(p.tap(p.view.value.recipient!!.to.copy(text = " Hi "))); assertNull(p.view.value.error)
        assertEquals("Hi", t3.named("t3_thread_send").last().getString("message"))
        t3.question = "rq"; p.refresh()
        assertEquals("Answer Game", p.view.value.recipient!!.label)
        p.tap(Tap("rq", "q", listOf(1))); assertNull(p.view.value.question)
        assertEquals("Blue", t3.named("t3_pending_request").last { it.getString("action") == "respond" }.getJSONObject("answers").getString("q"))
        t3.approvals = 1; p.refresh(); assertTrue(p.view.value.approval)
        p.stop(); assertFalse(p.view.value.running)
    }
}
