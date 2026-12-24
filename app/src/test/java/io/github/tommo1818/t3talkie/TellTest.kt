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

/** Notifications, buzzes, and answers given by tapping or typing. */
@OptIn(ExperimentalCoroutinesApi::class)
class TellTest {
    private val t3 = FakeT3()
    private val voice = FakeVoice()
    private val signals = FakeSignals()

    private fun walk(tell: Tell, ids: List<String> = listOf("t"), roundupMs: Long = 600_000, body: suspend TestScope.(Walk) -> Unit) = runTest {
        val w = Walk(Threads(t3), Host(t3, Memory()), voice, WalkSettings(ids, roundupMs, tell = tell), signals) { currentTime }
        val job = launch { w.run() }
        advanceTimeBy(5_000)
        body(w)
        job.cancel()
    }

    private fun sent() = t3.named("t3_thread_send").filter { !it.has("outputSchema") }
    private fun answers() = t3.named("t3_pending_request").filter { it.getString("action") == "respond" }.map { it.getJSONObject("answers") }
    private fun finish(text: String) { t3.messages += "completed" to text; t3.activeRun = null }

    @Test fun `notification mode never makes a sound by itself`() = walk(Tell.Notifications) {
        t3.host = { t3.reply("The bug is fixed.") }
        t3.question = "rq"; advanceTimeBy(20_000)
        t3.question = null; finish("Fixed it"); advanceTimeBy(20_000)
        advanceTimeBy(30 * 60_000L)
        assertEquals(emptyList<String>(), voice.log)
        assertEquals(listOf(Buzz.NeedsYou, Buzz.Finished), signals.buzzes)
        assertEquals("The bug is fixed.", signals.showing.getValue("update t").text)
        assertEquals("t", signals.showing.getValue("update t").replyTo)
    }

    @Test fun `notifications arrive during a call`() = walk(Tell.Notifications) {
        voice.inCall = true
        t3.question = "rq"; advanceTimeBy(20_000)
        assertEquals("Which colour?", signals.showing.getValue("rq").text)
    }

    @Test fun `news the host would skip still gets a notification`() = walk(Tell.Notifications) {
        t3.host = { t3.reply("") }
        finish("Tidied a comment."); advanceTimeBy(20_000)
        assertEquals("Tidied a comment.", signals.showing.getValue("update t").text)
    }

    @Test fun `still working is not a notification`() = walk(Tell.Notifications) {
        advanceTimeBy(60 * 60_000L)
        assertTrue(signals.alerts.isEmpty()); assertTrue(t3.hostInputs.isEmpty())
    }

    @Test fun `an open question is repeated at the roundup`() = walk(Tell.Notifications) {
        t3.question = "rq"; advanceTimeBy(11 * 60_000L)
        assertEquals(listOf("Game has a question", "Game is still waiting"), signals.alerts.map { it.title })
    }

    private fun assertSilent() = assertTrue(voice.log.toString(), voice.log.none { it.startsWith("say ") || it.startsWith("cue ") })

    @Test fun `talk is answered in writing in notification mode`() = walk(Tell.Notifications) { w ->
        t3.host = { t3.reply("Nearly done.") }
        voice.replies += "how is it going"
        w.talk(); advanceTimeBy(40_000)
        assertEquals("Nearly done.", signals.showing.getValue(Walk.REPLY).text)
        assertTrue(w.state.value.lines.any { it.who == Line.Who.Host && it.text == "Nearly done." })
        assertSilent()
    }

    @Test fun `catching up in notification mode is written, without the microphone`() = walk(Tell.Notifications) { w ->
        voice.inCall = true
        t3.host = { t3.reply("Website needs you.") }
        w.catchUp(); advanceTimeBy(30_000)
        assertEquals("Website needs you.", signals.showing.getValue(Walk.CAUGHT_UP).text)
        assertEquals(emptyList<String>(), voice.log)
    }

