package com.jarvisai.assistant.agent.opencode

import com.jarvisai.assistant.agent.core.AgyBridgeService
import com.jarvisai.assistant.data.preferences.AuthPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

val OpenCodeJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true; isLenient = true }

internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject
internal fun JsonElement?.arr(): JsonArray? = this as? JsonArray
internal fun JsonObject?.str(key: String): String? = (this?.get(key) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
internal fun JsonObject?.long(key: String): Long? = (this?.get(key) as? JsonPrimitive)?.longOrNull ?: (this?.get(key) as? JsonPrimitive)?.doubleOrNull?.toLong()
internal fun JsonObject?.dbl(key: String): Double? = (this?.get(key) as? JsonPrimitive)?.doubleOrNull
internal fun JsonObject?.bool(key: String): Boolean? = (this?.get(key) as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject?.o(key: String): JsonObject? = this?.get(key) as? JsonObject
internal fun JsonObject?.a(key: String): JsonArray? = this?.get(key) as? JsonArray

class OpenCodeUnavailableException(message: String, val disabled: Boolean = false, val outdated: Boolean = false) : Exception(message)

@Serializable
data class OpenCodeStatus(
    val success: Boolean = false,
    val installed: Boolean = false,
    val running: Boolean = false,
    val starting: Boolean = false,
    val binary: String? = null,
    val version: String? = null,
    val error: String? = null,
    val logs: List<String>? = null,
    val uptime_seconds: Long? = null
)

@Serializable
data class OpenCodeCustomModel(
    val id: String,
    val name: String? = null,
    val context_length: Long? = null,
    val max_output_tokens: Long? = null,
    val reasoning: Boolean = false,
    val no_tools: Boolean = false,
    val images: Boolean = false,
    val detected: String? = null
)

@Serializable
data class OpenCodeCustomProvider(
    val id: String = "",
    val name: String = "",
    val kind: String = "openai",
    val base_url: String = "",
    val api_key: String? = null,
    val has_api_key: Boolean = false,
    val api_key_hint: String? = null,
    val headers: Map<String, String>? = null,
    val models: List<OpenCodeCustomModel> = emptyList()
)

@Serializable
private data class CustomProvidersResponse(
    val success: Boolean = false,
    val error: String? = null,
    val providers: List<OpenCodeCustomProvider> = emptyList()
)

@Serializable
private data class CustomProviderResponse(val success: Boolean = false, val error: String? = null, val provider: OpenCodeCustomProvider? = null)

@Serializable
private data class FetchModelsResponse(val success: Boolean = false, val error: String? = null, val models: List<OpenCodeCustomModel> = emptyList())

@Serializable
private data class FetchModelsRequest(val kind: String, val base_url: String, val api_key: String, val id: String)

@Serializable
data class OpenCodeCliJob(
    val kind: String = "",
    val running: Boolean = false,
    val exit_code: Int? = null,
    val log: String = ""
)

@Serializable
private data class CliJobResponse(val success: Boolean = false, val error: String? = null, val job: OpenCodeCliJob? = null)

@Serializable
private data class OpenCodeSimpleResponse(val success: Boolean = false, val error: String? = null)

data class OpenCodeMcpServer(
    val name: String,
    val saved: Boolean,
    val config: JsonObject?,
    val status: String?,
    val error: String?
)

/**
 * Full AntiGem `/api/opencode/` endpoints (SSE event stream, v2 API relay, custom providers,
 * MCP server registry, CLI jobs) exposed as clean helpers alongside [OpenCodeBridgeClient].
 */
object OpenCodeBridgeApi {
    private val jsonType = "application/json".toMediaType()
    private val bridge: AgyBridgeService get() = AgyBridgeService.instance

    private fun url(path: String) = AuthPreferences.currentBridgeHttpUrl.trimEnd('/') + "/api/opencode" + path

    private val slowClient by lazy { bridge.client.newBuilder().readTimeout(75, TimeUnit.SECONDS).build() }
    private val streamClient by lazy { bridge.client.newBuilder().readTimeout(60, TimeUnit.SECONDS).retryOnConnectionFailure(true).build() }

    private suspend fun execute(request: Request): String = withContext(Dispatchers.IO) {
        slowClient.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val isJson = text.trimStart().let { it.startsWith("{") || it.startsWith("[") }
            if (resp.code == 404 && !isJson) throw OpenCodeUnavailableException("This server has no OpenCode support yet.", outdated = true)
            if (resp.code == 503 && text.contains("\"disabled\":true")) {
                throw OpenCodeUnavailableException("The server was started with OpenCode turned off.", disabled = true)
            }
            if (!resp.isSuccessful) {
                val msg = runCatching { OpenCodeJson.parseToJsonElement(text).obj() }.getOrNull()
                    ?.let { it.str("error") ?: it.str("message") }
                    ?: text.trim().take(200)
                error(msg.ifBlank { "HTTP ${resp.code}" })
            }
            text
        }
    }

    suspend fun api(method: String, path: String, body: JsonElement? = null): Result<JsonElement> = runCatching {
        val rb = when {
            body != null -> OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)
            method == "POST" || method == "PUT" || method == "PATCH" -> "{}".toRequestBody(jsonType)
            else -> null
        }
        val text = execute(Request.Builder().url(url("/x$path")).method(method, rb).build())
        if (text.isBlank()) JsonNull else OpenCodeJson.parseToJsonElement(text)
    }

    suspend fun get(path: String) = api("GET", path)
    suspend fun post(path: String, body: JsonElement? = null) = api("POST", path, body)

    fun events(onConnected: suspend () -> Unit = {}, onDisconnected: (Throwable?) -> Unit = {}): Flow<JsonObject> = flow {
        var backoff = 1_000L
        while (currentCoroutineContext().isActive) {
            var failure: Throwable? = null
            try {
                val req = Request.Builder().url(url("/x/event")).header("Accept", "text/event-stream").get().build()
                streamClient.newCall(req).execute().use { resp ->
                    if (resp.code == 503 && resp.peekBody(4096).string().contains("\"disabled\":true")) {
                        throw OpenCodeUnavailableException("OpenCode is turned off on the server.", disabled = true)
                    }
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val source = resp.body?.source() ?: error("no body")
                    backoff = 1_000L
                    onConnected()
                    val data = StringBuilder()
                    while (currentCoroutineContext().isActive) {
                        val line = source.readUtf8Line() ?: break
                        when {
                            line.isEmpty() -> {
                                if (data.isNotEmpty()) {
                                    runCatching { OpenCodeJson.parseToJsonElement(data.toString()).obj() }.getOrNull()?.let { emit(it) }
                                    data.setLength(0)
                                }
                            }
                            line.startsWith("data:") -> {
                                if (data.isNotEmpty()) data.append('\n')
                                data.append(line.removePrefix("data:").removePrefix(" "))
                            }
                        }
                    }
                }
            } catch (e: OpenCodeUnavailableException) {
                onDisconnected(e)
                if (e.disabled || e.outdated) delay(60_000) else delay(backoff)
                continue
            } catch (e: Exception) {
                if (!currentCoroutineContext().isActive) break
                failure = e
            }
            onDisconnected(failure)
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(15_000L)
        }
    }.flowOn(Dispatchers.IO)

    suspend fun status(): Result<OpenCodeStatus> = runCatching {
        OpenCodeJson.decodeFromString<OpenCodeStatus>(execute(Request.Builder().url(url("/status")).get().build()))
    }

    suspend fun restart(): Result<Unit> = runCatching {
        val r = OpenCodeJson.decodeFromString<OpenCodeSimpleResponse>(execute(Request.Builder().url(url("/restart")).post("{}".toRequestBody(jsonType)).build()))
        if (!r.success) error(r.error ?: "OpenCode did not restart")
    }

    suspend fun startCliJob(action: String): Result<OpenCodeCliJob> = runCatching {
        val r = OpenCodeJson.decodeFromString<CliJobResponse>(execute(Request.Builder().url(url("/cli/$action")).post("{}".toRequestBody(jsonType)).build()))
        if (!r.success) error(r.error ?: "Could not start $action")
        r.job ?: OpenCodeCliJob(kind = action, running = true)
    }

    suspend fun cliJob(): Result<OpenCodeCliJob?> = runCatching {
        OpenCodeJson.decodeFromString<CliJobResponse>(execute(Request.Builder().url(url("/cli/job")).get().build())).job
    }

    suspend fun mcpList(): Result<List<OpenCodeMcpServer>> = runCatching {
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/mcp")).get().build())).obj()
        if (o.bool("success") == false) error(o.str("error") ?: "Could not list MCP servers")
        val saved = o.o("servers") ?: JsonObject(emptyMap())
        val live = o.o("status").a("data").orEmpty().mapNotNull { it.obj() }.associateBy { it.str("name").orEmpty() }
        val off = o.a("off").orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.toSet()
        (saved.keys + live.keys + off).filter { it.isNotBlank() }.distinct().sorted().map { name ->
            val st = live[name]?.o("status")
            if (name in off) OpenCodeMcpServer(name, name in saved.keys, saved[name]?.obj(), "disabled", null)
            else OpenCodeMcpServer(name, name in saved.keys, saved[name]?.obj(), st.str("status"), st.str("error"))
        }
    }

    suspend fun setMcpEnabled(name: String, enabled: Boolean): Result<Unit> = runCatching {
        val body = buildJsonObject { put("enabled", JsonPrimitive(enabled)) }
        val encoded = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        val o = OpenCodeJson.parseToJsonElement(
            execute(Request.Builder().url(url("/mcp/$encoded")).patch(OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build())
        ).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not change the MCP server")
    }

    suspend fun addLocalMcp(name: String, command: List<String>, env: Map<String, String>): Result<Unit> = runCatching {
        val body = buildJsonObject {
            put("type", JsonPrimitive("local"))
            put("command", JsonArray(command.map { JsonPrimitive(it) }))
            if (env.isNotEmpty()) put("environment", JsonObject(env.mapValues { JsonPrimitive(it.value) }))
        }
        val o = OpenCodeJson.parseToJsonElement(
            execute(Request.Builder().url(url("/mcp/$name")).put(OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build())
        ).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not add the MCP server")
    }

    suspend fun addRemoteMcp(name: String, serverUrl: String, headers: Map<String, String>): Result<Unit> = runCatching {
        val body = buildJsonObject {
            put("type", JsonPrimitive("remote"))
            put("url", JsonPrimitive(serverUrl))
            if (headers.isNotEmpty()) put("headers", JsonObject(headers.mapValues { JsonPrimitive(it.value) }))
        }
        val o = OpenCodeJson.parseToJsonElement(
            execute(Request.Builder().url(url("/mcp/$name")).put(OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build())
        ).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not add the MCP server")
    }

    suspend fun removeMcp(name: String): Result<Unit> = runCatching {
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/mcp/$name")).delete().build())).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not remove the MCP server")
    }

    suspend fun customProviders(): Result<List<OpenCodeCustomProvider>> = runCatching {
        val r = OpenCodeJson.decodeFromString<CustomProvidersResponse>(execute(Request.Builder().url(url("/custom-providers")).get().build()))
        if (!r.success) error(r.error ?: "Could not load custom providers")
        r.providers
    }

    suspend fun saveCustomProvider(p: OpenCodeCustomProvider): Result<OpenCodeCustomProvider> = runCatching {
        val body = OpenCodeJson.encodeToString(p).toRequestBody(jsonType)
        val req = if (p.id.isBlank()) Request.Builder().url(url("/custom-providers")).post(body).build()
        else Request.Builder().url(url("/custom-providers/${p.id}")).put(body).build()
        val r = OpenCodeJson.decodeFromString<CustomProviderResponse>(execute(req))
        if (!r.success) error(r.error ?: "Could not save provider")
        r.provider ?: p
    }

    suspend fun deleteCustomProvider(id: String): Result<Unit> = runCatching {
        val r = OpenCodeJson.decodeFromString<OpenCodeSimpleResponse>(execute(Request.Builder().url(url("/custom-providers/$id")).delete().build()))
        if (!r.success) error(r.error ?: "Could not delete provider")
    }

    suspend fun fetchModels(kind: String, baseUrl: String, apiKey: String, savedId: String = ""): Result<List<OpenCodeCustomModel>> = runCatching {
        val body = OpenCodeJson.encodeToString(FetchModelsRequest(kind, baseUrl, apiKey, savedId)).toRequestBody(jsonType)
        val r = OpenCodeJson.decodeFromString<FetchModelsResponse>(execute(Request.Builder().url(url("/custom-providers/fetch-models")).post(body).build()))
        if (!r.success) error(r.error ?: "Could not list models")
        r.models
    }

    suspend fun upload(fileName: String, base64: String, projectPath: String): Result<String> = runCatching {
        val body = buildJsonObject {
            put("filename", JsonPrimitive(fileName))
            put("base64Data", JsonPrimitive(base64))
            if (projectPath.isNotBlank()) put("projectPath", JsonPrimitive(projectPath))
        }
        val req = Request.Builder().url(AuthPreferences.currentBridgeHttpUrl.trimEnd('/') + "/api/upload")
            .post(OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build()
        OpenCodeJson.parseToJsonElement(execute(req)).obj().str("path") ?: error("the server did not save the file")
    }
}
