package io.github.tommo1818.t3talkie

import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import io.github.tommo1818.t3talkie.core.SignIn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Signs in through the phone's browser. T3 sends the result to a one-off listener on this phone,
 * because it only accepts https or loopback addresses for outside apps.
 *
 * [onScreen] returns once the app is in front again. Android 15 and later cut an app's network a few
 * seconds after it leaves the screen, so trading the code while the browser is still showing fails.
 */
suspend fun signInWithBrowser(context: Context, origin: String, onScreen: suspend () -> Unit): String =
    ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")).use { server ->
        val signIn = SignIn(origin, "http://127.0.0.1:${server.localPort}/callback")
        val page = signIn.start()
        val callback = listenForCallback(server)
        withContext(Dispatchers.Main) { CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(page)) }
        val query = withTimeoutOrNull(10 * 60_000L) { callback.await() } ?: throw IOException("The sign-in timed out. Try again")
        onScreen()
        signIn.finish(query)
    }

/**
 * Answers until [server] is closed. Browsers open spare connections, drop them and ask again, so each
 * connection gets its own thread and none of them can end the sign-in.
 */
internal fun listenForCallback(server: ServerSocket): Deferred<Map<String, String>> {
    val callback = CompletableDeferred<Map<String, String>>()
    thread(isDaemon = true, name = "sign-in") {
        while (true) {
            val socket = try { server.accept() } catch (_: IOException) { if (server.isClosed) break else continue }
            thread(isDaemon = true, name = "sign-in reply") {
                try { socket.use { answer(it, callback) } } catch (_: IOException) {}
            }
        }
    }
    return callback
}

private fun answer(socket: Socket, callback: CompletableDeferred<Map<String, String>>) {
    socket.soTimeout = 10_000
    val reader = socket.getInputStream().bufferedReader()
    val line = reader.readLine() ?: return
    val uri = Uri.parse("http://127.0.0.1" + line.split(' ').getOrElse(1) { "/" })
    val ours = line.startsWith("GET ") && uri.path == "/callback"
    try {
        // Closing with unread headers resets the connection and can lose the page.
        while (!reader.readLine().isNullOrEmpty()) Unit
        val body = (if (ours) DONE else "").toByteArray()
        val head = "HTTP/1.1 ${if (ours) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().run { write(head.toByteArray() + body); flush() }
    } finally {
        if (ours) callback.complete(uri.queryParameterNames.associateWith { uri.getQueryParameter(it).orEmpty() })
    }
}

private const val DONE = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1"><title>T3 Talkie</title>
<body style="margin:0;min-height:100vh;display:grid;place-content:center;gap:24px;text-align:center;background:#14201D;color:#F3EEE2;font:18px system-ui">
<div>Back to T3 Talkie to finish.</div><a href="t3talkie://signed-in" style="background:#F2B84B;color:#14201D;padding:16px 28px;border-radius:999px;text-decoration:none;font-weight:600">Open T3 Talkie</a>
<script>location.href="t3talkie://signed-in"</script>"""
