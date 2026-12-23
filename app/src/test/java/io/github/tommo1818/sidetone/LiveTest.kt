package io.github.tommo1818.sidetone

import io.github.tommo1818.sidetone.core.*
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
 * Runs only with SIDETONE_LIVE_ORIGIN and SIDETONE_LIVE_CODE (from `t3 auth pairing create`) set.
 */
class LiveTest {
    private fun query(url: String) = URI(url).rawQuery.split("&").associate { p -> p.substringBefore("=") to URLDecoder.decode(p.substringAfter("="), "UTF-8") }

    @Test fun walkWithARealAgent() {
        val origin = System.getenv("SIDETONE_LIVE_ORIGIN")
        val code = System.getenv("SIDETONE_LIVE_CODE")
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
            val t3 = T3Client(origin, token)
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
            } finally {
                println(voice.log.joinToString("\n"))
                job.cancel()
                t3.signOut()
            }
            assertThrows(SignedOutException::class.java) { runBlocking { threads.list() } }
        }
    }
}
