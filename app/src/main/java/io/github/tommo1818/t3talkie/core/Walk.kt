package io.github.tommo1818.t3talkie.core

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
    val tell: Tell = Tell.Voice,
)

enum class Phase { Connecting, Watching, Speaking, Listening, Thinking, Offline, SignedOut }

data class Line(val who: Who, val text: String, val at: Long) { enum class Who { Host, You, Note } }

/** A followed thread, as far as writing to it goes. T3 takes no messages while a question is [waiting]. */
data class Followed(
    val id: String,
    val title: String,
    val waiting: Boolean = false,
    /** Waits for a permission that only T3 can give, at [link]. */
    val approval: Boolean = false,
    val link: String? = null,
)

/** Where typed words can go. [to] is the tap that sends them, still without its text. */
data class Recipient(val label: String, val to: Tap)

data class WalkState(
    val phase: Phase = Phase.Connecting,
    val lines: List<Line> = emptyList(),
    val question: Open? = null,
    /** Times the user reached for their agents on this walk. */
    val checkIns: Int = 0,
    /** Followed threads that are busy right now. */
    val working: Int = 0,
    /** Taps dealt with, so the screen can be refreshed after each. */
    val taps: Int = 0,
    val threads: List<Followed> = emptyList(),
    /** The thread that last said something, or was last written to. */
    val latest: String? = null,
) {
    /** Everyone the user can write to now, the likeliest first. */
    val recipients: List<Recipient> get() =
        listOfNotNull(question?.takeIf { it.custom }?.let { Recipient("Answer ${it.threadTitle}", Tap(it.requestId, it.questionId)) }) +
            threads.filter { !it.waiting }.sortedByDescending { it.id == latest }.map { Recipient("Message ${it.title}", Tap(threadId = it.id)) }
    val waiting get() = question?.text
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class Walk(
    private val threads: Threads,
    private val host: Host,
    private val voice: Voice,
    private val settings: WalkSettings,
    private val signals: Signals = object : Signals {},
    /** The user changed who is followed, part-way. */
    private val onFollowing: (Set<String>) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Speaking became wrong part-way, so whatever was going on is put off, not lost. */
    private class Held : Interruption()
    /** The user tapped or typed something, which comes before anything being said. */
    private class Tapped : Interruption()
    private open class Interruption : Exception()

    private val press = Channel<Unit>(Channel.CONFLATED)
    private val taps = Channel<Tap>(Channel.UNLIMITED)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    /** Something to look at soon, but not worth interrupting speech for. */
    private val nudge = Channel<Unit>(Channel.CONFLATED)
    /** The user started a conversation by voice, so speaking is fine even in notification mode. */
    private var talking = false
    private val silent get() = settings.tell == Tell.Notifications
    private val alerts get() = settings.tell != Tell.Voice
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
    /** Buzzed for and put on screen, whether or not they could be spoken. */
    private val noticed = mutableSetOf<String>()
    private val approvalsNoticed = mutableMapOf<String, Int>()
    private val approvalsTold = mutableMapOf<String, Int>()
    private var lastRoundup = 0L

    private val startedAt = now()
    private val sent = mutableListOf<Recap.Sent>()
    /** How each thread's last finished turn ended. */
    private val outcomes = mutableMapOf<String, String>()
    private var projects = emptyList<Project>()
    private var others = emptyList<ThreadInfo>()
    private var catalogAt: Long? = null

    fun recap(): Recap? = if (looks.isEmpty()) null else Recap(
        startedAt, now(), _state.value.checkIns,
        looks.values.map { s ->
            val asks = pending.values.firstOrNull { it.threadId == s.id }?.let { speakable(next(it).text, 300) }
            Recap.Item(s.id, s.title, asks ?: if (s.approvals > 0) "Your approval, in T3" else null, outcomes[s.id], s.busy)
        },
        sent.toList(),
    )

    /** Adds a thread. With [fromStart], everything it has said so far counts as news. */
    fun follow(id: String, fromStart: Boolean = false) {
        if (id in following) return
        following += id
        if (fromStart) cursors[id] = -1
        onFollowing(following.toSet())
        nudge.trySend(Unit)
    }

    /** Refuses the last one: a walk with nobody to follow would just end. */
    fun unfollow(id: String): Boolean {
        if (id !in following || following.size == 1) return false
        forget(id)
        onFollowing(following.toSet())
        showOpen()
        return true
    }

    private fun forget(id: String) {
        following -= id
        cursors -= id
        looks -= id
        news -= id
        recent -= id
        finished -= id
        approvalsNoticed -= id
        approvalsTold -= id
        drop { it.threadId == id }
        signals.clear("approve $id")
        signals.clear("update $id")
    }

    /** The user wrote to a thread from somewhere else in the app. */
    fun wrote(title: String, text: String) {
        sent += Recap.Sent(title, text)
        note("Sent to $title: $text")
        nudge.trySend(Unit)
    }

    /** A headphone press or the Talk button: starts listening, or cuts short what is happening. */
    fun talk() {
        // A double press would start listening and stop it again.
        if (now() - lastPress < DOUBLE_PRESS_MS) return
        lastPress = now()
        _state.update { it.copy(checkIns = it.checkIns + 1) }
        voice.pressed()
        press.trySend(Unit)
    }

    fun tap(t: Tap) {
        _state.update { it.copy(checkIns = it.checkIns + 1) }
        taps.trySend(t)
        wake.trySend(Unit)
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
                while (true) take(taps.tryReceive().getOrNull() ?: break)
                // Everything it announced is dealt with. Left in, it would cut off the next sentence.
                wake.tryReceive()
                val reached = pressed
                pressed = false
                if (reached && looks.isNotEmpty()) talked()
                look()
                if (failingSince != null) {
                    signals.clear(OFFLINE)
                    if (toldOffline) say("I'm back online.")
                    failingSince = null
                    toldOffline = false
                }
                if (!greeted && (silent || !voice.busy())) {
                    greeted = true
                    greet()
                }
                if (following.isEmpty()) {
                    val why = "None of the threads you chose are there any more, so I'm stopping."
                    if (alerts) signals.alert(Alert(Alert.Kind.Problem, ENDED, "T3 Talkie has stopped", why))
                    say(why)
                    return
                }
                if (press.tryReceive().isSuccess) talked()
                report()
                if (now() - (catalogAt ?: 0) > CATALOG_MS) catalog()
                phase(Phase.Watching)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Interruption) {
                phase(Phase.Watching)
            } catch (e: SignedOutException) {
                note("Signed out of T3")
                val why = "T3 has signed me out. Open T3 Talkie to sign in again."
                if (alerts) signals.alert(Alert(Alert.Kind.Problem, ENDED, "T3 Talkie has stopped", why))
                try { say(why) } catch (_: Interruption) {}
                phase(Phase.SignedOut)
                return
            } catch (e: Exception) {
                val since = failingSince ?: now().also { failingSince = it }
                phase(Phase.Offline)
                if (!toldOffline && now() - since > OFFLINE_NOTICE_MS && (alerts || !voice.busy())) {
                    toldOffline = true
                    note(e.message ?: "Can't reach T3")
                    if (alerts) signals.alert(Alert(Alert.Kind.Problem, OFFLINE, "Can't reach T3", "T3 Talkie will keep trying."))
                    try { say("I can't reach T3 right now. I'll keep trying.") } catch (_: Interruption) { toldOffline = alerts }
                    phase(Phase.Offline)
                }
            }
            // An interruption may have used up the wake-up, so look at the taps themselves.
            if (taps.isEmpty) pressed = select {
                press.onReceive { true }
                wake.onReceive { false }
                nudge.onReceive { false }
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
                if (id !in following) continue
                if (e.code != "thread_not_found") {
                    note("Couldn't read ${looks[id]?.title ?: "a thread"}")
                    continue
                }
                val gone = looks[id]?.title ?: "A thread"
                forget(id)
                note("$gone is no longer in T3")
                continue
            }
            // Unfollowed while T3 was answering.
            if (id !in following) continue
            val before = looks[id]
            cursors[id] = s.cursor
            looks[id] = s
            if (s.messages.isNotEmpty()) {
                recent[id] = (recent[id].orEmpty() + s.messages).takeLast(6)
                // The first look only fills in context. What came before the walk isn't news.
                if (!first) {
                    news.getOrPut(id) { mutableListOf() } += s.messages
                    _state.update { it.copy(latest = id) }
                }
            }
            // A quick turn can start and end between two looks, leaving only its message.
            if (before?.activeRun != null && s.activeRun != before.activeRun) finished += id
            if (!first && s.activeRun == null && s.messages.isNotEmpty()) finished += id
            if (id in finished) recent[id]?.lastOrNull()?.let { outcomes[id] = firstSentences(it) }
            drop { it.threadId == id && it.requestId !in s.questionIds }
            for (q in s.questionIds) if (q !in pending) {
                val asked = threads.question(s.id, s.title, q)
                if (id in following) pending[q] = asked
            }
        }
        showOpen()
    }

    /** Forgets questions that no longer need an answer from here. */
    private fun drop(which: (Pending) -> Boolean) {
        for (p in pending.values.filter(which)) {
            pending -= p.requestId
            drafts -= p.requestId
            signals.clear(p.requestId)
        }
    }

    private fun open(p: Pending) = next(p).let { q ->
        Open(p.requestId, q.id, p.threadTitle, speakable(q.text, 500), q.options, q.multi, q.custom || q.options.isEmpty(), pending.size - 1)
    }

    private fun showOpen() = _state.update { st ->
        st.copy(
            question = pending.values.firstOrNull()?.let(::open), working = looks.values.count { it.busy },
            threads = looks.values.map { s -> Followed(s.id, s.title, waiting = pending.values.any { it.threadId == s.id }, approval = s.approvals > 0, link = s.link) },
        )
    }

    private fun alertQuestion(p: Pending, title: String = "${p.threadTitle} has a question", kind: Alert.Kind = Alert.Kind.NeedsYou) =
        signals.alert(Alert(kind, p.requestId, title, open(p).text, question = open(p)))

    private suspend fun greet() {
        val names = looks.values.joinToString(" and ") { it.title }
        val cut = say("T3 Talkie is on. I'm following $names." + if (settings.asides && !silent) " " + Wry.greeting(now() / 1000) else "")
        if (silent) return
        keepPressOpen()
        if (cut) guarded { converse(settings.answerWaitMs) }
    }

    private suspend fun report() {
        notice()
        // Without notifications, news waits until it can be spoken.
        if (!alerts && voice.busy()) return
        if (!silent && !voice.busy()) speakUp()
        val done = settings.speakWhenFinished && finished.any { news[it]?.isNotEmpty() == true }
        val due = settings.roundupMs > 0 && now() - lastRoundup >= settings.roundupMs
        if (done || due) update(roundup = due)
    }

    /** Buzzes, and puts on screen, whatever newly needs the user. This works even during a call. */
    private fun notice() {
        for (p in pending.values) if (noticed.add(p.requestId)) {
            signals.buzz(Buzz.NeedsYou)
            if (alerts) alertQuestion(p)
        }
        for (s in looks.values) {
            val before = approvalsNoticed.put(s.id, s.approvals) ?: 0
            if (s.approvals > before) {
                signals.buzz(Buzz.NeedsYou)
                if (alerts) signals.alert(Alert(Alert.Kind.NeedsYou, "approve ${s.id}", "${s.title} needs your approval", "Approve or refuse it in T3.", link = s.link))
            } else if (s.approvals == 0 && before > 0) signals.clear("approve ${s.id}")
        }
    }

    private suspend fun speakUp() {
        for (p in pending.values.toList()) {
            if (p.requestId in asked) continue
            guarded { ask(p, announce = true) }
        }
        for (s in looks.values.toList()) {
            val told = approvalsTold[s.id] ?: 0
            val cut = s.approvals > told && say("${s.title} needs you to approve something. That has to be done in T3. There's a button for it on your phone.")
            approvalsTold[s.id] = s.approvals
            if (cut) guarded { converse(settings.answerWaitMs) }
        }
    }

    private suspend fun update(roundup: Boolean) {
        lastRoundup = now()
        val fresh = news.filterValues { it.isNotEmpty() }.keys.toSet()
        // "Still working on it" is worth saying, but not worth a notification.
        val worthIt = fresh.isNotEmpty() || (!silent && looks.values.any { it.busy })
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
                HostReply(headline())
            }
            if (!alerts && voice.busy()) throw Held()
            val ended = finished.any { it in fresh }
            // The host skips news that isn't worth interrupting music for. A notification interrupts nothing.
            val text = reply.speech.ifBlank { if (silent && ended) headline() else "" }
            news.clear()
            finished.clear()
            if (text.isNotBlank()) {
                if (alerts && fresh.isNotEmpty()) {
                    val one = fresh.singleOrNull()
                    signals.alert(
                        Alert(
                            if (reply.expectsReply) Alert.Kind.NeedsYou else Alert.Kind.Update, "update ${one ?: "all"}",
                            looks[one]?.title ?: "News from ${fresh.size} threads", text, replyTo = one,
                        ),
                    )
                }
                if (ended || (silent && fresh.isNotEmpty())) signals.buzz(if (reply.expectsReply) Buzz.NeedsYou else Buzz.Finished)
                if (silent || voice.busy()) {
                    line(Line.Who.Host, text)
                } else {
                    val cut = say(text)
                    if (cut || reply.expectsReply) guarded { converse(settings.answerWaitMs) }
                }
            }
        }
        val open = pending.values.firstOrNull()
        if (silent || voice.busy()) {
            if (roundup && open != null && alerts) {
                alertQuestion(open, "${open.threadTitle} is still waiting")
                signals.buzz(Buzz.NeedsYou)
            }
            return
        }
        if (roundup && open != null) {
            if (say("${open.threadTitle} is still waiting on your answer: ${speakable(next(open).text, 300)}")) guarded { ask(open, spoken = true) }
        }
        keepPressOpen()
    }

    private fun headline() = news.values.mapNotNull { it.lastOrNull() }.joinToString(" ") { firstSentences(it) }

    private suspend fun talked() {
        talking = true
        try { guarded { onPress() } } finally { talking = false }
    }

    /** Sends what the user tapped or typed. Nothing was misheard, so nothing is read back. */
    private suspend fun take(t: Tap) {
        val p = pending[t.requestId]
        try {
            if (t.requestId != null) takeAnswer(t, p) else takeMessage(t)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignedOutException) {
            throw e
        } catch (e: Exception) {
            val why = e.message ?: "That didn't send"
            // The box they typed in is empty by now, so keep their words where they can copy them.
            note(if (t.text.isBlank()) why else "Didn't send “${t.text.trim()}”. $why")
            // Replaces the notification it came from, so it can be tried again there.
            if (p != null) alertQuestion(p, "That didn't send. Try again", Alert.Kind.Problem)
            else if (t.threadId != null) signals.alert(Alert(Alert.Kind.Problem, "update ${t.threadId}", "That didn't send", t.text, replyTo = t.threadId))
        } finally {
            showOpen()
            _state.update { it.copy(taps = it.taps + 1) }
        }
    }

    private suspend fun takeAnswer(t: Tap, p: Pending?) {
        val q = p?.questions?.firstOrNull { it.id == t.questionId }
        if (p == null || q == null) {
            note("That question has already been answered")
            t.requestId?.let(signals::clear)
            return
        }
        val answer = if (t.picks.isNotEmpty()) q.encodePicks(t.picks) else if (t.text.isBlank()) null else q.encodeTyped(t.text)
        if (answer == null) {
            note("It has to be one of the options")
            if (alerts) alertQuestion(p, "It has to be one of the options")
            return
        }
        line(Line.Who.You, if (t.picks.isNotEmpty()) t.picks.mapNotNull { q.options.getOrNull(it) }.joinToString(", ") else t.text.trim())
        val answers = drafts.getOrPut(p.requestId) { linkedMapOf() }
        answers[q.id] = answer
        if (p.questions.any { it.id !in answers }) {
            if (alerts) alertQuestion(p)
            return
        }
        submit(p, answers)
        chime()
    }

    private suspend fun takeMessage(t: Tap) {
        val target = looks[t.threadId]
        if (target == null || t.text.isBlank()) {
            if (t.text.isNotBlank()) note("Didn't send “${t.text.trim()}”. You're not following that thread any more")
            t.threadId?.let { signals.clear("update $it") }
            return
        }
        if (pending.values.any { it.threadId == target.id }) throw java.io.IOException("${target.title} needs an answer to its question first")
        threads.send(target.id, t.text.trim())
        line(Line.Who.You, t.text.trim())
        sent += Recap.Sent(target.title, t.text.trim())
        note("Sent to ${target.title}")
        _state.update { it.copy(latest = target.id) }
        signals.clear("update ${target.id}")
        chime()
    }

    private suspend fun chime() { if (!silent && !voice.busy()) voice.cue(Cue.Sent) }

    private suspend fun submit(p: Pending, answers: Map<String, Any>) {
        threads.answer(p, answers)
        drop { it.requestId == p.requestId }
        showOpen()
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
                showOpen()
            }
            submit(p, answers)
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
                        .put("threads", describe(emptyMap(), only = p.threadId)).elsewhere(),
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
                if (reply.action != null) act(reply.action, reply) else if (reply.message != null) pass(reply.message, reply) else say(reply.speech.ifBlank { "Sorry, I didn't get that." })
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
                val reply = think(JSONObject().put("kind", "heard").put("said", said).put("threads", describe(news)).elsewhere())
                val message = reply.message
                if (reply.action != null) {
                    act(reply.action, reply)
                } else if (message == null) {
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

    /** Projects and other threads, so the user can name them. */
    private suspend fun JSONObject.elsewhere(): JSONObject {
        if (catalogAt == null) catalog()
        return put("projects", JSONArray(projects.map { JSONObject().put("project_id", it.id).put("title", it.title) }))
            .put("other_threads", JSONArray(others.filter { it.id !in following }.take(20).map { JSONObject().put("thread_id", it.id).put("title", it.title) }))
    }

    private suspend fun catalog() {
        catalogAt = now()
        try {
            projects = threads.projects()
            others = threads.list()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignedOutException) {
            throw e
        } catch (_: Exception) {
            // Only starting and following threads need these. Try again next time.
            catalogAt = null
        }
    }

    private suspend fun act(action: HostReply.Action, reply: HostReply) {
        // A model picked these ids too, so each has to be one it was shown.
        val target = looks[reply.threadId]
        when (action) {
            HostReply.Action.Start -> {
                val project = projects.firstOrNull { it.id == reply.projectId }
                val message = reply.message
                if (message == null) return tell("What should the new thread do?")
                if (project == null) return tell("Which project is that for?")
                // An agent working on something misheard costs more than one question.
                val where = if (project.scratch) "without a project" else "in ${project.title}"
                say("I'll start a thread $where: ${speakable(message, 400)} Shall I?")
                if (!isYes(hear(settings.answerWaitMs).orEmpty())) return tell("Okay, I won't start it.")
                val id = threads.launch(project, message)
                follow(id, fromStart = true)
                sent += Recap.Sent("New thread $where", message)
                note("Started a thread $where: $message")
                voice.cue(Cue.Sent)
                say("Started. I'll follow it.")
            }
            HostReply.Action.Stop -> {
                val it = target ?: looks.values.singleOrNull() ?: return tell("Which thread should I stop?")
                if (it.activeRun == null) return tell("${it.title} isn't working on anything right now.")
                say("Stop what ${it.title} is doing? Say yes to stop it.")
                // "Yes, stop it" is a yes here, though "stop" on its own usually means no.
                if (!isYes(hear(settings.answerWaitMs).orEmpty().replace(Regex("\\bstop\\b", RegexOption.IGNORE_CASE), ""))) return tell("Okay, I'll let it carry on.")
                threads.interrupt(it.id)
                note("Stopped ${it.title}")
                voice.cue(Cue.Sent)
                say("Stopped.")
            }
            HostReply.Action.Follow -> {
                val it = others.firstOrNull { o -> o.id == reply.threadId } ?: return tell("I can't find that thread.")
                follow(it.id)
                note("Following ${it.title}")
                say("Following ${it.title}.")
            }
            HostReply.Action.Unfollow -> {
                val it = target ?: return tell("Which thread should I stop following?")
                if (!unfollow(it.id)) return tell("That's the only thread I'm following, so end the walk instead.")
                note("No longer following ${it.title}")
                say("Okay, I'll leave ${it.title} alone.")
            }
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
        sent += Recap.Sent(target.title, message)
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

    private suspend fun tell(text: String) { say(text) }

    /** Returns true if a press cut it short. */
    private suspend fun say(text: String): Boolean {
        if (text.isBlank()) return false
        if (silent && !talking) {
            line(Line.Who.Host, text)
            return false
        }
        if (!taps.isEmpty) throw Tapped()
        if (voice.busy()) throw Held()
        phase(Phase.Speaking)
        line(Line.Who.Host, text)
        val cut = interruptible { voice.speak(text) } == null
        // Speech stops by itself when a call comes in or the headphones go.
        if (voice.busy()) throw Held()
        return cut
    }

    private suspend fun hear(waitMs: Long): String? {
        if (!taps.isEmpty) throw Tapped()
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
            wake.onReceive { job.cancel(); throw Tapped() }
        }
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignedOutException) {
            throw e
        } catch (e: Interruption) {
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

    companion object {
        /** The last alert before a walk stops by itself, which should outlive it. */
        const val ENDED = "ended"
        private const val OFFLINE = "offline"
        private const val CATALOG_MS = 5 * 60_000L
        private const val DOUBLE_PRESS_MS = 500L
        private const val FOLLOW_UP_MS = 5_000L
        private const val AFTER_SPEECH_MS = 15_000L
        private const val QUESTION_WINDOW_MS = 10 * 60_000L
        private const val OFFLINE_NOTICE_MS = 3 * 60_000L
    }
}
