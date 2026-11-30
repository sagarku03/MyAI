package com.jarvisai.assistant.agent.core

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.data.remote.BridgeConnectionState
import com.jarvisai.assistant.data.remote.JarvisHubConfig
import com.jarvisai.assistant.data.remote.SystemConnectionState
import com.jarvisai.assistant.data.remote.inspector.NetworkInspectorInterceptor
import com.jarvisai.assistant.data.remote.inspector.NetworkInspectorManager
import com.jarvisai.assistant.data.remote.core.LocalDirectProxySelector
import com.jarvisai.assistant.terminal.LocalServerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AgyConversationSummary(
    val id: String,
    val title: String,
    val createdAt: String,
    val stepsCount: Int = 0,
    val isRunning: Boolean = false,
    val lastActivity: String? = null
)

data class AgyProjectSummary(
    val name: String,
    val path: String
)

data class AgyActiveInstance(
    val conversationId: String,
    val model: String,
    val workspaceDir: String,
    val pid: Long = 0,
    val uptimeSeconds: Long = 0,
    val isBusy: Boolean = false
)

data class AgyHubStatus(
    val status: String = "idle",
    val port: String = BuildConfig.HUB_PORT.toString(),
    val csrfToken: String? = null,
    val error: String? = null,
    val logs: List<String> = emptyList()
)

class AgyBridgeService private constructor() {

    companion object {
        private const val TAG = "AgyBridgeService"
        val jsonMediaType = "application/json; charset=utf-8".toMediaType()
        val instance: AgyBridgeService by lazy { AgyBridgeService() }

        operator fun invoke(): AgyBridgeService = instance

        fun wsEndpoint(base: String, hubCsrf: Boolean = false): String {
            val root = base.substringBefore('?').trimEnd('/')
            val url = if (root.endsWith("/ws")) root else "$root/ws"
            return if (hubCsrf) "$url?hub_csrf=1" else url
        }
    }

