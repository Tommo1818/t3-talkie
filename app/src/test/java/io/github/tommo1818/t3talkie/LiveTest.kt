package io.github.tommo1818.t3talkie

import io.github.tommo1818.t3talkie.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

/**
 * The whole loop against a real T3 server and a real agent, apart from the audio.
 * Runs only with T3_TALKIE_LIVE_ORIGIN and T3_TALKIE_LIVE_CODE (from `t3 auth pairing create`) set.
 */
class LiveTest {
    private fun query(url: String) = URI(url).rawQuery.split("&").associate { p -> p.substringBefore("=") to URLDecoder.decode(p.substringAfter("="), "UTF-8") }

    @Test fun walkWithARealAgent() {
        val origin = System.getenv("T3_TALKIE_LIVE_ORIGIN")
        val code = System.getenv("T3_TALKIE_LIVE_CODE")
        assumeTrue(origin != null && code != null)
        runBlocking(Dispatchers.Default) {
            val signIn = SignIn(origin!!, "http://127.0.0.1:5999/callback")
            val page = signIn.start()
            // Stands in for the user approving in the browser.
            val decision = JSONObject().put("authorization", JSONObject(query(page)))
                .put("decision", JSONObject().put("_tag", "pairing-code").put("access", "full-access").put("code", code))
            val approved = Http.send("$origin/oauth/mcp/decision", "POST", decision.toString(), mapOf("Content-Type" to "application/json"))
            assertEquals(approved.body, 200, approved.status)
            val token = signIn.finish(query(JSONObject(approved.body).getString("redirectTo")))
            val t3log = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
            val client = T3Client(origin, token)
            val t3 = object : T3 {
                /** Notes what the host was asked, and how long it took to answer. */
                override suspend fun tool(name: String, args: JSONObject): JSONObject {
                    if (args.has("outputSchema")) {
                        asked = System.currentTimeMillis()
                        t3log += JSONObject(args.getString("message").let { it.substring(it.indexOf("\n{") + 1) })
                    }
                    return client.tool(name, args).also {
                        if (name == "t3_thread_wait" && it.has("output")) println("TIMING host ${t3log.last().optString("kind")}: ${System.currentTimeMillis() - asked} ms")
                    }
                }
                var asked = 0L
            }
            val threads = Threads(t3)
            val model = Host.pickModel(threads.models())!!
            println("host model: ${model.key}")

            val agent = t3.tool(
                "t3_thread_launch",
                JSONObject().put("scratch", true).put("title", "Menu work").put("runtimeMode", "full-access")
                    .put("modelSelection", JSONObject().put("instanceId", model.provider).put("model", model.id))
                    .put("message", "Use your AskUserQuestion tool to ask me: \"Which colour should the menu be?\" with options Red and Blue. After I answer, reply with one sentence naming the colour, then stop."),
            ).getString("threadId")
            assertTrue(threads.list().any { it.id == agent })

            val voice = FakeVoice()
            voice.replies += listOf("um what would you pick between them", "uh the second one please")
            val walk = Walk(threads, Host(t3, Memory(hostModel = model)), voice, WalkSettings(listOf(agent), pollMs = 1_500, answerWaitMs = 2_000))
            val job = launch { walk.run() }
            try {
                withTimeout(75_000) {
                    while (voice.spoken.none { it.startsWith("Answered: Blue") }) delay(200)
                    while (voice.spoken.last().let { it.startsWith("Answered") }) delay(200)
                    delay(1_500)
                    voice.replies += "tell it to write a haiku about the sea in its next message"
                    walk.talk()
                    while (walk.state.value.lines.none { it.text.startsWith("Sent to Menu work") }) delay(200)
                    // After sending, it says so, then reports the agent's finished turn.
                    while (voice.log.drop(voice.log.lastIndexOf("cue Sent")).count { it.startsWith("say ") } < 2) delay(200)
                }
                // The new abilities, on a second thread the app starts itself.
                val scratch = threads.projects().single { it.scratch }
                val id = threads.launch(scratch, "Run the shell command `sleep 90`, then say done.")
                val page = ThreadPage(threads, id)
                println("link: " + t3.tool("t3_thread_read", JSONObject().put("threadId", id)).getJSONObject("thread").opt("link"))
                withTimeout(60_000) {
                    while (!page.view.value.running) { page.refresh(); delay(500) }
                    assertTrue(page.view.value.toString(), page.view.value.said.any { it.mine })
                    assertTrue(page.view.value.link!!.startsWith("https://app.t3.codes/threads/"))
                    assertNull(page.view.value.error)
                    walk.follow(id)
                    while (walk.state.value.threads.none { it.id == id }) delay(200)
                    voice.replies += listOf("stop what the sleep thread is doing", "yes, stop it")
                    walk.talk()
                    while (walk.state.value.lines.none { it.text.startsWith("Stopped ") }) delay(200)
                    while (page.view.value.running) { page.refresh(); delay(500) }
                }
                withTimeout(60_000) {
                    while (walk.state.value.phase != Phase.Watching) delay(200)
                    voice.replies += listOf("start a new thread with no project and ask it to write a limerick about rain", "yes please")
                    walk.talk()
                    while (walk.state.value.lines.none { it.text.startsWith("Started a thread without a project") }) delay(200)
                    while (walk.state.value.threads.size < 3) delay(200)
                }
                suspend fun quiet() { while (walk.state.value.phase != Phase.Watching) delay(200); delay(1_000) }
                fun timed(what: String, from: Long) = println("TIMING $what: ${System.currentTimeMillis() - from} ms")
                withTimeout(75_000) {
                    quiet()
                    voice.replies += "what exact shell command did the sleep thread run, look it up"
                    val from = System.currentTimeMillis()
                    walk.talk()
                    while (t3log.none { it.has("looked_up") }) delay(100)
                    timed("until it looked something up", from)
                    quiet()
                    assertTrue(voice.spoken.takeLast(4).toString(), voice.spoken.takeLast(4).any { "90" in it || "ninety" in it || "sleep" in it.lowercase() })
                }
                withTimeout(90_000) {
                    quiet()
                    val from = System.currentTimeMillis()
                    voice.replies += listOf(
                        "okay so I've been thinking about the menu, um, the thread doing the menu work, I want it to write a short poem about menus, four lines, no wait make it two lines, and it has to mention soup, and don't create any files",
                        "yes send it",
                    )
                    walk.ramble()
                    while (walk.state.value.lines.none { it.text.startsWith("Sent to") && "word for word" in it.text }) delay(200)
                    timed("a whole ramble", from)
                    println("BRIEF " + walk.state.value.lines.last { "word for word" in it.text }.text)
                }
                withTimeout(90_000) {
                    quiet()
                    val from = System.currentTimeMillis()
                    walk.catchUp()
                    while (t3log.none { it.optString("kind") == "catch_up" }) delay(100)
                    quiet()
                    timed("a whole catch-up", from)
                }
                println(walk.recap())
            } finally {
                println(voice.log.joinToString("\n"))
                job.cancel()
                client.signOut()
            }
            assertThrows(SignedOutException::class.java) { runBlocking { threads.list() } }
        }
    }
}
