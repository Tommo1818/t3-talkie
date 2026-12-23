package io.github.tommo1818.sidetone

import io.github.tommo1818.sidetone.core.*
import kotlinx.coroutines.delay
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
    override suspend fun listen(waitMs: Long): String? {
        log += "listen"
        val r = replies.removeFirstOrNull().orEmpty()
        delay(if (r.isEmpty()) waitMs else 500)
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
    val messages = mutableListOf<Pair<String, String>>()
    var activeRun: String? = "run1"
    var question: String? = null
    /** Message-type questions, which T3 counts but does not name on the thread. */
    var quietQuestion = false
    var missing = emptySet<String>()
    var questions = """[{"id":"q","question":"Which colour?","options":[{"label":"Red","description":"r"},{"label":"Blue","description":"b"}]}]"""
    var failure: Exception? = null
    val calls = mutableListOf<Pair<String, JSONObject>>()
    var host: (JSONObject) -> JSONObject = { reply("ok") }
    val hostInputs = mutableListOf<JSONObject>()

    fun reply(speech: String, message: String? = null, thread: String? = null, answer: String? = null, confirm: Boolean = false, expects: Boolean = false): JSONObject =
        JSONObject().put("speech", speech).put("message", message ?: JSONObject.NULL).put("thread_id", thread ?: JSONObject.NULL)
            .put("answer", answer ?: JSONObject.NULL).put("confirm", confirm).put("expects_reply", expects)

    fun named(name: String) = calls.filter { it.first == name }.map { it.second }

    override suspend fun tool(name: String, args: JSONObject): JSONObject {
        failure?.let { throw it }
        calls += name to args
        if (refuse && !args.has("outputSchema") && (name == "t3_thread_send" || args.optString("action") == "respond")) throw java.io.IOException("No connection")
        return when (name) {
            "t3_thread_read" -> {
                if (args.getString("threadId") in missing) throw ToolException("thread_not_found", "gone")
                val after = args.optInt("afterPosition", -1)
                JSONObject().put("hasMore", false).put(
                    "thread",
                    JSONObject().put("title", "Game").put("status", "running").put("activeRunId", activeRun ?: JSONObject.NULL)
                        .put("pendingRequestCount", if (question == null) 0 else 1)
                        .put("pendingQuestionRequestIds", JSONArray(listOfNotNull(question.takeUnless { quietQuestion }))),
                ).put("items", JSONArray(messages.mapIndexedNotNull { i, (status, text) ->
                    if (i <= after) null else JSONObject().put("position", i).put("type", "assistant_message").put("status", status).put("text", text)
                }))
            }
            "t3_pending_request" -> when (args.getString("action")) {
                "read" -> JSONObject().put("questions", JSONArray(questions))
                "list" -> JSONObject().put("requestIds", JSONArray(listOfNotNull(question)))
                else -> JSONObject().also { question = null }
            }
            "t3_thread_interrupt" -> JSONObject()
            "t3_thread_launch", "t3_thread_send" -> {
                if (args.has("outputSchema")) hostInputs += JSONObject(args.getString("message").let { it.substring(it.indexOf("\n{") + 1) })
                JSONObject().put("threadId", if (args.has("outputSchema")) "host" else args.getString("threadId")).put("runId", "r")
            }
            "t3_thread_wait" -> JSONObject().put("output", host(hostInputs.last()))
            else -> error("unexpected $name")
        }
    }
}

class Memory(override var hostThread: String? = null, override val hostModel: Model? = Model("claudeAgent", "claude-haiku-5-5", "Haiku")) : HostMemory
