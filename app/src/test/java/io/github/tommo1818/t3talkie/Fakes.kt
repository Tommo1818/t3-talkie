package io.github.tommo1818.t3talkie

import io.github.tommo1818.t3talkie.core.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

class FakeVoice : Voice {
    val log = mutableListOf<String>()
    /** What the user says each time the app listens; "" is silence. */
    val replies = ArrayDeque<String>()
    var inCall = false
    var window = 0L
    val spoken get() = log.filter { it.startsWith("say ") }.map { it.drop(4) }
    override suspend fun speak(text: String) { log += "say $text"; delay(1_000) }
    /** Keeps "talking" until the button ends it. */
    var untilFinished = false
    private var finish: CompletableDeferred<Unit>? = null
    override fun finish() { log += "finish"; finish?.complete(Unit) }
    override suspend fun listen(waitMs: Long, long: Boolean, sofar: (String) -> Unit): String? {
        log += if (long) "listen long" else "listen"
        val done = CompletableDeferred<Unit>().also { finish = it }
        val r = replies.removeFirstOrNull().orEmpty()
        if (r.isNotEmpty()) sofar(r.substringBefore(","))
        withTimeoutOrNull(if (r.isEmpty()) waitMs else if (untilFinished) 600_000 else 500) { done.await() }
        return r.ifEmpty { null }
    }
    override suspend fun cue(cue: Cue) { log += "cue $cue" }
    override suspend fun conversation(active: Boolean) { log += "conversation $active" }
    /** Headphones came out: quiet until the user presses. */
    var hushed = false
    override fun busy() = inCall || hushed
    override fun pressed() { hushed = false }
    override fun pressWindow(openForMs: Long) { window = openForMs }
}

class FakeSignals : Signals {
    val buzzes = mutableListOf<Buzz>()
    val alerts = mutableListOf<Alert>()
    /** What is still on screen. */
    val showing = linkedMapOf<String, Alert>()
    override fun buzz(b: Buzz) { buzzes += b }
    override fun alert(a: Alert) { alerts += a; showing[a.key] = a }
    override fun clear(key: String) { showing -= key }
}

class FakeT3 : T3 {
    /** Fails only what the user sends or answers. */
    var refuse = false
    /** T3 is there, but says no. */
    var reject = false
    /** Only the host can't be reached. */
    var hostFailure: Exception? = null
    val messages = mutableListOf<Pair<String, String>>()
    var activeRun: String? = "run1"
    var question: String? = null
    /** Message-type questions, which T3 counts but does not name on the thread. */
    var quietQuestion = false
    var missing = emptySet<String>()
    var approvals = 0
    var defaultModel = true
    var questions = """[{"id":"q","question":"Which colour?","options":[{"label":"Red","description":"r"},{"label":"Blue","description":"b"}]}]"""
    var failure: Exception? = null
    val calls = mutableListOf<Pair<String, JSONObject>>()
    var host: (JSONObject) -> JSONObject = { reply("ok") }
    val hostInputs = mutableListOf<JSONObject>()

    /** Cuts texts the way T3 does. */
    private fun cut(item: JSONObject, args: JSONObject, from: Int) {
        val text = item.getString("text"); val end = minOf(text.length, from + args.optInt("maxCharsPerItem", 500))
        item.put("text", text.substring(from, end)).put("textTruncated", end < text.length)
        if (end < text.length) item.put("nextTextOffset", end)
    }

    fun reply(speech: String, message: String? = null, thread: String? = null, answer: String? = null, confirm: Boolean = false, expects: Boolean = false, action: String? = null, project: String? = null): JSONObject =
        JSONObject().put("speech", speech).put("message", message ?: JSONObject.NULL).put("thread_id", thread ?: JSONObject.NULL)
            .put("answer", answer ?: JSONObject.NULL).put("confirm", confirm).put("expects_reply", expects)
            .put("action", action ?: JSONObject.NULL).put("project_id", project ?: JSONObject.NULL)

