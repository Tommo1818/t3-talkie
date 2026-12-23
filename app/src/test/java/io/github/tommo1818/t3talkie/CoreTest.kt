package io.github.tommo1818.t3talkie

import io.github.tommo1818.t3talkie.core.*
import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    @Test fun addresses() {
        assertEquals("https://a.example.com", normaliseAddress(" https://a.example.com/mcp "))
        assertEquals("https://a.example.com:8443", normaliseAddress("a.example.com:8443"))
        assertEquals("http://127.0.0.1:47831", normaliseAddress("http://127.0.0.1:47831/mcp"))
        for (bad in listOf("", "http://a.example.com", "https://app.t3.codes/threads/x", "not an address"))
            assertThrows(bad, IllegalArgumentException::class.java) { normaliseAddress(bad) }
    }

    @Test fun markdownIsNotReadOut() {
        assertEquals(
            "Done. Fixed the menu in main.rs. See the PR and a link.",
            speakable("## Done\n- **Fixed** the `menu` in main.rs\n\n```rust\nfn x() {}\n```\nSee [the PR](https://x.y/1) and https://x.y"),
        )
        assertEquals("snake_case_name stays.", speakable("snake_case_name stays"))
        assertTrue(speakable("One. ".repeat(500), 100).length <= 100)
    }

    @Test fun yesHasToBeClear() {
        for (y in listOf("yes", "Yeah go ahead", "send it", "okay")) assertTrue(y, isYes(y))
        for (n in listOf("", "no don't do it", "don’t send it", "hmm", "yes no wait", "not yet")) assertFalse(n, isYes(n))
    }

    @Test fun answersMatchWhatT3Expects() {
        val one = Question("q", "?", listOf("Red", "Blue"), values = listOf("r", "b"))
        assertEquals("b", one.encode("blue"))
        assertEquals("purple", one.encode("purple"))
        assertNull(one.copy(custom = false).encode("purple"))
        assertEquals("""["r","b"]""", one.copy(multi = true).encode("Red, Blue").toString())
    }

    @Test fun threadLinksOpenOnTheWeb() {
        assertEquals("https://app.t3.codes/threads/env-1/mcp%3Aab-2", hostedLink("[A (b) title](t3-thread://v2/env-1/mcp:ab-2)"))
        assertEquals("https://app.t3.codes/threads/env-1/mcp%3Aab-2", hostedLink("[x](t3-thread://v2/env-1/mcp%3Aab-2)"))
        assertEquals("https://app.t3.codes/threads/env-1/mcp%3Aab-2", hostedLink("[x](https://app.t3.codes/threads/env-1/mcp%3Aab-2)"))
        assertNull(hostedLink(null)); assertNull(hostedLink("https://evil.example/t3"))
    }

    @Test fun recapsSurviveARestart() {
        val r = Recap(1, 600_001, 3, listOf(Recap.Item("t", "Game", needs = "Which colour?"), Recap.Item("u", "Shop", news = "Done.", working = true)), listOf(Recap.Sent("Game", "Hi")))
        assertEquals(r, Recap.parse(r.toJson())); assertEquals(10, r.minutes)
        assertNull(Recap.parse("nonsense"))
    }

    @Test fun riskyWords() {
        for (r in listOf("Delete the saves", "force-push it", "merge the PR", "deploy to prod")) assertTrue(r, needsReadBack(r))
        assertFalse(needsReadBack("Add tests for the menu"))
    }

    @Test fun repliesFromEventStreams() {
        val body = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"x\"}\n\nevent: message\ndata: {\"id\":3,\"result\":{\"a\":1}}\n\n"
        assertEquals(1, T3Client.parseReply(body, 3).getJSONObject("result").getInt("a"))
    }
}
