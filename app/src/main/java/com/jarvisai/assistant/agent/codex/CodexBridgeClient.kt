package com.jarvisai.assistant.agent.codex

import com.jarvisai.assistant.agent.core.AgyBridgeService
import com.jarvisai.assistant.agent.opencode.bool
import com.jarvisai.assistant.agent.opencode.long
import com.jarvisai.assistant.agent.opencode.o
import com.jarvisai.assistant.agent.opencode.obj
import com.jarvisai.assistant.agent.opencode.str
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.model.TokenUsage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

val CodexJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true; isLenient = true }

class CodexUnavailableException(message: String, val disabled: Boolean = false, val outdated: Boolean = false) : Exception(message)

class CodexRpcException(message: String, val code: Int? = null, val unavailable: Boolean = false) : Exception(message)

@Serializable
data class CodexStatus(
    val success: Boolean = false,
    val installed: Boolean = false,
    val running: Boolean = false,
    val starting: Boolean = false,
    val binary: String? = null,
    val version: String? = null,
    val error: String? = null,
    val logs: List<String>? = null,
    val uptime_seconds: Long? = null,
    val termux_package: Boolean = false
)

@Serializable
data class CodexCliJob(
    val kind: String = "",
    val running: Boolean = false,
    val exit_code: Int? = null,
    val log: String = ""
)

@Serializable
private data class CodexCliJobResponse(val success: Boolean = false, val error: String? = null, val job: CodexCliJob? = null)

@Serializable
private data class CodexSimpleResponse(val success: Boolean = false, val error: String? = null)

data class CodexTurnMeta(
    val model: String?,
    val effort: String?,
    val usage: TokenUsage?,
    val durationMs: Long?
)

sealed class CodexSocketEvent {
    data object Opened : CodexSocketEvent()
    data class Frame(val frame: JsonObject) : CodexSocketEvent()
    data class Closed(val error: String?, val disabled: Boolean = false, val outdated: Boolean = false) : CodexSocketEvent()
}

/**
 * Talks to the bridge's `/api/codex/` endpoints. The bridge runs `codex app-server` (OpenAI's JSON-RPC protocol);
 * [rpc] invokes methods, [events] streams server notifications & interactive requests, and [reply] answers them.
 */
class CodexBridgeClient(private val bridge: AgyBridgeService = AgyBridgeService.instance) {
    private val jsonType = "application/json".toMediaType()

    private fun url(path: String) = AuthPreferences.currentBridgeHttpUrl.trimEnd('/') + "/api/codex" + path

    private val client by lazy { bridge.client.newBuilder().readTimeout(150, TimeUnit.SECONDS).build() }

