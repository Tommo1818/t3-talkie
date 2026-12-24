package io.github.tommo1818.t3talkie.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import org.json.JSONArray
import org.json.JSONObject

enum class Cue { Listening, Thinking, Unanswered, Sent }

/** The phone's side of the conversation. Every call can be cancelled part-way. */
interface Voice {
    /** Speaks over ducked music. */
    suspend fun speak(text: String)
    /**
     * What the user said, or null if they stayed quiet for [waitMs]. A [long] one allows for long pauses.
     * [sofar] gets the words as they come, in case the rest is lost.
     */
    suspend fun listen(waitMs: Long, long: Boolean = false, sofar: (String) -> Unit = {}): String?
    /** The user is done talking, so [listen] should return what it has. */
    fun finish()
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
    /** While an agent works or waits, so its news comes sooner. */
    val busyPollMs: Long = 5_000,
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
    private val shelf: Shelf = MemoryShelf(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Speaking became wrong part-way, so whatever was going on is put off, not lost. */
    private class Held : Interruption()
    /** The user tapped or typed something, which comes before anything being said. */
    private class Tapped : Interruption()
    private open class Interruption : Exception()

    private enum class Want { Ramble, CatchUp }
    /** Something the user agreed to in part, waiting for a clear yes. */
    private class Draft(val id: String, val title: String, val text: String)

    private val outbox = Outbox(shelf, now)
    /** Asked for with a button, which comes before anything being said. */
    private val wants = Channel<Want>(Channel.UNLIMITED)
    private var unsure: Draft? = null
    private var rambleOffered = false
    /** Sent or refused since the last look, after waiting for a signal. */
    private val late = mutableListOf<Pair<Unsent, Exception?>>()

    private val press = Channel<Unit>(Channel.CONFLATED)
    private val taps = Channel<Tap>(Channel.UNLIMITED)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    /** Something to look at soon, but not worth interrupting speech for. */
    private val nudge = Channel<Unit>(Channel.CONFLATED)
    /** The user started this, so in notification mode they get the reply as a notification. */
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
        shelf.unsent.map { Recap.Sent(it.title, it.text) } + listOfNotNull(unsure?.let { Recap.Sent(it.title, it.text) }) +
            shelf.heard.map { Recap.Sent("Said while offline", it) } + listOfNotNull(shelf.ramble?.let { Recap.Sent("Your ramble", it) }),
    )

    /** What the user knows by now, so that notifications between walks don't repeat it. */
    fun marks(): Map<String, Mark> = looks.values.associate { s ->
        s.id to Mark(s.cursor, s.activeRun, s.questionIds.toSet().intersect(noticed), minOf(s.approvals, approvalsNoticed[s.id] ?: 0))
    }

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

    fun ramble() = want(Want.Ramble)
    fun catchUp() = want(Want.CatchUp)

