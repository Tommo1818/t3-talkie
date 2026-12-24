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
import java.io.IOException

/** Nothing the user or an agent says gets lost, and the longer conversations. */
@OptIn(ExperimentalCoroutinesApi::class)
class KeepTest {
    private val t3 = FakeT3()
    private val voice = FakeVoice()
    private val shelf = MemoryShelf()
    private val signals = FakeSignals()

    private fun walk(tell: Tell = Tell.Voice, body: suspend TestScope.(Walk) -> Unit) = runTest {
        val w = Walk(Threads(t3), Host(t3, Memory()), voice, WalkSettings(listOf("t"), tell = tell), signals, shelf = shelf, now = { currentTime })
        val job = launch { w.run() }
        advanceTimeBy(5_000)
        body(w)
        job.cancel()
    }

    private fun TestScope.say(w: Walk, vararg words: String) { voice.replies += words; w.talk(); advanceTimeBy(60_000) }
    private fun sent() = t3.named("t3_thread_send").filter { !it.has("outputSchema") }
    private fun heardBy(kind: String) = t3.hostInputs.filter { it.getString("kind") == kind }

    @Test fun `a press while talking sends what was said`() = walk { w ->
        t3.host = { t3.reply("Ok.", message = "Add a test", thread = "t") }
        voice.untilFinished = true
        voice.replies += "add a test"
        w.talk(); advanceTimeBy(20_000)
        assertTrue(sent().isEmpty())
        w.talk(); advanceTimeBy(5_000)
        assertTrue("finish" in voice.log)
        assertEquals("add a test", heardBy("heard").first().getString("said"))
        assertEquals("Add a test", sent().single().getString("message"))
    }

    @Test fun `a press before saying anything just ends it`() = walk { w ->
        w.talk(); advanceTimeBy(2_000); w.talk(); advanceTimeBy(1_000)
        assertEquals(Phase.Watching, w.state.value.phase); assertTrue(t3.hostInputs.isEmpty())
    }

    @Test fun `a message waits for the signal and arrives once`() = walk { w ->
        t3.host = { t3.reply("Ok.", message = "Add a test", thread = "t") }
        t3.refuse = true
        say(w, "add a test")
        assertTrue(voice.spoken.any { "I've kept it" in it })
        assertEquals("Add a test", shelf.unsent.single().text); assertEquals("Add a test", w.recap()!!.unsent.single().text)
        t3.refuse = false; advanceTimeBy(30_000)
        assertTrue(shelf.unsent.isEmpty()); assertTrue("Your message to Game has gone now." in voice.spoken)
        // The same id each time is what stops T3 taking it twice.
        assertEquals(1, sent().map { it.getString("clientRequestId") }.toSet().size)
        val n = sent().size; advanceTimeBy(60_000); assertEquals(n, sent().size)
        assertEquals(listOf(Recap.Sent("Game", "Add a test")), w.recap()!!.sent)
    }

    @Test fun `an answer waits for the signal and is not asked again`() = walk { w ->
        t3.refuse = true; voice.replies += "blue"
        t3.question = "rq"; advanceTimeBy(60_000)
        assertNull(w.state.value.question); assertEquals(1, voice.spoken.count { "Which colour?" in it })
        t3.refuse = false; advanceTimeBy(30_000)
        assertEquals("Blue", t3.named("t3_pending_request").last { it.getString("action") == "respond" }.getJSONObject("answers").getString("q"))
        assertTrue(shelf.unsent.isEmpty())
    }

    @Test fun `a refused message is dropped and said`() = walk { w ->
        t3.refuse = true; w.tap(Tap(text = "Hi", threadId = "t")); advanceTimeBy(2_000)
        assertEquals(1, shelf.unsent.size)
        t3.refuse = false; t3.reject = true; advanceTimeBy(20_000)
        assertTrue(shelf.unsent.isEmpty()); assertTrue(voice.spoken.any { "didn't take your message" in it })
    }

