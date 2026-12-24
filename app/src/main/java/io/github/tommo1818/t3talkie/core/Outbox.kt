package io.github.tommo1818.t3talkie.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/** Something for a thread that T3 hasn't confirmed yet: a message, or an answer if [requestId] is set. */
data class Unsent(
    val threadId: String,
    val title: String,
    val text: String,
    val at: Long,
    /** T3 ignores a second message with the same id, so trying again can't send it twice. */
    val id: String = UUID.randomUUID().toString(),
    val requestId: String? = null,
    /** The answers in T3's own form, if they are known. Otherwise [questionId] with [picks] or [text]. */
    val answers: String? = null,
    val questionId: String? = null,
    val picks: List<Int> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().put("thread", threadId).put("title", title).put("text", text).put("at", at).put("id", id)
        .put("request", requestId).put("answers", answers).put("question", questionId).put("picks", JSONArray(picks))

    companion object {
        fun parse(o: JSONObject) = Unsent(
            o.getString("thread"), o.getString("title"), o.getString("text"), o.getLong("at"), o.getString("id"),
            o.text("request"), o.text("answers"), o.text("question"), o.optJSONArray("picks").let { a -> List(a?.length() ?: 0) { a!!.getInt(it) } },
        )
    }
}

/** What has to survive a lost signal, or the app being closed. */
interface Shelf {
    var unsent: List<Unsent>
    /** Things the user said that T3 couldn't be asked about yet. */
    var heard: List<String>
    /** A ramble that hasn't become a brief yet. */
    var ramble: String?
    var caughtUpAt: Long
}

class MemoryShelf : Shelf {
    override var unsent = emptyList<Unsent>()
    override var heard = emptyList<String>()
    override var ramble: String? = null
    override var caughtUpAt = 0L
}

/** Whether T3 never answered, so the same thing may work later. A refusal won't change by itself. */
fun unreached(e: Throwable): Boolean = when (e) {
    is ToolException, is SignedOutException, is HostException -> false
    is HttpException -> e.status >= 500 || e.status == 408 || e.status == 429
    else -> e is IOException
}

/** Everything sent to a thread goes through here, so that losing the signal doesn't lose the words. */
class Outbox(private val shelf: Shelf, private val now: () -> Long = System::currentTimeMillis) {
    fun holds(requestId: String) = shelf.unsent.any { it.requestId == requestId }

    fun add(u: Unsent) = synchronized(LOCK) { shelf.unsent += u }
    fun remove(id: String) = synchronized(LOCK) { shelf.unsent = shelf.unsent.filter { it.id != id } }

    /** Returns false if T3 can't be reached, in which case it is kept. Throws if T3 refuses it. */
    suspend fun send(threads: Threads, u: Unsent, settled: suspend (Unsent, Exception?) -> Unit = { _, _ -> }): Boolean {
        add(u)
        var gone = false
        var refused: Exception? = null
        flush(threads) { x, e -> if (x.id == u.id) { gone = true; refused = e } else settled(x, e) }
        refused?.let { throw it }
        return gone
    }

    /** Sends what is waiting, oldest first, until T3 can't be reached. */
    suspend fun flush(threads: Threads, settled: suspend (Unsent, Exception?) -> Unit = { _, _ -> }) {
        if (shelf.unsent.isEmpty()) return
        SENDING.withLock {
            for (u in shelf.unsent) {
                val error: Exception? = if (now() - u.at > KEEP_MS) {
                    IOException("It waited more than 12 hours, so it may be out of date")
                } else {
                    // Once T3 has it, it must also leave the shelf.
                    withContext(NonCancellable) {
                        try {
                            deliver(threads, u)
                            null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            e
                        }.also { if (it == null) remove(u.id) }
                    }
                }
                if (error is SignedOutException) throw error
                if (error != null && unreached(error) && now() - u.at <= KEEP_MS) return
                remove(u.id)
                settled(u, error)
            }
        }
    }

    private suspend fun deliver(threads: Threads, u: Unsent) {
        val request = u.requestId ?: return threads.send(u.threadId, u.text, u.id)
        val answers = u.answers?.let(::JSONObject) ?: run {
            // Tapped on a notification, so the question has to be read again to know what T3 wants back.
            val q = threads.question(u.threadId, u.title, request).questions.firstOrNull { it.id == u.questionId } ?: throw ToolException("", "That question has changed")
            JSONObject().put(q.id, (if (u.picks.isNotEmpty()) q.encodePicks(u.picks) else q.encodeTyped(u.text)) ?: throw ToolException("", "It has to be one of the options"))
        }
        threads.respond(u.threadId, request, answers)
    }

    private companion object {
        const val KEEP_MS = 12 * 60 * 60_000L
        val LOCK = Any()
        val SENDING = Mutex()
    }
}