    @Test fun `nothing is ever spoken in notification mode`() = walk(Tell.Notifications) { w ->
        t3.host = { if (it.getString("kind") == "ramble") t3.reply("An idea.", message = "Idea", thread = "t") else t3.reply("Ok.", message = "Delete the old saves", thread = "t") }
        voice.replies += listOf("delete the old saves", "yes"); w.talk(); advanceTimeBy(40_000)
        voice.replies += listOf("a big idea", "yes"); w.ramble(); advanceTimeBy(60_000)
        assertEquals(2, sent().size)
        t3.host = { t3.reply("", action = "read_aloud", thread = "t") }
        t3.messages += "completed" to "All of it. ".repeat(100)
        voice.replies += "read it all"; w.talk(); advanceTimeBy(40_000)
        t3.question = "rq"; advanceTimeBy(20_000); voice.replies += "red"; w.talk(); advanceTimeBy(30_000)
        t3.failure = java.io.IOException("no route"); advanceTimeBy(10 * 60_000L); t3.failure = null; advanceTimeBy(60_000)
        assertSilent()
    }

    @Test fun `tapping an option answers at once and clears the notification`() = walk(Tell.Notifications) { w ->
        t3.question = "rq"; advanceTimeBy(20_000)
        val q = w.state.value.question!!
        w.tap(Tap(q.requestId, q.questionId, listOf(1))); advanceTimeBy(100)
        assertEquals("Blue", answers().single().getString("q"))
        assertTrue(signals.showing.isEmpty()); assertNull(w.state.value.question)
        w.tap(Tap(q.requestId, q.questionId, listOf(0))); advanceTimeBy(100)
        assertEquals(1, answers().size)
    }

    @Test fun `typed answers go as written, and a number means that option`() {
        walk(Tell.Notifications) { w ->
            t3.question = "a"; advanceTimeBy(20_000)
            w.tap(Tap("a", "q", text = " Green, delete the rest ")); advanceTimeBy(100)
            t3.question = "b"; advanceTimeBy(20_000)
            w.tap(Tap("b", "q", text = "2")); advanceTimeBy(100)
            assertEquals(listOf("Green, delete the rest", "Blue"), answers().map { it.getString("q") })
            assertTrue(voice.log.isEmpty())
        }
    }

    @Test fun `a typed answer that is not allowed asks again`() {
        t3.questions = """[{"id":"q","question":"Which colour?","allowCustomAnswer":false,"options":[{"label":"Red"},{"label":"Blue"}]}]"""
        walk(Tell.Notifications) { w ->
            t3.question = "rq"; advanceTimeBy(20_000)
            w.tap(Tap("rq", "q", text = "Green")); advanceTimeBy(100)
            assertTrue(answers().isEmpty())
            assertEquals("It has to be one of the options", signals.showing.getValue("rq").title)
        }
    }

    @Test fun `several questions are asked one at a time`() {
        t3.questions = """[{"id":"a","question":"First?","options":[{"label":"Yes"}]},{"id":"b","question":"Second?","multiSelect":true,"options":[{"label":"X"},{"label":"Y"},{"label":"Z"}]}]"""
        walk(Tell.Notifications) { w ->
            t3.question = "rq"; advanceTimeBy(20_000)
            w.tap(Tap("rq", "a", listOf(0))); advanceTimeBy(100)
            assertEquals("Second?", signals.showing.getValue("rq").text); assertTrue(answers().isEmpty())
            w.tap(Tap("rq", "b", listOf(0, 2))); advanceTimeBy(100)
            assertEquals("""{"a":"Yes","b":["X","Z"]}""", answers().single().toString())
        }
    }

    @Test fun `an answer that fails to send can be tried again`() = walk(Tell.Notifications) { w ->
        t3.question = "rq"; advanceTimeBy(20_000)
        t3.reject = true
        w.tap(Tap("rq", "q", listOf(0))); advanceTimeBy(100)
        assertEquals("That didn't send. Try again", signals.showing.getValue("rq").title)
        assertNotNull(w.state.value.question)
        t3.reject = false
        w.tap(Tap("rq", "q", listOf(1))); advanceTimeBy(100)
        assertEquals("Blue", answers().last().getString("q")); assertTrue(signals.showing.isEmpty())
    }

    @Test fun `replying to an update messages that thread word for word`() = walk(Tell.Notifications) { w ->
        t3.host = { t3.reply("Fixed.") }
        finish("Fixed it"); advanceTimeBy(20_000)
        w.tap(Tap(text = "Now delete the old one", threadId = "t")); advanceTimeBy(100)
        assertEquals("Now delete the old one", sent().single().getString("message"))
        assertTrue(signals.showing.isEmpty())
        w.tap(Tap(text = "hello", threadId = "someone-else")); advanceTimeBy(100)
        assertEquals(1, sent().size)
    }

