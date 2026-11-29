package com.jarvisai.assistant.agent.claude

import com.jarvisai.assistant.agent.core.AgyBridgeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

data class ClaudeSessionInfo(
    val id: String,
    val title: String,
    val isRunning: Boolean,
    val lastMessage: String? = null
)

data class ClaudeToolApproval(
    val toolCallId: String,
    val toolName: String,
    val inputJson: String,
    val description: String
)

sealed class ClaudeStreamEvent {
    data class TextDelta(val delta: String) : ClaudeStreamEvent()
    data class ThoughtDelta(val thought: String) : ClaudeStreamEvent()
    data class ToolApprovalRequested(val approval: ClaudeToolApproval) : ClaudeStreamEvent()
    data class SubagentProgress(val subagentId: String, val role: String, val status: String) : ClaudeStreamEvent()
    data class ExecutionComplete(val fullResponse: String) : ClaudeStreamEvent()
    data class Error(val message: String) : ClaudeStreamEvent()
}

class ClaudeBridgeClient(private val bridge: AgyBridgeService = AgyBridgeService.instance) {

    suspend fun getStatus(): Result<JSONObject> = withContext(Dispatchers.IO) {
        bridge.get("/api/claude/status").map { JSONObject(it) }
    }

    suspend fun listSessions(): Result<List<ClaudeSessionInfo>> = withContext(Dispatchers.IO) {
        bridge.get("/api/claude/sessions").map { responseText ->
            val json = JSONObject(responseText)
            val list = mutableListOf<ClaudeSessionInfo>()
            val sessionsArray = json.optJSONArray("sessions") ?: JSONArray()
            for (i in 0 until sessionsArray.length()) {
                val obj = sessionsArray.getJSONObject(i)
                list.add(
                    ClaudeSessionInfo(
                        id = obj.getString("id"),
                        title = obj.optString("title", "Claude Chat"),
                        isRunning = obj.optBoolean("isRunning", false),
                        lastMessage = obj.optString("lastMessage")
                    )
                )
            }
            list
        }
    }