    private suspend fun execute(request: Request): String = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val isJson = text.trimStart().let { it.startsWith("{") || it.startsWith("[") }
            if (resp.code == 404 && !isJson) {
                throw CodexUnavailableException("This server has no Codex support yet. Update and restart the server.", outdated = true)
            }
            if (resp.code == 503 && text.contains("\"disabled\":true")) {
                throw CodexUnavailableException("The server was started with Codex turned off. Restart it to use Codex.", disabled = true)
            }
            if (!resp.isSuccessful && !isJson) error(text.trim().take(200).ifBlank { "HTTP ${resp.code}" })
            text
        }
    }

    private fun post(path: String, body: JsonElement) =
        Request.Builder().url(url(path)).post(CodexJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build()

    suspend fun rpc(method: String, params: JsonElement? = null, timeoutMs: Long? = null): Result<JsonElement> = runCatching {
        val body = buildJsonObject {
            put("method", method)
            put("params", params ?: JsonObject(emptyMap()))
            timeoutMs?.let { put("timeout_ms", it) }
        }
        val o = CodexJson.parseToJsonElement(execute(post("/rpc", body))).obj() ?: error("Bad answer from server")
        if (o.bool("success") != true) {
            throw CodexRpcException(
                o.str("error")?.take(400) ?: "Codex did not answer",
                code = o.long("code")?.toInt(),
                unavailable = o.bool("codex_unavailable") == true
            )
        }
        o["result"] ?: JsonNull
    }

    suspend fun reply(key: String, result: JsonElement): Result<Unit> = runCatching {
        val o = CodexJson.parseToJsonElement(execute(post("/requests/$key/reply", buildJsonObject { put("result", result) }))).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Codex did not take the answer")
    }

    fun events(since: Long): Flow<CodexSocketEvent> = callbackFlow {
        val wsUrl = url("/ws?since=$since").replaceFirst("http", "ws")
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                trySend(CodexSocketEvent.Opened)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { CodexJson.parseToJsonElement(text).obj() }.getOrNull()?.let { trySend(CodexSocketEvent.Frame(it)) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                trySend(CodexSocketEvent.Closed(null))
                close()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val body = runCatching { response?.peekBody(4096)?.string() }.getOrNull().orEmpty()
                trySend(
                    CodexSocketEvent.Closed(
                        t.message ?: "connection failed",
                        disabled = response?.code == 503 && body.contains("\"disabled\":true"),
                        outdated = response?.code == 404
                    )
                )
                close()
            }
        }
        val ws = bridge.wsClient.newWebSocket(Request.Builder().url(wsUrl).build(), listener)
        awaitClose { ws.close(1000, null) }
    }.buffer(Channel.UNLIMITED)

    suspend fun turnsMeta(threadId: String): Result<Map<String, CodexTurnMeta>> = runCatching {
        val o = CodexJson.parseToJsonElement(
            execute(Request.Builder().url(url("/turns-meta?thread=" + URLEncoder.encode(threadId, "UTF-8"))).get().build())
        ).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "No turn data")
        parseTurnsMeta(o)
    }

    suspend fun status(): Result<CodexStatus> = runCatching {
        CodexJson.decodeFromString<CodexStatus>(execute(Request.Builder().url(url("/status")).get().build()))
    }

    suspend fun restart(): Result<Unit> = runCatching {
        val r = CodexJson.decodeFromString<CodexSimpleResponse>(execute(post("/restart", JsonObject(emptyMap()))))
        if (!r.success) error(r.error ?: "Codex did not restart")
    }

    suspend fun startCliJob(action: String): Result<CodexCliJob> = runCatching {
        val r = CodexJson.decodeFromString<CodexCliJobResponse>(execute(post("/cli/$action", JsonObject(emptyMap()))))
        if (!r.success) error(r.error ?: "Could not start $action")
        r.job ?: CodexCliJob(kind = action, running = true)
    }

    suspend fun cliJob(): Result<CodexCliJob?> = runCatching {
        CodexJson.decodeFromString<CodexCliJobResponse>(execute(Request.Builder().url(url("/cli/job")).get().build())).job
    }

    suspend fun upload(fileName: String, base64: String, projectPath: String): Result<String> = runCatching {
        val body = buildJsonObject {
            put("filename", JsonPrimitive(fileName))
            put("base64Data", JsonPrimitive(base64))
            if (projectPath.isNotBlank()) put("projectPath", JsonPrimitive(projectPath))
        }
        val req = Request.Builder().url(AuthPreferences.currentBridgeHttpUrl.trimEnd('/') + "/api/upload")
            .post(CodexJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build()
        CodexJson.parseToJsonElement(execute(req)).obj().str("path") ?: error("The server did not save the file")
    }

    companion object {
        fun parseTurnsMeta(o: JsonObject?): Map<String, CodexTurnMeta> =
            o.o("turns")?.mapValues { (_, v) ->
                val t = v.obj()
                val u = t.o("usage")
                val model = t.str("model")?.ifBlank { null }
                CodexTurnMeta(
                    model = model,
                    effort = t.str("effort")?.ifBlank { null },
                    usage = u?.let {
                        val input = it.long("input_tokens") ?: 0L
                        val cached = it.long("cached_input_tokens") ?: 0L
                        TokenUsage(
                            promptTokens = (input - cached).coerceAtLeast(0L).toInt(),
                            outputTokens = (it.long("output_tokens") ?: 0L).toInt(),
                            cachedTokens = cached.toInt(),
                            totalTokens = (it.long("total_tokens") ?: 0L).toInt(),
                            durationMs = t.long("duration_ms") ?: 0L,
                            model = model
                        )
                    },
                    durationMs = t.long("duration_ms")
                )
            }.orEmpty()
    }
}