    private fun want(w: Want) {
        _state.update { it.copy(checkIns = it.checkIns + 1) }
        voice.pressed()
        wants.trySend(w)
        wake.trySend(Unit)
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
                val reached = pressed || !wants.isEmpty
                pressed = false
                if (reached && looks.isNotEmpty()) talked()
                outbox.flush(threads, ::settled)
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
                if (press.tryReceive().isSuccess || !wants.isEmpty) talked()
                pickUp()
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
            if (taps.isEmpty && wants.isEmpty) pressed = select {
                press.onReceive { true }
                wake.onReceive { false }
                nudge.onReceive { false }
                onTimeout(if (looks.values.any { it.busy || it.questionIds.isNotEmpty() }) minOf(settings.busyPollMs, settings.pollMs) else settings.pollMs) { false }
            }
        }
    }

    private suspend fun look() {
        // All at once: a slow connection would otherwise make each thread wait for the one before.
        val seen = coroutineScope {
            following.toList().map { id ->
                async {
                    Triple(id, id !in cursors, try {
                        Result.success(threads.look(id, cursors[id] ?: threads.start(id)))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    })
                }
            }.awaitAll()
        }
        var failure: Throwable? = null
        for ((id, first, result) in seen) {
            val s = result.getOrElse { e ->
                if (e !is ToolException) {
                    failure = e
                    null
                } else {
                    // One broken thread must not silence the others.
                    if (id in following) {
                        val name = looks[id]?.title
                        if (e.code != "thread_not_found") note("Couldn't read ${name ?: "a thread"}")
                        else {
                            forget(id)
                            note("${name ?: "A thread"} is no longer in T3")
                        }
                    }
                    null
                }
            } ?: continue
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
            for (q in s.questionIds) if (q !in pending && !outbox.holds(q)) {
                val asked = threads.question(s.id, s.title, q)
                if (id in following) pending[q] = asked
            }
        }
        showOpen()
        failure?.let { throw it }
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
        Open(p.requestId, q.id, p.threadTitle, speakable(q.text, 500), q.options, q.multi, q.custom || q.options.isEmpty(), pending.size - 1, p.threadId)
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
                // The host may be out of usage. A headline doesn't need it.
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

    private fun headline() = news.values.mapNotNull { it.lastOrNull() }.joinToString(" ") { headline(it) }

    /** Deals with whatever a lost signal left behind. */
    private suspend fun pickUp() {
        for ((u, e) in late.toList()) {
            late.removeAt(0)
            val answer = u.requestId != null
            if (e == null) {
                if (!silent && !voice.busy()) say(if (answer) "Your answer to ${u.title} has gone now." else "Your message to ${u.title} has gone now.")
            } else {
                val why = "${u.title} didn't take your ${if (answer) "answer" else "message"}."
                if (alerts) signals.alert(Alert(Alert.Kind.Problem, "update ${u.threadId}", why, u.text, replyTo = u.threadId))
                if (!silent && !voice.busy()) say("$why The words are in the app.")
            }
        }
        if (silent) {
            // It can't ask what they meant, so it hands the words back.
            for (words in shelf.heard) {
                signals.alert(Alert(Alert.Kind.Problem, "heard", "T3 is back. You said:", words, replyTo = _state.value.latest ?: following.first()))
                shelf.heard -= words
            }
            return
        }
        if (voice.busy()) return
        if (shelf.heard.isNotEmpty()) guarded {
            voice.conversation(true)
            try {
                while (true) {
                    val words = shelf.heard.firstOrNull() ?: break
                    say("Earlier you said: ${speakable(words, 300)}")
                    shelf.heard = shelf.heard.drop(1)
                    if (!respond(words, sure = false)) break
                }
            } finally {
                voice.conversation(false)
                keepPressOpen()
            }
        }
        val kept = shelf.ramble
        if (kept != null && !rambleOffered) {
            rambleOffered = true
            guarded { if (agreed("You have a ramble I haven't sent. Shall we turn it into a brief now?")) shape(kept) else note("Your ramble is kept in the app") }
        }
    }

    private suspend fun settled(u: Unsent, e: Exception?) {
        if (e == null) {
            sent += Recap.Sent(u.title, u.text)
            note("Sent to ${u.title}: ${u.text}")
        } else {
            note("Didn't send “${u.text}” to ${u.title}. ${e.message.orEmpty()}")
        }
        late += u to e
    }

    /** Returns false if it has to wait for a signal. */
    private suspend fun deliver(id: String, title: String, text: String): Boolean {
        val gone = outbox.send(threads, Unsent(id, title, text, now()), ::settled)
        if (gone) sent += Recap.Sent(title, text)
        note(if (gone) "Sent to $title: $text" else "Will go to $title when T3 is back: $text")
        return gone
    }

    private suspend fun talked() {
        talking = true
        try {
            guarded {
                val want = wants.tryReceive().getOrNull()
                if (want == null || voice.busy() && !(silent && want == Want.CatchUp)) onPress() else if (want == Want.Ramble) ramblingOn() else briefing()
            }
        } finally {
            talking = false
        }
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
        if (submit(p, answers)) chime() else note("Will go to ${p.threadTitle} when T3 is back")
    }

    private suspend fun takeMessage(t: Tap) {
        val target = looks[t.threadId]
        if (target == null || t.text.isBlank()) {
            if (t.text.isNotBlank()) note("Didn't send “${t.text.trim()}”. You're not following that thread any more")
            t.threadId?.let { signals.clear("update $it") }
            return
        }
        if (pending.values.any { it.threadId == target.id }) throw java.io.IOException("${target.title} needs an answer to its question first")
        line(Line.Who.You, t.text.trim())
        val gone = outbox.send(threads, Unsent(target.id, target.title, t.text.trim(), now()), ::settled)
        if (gone) sent += Recap.Sent(target.title, t.text.trim())
        note(if (gone) "Sent to ${target.title}" else "Will go to ${target.title} when T3 is back")
        _state.update { it.copy(latest = target.id) }
        signals.clear("update ${target.id}")
        if (gone) chime()
    }

    private suspend fun chime() { if (!voice.busy()) cue(Cue.Sent) }

    private suspend fun cue(c: Cue) { if (!silent) voice.cue(c) }

    /** Returns false if it has to wait for a signal. */
    private suspend fun submit(p: Pending, answers: Map<String, Any>): Boolean {
        val gone = outbox.send(threads, Unsent(p.threadId, p.threadTitle, spoken(answers), now(), requestId = p.requestId, answers = JSONObject(answers).toString()), ::settled)
        drop { it.requestId == p.requestId }
        showOpen()
        return gone
    }

    private fun spoken(answers: Map<String, Any>) =
        answers.values.joinToString(", ") { a -> speakable(if (a is JSONArray) a.strings().joinToString(" and ") else a.toString(), 200) }

    private suspend fun onPress() {
        if (voice.busy()) {
            val why = "Can't talk during a call, or without headphones while the speaker is off"
            if (_state.value.lines.lastOrNull()?.text != why) note(why)
            return
        }
        val open = pending.values.firstOrNull()
        val draft = unsure
        if (open != null) return ask(open)
        if (draft != null) {
            unsure = null
            when (val a = agree(draft.text) { "Earlier you wanted to tell ${draft.title}: ${speakable(it, 400)} Shall I send it?" }) {
                is Agreed.Yes -> confirmSent(deliver(draft.id, draft.title, a.text))
                // Asked twice now. The words stay in the app.
                else -> note("Not sent to ${draft.title}: ${draft.text}")
            }
        }
        converse(settings.answerWaitMs)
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
                    cue(Cue.Unanswered)
                    note("Waiting for your answer")
                    return
                }
                showOpen()
            }
            if (submit(p, answers)) {
                cue(Cue.Sent)
                say("Answered: ${spoken(answers)}")
            } else {
                say("I can't reach T3, so I've kept your answer. It will go when I'm back.")
            }
        } finally {
            voice.conversation(false)
            keepPressOpen()
        }
    }

    private fun next(p: Pending) = p.questions.firstOrNull { it.id !in drafts[p.requestId].orEmpty() } ?: p.questions.first()

    private suspend fun hearAnswer(p: Pending, q: Question): Any? {
        var next: String? = null
        repeat(5) {
            val said = next ?: hear(settings.answerWaitMs) ?: return null
            next = null
            val options = JSONArray(q.options.mapIndexed { i, o -> JSONObject().put("label", o).put("description", q.details.getOrElse(i) { "" }) })
            val quick = quickAnswer(said, q)
            val reply = if (quick != null) HostReply("", answer = quick) else try {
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
                if (reply.action != null) act(reply.action, reply, said) else if (reply.message != null) pass(reply.message, reply) else say(reply.speech.ifBlank { "Sorry, I didn't get that." })
                return@repeat
            }
            val encoded = q.encode(answer)
            if (encoded == null) {
                say("It has to be one of the options: ${q.options.joinToString(", ") { speakable(it, 120).trimEnd('.') }}.")
                return@repeat
            }
            if (!reply.confirm && !needsReadBack(answer)) return encoded
            say("I heard: ${speakable(answer, 300)} Shall I send that?")
            when (val c = settle("Say yes to send it, or tell me your answer again.")) {
                Consent.Yes -> return encoded
                Consent.Unclear -> return null
                Consent.No -> say("Okay, what should I say?")
                is Consent.Change -> next = "$answer. Then I corrected it: ${c.words}"
            }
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
                if (!respond(said)) break
                wait = FOLLOW_UP_MS
            }
        } finally {
            voice.conversation(false)
            keepPressOpen()
        }
    }

    /** Does what the user [said]. Returns false when there is nothing more to talk about. Unless [sure], it checks before sending. */
    private suspend fun respond(said: String, sure: Boolean = true): Boolean {
        when (quickCommand(said)) {
            Quick.Done -> return false
            Quick.Again -> {
                say(_state.value.lines.lastOrNull { it.who == Line.Who.Host }?.text ?: "I haven't said anything yet.")
                return true
            }
            Quick.Ramble -> { ramblingOn(); return true }
            Quick.CatchUp -> { briefing(); return true }
            null -> {}
        }
        // Set once T3 is asked to do something, when sending the words on instead would no longer make sense.
        var acting = false
        try {
            suspend fun input() = JSONObject().put("kind", "heard").put("said", said).put("threads", describe(news)).elsewhere()
            var reply = think(input())
            if (reply.action == HostReply.Action.LookUp) {
                val id = reply.threadId?.takeIf { known(it) != null } ?: looks.keys.singleOrNull()
                if (id == null) { say("Which thread do you mean?"); return true }
                say(reply.speech.ifBlank { "Let me look." })
                reply = think(input().put("looked_up", threads.digest(id)))
                if (reply.action == HostReply.Action.LookUp) reply = reply.copy(action = null, speech = "I couldn't find that in the thread.")
            }
            val message = reply.message
            acting = true
            if (reply.action != null) act(reply.action, reply, said)
            else if (message == null) say(reply.speech.ifBlank { "Sorry, I didn't get that." })
            else pass(message, if (sure) reply else reply.copy(confirm = true))
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is Interruption || e is SignedOutException) throw e
            if (unreached(e)) {
                shelf.heard += said
                note("Kept until T3 is back: $said")
                say("I can't reach T3, so I've kept that. I'll come back to it.")
                return false
            }
            if (acting) throw e
            // Without the host, the user's own words still make a good message.
            note(e.message ?: "The host failed")
            val to = looks[_state.value.latest] ?: looks.values.firstOrNull() ?: throw e
            pass(said, HostReply("", threadId = to.id, confirm = true), "I couldn't work that out. ")
            return true
        }
    }

    private fun known(id: String?): String? = looks[id]?.title ?: others.firstOrNull { it.id == id }?.title

    // ---- Agreeing on what to send ----

    private sealed interface Agreed {
        class Yes(val text: String) : Agreed
        data object No : Agreed
        /** Never got a clear answer. */
        class Unsure(val text: String) : Agreed
    }

    /** Hears a yes or no, and asks once more if it was neither. */
    private suspend fun settle(again: String): Consent {
        val first = consent(hear(settings.answerWaitMs))
        if (first != Consent.Unclear) return first
        say(again)
        return consent(hear(settings.answerWaitMs))
    }

    /** For things that can't be changed, only done or not. */
    private suspend fun agreed(question: String): Boolean {
        say(question)
        return settle("Sorry, was that a yes?") == Consent.Yes
    }

    /** Reads [draft] back until the user agrees, with changes if they want any. */
    private suspend fun agree(draft: String, summary: String? = null, ask: (String) -> String): Agreed {
        var text = draft
        var aloud = summary ?: draft
        repeat(5) {
            say(ask(aloud))
            when (val c = settle("Say yes to send it, no to drop it, or tell me what to change.")) {
                Consent.Yes -> return Agreed.Yes(text)
                Consent.No -> return Agreed.No
                Consent.Unclear -> return Agreed.Unsure(text)
                is Consent.Change -> {
                    val r = try {
                        think(JSONObject().put("kind", "revise").put("draft", text).put("said", c.words), LONG_TURN_MS)
                    } catch (e: Exception) {
                        if (e is CancellationException || e is Interruption || e is SignedOutException) throw e
                        note(e.message ?: "The host failed")
                        return Agreed.Unsure(text)
                    }
                    text = r.message ?: text
                    aloud = if (summary == null) text else r.speech.ifBlank { text }
                }
            }
        }
        return Agreed.Unsure(text)
    }

    private suspend fun confirmSent(gone: Boolean, words: String = "Sent.") {
        if (gone) {
            cue(Cue.Sent)
            say(words)
        } else {
            say("I can't reach T3, so I've kept it. It will go when I'm back.")
        }
    }

    // ---- Rambling and catching up ----

    /** Lets the user talk for minutes, and turns it into a brief for an agent. */
    private suspend fun ramblingOn() {
        voice.conversation(true)
        try {
            say("Go ahead, take your time. Press the button when you're done.")
            // Saved as it comes: this is the one thing that can't be said again.
            val said = hear(RAMBLE_WAIT_MS, long = true) { if (it.isNotBlank()) shelf.ramble = it }
            if (said == null) return say("I didn't hear anything.").let {}
            shelf.ramble = said
            rambleOffered = true
            while (true) take(taps.tryReceive().getOrNull() ?: break)
            wake.tryReceive()
            shape(said)
        } finally {
            voice.conversation(false)
            keepPressOpen()
        }
    }

    private suspend fun shape(said: String) {
        suspend fun input() = JSONObject().put("kind", "ramble").put("said", said).put("threads", describe(emptyMap())).elsewhere()
        fun place(r: HostReply) = known(r.threadId)?.let { it to r.threadId } ?: projects.firstOrNull { it.id == r.projectId }?.let { (if (it.scratch) "a new thread without a project" else "a new thread in ${it.title}") to null }
        try {
            say("Got it. Give me a moment to write that up.")
            var reply = think(input(), LONG_TURN_MS)
            for (attempt in 0 until 2) if (place(reply) == null) {
                say(if (attempt == 0) "Where should it go? Name a thread, or a project to start a new one in." else "I don't know that one. Which thread or project?")
                val where = hear(settings.answerWaitMs) ?: break
                reply = think(input().put("destination", where), LONG_TURN_MS)
            }
            val (name, thread) = place(reply) ?: return keepRamble("I'll keep it in the app, and you can send it from there.")
            if (thread != null && pending.values.any { it.threadId == thread }) return keepRamble("$name needs an answer to its question before it can take this. I've kept it in the app.")
            when (val a = agree(reply.message ?: said, reply.speech.ifBlank { null }) { "Here's the brief for $name. $it Shall I send it?" }) {
                Agreed.No, is Agreed.Unsure -> keepRamble("Okay, I haven't sent it. It's kept in the app.")
                is Agreed.Yes -> {
                    // The brief is a small model's reading of it, so the agent gets the original too.
                    val full = a.text + "\n\n---\nWhat I said, word for word. Speech recognition wrote it down, so expect mishearings:\n\n" + said
                    if (thread != null) {
                        val gone = deliver(thread, name, full)
                        shelf.ramble = null
                        if (thread !in following) follow(thread)
                        confirmSent(gone)
                    } else {
                        val project = projects.first { it.id == reply.projectId }
                        val id = threads.launch(project, full)
                        shelf.ramble = null
                        follow(id, fromStart = true)
                        sent += Recap.Sent(name.replaceFirstChar(Char::uppercase), full)
                        note("Started $name")
                        confirmSent(true, "Started. I'll follow it.")
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is Interruption) rambleOffered = false
            if (e is Interruption || e is SignedOutException) throw e
            note(e.message ?: "The host failed")
            if (unreached(e)) rambleOffered = false
            keepRamble(if (unreached(e)) "I can't reach T3, so I've kept your ramble. I'll come back to it." else "I couldn't write that up. Your words are kept in the app.")
        }
    }

    private suspend fun keepRamble(why: String) {
        note("Your ramble is kept in the app")
        say(why)
    }

    /** A spoken summary of every thread that moved since the last one. */
    private suspend fun briefing() {
        if (!silent) say("Let me see what's happened.")
        val since = shelf.caughtUpAt.takeIf { it > 0 } ?: (now() - DAY_MS)
        val moved = threads.list().filter { it.updatedAt > since || it.waiting || it.status == "running" }.sortedByDescending { it.waiting }.take(MOST_THREADS)
        if (moved.isEmpty()) return tellCaughtUp("Nothing has changed since your last catch-up.")
        val read = coroutineScope {
            moved.map { t -> async { try { threads.digest(t.id, messages = 4, activity = false, chars = 1_200).put("needs_user", t.waiting) } catch (_: ToolException) { null } } }.awaitAll().filterNotNull()
        }
        val text = try {
            think(JSONObject().put("kind", "catch_up").put("threads", JSONArray(read)), LONG_TURN_MS, maxSpeech = 2_600).speech
        } catch (e: HostException) {
            ""
        }.ifBlank {
            read.take(6).joinToString(" ") { d -> "${d.getString("title")}: ${d.getJSONArray("messages").objects().lastOrNull { it.getString("from") == "agent" }?.let { headline(it.getString("text")) } ?: "nothing yet."}" }
        }
        shelf.caughtUpAt = now()
        news.clear()
        finished.clear()
        lastRoundup = now()
        tellCaughtUp(text)
        // Reading it is not a reason to open the microphone.
        if (!silent) converse(settings.answerWaitMs)
    }

    private suspend fun tellCaughtUp(text: String) {
        if (!silent) return sayAll(text).let {}
        line(Line.Who.Host, text)
        signals.alert(Alert(Alert.Kind.Update, CAUGHT_UP, "Your catch-up", text))
    }

    /** Says a long text in parts, so a press can stop it. Returns true if one did. */
    private suspend fun sayAll(text: String): Boolean = if (silent) say(speakable(text, Int.MAX_VALUE)) else chunks(text).any { say(it) }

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

    private suspend fun act(action: HostReply.Action, reply: HostReply, said: String) {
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
                val agreed = agree(message) { "I'll start a thread $where: ${speakable(it, 400)} Shall I?" }
                if (agreed !is Agreed.Yes) {
                    note("Didn't start: ${if (agreed is Agreed.Unsure) agreed.text else message}")
                    return tell("Okay, I won't start it.")
                }
                val id = threads.launch(project, agreed.text)
                follow(id, fromStart = true)
                sent += Recap.Sent("New thread $where", agreed.text)
                note("Started a thread $where: ${agreed.text}")
                cue(Cue.Sent)
                say("Started. I'll follow it.")
            }
            HostReply.Action.Stop -> {
                val it = target ?: looks.values.singleOrNull() ?: return tell("Which thread should I stop?")
                if (it.activeRun == null) return tell("${it.title} isn't working on anything right now.")
                say("Stop what ${it.title} is doing? Say yes to stop it.")
                // "Yes, stop it" is a yes here, though "stop" on its own usually means no.
                suspend fun yes() = consent(hear(settings.answerWaitMs)?.replace(Regex("\\bstop\\b", RegexOption.IGNORE_CASE), ""))
                var answer = yes()
                if (answer == Consent.Unclear) {
                    say("Sorry, was that a yes?")
                    answer = yes()
                }
                if (answer != Consent.Yes) return tell("Okay, I'll let it carry on.")
                threads.interrupt(it.id)
                note("Stopped ${it.title}")
                cue(Cue.Sent)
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
                if (!unfollow(it.id)) return tell("That's the only thread I'm following, so turn me off instead.")
                note("No longer following ${it.title}")
                say("Okay, I'll leave ${it.title} alone.")
            }
            HostReply.Action.ReadAloud -> {
                val id = reply.threadId?.takeIf { known(it) != null } ?: looks.keys.singleOrNull() ?: return tell("Which thread should I read?")
                val text = threads.latest(id) ?: return tell("${known(id)} hasn't said anything yet.")
                sayAll(text)
            }
            HostReply.Action.Ramble -> ramblingOn()
            HostReply.Action.CatchUp -> briefing()
            // Only a question while answering another gets here; the rest are dealt with before.
            HostReply.Action.LookUp -> {
                val id = reply.threadId?.takeIf { known(it) != null } ?: looks.keys.singleOrNull() ?: return tell("Which thread do you mean?")
                say(reply.speech.ifBlank { "Let me look." })
                val found = think(JSONObject().put("kind", "heard").put("said", said).put("threads", describe(emptyMap())).put("looked_up", threads.digest(id)))
                say(found.speech.ifBlank { "I couldn't find that in the thread." })
            }
        }
    }

    private suspend fun pass(message: String, reply: HostReply, lead: String = "") {
        // A model picked this id, so only a thread it was shown counts.
        val stranger = reply.threadId !in looks && known(reply.threadId) != null
        val id = if (stranger) reply.threadId else (looks[reply.threadId] ?: looks.values.singleOrNull())?.id
        val title = known(id)
        if (id == null || title == null) {
            say("Which thread is that for?")
            return
        }
        if (pending.values.any { it.threadId == id }) {
            note("Not sent to $title: $message")
            say("$title needs an answer to its question before it can take anything else.")
            return
        }
        val check = stranger || reply.confirm || needsReadBack(message)
        var text = message
        if (check) when (val a = agree(message) { "${lead}I'll tell $title: ${speakable(it, 400)} Shall I send it?" }) {
            is Agreed.Yes -> text = a.text
            Agreed.No -> {
                note("Not sent to $title: $message")
                say("Okay, I won't send it.")
                return
            }
            is Agreed.Unsure -> {
                unsure = Draft(id, title, a.text)
                note("Waiting for your yes, for $title: ${a.text}")
                say("I'll hold on to it. Press and say yes when you want it sent.")
                return
            }
        }
        val gone = deliver(id, title, text)
        if (stranger) follow(id)
        confirmSent(gone, if (check) "Sent." else reply.speech.ifBlank { "Sent." })
    }

    private fun describe(messages: Map<String, List<String>>, only: String? = null) = JSONArray(
        looks.values.filter { only == null || it.id == only }.map { s ->
            JSONObject().put("thread_id", s.id).put("title", s.title).put("status", s.status)
                .put("background", JSONArray(s.background))
                .put("waiting_for_user", JSONArray(pending.values.filter { it.threadId == s.id }.flatMap { p -> p.questions.map { it.text } }))
                .apply {
                    val fresh = messages[s.id].orEmpty()
                    if (fresh.isNotEmpty()) put("messages", JSONArray(fresh.takeLast(10).map { gist(it, 2_400) }))
                    val old = recent[s.id].orEmpty().filter { it !in fresh }
                    if (old.isNotEmpty()) put("already_reported", JSONArray(old.takeLast(4).map { gist(it, 900) }))
                }
        },
    )

    private suspend fun think(input: JSONObject, waitMs: Long = 45_000, maxSpeech: Int = 900): HostReply {
        phase(Phase.Thinking)
        cue(Cue.Thinking)
        return coroutineScope {
            // Silence sounds like it stopped working.
            val ticking = launch { while (true) { delay(STILL_THINKING_MS); cue(Cue.Thinking) } }
            try {
                // A press while waiting is impatience; the reply is about to be spoken.
                host.turn(input, waitMs, maxSpeech).also { press.tryReceive() }
            } finally {
                ticking.cancel()
            }
        }
    }

    private suspend fun tell(text: String) { say(text) }

    /** Returns true if a press cut it short. */
    private suspend fun say(text: String): Boolean {
        if (text.isBlank()) return false
        if (silent) {
            // Never aloud, even in a conversation the user started by voice.
            line(Line.Who.Host, text)
            if (talking) signals.alert(Alert(Alert.Kind.Update, REPLY, "T3 Talkie", text))
            return false
        }
        if (!taps.isEmpty || !wants.isEmpty) throw Tapped()
        if (voice.busy()) throw Held()
        phase(Phase.Speaking)
        line(Line.Who.Host, text)
        val cut = interruptible { voice.speak(text) } == null
        // Speech stops by itself when a call comes in or the headphones go.
        if (voice.busy()) throw Held()
        return cut
    }

    /** Listens. A press means "that's all", and what was said until then counts. */
    private suspend fun hear(waitMs: Long, long: Boolean = false, sofar: (String) -> Unit = {}): String? {
        if (!taps.isEmpty || !wants.isEmpty) throw Tapped()
        if (voice.busy()) throw Held()
        phase(Phase.Listening)
        press.tryReceive()
        // The button has to reach the app for as long as the user may talk.
        voice.pressWindow(if (long) 20 * 60_000L else 5 * 60_000L)
        var words = ""
        val said = coroutineScope {
            // Reading what it wrote takes longer than having heard it.
            val job = async { voice.listen(if (silent) waitMs + READING_MS else waitMs, long) { words = it; sofar(it) }.orEmpty() }
            var done = false
            var heard: String? = null
            while (heard == null) {
                heard = select {
                    job.onAwait { it }
                    press.onReceive {
                        if (done && !long) words else null.also { done = true; voice.finish(); phase(Phase.Thinking) }
                    }
                    // A tap can wait for the end of a ramble, which can't be said again.
                    if (!long) wake.onReceive {
                        job.cancel()
                        if (words.isNotBlank()) note("You were saying: $words")
                        throw Tapped()
                    }
                    if (done) onTimeout(if (long) 4 * FINISH_MS else FINISH_MS) { words }
                }
            }
            job.cancel()
            heard
        }.trim().ifEmpty { null }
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
        /** What it says back in notification mode. */
        const val REPLY = "reply"
        const val CAUGHT_UP = "caught-up"
        private const val READING_MS = 5_000L
        private const val OFFLINE = "offline"
        private const val CATALOG_MS = 5 * 60_000L
        private const val DOUBLE_PRESS_MS = 500L
        private const val FINISH_MS = 5_000L
        private const val STILL_THINKING_MS = 4_000L
        private const val LONG_TURN_MS = 120_000L
        private const val RAMBLE_WAIT_MS = 20_000L
        private const val DAY_MS = 24 * 60 * 60_000L
        private const val MOST_THREADS = 12
        private const val FOLLOW_UP_MS = 5_000L
        private const val AFTER_SPEECH_MS = 15_000L
        private const val QUESTION_WINDOW_MS = 10 * 60_000L
        private const val OFFLINE_NOTICE_MS = 3 * 60_000L
    }
}
