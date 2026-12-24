package io.github.tommo1818.t3talkie.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else List(length()) { getJSONObject(it) }
internal fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else List(length()) { getString(it) }
/** `optString` turns JSON null into the text "null". */
internal fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).trim().ifEmpty { null }

/** A project to start threads in. T3 keeps threads without one in [scratch]. */
data class Project(val id: String, val title: String, val scratch: Boolean = false)

/** The web address of a thread, which T3's phone app also opens. T3 gives either that or a link only it understands. */
fun hostedLink(link: String?): String? {
    Regex("""https://app\.t3\.codes/threads/[\w%.-]+/[\w%.-]+""").find(link.orEmpty())?.let { return it.value }
    val (env, id) = Regex("""t3-thread://v2/([^/)\s]+)/([^)\s]+)""").find(link.orEmpty())?.destructured ?: return null
    fun part(s: String) = java.net.URLEncoder.encode(java.net.URLDecoder.decode(s, "UTF-8"), "UTF-8")
    return "https://app.t3.codes/threads/${part(env)}/${part(id)}"
}

/** A page of a thread's messages, oldest first. */
class History(
    val title: String, val status: String, val running: Boolean, val link: String?, val said: List<Said>, val earlier: Int?,
    val questionIds: List<String>, val approval: Boolean,
)

data class ThreadInfo(val id: String, val title: String, val status: String, val updatedAt: Long = 0, val waiting: Boolean = false)

data class Model(val provider: String, val id: String, val label: String) {
    val key get() = "$provider/$id"
}

data class Question(
    val id: String,
    val text: String,
    val options: List<String>,
    val details: List<String> = emptyList(),
    /** What T3 wants back for each option. Usually the label. */
    val values: List<String> = options,
    val multi: Boolean = false,
    val custom: Boolean = true,
) {
    /** The reply T3 expects for [answer], or null if it has to be one of the options and isn't. */
    fun encode(answer: String): Any? {
        val exact = options.indexOfFirst { it.equals(answer.trim(), ignoreCase = true) }
        if (multi) {
            // Labels can contain commas, so look for the labels instead of splitting.
            val picked = if (exact >= 0) listOf(exact) else options.indices.filter { answer.contains(options[it], ignoreCase = true) }
            if (picked.isNotEmpty()) return JSONArray(picked.map { values[it] })
            return if (custom) JSONArray(listOf(answer)) else null
        }
        if (exact >= 0) return values[exact]
        return if (custom || options.isEmpty()) answer else null
    }

    fun encodePicks(picks: List<Int>): Any? {
        val chosen = picks.mapNotNull { values.getOrNull(it) }
        return if (chosen.isEmpty()) null else if (multi) JSONArray(chosen) else chosen[0]
    }

    /** A typed reply. Long lists are numbered on screen, so a bare number means that option. */
    fun encodeTyped(text: String): Any? {
        val n = text.trim().toIntOrNull()
        val named = options.any { it.equals(text.trim(), ignoreCase = true) }
        return if (n != null && !named && n in 1..options.size) encodePicks(listOf(n - 1)) else encode(text.trim())
    }
}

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
    val link: String? = null,
) {
    val busy get() = activeRun != null || background.isNotEmpty()
}

class Threads(private val t3: T3) {
    suspend fun list(): List<ThreadInfo> {
        val r = t3.tool("t3_thread_list", JSONObject().put("allProjects", true).put("settled", false).put("limit", 50))
        return r.optJSONArray("threads").objects()
            .filter { it.text("relationshipToParent") != "subagent" && it.optString("title") !in Host.TITLES }
            .map { ThreadInfo(
                it.getString("threadId"), it.optString("title"), it.optString("status"),
                runCatching { java.time.Instant.parse(it.optString("updatedAt")).toEpochMilli() }.getOrDefault(0), it.optBoolean("waitingForInput"),
            ) }
    }

    suspend fun projects(): List<Project> {
        val all = mutableListOf<Project>()
        var cursor: Int? = null
        for (page in 0 until 5) {
            val r = t3.tool("t3_project_list", JSONObject().put("limit", 100).also { a -> cursor?.let { a.put("cursor", it) } })
            all += r.optJSONArray("projects").objects().filter { it.isNull("deletedAt") && it.isNull("archivedAt") }.map {
                // The built-in one can't be started in by id.
                val scratch = it.optString("title") == "No project" && it.optString("workspaceRoot").trimEnd('/').endsWith("scratch")
                Project(it.getString("id"), it.optString("title"), scratch)
            }
            cursor = if (r.isNull("nextCursor")) break else r.getInt("nextCursor")
        }
        return all.sortedBy { it.scratch }
    }