    @Test fun `words said while offline are kept, and checked before sending`() = walk { w ->
        t3.hostFailure = IOException("no route")
        say(w, "tell it to use tabs")
        assertEquals(listOf("tell it to use tabs"), shelf.heard)
        t3.hostFailure = null; t3.host = { t3.reply("Ok.", message = "Use tabs", thread = "t") }
        voice.replies += "yes"; advanceTimeBy(60_000)
        assertTrue(voice.spoken.any { it.startsWith("Earlier you said: tell it to use tabs") })
        assertTrue(voice.spoken.any { "Use tabs Shall I send it?" in it || "Use tabs. Shall I send it?" in it })
        assertEquals("Use tabs", sent().single().getString("message")); assertTrue(shelf.heard.isEmpty())
    }

    @Test fun `in silence, words said while offline come back as a notification`() = walk(Tell.Notifications) { w ->
        t3.hostFailure = IOException("no route")
        say(w, "tell it to use tabs")
        assertEquals("tell it to use tabs", signals.showing.getValue("heard").text)
        assertTrue(sent().isEmpty())
    }

    @Test fun `if the host is broken, the exact words can go instead`() = walk { w ->
        t3.hostFailure = ToolException("limit", "out of usage")
        say(w, "please use tabs", "yes")
        assertEquals("please use tabs", sent().single().getString("message"))
    }

    @Test fun `an unclear reply is asked again, then kept for the next press`() = walk { w ->
        t3.host = { t3.reply("Ok.", message = "Delete the old saves", thread = "t") }
        say(w, "delete the old saves", "hmm the weather")
        assertTrue(voice.spoken.any { it.startsWith("Say yes to send it") }); assertTrue(sent().isEmpty())
        assertEquals("Delete the old saves", w.recap()!!.unsent.single().text)
        say(w, "absolutely")
        assertEquals("Delete the old saves", sent().single().getString("message"))
        assertTrue(w.recap()!!.unsent.isEmpty())
    }

    @Test fun `yes, but changes it first`() = walk { w ->
        t3.host = { if (it.getString("kind") == "revise") t3.reply("", message = "Delete the old saves, but not the tests") else t3.reply("", message = "Delete the old saves", thread = "t") }
        say(w, "delete the old saves", "yes, but don't touch the tests", "yes")
        assertEquals("yes, but don't touch the tests", heardBy("revise").single().getString("said"))
        assertEquals("Delete the old saves, but not the tests", sent().single().getString("message"))
    }

    @Test fun `replies to Shall I`() {
        for (s in listOf("yes", "Absolutely.", "send", "send it please", "yeah go ahead", "yes thank you", "sounds good")) assertEquals(s, Consent.Yes, consent(s))
        for (s in listOf("no", "no don't do it", "nope", "don't send it", "cancel", "wait")) assertEquals(s, Consent.No, consent(s))
        for (s in listOf(null, "", "hmm", "what a nice tree")) assertEquals("$s", Consent.Unclear, consent(s))
        for (s in listOf("yes, but don't touch the tests", "no, make it blue instead", "change it to say tomorrow")) assertTrue(s, consent(s) is Consent.Change)
    }

    @Test fun `short answers need no model`() {
        val q = Question("q", "?", listOf("Red", "Blue", "Green"))
        for ((said, want) in listOf("um the second one please" to "Blue", "red" to "Red", "option three" to "Green", "the last one" to "Green", "Blue." to "Blue")) assertEquals(want, quickAnswer(said, q))
        for (said in listOf("not red", "the warm one", "what's the difference", "the fourth one", "yes")) assertNull(said, quickAnswer(said, q))
        assertEquals("Yes, both", quickAnswer("yes", q.copy(options = listOf("Yes, both", "No"))))
        assertNull(quickAnswer("two", q.copy(options = listOf("3 players", "2 players"))))
        assertNull(quickAnswer("red", q.copy(multi = true)))
    }

