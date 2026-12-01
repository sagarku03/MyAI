package com.jarvisai.assistant.agent.core

import android.util.Log
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.data.remote.JarvisHubConfig
import com.jarvisai.assistant.data.remote.core.AgyCsrfManager
import com.jarvisai.assistant.data.remote.core.LocalDirectProxySelector
import com.jarvisai.assistant.data.remote.inspector.NetworkInspectorInterceptor
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * High-performance HTTP client for the local Google Antigravity Jetski Daemon (127.0.0.1:2235)
 * and remote PC Connect hubs.
 * Automatically acquires dynamic CSRF tokens per target origin and attaches both the framed
 * security header (x-ag<token>_9qx) and standard x-codeium-csrf-token header without clobbering
 * Wire gRPC `application/grpc` content types.
 */
object AgyOkHttpClient {
    private const val TAG = "AgyOkHttpClient"
    private val CSRF_PATTERN = Pattern.compile(""""csrfToken"\s*:\s*"([^"]+)"""")

    // Map of "scheme://host:port" -> csrfToken so port 2235 and PC Connect hubs never collide
    private val csrfCache = ConcurrentHashMap<String, String>()
    private val grpcClientCache = ConcurrentHashMap<Boolean, OkHttpClient>()

    @Volatile
    private var cachedHeaderName: String = ""

    fun setActiveFramedHeader(headerName: String) {
        if (headerName.isNotBlank() && headerName.length == 20) {
            cachedHeaderName = headerName
        }
    }

    fun clearCsrfCache() {
        csrfCache.clear()
    }

    fun invalidateCsrf(targetUrl: HttpUrl) {
        csrfCache.remove(originKey(targetUrl))
    }

    private fun originKey(targetUrl: HttpUrl): String =
        "${targetUrl.scheme}://${targetUrl.host}:${targetUrl.port}"


    private val tokenFetchClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxySelector(LocalDirectProxySelector)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
    }

