package io.github.tommo1818.sidetone.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import org.json.JSONArray
import org.json.JSONObject

enum class Cue { Listening, Thinking, Unanswered, Sent }

/** The phone's side of the conversation. Every call can be cancelled part-way. */
interface Voice {
    /** Speaks over ducked music. */
    suspend fun speak(text: String)
    /** What the user said, or null if they stayed quiet for [waitMs]. */
    suspend fun listen(waitMs: Long): String?
    suspend fun cue(cue: Cue)
    /** Holds the music paused between turns of one conversation. */
    suspend fun conversation(active: Boolean)
    /** True while speaking would be wrong: in a phone call, or with headphones unplugged. */
    fun busy(): Boolean
    /** While open, a headphone press reaches the app instead of the music player. */
    fun pressWindow(openForMs: Long)
    /** The user asked for attention, so speaking aloud is fine again. */
    fun pressed()
}

data class WalkSettings(
    val threadIds: List<String>,
    val roundupMs: Long = 10 * 60_000,
    val speakWhenFinished: Boolean = true,
    val answerWaitMs: Long = 8_000,
    val pollMs: Long = 15_000,
    val asides: Boolean = true,
)

enum class Phase { Connecting, Watching, Speaking, Listening, Thinking, Offline, SignedOut }

data class Line(val who: Who, val text: String, val at: Long) { enum class Who { Host, You, Note } }

