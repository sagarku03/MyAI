package com.jarvisai.assistant.mcp.server

import android.content.Context
import android.util.Log
import com.jarvisai.assistant.browser.BrowserSessionManager
import com.jarvisai.assistant.browser.PluginRepositories
import com.jarvisai.assistant.extension.BrowserExtensionManager
import com.jarvisai.assistant.mcp.bridges.AndroidDeviceMcpBridge
import com.jarvisai.assistant.mcp.bridges.BrowserMcpBridge
import com.jarvisai.assistant.mcp.bridges.FlowMcpBridge
import com.jarvisai.assistant.mcp.bridges.JarvisMemoryMcpBridge
import com.jarvisai.assistant.mcp.bridges.McpEcosystemBridge
import com.jarvisai.assistant.mcp.bridges.NotesMcpBridge
import com.jarvisai.assistant.mcp.bridges.TerminalMcpBridge
import com.jarvisai.assistant.mcp.bridges.ThemeMcpBridge
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class AndroidLocalBridgeServer private constructor() {

    companion object {
        private const val TAG = "LocalBridgeServer"
        const val DEVELOPER_MCP_NAME = "custom_plugin_developer_mcp"
        const val LEGACY_DEVELOPER_MCP_NAME = "webview_extension_developer_mcp"
        const val ANDROID_AUTOMATION_MCP_NAME = "android_automation_mcp"
        const val NOTES_MCP_NAME = "notes_mcp"
        const val JARVIS_MCP_NAME = "jarvis_mcp"
        const val THEME_MCP_NAME = "theme_mcp"
        const val LANGUAGE_MCP_NAME = "language_mcp"
        const val MINI_APP_DEVELOPER_MCP_NAME = "mini_app_developer_mcp"
        const val NETWORK_MCP_NAME = "network_mcp"

        fun isDeveloperMcpName(name: String) =
            name == DEVELOPER_MCP_NAME || name == LEGACY_DEVELOPER_MCP_NAME || name == "extension_developer"

        fun canonicalBuiltInMcpKey(name: String): String = when (name.trim().lowercase()) {
            DEVELOPER_MCP_NAME, LEGACY_DEVELOPER_MCP_NAME, "extension_developer" -> DEVELOPER_MCP_NAME
            MINI_APP_DEVELOPER_MCP_NAME, "mini_app_developer" -> MINI_APP_DEVELOPER_MCP_NAME
            ANDROID_AUTOMATION_MCP_NAME, "android_mcp" -> ANDROID_AUTOMATION_MCP_NAME
            "browser_mcp", "browser-cdp", "agentra-browser-mcp", "jarvis-browser-mcp" -> "browser_mcp"
            "agentra-android-mcp", "jarvis-android-mcp" -> "agentra-android-mcp"
            else -> name.trim().lowercase()
        }

        fun isSameBuiltInMcp(a: String, b: String): Boolean {
            if (a.isBlank() || b.isBlank()) return false
            return canonicalBuiltInMcpKey(a) == canonicalBuiltInMcpKey(b)
        }

        val DEFAULT_PORT: Int get() = com.jarvisai.assistant.data.remote.JarvisHubConfig.ISOLATED_MCP_PORT
        val instance: AndroidLocalBridgeServer by lazy { AndroidLocalBridgeServer() }
    }

    private data class SseSession(
        val sessionId: String,
        val path: String,
        val output: OutputStream
    )

    private var serverSocket: ServerSocket? = null
    private var secondaryServerSocket: ServerSocket? = null
    @Volatile
    private var isRunning = false
    @Volatile
    private var appContext: Context? = null
    @Volatile
    var boundPort: Int = com.jarvisai.assistant.data.remote.JarvisHubConfig.ISOLATED_MCP_PORT
        private set
    private val threadPool = Executors.newCachedThreadPool()
    private val serverScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val sseSessions = ConcurrentHashMap<String, SseSession>()

    internal fun attachContextForTest(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        AndroidDeviceMcpBridge.init(ctx)
        NotesMcpBridge.init(ctx)
        ThemeMcpBridge.init(ctx)
        McpEcosystemBridge.init(ctx)
    }

    suspend fun callMcpInProcess(context: Context, serverName: String, request: JSONObject): JSONObject? {
        val path = when {
            serverName in setOf("browser_mcp", "browser-cdp", "agentra-browser-mcp", "jarvis-browser-mcp") -> "/browser"
            serverName == "terminal_mcp" -> "/terminal"
            serverName in setOf(ANDROID_AUTOMATION_MCP_NAME, "android_mcp", "agentra-android-mcp", "jarvis-android-mcp") -> "/android"
            serverName == NOTES_MCP_NAME -> "/notes"
            serverName == JARVIS_MCP_NAME -> "/jarvis"
            serverName == THEME_MCP_NAME -> "/theme"
            serverName == LANGUAGE_MCP_NAME -> "/language"
            serverName == NETWORK_MCP_NAME -> "/network"
            serverName == "filesystem" -> "/filesystem"
            serverName == "google_flow_mcp" -> "/flow"
            isDeveloperMcpName(serverName) -> "/extension_developer"
            serverName == MINI_APP_DEVELOPER_MCP_NAME || serverName == "mini_app_developer" -> "/mini_app_developer"
            serverName.startsWith("extension_") -> "/extension/${serverName.removePrefix("extension_")}"
            serverName.startsWith("ext_") -> "/extension/${serverName.removePrefix("ext_")}"
            else -> return null
        }
        if (appContext == null) attachContextForTest(context)
        val raw = processRpcJson(path, request.toString()) ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    fun start(context: Context, port: Int = com.jarvisai.assistant.data.remote.JarvisHubConfig.ISOLATED_MCP_PORT) {
        val ctx = context.applicationContext
        appContext = ctx
        com.jarvisai.assistant.data.remote.LocalServerAuth.key(ctx)
        AndroidDeviceMcpBridge.init(ctx)
        JarvisMemoryMcpBridge.init(ctx)
        com.jarvisai.assistant.adb.DeviceAccess.init(ctx)
        NotesMcpBridge.init(ctx)
        ThemeMcpBridge.init(ctx)
        McpEcosystemBridge.init(ctx)
        BrowserSessionManager.instance.init(ctx)
        BrowserExtensionManager.init(ctx)
        runCatching {
            com.jarvisai.assistant.terminal.LocalEnvironmentManager.ensureMcpStdioBridgeScript(ctx)
            com.jarvisai.assistant.terminal.LocalEnvironmentManager.ensureJarvisMcpCliScript(ctx)
            com.jarvisai.assistant.adb.DeviceAccess.ensureTerminalCommands(ctx)
        }
        if (isRunning && serverSocket != null && !serverSocket!!.isClosed) return
        isRunning = true

        val browserPort = com.jarvisai.assistant.data.remote.JarvisHubConfig.ISOLATED_BROWSER_MCP_PORT

        serverScope.launch {
            val bindAddr = runCatching { InetAddress.getByName("127.0.0.1") }.getOrNull()
            try {
                serverSocket = ServerSocket(port, 50, bindAddr).also {
                    boundPort = it.localPort
                    runCatching { com.jarvisai.assistant.adb.DeviceAccess.ensureTerminalCommands(ctx) }
                }
                Log.i(TAG, "Isolated Jarvis MCP Server running at http://127.0.0.1:$port")

                while (isRunning && serverSocket != null && !serverSocket!!.isClosed) {
                    val client = serverSocket!!.accept()
                    threadPool.execute {
                        try {
                            handleClient(client, port)
                        } catch (e: IOException) {
                            Log.d(TAG, "Client disconnected on port $port: ${e.message}")
                        } catch (t: Throwable) {
                            Log.w(TAG, "Unhandled client error on port $port: ${t.message}")
                        } finally {
                            runCatching { client.close() }
                        }
                    }
                }
            } catch (e: Exception) {
                if (isRunning) Log.e(TAG, "Server socket error on $port", e)
            }
        }

        if (port != browserPort) {
            serverScope.launch {
                val bindAddr = runCatching { InetAddress.getByName("127.0.0.1") }.getOrNull()
                try {
                    secondaryServerSocket = ServerSocket(browserPort, 50, bindAddr)
                    Log.i(TAG, "Isolated Jarvis Browser MCP Server running at http://127.0.0.1:$browserPort")

                    while (isRunning && secondaryServerSocket != null && !secondaryServerSocket!!.isClosed) {
                        val client = secondaryServerSocket!!.accept()
                        threadPool.execute {
                            try {
                                handleClient(client, browserPort)
                            } catch (e: IOException) {
                                Log.d(TAG, "Client disconnected on port $browserPort: ${e.message}")
                            } catch (t: Throwable) {
                                Log.w(TAG, "Unhandled client error on port $browserPort: ${t.message}")
                            } finally {
                                runCatching { client.close() }
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (isRunning) Log.w(TAG, "Secondary MCP socket on $browserPort unavailable: ${e.message}")
                }
            }
        }
    }

    fun isActive(): Boolean = isRunning

    fun stop() {
        isRunning = false
        sseSessions.clear()
        try { serverSocket?.close() } catch (_: Exception) {}
        try { secondaryServerSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        secondaryServerSocket = null
        Log.i(TAG, "Embedded MCP Server stopped")
    }

    private fun sanitizeCorsOrigin(origin: String?): String? {
        val o = origin?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (
            o.startsWith("http://127.0.0.1") ||
            o.startsWith("http://localhost") ||
            o.startsWith("https://127.0.0.1") ||
            o.startsWith("https://localhost") ||
            (o.startsWith("https://") && (o.endsWith(".jarvis.invalid") || o.endsWith(".agentra.invalid")))
        ) o else null
    }

    private fun buildCorsHeaders(origin: String?): String {
        val safeOrigin = sanitizeCorsOrigin(origin) ?: return ""
        return "Access-Control-Allow-Origin: $safeOrigin\r\nVary: Origin\r\n"
    }

    private fun handleClient(socket: Socket, localPort: Int) {
        try {
            socket.use { s ->
                s.soTimeout = 120_000
                val input = BufferedInputStream(s.getInputStream(), 64 * 1024)
                val output = s.getOutputStream()

                val request = readHttpRequest(input) ?: return
            val reqOrigin = request.headers["origin"]
            if (reqOrigin != null && sanitizeCorsOrigin(reqOrigin) == null) {
                val forbidden = "{\"error\":\"Forbidden origin\"}"
                val bytes = forbidden.toByteArray(Charsets.UTF_8)
                val hdr = "HTTP/1.1 403 Forbidden\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                output.write(hdr.toByteArray(Charsets.UTF_8))
                output.write(bytes)
                output.flush()
                return
            }
            val corsHeaderBlock = buildCorsHeaders(reqOrigin)

            if (request.method.equals("OPTIONS", ignoreCase = true)) {
                val preflight = "HTTP/1.1 204 No Content\r\n" +
                    corsHeaderBlock +
                    "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
                    "Access-Control-Allow-Headers: Content-Type, Accept, X-Device-Id, Authorization, Mcp-Session-Id\r\n" +
                    "Connection: close\r\n\r\n"
                output.write(preflight.toByteArray(Charsets.UTF_8))
                output.flush()
                return
            }

            if (request.path == "/api/agy/cli" && request.method.equals("GET", ignoreCase = true)) {
                val ctx = appContext
                val jsonStr = if (ctx != null) {
                    runBlocking {
                        com.jarvisai.assistant.terminal.AgyCliManager.getCliStatusSnapshotJson(ctx).toString()
                    }
                } else {
                    JSONObject().put("success", false).put("error", "Context not attached").toString()
                }
                val bytes = jsonStr.toByteArray(Charsets.UTF_8)
                val header = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    corsHeaderBlock +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                output.write(header.toByteArray(Charsets.UTF_8))
                output.write(bytes)
                output.flush()
                return
            }

            if ((request.path == "/api/agy/cli/install" || request.path == "/api/agy/cli/update") &&
                request.method.equals("POST", ignoreCase = true)
            ) {
                val ctx = appContext
                val jsonStr = if (ctx != null) {
                    if (request.path.endsWith("/install")) {
                        com.jarvisai.assistant.terminal.AgyCliManager.installAgy(ctx)
                    } else {
                        com.jarvisai.assistant.terminal.AgyCliManager.updateAgy(ctx)
                    }
                    runBlocking {
                        com.jarvisai.assistant.terminal.AgyCliManager.getCliStatusSnapshotJson(ctx).toString()
                    }
                } else {
                    JSONObject().put("success", false).put("error", "Context not attached").toString()
                }
                val bytes = jsonStr.toByteArray(Charsets.UTF_8)
                val header = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    corsHeaderBlock +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                output.write(header.toByteArray(Charsets.UTF_8))
                output.write(bytes)
                output.flush()
                return
            }

            if ((request.path == "/api/device/exec" && request.method.equals("POST", ignoreCase = true)) ||
                (request.path == "/api/device/exit" && request.method.equals("GET", ignoreCase = true))
            ) {
                val ctx = appContext
                if (ctx == null || !com.jarvisai.assistant.data.remote.LocalServerAuth.matches(ctx, request.headers["x-device-id"])) {
                    val err = "{\"error\":\"Unauthorized: invalid X-Device-Id\"}".toByteArray(Charsets.UTF_8)
                    val hdr = "HTTP/1.1 401 Unauthorized\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        corsHeaderBlock +
                        "Content-Length: ${err.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    output.write(hdr.toByteArray(Charsets.UTF_8))
                    output.write(err)
                    output.flush()
                    return
                }
                if (request.path == "/api/device/exec") {
                    runBlocking {
                        com.jarvisai.assistant.adb.DeviceAccess.serveExec(request.headers, request.bodyBytes, input, output)
                    }
                } else {
                    com.jarvisai.assistant.adb.DeviceAccess.serveExit(request.query, output)
                }
                return
            }

            if (request.path == "/network" && !request.method.equals("GET", ignoreCase = true)) {
                val ctx = appContext
                if (ctx != null) {
                    val (code, contentType, text) = runBlocking {
                        com.jarvisai.assistant.data.netcap.NetcapManager.proxyMcp(ctx, request.method, request.body)
                    }
                    val respBytes = text.toByteArray(Charsets.UTF_8)
                    val statusLine = when (code) {
                        202 -> "202 Accepted"
                        405 -> "405 Method Not Allowed"
                        in 200..299 -> "$code OK"
                        else -> "$code Error"
                    }
                    val hdr = "HTTP/1.1 $statusLine\r\n" +
                        "Content-Type: $contentType; charset=utf-8\r\n" +
                        corsHeaderBlock +
                        "Content-Length: ${respBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    output.write(hdr.toByteArray(Charsets.UTF_8))
                    if (respBytes.isNotEmpty()) output.write(respBytes)
                    output.flush()
                    return
                }
            }

            if (request.method.equals("GET", ignoreCase = true)) {
                val acceptHeader = request.headers["accept"].orEmpty()
                val userAgent = request.headers["user-agent"].orEmpty()
                val wantsSse = acceptHeader.contains("text/event-stream", ignoreCase = true) ||
                    request.query.contains("sse", ignoreCase = true) ||
                    request.path.endsWith("/sse") ||
                    (userAgent.contains("Go-http-client", ignoreCase = true) && !request.query.contains("info"))

                if (wantsSse) {
                    handleSseStream(s, output, request.path, localPort, reqOrigin)
                    return
                }

                val pathTools = listToolsForPath(request.path)
                val toolNames = JSONArray()
                for (i in 0 until pathTools.length()) {
                    pathTools.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }?.let { toolNames.put(it) }
                }
                val infoJson = JSONObject()
                    .put("status", "ok")
                    .put("server", "AgentraEmbeddedMcp")
                    .put("connected", true)
                    .put("path", request.path)
                    .put("endpoints", JSONArray(listOf("/mcp", "/browser", "/mcp/browser", "/filesystem", "/terminal", "/android", "/jarvis", "/flow", "/notes", "/theme", "/language", "/network", "/skills", "/plugins", "/extension_developer", "/mini_app_developer", "/api/agy/cli")))
                    .put("toolCount", toolNames.length())
                    .put("tools", toolNames)
                    .toString()
                val bytes = infoJson.toByteArray(Charsets.UTF_8)
                val header = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    corsHeaderBlock +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                output.write(header.toByteArray(Charsets.UTF_8))
                output.write(bytes)
                output.flush()
                return
            }

            val responseBody = processRpcJson(request.path, request.body)

            // Also forward response to any active SSE subscriber for this sessionId or path
            if (responseBody != null) {
                val targetSessionId = request.query
                    .split("&")
                    .firstOrNull { it.startsWith("sessionId=") }
                    ?.substringAfter("sessionId=")
                    .orEmpty()
                pushToSseSubscribers(targetSessionId, request.path, responseBody)
            }

            if (responseBody == null) {
                val accepted = "HTTP/1.1 202 Accepted\r\n" +
                    corsHeaderBlock +
                    "Content-Length: 0\r\n" +
                    "Connection: close\r\n\r\n"
                output.write(accepted.toByteArray(Charsets.UTF_8))
                output.flush()
                return
            }

            val responseBytes = responseBody.toByteArray(Charsets.UTF_8)
            val header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                corsHeaderBlock +
                "Content-Length: ${responseBytes.size}\r\n" +
                "Connection: close\r\n\r\n"

            output.write(header.toByteArray(Charsets.UTF_8))
            output.write(responseBytes)
            output.flush()
            }
        } catch (e: java.net.SocketException) {
            // Normal when an HTTP/MCP client cancels or times out before the response finishes writing
            Log.d(TAG, "Client socket closed on port $localPort: ${e.message}")
        } catch (e: IOException) {
            Log.d(TAG, "Client I/O ended on port $localPort: ${e.message}")
        } catch (t: Throwable) {
            Log.w(TAG, "Client handler error on port $localPort: ${t.message}")
        }
    }

    private fun handleSseStream(socket: Socket, output: OutputStream, rawPath: String, localPort: Int, origin: String? = null) {
        val sessionId = UUID.randomUUID().toString()
        val basePath = if (rawPath.endsWith("/sse")) {
            rawPath.removeSuffix("/sse").ifBlank { "/mcp" }
        } else {
            rawPath.ifBlank { "/mcp" }
        }
        val endpointUri = "http://127.0.0.1:$localPort$basePath?sessionId=$sessionId"
        try {
            socket.soTimeout = 0
            val sseHeaders = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: text/event-stream\r\n" +
                "Cache-Control: no-cache\r\n" +
                "Connection: keep-alive\r\n" +
                buildCorsHeaders(origin) + "\r\n"
            synchronized(output) {
                output.write(sseHeaders.toByteArray(Charsets.UTF_8))
                val initialEvent = "event: endpoint\ndata: $endpointUri\n\n"
                output.write(initialEvent.toByteArray(Charsets.UTF_8))
                output.flush()
            }
            sseSessions[sessionId] = SseSession(sessionId, basePath, output)
            while (isRunning && !socket.isClosed) {
                Thread.sleep(15000)
                synchronized(output) {
                    output.write(": keepalive\n\n".toByteArray(Charsets.UTF_8))
                    output.flush()
                }
            }
        } catch (_: Exception) {
        } finally {
            sseSessions.remove(sessionId)
        }
    }

    private fun pushToSseSubscribers(sessionId: String, path: String, jsonMessage: String) {
        val eventPayload = "event: message\ndata: $jsonMessage\n\n".toByteArray(Charsets.UTF_8)
        if (sessionId.isNotBlank()) {
            val sub = sseSessions[sessionId]
            if (sub != null) {
                runCatching {
                    synchronized(sub.output) {
                        sub.output.write(eventPayload)
                        sub.output.flush()
                    }
                }.onFailure { sseSessions.remove(sessionId) }
                return
            }
        }
        sseSessions.values.filter { it.path == path }.forEach { sub ->
            runCatching {
                synchronized(sub.output) {
                    sub.output.write(eventPayload)
                    sub.output.flush()
                }
            }.onFailure { sseSessions.remove(sub.sessionId) }
        }
    }

    private data class ParsedRequest(
        val method: String,
        val path: String,
        val query: String,
        val headers: Map<String, String>,
        val body: String,
        val bodyBytes: ByteArray = ByteArray(0)
    )

    private fun readHttpRequest(buffered: BufferedInputStream): ParsedRequest? {
        val headerStream = ByteArrayOutputStream()
        var b: Int
        var prev = 0
        while (buffered.read().also { b = it } != -1) {
            headerStream.write(b)
            if (headerStream.size() > 64 * 1024) return null
            if (prev == '\n'.code && b == '\n'.code) break
            if (prev == '\n'.code && b == '\r'.code) {
                val next = buffered.read()
                if (next != -1) headerStream.write(next)
                break
            }
            if (b != '\r'.code) prev = b
        }

        val headerText = headerStream.toString(Charsets.UTF_8.name())
        val lines = headerText.split("\r\n", "\n")
        val reqLine = lines.firstOrNull()?.split(" ") ?: return null
        if (reqLine.size < 2) return null

        val method = reqLine[0]
        val fullUri = reqLine[1]
        val path = fullUri.substringBefore('?')
        val query = fullUri.substringAfter('?', "")

        var contentLength = 0
        val headersMap = linkedMapOf<String, String>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon > 0) {
                val k = line.substring(0, colon).trim().lowercase()
                val v = line.substring(colon + 1).trim()
                headersMap[k] = v
                if (k == "content-length") {
                    contentLength = v.toIntOrNull() ?: 0
                }
            }
        }

        val bodyBytes = if (headersMap["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
            readChunkedBody(buffered)
        } else {
            readExactBytes(buffered, contentLength.coerceAtLeast(0).coerceAtMost(4_000_000))
        }

        return ParsedRequest(method, path, query, headersMap, String(bodyBytes, Charsets.UTF_8), bodyBytes)
    }

    private fun readExactBytes(input: InputStream, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val buffer = ByteArray(length)
        var totalRead = 0
        while (totalRead < length) {
            val r = input.read(buffer, totalRead, length - totalRead)
            if (r == -1) break
            totalRead += r
        }
        return if (totalRead == length) buffer else buffer.copyOf(totalRead)
    }

    private fun readAsciiLine(input: InputStream): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1 || b == '\n'.code) break
            if (b != '\r'.code) line.write(b)
            if (line.size() > 16 * 1024) break
        }
        return line.toString(Charsets.US_ASCII.name())
    }

    private fun readChunkedBody(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val maxBytes = 4_000_000
        while (true) {
            val sizeLine = readAsciiLine(input).substringBefore(';').trim()
            val chunkSize = sizeLine.toIntOrNull(16) ?: break
            if (chunkSize <= 0) {
                while (readAsciiLine(input).isNotEmpty()) {
                    // consume optional trailer headers
                }
                break
            }
            if (out.size() + chunkSize > maxBytes) break
            out.write(readExactBytes(input, chunkSize))
            readAsciiLine(input) // consume trailing CRLF after chunk
        }
        return out.toByteArray()
    }

    internal fun processRpcJson(path: String, body: String): String? {
        if (path.substringBefore('?').equals("/network", ignoreCase = true)) {
            val ctx = appContext ?: return createJsonRpcError(JSONObject.NULL, -32000, "Context unavailable")
            return runBlocking {
                com.jarvisai.assistant.data.netcap.NetcapManager.proxyMcp(ctx, "POST", body).third
            }
        }
        val trimmed = body.trim()
        if (trimmed.isEmpty()) {
            return createJsonRpcError(JSONObject.NULL, -32700, "Parse error: Empty body")
        }
        // Support JSON-RPC 2.0 batch arrays (MCP Streamable HTTP spec)
        if (trimmed.startsWith("[")) {
            val batch = runCatching { JSONArray(trimmed) }.getOrNull()
                ?: return createJsonRpcError(JSONObject.NULL, -32700, "Parse error: Malformed JSON array")
            val responses = JSONArray()
            for (i in 0 until batch.length()) {
                val item = batch.optJSONObject(i) ?: continue
                val singleResp = processSingleRpcObject(path, item)
                if (singleResp != null) {
                    runCatching { JSONObject(singleResp) }.getOrNull()?.let { responses.put(it) }
                }
            }
            return if (responses.length() == 0) null else responses.toString()
        }
        val json = try {
            JSONObject(trimmed)
        } catch (_: Exception) {
            return createJsonRpcError(JSONObject.NULL, -32700, "Parse error: Malformed JSON")
        }
        return processSingleRpcObject(path, json)
    }

    private fun processSingleRpcObject(path: String, json: JSONObject): String? {
        val hasId = json.has("id") && !json.isNull("id")
        val id = if (hasId) json.opt("id") ?: JSONObject.NULL else JSONObject.NULL
        val method = json.optString("method")
        if (method.isBlank()) {
            return createJsonRpcError(id, -32600, "Invalid Request: Missing method")
        }
        // Handle notifications per MCP JSON-RPC spec
        if (!hasId || method.startsWith("notifications/")) {
            return null
        }
        val params = json.optJSONObject("params") ?: JSONObject()

        return runBlocking {
            try {
                when (method) {
                    "initialize" -> {
                        val lowerPath = path.lowercase()
                        val isBrowserEndpoint = lowerPath.contains("browser")
                        val isExtDevEndpoint = lowerPath.contains("extension_developer")
                        val serverName = when {
                            isBrowserEndpoint -> "browser_mcp"
                            isExtDevEndpoint -> DEVELOPER_MCP_NAME
                            lowerPath.contains("filesystem") -> "filesystem"
                            lowerPath.contains("terminal") -> "terminal_mcp"
                            lowerPath.contains("android") -> ANDROID_AUTOMATION_MCP_NAME
                            lowerPath.contains("notes") -> NOTES_MCP_NAME
                            lowerPath.contains("jarvis") -> JARVIS_MCP_NAME
                            lowerPath.contains("theme") -> THEME_MCP_NAME
                            lowerPath.contains("language") -> LANGUAGE_MCP_NAME
                            lowerPath.contains("network") -> NETWORK_MCP_NAME
                            lowerPath.contains("mini_app_developer") -> MINI_APP_DEVELOPER_MCP_NAME
                            lowerPath.contains("flow") -> "google_flow_mcp"
                            lowerPath.contains("/extension/") -> BrowserExtensionManager.mcpServerName(decodeExtensionId(path))
                            else -> "AgentraEmbeddedMcp"
                        }
                        val res = JSONObject().apply {
                            put("protocolVersion", "2024-11-05")
                            if (isBrowserEndpoint) {
                                val reaNote = appContext?.let { com.jarvisai.assistant.data.rea.ReaManager.browserMcpNote(it) } ?: ""
                                put("instructions", com.jarvisai.assistant.browser.mcp.BrowserMcp.INSTRUCTIONS + reaNote)
                            } else if (lowerPath.contains("language")) {
                                put("instructions", com.jarvisai.assistant.i18n.LanguageMcp.INSTRUCTIONS)
                            } else if (lowerPath.contains("mini_app_developer")) {
                                put("instructions", com.jarvisai.assistant.ui.miniapps.MiniAppDevMcp.INSTRUCTIONS)
                            } else if (isExtDevEndpoint) {
                                put(
                                    "instructions",
                                    "Start with webview_extension_docs. Read developer-mcp.md and the required API references, create a draft, write files, install or update, discover tools with webview_extension_test, and inspect logs to fix failures. No app source or manual ZIP handling is needed."
                                )
                            } else if (lowerPath == "/mcp" || lowerPath == "/") {
                                put(
                                    "instructions",
                                    "Agentra built-in Android & Browser MCP bridge. For all web browsing tasks (like YouTube or web search), use browser_mcp tools interactively like a human (browser_lock, browser_open_url, browser_find, browser_read_page, browser_computer, browser_batch, browser_lock locked=false) rather than scraping URLs via bash."
                                )
                            }
                            put("capabilities", JSONObject().apply {
                                put("tools", JSONObject().put("listChanged", true))
                                put("prompts", JSONObject())
                                put("resources", JSONObject())
                            })
                            put("serverInfo", JSONObject().apply {
                                put("name", serverName)
                                put("version", "4.2.0")
                            })
                        }
                        createJsonRpcSuccess(id, res)
                    }
                    "ping" -> createJsonRpcSuccess(id, JSONObject())
                    "prompts/list" -> createJsonRpcSuccess(id, JSONObject().put("prompts", JSONArray()))
                    "resources/list" -> createJsonRpcSuccess(id, JSONObject().put("resources", JSONArray()))
                    "resources/templates/list" -> createJsonRpcSuccess(id, JSONObject().put("resourceTemplates", JSONArray()))
                    "tools/list" -> {
                        val tools = listToolsForPath(path)
                        createJsonRpcSuccess(id, JSONObject().apply { put("tools", tools) })
                    }
                    "tools/call" -> {
                        val toolName = params.optString("name")
                        if (toolName.isBlank()) {
                            return@runBlocking createJsonRpcError(id, -32602, "Invalid params: Missing tool name")
                        }
                        val args = params.optJSONObject("arguments") ?: JSONObject()
                        val result = dispatchToolCall(path, toolName, args)
                            ?: return@runBlocking createJsonRpcError(id, -32601, "Method not found: Unknown tool $toolName")

                        if (result.has("content") && result.optJSONArray("content") != null) {
                            return@runBlocking createJsonRpcSuccess(id, result)
                        }

                        val contentArray = JSONArray()
                        val imageB64 = result.optString("image_base64", "").trim()
                        val imagesArr = result.optJSONArray("images")
                        if ((imageB64.isNotBlank() || (imagesArr != null && imagesArr.length() > 0)) && !result.has("error")) {
                            val metaCopy = JSONObject(result.toString()).apply {
                                remove("image_base64")
                                remove("images")
                                put("image_attached", true)
                            }
                            contentArray.put(JSONObject().apply {
                                put("type", "text")
                                put("text", metaCopy.toString(2))
                            })
                            if (imageB64.isNotBlank()) {
                                contentArray.put(JSONObject().apply {
                                    put("type", "image")
                                    put("data", imageB64)
                                    put("mimeType", "image/jpeg")
                                })
                            }
                            if (imagesArr != null) {
                                for (idx in 0 until imagesArr.length()) {
                                    val b64 = imagesArr.optString(idx, "").trim()
                                    if (b64.isNotBlank()) {
                                        contentArray.put(JSONObject().apply {
                                            put("type", "image")
                                            put("data", b64)
                                            put("mimeType", "image/jpeg")
                                        })
                                    }
                                }
                            }
                        } else {
                            contentArray.put(JSONObject().apply {
                                put("type", "text")
                                put("text", result.toString(2))
                            })
                        }

                        createJsonRpcSuccess(id, JSONObject().apply {
                            put("content", contentArray)
                            put("isError", result.has("error"))
                        })
                    }
                    else -> createJsonRpcError(id, -32601, "Method not found: $method")
                }
            } catch (e: org.json.JSONException) {
                createJsonRpcError(id, -32602, "Invalid params: ${e.message}")
            } catch (e: Exception) {
                createJsonRpcError(id, -32603, "Internal error: ${e.message}")
            }
        }
    }

    private fun listNetworkMcpTools(): JSONArray {
        val ctx = appContext ?: return JSONArray()
        return runBlocking {
            runCatching {
                val (_, _, text) = com.jarvisai.assistant.data.netcap.NetcapManager.proxyMcp(
                    ctx,
                    "POST",
                    """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}"""
                )
                JSONObject(text).optJSONObject("result")?.optJSONArray("tools") ?: JSONArray()
            }.getOrDefault(JSONArray())
        }
    }

    private fun listToolsForPath(path: String): JSONArray {
        val clean = path.lowercase()
        fun appendUnique(dest: JSONArray, seen: MutableSet<String>, src: JSONArray) {
            for (i in 0 until src.length()) {
                val obj = src.optJSONObject(i) ?: continue
                val n = obj.optString("name")
                if (n.isNotBlank() && seen.add(n)) {
                    dest.put(obj)
                }
            }
        }
        return when {
            clean.contains("filesystem") -> McpEcosystemBridge.listFilesystemTools()
            clean.contains("/custom/") -> {
                val srvName = path.substringAfter("/custom/").trim('/')
                McpEcosystemBridge.listCustomServerTools(srvName)
            }
            clean.contains("browser") -> {
                val combined = JSONArray()
                val seen = mutableSetOf<String>()
                appendUnique(combined, seen, BrowserMcpBridge.listTools())
                appendUnique(combined, seen, listAllEnabledExtensionsTools())
                combined
            }
            clean.contains("terminal") -> TerminalMcpBridge.listTools()
            clean.contains("android") -> AndroidDeviceMcpBridge.listTools()
            clean.contains("jarvis") -> JarvisMemoryMcpBridge.listTools()
            clean.contains("flow") -> FlowMcpBridge.listTools()
            clean.contains("notes") -> NotesMcpBridge.listTools()
            clean.contains("theme") -> ThemeMcpBridge.listTools()
            clean.contains("language") -> com.jarvisai.assistant.i18n.LanguageMcp.tools()
            clean.contains("network") -> listNetworkMcpTools()
            clean.contains("skills") || clean.contains("plugins") -> McpEcosystemBridge.listAuthoringAndManagementTools()
            clean.contains("extension_developer") -> {
                val combined = JSONArray()
                val seen = mutableSetOf<String>()
                appContext?.let { ctx ->
                    appendUnique(combined, seen, com.jarvisai.assistant.browser.WebViewExtensionDeveloper.tools(ctx))
                }
                appendUnique(combined, seen, listExtensionDeveloperTools())
                appendUnique(combined, seen, McpEcosystemBridge.listAuthoringAndManagementTools())
                combined
            }
            clean.contains("mini_app_developer") -> {
                val combined = JSONArray()
                val seen = mutableSetOf<String>()
                appendUnique(combined, seen, com.jarvisai.assistant.ui.miniapps.MiniAppDevMcp.tools())
                appendUnique(combined, seen, listMiniAppDeveloperTools())
                combined
            }
            clean.contains("/extension/") -> listExtensionSpecificTools(decodeExtensionId(path))
            else -> {
                val combined = JSONArray()
                val seen = mutableSetOf<String>()
                appendUnique(combined, seen, BrowserMcpBridge.listTools())
                appendUnique(combined, seen, TerminalMcpBridge.listTools())
                appendUnique(combined, seen, AndroidDeviceMcpBridge.listTools())
                appendUnique(combined, seen, JarvisMemoryMcpBridge.listTools())
                appendUnique(combined, seen, NotesMcpBridge.listTools())
                appendUnique(combined, seen, ThemeMcpBridge.listTools())
                appendUnique(combined, seen, FlowMcpBridge.listTools())
                appendUnique(combined, seen, McpEcosystemBridge.listFilesystemTools())
                appendUnique(combined, seen, McpEcosystemBridge.listAuthoringAndManagementTools())
                appendUnique(combined, seen, McpEcosystemBridge.listAllCustomToolsAcrossServers())
                appContext?.let { ctx ->
                    appendUnique(combined, seen, com.jarvisai.assistant.browser.WebViewExtensionDeveloper.tools(ctx))
                }
                appendUnique(combined, seen, listExtensionDeveloperTools())
                appendUnique(combined, seen, listAllEnabledExtensionsTools())
                combined
            }
        }
    }

    private suspend fun dispatchToolCall(path: String, toolName: String, args: JSONObject): JSONObject? {
        McpEcosystemBridge.callFilesystemTool(toolName, args)?.let { return it }
        McpEcosystemBridge.callAuthoringOrManagementTool(toolName, args)?.let { return it }

        if (path.contains("/custom/")) {
            val srvName = path.substringAfter("/custom/").trim('/')
            McpEcosystemBridge.callCustomServerTool(srvName, toolName, args)?.let { return it }
        }

        return when {
            toolName.startsWith("browser_") -> BrowserMcpBridge.callTool(toolName, args)
            toolName.startsWith("terminal_") -> TerminalMcpBridge.callTool(toolName, args, appContext)
            toolName.startsWith("android_") -> AndroidDeviceMcpBridge.callTool(toolName, args)
            toolName.startsWith("jarvis_") -> JarvisMemoryMcpBridge.callTool(toolName, args, appContext)
            toolName.startsWith("notes_") -> NotesMcpBridge.callTool(toolName, args)
            toolName.startsWith("theme_") -> ThemeMcpBridge.callTool(toolName, args)
            toolName.startsWith("language_") -> {
                val ctx = appContext ?: return JSONObject().put("error", "Context unavailable")
                com.jarvisai.assistant.i18n.LanguageMcp.call(ctx, toolName, args)
            }
            toolName.startsWith("flow_") || toolName.startsWith("deepx_") -> FlowMcpBridge.callTool(toolName, args)
            toolName.startsWith("webview_extension_") -> {
                val ctx = appContext ?: return JSONObject().put("error", "Context unavailable")
                com.jarvisai.assistant.browser.WebViewExtensionDeveloper.call(ctx, toolName, args)
            }
            toolName.startsWith("ext_dev_") -> callExtensionDeveloperTool(toolName, args)
            toolName.startsWith("miniapp_") -> {
                val ctx = appContext ?: return JSONObject().put("error", "Context unavailable")
                com.jarvisai.assistant.ui.miniapps.MiniAppDevMcp.call(ctx, toolName, args)
            }
            toolName.startsWith("mini_app_") -> callMiniAppDeveloperTool(toolName, args)
            path.contains("/extension/") -> {
                val extId = decodeExtensionId(path)
                val res = BrowserExtensionManager.executeTool(extId, toolName, args)
                res.fold(
                    onSuccess = { JSONObject().put("result", it) },
                    onFailure = { JSONObject().put("error", it.message ?: "Extension tool failed") }
                )
            }
            else -> {
                // Check installed browser extensions or custom MCP server tools
                val matchedExt = BrowserExtensionManager.extensions.value.firstOrNull { ext ->
                    ext.isEnabled && (ext.tools.contains(toolName) || toolName.startsWith("ext_${ext.id.replace('-', '_')}_"))
                }
                if (matchedExt != null) {
                    val actualTool = toolName.removePrefix("ext_${matchedExt.id.replace('-', '_')}_")
                    val res = BrowserExtensionManager.executeTool(matchedExt.id, actualTool, args)
                    return res.fold(
                        onSuccess = { JSONObject().put("result", it) },
                        onFailure = { JSONObject().put("error", it.message ?: "Extension tool failed") }
                    )
                }
                McpEcosystemBridge.callCustomServerTool(null, toolName, args)
            }
        }
    }

    private fun listAllEnabledExtensionsTools(): JSONArray {
        val arr = JSONArray()
        BrowserExtensionManager.extensions.value.filter { it.isEnabled }.forEach { ext ->
            ext.tools.forEach { toolName ->
                arr.put(
                    JSONObject()
                        .put("name", toolName)
                        .put("description", "[Extension:${ext.name}] Execute '$toolName'")
                        .put("inputSchema", JSONObject().put("type", "object").put("properties", JSONObject()))
                )
            }
        }
        return arr
    }

    private fun listExtensionDeveloperTools(): JSONArray = JSONArray().apply {
        put(JSONObject()
            .put("name", "ext_dev_list_extensions")
            .put("description", "List all installed Jarvis WebView browser extensions and their status.")
            .put("inputSchema", JSONObject().put("type", "object").put("properties", JSONObject())))
        put(JSONObject()
            .put("name", "ext_dev_validate_manifest")
            .put("description", "Validate a Chrome/Jarvis extension manifest.json payload.")
            .put("inputSchema", JSONObject().put("type", "object")
                .put("properties", JSONObject().put("manifest_json", JSONObject().put("type", "string")))
                .put("required", JSONArray(listOf("manifest_json")))))
    }

    private fun callExtensionDeveloperTool(name: String, args: JSONObject): JSONObject {
        return when (name) {
            "ext_dev_list_extensions" -> {
                val arr = JSONArray()
                BrowserExtensionManager.extensions.value.forEach { ext ->
                    arr.put(JSONObject().put("id", ext.id).put("name", ext.name).put("version", ext.version).put("enabled", ext.isEnabled))
                }
                JSONObject().put("extensions", arr)
            }
            "ext_dev_validate_manifest" -> {
                val raw = args.optString("manifest_json", "{}")
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                    ?: return JSONObject().put("error", "Invalid JSON syntax")
                val validation = PluginRepositories.validateManifest(obj)
                JSONObject()
                    .put("valid", validation.isValid)
                    .put("id", validation.parsedId)
                    .put("name", validation.parsedName)
                    .put("errors", JSONArray(validation.errors))
            }
            else -> JSONObject().put("error", "Unknown extension developer tool: $name")
        }
    }

    private fun listMiniAppDeveloperTools(): JSONArray = JSONArray().apply {
        put(JSONObject()
            .put("name", "mini_app_list_workspaces")
            .put("description", "List local workspace projects in Agentra.")
            .put("inputSchema", JSONObject().put("type", "object").put("properties", JSONObject())))
        put(JSONObject()
            .put("name", "mini_app_list")
            .put("description", "List installed Agentra Mini-Apps in ~/mini-apps.")
            .put("inputSchema", JSONObject().put("type", "object").put("properties", JSONObject())))
        put(JSONObject()
            .put("name", "mini_app_create")
            .put("description", "Create a new starter Mini-App scaffold with manifest.json and index.html.")
            .put("inputSchema", JSONObject().put("type", "object")
                .put("properties", JSONObject()
                    .put("name", JSONObject().put("type", "string").put("description", "Display name"))
                    .put("description", JSONObject().put("type", "string").put("description", "Short summary")))
                .put("required", JSONArray(listOf("name")))))
        put(JSONObject()
            .put("name", "mini_app_validate")
            .put("description", "Validate a Mini-App manifest.json string.")
            .put("inputSchema", JSONObject().put("type", "object")
                .put("properties", JSONObject().put("manifest_json", JSONObject().put("type", "string")))
                .put("required", JSONArray(listOf("manifest_json")))))
        put(JSONObject()
            .put("name", "mini_app_read_file")
            .put("description", "Read a file inside a Mini-App folder.")
            .put("inputSchema", JSONObject().put("type", "object")
                .put("properties", JSONObject()
                    .put("slug", JSONObject().put("type", "string"))
                    .put("path", JSONObject().put("type", "string")))
                .put("required", JSONArray(listOf("slug", "path")))))
        put(JSONObject()
            .put("name", "mini_app_write_file")
            .put("description", "Write or update a file inside a Mini-App folder.")
            .put("inputSchema", JSONObject().put("type", "object")
                .put("properties", JSONObject()
                    .put("slug", JSONObject().put("type", "string"))
                    .put("path", JSONObject().put("type", "string"))
                    .put("content", JSONObject().put("type", "string")))
                .put("required", JSONArray(listOf("slug", "path", "content")))))
    }

    private fun callMiniAppDeveloperTool(name: String, args: JSONObject): JSONObject {
        val ctx = appContext ?: return JSONObject().put("error", "Context unavailable")
        return when (name) {
            "mini_app_list_workspaces" -> {
                val projectsDir = com.jarvisai.assistant.terminal.LocalEnvironmentManager.getIsolatedProjectsDir(ctx)
                val dirs = projectsDir.listFiles { f -> f.isDirectory }?.map { it.name }.orEmpty()
                JSONObject().put("projectsDir", projectsDir.absolutePath).put("projects", JSONArray(dirs))
            }
            "mini_app_list" -> {
                val apps = com.jarvisai.assistant.data.miniapps.MiniAppsManager.refresh(ctx)
                val arr = JSONArray()
                apps.forEach { a ->
                    arr.put(
                        JSONObject()
                            .put("id", a.id)
                            .put("slug", a.slug)
                            .put("name", a.name)
                            .put("version", a.version)
                            .put("entry", a.entry)
                            .put("rootDir", a.rootDir.absolutePath)
                    )
                }
                JSONObject().put("count", arr.length()).put("miniApps", arr)
            }
            "mini_app_create" -> {
                val appName = args.optString("name", "").trim()
                val desc = args.optString("description", "Built by Agentra")
                val res = com.jarvisai.assistant.data.miniapps.MiniAppsManager.createStarterApp(ctx, appName, desc)
                res.fold(
                    onSuccess = { a ->
                        JSONObject()
                            .put("created", true)
                            .put("id", a.id)
                            .put("slug", a.slug)
                            .put("rootDir", a.rootDir.absolutePath)
                    },
                    onFailure = { e -> JSONObject().put("error", e.message ?: "Create failed") }
                )
            }
            "mini_app_validate" -> {
                val raw = args.optString("manifest_json", "{}")
                val v = com.jarvisai.assistant.data.miniapps.MiniAppsManager.validateManifest(raw)
                JSONObject()
                    .put("valid", v.valid)
                    .put("errors", JSONArray(v.errors))
                    .put("warnings", JSONArray(v.warnings))
            }
            "mini_app_read_file" -> {
                val slug = args.optString("slug", "")
                val rel = args.optString("path", "index.html")
                com.jarvisai.assistant.data.miniapps.MiniAppsManager.readAppFile(ctx, slug, rel).fold(
                    onSuccess = { text -> JSONObject().put("slug", slug).put("path", rel).put("content", text) },
                    onFailure = { e -> JSONObject().put("error", e.message ?: "Read failed") }
                )
            }
            "mini_app_write_file" -> {
                val slug = args.optString("slug", "")
                val rel = args.optString("path", "")
                val content = args.optString("content", "")
                com.jarvisai.assistant.data.miniapps.MiniAppsManager.writeAppFile(ctx, slug, rel, content).fold(
                    onSuccess = { f -> JSONObject().put("written", true).put("path", f.absolutePath) },
                    onFailure = { e -> JSONObject().put("error", e.message ?: "Write failed") }
                )
            }
            else -> JSONObject().put("error", "Unknown mini-app tool: $name")
        }
    }

    private fun decodeExtensionId(path: String): String {
        val raw = path.substringAfter("/extension/", "").substringBefore('?').trim('/')
        return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    }

    private fun listExtensionSpecificTools(extId: String): JSONArray {
        val ext = BrowserExtensionManager.extensions.value.firstOrNull { it.id == extId }
        val arr = JSONArray()
        val seen = mutableSetOf<String>()
        if (ext != null) {
            val manifestFile = File(ext.dirPath, "manifest.json")
            val manifestTools = if (manifestFile.isFile) {
                runCatching { JSONObject(manifestFile.readText()).optJSONArray("mcp_tools") }.getOrNull()
            } else null
            if (manifestTools != null && manifestTools.length() > 0) {
                for (i in 0 until manifestTools.length()) {
                    val toolObj = manifestTools.optJSONObject(i) ?: continue
                    val tName = toolObj.optString("name").trim()
                    if (tName.isNotBlank() && seen.add(tName)) {
                        arr.put(toolObj)
                    }
                }
            }
            ext.tools.forEach { toolName ->
                if (toolName.isNotBlank() && seen.add(toolName)) {
                    arr.put(
                        JSONObject()
                            .put("name", toolName)
                            .put("description", "Tool '$toolName' from extension ${ext.name}")
                            .put("inputSchema", JSONObject().put("type", "object").put("properties", JSONObject()))
                    )
                }
            }
        }
        if (extId == "google-flow") {
            val flowTools = FlowMcpBridge.listTools()
            for (i in 0 until flowTools.length()) {
                val toolObj = flowTools.optJSONObject(i) ?: continue
                val tName = toolObj.optString("name").trim()
                if (tName.isNotBlank() && seen.add(tName)) {
                    arr.put(toolObj)
                }
            }
        }
        return arr
    }

    private fun createJsonRpcSuccess(id: Any, result: JSONObject): String = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }.toString()

    private fun createJsonRpcError(id: Any, code: Int, message: String): String = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("error", JSONObject().apply { put("code", code); put("message", message) })
    }.toString()
}
