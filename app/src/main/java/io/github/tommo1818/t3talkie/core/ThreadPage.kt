package io.github.tommo1818.t3talkie.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class Said(val position: Int, val mine: Boolean, val text: String)

data class ThreadView(
    val id: String,
    val title: String = "",
    val status: String = "",
    val running: Boolean = false,
    /** Opens the thread in T3 itself. */
    val link: String? = null,
    val said: List<Said> = emptyList(),
    /** Where the messages before these end, or null at the very start. */
    val earlier: Int? = null,
    val question: Open? = null,
    val approval: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
) {
    /** T3 takes no messages while a question is open. */
    val recipient: Recipient? get() = when {
        !loaded -> null
        question == null -> Recipient("Message $title", Tap(threadId = id))
        question.custom -> Recipient("Answer $title", Tap(question.requestId, question.questionId))
        else -> null
    }
}

/** One thread, read and written to directly. It works with or without a walk. */
class ThreadPage(private val threads: Threads, private val id: String, title: String = "", private val outbox: Outbox = Outbox(MemoryShelf())) {
    private val _view = MutableStateFlow(ThreadView(id, title))
    val view: StateFlow<ThreadView> = _view
    private var pending: Pending? = null
    private val drafts = linkedMapOf<String, Any>()

    suspend fun refresh() = trying("Can't read this thread") {
        val p = threads.history(id)
        if (p.questionIds.none { it == pending?.requestId }) {
            pending = p.questionIds.firstOrNull()?.let { threads.question(id, p.title, it) }
            drafts.clear()
        }
        _view.update { v ->
            val from = p.said.firstOrNull()?.position ?: 0
            // If more than a page arrived since last time, the old messages no longer join on.
            val joins = v.said.isNotEmpty() && from <= v.said.last().position
            v.copy(
                title = p.title, status = p.status, running = p.running, link = p.link,
                said = if (joins) v.said.filter { it.position < from } + p.said else p.said,
                earlier = if (joins) v.earlier else p.earlier,
                question = open(), approval = p.approval, loaded = true, error = null,
            )
        }
    }

    suspend fun earlier() = trying("Can't read further back") {
        val before = _view.value.earlier ?: return@trying
        val p = threads.history(id, before)
        _view.update { it.copy(said = p.said + it.said, earlier = p.earlier, error = null) }
    }

    /** Returns true if it was sent. */
    suspend fun tap(t: Tap): Boolean {
        val words = t.text.trim()
        var kept = false
        val sent = trying(if (words.isEmpty()) "That didn't send" else "Didn't send “$words”") {
            if (t.requestId != null) answer(t)
            else if (!outbox.send(threads, Unsent(id, _view.value.title, words, System.currentTimeMillis()))) kept = true
        }
        if (kept) _view.update { it.copy(error = "Can't reach T3. “$words” will go when it's back.") }
        else if (sent) refresh()
        return sent && !kept
    }

    private suspend fun answer(t: Tap) {
        val p = pending?.takeIf { it.requestId == t.requestId } ?: throw java.io.IOException("That question has already been answered")
        val q = p.questions.first { it.id == t.questionId }
        drafts[q.id] = (if (t.picks.isNotEmpty()) q.encodePicks(t.picks) else q.encodeTyped(t.text)) ?: throw java.io.IOException("It has to be one of the options")
        if (p.questions.all { it.id in drafts }) {
            threads.respond(p.threadId, p.requestId, org.json.JSONObject(drafts.toMap()))
            pending = null
        }
        _view.update { it.copy(question = open()) }
    }

    suspend fun stop() = trying("Couldn't stop it") { threads.interrupt(id) }.also { if (it) refresh() }

    private fun open(): Open? {
        val p = pending ?: return null
        val q = p.questions.firstOrNull { it.id !in drafts } ?: return null
        return Open(p.requestId, q.id, p.threadTitle, q.text, q.options, q.multi, q.custom || q.options.isEmpty())
    }

    private suspend fun trying(what: String, block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: SignedOutException) {
        throw e
    } catch (e: Exception) {
        _view.update { it.copy(error = "$what. ${e.message.orEmpty()}".trim()) }
        false
    }
}