    /** Starts a thread with the project's own model, permissions and workspace. Returns its id. */
    suspend fun launch(project: Project, message: String): String {
        val args = JSONObject().put("title", speakable(message, 60)).put("generateTitle", true).put("message", message)
            .put("clientRequestId", UUID.randomUUID().toString())
        if (project.scratch) args.put("scratch", true) else args.put("projectId", project.id)
        val r = try {
            t3.tool("t3_thread_launch", args)
        } catch (e: ToolException) {
            // Many projects have no default model, and then T3 wants to be told. Nothing was started.
            if ("modelSelection" !in e.message.orEmpty()) throw e
            t3.tool("t3_thread_launch", args.put("modelSelection", lastModel(project) ?: throw java.io.IOException("Choose a default model for ${project.title} in T3 first")))
        }
        return r.getString("threadId")
    }

    /** The model last used in the project, or else anywhere. */
    private suspend fun lastModel(project: Project): JSONObject? {
        suspend fun newest(where: JSONObject) = t3.tool("t3_thread_list", where.put("limit", 20)).optJSONArray("threads").objects()
            .firstOrNull { it.optString("title") !in Host.TITLES && it.text("model") != null && it.text("providerInstanceId") != null }
        val t = newest(JSONObject().put("projectId", project.id)) ?: newest(JSONObject().put("allProjects", true)) ?: return null
        return JSONObject().put("instanceId", t.getString("providerInstanceId")).put("model", t.getString("model"))
    }

    suspend fun interrupt(threadId: String) { t3.tool("t3_thread_interrupt", JSONObject().put("threadId", threadId)) }

    suspend fun history(threadId: String, before: Int? = null): History {
        val r = t3.tool(
            "t3_thread_read",
            JSONObject().put("threadId", threadId).put("limit", 30).put("maxCharsPerItem", 8000).also { a -> before?.let { a.put("beforePosition", it) } },
        )
        val thread = r.getJSONObject("thread")
        val (questions, approvals) = requests(threadId, thread)
        return History(
            thread.optString("title"), thread.optString("status"), thread.text("activeRunId") != null, hostedLink(thread.text("link")),
            r.optJSONArray("items").objects().sortedBy { it.getInt("position") }.mapNotNull { i ->
                val mine = when (i.optString("type")) { "user_message" -> true; "assistant_message" -> false; else -> return@mapNotNull null }
                i.text("text")?.let { Said(i.getInt("position"), mine, if (i.optBoolean("textTruncated")) "$it…" else it) }
            },
            if (r.isNull("earlierPosition")) null else r.optInt("earlierPosition").takeIf { it > 0 }, questions, approvals > 0,
        )
    }