    private fun attachBridgeHeaders(builder: Request.Builder): Request.Builder {
        val headerName = AuthPreferences.currentFramedHeader.takeIf { it.length == 20 }
            ?: AgyOkHttpClient.getFramedHeaderName().takeIf { it.length == 20 }
        if (!headerName.isNullOrBlank()) {
            builder.header(headerName, "true")
        }
        AuthPreferences.edgeHeader()?.let { (n, v) -> builder.header(n, v) }
        return builder
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .proxySelector(LocalDirectProxySelector)
        .connectTimeout(if (AuthPreferences.isRemoteEndpoint()) 12 else 5, TimeUnit.SECONDS)
        .readTimeout(if (AuthPreferences.isRemoteEndpoint()) 60 else 30, TimeUnit.SECONDS)
        .writeTimeout(if (AuthPreferences.isRemoteEndpoint()) 60 else 30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .addInterceptor { chain ->
            chain.proceed(attachBridgeHeaders(chain.request().newBuilder()).build())
        }
        .apply {
            if (NetworkInspectorManager.isEnabled) {
                addInterceptor(NetworkInspectorInterceptor("IDE Bridge (HTTP)"))
            }
        }
        .build()

    val httpClient: OkHttpClient
        get() = client

    val fastClient: OkHttpClient = OkHttpClient.Builder()
        .proxySelector(LocalDirectProxySelector)
        .connectTimeout(if (AuthPreferences.isRemoteEndpoint()) 8000 else 500, TimeUnit.MILLISECONDS)
        .readTimeout(if (AuthPreferences.isRemoteEndpoint()) 10000 else 1000, TimeUnit.MILLISECONDS)
        .writeTimeout(if (AuthPreferences.isRemoteEndpoint()) 10000 else 1000, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .addInterceptor { chain ->
            chain.proceed(attachBridgeHeaders(chain.request().newBuilder()).build())
        }
        .build()

    val wsClient: OkHttpClient = OkHttpClient.Builder()
        .proxySelector(LocalDirectProxySelector)
        .connectTimeout(if (AuthPreferences.isRemoteEndpoint()) 10000 else 1500, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(if (AuthPreferences.isRemoteEndpoint()) 10 else 3, TimeUnit.SECONDS)
        .pingInterval(if (AuthPreferences.isRemoteEndpoint()) 15 else 2, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .addInterceptor { chain ->
            chain.proceed(attachBridgeHeaders(chain.request().newBuilder()).build())
        }
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var appContext: Context? = null
    private var webSocket: WebSocket? = null

    private val _streamEvents = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val streamEvents: SharedFlow<String> = _streamEvents.asSharedFlow()

    private val _systemConnectionState = MutableStateFlow<SystemConnectionState>(SystemConnectionState.Offline)
    val systemConnectionState: StateFlow<SystemConnectionState> = _systemConnectionState.asStateFlow()

    private val _connectionState = MutableStateFlow(BridgeConnectionState.CONNECTING)
    val connectionState: StateFlow<BridgeConnectionState> = _connectionState.asStateFlow()

    private val _hubStatus = MutableStateFlow(AgyHubStatus())
    val hubStatus: StateFlow<AgyHubStatus> = _hubStatus.asStateFlow()

    private val _loginUrlEvents = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 5)
    val loginUrlEvents: SharedFlow<String> = _loginUrlEvents.asSharedFlow()

    private val _agyAccountEvents = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val agyAccountEvents: SharedFlow<Unit> = _agyAccountEvents.asSharedFlow()

    @Volatile
    private var isBridgeConnected: Boolean = false
    @Volatile
    private var currentAuthState: Boolean = true
    @Volatile
    private var currentAuthChecking: Boolean = false
    @Volatile
    private var currentHubStatusStr: String = "idle"
    @Volatile
    private var currentHubError: String? = null
    @Volatile
    private var currentCsrfValue: String = ""

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        AuthPreferences.getInstance(ctx)
    }

    fun getBaseUrl(): String {
        val configured = AuthPreferences.currentBridgeHttpUrl
        if (configured.isNotBlank() && AuthPreferences.currentRemoteMode) {
            return configured.trimEnd('/')
        }
        val ctx = appContext
        return if (ctx != null) {
            LocalServerManager.getBridgeUrl(ctx).trimEnd('/')
        } else {
            configured.ifBlank { AuthPreferences.DEFAULT_BRIDGE_HTTP_URL }.trimEnd('/')
        }
    }

    fun notifyAgyAccountChanged() {
        _agyAccountEvents.tryEmit(Unit)
    }

    fun recomputeSystemConnectionState() {
        if (!isBridgeConnected) {
            _systemConnectionState.value = SystemConnectionState.Offline
            return
        }
        _systemConnectionState.value = SystemConnectionState.Connected(
            hubStatus = currentHubStatusStr,
            error = currentHubError,
            isAuth = currentAuthState,
            isAuthChecking = currentAuthChecking,
            hasCsrfToken = currentCsrfValue.isNotBlank()
        )
    }

    fun updateHubStatus(newStatus: AgyHubStatus) {
        _hubStatus.value = newStatus
        currentHubStatusStr = newStatus.status
        currentHubError = newStatus.error
        if (!newStatus.csrfToken.isNullOrBlank()) {
            currentCsrfValue = newStatus.csrfToken
            com.jarvisai.assistant.data.remote.core.AgyCsrfManager.instance.setCachedToken(
                hubUrl = AuthPreferences.currentHubUrl,
                newToken = newStatus.csrfToken
            )
        } else if (newStatus.status == "stopped" || newStatus.status == "error") {
            currentCsrfValue = ""
            com.jarvisai.assistant.data.remote.core.AgyCsrfManager.instance.clearToken()
        }
        recomputeSystemConnectionState()
    }

    fun updateAuthState(isAuth: Boolean, isChecking: Boolean = false) {
        currentAuthState = isAuth
        currentAuthChecking = isChecking
        recomputeSystemConnectionState()
    }

    fun updateAuthChecking(isChecking: Boolean) {
        currentAuthChecking = isChecking
        recomputeSystemConnectionState()
    }

    fun updateConnectionState(newState: BridgeConnectionState) {
        _connectionState.value = newState
    }

    fun resetState() {
        notifyLocalStopped()
    }

    fun notifyLocalStopped() {
        isBridgeConnected = false
        currentHubStatusStr = "stopped"
        currentHubError = null
        currentCsrfValue = ""
        com.jarvisai.assistant.data.remote.core.AgyCsrfManager.instance.clearToken()
        _connectionState.value = BridgeConnectionState.OFFLINE_ERROR
        _hubStatus.value = AgyHubStatus(status = "stopped")
        _systemConnectionState.value = SystemConnectionState.Offline
        disconnectWebSocket()
    }

    suspend fun awaitBridgeReady(timeoutMs: Long = 8000L): Boolean {
        if (_systemConnectionState.value.isBridgeOnline || checkServerHealth(getBaseUrl())) {
            if (!isBridgeConnected) {
                isBridgeConnected = true
                recomputeSystemConnectionState()
            }
            return true
        }
        return withTimeoutOrNull(timeoutMs) {
            _systemConnectionState.first { it.isBridgeOnline }
            true
        } ?: checkServerHealth(getBaseUrl())
    }

    suspend fun awaitHubReady(timeoutMs: Long = 8000L): Boolean {
        if (_systemConnectionState.value.isHubOnline) return true
        return withTimeoutOrNull(timeoutMs) {
            _systemConnectionState.first { it.isHubOnline }
            true
        } ?: false
    }

    suspend fun checkServerHealth(httpBaseUrl: String = getBaseUrl()): Boolean = withContext(Dispatchers.IO) {
        try {
            val base = httpBaseUrl.trimEnd('/')
            val reqApi = Request.Builder().url("$base/api/health").get().build()
            fastClient.newCall(reqApi).execute().use { resp ->
                if (resp.isSuccessful) {
                    isBridgeConnected = true
                    _connectionState.value = BridgeConnectionState.CONNECTED_READY
                    return@withContext true
                }
            }
            val reqRoot = Request.Builder().url("$base/health").get().build()
            fastClient.newCall(reqRoot).execute().use { resp ->
                if (resp.isSuccessful) {
                    isBridgeConnected = true
                    _connectionState.value = BridgeConnectionState.CONNECTED_READY
                    return@withContext true
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    suspend fun fetchServerStatus(httpBaseUrl: String = getBaseUrl()): AgyHubStatus? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url("${httpBaseUrl.trimEnd('/')}/api/status").get().build()
            fastClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val json = JSONObject(response.body?.string().orEmpty().ifBlank { "{}" })
                val hubObj = json.optJSONObject("hub")
                val st = hubObj?.optString("status", if (hubObj.optBoolean("active", false)) "online" else "stopped")
                    ?: "stopped"
                val p = runCatching { java.net.URI(AuthPreferences.currentHubUrl).port.takeIf { it > 0 }?.toString() }
                    .getOrNull() ?: JarvisHubConfig.getHubPort(appContext).toString()
                val csrf = hubObj?.optString("csrf_token")?.takeIf { it.isNotBlank() }
                val err = hubObj?.optString("error")?.takeIf { it.isNotBlank() }
                val logsArr = hubObj?.optJSONArray("logs")
                val logsList = buildList {
                    if (logsArr != null) {
                        for (i in 0 until logsArr.length()) add(logsArr.optString(i))
                    }
                }
                isBridgeConnected = true
                AgyHubStatus(status = st, port = p, csrfToken = csrf, error = err, logs = logsList).also {
                    updateHubStatus(it)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun get(endpoint: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val path = if (endpoint.startsWith("/")) endpoint else "/$endpoint"
            val url = "${getBaseUrl()}$path"
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}: $body")
                body
            }
        }
    }

    suspend fun post(endpoint: String, jsonBody: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val path = if (endpoint.startsWith("/")) endpoint else "/$endpoint"
            val url = "${getBaseUrl()}$path"
            val req = Request.Builder()
                .url(url)
                .post(jsonBody.toRequestBody(jsonMediaType))
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}: $body")
                body
            }
        }
    }

    suspend fun fetchProjects(httpBaseUrl: String = getBaseUrl()): Result<List<AgyProjectSummary>> =
        withContext(Dispatchers.IO) {
            try {
                if (!awaitBridgeReady()) {
                    return@withContext Result.failure(Exception("IDE Bridge is offline"))
                }
                val request = Request.Builder().url("${httpBaseUrl.trimEnd('/')}/api/projects").get().build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(Exception("HTTP ${response.code}"))
                    }
                    val body = response.body?.string() ?: "{}"
                    val arr = JSONObject(body).optJSONArray("projects") ?: JSONArray()
                    val list = buildList {
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            add(AgyProjectSummary(name = obj.getString("name"), path = obj.getString("path")))
                        }
                    }
                    Result.success(list)
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchProjects failed: ${e.message}")
                Result.failure(e)
            }
        }

