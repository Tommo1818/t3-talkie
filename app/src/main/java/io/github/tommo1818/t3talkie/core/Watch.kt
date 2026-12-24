package io.github.tommo1818.t3talkie.core

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** What the user already knows about a thread. */
data class Mark(val cursor: Int, val run: String?, val asked: Set<String> = emptySet(), val approvals: Int = 0)

fun marksToJson(m: Map<String, Mark>): String = JSONObject().apply {
    m.forEach { (id, k) -> put(id, JSONObject().put("cursor", k.cursor).put("run", k.run).put("asked", JSONArray(k.asked.toList())).put("approvals", k.approvals)) }
}.toString()

fun parseMarks(json: String?): Map<String, Mark> = runCatching {
    val o = JSONObject(json ?: "{}")
    o.keys().asSequence().associateWith { id -> o.getJSONObject(id).let { Mark(it.getInt("cursor"), it.text("run"), it.optJSONArray("asked").strings().toSet(), it.optInt("approvals")) } }
}.getOrDefault(emptyMap())

/** One look at the followed threads between walks. It only notifies, and never uses the host. */
class Watch(private val threads: Threads, private val signals: Signals, private val finished: Boolean = true) {
    /** Returns what the user knows now. A thread seen for the first time brings no news. */
    suspend fun check(ids: Collection<String>, before: Map<String, Mark>, answering: (String) -> Boolean = { false }): Map<String, Mark> {
        val after = mutableMapOf<String, Mark>()
        for (id in ids) {
            val known = before[id]
            val s = try {
                threads.look(id, known?.cursor ?: threads.start(id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ToolException) {
                // Deleted or unreadable. The others still matter.
                known?.let { after[id] = it }
                continue
            }
            val asked = s.questionIds.toSet()
            after[id] = Mark(s.cursor, s.activeRun, asked, s.approvals)
            for (gone in known?.asked.orEmpty() - asked) signals.clear(gone)
            for (q in asked - known?.asked.orEmpty()) if (!answering(q)) {
                val p = threads.question(id, s.title, q)
                val first = p.questions.firstOrNull() ?: continue
                // A notification can only answer a single question. The app can do the rest.
                val open = Open(q, first.id, s.title, speakable(first.text, 500), first.options, first.multi, first.custom || first.options.isEmpty(), threadId = id)
                signals.buzz(Buzz.NeedsYou)
                signals.alert(Alert(Alert.Kind.NeedsYou, q, "${s.title} has a question", open.text, question = open.takeIf { p.questions.size == 1 }, threadId = id))
            }
            if (s.approvals > (known?.approvals ?: 0)) {
                signals.buzz(Buzz.NeedsYou)
                signals.alert(Alert(Alert.Kind.NeedsYou, "approve $id", "${s.title} needs your approval", "Approve or refuse it in T3.", link = s.link, threadId = id))
            } else if (s.approvals == 0 && (known?.approvals ?: 0) > 0) signals.clear("approve $id")
            if (known == null || s.messages.isEmpty()) continue
            if (s.activeRun != null && s.activeRun == known.run) {
                // Still going. Keep the place, so its last words are news once it has finished.
                after[id] = after.getValue(id).copy(cursor = known.cursor)
            } else if (finished) {
                signals.buzz(Buzz.Finished)
                signals.alert(Alert(Alert.Kind.Update, "update $id", s.title, headline(s.messages.last()), replyTo = id, threadId = id))
            }
        }
        return after
    }
}
