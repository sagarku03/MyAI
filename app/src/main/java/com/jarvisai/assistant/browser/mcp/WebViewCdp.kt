package com.jarvisai.assistant.browser.mcp

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class CdpException(message: String) : Exception(message)

/**
 * Direct Unix Domain Socket connection to Android WebView's DevTools socket
 * (`webview_devtools_remote_<pid>`). Enables trusted human-like mouse, touch,
 * keyboard, async JS evaluation, and screenshot capture.
 */
class CdpSession private constructor(
    private val socket: LocalSocket,
    val targetId: String,
    private val useWebSocketFraming: Boolean = false
) {
    private val input = BufferedInputStream(socket.inputStream, 64 * 1024)
    private val output: OutputStream = socket.outputStream
    private val ids = AtomicInteger()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
    private val writeMutex = Mutex()

    @Volatile
    var lastCursorX: Double = 180.0
        private set
    @Volatile
    var lastCursorY: Double = 320.0
        private set

    @Volatile
    var closed = false
        private set
    @Volatile
    var onClosed: (() -> Unit)? = null

    companion object {
        private const val TAG = "WebViewCdp"

        fun socketName(): String = "webview_devtools_remote_${Process.myPid()}"

        suspend fun open(targetId: String = ""): CdpSession = connect(targetId = targetId)

        /**
         * Queries `/json/list` on `webview_devtools_remote_<pid>` to discover active WebView targets.
         */
        suspend fun listTargets(): JSONArray = withContext(Dispatchers.IO) {
            val socket = LocalSocket()
            try {
                val socketName = "webview_devtools_remote_${Process.myPid()}"
                socket.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
                socket.soTimeout = 2500
                val out = socket.outputStream
                val req = "GET /json/list HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"
                out.write(req.toByteArray(Charsets.UTF_8))
                out.flush()

                val responseText = socket.inputStream.bufferedReader().readText()
                val bodyStart = responseText.indexOf("\r\n\r\n")
                if (bodyStart != -1) {
                    val body = responseText.substring(bodyStart + 4).trim()
                    if (body.startsWith("[")) {
                        return@withContext JSONArray(body)
                    }
                }
                JSONArray()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to list CDP targets: ${e.message}")
                JSONArray()
            } finally {
                runCatching { socket.close() }
            }
        }

        suspend fun connect(targetId: String = "", preferredUrl: String = ""): CdpSession = withContext(Dispatchers.IO) {
            val resolvedTargetId = targetId.ifBlank {
                val targets = listTargets()
                var matched = ""
                if (preferredUrl.isNotBlank()) {
                    for (i in 0 until targets.length()) {
                        val obj = targets.optJSONObject(i) ?: continue
                        val tUrl = obj.optString("url", "")
                        if (tUrl == preferredUrl || (tUrl.isNotBlank() && preferredUrl.startsWith(tUrl))) {
                            matched = obj.optString("id", "")
                            if (matched.isNotBlank()) break
                        }
                    }
                }
                if (matched.isBlank()) {
                    for (i in 0 until targets.length()) {
                        val obj = targets.optJSONObject(i) ?: continue
                        if (obj.optString("type", "page") == "page") {
                            matched = obj.optString("id", "")
                            if (matched.isNotBlank()) break
                        }
                    }
                }
                if (matched.isBlank() && targets.length() > 0) {
                    matched = targets.optJSONObject(0)?.optString("id", "").orEmpty()
                }
                matched
            }

            val socket = LocalSocket()
            val socketName = "webview_devtools_remote_${Process.myPid()}"
            socket.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))

            var upgradedToWs = false
            if (resolvedTargetId.isNotBlank()) {
                val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
                val wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP)
                val handshake = buildString {
                    append("GET /devtools/page/$resolvedTargetId HTTP/1.1\r\n")
                    append("Host: localhost\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Key: $wsKey\r\n")
                    append("Sec-WebSocket-Version: 13\r\n\r\n")
                }
                socket.outputStream.write(handshake.toByteArray(Charsets.UTF_8))
                socket.outputStream.flush()

                // Read HTTP 101 Switching Protocols headers
                val headerBuf = ByteArrayOutputStream()
                var prev = 0
                val ins = socket.inputStream
                while (true) {
                    val b = ins.read()
                    if (b == -1) break
                    headerBuf.write(b)
                    if (prev == '\n'.code && b == '\n'.code) break
                    if (prev == '\n'.code && b == '\r'.code) {
                        val next = ins.read()
                        if (next != -1) headerBuf.write(next)
                        break
                    }
                    if (b != '\r'.code) prev = b
                }
                val headerStr = headerBuf.toString(Charsets.UTF_8.name())
                upgradedToWs = headerStr.contains("101")
            }

            val session = CdpSession(socket, resolvedTargetId, upgradedToWs)
            session.startReader()
            session
        }
    }

    private fun startReader() {
        thread(name = "cdp-reader", isDaemon = true) {
            try {
                if (useWebSocketFraming) {
                    while (!closed) {
                        val payload = readWebSocketFrame() ?: break
                        if (payload.startsWith("{")) {
                            val json = JSONObject(payload)
                            val id = json.optInt("id", -1)
                            if (id != -1) {
                                pending.remove(id)?.complete(json)
                            }
                        }
                    }
                } else {
                    val reader = input.bufferedReader()
                    while (!closed) {
                        val line = reader.readLine() ?: break
                        if (line.startsWith("{")) {
                            val json = JSONObject(line)
                            val id = json.optInt("id", -1)
                            if (id != -1) {
                                pending.remove(id)?.complete(json)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (!closed) Log.w(TAG, "CDP reader terminated: ${e.message}")
            } finally {
                close()
            }
        }
    }

    private fun readWebSocketFrame(): String? {
        val b0 = input.read()
        if (b0 == -1) return null
        val b1 = input.read()
        if (b1 == -1) return null

        val masked = (b1 and 0x80) != 0
        var length = (b1 and 0x7F).toLong()
        if (length == 126L) {
            val hi = input.read()
            val lo = input.read()
            if (hi == -1 || lo == -1) return null
            length = ((hi and 0xFF) shl 8 or (lo and 0xFF)).toLong()
        } else if (length == 127L) {
            var l = 0L
            for (i in 0 until 8) {
                val b = input.read()
                if (b == -1) return null
                l = (l shl 8) or (b.toLong() and 0xFF)
            }
            length = l
        }

        val maskKey = ByteArray(4)
        if (masked) {
            var read = 0
            while (read < 4) {
                val r = input.read(maskKey, read, 4 - read)
                if (r == -1) return null
                read += r
            }
        }

        val payload = ByteArray(length.toInt())
        var total = 0
        while (total < payload.size) {
            val r = input.read(payload, total, payload.size - total)
            if (r == -1) return null
            total += r
        }

        if (masked) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
            }
        }
        return String(payload, Charsets.UTF_8)
    }

    private fun writeWebSocketFrame(text: String) {
        val payload = text.toByteArray(Charsets.UTF_8)
        val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
        val frame = ByteArrayOutputStream()
        frame.write(0x81) // FIN + text frame

        when {
            payload.size <= 125 -> {
                frame.write(0x80 or payload.size)
            }
            payload.size <= 65535 -> {
                frame.write(0x80 or 126)
                frame.write((payload.size shr 8) and 0xFF)
                frame.write(payload.size and 0xFF)
            }
            else -> {
                frame.write(0x80 or 127)
                val len = payload.size.toLong()
                for (i in 7 downTo 0) {
                    frame.write(((len shr (i * 8)) and 0xFF).toInt())
                }
            }
        }

        frame.write(mask)
        val maskedPayload = ByteArray(payload.size)
        for (i in payload.indices) {
            maskedPayload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        }
        frame.write(maskedPayload)
        output.write(frame.toByteArray())
        output.flush()
    }

    suspend fun send(method: String, params: JSONObject = JSONObject(), timeoutMs: Long = 15000L): JSONObject = withContext(Dispatchers.IO) {
        if (closed) throw CdpException("CDP session is closed")
        val id = ids.incrementAndGet()
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred

        val req = JSONObject()
            .put("id", id)
            .put("method", method)
            .put("params", params)

        writeMutex.withLock {
            synchronized(output) {
                if (useWebSocketFraming) {
                    writeWebSocketFrame(req.toString())
                } else {
                    output.write((req.toString() + "\n").toByteArray(Charsets.UTF_8))
                    output.flush()
                }
            }
        }

        withTimeout(timeoutMs) {
            val resp = deferred.await()
            if (resp.has("error")) {
                throw CdpException(resp.getJSONObject("error").optString("message", "CDP Error"))
            }
            resp.optJSONObject("result") ?: JSONObject()
        }
    }

    /**
     * Smoothly moves the virtual pointer along a slightly curved quadratic Bezier path
     * from [lastCursorX]/[lastCursorY] to ([targetX], [targetY]) so sites see organic mouse approach
     * events (`mouseMoved`) rather than instant 0ms cursor teleportation.
     */
    suspend fun dispatchHumanMouseMove(targetX: Double, targetY: Double) {
        val startX = lastCursorX
        val startY = lastCursorY
        val dist = hypot(targetX - startX, targetY - startY)
        if (dist > 14.0) {
            val steps = min(6, max(2, (dist / 140.0).roundToInt()))
            val rng = ThreadLocalRandom.current()
            val midX = (startX + targetX) * 0.5 + rng.nextDouble(-16.0, 16.0)
            val midY = (startY + targetY) * 0.5 + rng.nextDouble(-16.0, 16.0)
            for (i in 1 until steps) {
                val t = i.toDouble() / steps.toDouble()
                // Ease-out curve
                val u = 1.0 - (1.0 - t) * (1.0 - t)
                val inv = 1.0 - u
                val bx = inv * inv * startX + 2.0 * inv * u * midX + u * u * targetX
                val by = inv * inv * startY + 2.0 * inv * u * midY + u * u * targetY
                send(
                    "Input.dispatchMouseEvent",
                    JSONObject()
                        .put("type", "mouseMoved")
                        .put("x", bx)
                        .put("y", by)
                )
                delay(rng.nextLong(7L, 16L))
            }
        }
        send(
            "Input.dispatchMouseEvent",
            JSONObject()
                .put("type", "mouseMoved")
                .put("x", targetX)
                .put("y", targetY)
        )
        lastCursorX = targetX
        lastCursorY = targetY
    }

    /**
     * Human-like mouse click:
     * 1. Approaches the target with curved `mouseMoved` events
     * 2. Holds button down for a natural human press duration (52–98ms)
     * 3. Supports `left`/`right`, `clickCount` (1, 2, 3), and modifier bitmask
     */
    suspend fun dispatchHumanMouseClick(
        x: Double,
        y: Double,
        button: String = "left",
        clickCount: Int = 1,
        modifiers: Int = 0
    ) {
        dispatchHumanMouseMove(x, y)
        val rng = ThreadLocalRandom.current()
        delay(rng.nextLong(12L, 28L))

        val buttonsMask = if (button == "right") 2 else 1
        for (c in 1..clickCount.coerceAtLeast(1)) {
            val pressParams = JSONObject()
                .put("type", "mousePressed")
                .put("x", x)
                .put("y", y)
                .put("button", button)
                .put("buttons", buttonsMask)
                .put("clickCount", c)
                .put("modifiers", modifiers)
            send("Input.dispatchMouseEvent", pressParams)

            delay(rng.nextLong(52L, 96L))

            val releaseParams = JSONObject()
                .put("type", "mouseReleased")
                .put("x", x)
                .put("y", y)
                .put("button", button)
                .put("buttons", 0)
                .put("clickCount", c)
                .put("modifiers", modifiers)
            send("Input.dispatchMouseEvent", releaseParams)

            if (c < clickCount) {
                delay(rng.nextLong(55L, 95L))
            }
        }
    }

    suspend fun dispatchMouseClick(x: Double, y: Double) {
        dispatchHumanMouseClick(x, y, button = "left", clickCount = 1, modifiers = 0)
    }

    suspend fun dispatchMouseMove(x: Double, y: Double) {
        dispatchHumanMouseMove(x, y)
    }

    /**
     * Types text like a real person:
     * - For normal interactive strings (<= 160 chars, e.g. search queries, usernames, form fields, chat inputs),
     *   dispatches real per-character `keyDown` + `keyUp` events with natural human cadence (16–44ms jitter).
     *   This triggers every React/Vue/YouTube/Google autocomplete listener and passes behavioral bot checks.
     * - For large multi-paragraph blocks (> 160 chars), types an initial human keystroke burst and streams
     *   natural chunks so typing completes quickly without freezing.
     */
    suspend fun dispatchHumanType(text: String) {
        if (text.isEmpty()) return
        val rng = ThreadLocalRandom.current()
        if (text.length <= 160) {
            for (i in text.indices) {
                val ch = text[i]
                if (ch.isHighSurrogate() || ch.isLowSurrogate() || ch.code > 127) {
                    // Non-ASCII / emoji / Hindi / CJK: insert cleanly as single character
                    dispatchInsertText(ch.toString())
                } else {
                    dispatchKey(ch.toString(), humanHold = true)
                }
                val pause = when (ch) {
                    ' ', '.', ',', '?', '!', '-', '_' -> rng.nextLong(28L, 58L)
                    else -> rng.nextLong(14L, 36L)
                }
                delay(pause)
            }
        } else {
            // Type first 10 chars individually to wake up framework input/keydown listeners,
            // then stream natural word chunks with brief human pauses.
            val head = text.take(10)
            for (ch in head) {
                if (ch.code <= 127) dispatchKey(ch.toString(), humanHold = false)
                else dispatchInsertText(ch.toString())
                delay(rng.nextLong(10L, 22L))
            }
            var pos = 10
            while (pos < text.length) {
                val chunkLen = rng.nextInt(18, 42).coerceAtMost(text.length - pos)
                val chunk = text.substring(pos, pos + chunkLen)
                dispatchInsertText(chunk)
                pos += chunkLen
                delay(rng.nextLong(18L, 38L))
            }
        }
    }

    suspend fun dispatchInsertText(text: String) {
        val params = JSONObject().put("text", text)
        send("Input.insertText", params)
    }

    suspend fun dispatchKey(key: String, humanHold: Boolean = true) {
        val chord = BrowserKeys.resolveChord(key)
        val def = chord.keyDef
        val down = JSONObject()
            .put("type", if (def.text != null) "keyDown" else "rawKeyDown")
            .put("key", def.key)
            .put("code", def.code)
            .put("windowsVirtualKeyCode", def.keyCode)
            .put("nativeVirtualKeyCode", def.keyCode)
            .put("modifiers", chord.modifiers)
        if (!def.text.isNullOrEmpty()) {
            down.put("text", def.text)
            down.put("unmodifiedText", def.text)
        }
        send("Input.dispatchKeyEvent", down)

        if (humanHold) {
            delay(ThreadLocalRandom.current().nextLong(18L, 42L))
        }

        val up = JSONObject()
            .put("type", "keyUp")
            .put("key", def.key)
            .put("code", def.code)
            .put("windowsVirtualKeyCode", def.keyCode)
            .put("nativeVirtualKeyCode", def.keyCode)
            .put("modifiers", chord.modifiers)
        send("Input.dispatchKeyEvent", up)
    }

    /**
     * Dispatches a multi-step eased mouseWheel gesture at ([x], [y]) so pages with wheel/scroll
     * listeners, sticky headers, and lazy-load observers respond naturally.
     */
    suspend fun dispatchSmoothWheelScroll(x: Double, y: Double, deltaX: Double, deltaY: Double) {
        val steps = 4
        val weights = doubleArrayOf(0.20, 0.35, 0.28, 0.17)
        val rng = ThreadLocalRandom.current()
        for (i in 0 until steps) {
            val w = weights[i]
            val params = JSONObject()
                .put("type", "mouseWheel")
                .put("x", x)
                .put("y", y)
                .put("deltaX", deltaX * w)
                .put("deltaY", deltaY * w)
            send("Input.dispatchMouseEvent", params)
            delay(rng.nextLong(18L, 32L))
        }
    }

    suspend fun captureScreenshotBase64(quality: Int = 80): String {
        val params = JSONObject()
            .put("format", "jpeg")
            .put("quality", quality)
        val res = send("Page.captureScreenshot", params)
        return res.optString("data", "")
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { socket.close() }
        pending.values.forEach { it.cancel() }
        pending.clear()
        runCatching { onClosed?.invoke() }
    }
}

/**
 * Per-tab DevTools connection registry for [com.jarvisai.assistant.browser.BrowserSessionManager].
 */
object BrowserCdp {
    private const val TAG = "BrowserCdp"
    private val sessions = ConcurrentHashMap<String, CdpSession>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val failedAt = ConcurrentHashMap<String, Long>()

    fun isAttached(tabId: String): Boolean = sessions[tabId]?.closed == false

    suspend fun session(tab: com.jarvisai.assistant.browser.BrowserTab): CdpSession? {
        sessions[tab.id]?.let { if (!it.closed) return it else sessions.remove(tab.id, it) }
        if (com.jarvisai.assistant.browser.BrowserIdentity.isGoogleSignInUrl(tab.url)) return null
        failedAt[tab.id]?.let { if (System.currentTimeMillis() - it < 10_000L) return null }
        return locks.getOrPut(tab.id) { Mutex() }.withLock {
            sessions[tab.id]?.takeIf { !it.closed }?.let { return@withLock it }
            val opened = runCatching { connectTab(tab) }
                .onFailure { Log.w(TAG, "DevTools unavailable for tab ${tab.id}: ${it.message}") }
                .getOrNull()
            if (opened == null) failedAt[tab.id] = System.currentTimeMillis() else failedAt.remove(tab.id)
            if (opened == null && sessions.isEmpty()) com.jarvisai.assistant.browser.WebDebug.drop("cdp")
            opened
        }
    }

    private suspend fun connectTab(tab: com.jarvisai.assistant.browser.BrowserTab): CdpSession? {
        val manager = com.jarvisai.assistant.browser.BrowserSessionManager.instance
        withContext(Dispatchers.Main) { com.jarvisai.assistant.browser.WebDebug.hold("cdp") }
        val markerExpr = "try{Object.defineProperty(window,'__antigemTabId',{value:${JSONObject.quote(tab.id)},configurable:true,writable:true,enumerable:false});}catch(e){window.__antigemTabId=${JSONObject.quote(tab.id)};}true"
        repeat(2) {
            manager.evalJs(tab.id, markerExpr).getOrElse { return null }
            val currentUrl = withContext(Dispatchers.Main) { tab.webView?.url.orEmpty() }
            val claimed = sessions.values.filter { !it.closed }.map { it.targetId }.toSet()
            val found = withContext(Dispatchers.IO) {
                val list = CdpSession.listTargets()
                val pages = (0 until list.length()).map { list.getJSONObject(it) }
                    .filter { it.optString("type") == "page" && it.optString("id") !in claimed }
                    .sortedBy { if (it.optString("url") == currentUrl) 0 else 1 }
                for (target in pages) {
                    val session = runCatching { CdpSession.open(target.getString("id")) }.getOrNull() ?: continue
                    val marker = runCatching {
                        session.send(
                            "Runtime.evaluate",
                            JSONObject().put("expression", "window.__antigemTabId").put("returnByValue", true),
                            2500L
                        ).optJSONObject("result")?.optString("value")
                    }.getOrNull()
                    if (marker == tab.id) return@withContext session
                    session.close()
                }
                null
            }
            if (found != null) {
                found.onClosed = {
                    sessions.remove(tab.id, found)
                    if (sessions.isEmpty()) com.jarvisai.assistant.browser.WebDebug.drop("cdp")
                }
                sessions[tab.id] = found
                return found
            }
            delay(80L)
        }
        return null
    }

    fun release(tabId: String) {
        sessions.remove(tabId)?.close()
        failedAt.remove(tabId)
        if (sessions.isEmpty()) com.jarvisai.assistant.browser.WebDebug.drop("cdp")
    }

    fun releaseAll() {
        val all = sessions.keys.toList()
        all.forEach { sessions.remove(it)?.close() }
        failedAt.clear()
        com.jarvisai.assistant.browser.WebDebug.drop("cdp")
    }

    fun releaseThen(tabId: String, then: () -> Unit) {
        val session = sessions.remove(tabId)
        if (session == null) {
            then()
        } else {
            thread(name = "cdp-release", isDaemon = true) {
                runCatching { session.close() }
                if (sessions.isEmpty()) com.jarvisai.assistant.browser.WebDebug.drop("cdp")
                android.os.Handler(android.os.Looper.getMainLooper()).post(then)
            }
        }
    }
}