    suspend fun sendPrompt(sessionId: String, prompt: String): Result<Unit> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("prompt", prompt)
        }
        bridge.post("/api/claude/sessions/$sessionId/prompt", payload.toString()).map { Unit }
    }

    suspend fun submitToolApproval(sessionId: String, toolCallId: String, approved: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("toolCallId", toolCallId)
            put("approved", approved)
        }
        bridge.post("/api/claude/sessions/$sessionId/approval", payload.toString()).map { Unit }
    }

    fun attachSessionStream(sessionId: String): Flow<ClaudeStreamEvent> = callbackFlow {
        val wsUrl = "${bridge.getBaseUrl().replace("http", "ws")}/api/claude/sessions/$sessionId/events"
        val request = Request.Builder().url(wsUrl).build()

        val ws = bridge.httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    when (json.optString("type")) {
                        "text_delta" -> trySend(ClaudeStreamEvent.TextDelta(json.optString("delta")))
                        "thought_delta" -> trySend(ClaudeStreamEvent.ThoughtDelta(json.optString("thought")))
                        "approval_required" -> {
                            val approval = ClaudeToolApproval(
                                toolCallId = json.getString("toolCallId"),
                                toolName = json.getString("toolName"),
                                inputJson = json.optString("input"),
                                description = json.optString("description")
                            )
                            trySend(ClaudeStreamEvent.ToolApprovalRequested(approval))
                        }
                        "subagent_progress" -> {
                            trySend(ClaudeStreamEvent.SubagentProgress(
                                subagentId = json.getString("subagentId"),
                                role = json.optString("role"),
                                status = json.optString("status")
                            ))
                        }
                        "complete" -> trySend(ClaudeStreamEvent.ExecutionComplete(json.optString("fullResponse")))
                        "error" -> trySend(ClaudeStreamEvent.Error(json.optString("message")))
                    }
                } catch (e: Exception) {
                    trySend(ClaudeStreamEvent.Error("Parse failure: ${e.message}"))
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                trySend(ClaudeStreamEvent.Error("Stream disconnected: ${t.message}"))
                close()
            }
        })

        awaitClose { ws.close(1000, "Flow closed") }
    }

    suspend fun killSession(sessionId: String): Result<Unit> = withContext(Dispatchers.IO) {
        bridge.post("/api/claude/sessions/$sessionId/kill", "{}").map { Unit }
    }

    // ---- Extended AntiGem Bridge Endpoints (Settings, Providers, MCP, Plugins, Memory, Voice)

    private fun fullUrl(path: String): String =
        bridge.getBaseUrl().trimEnd('/') + "/api/claude" + path

    private suspend fun executeJson(request: Request): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            bridge.client.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty().trim()
                if (resp.code == 404 && !text.startsWith("{")) {
                    throw IllegalStateException("The running bridge does not expose this Claude route.")
                }
                if (resp.code == 503 && text.contains("\"disabled\":true")) {
                    throw IllegalStateException("The local server was started with Claude Code turned off.")
                }
                if (!resp.isSuccessful && !text.startsWith("{")) {
                    error("HTTP ${resp.code}: ${text.take(140)}")
                }
                JSONObject(text.ifBlank { "{}" })
            }
        }
    }

    private suspend fun jsonGet(path: String): Result<JSONObject> =
        executeJson(Request.Builder().url(fullUrl(path)).get().build())

    private suspend fun jsonPost(path: String, body: JSONObject = JSONObject()): Result<JSONObject> =
        executeJson(
            Request.Builder()
                .url(fullUrl(path))
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
        )

    private suspend fun jsonPut(path: String, body: JSONObject): Result<JSONObject> =
        executeJson(
            Request.Builder()
                .url(fullUrl(path))
                .put(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
        )

    private suspend fun jsonPatch(path: String, body: JSONObject): Result<JSONObject> =
        executeJson(
            Request.Builder()
                .url(fullUrl(path))
                .patch(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
        )

    private suspend fun jsonDelete(path: String): Result<JSONObject> =
        executeJson(Request.Builder().url(fullUrl(path)).delete().build())

    suspend fun getInfo(refresh: Boolean = false, cwd: String? = null): Result<JSONObject> {
        val q = listOfNotNull(
            if (refresh) "refresh=1" else null,
            cwd?.takeIf { it.isNotBlank() }?.let { "cwd=" + java.net.URLEncoder.encode(it, "UTF-8") }
        ).joinToString("&")
        return jsonGet(if (q.isEmpty()) "/info" else "/info?$q")
    }

    suspend fun logout(): Result<JSONObject> = jsonPost("/auth/logout")

    suspend fun startLogin(method: String): Result<JSONObject> =
        jsonPost("/auth/login", JSONObject().put("method", method))

    suspend fun loginState(loginId: String): Result<JSONObject> =
        jsonGet("/auth/login/$loginId")

    suspend fun submitLoginCode(loginId: String, code: String): Result<JSONObject> =
        jsonPost("/auth/login/$loginId/code", JSONObject().put("code", code))

    suspend fun cancelLogin(loginId: String): Result<JSONObject> =
        jsonDelete("/auth/login/$loginId")

    suspend fun getUsage(refresh: Boolean = false): Result<JSONObject> =
        jsonGet(if (refresh) "/usage?refresh=1" else "/usage")

    suspend fun getSettings(): Result<JSONObject> = jsonGet("/settings")

    suspend fun saveSettings(settings: JSONObject): Result<JSONObject> =
        jsonPut("/settings", JSONObject().put("settings", settings))

    suspend fun getProviders(): Result<JSONObject> = jsonGet("/providers")

    suspend fun saveProvider(provider: JSONObject): Result<JSONObject> {
        val id = provider.optString("id")
        return if (id.isBlank()) jsonPost("/providers", provider) else jsonPut("/providers/$id", provider)
    }

    suspend fun deleteProvider(id: String): Result<JSONObject> =
        jsonDelete("/providers/$id")

    suspend fun fetchProviderModels(id: String, freeOnly: Boolean): Result<JSONObject> =
        jsonPost("/providers/$id/fetch-models", JSONObject().put("free_only", freeOnly))

    suspend fun testProvider(provider: JSONObject, model: String): Result<JSONObject> =
        jsonPost("/providers/_test", JSONObject(provider.toString()).put("model", model))

    suspend fun getMcpServers(cwd: String? = null): Result<JSONObject> =
        jsonGet("/mcp" + (cwd?.takeIf { it.isNotBlank() }?.let { "?cwd=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""))

    suspend fun addMcpServer(req: JSONObject): Result<JSONObject> =
        jsonPost("/mcp", req)

    suspend fun removeMcpServer(name: String, scope: String? = null, cwd: String? = null): Result<JSONObject> {
        val q = buildString {
            append("/mcp?name=").append(java.net.URLEncoder.encode(name, "UTF-8"))
            scope?.let { append("&scope=").append(it) }
            cwd?.takeIf { it.isNotBlank() }?.let { append("&cwd=").append(java.net.URLEncoder.encode(it, "UTF-8")) }
        }
        return jsonDelete(q)
    }

    suspend fun setMcpServerEnabled(name: String, enabled: Boolean, cwd: String? = null): Result<JSONObject> =
        jsonPatch(
            "/mcp",
            JSONObject().put("name", name).put("enabled", enabled).apply {
                if (!cwd.isNullOrBlank()) put("cwd", cwd)
            }
        )

    suspend fun getPlugins(): Result<JSONObject> = jsonGet("/plugins")

    suspend fun pluginAction(action: String, body: JSONObject): Result<JSONObject> =
        jsonPost("/plugins/$action", body)

    suspend fun startCliJob(action: String): Result<JSONObject> = jsonPost("/cli/$action")

    suspend fun getCliJob(): Result<JSONObject> = jsonGet("/cli/job")

    suspend fun getSandbox(): Result<JSONObject> = jsonGet("/sandbox")

    suspend fun getMemory(scope: String, cwd: String? = null): Result<JSONObject> =
        jsonGet("/memory?scope=$scope" + (cwd?.takeIf { it.isNotBlank() }?.let { "&cwd=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""))

    suspend fun saveMemory(scope: String, cwd: String?, content: String): Result<JSONObject> =
        jsonPut(
            "/memory?scope=$scope" + (cwd?.takeIf { it.isNotBlank() }?.let { "&cwd=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""),
            JSONObject().put("content", content)
        )

    suspend fun getAutoMemory(cwd: String?): Result<JSONObject> =
        jsonGet("/memory/auto" + (cwd?.takeIf { it.isNotBlank() }?.let { "?cwd=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""))

    suspend fun deleteAutoMemory(cwd: String?, name: String): Result<JSONObject> {
        val prefix = "/memory/auto" + (cwd?.takeIf { it.isNotBlank() }?.let { "?cwd=" + java.net.URLEncoder.encode(it, "UTF-8") + "&" } ?: "?")
        return jsonDelete("${prefix}name=" + java.net.URLEncoder.encode(name, "UTF-8"))
    }

    suspend fun getSessionHistory(sessionId: String, full: Boolean = false): Result<JSONObject> =
        jsonGet("/sessions/$sessionId/history?media=refs" + if (full) "&full=1" else "")

    suspend fun renameSession(sessionId: String, title: String): Result<JSONObject> =
        jsonPost("/sessions/$sessionId/title", JSONObject().put("title", title))

    suspend fun rewindSession(sessionId: String, beforeUuid: String): Result<JSONObject> =
        jsonPost("/sessions/$sessionId/rewind", JSONObject().put("before_uuid", beforeUuid))

    suspend fun forkSession(sessionId: String, newId: String, title: String): Result<JSONObject> =
        jsonPost("/sessions/$sessionId/fork", JSONObject().put("new_id", newId).put("title", title))

    suspend fun deleteSession(sessionId: String): Result<JSONObject> =
        jsonDelete("/sessions/$sessionId")

    suspend fun saveAttachment(sessionId: String, name: String, mimeType: String, base64: String): Result<JSONObject> =
        jsonPost(
            "/attachments",
            JSONObject()
                .put("session_id", sessionId)
                .put("name", name)
                .put("mime_type", mimeType)
                .put("data", base64)
        )

    /** Dictation relay: sends 16 kHz mono PCM binary frames; transcript frames come back as text. */
    fun openVoice(language: String, listener: WebSocketListener): WebSocket {
        val voiceUrl = buildString {
            append(fullUrl("/voice"))
            append("?language=")
            append(java.net.URLEncoder.encode(language, "UTF-8"))
        }.replaceFirst("http", "ws")
        return bridge.wsClient.newWebSocket(Request.Builder().url(voiceUrl).build(), listener)
    }
}
