package com.jarvisai.assistant.agent.agy

import android.util.Log
import com.jarvisai.assistant.data.security.LocalPorts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Local loopback HTTP preview server supporting BOTH:
 * 1) Static workspace web previews ([start], [stop], [isRunning], [previewUrl])
 * 2) Authenticated remote cloud VM port proxies ([urlFor], [stopAll]) backed by [AgyCloud.fetchPort]
 */
object CloudPreviewServer {

    private const val TAG = "AgyCloud"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _previewUrl = MutableStateFlow<String?>(null)
    val previewUrl: StateFlow<String?> = _previewUrl.asStateFlow()

    private var rootDirectory: File? = null

    // ---- Cloud VM proxy servers ----
    private class VmRunning(val server: ServerSocket, val conversationId: String, val vmPort: Int) {
        val token: String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val cookieName: String get() = "ag_preview_${server.localPort}"
    }

    private const val AUTH_PATH = "/__antigem_auth"
    private val vmServers = ConcurrentHashMap<String, VmRunning>()
    private val vmPool = Executors.newCachedThreadPool { r -> Thread(r, "cloud-preview").apply { isDaemon = true } }

    fun start(rootDir: File, port: Int = DEFAULT_PREVIEW_PORT): String {
        if (_isRunning.value && rootDirectory?.absolutePath == rootDir.absolutePath) {
            return _previewUrl.value ?: "http://127.0.0.1:$port"
        }
        stop()
        rootDirectory = rootDir

        val socket = runCatching {
            ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"))
        }.getOrElse {
            runCatching { ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")) }.getOrNull()
        }

        if (socket == null) {
            _isRunning.value = false
            return "http://127.0.0.1:$port"
        }

        val boundPort = socket.localPort
        LocalPorts.add(boundPort)
        val url = "http://127.0.0.1:$boundPort"
        serverSocket = socket
        _isRunning.value = true
        _previewUrl.value = url

        acceptJob = scope.launch {
            try {
                while (isActive && !socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    launch { runCatching { handleClient(client) } }
                }
            } catch (_: Exception) {
                _isRunning.value = false
            }
        }
        return url
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        _isRunning.value = false
        _previewUrl.value = null
    }

    /**
     * One-time authenticated loopback link that opens [path] of [vmPort] inside the cloud chat's VM.
     */
    fun urlFor(conversationId: String, vmPort: Int, path: String = "/"): String {
        val key = "$conversationId:$vmPort"
        val running = vmServers[key]?.takeIf { !it.server.isClosed }
            ?: startVmProxy(conversationId, vmPort).also { vmServers[key] = it }
        val to = "/" + path.trim().removePrefix("/")
        return "http://127.0.0.1:${running.server.localPort}$AUTH_PATH?t=${running.token}&to=${URLEncoder.encode(to, "UTF-8")}"
    }

    fun stopAll() {
        stop()
        vmServers.values.forEach { runCatching { it.server.close() } }
        vmServers.clear()
    }

    private fun startVmProxy(conversationId: String, vmPort: Int): VmRunning {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        LocalPorts.add(server.localPort)
        val running = VmRunning(server, conversationId, vmPort)
        vmPool.execute {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                vmPool.execute { handleVmClient(running, socket) }
            }
        }
        Log.i(TAG, "preview of port $vmPort on http://127.0.0.1:${server.localPort}/")
        return running
    }