    @Test fun `a message can start from the app, to a thread with no question`() = walk(Tell.Voice, listOf("t", "u")) { w ->
        assertEquals(listOf("t", "u"), w.state.value.recipients.map { it.to.threadId })
        w.tap(w.state.value.recipients[1].to.copy(text = " Add a test ")); advanceTimeBy(1_500)
        assertEquals("u" to "Add a test", sent().single().let { it.getString("threadId") to it.getString("message") })
        assertEquals("u", w.state.value.recipients.first().to.threadId)
    }

    @Test fun `a thread that is waiting for an answer takes nothing else`() = walk(Tell.Notifications) { w ->
        t3.question = "rq"; advanceTimeBy(20_000)
        assertEquals(listOf(Tap("rq", "q")), w.state.value.recipients.map { it.to })
    }

    @Test fun `words that fail to send are kept`() = walk(Tell.Voice) { w ->
        t3.reject = true
        w.tap(Tap(text = "Add a test", threadId = "t")); advanceTimeBy(1_500)
        assertTrue(w.state.value.lines.any { it.who == Line.Who.Note && "Add a test" in it.text })
        assertEquals("Add a test", signals.showing.getValue("update t").text)
    }

    @Test fun `a question answered in T3 takes its notification away`() = walk(Tell.Notifications) {
        t3.question = "rq"; advanceTimeBy(20_000)
        t3.question = null; advanceTimeBy(20_000)
        assertTrue(signals.showing.isEmpty())
    }

    @Test fun `tapping while it speaks or listens stops it and answers`() = walk(Tell.Voice) { w ->
        t3.question = "rq"
        while (voice.log.lastOrNull() != "listen") advanceTimeBy(200)
        w.tap(Tap("rq", "q", listOf(0))); advanceTimeBy(300)
        assertEquals("Red", answers().single().getString("q"))
        assertEquals("cue Sent", voice.log.last())
        val before = voice.spoken.size
        t3.host = { t3.reply("All finished.") }
        finish("Done"); advanceTimeBy(20_000)
        assertEquals(listOf("All finished."), voice.spoken.drop(before))
        assertTrue(signals.alerts.isEmpty())
        assertEquals(listOf(Buzz.NeedsYou, Buzz.Finished), signals.buzzes)
    }

    @Test fun `two quick taps do not cut off the next update`() = walk(Tell.Voice) { w ->
        t3.question = "rq"; advanceTimeBy(40_000)
        w.tap(Tap("rq", "q", listOf(0))); w.tap(Tap("rq", "q", listOf(0))); advanceTimeBy(500)
        t3.host = { t3.reply("Long update.") }
        finish("Done"); advanceTimeBy(20_000)
        assertEquals(1, answers().size)
        assertEquals("Long update.", voice.spoken.last())
        assertEquals("conversation false", voice.log.last { it.startsWith("conversation") })
        assertEquals(1, voice.log.count { it == "say Long update." })
    }

    @Test fun `both speaks and notifies, but only notifies during a call`() = walk(Tell.Both) {
        t3.question = "rq"; advanceTimeBy(40_000)
        assertTrue(voice.spoken.any { "Which colour?" in it }); assertTrue("rq" in signals.showing)
        t3.question = null
        voice.inCall = true
        t3.host = { t3.reply("Finished while you talked.") }
        finish("Done"); advanceTimeBy(20_000)
        assertEquals("Finished while you talked.", signals.showing.getValue("update t").text)
        voice.inCall = false; advanceTimeBy(20_000)
        assertFalse("Finished while you talked." in voice.spoken)
    }

    @Test fun `being offline or signed out is shown`() = walk(Tell.Notifications) { w ->
        t3.failure = java.io.IOException("down"); advanceTimeBy(5 * 60_000L)
        assertTrue("offline" in signals.showing); assertEquals(1, signals.alerts.size)
        t3.failure = null; advanceTimeBy(20_000)
        assertTrue(signals.showing.isEmpty())
        t3.failure = SignedOutException(); advanceTimeBy(20_000)
        assertTrue(Walk.ENDED in signals.showing); assertEquals(Phase.SignedOut, w.state.value.phase)
    }
}
