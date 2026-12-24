package io.github.tommo1818.t3talkie.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** The sign-in is missing, expired or was revoked in T3. */
class SignedOutException : IOException("Sign in to T3 again")

/** A tool call that T3 answered with a failure. */
class ToolException(val code: String, message: String) : IOException(message)

/** The host itself failed, though T3 answered. */
class HostException(message: String) : IOException(message)

class HttpException(val status: Int, body: String) : IOException("HTTP $status ${body.take(200)}")

/** A pasted address, `host`, `https://host` or `https://host/mcp`, as an origin. */
fun normaliseAddress(input: String): String {
    val raw = input.trim().trimEnd('/')
    require(raw.isNotEmpty()) { "Paste your T3 address first" }
    val uri = runCatching { URI(if ("://" in raw) raw else "https://$raw") }.getOrNull()
    val host = uri?.host
    require(uri != null && host != null) { "That doesn't look like a web address" }
    require(host != "app.t3.codes") { "That's the T3 website. Use the address that `t3 mcp url` prints" }
    val local = host == "localhost" || host == "127.0.0.1"
    require(uri.scheme == "https" || (uri.scheme == "http" && local)) { "The address has to start with https://" }
    return "${uri.scheme}://$host" + if (uri.port > 0) ":${uri.port}" else ""
}

internal object Http {
    data class Response(val status: Int, val body: String, val sessionId: String?)

    fun send(url: String, method: String, body: String?, headers: Map<String, String>, readTimeoutMs: Int = 30_000): Response {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = readTimeoutMs
            // A redirect must never carry the token to another host.
            c.instanceFollowRedirects = false
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = c.responseCode
            val stream = if (status >= 400) c.errorStream else c.inputStream
            val text = stream?.use { it.readBytes().decodeToString() }.orEmpty()
            return Response(status, text, c.getHeaderField("Mcp-Session-Id"))
        } finally {
            c.disconnect()
        }
    }
}

/** T3's sign-in for outside apps: OAuth with PKCE, no client secret. */
class SignIn(private val origin: String, private val redirectUri: String) {
    private val verifier = random(48)
    private val state = random(24)
    private lateinit var clientId: String

    /** Registers this app and returns the page the user approves it on. */
    suspend fun start(): String = withContext(Dispatchers.IO) {
        val meta = Http.send("$origin/.well-known/oauth-authorization-server", "GET", null, emptyMap())
        if (meta.status != 200) throw IOException("No T3 found at that address")
        val body = JSONObject()
            .put("client_name", "T3 Talkie")
            .put("redirect_uris", JSONArray().put(redirectUri))
            .put("token_endpoint_auth_method", "none")
        val r = Http.send("$origin/oauth/mcp/register", "POST", body.toString(), mapOf("Content-Type" to "application/json"))
        if (r.status !in 200..201) throw HttpException(r.status, r.body)
        clientId = JSONObject(r.body).getString("client_id")
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        "$origin/oauth/mcp/authorize?" + form(
            "response_type" to "code", "client_id" to clientId, "redirect_uri" to redirectUri,
            "code_challenge" to challenge, "code_challenge_method" to "S256",
            "state" to state, "resource" to "$origin/mcp",
        )
    }

    /** Trades the code from the redirect for a token. */
    suspend fun finish(query: Map<String, String>): String = withContext(Dispatchers.IO) {
        if (query["state"] != state) throw IOException("The sign-in reply didn't match. Try again")
        query["error"]?.let { throw IOException(if (it == "access_denied") "Access was declined in T3" else "T3 refused: $it") }
        val code = query["code"] ?: throw IOException("T3 sent no sign-in code")
        val body = form(
            "grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirectUri,
            "client_id" to clientId, "code_verifier" to verifier, "resource" to "$origin/mcp",
        )
        val r = whenConnected {
            Http.send("$origin/oauth/mcp/token", "POST", body, mapOf("Content-Type" to "application/x-www-form-urlencoded"))
        }
        // T3's codes last a minute.
        if (r.status == 400 && "invalid_grant" in r.body) throw IOException("That approval ran out. Try again, and come back here straight after approving")
        if (r.status != 200) throw HttpException(r.status, r.body)
        JSONObject(r.body).getString("access_token")
    }

    private fun form(vararg p: Pair<String, String>) =
        p.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8") }