    private suspend fun requests(threadId: String, thread: JSONObject): Pair<List<String>, Int> {
        val requests = thread.optInt("pendingRequestCount")
        var questions = thread.optJSONArray("pendingQuestionRequestIds").strings()
        // The thread only names questions a running turn is stuck on. Others are still answerable.
        if (requests > questions.size) {
            questions = t3.tool("t3_pending_request", JSONObject().put("action", "list").put("threadId", threadId)).optJSONArray("requestIds").strings()
        }
        return questions to maxOf(0, requests - questions.size)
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
                JSONObject().put("threadId", threadId).put("afterPosition", at).put("limit", 50).put("maxCharsPerItem", 4000),
            )
            thread = r.getJSONObject("thread")
            var writing = false
            for (item in r.optJSONArray("items").objects().sortedBy { it.getInt("position") }) {
                // Stop before a message still being written, so the next look gets all of it.
                if (item.optString("type") == "assistant_message") {
                    if (item.optString("status") !in FINISHED) { writing = true; break }
                    whole(threadId, item)?.let { fresh += it }
                }
                at = maxOf(at, item.getInt("position"))
            }
            if (writing || !r.optBoolean("hasMore")) break
        }
        val (questions, approvals) = requests(threadId, thread)
        return Snapshot(
            id = threadId,
            title = thread.optString("title"),
            status = thread.optString("status"),
            activeRun = thread.text("activeRunId"),
            background = thread.optJSONArray("pendingBackgroundTasks").objects().mapNotNull { it.text("description") },
            questionIds = questions,
            approvals = approvals,
            messages = fresh,
            cursor = at,
            link = hostedLink(thread.text("link")),
        )
    }

    /** An agent often ends with what it needs from the user, so a long message is read to its end. */
    private suspend fun whole(threadId: String, item: JSONObject): String? {
        val text = StringBuilder(item.text("text") ?: return null)
        var part = item
        for (page in 0 until 4) {
            if (!part.optBoolean("textTruncated") || part.isNull("nextTextOffset")) break
            part = t3.tool(
                "t3_thread_read",
                JSONObject().put("threadId", threadId).put("itemId", item.getString("itemId")).put("textOffset", part.getInt("nextTextOffset")).put("maxCharsPerItem", 20_000),
            ).optJSONArray("items").objects().firstOrNull() ?: break
            text.append(part.optString("text"))
        }
        return text.toString().trim()
    }

    /** The end of a conversation, for the host to answer from. With [activity], also what the agent did. */
    suspend fun digest(threadId: String, messages: Int = 16, activity: Boolean = true, chars: Int = 1_800): JSONObject {
        val r = t3.tool("t3_thread_read", JSONObject().put("threadId", threadId).put("limit", messages).put("maxCharsPerItem", 8000))
        val thread = r.getJSONObject("thread")
        val out = JSONObject().put("thread_id", threadId).put("title", thread.optString("title")).put("status", thread.optString("status"))
            .put("messages", JSONArray(r.optJSONArray("items").objects().sortedBy { it.getInt("position") }.mapNotNull { i ->
                val who = when (i.optString("type")) { "user_message" -> "user"; "assistant_message" -> "agent"; else -> return@mapNotNull null }
                i.text("text")?.let { JSONObject().put("from", who).put("text", gist(it, chars)) }
            }))
        if (activity) {
            val a = t3.tool("t3_thread_read", JSONObject().put("threadId", threadId).put("view", "activity").put("limit", 60).put("maxCharsPerItem", 160))
            out.put("did", JSONArray(a.optJSONArray("items").objects().sortedBy { it.getInt("position") }.filter { !it.optString("type").endsWith("_message") }.takeLast(40).map { i ->
                listOfNotNull(i.optString("type"), i.text("fileOperation"), i.text("title"), i.text("commandDescription") ?: i.text("text")).joinToString(": ").take(240)
            }))
        }
        return out
    }

    /** An agent's latest message in full, for reading aloud. */
    suspend fun latest(threadId: String): String? {
        val r = t3.tool("t3_thread_read", JSONObject().put("threadId", threadId).put("limit", 10).put("maxCharsPerItem", 20_000))
        return r.optJSONArray("items").objects().filter { it.optString("type") == "assistant_message" && it.text("text") != null }.maxByOrNull { it.getInt("position") }?.let { whole(threadId, it) }
    }

    suspend fun question(threadId: String, title: String, requestId: String): Pending {
        val r = t3.tool("t3_pending_request", JSONObject().put("action", "read").put("threadId", threadId).put("requestId", requestId))
        return Pending(threadId, title, requestId, r.optJSONArray("questions").objects().map { q ->
            val o = q.optJSONArray("options").objects()
            Question(
                q.getString("id"), q.optString("question"), o.map { it.optString("label") }, o.map { it.optString("description") },
                values = o.map { it.text("value") ?: it.optString("label") },
                multi = q.optBoolean("multiSelect"), custom = q.optBoolean("allowCustomAnswer", true),
            )
        })
    }

    suspend fun respond(threadId: String, requestId: String, answers: JSONObject) {
        t3.tool("t3_pending_request", JSONObject().put("action", "respond").put("threadId", threadId).put("requestId", requestId).put("answers", answers))
    }

    /** [requestId] stays the same when this is tried again, so T3 takes the message only once. */
    suspend fun send(threadId: String, message: String, requestId: String = UUID.randomUUID().toString()) {
        t3.tool(
            "t3_thread_send",
            JSONObject().put("threadId", threadId).put("message", message).put("mode", "auto")
                .put("clientRequestId", requestId),
        )
    }

    private companion object {
        val FINISHED = setOf("completed", "failed", "interrupted", "cancelled")
    }
}
