package io.github.tommo1818.t3talkie

import android.content.Intent
import com.sun.net.httpserver.HttpServer
import io.github.tommo1818.t3talkie.core.whenConnected
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class BrowserSignInTest {
    private val loopback = InetAddress.getByName("127.0.0.1")

    private fun get(url: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 3_000
        c.readTimeout = 3_000
        return c.responseCode to (if (c.responseCode < 400) c.inputStream.bufferedReader().readText() else "")
    }

    @Test fun awkwardConnectionsDoNotEndTheSignIn() = runBlocking {
        ServerSocket(0, 16, loopback).use { server ->
            val callback = listenForCallback(server)
            val at = "http://127.0.0.1:${server.localPort}"
            val silent = Socket(loopback, server.localPort)
            repeat(3) {
                Socket(loopback, server.localPort).apply {
                    getOutputStream().write("GET /favicon.ico HTTP/1.1\r\n".toByteArray())
                    setSoLinger(true, 0) // resets the connection
                    close()
                }
            }
            Socket(loopback, server.localPort).use { it.getOutputStream().write(byteArrayOf(22, 3, 1, 0, 5, 1, 10)) }
            assertEquals(404, get("$at/favicon.ico").first)
            assertFalse(callback.isCompleted)

            val (status, page) = get("$at/callback?code=a%2Bb&state=s")
            assertEquals(200, status)
            assertTrue("t3talkie://signed-in" in page)
            assertEquals(mapOf("code" to "a+b", "state" to "s"), withTimeout(2_000) { callback.await() })
            assertEquals("a browser that asks again still gets the page", 200, get("$at/callback?code=a%2Bb&state=s").first)
            silent.close()
        }
    }

    @Test fun theCodeIsOnlyTradedOnceTheAppIsBackOnScreen() = runBlocking {
        val trades = AtomicInteger()
        val t3 = HttpServer.create(InetSocketAddress(loopback, 0), 0)
        fun reply(path: String, status: Int, body: String, seen: () -> Unit = {}) = t3.createContext(path) { x ->
            seen()
            x.requestBody.readBytes()
            x.sendResponseHeaders(status, body.length.toLong())
            x.responseBody.use { it.write(body.toByteArray()) }
        }
        reply("/.well-known/oauth-authorization-server", 200, "{}")
        reply("/oauth/mcp/register", 201, """{"client_id":"c"}""")
        reply("/oauth/mcp/token", 200, """{"access_token":"tok"}""") { trades.incrementAndGet() }
        t3.start()
        try {
            val app = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
            val back = CompletableDeferred<Unit>()
            val token = async(Dispatchers.IO) { signInWithBrowser(app, "http://127.0.0.1:${t3.address.port}") { back.await() } }
            var opened: Intent? = null
            withTimeout(10_000) {
                while (opened == null) {
                    shadowOf(android.os.Looper.getMainLooper()).idle()
                    opened = shadowOf(app).nextStartedActivity
                    delay(20)
                }
            }
            val asked = opened!!.data!!
            val redirect = asked.getQueryParameter("redirect_uri")
            assertEquals(200, get("$redirect?code=x&state=${asked.getQueryParameter("state")}").first)
            delay(300)
            assertEquals("no network call while the browser is in front", 0, trades.get())
            back.complete(Unit)
            assertEquals("tok", withTimeout(5_000) { token.await() })
            assertEquals(1, trades.get())
        } finally {
            t3.stop(0)
        }
    }

    @Test fun waitsForTheNetworkButNeverRepeatsACallT3MayHaveSeen() = runBlocking {
        var calls = 0
        assertEquals("ok", whenConnected(waitMs = 1) { if (++calls < 4) throw UnknownHostException() else "ok" })
        assertEquals(4, calls)
        calls = 0
        try {
            whenConnected(waitMs = 1) { calls++; throw SocketTimeoutException() }
            fail()
        } catch (_: SocketTimeoutException) {}
        assertEquals(1, calls)
    }
}