    val client: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 64
        }
        val connectionPool = ConnectionPool(16, 5, TimeUnit.MINUTES)

        OkHttpClient.Builder()
            .proxySelector(LocalDirectProxySelector)
            .dispatcher(dispatcher)
            .connectionPool(connectionPool)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(NetworkInspectorInterceptor("Agentra Hub (gRPC)"))
            .addInterceptor { chain ->
                val request = chain.request()
                val url = request.url
                val host = url.host
                val path = url.encodedPath

                // Intercept ALL local hub or LanguageServerService RPC calls regardless of port,
                // excluding AndroidLocalBridgeServer (/browser, /jarvis, etc.) unless calling LanguageServerService.
                val isBridgeEndpoint = AuthPreferences.isBridgeUrl(url.toString()) &&
                    !path.contains("LanguageServerService")
                val isAgyRpc = !isBridgeEndpoint && (
                    host == "127.0.0.1" ||
                        host == "localhost" ||
                        path.contains("LanguageServerService") ||
                        path.contains("StartCascade") ||
                        path.contains("SendUserCascadeMessage") ||
                        path.contains("GetCascadeTrajectory") ||
                        path.contains("GetAllCascadeTrajectories") ||
                        path.contains("RefreshMcpServers") ||
                        path.contains("GetAvailableModels") ||
                        path.contains("StreamAgentStateUpdates") ||
                        path.contains("HandleCascadeUserInteraction")
                    )

                if (isAgyRpc) {
                    val originKey = originKey(url)
                    val csrf = getOrFetchCsrfToken(url)
                    val headerName = getFramedHeaderName()
                        .ifBlank { AuthPreferences.currentFramedHeader.takeIf { it.length == 20 }.orEmpty() }

                    val existingContentType = request.header("Content-Type")
                        ?: request.body?.contentType()?.toString()
                    val isGrpcContent = existingContentType?.contains("application/grpc", ignoreCase = true) == true

                    val reqBuilder = request.newBuilder()
                        .header("User-Agent", "JarvisAI-Android-Native")

                    if (existingContentType.isNullOrBlank()) {
                        reqBuilder.header("Content-Type", "application/json")
                    }
                    if (!isGrpcContent && request.header("X-Grpc-Web") == null) {
                        reqBuilder.header("X-Grpc-Web", "1")
                    }

                    AuthPreferences.edgeHeader()?.let { (edgeName, edgeValue) ->
                        if (request.header(edgeName) == null) {
                            reqBuilder.header(edgeName, edgeValue)
                        }
                    }

                    if (csrf.isNotBlank()) {
                        if (headerName.isNotBlank()) {
                            reqBuilder.header(headerName, csrf)
                        }
                        // Also attach standard Codeium/Cascade CSRF header for backwards & forwards compatibility
                        reqBuilder.header("x-codeium-csrf-token", csrf)
                    }

                    val response = chain.proceed(reqBuilder.build())
                    val grpcStatus = response.header("grpc-status")
                    if (response.code == 401 || response.code == 403 || grpcStatus == "16") {
                        Log.w(TAG, "Hub returned auth failure (http=${response.code}, grpc=$grpcStatus) on $originKey. Refreshing CSRF cache.")
                        csrfCache.remove(originKey)
                        AgyCsrfManager.instance.notifyCsrfExpired(originKey, path, csrf.ifBlank { null })
                    }
                    response
                } else {
                    chain.proceed(request)
                }
            }
            .build()
    }

    /**
     * OkHttp client tailored for Square Wire [com.squareup.wire.GrpcClient] against the Antigravity hub:
     * preserves `application/grpc` content types, uses cleartext HTTP/2 (h2c prior knowledge) for `http://`
     * hubs or HTTP/2 + HTTP/1.1 for `https://`, and sets `readTimeout(0)` for persistent streams.
     */
    fun grpcClientForUrl(hubUrl: String): OkHttpClient {
        val isTls = hubUrl.trim().startsWith("https://", ignoreCase = true)
        return grpcClientCache.getOrPut(isTls) {
            client.newBuilder()
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .protocols(
                    if (isTls) listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)
                    else listOf(Protocol.H2_PRIOR_KNOWLEDGE)
                )
                .build()
        }
    }

    /**
     * Resolves the 12-char framed security header: x-ag<token>_9qx
     */
    fun getFramedHeaderName(): String {
        if (cachedHeaderName.isNotBlank()) return cachedHeaderName

        val appPkg = com.example.BuildConfig.APPLICATION_ID
        val tokenFiles = listOf(
            File("/data/user/0/$appPkg/files/home/.agentra_bridge/security_token.txt"),
            File("/data/data/$appPkg/files/home/.agentra_bridge/security_token.txt"),
            File("/data/user/0/$appPkg/files/home/.jarvis_bridge/security_token.txt"),
            File("/data/data/$appPkg/files/home/.jarvis_bridge/security_token.txt")
        )

        for (f in tokenFiles) {
            try {
                if (f.exists() && f.canRead()) {
                    val raw = f.readText().trim()
                    if (raw.isNotBlank()) {
                        val clean = raw.take(12).padEnd(12, '0')
                        cachedHeaderName = "x-ag${clean}_9qx"
                        return cachedHeaderName
                    }
                }
            } catch (_: Exception) {}
        }

        // Return empty when token file hasn't been initialized yet; avoid caching a static default.
        return ""
    }

    /**
     * Dynamically extracts the active CSRF token from the exact target hub URL (e.g., http://127.0.0.1:2235/)
     */
    fun getOrFetchCsrfToken(targetUrl: HttpUrl): String {
        val originUrl = originKey(targetUrl)
        val existing = csrfCache[originUrl]
        if (!existing.isNullOrBlank()) return existing

        val activeHubOrigin = (AuthPreferences.currentHubUrl.ifBlank { AuthPreferences.DEFAULT_HUB_URL }.trimEnd('/') + "/")
            .toHttpUrlOrNull()
            ?.let { originKey(it) }
        val bridgeSeededToken = AgyCsrfManager.instance.token
        if (bridgeSeededToken.isNotBlank() && originUrl == activeHubOrigin) {
            csrfCache[originUrl] = bridgeSeededToken
            return bridgeSeededToken
        }

        try {
            val reqBuilder = Request.Builder().url("$originUrl/").get()
            AuthPreferences.edgeHeader()?.let { (edgeName, edgeValue) ->
                reqBuilder.header(edgeName, edgeValue)
            }
            tokenFetchClient.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val matcher = CSRF_PATTERN.matcher(body)
                if (matcher.find()) {
                    val token = matcher.group(1).orEmpty()
                    if (token.isNotBlank()) {
                        csrfCache[originUrl] = token
                        AgyCsrfManager.instance.setCachedToken(originUrl, token)
                        Log.i(TAG, "Acquired Hub CSRF token from $originUrl: ${token.take(8)}...")
                        return token
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to fetch CSRF token from $originUrl/: ${e.message}")
        }
        return ""
    }

    /**
     * Convenience overload that fetches the CSRF token for the default configured Hub base URL.
     */
    fun getOrFetchCsrfToken(): String {
        val defaultUrl = "${JarvisHubConfig.getHubBaseUrl()}/".toHttpUrlOrNull() ?: return ""
        return getOrFetchCsrfToken(defaultUrl)
    }
}