data class WalkState(
    val phase: Phase = Phase.Connecting,
    val lines: List<Line> = emptyList(),
    val waiting: String? = null,
    /** Times the user reached for their agents on this walk. */
    val checkIns: Int = 0,
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class Walk(
    private val threads: Threads,
    private val host: Host,
    private val voice: Voice,
    private val settings: WalkSettings,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Speaking became wrong part-way, so whatever was going on is put off, not lost. */
    private class Held : Exception()

    private val press = Channel<Unit>(Channel.CONFLATED)
    private var lastPress = Long.MIN_VALUE / 2
    private val following = settings.threadIds.toMutableList()
    /** Answers so far to a request with several questions. */
    private val drafts = mutableMapOf<String, LinkedHashMap<String, Any>>()
    private val _state = MutableStateFlow(WalkState())
    val state: StateFlow<WalkState> = _state

    private val cursors = mutableMapOf<String, Int>()
    private val looks = linkedMapOf<String, Snapshot>()
    /** Messages not yet reported, by thread. */
    private val news = mutableMapOf<String, MutableList<String>>()
    private val recent = mutableMapOf<String, List<String>>()
    private val finished = mutableSetOf<String>()
    private val pending = linkedMapOf<String, Pending>()
    private val asked = mutableSetOf<String>()
    private val approvalsTold = mutableMapOf<String, Int>()
    private var lastRoundup = 0L

    /** A headphone press or the Talk button: starts listening, or cuts short what is happening. */
    fun talk() {
        // A double press would start listening and stop it again.
        if (now() - lastPress < DOUBLE_PRESS_MS) return
        lastPress = now()
        _state.update { it.copy(checkIns = it.checkIns + 1) }
        voice.pressed()
        press.trySend(Unit)
    }

    /** Runs until cancelled or signed out. */
    suspend fun run() {
        lastRoundup = now()
        var failingSince: Long? = null
        var toldOffline = false
        var greeted = false
        var pressed = false
        while (true) {
            try {
                // A press comes before the network: the user is waiting for the tone.
                if (pressed && looks.isNotEmpty()) guarded { onPress() }
                look()
                if (failingSince != null) {
                    if (toldOffline) say("I'm back online.")
                    failingSince = null
                    toldOffline = false
                }
                if (!greeted && !voice.busy()) {
                    greeted = true
                    greet()
                }
                if (following.isEmpty()) {
                    say("None of the threads you chose are there any more, so I'm stopping.")
                    return
                }
                if (press.tryReceive().isSuccess) guarded { onPress() }
                report()
                phase(Phase.Watching)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Held) {
                phase(Phase.Watching)
            } catch (e: SignedOutException) {
                note("Signed out of T3")
                try { say("T3 has signed me out. Open Sidetone to sign in again.") } catch (_: Held) {}
                phase(Phase.SignedOut)
                return
            } catch (e: Exception) {
                val since = failingSince ?: now().also { failingSince = it }
                phase(Phase.Offline)
                if (!toldOffline && now() - since > OFFLINE_NOTICE_MS && !voice.busy()) {
                    toldOffline = true
                    note(e.message ?: "Can't reach T3")
                    try { say("I can't reach T3 right now. I'll keep trying.") } catch (_: Held) { toldOffline = false }
                    phase(Phase.Offline)
                }
            }
            pressed = select {
                press.onReceive { true }
                onTimeout(settings.pollMs) { false }
            }
        }
    }

    private suspend fun look() {
        for (id in following.toList()) {
            val first = id !in cursors
            val s = try {
                threads.look(id, cursors[id] ?: threads.start(id))
            } catch (e: ToolException) {
                // One broken thread must not silence the others.
                if (e.code != "thread_not_found") {
                    note("Couldn't read ${looks[id]?.title ?: "a thread"}")
                    continue
                }
                following -= id
                val gone = looks.remove(id)?.title ?: "A thread"
                pending.values.removeAll { it.threadId == id }
                news -= id
                note("$gone is no longer in T3")
                continue
            }
            val before = looks[id]
            cursors[id] = s.cursor
            looks[id] = s
            if (s.messages.isNotEmpty()) {
                recent[id] = (recent[id].orEmpty() + s.messages).takeLast(6)
                // The first look only fills in context. What came before the walk isn't news.
                if (!first) news.getOrPut(id) { mutableListOf() } += s.messages
            }
            // A quick turn can start and end between two looks, leaving only its message.
            if (before?.activeRun != null && s.activeRun != before.activeRun) finished += id
            if (!first && s.activeRun == null && s.messages.isNotEmpty()) finished += id
            pending.values.removeAll { it.threadId == id && it.requestId !in s.questionIds }
            for (q in s.questionIds) if (q !in pending) pending[q] = threads.question(s, q)
        }
        _state.update { st -> st.copy(waiting = pending.values.firstOrNull()?.questions?.firstOrNull()?.text) }
    }

    private suspend fun greet() {
        val names = looks.values.joinToString(" and ") { it.title }
        val cut = say("Sidetone is on. I'm following $names." + if (settings.asides) " " + Wry.greeting(now() / 1000) else "")
        keepPressOpen()
        if (cut) guarded { converse(settings.answerWaitMs) }
    }

    private suspend fun report() {
        if (voice.busy()) return
        for (p in pending.values.toList()) {
            if (p.requestId in asked) continue
            guarded { ask(p, announce = true) }
        }
        for (s in looks.values) {
            val told = approvalsTold[s.id] ?: 0
            val cut = s.approvals > told && say("${s.title} needs you to approve something. That has to be done in the T3 app.")
            approvalsTold[s.id] = s.approvals
            if (cut) guarded { converse(settings.answerWaitMs) }
        }
        val done = settings.speakWhenFinished && finished.any { news[it]?.isNotEmpty() == true }
        val due = settings.roundupMs > 0 && now() - lastRoundup >= settings.roundupMs
        if (done || due) update(roundup = due)
    }

    private suspend fun update(roundup: Boolean) {
        lastRoundup = now()
        val worthIt = news.values.any { it.isNotEmpty() } || looks.values.any { it.busy }
        if (worthIt) {
            val input = JSONObject().put("kind", "update").put("roundup", roundup).put("asides", settings.asides).put("threads", describe(news))
            val reply = try {
                host.turn(input)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignedOutException) {
                throw e
            } catch (_: Exception) {
                // The host may be out of usage. Its thread isn't needed to read a headline.
                HostReply(news.values.mapNotNull { it.lastOrNull() }.joinToString(" ") { firstSentences(it) })
            }
            if (voice.busy()) throw Held()
            news.clear()
            finished.clear()
            if (reply.speech.isNotBlank()) {
                val cut = say(reply.speech)
                if (cut || reply.expectsReply) guarded { converse(settings.answerWaitMs) }
            }
        }
        val open = pending.values.firstOrNull()
        if (roundup && open != null) {
            if (say("${open.threadTitle} is still waiting on your answer: ${speakable(next(open).text, 300)}")) guarded { ask(open, spoken = true) }
        }
        keepPressOpen()
    }

    private suspend fun onPress() {
        if (voice.busy()) {
            val why = "Can't talk during a call, or without headphones while the speaker is off"
            if (_state.value.lines.lastOrNull()?.text != why) note(why)
            return
        }
        val open = pending.values.firstOrNull()
        if (open != null) ask(open) else converse(settings.answerWaitMs)
    }

    /** Asks an agent's question, then listens. Quiet leaves it open for a later press. */
    private suspend fun ask(p: Pending, announce: Boolean = false, spoken: Boolean = false) {
        voice.conversation(true)
        try {
            if (announce) say("${p.threadTitle} has a question.")
            val answers = drafts.getOrPut(p.requestId) { linkedMapOf() }
            var skip = spoken
            for (q in p.questions) {
                if (q.id in answers) continue
                // Always said again: with several waiting, the last one heard may not be this one.
                val lead = if (!announce && !skip && pending.size > 1) "${p.threadTitle} asks: " else ""
                if (!skip) say(lead + spokenQuestion(q))
                skip = false
                asked += p.requestId
                answers[q.id] = hearAnswer(p, q) ?: run {
                    voice.cue(Cue.Unanswered)
                    note("Waiting for your answer")
                    return
                }
            }
            threads.answer(p, answers)
            pending.remove(p.requestId)
            drafts.remove(p.requestId)
            _state.update { it.copy(waiting = null) }
            voice.cue(Cue.Sent)
            say("Answered: ${answers.values.joinToString(", ") { a -> speakable(if (a is JSONArray) a.strings().joinToString(" and ") else a.toString(), 200) }}")
        } finally {
            voice.conversation(false)
            keepPressOpen()
        }
    }

    private fun next(p: Pending) = p.questions.firstOrNull { it.id !in drafts[p.requestId].orEmpty() } ?: p.questions.first()

    private suspend fun hearAnswer(p: Pending, q: Question): Any? {
        repeat(4) {
            val said = hear(settings.answerWaitMs) ?: return null
            val options = JSONArray(q.options.mapIndexed { i, o -> JSONObject().put("label", o).put("description", q.details.getOrElse(i) { "" }) })
            val reply = try {
                think(
                    JSONObject().put("kind", "answer").put("said", said)
                        .put("question", JSONObject().put("text", q.text).put("options", options).put("multi_select", q.multi))
                        .put("threads", describe(emptyMap(), only = p.threadId)),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignedOutException) {
                throw e
            } catch (_: Exception) {
                // Without the host, the user's own words are still a good answer once they agree.
                HostReply("", answer = said, confirm = true)
            }
            val answer = reply.answer
            if (answer == null) {
                if (reply.message != null) pass(reply.message, reply) else say(reply.speech.ifBlank { "Sorry, I didn't get that." })
                return@repeat
            }
            val encoded = q.encode(answer)
            if (encoded == null) {
                say("It has to be one of the options: ${q.options.joinToString(", ") { speakable(it, 120).trimEnd('.') }}.")
                return@repeat
            }
            if (!reply.confirm && !needsReadBack(answer)) return encoded
            say("I heard: ${speakable(answer, 300)} Shall I send that?")
            if (isYes(hear(settings.answerWaitMs) ?: return null)) return encoded
            say("Okay, what should I say?")
        }
        return null
    }

    /** Talks until the user goes quiet. */
    private suspend fun converse(firstWaitMs: Long) {
        voice.conversation(true)
        try {
            var wait = firstWaitMs
            while (true) {
                val said = hear(wait) ?: break
                val reply = think(JSONObject().put("kind", "heard").put("said", said).put("threads", describe(news)))
                val message = reply.message
                if (message == null) {
                    say(reply.speech.ifBlank { "Sorry, I didn't get that." })
                } else {
                    pass(message, reply)
                }
                wait = FOLLOW_UP_MS
            }
        } finally {
            voice.conversation(false)
            keepPressOpen()
        }
    }

    private suspend fun pass(message: String, reply: HostReply) {
        // A model picked this id, so only a thread the user chose to follow counts.
        val target = looks[reply.threadId] ?: looks.values.singleOrNull()
        if (target == null) {
            say("Which thread is that for?")
            return
        }
        if (pending.values.any { it.threadId == target.id }) {
            say("${target.title} needs an answer to its question before it can take anything else.")
            return
        }
        if (reply.confirm || needsReadBack(message)) {
            say("I'll tell ${target.title}: ${speakable(message, 400)} Shall I send it?")
            if (!isYes(hear(settings.answerWaitMs).orEmpty())) {
                say("Okay, I won't send it.")
                return
            }
        }
        threads.send(target.id, message)
        note("Sent to ${target.title}: $message")
        voice.cue(Cue.Sent)
        say(if (reply.confirm || needsReadBack(message)) "Sent." else reply.speech.ifBlank { "Sent." })
    }

    private fun describe(messages: Map<String, List<String>>, only: String? = null) = JSONArray(
        looks.values.filter { only == null || it.id == only }.map { s ->
            JSONObject().put("thread_id", s.id).put("title", s.title).put("status", s.status)
                .put("background", JSONArray(s.background))
                .put("waiting_for_user", JSONArray(pending.values.filter { it.threadId == s.id }.flatMap { p -> p.questions.map { it.text } }))
                .apply {
                    val fresh = messages[s.id].orEmpty()
                    if (fresh.isNotEmpty()) put("messages", JSONArray(fresh.takeLast(10)))
                    val old = recent[s.id].orEmpty().filter { it !in fresh }
                    if (old.isNotEmpty()) put("already_reported", JSONArray(old.takeLast(4).map { it.take(700) }))
                }
        },
    )

    private suspend fun think(input: JSONObject): HostReply {
        phase(Phase.Thinking)
        voice.cue(Cue.Thinking)
        // A press while waiting is impatience; the reply is about to be spoken.
        return host.turn(input).also { press.tryReceive() }
    }

    /** Returns true if a press cut it short. */
    private suspend fun say(text: String): Boolean {
        if (text.isBlank()) return false
        if (voice.busy()) throw Held()
        phase(Phase.Speaking)
        line(Line.Who.Host, text)
        val cut = interruptible { voice.speak(text) } == null
        // Speech stops by itself when a call comes in or the headphones go.
        if (voice.busy()) throw Held()
        return cut
    }

    private suspend fun hear(waitMs: Long): String? {
        if (voice.busy()) throw Held()
        phase(Phase.Listening)
        press.tryReceive()
        val said = interruptible { voice.listen(waitMs).orEmpty() }?.trim()?.ifEmpty { null }
        if (said != null) line(Line.Who.You, said)
        return said
    }

    private suspend fun <T : Any> interruptible(block: suspend () -> T): T? = coroutineScope {
        val job = async { block() }
        select {
            job.onAwait { it }
            press.onReceive { job.cancel(); null }
        }
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignedOutException) {
            throw e
        } catch (e: Held) {
            throw e
        } catch (e: Exception) {
            note(e.message ?: "Something went wrong")
            say("Sorry, that didn't work. The details are in the app.")
        }
    }

    private fun keepPressOpen() = voice.pressWindow(if (pending.isNotEmpty()) QUESTION_WINDOW_MS else AFTER_SPEECH_MS)
    private fun phase(p: Phase) = _state.update { it.copy(phase = p) }
    private fun note(text: String) = line(Line.Who.Note, text)
    private fun line(who: Line.Who, text: String) =
        _state.update { it.copy(lines = (it.lines + Line(who, text, now())).takeLast(100)) }

    private companion object {
        const val DOUBLE_PRESS_MS = 500L
        const val FOLLOW_UP_MS = 5_000L
        const val AFTER_SPEECH_MS = 15_000L
        const val QUESTION_WINDOW_MS = 10 * 60_000L
        const val OFFLINE_NOTICE_MS = 3 * 60_000L
    }
}