    @Test fun `the end of a long message is read`() = walk {
        t3.messages += "completed" to "Done. " + "Detail goes on. ".repeat(3_000) + "Shall I deploy it?"
        t3.activeRun = null; advanceTimeBy(30_000)
        val text = heardBy("update").single().getJSONArray("threads").getJSONObject(0).getJSONArray("messages").getString(0)
        assertTrue(text.startsWith("Done.")); assertTrue(text.endsWith("Shall I deploy it?")); assertTrue(text.length < 2_500)
        assertEquals("Done. Detail goes on. Shall I deploy it?", headline(t3.messages.last().second))
    }

    @Test fun `it looks things up before answering`() = walk { w ->
        t3.messages += "completed" to "I changed the login."
        t3.host = { if (it.has("looked_up")) t3.reply("It edited login dot kt.") else t3.reply("", action = "look_up", thread = "t") }
        say(w, "what did it change")
        assertTrue("Let me look." in voice.spoken); assertTrue("It edited login dot kt." in voice.spoken)
        val found = t3.hostInputs.last().getJSONObject("looked_up")
        assertTrue("login.kt" in found.getJSONArray("did").getString(0)); assertEquals("agent", found.getJSONArray("messages").getJSONObject(0).getString("from"))
        assertTrue(sent().isEmpty())
    }

    @Test fun `a message can be read out in full`() = walk { w ->
        val long = (1..80).joinToString(" ") { "This is sentence number $it." }
        t3.messages += "completed" to long
        t3.host = { t3.reply("", action = "read_aloud", thread = "t") }
        say(w, "read me the whole thing")
        val read = voice.spoken.filter { "sentence number" in it }
        assertTrue(read.size > 2); assertEquals(long, read.joinToString(" "))
    }

    @Test fun `a ramble becomes a brief with the original words under it`() = walk { w ->
        t3.host = { assertEquals("ramble", it.getString("kind")); t3.reply("You want tabs, with tests.", message = "## Goal\nUse tabs", thread = "t") }
        voice.replies += listOf("so I was thinking, maybe tabs", "yes")
        w.ramble(); advanceTimeBy(30_000)
        assertTrue("listen long" in voice.log)
        assertTrue(voice.spoken.any { it == "Here's the brief for Game. You want tabs, with tests. Shall I send it?" })
        val m = sent().single().getString("message")
        assertTrue(m.startsWith("## Goal\nUse tabs")); assertTrue(m.endsWith("so I was thinking, maybe tabs"))
        assertNull(shelf.ramble)
    }

    @Test fun `a ramble can start a new thread, once it knows where`() = walk { w ->
        t3.host = { if (it.has("destination")) t3.reply("A shop.", message = "Build it", project = "p") else t3.reply("A shop.", message = "Build it") }
        voice.replies += listOf("a big idea", "in shop", "yes")
        w.ramble(); advanceTimeBy(40_000)
        assertEquals("p", t3.named("t3_thread_launch").single { !it.has("outputSchema") }.getString("projectId"))
        assertTrue(w.state.value.threads.any { it.id == "new" }); assertNull(shelf.ramble)
    }

    @Test fun `a ramble survives a lost signal and is offered again`() = walk { w ->
        t3.hostFailure = IOException("no route")
        voice.replies += "a big idea"
        w.ramble(); advanceTimeBy(12_000)
        assertEquals("a big idea", shelf.ramble)
        t3.hostFailure = null; t3.host = { t3.reply("An idea.", message = "Idea", thread = "t") }
        voice.replies += listOf("yes", "yes"); advanceTimeBy(60_000)
        assertEquals(1, sent().size); assertNull(shelf.ramble)
    }

    @Test fun `a half-finished ramble is already saved`() = walk { w ->
        voice.untilFinished = true; voice.replies += "first part, second part"
        w.ramble(); advanceTimeBy(20_000)
        assertEquals("first part", shelf.ramble)
        // Typing meanwhile waits its turn.
        w.tap(Tap(text = "Hi", threadId = "t")); advanceTimeBy(1_000)
        assertTrue(sent().isEmpty())
    }

