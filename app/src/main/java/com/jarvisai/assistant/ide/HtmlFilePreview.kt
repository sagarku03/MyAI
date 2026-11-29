package com.jarvisai.assistant.ide

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.viewinterop.AndroidView
import com.jarvisai.assistant.ui.components.BlockSite
import com.jarvisai.assistant.ui.components.DiskSite
import com.jarvisai.assistant.ui.components.siteError
import java.io.ByteArrayInputStream

/** The files the IDE preview toggle renders as a live interactive web page. */
internal val HTML_PREVIEW_EXTS = setOf("html", "htm")

@Composable
internal fun HtmlFilePreview(path: String, html: String, modifier: Modifier = Modifier) {
    val origin = remember(path) {
        "https://h" + Integer.toHexString(path.hashCode()) + Integer.toHexString(path.length) + ".antigravity.local/"
    }
    val site: BlockSite? = remember(path) { if (path.startsWith("/")) DiskSite(path) else null }
    val entry = path.substringAfterLast('/')
    val pageKey = "$path:${html.hashCode()}:${html.length}"
    var generation by remember { mutableIntStateOf(0) }

    key(generation) {
        AndroidView(
            factory = { ctx -> newPreviewWebView(ctx) { generation++ } },
            update = { view ->
                val client = view.tag as? HtmlPreviewClient
                if (client != null) {
                    client.origin = origin
                    client.site = site
                    client.entry = entry
                    client.html = html
                    if (client.pageKey != pageKey) {
                        client.pageKey = pageKey
                        if (site != null) view.loadUrl(origin + Uri.encode(entry))
                        else view.loadDataWithBaseURL(origin, html, "text/html", "UTF-8", null)
                    }
                }
            },
            onRelease = { it.destroy() },
            modifier = modifier.clipToBounds()
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun newPreviewWebView(ctx: android.content.Context, onGone: () -> Unit): WebView = WebView(ctx).apply {
    overScrollMode = View.OVER_SCROLL_NEVER
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        loadWithOverviewMode = true
        useWideViewPort = true
        builtInZoomControls = true
        displayZoomControls = false
        allowFileAccess = false
        cacheMode = WebSettings.LOAD_NO_CACHE
    }
    webChromeClient = WebChromeClient()
    val client = HtmlPreviewClient(onGone)
    webViewClient = client
    tag = client
}

private class HtmlPreviewClient(private val onGone: () -> Unit) : WebViewClient() {
    @Volatile var origin: String = ""
    @Volatile var site: BlockSite? = null
    @Volatile var entry: String = ""
    @Volatile var html: String = ""
    var pageKey: String? = null

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (!request.url.toString().startsWith(origin)) return null
        val s = site ?: return null
        val path = (request.url.path ?: "").removePrefix("/")
        if (path.isEmpty() || path == entry) {
            return WebResourceResponse(
                "text/html",
                "UTF-8",
                200,
                "OK",
                mapOf("Cache-Control" to "no-store"),
                ByteArrayInputStream(html.toByteArray(Charsets.UTF_8))
            )
        }
        return runCatching { s.serve(path, request) }.getOrElse { siteError(500, it.message ?: "Error") }
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) return false
        val url = request.url
        if (url.toString().startsWith(origin)) return false
        val scheme = url.scheme?.lowercase()
        if (request.hasGesture() && (scheme == "http" || scheme == "https")) {
            runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        return true
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onGone()
        return true
    }
}