    suspend fun prewarm(
        conversationId: String?,
        model: String,
        workspaceDir: String? = null,
        httpBaseUrl: String = getBaseUrl()
    ) = withContext(Dispatchers.IO) {
        try {
            val targetId = conversationId ?: "new"
            val payload = JSONObject().apply {
                put("model", model)
                if (!workspaceDir.isNullOrBlank()) put("workspaceDir", workspaceDir)
            }.toString()
            val request = Request.Builder()
                .url("${httpBaseUrl.trimEnd('/')}/api/conversations/$targetId/warm")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            client.newCall(request).execute().use { }
        } catch (e: Exception) {
            Log.w(TAG, "prewarm failed (non-fatal): ${e.message}")
        }
    }

    suspend fun fetchActiveInstances(httpBaseUrl: String = getBaseUrl()): Result<List<AgyActiveInstance>> =
        withContext(Dispatchers.IO) {
            try {
                if (!awaitBridgeReady()) return@withContext Result.failure(Exception("IDE Bridge is offline"))
                val request = Request.Builder().url("${httpBaseUrl.trimEnd('/')}/api/instances").get().build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext Result.failure(Exception("HTTP ${response.code}"))
                    val arr = JSONObject(response.body?.string() ?: "{}").optJSONArray("instances") ?: JSONArray()
                    val list = buildList {
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            add(
                                AgyActiveInstance(
                                    conversationId = obj.getString("conversationId"),
                                    model = obj.optString("model", ""),
                                    workspaceDir = obj.optString("workspaceDir", ""),
                                    pid = obj.optLong("pid", 0),
                                    uptimeSeconds = obj.optLong("uptimeSeconds", 0),
                                    isBusy = obj.optBoolean("isBusy", false)
                                )
                            )
                        }
                    }
                    Result.success(list)
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchActiveInstances failed: ${e.message}")
                Result.failure(e)
            }
        }

    suspend fun terminateInstance(
        conversationId: String,
        httpBaseUrl: String = getBaseUrl()
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("${httpBaseUrl.trimEnd('/')}/api/instances/$conversationId/terminate")
                .post("{}".toRequestBody(jsonMediaType))
                .build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.w(TAG, "terminateInstance failed: ${e.message}")
            false
        }
    }

    suspend fun cloneRepository(
        repoUrl: String,
        name: String,
        httpBaseUrl: String = getBaseUrl(),
        onLine: (String) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("url", repoUrl).put("name", name).toString()
            val request = Request.Builder()
                .url("${httpBaseUrl.trimEnd('/')}/api/git/clone")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build().newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val err = runCatching { JSONObject(response.body?.string().orEmpty()).optString("error") }.getOrNull()
                    onLine("Error: ${err?.takeIf { it.isNotBlank() } ?: "server returned HTTP ${response.code}"}")
                    return@withContext 1
                }
                var exit = -1
                response.body?.source()?.let { source ->
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (line.startsWith("ANTIGEM_EXIT=")) exit = line.removePrefix("ANTIGEM_EXIT=").trim().toIntOrNull() ?: 1
                        if (line.startsWith("AGENTRA_EXIT=")) exit = line.removePrefix("AGENTRA_EXIT=").trim().toIntOrNull() ?: 1
                        if (line.startsWith("ANTIGEM_CLONED_PATH=") || line.startsWith("AGENTRA_CLONED_PATH=")) exit = 0
                        onLine(line)
                    }
                }
                if (exit < 0) 1 else exit
            }
        } catch (e: Exception) {
            onLine("Error: ${e.message}")
            1
        }
    }

    suspend fun forwardLoginCallback(
        callbackUrl: String,
        httpBaseUrl: String = getBaseUrl()
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().put("url", callbackUrl.trim()).toString()
            val req = Request.Builder()
                .url("${httpBaseUrl.trimEnd('/')}/api/auth/forward-callback")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            client.newCall(req).execute().use { resp ->
                val obj = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrNull()
                if (obj?.optBoolean("success", false) == true) {
                    obj.optString("message", "Sign-in forwarded")
                } else {
                    throw Exception(obj?.optString("error")?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}")
                }
            }
        }
    }

    fun monitorHubStatus(wsUrl: String = AuthPreferences.currentBridgeWsUrl): Flow<AgyHubStatus> = callbackFlow {
        val request = Request.Builder().url(wsEndpoint(wsUrl, hubCsrf = true)).build()
        val wsListener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                isBridgeConnected = true
                _connectionState.value = BridgeConnectionState.CONNECTED_READY
                recomputeSystemConnectionState()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                isBridgeConnected = true
                _streamEvents.tryEmit(text)
                runCatching {
                    val root = JSONObject(text)
                    when (root.optString("type")) {
                        "auth_login_url" -> root.optString("url").takeIf { it.isNotBlank() }?.let {
                            _loginUrlEvents.tryEmit(it)
                        }
                        "agy_account_changed" -> notifyAgyAccountChanged()
                        "hub_status" -> {
                            val st = root.optString("status", "idle")
                            val p = root.optString("port").takeIf { it.isNotBlank() }
                                ?: BuildConfig.HUB_PORT.toString()
                            val csrf = root.optString("csrf_token").takeIf { it.isNotBlank() }
                                ?: root.optString("csrfToken").takeIf { it.isNotBlank() }
                            val err = root.optString("error").takeIf { it.isNotBlank() }
                            val logsArr = root.optJSONArray("logs")
                            val logsList = buildList {
                                if (logsArr != null) {
                                    for (i in 0 until logsArr.length()) add(logsArr.optString(i))
                                }
                            }
                            val statusObj = AgyHubStatus(status = st, port = p, csrfToken = csrf, error = err, logs = logsList)
                            updateHubStatus(statusObj)
                            trySend(statusObj)
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                isBridgeConnected = false
                _connectionState.value = BridgeConnectionState.OFFLINE_ERROR
                val stopped = AgyHubStatus(status = "stopped")
                updateHubStatus(stopped)
                trySend(stopped)
                close(t)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isBridgeConnected = false
                _connectionState.value = BridgeConnectionState.OFFLINE_ERROR
                val stopped = AgyHubStatus(status = "stopped")
                updateHubStatus(stopped)
                trySend(stopped)
                close()
            }
        }

        val ws = wsClient.newWebSocket(request, wsListener)
        awaitClose {
            ws.cancel()
        }
    }.flowOn(Dispatchers.IO)

    fun connectWebSocket() {
        if (webSocket != null) return
        val wsUrl = wsEndpoint(AuthPreferences.toWsUrl(getBaseUrl()), hubCsrf = true)
        val req = Request.Builder().url(wsUrl).build()
        webSocket = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                isBridgeConnected = true
                _connectionState.value = BridgeConnectionState.CONNECTED_READY
                recomputeSystemConnectionState()
                Log.i(TAG, "Connected to Go Bridge WebSocket: $wsUrl")
            }

            override fun onMessage(ws: WebSocket, text: String) {
                isBridgeConnected = true
                _streamEvents.tryEmit(text)
                runCatching {
                    val root = JSONObject(text)
                    when (root.optString("type")) {
                        "auth_login_url" -> root.optString("url").takeIf { it.isNotBlank() }?.let {
                            _loginUrlEvents.tryEmit(it)
                        }
                        "agy_account_changed" -> notifyAgyAccountChanged()
                        "hub_status" -> {
                            val st = root.optString("status", "idle")
                            val p = root.optString("port").takeIf { it.isNotBlank() } ?: BuildConfig.HUB_PORT.toString()
                            val csrf = root.optString("csrf_token").takeIf { it.isNotBlank() }
                                ?: root.optString("csrfToken").takeIf { it.isNotBlank() }
                            val err = root.optString("error").takeIf { it.isNotBlank() }
                            updateHubStatus(AgyHubStatus(status = st, port = p, csrfToken = csrf, error = err))
                        }
                    }
                }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "WebSocket failure: ${t.message}")
                if (webSocket === ws) webSocket = null
                isBridgeConnected = false
                recomputeSystemConnectionState()
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (webSocket === ws) webSocket = null
                isBridgeConnected = false
                recomputeSystemConnectionState()
            }
        })
    }

    fun sendWebSocketMessage(msg: String) {
        webSocket?.send(msg)
    }

    fun disconnectWebSocket() {
        runCatching { webSocket?.close(1000, "App closed") }
        webSocket = null
    }
}
