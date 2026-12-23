package io.github.tommo1818.sidetone

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.concurrent.thread

class VoiceFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    @Volatile private var body = "a voice".toByteArray()
    @Volatile private var hits = 0
    private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).also { server ->
        thread(isDaemon = true) {
            while (!server.isClosed) try {
                server.accept().use { c ->
                    val lines = c.getInputStream().bufferedReader()
                    while (!lines.readLine().isNullOrEmpty()) Unit
                    hits++
                    c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
                }
            } catch (_: IOException) { }
        }
    }
    @After fun stop() = server.close()

    private fun files(): VoiceFiles {
        val good = "a voice".toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(good).joinToString("") { "%02x".format(it) }
        return VoiceFiles(tmp.root.resolve("voice"), "http://127.0.0.1:${server.localPort}", listOf(VoiceFiles.Item("a.bin", good.size.toLong(), sha)))
    }

    @Test fun downloadsOnceAndReportsProgress() = runBlocking {
        val f = files(); var last = 0f
        assertFalse(f.ready())
        f.download { last = it }
        assertTrue(f.ready()); assertEquals(1f, last)
        f.download {}
        assertEquals(1, hits)
    }

    @Test fun neverKeepsDamagedFiles() {
        for (bad in listOf("a v0ice", "short", "far too long to be right")) {
            body = bad.toByteArray()
            val f = files()
            assertThrows(bad, IOException::class.java) { runBlocking { f.download {} } }
            assertFalse(f.ready())
            assertEquals(0, f.dir.listFiles()!!.size)
        }
    }

    @Test fun speechIsSplitAtSentences() {
        assertEquals(listOf("Two movement bugs are fixed.", "Version 0.1.1 is out now.", "Shall I go on?"), speechParts("Two movement bugs are fixed. Version 0.1.1 is out now. Shall I go on?"))
        assertEquals(listOf("Sent. The tests are still running."), speechParts("Sent. The tests are still running."))
        assertTrue(speechParts("  ").isEmpty())
    }

    @Test fun quietSpeechIsRaisedButNotEndlessly() {
        assertEquals(.95f, NaturalVoice.level(floatArrayOf(.5f, -.2f))[0], .001f)
        assertEquals(.15f, NaturalVoice.level(floatArrayOf(.05f))[0], .001f)
    }
}