    fun named(name: String) = calls.filter { it.first == name }.map { it.second }

    override suspend fun tool(name: String, args: JSONObject): JSONObject {
        failure?.let { throw it }
        calls += name to args
        if (refuse && !args.has("outputSchema") && (name == "t3_thread_send" || args.optString("action") == "respond")) throw java.io.IOException("No connection")
        if (reject && !args.has("outputSchema") && (name == "t3_thread_send" || args.optString("action") == "respond")) throw ToolException("no", "No thanks")
        if (args.has("outputSchema")) hostFailure?.let { throw it }
        return when (name) {
            "t3_thread_read" -> {
                if (args.getString("threadId") in missing) throw ToolException("thread_not_found", "gone")
                if (args.has("beforePosition")) return JSONObject().put("thread", JSONObject().put("title", "Game")).put("items", JSONArray())
                if (args.has("itemId")) return JSONObject().put("items", JSONArray().put(JSONObject().put("text", messages[args.getString("itemId").drop(1).toInt()].second).also { cut(it, args, args.getInt("textOffset")) }))
                if (args.optString("view") == "activity") return JSONObject().put("items", JSONArray("""[{"position":1,"type":"file_change","title":"Edited login.kt"}]"""))
                val after = args.optInt("afterPosition", -1)
                JSONObject().put("hasMore", false).put(
                    "thread",
                    JSONObject().put("title", "Game").put("status", "running").put("activeRunId", activeRun ?: JSONObject.NULL)
                        .put("link", "[Game](t3-thread://v2/env/mcp:1)").put("pendingRequestCount", (if (question == null) 0 else 1) + approvals)
                        .put("pendingQuestionRequestIds", JSONArray(listOfNotNull(question.takeUnless { quietQuestion }))),
                ).put("items", JSONArray(messages.mapIndexedNotNull { i, (status, text) ->
                    if (i <= after) null else JSONObject().put("position", i).put("type", "assistant_message").put("status", status).put("itemId", "m$i").put("text", text).also { cut(it, args, 0) }
                }))
            }
            "t3_pending_request" -> when (args.getString("action")) {
                "read" -> JSONObject().put("questions", JSONArray(questions))
                "list" -> JSONObject().put("requestIds", JSONArray(listOfNotNull(question)))
                else -> JSONObject().also { question = null }
            }
            "t3_thread_interrupt" -> JSONObject().also { activeRun = null }
            "t3_project_list" -> JSONObject("""{"projects":[{"id":"s","title":"No project","workspaceRoot":"/x/.t3/scratch"},{"id":"p","title":"Shop","workspaceRoot":"/x/shop"},{"id":"old","title":"Old","deletedAt":"2026"}],"nextCursor":null}""")
            "t3_thread_list" -> if (args.has("projectId")) JSONObject("""{"threads":[{"threadId":"h","title":"T3 Talkie host","providerInstanceId":"a","model":"small"}]}""") else JSONObject("""{"threads":[{"threadId":"t","title":"Game"},{"threadId":"w","title":"Website","updatedAt":"2026-12-24T08:00:00Z","waitingForInput":true,"providerInstanceId":"a","model":"big"},{"threadId":"h","title":"Sidetone host"}]}""")
            "t3_thread_launch", "t3_thread_send" -> {
                if (name == "t3_thread_launch" && !defaultModel && !args.has("modelSelection")) throw ToolException("invalid", "Pass modelSelection: the project has no default model.")
                if (args.has("outputSchema")) hostInputs += JSONObject(args.getString("message").let { it.substring(it.indexOf("\n{") + 1) })
                JSONObject().put("threadId", if (args.has("outputSchema")) "host" else args.optString("threadId", "new")).put("runId", "r")
            }
            "t3_thread_wait" -> JSONObject().put("output", host(hostInputs.last()))
            else -> error("unexpected $name")
        }
    }
}

class Memory(override var hostThread: String? = null, override val hostModel: Model? = Model("claudeAgent", "claude-haiku-5-5", "Haiku")) : HostMemory
