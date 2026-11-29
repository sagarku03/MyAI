package com.jarvisai.assistant.ui.components

import android.net.Uri
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.jarvisai.assistant.agent.core.AgyBridgeService
import com.jarvisai.assistant.data.preferences.AuthPreferences
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.URLEncoder

/**
 * The files of an inline or disk-backed HTML preview served at a synthetic origin
 * (`https://<id>.antigravity.local/...`) so relative links, ES modules, and `fetch()` resolve cleanly.
 */
internal sealed class BlockSite {
    abstract val start: String
    abstract fun serve(path: String, request: WebResourceRequest): WebResourceResponse
    val startUrlPath: String get() = start.split('/').joinToString("/") { Uri.encode(it) }
}

internal class InlineSite(
    private val files: Map<String, String>,
    private val entry: String,
    private val themed: (String) -> String
) : BlockSite() {
    override val start = entry

    override fun serve(path: String, request: WebResourceRequest): WebResourceResponse {
        val p = when {
            path.isEmpty() -> entry
            path.endsWith("/") -> path + "index.html"
            else -> path
        }
        val name = listOf(p, "$p.html", "$p/index.html").firstOrNull { it in files }
            ?: return siteError(404, "Not in this app: $p")
        val text = files.getValue(name)
        val body = if (name.endsWith(".html", true) || name.endsWith(".htm", true)) themed(text) else text
        return siteResponse(siteMime(name), 200, "OK", ByteArrayInputStream(body.toByteArray(Charsets.UTF_8)))
    }
}

/**
 * Serves assets relative to [htmlPath] via the bridge (`/api/fs/site` / `/api/fs/raw`) or directly
 * on disk when local.
 */
internal class DiskSite(htmlPath: String) : BlockSite() {
    private val root = htmlPath.substringBeforeLast('/').ifEmpty { "/" }
    override val start = htmlPath.substringAfterLast('/')

    override fun serve(path: String, request: WebResourceRequest): WebResourceResponse {
        val rel = when {
            path.isEmpty() -> start
            path.endsWith("/") -> path + "index.html"
            else -> path
        }
        if (rel.split('/').any { it == ".." || it.startsWith(".") }) return siteError(403, "Not served: $rel")

        // Local fast-path when reading standard phone/workspace storage directly
        if (!AuthPreferences.isRemoteEndpoint()) {
            val baseDir = runCatching { File(root).canonicalFile }.getOrNull()
            val candidate = baseDir?.let { runCatching { File(it, rel).canonicalFile }.getOrNull() }
            if (baseDir != null && candidate != null &&
                candidate.path.startsWith(baseDir.path + File.separator) && candidate.isFile && candidate.canRead()
            ) {
                val type = siteMime(rel)
                return siteResponse(type, 200, "OK", FileInputStream(candidate))
            }
        }

        val base = AuthPreferences.currentBridgeHttpUrl.trimEnd('/')
        return runCatching {
            val resp = fetch("$base/api/fs/site?root=${enc(root)}&path=${enc(rel)}", request)
            if (resp.code == 404 && resp.header("X-Antigem-Site") == null) {
                resp.close()
                toResponse(fetch("$base/api/fs/raw?path=${enc("$root/$rel")}", request), rel)
            } else {
                toResponse(resp, rel)
            }
        }.getOrElse { siteError(502, "Could not reach the bridge: ${it.message}") }
    }

    private fun fetch(url: String, request: WebResourceRequest): Response {
        val b = Request.Builder().url(url).get()
        request.requestHeaders.entries.firstOrNull { it.key.equals("Range", true) }?.let { b.header("Range", it.value) }
        return AgyBridgeService.instance.client.newCall(b.build()).execute()
    }

    private fun toResponse(resp: Response, rel: String): WebResourceResponse {
        if (!resp.isSuccessful) {
            val msg = runCatching { JSONObject(resp.body?.string().orEmpty()).optString("error") }.getOrNull()
            val code = resp.code
            resp.close()
            return siteError(if (code in 300..399) 502 else code, msg?.ifBlank { null } ?: "Could not load $rel")
        }
        val type = resp.header("Content-Type")?.takeIf { !it.startsWith("application/octet-stream") } ?: siteMime(rel)
        val headers = buildMap {
            put("Cache-Control", "no-store")
            resp.header("Content-Range")?.let { put("Content-Range", it) }
            resp.header("Accept-Ranges")?.let { put("Accept-Ranges", it) }
            resp.header("Content-Length")?.let { put("Content-Length", it) }
        }
        val body = resp.body ?: return siteError(502, "Empty answer for $rel")
        return WebResourceResponse(
            type.substringBefore(';').trim(),
            charsetOf(type),
            resp.code,
            resp.message.ifBlank { "OK" },
            headers,
            body.byteStream()
        )
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}

private val SITE_TYPES = mapOf(
    "html" to "text/html", "htm" to "text/html", "css" to "text/css",
    "js" to "text/javascript", "mjs" to "text/javascript", "cjs" to "text/javascript",
    "json" to "application/json", "map" to "application/json", "webmanifest" to "application/manifest+json",
    "svg" to "image/svg+xml", "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif",
    "webp" to "image/webp", "avif" to "image/avif", "ico" to "image/x-icon",
    "woff" to "font/woff", "woff2" to "font/woff2", "ttf" to "font/ttf", "otf" to "font/otf",
    "mp3" to "audio/mpeg", "wav" to "audio/wav", "ogg" to "audio/ogg", "mp4" to "video/mp4", "webm" to "video/webm",
    "wasm" to "application/wasm", "txt" to "text/plain", "md" to "text/plain", "xml" to "application/xml",
    "csv" to "text/csv", "glsl" to "text/plain", "vert" to "text/plain", "frag" to "text/plain"
)

internal fun siteMime(name: String): String {
    val ext = name.substringAfterLast('/').substringAfterLast('.', "").lowercase()
    val type = SITE_TYPES[ext] ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    val text = type.startsWith("text/") || type == "application/json" || type == "image/svg+xml" || type == "application/xml"
    return if (text) "$type; charset=utf-8" else type
}

internal fun siteLanguage(name: String): String = when (val ext = name.substringAfterLast('.', "").lowercase()) {
    "htm" -> "html"
    "js", "mjs", "cjs" -> "javascript"
    "svg" -> "xml"
    "md" -> "markdown"
    else -> ext
}

private fun charsetOf(type: String): String? =
    Regex("charset=([^;]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1)?.trim()

private fun siteResponse(type: String, code: Int, reason: String, body: InputStream) = WebResourceResponse(
    type.substringBefore(';').trim(), charsetOf(type), code, reason, mapOf("Cache-Control" to "no-store"), body
)

internal fun siteError(code: Int, message: String): WebResourceResponse =
    siteResponse("text/plain; charset=utf-8", code, if (code == 404) "Not Found" else "Error", ByteArrayInputStream(message.toByteArray()))