    @Test fun `the button starts a ramble even while it speaks`() = walk { w ->
        t3.host = { t3.reply("A long update.") }
        t3.messages += "completed" to "x"; t3.activeRun = null
        while ("say A long update." !in voice.log) advanceTimeBy(100)
        w.ramble(); advanceTimeBy(1_500)
        assertEquals("listen long", voice.log.last())
    }

    @Test fun `catching up covers threads that aren't followed`() = walk { w ->
        t3.messages += "completed" to "Shipped."
        t3.host = { if (it.getString("kind") == "catch_up") t3.reply("Website needs you.") else t3.reply("Ok.") }
        w.catchUp(); advanceTimeBy(20_000)
        val threads = heardBy("catch_up").single().getJSONArray("threads")
        assertTrue((0 until threads.length()).any { threads.getJSONObject(it).let { t -> t.getString("thread_id") == "w" && t.getBoolean("needs_user") } })
        assertTrue("Website needs you." in voice.spoken); assertTrue(shelf.caughtUpAt > 0)
    }

    @Test fun `a named thread that isn't followed can be messaged, after a check`() = walk { w ->
        t3.host = { t3.reply("Ok.", message = "Hi", thread = "w") }
        say(w, "say hi to the website", "yes")
        assertTrue(voice.spoken.any { it.startsWith("I'll tell Website: Hi") })
        assertEquals("w", sent().single().getString("threadId")); assertTrue(w.state.value.threads.any { it.id == "w" })
    }

    @Test fun `it can repeat itself and be dismissed without a model`() = walk { w ->
        say(w, "say that again", "never mind")
        assertTrue(t3.hostInputs.isEmpty()); assertEquals(2, voice.spoken.count { it.startsWith("T3 Talkie is on.") })
    }

    // ---- Between walks ----

    @Test fun `between walks it notifies once about each thing`() = runTest {
        val watch = Watch(Threads(t3), signals)
        t3.messages += "completed" to "Old"
        var marks = watch.check(listOf("t"), emptyMap())
        assertTrue(signals.alerts.isEmpty())
        t3.messages += "completed" to "Working on it"; marks = watch.check(listOf("t"), marks)
        assertTrue(signals.alerts.isEmpty())
        t3.messages += "completed" to "All **fixed**."; t3.activeRun = null; t3.question = "rq"; t3.approvals = 1
        marks = watch.check(listOf("t"), parseMarks(marksToJson(marks)))
        assertEquals(setOf("rq", "approve t", "update t"), signals.showing.keys)
        assertEquals("All fixed.", signals.showing.getValue("update t").text); assertEquals("t", signals.showing.getValue("rq").question!!.threadId)
        marks = watch.check(listOf("t"), marks); assertEquals(3, signals.alerts.size)
        t3.question = null; t3.approvals = 0; watch.check(listOf("t"), marks)
        assertEquals(setOf("update t"), signals.showing.keys)
    }

    @Test fun `what a walk already said isn't news afterwards`() = walk { w ->
        t3.host = { t3.reply("Fixed.") }
        t3.question = "rq"; t3.messages += "completed" to "Fixed"; t3.activeRun = null; advanceTimeBy(60_000)
        val after = FakeSignals()
        Watch(Threads(t3), after).check(listOf("t"), w.marks())
        assertTrue(after.alerts.isEmpty())
    }

    @Test fun `an old message isn't sent out of the blue`() = runTest {
        val box = Outbox(shelf) { 13 * 60 * 60_000L }
        box.add(Unsent("t", "Game", "Hi", 0))
        val errors = mutableListOf<Exception?>()
        box.flush(Threads(t3)) { _, e -> errors += e }
        assertTrue(sent().isEmpty()); assertNotNull(errors.single()); assertTrue(shelf.unsent.isEmpty())
    }
}
