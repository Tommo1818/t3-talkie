package io.github.tommo1818.sidetone.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else List(length()) { getJSONObject(it) }
internal fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else List(length()) { getString(it) }
/** `optString` turns JSON null into the text "null". */
internal fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).trim().ifEmpty { null }

data class ThreadInfo(val id: String, val title: String, val status: String)

data class Model(val provider: String, val id: String, val label: String) {
    val key get() = "$provider/$id"
}

data class Question(val id: String, val text: String, val options: List<String>, val details: List<String>)

data class Pending(val threadId: String, val threadTitle: String, val requestId: String, val questions: List<Question>)

/** One look at a thread: what is new since the last look, and what it is doing. */
data class Snapshot(
    val id: String,
    val title: String,
    val status: String,
    val activeRun: String?,
    val background: List<String>,
    val questionIds: List<String>,
    /** Requests that only the T3 app can answer, such as permission prompts. */
    val approvals: Int,
    val messages: List<String>,
    val cursor: Int,
) {
    val busy get() = activeRun != null || background.isNotEmpty()
}

class Threads(private val t3: T3) {
    suspend fun list(): List<ThreadInfo> {
        val r = t3.tool("t3_thread_list", JSONObject().put("allProjects", true).put("settled", false).put("limit", 50))
        return r.optJSONArray("threads").objects()
            .filter { it.text("relationshipToParent") != "subagent" }
            .map { ThreadInfo(it.getString("threadId"), it.optString("title"), it.optString("status")) }
    }

    suspend fun models(): List<Model> =
        t3.tool("orchestrator_capabilities").optJSONArray("providers").objects()
            .flatMap { p -> p.optJSONArray("models").objects().map { Model(p.getString("providerInstanceId"), it.getString("id"), it.optString("label")) } }

    /** The newest position, so a new session starts from now and not from the thread's history. */
    suspend fun start(threadId: String, lookBack: Int = 6): Int {
        val r = t3.tool("t3_thread_read", JSONObject().put("threadId", threadId).put("limit", lookBack).put("maxCharsPerItem", 1))
        return (r.optJSONArray("items").objects().minOfOrNull { it.getInt("position") } ?: 0) - 1
    }

    suspend fun look(threadId: String, cursor: Int): Snapshot {
        val fresh = mutableListOf<String>()
        var at = cursor
        lateinit var thread: JSONObject
        for (page in 0 until 5) {
            val r = t3.tool(
                "t3_thread_read",
                JSONObject().put("threadId", threadId).put("afterPosition", at).put("limit", 50).put("maxCharsPerItem", 2000),
            )
            thread = r.getJSONObject("thread")
            var writing = false
            for (item in r.optJSONArray("items").objects().sortedBy { it.getInt("position") }) {
                // Stop before a message still being written, so the next look gets all of it.
                if (item.optString("type") == "assistant_message") {
                    if (item.optString("status") !in FINISHED) { writing = true; break }
                    item.text("text")?.let { fresh += it }
                }
                at = maxOf(at, item.getInt("position"))
            }
            if (writing || !r.optBoolean("hasMore")) break
        }
        val questions = thread.optJSONArray("pendingQuestionRequestIds").strings()
        return Snapshot(
            id = threadId,
            title = thread.optString("title"),
            status = thread.optString("status"),
            activeRun = thread.text("activeRunId"),
            background = thread.optJSONArray("pendingBackgroundTasks").objects().mapNotNull { it.text("description") },
            questionIds = questions,
            approvals = maxOf(0, thread.optInt("pendingRequestCount") - questions.size),
            messages = fresh,
            cursor = at,
        )
    }

    suspend fun question(s: Snapshot, requestId: String): Pending {
        val r = t3.tool("t3_pending_request", JSONObject().put("action", "read").put("threadId", s.id).put("requestId", requestId))
        return Pending(s.id, s.title, requestId, r.optJSONArray("questions").objects().map { q ->
            val o = q.optJSONArray("options").objects()
            Question(q.getString("id"), q.optString("question"), o.map { it.optString("label") }, o.map { it.optString("description") })
        })
    }

    suspend fun answer(p: Pending, answers: Map<String, String>) {
        t3.tool(
            "t3_pending_request",
            JSONObject().put("action", "respond").put("threadId", p.threadId).put("requestId", p.requestId).put("answers", JSONObject(answers)),
        )
    }

    suspend fun send(threadId: String, message: String) {
        t3.tool(
            "t3_thread_send",
            JSONObject().put("threadId", threadId).put("message", message).put("mode", "auto")
                .put("clientRequestId", UUID.randomUUID().toString()),
        )
    }

    private companion object {
        val FINISHED = setOf("completed", "failed", "interrupted", "cancelled")
    }
}
