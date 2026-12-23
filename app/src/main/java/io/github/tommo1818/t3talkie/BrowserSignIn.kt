package io.github.tommo1818.t3talkie

import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import io.github.tommo1818.t3talkie.core.SignIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException

/**
 * Signs in through the phone's browser. T3 sends the result to a one-off listener on this phone,
 * because it only accepts https or loopback addresses for outside apps.
 */
suspend fun signInWithBrowser(context: Context, origin: String): String =
    ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
        val signIn = SignIn(origin, "http://127.0.0.1:${server.localPort}/callback")
        val page = signIn.start()
        withContext(Dispatchers.Main) { CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(page)) }
        signIn.finish(waitForCallback(server))
    }

private suspend fun waitForCallback(server: ServerSocket): Map<String, String> = withContext(Dispatchers.IO) {
    server.soTimeout = 1_000
    val until = System.nanoTime() + 10 * 60_000_000_000L
    while (System.nanoTime() < until) {
        // A short timeout, because closing the screen can't interrupt accept().
        val socket = try { runInterruptible { server.accept() } } catch (_: SocketTimeoutException) { continue }
        socket.use { s ->
            s.soTimeout = 5_000
            val line = runCatching { s.getInputStream().bufferedReader().readLine() }.getOrNull().orEmpty()
            val uri = Uri.parse("http://127.0.0.1" + line.split(' ').getOrElse(1) { "/" })
            val ours = uri.path == "/callback"
            val body = if (ours) DONE else ""
            s.getOutputStream().write(
                ("HTTP/1.1 ${if (ours) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${body.toByteArray().size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n$body").toByteArray(),
            )
            if (ours) return@withContext uri.queryParameterNames.associateWith { uri.getQueryParameter(it).orEmpty() }
        }
    }
    throw IOException("The sign-in timed out. Try again")
}

private const val DONE = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1"><title>T3 Talkie</title>
<body style="margin:0;min-height:100vh;display:grid;place-content:center;gap:24px;text-align:center;background:#14201D;color:#F3EEE2;font:18px system-ui">
<div>Back to T3 Talkie to finish.</div><a href="t3talkie://signed-in" style="background:#F2B84B;color:#14201D;padding:16px 28px;border-radius:999px;text-decoration:none;font-weight:600">Open T3 Talkie</a>
<script>location.href="t3talkie://signed-in"</script>"""