    private fun random(n: Int) = b64(ByteArray(n).also { SecureRandom().nextBytes(it) })
    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
}

/**
 * Android can take a moment to give the network back to an app that has just returned to the screen.
 * Only failures to connect are repeated: T3 never saw those, so the one-use code is still good.
 */
internal suspend fun <T> whenConnected(tries: Int = 10, waitMs: Long = 500, call: () -> T): T {
    repeat(tries - 1) {
        try { return call() } catch (_: UnknownHostException) {} catch (_: ConnectException) {}
        delay(waitMs)
    }
    return call()
}

/** What the rest of the app needs from T3. */
interface T3 {
    suspend fun tool(name: String, args: JSONObject = JSONObject()): JSONObject
}

/** A small MCP client: JSON-RPC over HTTP, one request at a time per call. */
class T3Client(private val origin: String, private val token: String) : T3 {
    @Volatile private var session: Session? = null
    private var nextId = 1

    private class Session(val id: String?, val version: String)

    override suspend fun tool(name: String, args: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val result = try {
            rpc("tools/call", JSONObject().put("name", name).put("arguments", args))
        } catch (e: HttpException) {
            // T3 restarted and forgot this session. The call never ran, so it is safe to repeat.
            if (e.status != 404) throw e
            rpc("tools/call", JSONObject().put("name", name).put("arguments", args))
        }
        val text = result.optJSONArray("content")?.optJSONObject(0)?.optString("text").orEmpty()
        val data = result.optJSONObject("structuredContent") ?: runCatching { JSONObject(text) }.getOrNull()
        if (result.optBoolean("isError") || data?.optString("_tag") == "OrchestratorMcpFailure") {
            throw ToolException(data?.optString("code").orEmpty(), data?.optString("message")?.ifEmpty { null } ?: text)
        }
        data ?: JSONObject()
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        Http.send(
            "$origin/oauth/mcp/revoke", "POST", "token=" + URLEncoder.encode(token, "UTF-8"),
            mapOf("Content-Type" to "application/x-www-form-urlencoded"),
        )
        Unit
    }

    private val opening = Any()

    private fun rpc(method: String, params: JSONObject): JSONObject {
        // Several threads are read at once, and they share a session.
        val s = session ?: synchronized(opening) { session ?: open().also { session = it } }
        return try {
            post(s, method, params).first
        } catch (e: HttpException) {
            if (e.status == 404) synchronized(opening) { if (session === s) session = null }
            throw e
        }
    }

    private fun open(): Session {
        val params = JSONObject()
            .put("protocolVersion", "2025-06-18")
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "T3 Talkie").put("version", "0.5.0"))
        val (result, id) = post(null, "initialize", params)
        val s = Session(id, result.getString("protocolVersion"))
        val note = JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized")
        Http.send("$origin/mcp", "POST", note.toString(), headers(s))
        return s
    }

    private fun headers(s: Session?) = buildMap {
        put("Authorization", "Bearer $token")
        put("Content-Type", "application/json")
        put("Accept", "application/json, text/event-stream")
        s?.id?.let { put("Mcp-Session-Id", it) }
        s?.let { put("MCP-Protocol-Version", it.version) }
    }

    private fun post(s: Session?, method: String, params: JSONObject): Pair<JSONObject, String?> {
        val id = synchronized(this) { nextId++ }
        val body = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params)
        val r = Http.send("$origin/mcp", "POST", body.toString(), headers(s), readTimeoutMs = 70_000)
        if (r.status == 401) throw SignedOutException()
        if (r.status != 200) throw HttpException(r.status, r.body)
        val reply = parseReply(r.body, id)
        reply.optJSONObject("error")?.let { throw ToolException("", it.optString("message", "T3 refused the request")) }
        return reply.getJSONObject("result") to r.sessionId
    }

    companion object {
        /** The reply to [id], from a plain JSON body or an event stream. */
        internal fun parseReply(body: String, id: Int): JSONObject {
            if (body.trimStart().startsWith("{")) return JSONObject(body)
            return body.replace("\r\n", "\n").split("\n\n").asSequence()
                .map { event -> event.lines().filter { it.startsWith("data:") }.joinToString("\n") { it.drop(5).trimStart() } }
                .filter { it.startsWith("{") }
                .map { JSONObject(it) }
                .firstOrNull { it.optInt("id", -1) == id }
                ?: throw IOException("T3 sent an empty reply")
        }
    }
}