    private fun handleVmClient(r: VmRunning, socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 120_000
                val input = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()
                val requestLine = readHttpLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0]
                val target = parts[1]
                val headers = LinkedHashMap<String, String>()
                while (true) {
                    val line = readHttpLine(input) ?: break
                    if (line.isEmpty()) break
                    val i = line.indexOf(':')
                    if (i > 0) headers[line.substring(0, i).trim()] = line.substring(i + 1).trim()
                }
                val hostHeader = headers.entries.firstOrNull { it.key.equals("host", true) }?.value?.lowercase()
                val port = r.server.localPort
                if (hostHeader != "127.0.0.1:$port" && hostHeader != "localhost:$port") {
                    writeVmResponse(out, 403, "Forbidden", mapOf("Content-Type" to "text/plain"), "Forbidden".toByteArray())
                    return
                }
                if (target.startsWith("$AUTH_PATH?")) {
                    val q = runCatching { URI("http://x$target").rawQuery }.getOrNull().orEmpty().split('&')
                        .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
                    val to = q["to"]?.takeIf { it.startsWith("/") && !it.startsWith("//") } ?: "/"
                    if (!MessageDigest.isEqual(q["t"].orEmpty().toByteArray(), r.token.toByteArray())) {
                        writeVmResponse(out, 403, "Forbidden", mapOf("Content-Type" to "text/plain"), "Open the preview from Agentra again.".toByteArray())
                        return
                    }
                    writeVmResponse(
                        out,
                        302,
                        "Found",
                        mapOf(
                            "Set-Cookie" to "${r.cookieName}=${r.token}; Path=/; HttpOnly; SameSite=Strict",
                            "Location" to to,
                            "Cache-Control" to "no-store"
                        ),
                        ByteArray(0)
                    )
                    return
                }
                val cookieHeader = headers.entries.firstOrNull { it.key.equals("cookie", true) }?.value.orEmpty()
                val cookies = cookieHeader.split(';').map { it.trim() }.filter { it.isNotEmpty() }
                val ours = cookies.firstOrNull { it.startsWith("${r.cookieName}=") }?.substringAfter('=').orEmpty()
                if (!MessageDigest.isEqual(ours.toByteArray(), r.token.toByteArray())) {
                    writeVmResponse(out, 403, "Forbidden", mapOf("Content-Type" to "text/plain"), "Open the preview from Agentra again.".toByteArray())
                    return
                }
                val otherCookies = cookies.filterNot { it.startsWith("${r.cookieName}=") || it.startsWith("ag_preview_") }.joinToString("; ")
                headers.keys.filter { it.equals("cookie", true) }.forEach { headers.remove(it) }
                if (otherCookies.isNotEmpty()) headers["Cookie"] = otherCookies
                if (headers.keys.any { it.equals("upgrade", true) }) {
                    writeVmResponse(out, 404, "Not Found", mapOf("Content-Type" to "text/plain"), "Live reload is not available in the cloud preview; reload the page.".toByteArray())
                    return
                }
                val length = headers.entries.firstOrNull { it.key.equals("content-length", true) }?.value?.toIntOrNull() ?: 0
                val body = if (length in 1..MAX_PREVIEW_BYTES.toInt()) readExactly(input, length) else null
                val skip = setOf("host", "origin", "referer", "accept-encoding", "connection", "content-length", "if-none-match", "if-modified-since")
                val forward = headers.filterKeys { it.lowercase() !in skip } + ("Accept-Encoding" to "identity")
                val result = runBlocking { AgyCloud.fetchPort(r.conversationId, r.vmPort, target, method, forward, body) }
                result.fold(
                    onSuccess = { resp ->
                        val hdrs = LinkedHashMap<String, String>()
                        resp.headers.forEach { h ->
                            val k = h.name
                            if (k.lowercase() in setOf("content-length", "content-encoding", "transfer-encoding", "connection")) return@forEach
                            var v = h.value_
                            if (k.equals("location", true)) v = localLocation(v)
                            hdrs[k] = hdrs[k]?.let { "$it, $v" } ?: v
                        }
                        val code = resp.status_code.takeIf { it in 100..599 } ?: 200
                        writeVmResponse(out, code, reasonPhrase(code), hdrs, resp.body.toByteArray())
                    },
                    onFailure = { e ->
                        val html = "<html><body style=\"font-family:sans-serif;padding:24px\"><h3>Could not reach port ${r.vmPort} in the cloud VM</h3>" +
                            "<p>${escapeHtml(e.message ?: "")}</p><p>Is the server running (listening on 0.0.0.0)? Reload after starting it.</p></body></html>"
                        writeVmResponse(out, 502, "Bad Gateway", mapOf("Content-Type" to "text/html; charset=utf-8"), html.toByteArray())
                    }
                )
            }.onFailure { Log.w(TAG, "preview request: ${it.message}") }
        }
    }

    private fun localLocation(v: String): String = runCatching {
        val u = URI(v)
        if (u.host == null || u.host in setOf("localhost", "127.0.0.1", "0.0.0.0")) (u.rawPath ?: "/") + (u.rawQuery?.let { "?$it" } ?: "") else v
    }.getOrDefault(v)

    private fun writeVmResponse(out: OutputStream, code: Int, reason: String, headers: Map<String, String>, body: ByteArray) {
        val sb = StringBuilder("HTTP/1.1 $code $reason\r\n")
        headers.forEach { (k, v) -> sb.append(k).append(": ").append(v.replace("\r", "").replace("\n", " ")).append("\r\n") }
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    private fun readHttpLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 16 * 1024) return sb.toString()
        }
    }

    private fun readExactly(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r <= 0) break
            off += r
        }
        return if (off == n) buf else buf.copyOf(off)
    }

    private fun reasonPhrase(code: Int) = when (code) {
        200 -> "OK"; 201 -> "Created"; 204 -> "No Content"; 301 -> "Moved Permanently"; 302 -> "Found"; 304 -> "Not Modified"
        307 -> "Temporary Redirect"; 308 -> "Permanent Redirect"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"
        404 -> "Not Found"; 500 -> "Internal Server Error"; 502 -> "Bad Gateway"; else -> "Status"
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
            val requestLine = reader.readLine() ?: return
            var requestOrigin: String? = null
            while (true) {
                val hdr = reader.readLine() ?: break
                if (hdr.isEmpty()) break
                if (hdr.startsWith("Origin:", ignoreCase = true)) {
                    requestOrigin = hdr.substringAfter(":").trim()
                }
            }
            val allowOrigin = sanitizeLoopbackOrigin(requestOrigin)
            if (requestOrigin != null && allowOrigin == null) {
                writeResponse(
                    output = sock.getOutputStream(),
                    status = "403 Forbidden",
                    contentType = "text/plain; charset=utf-8",
                    body = "Forbidden origin".toByteArray(Charsets.UTF_8),
                    allowOrigin = null
                )
                return
            }

            val parts = requestLine.split(" ")
            val rawPath = if (parts.size >= 2) parts[1] else "/"
            val cleanPath = URLDecoder.decode(rawPath.substringBefore("?"), "UTF-8")
                .removePrefix("/")
                .ifBlank { "index.html" }

            val base = rootDirectory ?: return
            val baseCanonical = base.canonicalPath
            val basePrefix = if (baseCanonical.endsWith(File.separator)) baseCanonical else baseCanonical + File.separator
            val targetFile = File(base, cleanPath).canonicalFile
            val output = sock.getOutputStream()

            if (!targetFile.path.startsWith(basePrefix) || !targetFile.exists() || targetFile.isDirectory) {
                val safePathHtml = escapeHtml(cleanPath)
                writeResponse(
                    output = output,
                    status = "404 Not Found",
                    contentType = "text/html; charset=utf-8",
                    body = "<html><body style='background:#0D1117;color:#E6EDF3;font-family:sans-serif;padding:24px;'><h3>404 - Preview File Not Found</h3><p>$safePathHtml</p></body></html>".toByteArray(Charsets.UTF_8),
                    allowOrigin = allowOrigin
                )
                return
            }

            if (targetFile.length() > MAX_PREVIEW_BYTES) {
                writeResponse(
                    output = output,
                    status = "413 Payload Too Large",
                    contentType = "text/plain; charset=utf-8",
                    body = "Preview file exceeds 32 MB limit".toByteArray(Charsets.UTF_8),
                    allowOrigin = allowOrigin
                )
                return
            }

            val mime = guessMimeType(targetFile.name)
            writeResponse(
                output = output,
                status = "200 OK",
                contentType = mime,
                body = targetFile.readBytes(),
                allowOrigin = allowOrigin
            )
        }
    }

    private fun writeResponse(
        output: OutputStream,
        status: String,
        contentType: String,
        body: ByteArray,
        allowOrigin: String?
    ) {
        val headers = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            if (!allowOrigin.isNullOrBlank()) {
                append("Access-Control-Allow-Origin: $allowOrigin\r\n")
                append("Vary: Origin\r\n")
            }
            append("X-Content-Type-Options: nosniff\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(Charsets.UTF_8))
        output.write(body)
        output.flush()
    }

    private fun sanitizeLoopbackOrigin(origin: String?): String? {
        val o = origin?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (
            o.startsWith("http://127.0.0.1") ||
            o.startsWith("http://localhost") ||
            o.startsWith("https://127.0.0.1") ||
            o.startsWith("https://localhost")
        ) o else null
    }

    private fun escapeHtml(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private const val MAX_PREVIEW_BYTES = 32L * 1024L * 1024L

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "html", "htm" -> "text/html; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "js", "mjs" -> "application/javascript; charset=utf-8"
            "json" -> "application/json; charset=utf-8"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            else -> "text/plain; charset=utf-8"
        }
    }

    const val DEFAULT_PREVIEW_PORT = com.jarvisai.assistant.data.remote.JarvisHubConfig.ISOLATED_WEB_PREVIEW_PORT // 2239
}
