package com.jarvisai.assistant.browser.mcp

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.MimeTypeMap
import android.webkit.WebView
import com.jarvisai.assistant.browser.BrowserAutomationController
import com.jarvisai.assistant.browser.BrowserIdentity
import com.jarvisai.assistant.browser.BrowserJsDialogType
import com.jarvisai.assistant.browser.BrowserSessionManager
import com.jarvisai.assistant.browser.BrowserTab
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full 17-tool Browser MCP implementation with 4-pillar architecture:
 * 1. Speed Engine: Single-inject v11 `page-agent.js` fast path (zero 60KB re-parse per call),
 *    per-tab persistent `BrowserCdp.session(tab)` with backoff, DOM-interactive page readiness,
 *    and off-Main-Thread JPEG/Base64/file screenshot pipeline.
 * 2. Full-Control Accuracy Engine: Tab-verified CDP target binding, unified visualViewport coordinate
 *    math, `coveredBy` / `coveredByRef` overlay detection, real top-level `await` in `browser_eval_js`,
 *    direct `elForRef` file upload support, and rich post-action focus/scroll delta reporting.
 * 3. Human-Like Interaction Engine: Bezier curved pointer approach, inner-box organic micro-jitter,
 *    natural 52-96ms click/tap hold with realistic touch pressure/radius, S-curve eased touch drags,
 *    smooth multi-step wheel scrolling, and human-cadence per-character keystrokes.
 * 4. Stealth & Anti-Bot Hardening: Non-enumerable helper globals, native `fetch`/`XHR` `toString()`,
 *    dynamic WebView Chromium version sync, document-start `navigator.webdriver` & `window.chrome`
 *    hardening, on-demand `WebDebug`, and zero `inputmode="none"` DOM mutation footprint.
 */
object BrowserMcp {
    private const val TAG = "BrowserMcp"
    private const val PAGE_AGENT_VERSION = 11

    const val INSTRUCTIONS =
        "Controls the app's built-in browser (Android WebView tabs) like a person would. " +
        "ALWAYS browse interactively inside the browser rather than using bash/python/curl to scrape URLs and jump straight to a final link. " +
        "Look, then act: for any multi-step task (such as searching and playing a video on YouTube or filling forms), " +
        "first call browser_lock (locked=true) so the user's touches, keyboard, and zoom stay out of your way on every tab you use or open; " +
        "open the site's homepage or entry page with browser_open_url (e.g. https://m.youtube.com), " +
        "find elements with browser_find or inspect the page with browser_read_page to get refs (like ref_12), " +
        "and act on refs like a real person using browser_computer (left_click, type, key, scroll, hover, wait) or browser_form_input. " +
        "Group predictable steps into one browser_batch call (e.g. click search button, type query, press Enter, wait, then read results). " +
        "Read the results in the browser, click the matching video or link directly on the page, wait and verify it loaded/started playing, " +
        "and call browser_lock with locked=false (without tab_id) when finished to release control back to the user. " +
        "Take a screenshot (browser_computer action=screenshot) whenever you need to see the page; coordinates are pixels in the latest screenshot. " +
        "Read articles with browser_get_page_text. Refs stay valid until the page changes. Never click file inputs: use browser_upload_file. " +
        "If a page opens an alert/confirm/prompt, answer it with browser_handle_dialog. " +
        "Pass action_summary (2-5 clear plain words like \"Searching MC Stan on YouTube\" or \"Opening video\") on every action so the user can follow along. " +
        "If REA website analysis is enabled and cannot connect, call browser_rea_connect first. " +
        "Omit tab_id to use the active tab; browser_list_tabs lists all tabs."

    private var cachedPageAgentScript: String? = null

    private data class LastScreenshotFrame(
        val bitmap: Bitmap,
        val imageWidth: Int,
        val imageHeight: Int,
        val viewportWidthCss: Double,
        val viewportHeightCss: Double,
        val savedPath: String
    )

    private const val PREFS_NAME = "agentra_browser_mcp_prefs"
    private const val KEY_AUTOMATION_HALTED = "automation_halted_by_user"
    private const val KEY_LAST_TURN_ACTIVE = "last_ai_turn_active"

    private val lastScreenshots = ConcurrentHashMap<String, LastScreenshotFrame>()
    private val userUnlockedTabs = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var agentLockAllTabs = false
    @Volatile
    private var automationHaltedCache: Boolean? = null

    private fun getPrefs(context: Context?): android.content.SharedPreferences? {
        val appCtx = context?.applicationContext ?: BrowserSessionManager.instance.appContext ?: return null
        return runCatching { appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()
    }

    fun isAutomationHalted(context: Context? = BrowserSessionManager.instance.appContext): Boolean {
        automationHaltedCache?.let { return it }
        val stored = getPrefs(context)?.getBoolean(KEY_AUTOMATION_HALTED, false) ?: false
        automationHaltedCache = stored
        return stored
    }

    /**
     * Checks on cold process launch whether automation was halted by the user OR an AI turn was
     * interrupted by closing/killing the app, and if so latches halt mode and unlocks everything.
     * Returns true when lingering background cascades on the local hub should also be cancelled.
     */
    fun checkAndHaltOrphanedAutomationOnColdStart(context: Context): Boolean {
        val prefs = getPrefs(context)
        val wasHalted = prefs?.getBoolean(KEY_AUTOMATION_HALTED, false) == true
        val hadUnfinishedTurn = prefs?.getBoolean(KEY_LAST_TURN_ACTIVE, false) == true
        if (wasHalted || hadUnfinishedTurn) {
            haltAutomationByUser(context, reason = "App restarted after interrupted session")
            return true
        }
        return false
    }

    fun markTurnActiveState(context: Context? = BrowserSessionManager.instance.appContext, active: Boolean) {
        getPrefs(context)?.edit()?.putBoolean(KEY_LAST_TURN_ACTIVE, active)?.apply()
    }

    /**
     * Immediately halts all AI browser control, persists the halted state across app restarts,
     * unlocks every tab, clears overlays/banners/locks, and rejects any subsequent MCP calls
     * until [resumeAutomationForNewTurn] is called by a fresh user prompt.
     */
    fun haltAutomationByUser(
        context: Context? = BrowserSessionManager.instance.appContext,
        reason: String = "Stopped by user"
    ) {
        automationHaltedCache = true
        getPrefs(context)?.edit()
            ?.putBoolean(KEY_AUTOMATION_HALTED, true)
            ?.putBoolean(KEY_LAST_TURN_ACTIVE, false)
            ?.apply()
        agentLockAllTabs = false
        userUnlockedTabs.clear()
        BrowserCdp.releaseAll()
        BrowserAgentIndicatorState.clearAll()
        BrowserAutomationController.unlockAllTabs()
        BrowserSessionManager.instance.clearAllAgentControl()
        Log.i(TAG, "Browser automation halted ($reason)")
    }

    /**
     * Halts browser automation immediately and asynchronously cancels all running cascades
     * on the local `agy --hub` daemon so background subagents stop immediately.
     */
    fun haltAutomationAndCancelHub(
        context: Context? = BrowserSessionManager.instance.appContext,
        reason: String = "Stopped by user"
    ) {
        haltAutomationByUser(context, reason)
        val appCtx = context?.applicationContext ?: BrowserSessionManager.instance.appContext
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            val hubUrl = if (appCtx != null) {
                com.jarvisai.assistant.data.remote.JarvisHubConfig.getLanguageServiceUrl(appCtx)
            } else {
                com.jarvisai.assistant.terminal.LocalEnvironmentManager.getHubBaseUrl()
            }
            runCatching {
                com.jarvisai.assistant.data.remote.AntigravityApiService.cancelAllRunningCascadesOnHub(hubUrl)
            }
        }
    }

    /**
     * Re-enables browser automation when the user explicitly sends a new prompt or starts a new turn.
     */
    fun resumeAutomationForNewTurn(context: Context? = BrowserSessionManager.instance.appContext) {
        automationHaltedCache = false
        userUnlockedTabs.clear()
        getPrefs(context)?.edit()
            ?.putBoolean(KEY_AUTOMATION_HALTED, false)
            ?.putBoolean(KEY_LAST_TURN_ACTIVE, true)
            ?.apply()
    }

    fun onUserUnlocked(tabId: String, context: Context? = BrowserSessionManager.instance.appContext) {
        if (tabId.isNotBlank()) {
            userUnlockedTabs.add(tabId)
        }
        haltAutomationByUser(context, reason = "User tapped Unlock in browser")
    }

    private fun prop(type: String, description: String, enumVals: List<String>? = null): JSONObject =
        JSONObject().apply {
            put("type", type)
            put("description", description)
            if (enumVals != null) put("enum", JSONArray(enumVals))
        }

    private fun numberPair(description: String, size: Int = 2): JSONObject =
        JSONObject().apply {
            put("type", "array")
            put("items", JSONObject().put("type", "number"))
            put("minItems", size)
            put("maxItems", size)
            put("description", description)
        }

    private fun toolDef(
        name: String,
        description: String,
        required: List<String>,
        vararg props: Pair<String, JSONObject>
    ): JSONObject {
        val properties = JSONObject()
        props.forEach { (k, v) -> properties.put(k, v) }
        val schema = JSONObject().apply {
            put("type", "object")
            put("properties", properties)
            if (required.isNotEmpty()) put("required", JSONArray(required))
        }
        return JSONObject().apply {
            put("name", name)
            put("description", description)
            put("parameters", schema)
            put("inputSchema", schema)
        }
    }

    fun getToolDefinitions(): JSONArray {
        val tabId = "tab_id" to prop("string", "Target tab id (default: active tab). See browser_list_tabs.")
        val summaryProp = "action_summary" to prop("string", "Short plain-English caption shown beside the live cursor (e.g. \"Opening search results\")")

        return JSONArray().apply {
            put(toolDef(
                "browser_list_tabs",
                "List the in-app browser's tabs: id, URL, title, which is active, loading state, open dialogs, and view mode.",
                emptyList()
            ))
            put(toolDef(
                "browser_rea_connect",
                "Switch on the DevTools bridge REA's website tools connect to (http://127.0.0.1:9222). It switches itself off after 10 minutes without use, so call this first when REA's website tools can't connect. Works only while website analysis with REA is on in Settings -> REA -> Websites.",
                emptyList()
            ))
            put(toolDef(
                "browser_open_url",
                "Open a URL in the in-app browser (including http://localhost:PORT previews) and wait for it to load, or navigate tab history (\"back\", \"forward\", \"reload\"). Opens in the active tab unless new_tab=true or tab_id is given.",
                listOf("url"),
                "url" to prop("string", "URL (https://..., localhost:5173, or search words), or \"back\", \"forward\", \"reload\""),
                "new_tab" to prop("boolean", "Open in a brand-new tab instead of navigating the active tab (default false)"),
                "mode" to prop("string", "Optional view mode for this tab: mobile or desktop", listOf("mobile", "desktop")),
                tabId,
                summaryProp
            ))
            put(toolDef(
                "browser_switch_tab",
                "Show this tab in the browser (make it the active tab).",
                listOf("tab_id"),
                "tab_id" to prop("string", "Tab id to activate")
            ))
            put(toolDef(
                "browser_close_tab",
                "Close a tab in the in-app browser.",
                listOf("tab_id"),
                "tab_id" to prop("string", "Tab id to close")
            ))
            put(toolDef(
                "browser_set_view_mode",
                "Switch a tab between mobile and desktop view mode (updates User-Agent and viewport and reloads).",
                emptyList(),
                tabId,
                "mode" to prop("string", "View mode: mobile or desktop", listOf("mobile", "desktop")),
                "desktop_mode" to prop("boolean", "true for desktop, false for mobile")
            ))
            put(toolDef(
                "browser_read_page",
                "Read the page as an indented tree of its elements: role, name, state and value, each with a ref (e.g. ref_12) that browser_computer, browser_form_input and browser_upload_file accept. Short text blocks appear as one line. filter=\"interactive\" lists only what you can click or type into (much smaller). Controls outside the visible area are marked (off-screen); acting on a ref scrolls to it. Refs stay the same for an element until the page changes. Output is cut at max_chars; use ref_id to read one part of a big page.",
                emptyList(),
                tabId,
                "filter" to prop("string", "all (default) or interactive", listOf("all", "interactive")),
                "depth" to prop("integer", "Maximum tree depth (default 25)"),
                "ref_id" to prop("string", "Read only this element and what is inside it"),
                "max_chars" to prop("integer", "Maximum characters returned (default 50000)"),
                summaryProp
            ))
            put(toolDef(
                "browser_find",
                "Find elements by what they are or what they say, e.g. \"search box\", \"Add to cart button\", \"price of the blue shirt\", \"email field\". Returns up to 20 matches, best first, each with a ref to act on. Cheaper than reading the whole page.",
                listOf("query"),
                tabId,
                "query" to prop("string", "What to look for, in plain words"),
                summaryProp
            ))
            put(toolDef(
                "browser_get_page_text",
                "Read the page's main text as plain text (the article or main content when the page has one): articles, docs, search results, messages. Has no refs; use browser_find or browser_read_page to act on things. Says when part of the text is hidden (collapsed sections, tabs); include_hidden=true reads that too.",
                emptyList(),
                tabId,
                "max_chars" to prop("integer", "Maximum characters returned (default 50000)"),
                "include_hidden" to prop("boolean", "Also read hidden text: collapsed sections, inactive tabs, closed menus (default false)"),
                summaryProp
            ))
            put(toolDef(
                "browser_computer",
                "Use the mouse and keyboard on a tab, and take screenshots. Input is real (trusted) input, like a person's. Target elements by ref (from browser_find / browser_read_page; preferred, it scrolls the element into view) or by coordinate: [x, y] pixels in the latest screenshot of this tab (take one first). Click the centre of elements. Each action reports what it hit, what element has focus, and whether the page navigated.\n" +
                    "Actions:\n" +
                    "* screenshot: see the visible part of the page (sets the coordinate frame for this tab and saves a local image path)\n" +
                    "* left_click / double_click / triple_click / right_click: click ref or coordinate (modifiers like \"ctrl\" or \"shift\" optional)\n" +
                    "* hover: move the mouse over ref or coordinate (menus, tooltips)\n" +
                    "* left_click_drag: drag from start_coordinate to coordinate\n" +
                    "* type: type text into the focused text field (click it first, or pass ref; \\n presses Enter)\n" +
                    "* key: press keys, space-separated: \"Enter\", \"Tab\", \"Escape\", \"Backspace\", \"ArrowDown\", \"ctrl+a\", \"shift+Tab\"; repeat for many presses\n" +
                    "* scroll: scroll_direction up/down/left/right by scroll_amount wheel ticks (default 3) at coordinate (default: page centre); returns scroll progress and optional screenshot\n" +
                    "* scroll_to: scroll ref into view\n" +
                    "* zoom: closer look at region [x0, y0, x1, y1] of the latest screenshot (coordinates stay in the full screenshot's frame)\n" +
                    "* wait: wait up to duration seconds (max 10) for the page to change, or pass text/selector to return as soon as that text or CSS selector appears",
                listOf("action"),
                tabId,
                "action" to prop("string", "What to do", listOf(
                    "screenshot", "left_click", "right_click", "double_click", "triple_click",
                    "hover", "left_click_drag", "type", "key", "scroll", "scroll_to", "zoom", "wait"
                )),
                "ref" to prop("string", "Element ref, e.g. ref_12 (clicks, hover, type, scroll_to)"),
                "coordinate" to numberPair("[x, y] in pixels of the latest screenshot (clicks, hover, scroll; drag end point)"),
                "start_coordinate" to numberPair("[x, y] where left_click_drag starts"),
                "text" to prop("string", "Text to type (type), keys to press (key), or text to wait for (wait)"),
                "selector" to prop("string", "Optional CSS selector to wait for when action=\"wait\""),
                "modifiers" to prop("string", "Keys held during a click: ctrl, shift, alt, meta; combine with + (e.g. \"ctrl+shift\")"),
                "repeat" to prop("integer", "key: press the sequence this many times (1-100, default 1)"),
                "scroll_direction" to prop("string", "scroll direction", listOf("up", "down", "left", "right")),
                "scroll_amount" to prop("integer", "scroll: wheel ticks, 1-10 (default 3)"),
                "include_screenshot" to prop("boolean", "scroll: capture a screenshot after scrolling (default true standalone, false inside batch)"),
                "region" to numberPair("zoom: [x0, y0, x1, y1] rectangle in pixels of the latest screenshot", 4),
                "duration" to prop("number", "wait: seconds, up to 10"),
                "scale" to prop("number", "screenshot/zoom: 0.1-1 to get a smaller image (fewer tokens); coordinates still use the full-size frame"),
                summaryProp
            ))
            put(toolDef(
                "browser_form_input",
                "Set a form field by ref, the way frameworks like React expect: text, number, date and time fields and textareas (value replaces the content), <select> dropdowns (option text or value; a list for multi-selects), checkboxes and switches (true/false; never clicks twice), radio buttons (true), and contenteditable editors. For custom dropdowns, click them with browser_computer instead.",
                listOf("ref", "value"),
                tabId,
                "ref" to prop("string", "Field ref from browser_find / browser_read_page"),
                "value" to JSONObject()
                    .put("description", "New value: string, number, boolean, or a list of options for a multi-select")
                    .put("type", JSONArray(listOf("string", "number", "boolean", "array"))),
                summaryProp
            ))
            put(toolDef(
                "browser_eval_js",
                "Run JavaScript in the page and get the value of the last expression (top-level await works; values come back as JSON). For reading data or debugging; prefer browser_computer and browser_form_input for acting, which behave like a real user.",
                listOf("script"),
                tabId,
                "script" to prop("string", "JavaScript to run, e.g. document.querySelectorAll('li').length or await fetch('/api').then(r => r.json())"),
                summaryProp
            ))
            put(toolDef(
                "browser_get_console_logs",
                "Read the tab's console messages (console.log/warn/error and uncaught errors), oldest first. Use pattern to filter.",
                emptyList(),
                tabId,
                "pattern" to prop("string", "Regular expression (case-insensitive) the message must match"),
                "only_errors" to prop("boolean", "Only errors"),
                "level" to prop("string", "Only this level", listOf("ALL", "ERROR", "WARN", "LOG", "INFO", "DEBUG")),
                "limit" to prop("integer", "Return the newest N messages, listed oldest first (default 100, max 300)"),
                "clear" to prop("boolean", "Clear the messages after reading, so the next read shows only new ones")
            ))
            put(toolDef(
                "browser_read_network",
                "List the tab's network requests (documents, XHR/fetch, scripts, images...) with method, status, type, size and time. Recording starts the first time the browser MCP uses the tab, so reload the page to see its initial requests.",
                emptyList(),
                tabId,
                "url_pattern" to prop("string", "Only URLs containing this text (e.g. /api/)"),
                "only_failed" to prop("boolean", "Only failed requests and HTTP errors (status >= 400)"),
                "limit" to prop("integer", "Return the newest N requests, listed oldest first (default 100, max 500)"),
                "clear" to prop("boolean", "Clear the list after reading")
            ))
            put(toolDef(
                "browser_upload_file",
                "Upload local files to the page like a person picking them in a file dialog: give the ref of the upload button, its label or the file input (hidden inputs work), or omit it when the page has a single file input. Supports DataTransfer injection for hidden inputs and drag-and-drop areas (up to 25 MiB). Check the page afterwards to confirm the site accepted them.",
                listOf("file_paths"),
                tabId,
                "file_paths" to JSONObject()
                    .put("type", "array")
                    .put("items", JSONObject().put("type", "string"))
                    .put("description", "1-20 local files: absolute, ~/... or relative to workspace"),
                "ref" to prop("string", "Ref of the upload button, its label or the file input"),
                "selector" to prop("string", "Instead of ref: CSS selector of the upload element"),
                "method" to prop("string", "auto (default): file chooser, else in-page fallback; chooser: only file chooser; drop: build files in page", listOf("auto", "chooser", "drop")),
                "timeout_seconds" to prop("integer", "How long to wait for the page to open its file chooser (1-30, default 10)"),
                summaryProp
            ))
            put(toolDef(
                "browser_lock",
                "Take or give back control of the browser for your task. locked=true (default) turns on the agent lock: the tab (tab_id, or the active tab) is locked now, and so is every tab you use or open while it is on. On locked tabs the user's touches are blocked so pages behave consistently; the user sees an Unlock button and can take over a tab at any time. locked=false without tab_id turns the lock off and releases every locked tab: do this when your task is done. Recommended for any task of several steps.",
                emptyList(),
                "tab_id" to prop("string", "Lock: the tab to lock now (default: active tab). Unlock: release only this tab (default: all)"),
                "locked" to prop("boolean", "true to lock (default), false to unlock"),
                summaryProp
            ))
            put(toolDef(
                "browser_handle_dialog",
                "Answer the JavaScript alert, confirm or prompt (or \"Leave this page?\") a page opened. While one is open every page is paused. accept=true presses OK (or Leave), accept=false presses Cancel (or Stay). browser_list_tabs shows open dialogs.",
                listOf("accept"),
                "tab_id" to prop("string", "Tab with the dialog; omit for the one that has it"),
                "accept" to prop("boolean", "true for OK / Leave, false for Cancel / Stay"),
                "prompt_text" to prop("string", "For a prompt: the text to answer with (default: the page's suggested text)")
            ))
            put(toolDef(
                "browser_batch",
                "Run several browser tool calls in one round trip, in order, stopping at the first error. Use it whenever you can predict two or more steps, e.g. click a field, type, press Enter, then screenshot. Each item is {\"name\": tool name, \"input\": that tool's arguments}. Coordinates inside a batch refer to the screenshot taken before the batch. Results and images come back in order. Batches cannot be nested.",
                listOf("actions"),
                "actions" to JSONObject()
                    .put("type", "array")
                    .put("minItems", 1)
                    .put("description", "Tool calls to run in order")
                    .put("items", JSONObject()
                        .put("type", "object")
                        .put("properties", JSONObject()
                            .put("name", prop("string", "Tool name, e.g. browser_computer"))
                            .put("input", JSONObject().put("type", "object").put("description", "The tool's arguments")))
                        .put("required", JSONArray(listOf("name", "input"))))
            ))
        }
    }

    private fun readPageAgentScript(context: Context): String? {
        cachedPageAgentScript?.let { return it }
        return runCatching {
            context.assets.open("browser-mcp/page-agent.js").bufferedReader().use { it.readText() }
        }.onSuccess { cachedPageAgentScript = it }.getOrNull()
    }

    /**
     * Fast check-before-inject: only sends the 60KB `page-agent.js` payload when `window.__antigemAgent`
     * is not yet present or has an older version on the current document.
     */
    private suspend fun ensurePageAgentInjected(context: Context, webView: WebView?) {
        if (webView == null) return
        if (BrowserIdentity.isGoogleSignInUrl(webView.url)) return
        val alreadyLoaded = evalJsRaw(
            webView,
            "(function(){return !!(window.__antigemAgent && window.__antigemAgent.version === $PAGE_AGENT_VERSION);})()",
            timeoutMs = 1500L
        )
        if (alreadyLoaded == "true") return
        val script = readPageAgentScript(context) ?: return
        val injected = CompletableDeferred<Boolean>()
        webView.evaluateJavascript(script) { injected.complete(true) }
        withTimeoutOrNull(3000L) { injected.await() }
    }

    private suspend fun evalJsRaw(webView: WebView?, js: String, timeoutMs: Long = 10_000L): String {
        if (webView == null) return ""
        val deferred = CompletableDeferred<String>()
        webView.evaluateJavascript(js) { raw ->
            val unquoted = if (raw != null && raw.startsWith("\"") && raw.endsWith("\"")) {
                runCatching { JSONTokener(raw).nextValue().toString() }.getOrElse {
                    raw.removePrefix("\"").removeSuffix("\"").replace("\\\"", "\"").replace("\\n", "\n")
                }
            } else {
                raw ?: ""
            }
            deferred.complete(unquoted)
        }
        return withTimeoutOrNull(timeoutMs) { deferred.await() } ?: ""
    }

    /**
     * Single-round-trip fast path: executes [callExpr] directly if `window.__antigemAgent` (v11) is already
     * loaded in the frame, and only injects the 60KB `page-agent.js` script on a cache miss (`__NEED_INJECT__`).
     */
    private suspend fun callPageAgentJson(context: Context, webView: WebView?, callExpr: String): JSONObject {
        if (webView == null) return JSONObject().put("ok", false).put("error", "WebView unavailable")
        if (BrowserIdentity.isGoogleSignInUrl(webView.url)) {
            return JSONObject().put("ok", false).put("error", "Script injection disabled on Google Sign-In page")
        }
        val probeJs = "(function(){ try { var a = window.__antigemAgent; if(!a || a.version !== $PAGE_AGENT_VERSION) return '__NEED_INJECT__'; var r = a.$callExpr; return JSON.stringify(r == null ? {} : r); } catch(e){ return JSON.stringify({ok:false,error:String(e && e.message || e)}); } })()"
        var raw = evalJsRaw(webView, probeJs)
        if (raw == "__NEED_INJECT__" || raw.isBlank()) {
            val script = readPageAgentScript(context)
            if (script != null) {
                val injected = CompletableDeferred<Boolean>()
                webView.evaluateJavascript(script) { injected.complete(true) }
                withTimeoutOrNull(3000L) { injected.await() }
            }
            raw = evalJsRaw(
                webView,
                "(function(){ try { if(!window.__antigemAgent) return JSON.stringify({ok:false,error:'page-agent not loaded'}); var r = window.__antigemAgent.$callExpr; return JSON.stringify(r == null ? {} : r); } catch(e){ return JSON.stringify({ok:false,error:String(e && e.message || e)}); } })()"
            )
        }
        return runCatching { JSONObject(raw) }.getOrElse { JSONObject().put("ok", false).put("error", raw.ifBlank { "empty JS response" }) }
    }

    private fun extractTabId(args: JSONObject): String {
        return args.optString("tab_id", "").ifBlank { args.optString("tabId", "") }.trim()
    }

    private fun extractSummary(args: JSONObject, fallback: String): String {
        val explicit = args.optString("action_summary", "").ifBlank { args.optString("summary", "") }.trim()
        return (explicit.ifBlank { fallback }).take(52)
    }

    private fun resolveTab(manager: BrowserSessionManager, args: JSONObject): BrowserTab? {
        val requested = extractTabId(args)
        return (if (requested.isNotBlank()) manager.getTab(requested) else null)
            ?: manager.getActiveNonHomeTab()
            ?: manager.getActiveTab()
    }

    private fun resolveCoordinates(
        tabId: String,
        args: JSONObject,
        vpWidth: Double,
        vpHeight: Double
    ): Pair<Double, Double>? {
        val coordArr = args.optJSONArray("coordinate")
        if (coordArr != null && coordArr.length() >= 2) {
            val rawX = coordArr.optDouble(0, Double.NaN)
            val rawY = coordArr.optDouble(1, Double.NaN)
            if (!rawX.isNaN() && !rawY.isNaN()) {
                val frame = lastScreenshots[tabId]
                return if (frame != null && frame.imageWidth > 0 && frame.imageHeight > 0 && vpWidth > 0 && vpHeight > 0) {
                    (rawX * vpWidth / frame.imageWidth.toDouble()) to (rawY * vpHeight / frame.imageHeight.toDouble())
                } else {
                    rawX to rawY
                }
            }
        }
        val legacyX = args.optDouble("x", Double.NaN)
        val legacyY = args.optDouble("y", Double.NaN)
        if (!legacyX.isNaN() && !legacyY.isNaN()) {
            return legacyX to legacyY
        }
        return null
    }

    private fun parseModifiersMask(rawModifiers: String): Int {
        if (rawModifiers.isBlank()) return 0
        var mask = 0
        rawModifiers.split("+", ",", " ").map { it.trim().lowercase() }.forEach { token ->
            when (token) {
                "alt", "option" -> mask = mask or BrowserKeys.MODIFIER_ALT
                "ctrl", "control" -> mask = mask or BrowserKeys.MODIFIER_CTRL
                "meta", "cmd", "command", "super" -> mask = mask or BrowserKeys.MODIFIER_META
                "shift" -> mask = mask or BrowserKeys.MODIFIER_SHIFT
            }
        }
        return mask
    }

    private fun showPointerFraction(tab: BrowserTab?, cssX: Double, cssY: Double, vpW: Double, vpH: Double, label: String) {
        val id = tab?.id ?: return
        val w = if (vpW > 1.0) vpW else 390.0
        val h = if (vpH > 1.0) vpH else 800.0
        val fx = (cssX / w).coerceIn(0.02, 0.98)
        val fy = (cssY / h).coerceIn(0.02, 0.98)
        BrowserAgentIndicatorState.moveTo(id, fx, fy, label)
        val density = tab.webView?.resources?.displayMetrics?.density ?: 1f
        BrowserSessionManager.instance.updateAgentStatus(
            active = true,
            summary = label,
            cursor = (cssX.toFloat() * density) to (cssY.toFloat() * density)
        )
    }

    private fun ensureWebViewMeasuredIfNeeded(webView: WebView?) {
        val wv = webView ?: return
        if (wv.width <= 0 || wv.height <= 0) {
            val dm = wv.resources?.displayMetrics
            val w = (dm?.widthPixels ?: 1080).coerceAtLeast(720)
            val h = ((dm?.heightPixels ?: 1920) * 0.85f).toInt().coerceAtLeast(1080)
            wv.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY)
            )
            wv.layout(0, 0, w, h)
        }
    }

    private fun buildFingerEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
        pressure: Float,
        size: Float
    ): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            this.pressure = pressure
            this.size = size
            this.touchMajor = 26f * (0.85f + size)
            this.touchMinor = 21f * (0.85f + size)
        })
        return MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            1,
            props,
            coords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )
    }

    /**
     * Dispatches a human-like finger tap with realistic touch pressure, touchMajor/touchMinor ellipse,
     * subtle micro-drift during contact, and natural 54–94ms press hold duration.
     */
    private suspend fun dispatchTouchTap(webView: WebView?, fx: Double, fy: Double) {
        if (webView == null) return
        ensureWebViewMeasuredIfNeeded(webView)
        if (webView.width <= 0 || webView.height <= 0) return
        val rng = ThreadLocalRandom.current()
        val px = (fx.coerceIn(0.005, 0.995) * webView.width).toFloat()
        val py = (fy.coerceIn(0.005, 0.995) * webView.height).toFloat()
        val pressure = rng.nextDouble(0.62, 0.86).toFloat()
        val size = rng.nextDouble(0.18, 0.28).toFloat()
        val holdMs = rng.nextLong(54L, 94L)
        val downTime = SystemClock.uptimeMillis()

        val down = buildFingerEvent(downTime, downTime, MotionEvent.ACTION_DOWN, px, py, pressure, size)
        val midTime = downTime + holdMs / 2
        val driftX = px + rng.nextDouble(-0.8, 0.8).toFloat()
        val driftY = py + rng.nextDouble(-0.8, 0.8).toFloat()
        val move = buildFingerEvent(downTime, midTime, MotionEvent.ACTION_MOVE, driftX, driftY, pressure * 1.04f, size)
        val up = buildFingerEvent(downTime, downTime + holdMs, MotionEvent.ACTION_UP, driftX, driftY, 0f, size)

        runCatching {
            webView.dispatchTouchEvent(down)
            delay(holdMs / 2)
            webView.dispatchTouchEvent(move)
            delay(holdMs - holdMs / 2)
            webView.dispatchTouchEvent(up)
        }
        down.recycle()
        move.recycle()
        up.recycle()
    }

    /**
     * Dispatches a smooth human swipe/drag along an ease-in-out S-curve with subtle natural arc
     * and realistic finger pressure/size instead of a geometric straight line.
     */
    private suspend fun dispatchTouchDrag(
        webView: WebView?,
        fx0: Double,
        fy0: Double,
        fx1: Double,
        fy1: Double,
        steps: Int = 14
    ) {
        if (webView == null) return
        ensureWebViewMeasuredIfNeeded(webView)
        if (webView.width <= 0 || webView.height <= 0) return
        val rng = ThreadLocalRandom.current()
        val x0 = (fx0.coerceIn(0.01, 0.99) * webView.width).toFloat()
        val y0 = (fy0.coerceIn(0.01, 0.99) * webView.height).toFloat()
        val x1 = (fx1.coerceIn(0.01, 0.99) * webView.width).toFloat()
        val y1 = (fy1.coerceIn(0.01, 0.99) * webView.height).toFloat()
        val arcX = rng.nextDouble(-10.0, 10.0).toFloat()
        val arcY = rng.nextDouble(-8.0, 8.0).toFloat()
        val basePressure = rng.nextDouble(0.65, 0.85).toFloat()
        val baseSize = rng.nextDouble(0.19, 0.27).toFloat()

        val downTime = SystemClock.uptimeMillis()
        val down = buildFingerEvent(downTime, downTime, MotionEvent.ACTION_DOWN, x0, y0, basePressure, baseSize)
        runCatching { webView.dispatchTouchEvent(down) }
        down.recycle()

        for (i in 1..steps) {
            delay(rng.nextLong(13L, 22L))
            val rawT = i.toFloat() / steps.toFloat()
            // Smoothstep ease-in-out curve: 3t^2 - 2t^3
            val t = rawT * rawT * (3f - 2f * rawT)
            val bell = 4f * rawT * (1f - rawT)
            val cx = x0 + (x1 - x0) * t + arcX * bell
            val cy = y0 + (y1 - y0) * t + arcY * bell
            val move = buildFingerEvent(
                downTime,
                SystemClock.uptimeMillis(),
                MotionEvent.ACTION_MOVE,
                cx,
                cy,
                (basePressure + 0.08f * bell).coerceAtMost(1f),
                baseSize
            )
            runCatching { webView.dispatchTouchEvent(move) }
            move.recycle()
        }
        delay(rng.nextLong(14L, 26L))
        val up = buildFingerEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x1, y1, 0f, baseSize)
        runCatching { webView.dispatchTouchEvent(up) }
        up.recycle()
    }

    /**
     * Captures a tab screenshot and offloads bitmap scaling, JPEG compression, Base64 encoding,
     * and disk persistence to background threads (`Dispatchers.Default` / `Dispatchers.IO`) so
     * the UI thread never stutters. Falls back to per-tab CDP `Page.captureScreenshot` if needed.
     */
    private suspend fun captureTabScreenshot(
        context: Context,
        manager: BrowserSessionManager,
        tab: BrowserTab?,
        scale: Double = 1.0,
        cropRegion: JSONArray? = null
    ): JSONObject {
        val targetTab = tab ?: return JSONObject().put("error", "No active webpage loaded to capture screenshot")
        val vp = callPageAgentJson(context, targetTab.webView, "viewport()")
        val vpW = vp.optDouble("w", 390.0).takeIf { it > 0 } ?: 390.0
        val vpH = vp.optDouble("h", 800.0).takeIf { it > 0 } ?: 800.0

        val rawBitmap = if (cropRegion != null) {
            lastScreenshots[targetTab.id]?.bitmap ?: manager.captureScreenshot(targetTab.id).getOrNull()
        } else {
            manager.captureScreenshot(targetTab.id).getOrNull()
        }

        if (rawBitmap == null) {
            val cdpB64 = runCatching {
                BrowserCdp.session(targetTab)?.captureScreenshotBase64(quality = 78).orEmpty()
            }.getOrDefault("")
            if (cdpB64.isBlank()) {
                return JSONObject().put("error", "Failed to capture screenshot: WebView has no active frame")
            }
            val savedFile = withContext(Dispatchers.IO) { saveBase64Capture(context, cdpB64) }
            return JSONObject()
                .put("tab_id", targetTab.id)
                .put("url", targetTab.url)
                .put("title", targetTab.title)
                .put("saved_path", savedFile?.absolutePath.orEmpty())
                .put("image_base64", cdpB64)
        }

        data class EncodedCapture(
            val finalBitmap: Bitmap,
            val outW: Int,
            val outH: Int,
            val b64: String,
            val savedPath: String
        )

        val encoded = withContext(Dispatchers.Default) {
            var workingBitmap = rawBitmap
            if (cropRegion != null && cropRegion.length() >= 4) {
                val x0 = cropRegion.optDouble(0, 0.0).roundToInt().coerceIn(0, rawBitmap.width - 1)
                val y0 = cropRegion.optDouble(1, 0.0).roundToInt().coerceIn(0, rawBitmap.height - 1)
                val x1 = cropRegion.optDouble(2, rawBitmap.width.toDouble()).roundToInt().coerceIn(x0 + 1, rawBitmap.width)
                val y1 = cropRegion.optDouble(3, rawBitmap.height.toDouble()).roundToInt().coerceIn(y0 + 1, rawBitmap.height)
                workingBitmap = Bitmap.createBitmap(rawBitmap, x0, y0, max(1, x1 - x0), max(1, y1 - y0))
            }

            val clampedScale = scale.coerceIn(0.15, 1.0)
            val maxDim = 1280
            val baseRatio = min(1.0, maxDim.toDouble() / max(workingBitmap.width, workingBitmap.height).toDouble())
            val finalRatio = baseRatio * clampedScale
            val outW = max(1, (workingBitmap.width * finalRatio).roundToInt())
            val outH = max(1, (workingBitmap.height * finalRatio).roundToInt())
            val finalBitmap = if (outW != workingBitmap.width || outH != workingBitmap.height) {
                Bitmap.createScaledBitmap(workingBitmap, outW, outH, true)
            } else {
                workingBitmap
            }

            val baos = ByteArrayOutputStream()
            finalBitmap.compress(Bitmap.CompressFormat.JPEG, 78, baos)
            val jpegBytes = baos.toByteArray()
            val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
            val savedFile = withContext(Dispatchers.IO) { saveBytesCapture(context, jpegBytes) }
            EncodedCapture(finalBitmap, outW, outH, b64, savedFile?.absolutePath.orEmpty())
        }

        if (cropRegion == null) {
            lastScreenshots[targetTab.id] = LastScreenshotFrame(
                bitmap = encoded.finalBitmap,
                imageWidth = encoded.outW,
                imageHeight = encoded.outH,
                viewportWidthCss = vpW,
                viewportHeightCss = vpH,
                savedPath = encoded.savedPath
            )
        }

        return JSONObject()
            .put("tab_id", targetTab.id)
            .put("url", targetTab.url)
            .put("title", targetTab.title)
            .put("width", encoded.outW)
            .put("height", encoded.outH)
            .put("saved_path", encoded.savedPath)
            .put("text", "Screenshot captured (${encoded.outW}x${encoded.outH}) of ${targetTab.title.ifBlank { targetTab.url }}. Local path: ${encoded.savedPath}")
            .put("image_base64", encoded.b64)
    }

    private fun saveBytesCapture(context: Context, bytes: ByteArray): File? {
        return runCatching {
            val dir = File(context.filesDir, "browser_captures").apply { mkdirs() }
            val existing = dir.listFiles()?.sortedByDescending { it.lastModified() }.orEmpty()
            if (existing.size > 40) {
                existing.drop(40).forEach { runCatching { it.delete() } }
            }
            val file = File(dir, "media_${System.currentTimeMillis()}.jpg")
            FileOutputStream(file).use { it.write(bytes) }
            file
        }.getOrNull()
    }

    private fun saveBase64Capture(context: Context, b64: String): File? {
        return runCatching {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            saveBytesCapture(context, bytes)
        }.getOrNull()
    }

    /**
     * Appends compact post-action focus & page telemetry (`focused`, `focused_ref`, `focused_editable`)
     * so the AI knows immediately if an input was focused or changed without needing an extra
     * `browser_read_page` turn.
     */
    private suspend fun attachFocusSnapshot(context: Context, tab: BrowserTab, target: JSONObject): JSONObject {
        val fi = callPageAgentJson(context, tab.webView, "focusInfo()")
        if (fi.optBoolean("ok", false)) {
            val desc = fi.optString("desc", "")
            val fRef = fi.optString("ref", "")
            val editable = fi.optBoolean("editable", false)
            if (desc.isNotBlank()) target.put("focused", desc)
            if (fRef.isNotBlank()) target.put("focused_ref", fRef)
            target.put("focused_editable", editable)
        }
        return target
    }

    suspend fun executeTool(context: Context, name: String, args: JSONObject): JSONObject = withContext(Dispatchers.Main) {
        val manager = BrowserSessionManager.instance
        manager.init(context.applicationContext)

        if (isAutomationHalted(context)) {
            val isUnlockCall = name == "browser_lock" && !args.optBoolean("locked", true)
            if (isUnlockCall) {
                agentLockAllTabs = false
                BrowserAutomationController.unlockAllTabs()
                manager.clearAllAgentControl()
                return@withContext JSONObject()
                    .put("status", "unlocked")
                    .put("locked", false)
                    .put("text", "Browser control is already released.")
            }
            manager.setTouchLocked(false)
            return@withContext JSONObject()
                .put("error", "Browser automation was stopped by the user. Stop immediately and do not control the browser until the user sends a new request.")
                .put("stopped_by_user", true)
                .put("status", "stopped")
        }

        val resolvedActiveTab = resolveTab(manager, args)
        val tabId = resolvedActiveTab?.id.orEmpty()

        val initialLabel = extractSummary(
            args,
            when (name) {
                "browser_open_url" -> {
                    val raw = args.optString("url", "").trim()
                    when (raw.lowercase()) {
                        "back" -> "Going back"
                        "forward" -> "Going forward"
                        "reload" -> "Reloading"
                        else -> {
                            val host = runCatching {
                                android.net.Uri.parse(BrowserSessionManager.normalizeUrl(raw)).host?.removePrefix("www.")
                            }.getOrNull()
                            "Opening ${(host ?: raw.ifBlank { "page" }).take(28)}"
                        }
                    }
                }
                "browser_read_page" -> "Reading the page"
                "browser_find" -> "Looking for \"${args.optString("query", args.optString("description", "")).take(26)}\""
                "browser_get_page_text" -> "Reading page text"
                "browser_form_input" -> "Filling form field"
                "browser_eval_js" -> "Running a script"
                "browser_get_console_logs" -> "Reading console logs"
                "browser_read_network" -> "Checking network requests"
                "browser_upload_file" -> "Uploading file"
                "browser_handle_dialog" -> "Answering page dialog"
                "browser_set_view_mode" -> "Switching view mode"
                "browser_switch_tab" -> "Switching tab"
                "browser_close_tab" -> "Closing tab"
                "browser_lock" -> if (args.optBoolean("locked", true)) "Taking control" else "Done"
                "browser_batch" -> "Working in browser"
                "browser_computer" -> {
                    when (args.optString("action", "").trim().lowercase()) {
                        "screenshot" -> "Taking screenshot"
                        "wait" -> "Waiting for page"
                        "scroll", "scroll_to" -> "Scrolling page"
                        "type" -> "Typing text"
                        "key" -> "Pressing key"
                        "hover" -> "Moving pointer"
                        else -> "Interacting with page"
                    }
                }
                else -> "Working in browser"
            }
        )

        if (name != "browser_list_tabs" && name != "browser_lock" && name != "browser_batch" && name != "browser_rea_connect") {
            manager.updateAgentStatus(active = true, summary = initialLabel)
            if (tabId.isNotBlank()) {
                BrowserAgentIndicatorState.activity(tabId, initialLabel)
                BrowserAutomationController.markBusy(tabId)
                if (agentLockAllTabs && resolvedActiveTab?.aiLocked == false && !userUnlockedTabs.contains(tabId)) {
                    BrowserAutomationController.lockTab(tabId)
                    manager.setTouchLocked(true)
                }
            }
        }

        try {
            val dialogTab = manager.listTabs().firstOrNull { it.activeJsDialog != null }
            if (dialogTab != null && name != "browser_handle_dialog" && name != "browser_list_tabs" && name != "browser_lock" && name != "browser_rea_connect") {
                val dlg = dialogTab.activeJsDialog!!
                return@withContext JSONObject()
                    .put("error", "Tab ${dialogTab.id} has an open JavaScript ${dlg.type.name.lowercase()} dialog: \"${dlg.message}\". Call browser_handle_dialog first.")
                    .put("tab_id", dialogTab.id)
                    .put("dialog_type", dlg.type.name.lowercase())
            }

            when (name) {
                "browser_rea_connect" -> {
                    val ctx = context ?: BrowserSessionManager.instance.appContext
                        ?: return@withContext JSONObject().put("error", "Browser context unavailable")
                    if (!com.jarvisai.assistant.data.rea.ReaManager.isWebEnabled(ctx)) {
                        JSONObject()
                            .put("connected", false)
                            .put("text", "Website analysis with REA is off in Agentra (Settings -> REA -> Websites): ask the user to turn it on.")
                    } else {
                        com.jarvisai.assistant.data.rea.ReaWebBridge.start(ctx)
                        val st = com.jarvisai.assistant.data.rea.ReaWebBridge.state.value
                        JSONObject()
                            .put("connected", st.running)
                            .put("endpoint", st.endpoint)
                            .put("text", if (st.running) "The DevTools bridge for REA is on at ${st.endpoint}." else "Could not start it: ${st.error}")
                    }
                }
                "browser_list_tabs" -> {
                    val activeId = manager.getActiveTab()?.id
                    val array = JSONArray()
                    val lines = StringBuilder()
                    manager.listTabs().forEach { t ->
                        val dlg = t.activeJsDialog
                        array.put(JSONObject().apply {
                            put("tab_id", t.id)
                            put("id", t.id)
                            put("url", t.url)
                            put("title", t.title)
                            put("active", t.id == activeId)
                            put("is_home_page", t.isHomePage)
                            put("view_mode", if (t.desktopMode) "desktop" else "mobile")
                            put("locked", t.aiLocked)
                            if (dlg != null) {
                                put("dialog", JSONObject().put("type", dlg.type.name.lowercase()).put("message", dlg.message))
                            }
                        })
                        val activeMark = if (t.id == activeId) " [active]" else ""
                        val modeMark = if (t.desktopMode) " [desktop]" else " [mobile]"
                        val lockMark = if (t.aiLocked) " [locked]" else ""
                        val dlgMark = if (dlg != null) " [DIALOG: ${dlg.type.name.lowercase()}]" else ""
                        lines.appendLine("- ${t.id}$activeMark$modeMark$lockMark$dlgMark: ${t.title.ifBlank { "Untitled" }} (${t.url})")
                    }
                    JSONObject()
                        .put("active_tab_id", activeId.orEmpty())
                        .put("count", array.length())
                        .put("tabs", array)
                        .put("text", lines.toString().ifBlank { "No open browser tabs." })
                }

                "browser_open_url" -> {
                    val url = args.optString("url", "https://www.google.com").trim()
                    val newTab = args.optBoolean("new_tab", false)
                    val requestedId = extractTabId(args).ifBlank { null }
                    val requestedDesktop: Boolean? = when {
                        args.has("mode") -> args.optString("mode", "").equals("desktop", ignoreCase = true)
                        args.has("desktop_mode") -> args.optBoolean("desktop_mode")
                        else -> null
                    }
                    val tab = when (url.lowercase()) {
                        "back", "forward", "reload" -> {
                            val target = resolvedActiveTab?.takeIf { !it.isHomePage && it.webView != null }
                                ?: return@withContext JSONObject().put("error", "No active webpage tab for '$url'")
                            val moved = when (url.lowercase()) {
                                "back" -> manager.goBackTab(target.id)
                                "forward" -> manager.goForwardTab(target.id)
                                else -> manager.reloadTab(target.id)
                            }
                            if (!moved) {
                                return@withContext JSONObject().put("error", "This tab has no ${if (url.equals("back", true)) "earlier" else "later"} page in its history.")
                            }
                            target
                        }
                        else -> {
                            val existingMode = requestedId?.let { manager.getTab(it)?.desktopMode }
                                ?: resolvedActiveTab?.desktopMode
                                ?: false
                            manager.openAgentUrl(
                                rawUrl = url,
                                newTab = newTab,
                                tabId = requestedId,
                                desktopMode = requestedDesktop ?: existingMode
                            )
                        }
                    }
                    if (agentLockAllTabs && !userUnlockedTabs.contains(tab.id)) {
                        BrowserAutomationController.lockTab(tab.id)
                        manager.setTouchLocked(true)
                    }
                    BrowserAgentIndicatorState.activity(tab.id, initialLabel)
                    manager.awaitTabReady(tab.id, timeoutMs = 7_500L)
                    ensurePageAgentInjected(context, tab.webView)
                    val actualUrl = tab.webView?.url?.takeIf { it.isNotBlank() } ?: tab.url.ifBlank { url }
                    val actualTitle = tab.webView?.title?.takeIf { it.isNotBlank() } ?: tab.title
                    tab.url = actualUrl
                    if (actualTitle.isNotBlank()) tab.title = actualTitle
                    JSONObject()
                        .put("status", "success")
                        .put("tab_id", tab.id)
                        .put("tabId", tab.id)
                        .put("url", actualUrl)
                        .put("title", actualTitle)
                        .put("visibleInAppBrowser", true)
                }

                "browser_switch_tab" -> {
                    val targetId = extractTabId(args)
                    val switched = manager.switchTab(targetId)
                    JSONObject().put("switched", switched).put("tab_id", targetId)
                }

                "browser_close_tab" -> {
                    val targetId = extractTabId(args)
                    lastScreenshots.remove(targetId)
                    BrowserAgentIndicatorState.clear(targetId)
                    BrowserCdp.release(targetId)
                    manager.closeTab(targetId)
                    JSONObject().put("closed", true).put("tab_id", targetId)
                }

                "browser_set_view_mode" -> {
                    val targetId = extractTabId(args).ifBlank { tabId }
                    val isDesktop = when {
                        args.has("desktop_mode") -> args.optBoolean("desktop_mode", false)
                        args.has("mode") -> args.optString("mode", "mobile").equals("desktop", ignoreCase = true)
                        else -> !(manager.getTab(targetId)?.desktopMode ?: false)
                    }
                    manager.setDesktopMode(targetId, isDesktop)
                    manager.awaitTabReady(targetId, timeoutMs = 4_000L)
                    JSONObject()
                        .put("success", true)
                        .put("tab_id", targetId)
                        .put("mode", if (isDesktop) "desktop" else "mobile")
                        .put("desktop_mode", isDesktop)
                }

                "browser_read_page" -> {
                    val tab = resolvedActiveTab?.takeIf { !it.isHomePage && it.webView != null }
                        ?: manager.openAgentUrl("https://www.google.com").also {
                            manager.awaitTabReady(it.id, timeoutMs = 5_000L)
                        }
                    BrowserAgentIndicatorState.activity(tab.id, extractSummary(args, "Reading the page"))
                    val filter = args.optString("filter", "all").let { if (it == "interactive") "interactive" else "all" }
                    val depth = args.optInt("depth", 25).coerceIn(1, 50)
                    val refId = args.optString("ref_id", "").trim()
                    val maxChars = args.optInt("max_chars", 50000).coerceIn(500, 200000)
                    val opts = JSONObject()
                        .put("filter", filter)
                        .put("depth", depth)
                        .put("maxChars", maxChars)
                        .apply { if (refId.isNotBlank()) put("refId", refId) }
                    val res = callPageAgentJson(context, tab.webView, "tree($opts)")
                    if (res.optBoolean("ok", false)) {
                        JSONObject()
                            .put("tab_id", tab.id)
                            .put("url", tab.url)
                            .put("title", tab.title)
                            .put("tree", res.optString("tree", res.optString("text", "")))
                    } else {
                        JSONObject()
                            .put("tab_id", tab.id)
                            .put("url", tab.url)
                            .put("error", res.optString("error", "Failed to read page tree"))
                    }
                }

                "browser_find" -> {
                    val query = args.optString("query", "").ifBlank { args.optString("description", "") }.trim()
                    if (query.isBlank()) {
                        return@withContext JSONObject().put("error", "Missing required parameter: query")
                    }
                    val tab = resolvedActiveTab?.takeIf { !it.isHomePage && it.webView != null }
                        ?: return@withContext JSONObject().put("error", "No active browser tab")
                    BrowserAgentIndicatorState.activity(tab.id, extractSummary(args, "Looking for \"$query\""))
                    val res = callPageAgentJson(context, tab.webView, "find(${JSONObject.quote(query)})")
                    if (res.optBoolean("ok", false)) {
                        JSONObject()
                            .put("tab_id", tab.id)
                            .put("query", query)
                            .put("matches", res.optString("text", res.opt("matches")?.toString().orEmpty()))
                    } else {
                        JSONObject()
                            .put("tab_id", tab.id)
                            .put("query", query)
                            .put("error", res.optString("error", "No matching elements found"))
                    }
                }

                "browser_get_page_text" -> {
                    val tab = resolvedActiveTab?.takeIf { !it.isHomePage && it.webView != null }
                        ?: return@withContext JSONObject().put("error", "No active browser tab")
                    BrowserAgentIndicatorState.activity(tab.id, extractSummary(args, "Reading page text"))
                    val maxChars = args.optInt("max_chars", 50000).coerceIn(500, 400000)
                    val includeHidden = args.optBoolean("include_hidden", false)
                    val res = callPageAgentJson(context, tab.webView, "pageText($maxChars, $includeHidden)")
                    if (res.optBoolean("ok", false)) {
                        JSONObject()
                            .put("tab_id", tab.id)
                            .put("url", tab.url)
                            .put("title", tab.title)
                            .put("text", res.optString("text", ""))
                    } else {
                        JSONObject()
                            .put("tab_id", tab.id)
                            .put("error", res.optString("error", "No readable text on page"))
                    }
                }

                "browser_form_input" -> {
                    val ref = args.optString("ref", "").trim()
                    if (ref.isBlank()) return@withContext JSONObject().put("error", "Missing ref")
                    val tab = resolvedActiveTab?.takeIf { !it.isHomePage && it.webView != null }
                        ?: return@withContext JSONObject().put("error", "No active browser tab")
                    val valueObj = args.opt("value")
                    val label = extractSummary(args, "Filling $ref")
                    // Single JS call: resolve returns vw and vh directly, avoiding a second viewport() round-trip
                    val resolvedPt = callPageAgentJson(context, tab.webView, "resolve(${JSONObject.quote(ref)}, true)")
                    if (resolvedPt.optBoolean("ok", false)) {
                        showPointerFraction(
                            tab,
                            resolvedPt.optDouble("x", 180.0),
                            resolvedPt.optDouble("y", 240.0),
                            resolvedPt.optDouble("vw", 390.0),
                            resolvedPt.optDouble("vh", 800.0),
                            label
                        )
                    } else {
                        BrowserAgentIndicatorState.activity(tab.id, label)
                    }
                    val jsVal = when (valueObj) {
                        is Boolean -> valueObj.toString()
                        is Number -> valueObj.toString()
                        is JSONArray -> valueObj.toString()
                        else -> JSONObject.quote(valueObj?.toString().orEmpty())
                    }
                    val res = callPageAgentJson(context, tab.webView, "formInput(${JSONObject.quote(ref)}, $jsVal)")
                    if (res.optBoolean("ok", false)) {
                        val out = JSONObject()
                            .put("status", "success")
                            .put("tab_id", tab.id)
                            .put("ref", ref)
                            .put("result", res.optString("text", "Updated $ref"))
                        attachFocusSnapshot(context, tab, out)
                    } else {
                        JSONObject()
                            .put("error", res.optString("error", "Failed to fill $ref"))
                            .put("tab_id", tab.id)
                    }
                }

                "browser_computer" -> executeComputerAction(context, manager, resolvedActiveTab, args)

                "browser_eval_js" -> {
                    val script = args.optString("script", "").ifBlank { args.optString("text", "") }
                    if (script.isBlank()) return@withContext JSONObject().put("error", "Missing script")
                    val tab = resolvedActiveTab?.takeIf { it.webView != null }
                        ?: return@withContext JSONObject().put("error", "No active browser tab")
                    BrowserAgentIndicatorState.activity(tab.id, extractSummary(args, "Running a script"))
                    evaluateTabJsAsync(tab, script)
                }

                "browser_get_console_logs" -> {
                    val tab = resolvedActiveTab ?: return@withContext JSONObject().put("error", "No active browser tab")
                    val pattern = args.optString("pattern", "").trim()
                    val onlyErrors = args.optBoolean("only_errors", false)
                    val level = args.optString("level", "ALL").uppercase()
                    val limit = args.optInt("limit", 100).coerceIn(1, 300)
                    val clear = args.optBoolean("clear", false)

                    val regex = if (pattern.isNotBlank()) runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull() else null
                    val filtered = tab.snapshotConsoleLogs().filter { line ->
                        val errMatch = !onlyErrors || line.contains("[ERROR]", ignoreCase = true)
                        val lvlMatch = level == "ALL" || line.contains("[$level]", ignoreCase = true)
                        val patMatch = regex == null || regex.containsMatchIn(line)
                        errMatch && lvlMatch && patMatch
                    }.takeLast(limit)

                    if (clear) {
                        synchronized(tab.consoleLogs) { tab.consoleLogs.clear() }
                    }
                    JSONObject()
                        .put("tab_id", tab.id)
                        .put("url", tab.url)
                        .put("title", tab.title)
                        .put("count", filtered.size)
                        .put("logs", JSONArray(filtered))
                }

                "browser_read_network" -> {
                    val tab = resolvedActiveTab?.takeIf { !it.isHomePage && it.webView != null }
                        ?: return@withContext JSONObject().put("error", "No active browser tab")
                    ensurePageAgentInjected(context, tab.webView)
                    val urlPattern = args.optString("url_pattern", "")
                    val onlyFailed = args.optBoolean("only_failed", false)
                    val limit = args.optInt("limit", 100).coerceIn(1, 500)
                    val clear = args.optBoolean("clear", false)
                    val raw = evalJsRaw(
                        tab.webView,
                        "window.__agentraNet ? JSON.stringify(window.__agentraNet.read(${JSONObject.quote(urlPattern)}, $onlyFailed, $limit, $clear)) : '[]'"
                    )
                    val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
                    JSONObject()
                        .put("tab_id", tab.id)
                        .put("url", tab.url)
                        .put("count", arr.length())
                        .put("requests", arr)
                }

                "browser_upload_file" -> {
                    val tab = resolvedActiveTab?.takeIf { !it.isHomePage && it.webView != null }
                        ?: return@withContext JSONObject().put("error", "No active browser tab")
                    val paths = mutableListOf<String>()
                    args.optJSONArray("file_paths")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            arr.optString(i).trim().takeIf { it.isNotBlank() }?.let { paths.add(it) }
                        }
                    }
                    args.optString("filePath", "").trim().takeIf { it.isNotBlank() }?.let { paths.add(it) }
                    if (paths.isEmpty()) return@withContext JSONObject().put("error", "Missing file_paths")

                    ensurePageAgentInjected(context, tab.webView)
                    val payloadArr = withContext(Dispatchers.IO) {
                        val arr = JSONArray()
                        val homeDir = context.filesDir
                        for (rawPath in paths.take(20)) {
                            val f = when {
                                rawPath.startsWith("~/") -> File(homeDir, rawPath.removePrefix("~/"))
                                rawPath.startsWith("/") -> File(rawPath)
                                else -> File(homeDir, rawPath)
                            }
                            if (!f.exists() || !f.canRead()) {
                                return@withContext Result.failure<JSONArray>(IllegalArgumentException("File not found or unreadable: $rawPath"))
                            }
                            if (f.length() > 25L * 1024L * 1024L) {
                                return@withContext Result.failure<JSONArray>(IllegalArgumentException("File exceeds 25 MiB limit: ${f.name}"))
                            }
                            val ext = f.extension.lowercase()
                            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
                            val b64 = Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
                            arr.put(
                                JSONObject()
                                    .put("name", f.name)
                                    .put("mime", mime)
                                    .put("base64", b64)
                            )
                        }
                        Result.success(arr)
                    }.getOrElse { err ->
                        return@withContext JSONObject().put("error", err.message ?: "File read failed")
                    }

                    val ref = args.optString("ref", "")
                    val selector = args.optString("selector", "")
                    BrowserAgentIndicatorState.activity(tab.id, extractSummary(args, "Uploading ${paths.size} file(s)"))
                    val raw = evalJsRaw(
                        tab.webView,
                        "window.__agentraUpload ? JSON.stringify(window.__agentraUpload(${JSONObject.quote(ref)}, ${JSONObject.quote(selector)}, $payloadArr)) : JSON.stringify({ok:false,error:'upload helper unavailable'})"
                    )
                    val parsed = runCatching { JSONObject(raw) }.getOrElse { JSONObject().put("ok", false).put("error", raw) }
                    if (parsed.optBoolean("ok", false)) {
                        JSONObject()
                            .put("status", "uploaded")
                            .put("tab_id", tab.id)
                            .put("method", parsed.optString("method", "input"))
                            .put("count", parsed.optInt("count", paths.size))
                    } else {
                        JSONObject().put("error", parsed.optString("error", "File upload failed"))
                    }
                }

                "browser_lock" -> {
                    val locked = args.optBoolean("locked", true)
                    val explicitTabId = extractTabId(args)
                    val label = extractSummary(args, if (locked) "Taking control" else "Done")
                    if (locked) {
                        agentLockAllTabs = true
                        val targetId = explicitTabId.ifBlank { tabId }
                        if (targetId.isNotBlank()) {
                            userUnlockedTabs.remove(targetId)
                            BrowserAutomationController.lockTab(targetId)
                            BrowserAgentIndicatorState.activity(targetId, label)
                        }
                        manager.setTouchLocked(true)
                        JSONObject()
                            .put("status", "locked")
                            .put("locked", true)
                            .put("tab_id", targetId)
                            .put("text", "Agent lock on. Browser control locked on tab $targetId. User touches, keyboard, and zoom are locked until browser_lock(locked=false).")
                    } else {
                        if (explicitTabId.isBlank()) {
                            agentLockAllTabs = false
                            userUnlockedTabs.clear()
                            manager.listTabs().forEach {
                                BrowserAutomationController.unlockAll(it.id)
                                BrowserAgentIndicatorState.activity(it.id, label)
                            }
                            manager.setTouchLocked(false)
                            JSONObject()
                                .put("status", "unlocked")
                                .put("locked", false)
                                .put("text", "Agent lock off. Released browser control on all tabs. The user can use the browser again.")
                        } else {
                            BrowserAutomationController.unlockTab(explicitTabId)
                            BrowserAgentIndicatorState.activity(explicitTabId, label)
                            val anyStillLocked = manager.listTabs().any { it.aiLocked }
                            manager.setTouchLocked(anyStillLocked)
                            JSONObject()
                                .put("status", "unlocked")
                                .put("locked", false)
                                .put("tab_id", explicitTabId)
                                .put("text", "Released browser control on tab $explicitTabId.")
                        }
                    }
                }

                "browser_handle_dialog" -> {
                    val accept = args.optBoolean("accept", true)
                    val promptText = args.optString("prompt_text", "")
                    val explicitTabId = extractTabId(args)
                    val target = (if (explicitTabId.isNotBlank()) manager.getTab(explicitTabId) else null)
                        ?: manager.listTabs().firstOrNull { it.activeJsDialog != null }
                    val dialog = target?.activeJsDialog
                        ?: return@withContext JSONObject().put("error", "No open JavaScript dialog found")
                    val dlgType = dialog.type
                    val dlgMsg = dialog.message
                    if (accept) {
                        val reply = if (dlgType == BrowserJsDialogType.PROMPT) {
                            promptText.ifBlank { dialog.defaultPromptValue.orEmpty() }
                        } else null
                        dialog.onConfirm(reply)
                    } else {
                        dialog.onCancel()
                    }
                    target.activeJsDialog = null
                    JSONObject()
                        .put("status", "handled")
                        .put("tab_id", target.id)
                        .put("dialog_type", dlgType.name.lowercase())
                        .put("message", dlgMsg)
                        .put("accepted", accept)
                }

                "browser_batch" -> {
                    val actions = args.optJSONArray("actions") ?: args.optJSONArray("steps") ?: JSONArray()
                    if (actions.length() == 0) {
                        return@withContext JSONObject().put("error", "browser_batch requires a non-empty actions array")
                    }
                    val results = JSONArray()
                    val collectedImages = JSONArray()
                    var stoppedWithError = false
                    for (i in 0 until actions.length()) {
                        val item = actions.optJSONObject(i) ?: continue
                        val stepTool = item.optString("name", item.optString("tool", "")).trim()
                        if (stepTool.isBlank() || stepTool == "browser_batch") continue
                        val rawInput = item.optJSONObject("input")
                            ?: item.optJSONObject("arguments")
                            ?: item.optJSONObject("args")
                            ?: item
                        val stepInput = JSONObject(rawInput.toString())
                        // Inside a batch, skip automatic mid-batch scroll screenshots unless it's the final step
                        // or caller explicitly asked for include_screenshot=true
                        if (stepTool == "browser_computer" &&
                            stepInput.optString("action", "").equals("scroll", ignoreCase = true) &&
                            i < actions.length() - 1 &&
                            !stepInput.has("include_screenshot")
                        ) {
                            stepInput.put("include_screenshot", false)
                        }
                        val stepRes = executeTool(context, stepTool, stepInput)
                        val stepImg = stepRes.optString("image_base64", "").trim()
                        if (stepImg.isNotBlank()) {
                            collectedImages.put(stepImg)
                            val copyWithoutB64 = JSONObject(stepRes.toString()).apply {
                                remove("image_base64")
                                put("image_attached", true)
                            }
                            results.put(JSONObject().put("step", i + 1).put("name", stepTool).put("result", copyWithoutB64))
                        } else {
                            results.put(JSONObject().put("step", i + 1).put("name", stepTool).put("result", stepRes))
                        }
                        if (stepRes.has("error")) {
                            stoppedWithError = true
                            break
                        }
                    }
                    JSONObject().apply {
                        put("status", if (stoppedWithError) "stopped_on_error" else "success")
                        put("completed_steps", results.length())
                        put("results", results)
                        if (collectedImages.length() > 0) {
                            put("images", collectedImages)
                        }
                    }
                }

                else -> JSONObject().put("error", "Unknown browser tool: $name")
            }
        } finally {
            manager.scheduleAgentIdleClear(4500L)
        }
    }

    /**
     * Evaluates arbitrary JavaScript with full support for top-level `await` and Promises:
     * 1. Uses per-tab CDP `Runtime.evaluate` with `awaitPromise: true` when attached.
     * 2. Falls back to an async Promise mailbox on `window` so `await fetch(...)` works even without CDP.
     */
    private suspend fun evaluateTabJsAsync(tab: BrowserTab, script: String): JSONObject {
        val asyncWrapped = """
            (async function() {
                try {
                    var __r = await (async function() { return ($script); })();
                    return JSON.stringify({ ok: true, value: __r === undefined ? null : __r });
                } catch (e1) {
                    try {
                        var __r2 = await (async function() { $script })();
                        return JSON.stringify({ ok: true, value: __r2 === undefined ? null : __r2 });
                    } catch (e2) {
                        return JSON.stringify({ ok: false, error: String(e2 && e2.message || e2) });
                    }
                }
            })()
        """.trimIndent()

        // Try CDP Runtime.evaluate(awaitPromise=true) first
        val cdp = BrowserCdp.session(tab)
        if (cdp != null) {
            val cdpResult = runCatching {
                val res = cdp.send(
                    "Runtime.evaluate",
                    JSONObject()
                        .put("expression", asyncWrapped)
                        .put("awaitPromise", true)
                        .put("returnByValue", true),
                    timeoutMs = 10_000L
                )
                res.optJSONObject("result")?.optString("value", "").orEmpty()
            }.getOrDefault("")
            if (cdpResult.isNotBlank()) {
                val parsed = runCatching { JSONObject(cdpResult) }.getOrNull()
                if (parsed != null) {
                    return if (parsed.optBoolean("ok", false)) {
                        JSONObject().put("tab_id", tab.id).put("result", parsed.opt("value") ?: JSONObject.NULL)
                    } else {
                        JSONObject().put("tab_id", tab.id).put("error", parsed.optString("error", "Script failed"))
                    }
                }
            }
        }

        // Fallback: WebView async mailbox supporting top-level await & Promises
        val boxId = "ag_eval_" + UUID.randomUUID().toString().replace("-", "")
        val launchJs = """
            (function() {
                try {
                    if (!window.__agEvalMailbox) {
                        Object.defineProperty(window, '__agEvalMailbox', { value: {}, configurable: true, writable: true, enumerable: false });
                    }
                    window.__agEvalMailbox['$boxId'] = '__PENDING__';
                    $asyncWrapped.then(function(resStr) {
                        window.__agEvalMailbox['$boxId'] = resStr;
                    }, function(err) {
                        window.__agEvalMailbox['$boxId'] = JSON.stringify({ ok: false, error: String(err && err.message || err) });
                    });
                    return 'started';
                } catch (e) {
                    return JSON.stringify({ ok: false, error: String(e && e.message || e) });
                }
            })()
        """.trimIndent()

        val started = evalJsRaw(tab.webView, launchJs, timeoutMs = 3_000L)
        if (started != "started") {
            val errObj = runCatching { JSONObject(started) }.getOrNull()
            return JSONObject().put("tab_id", tab.id).put("error", errObj?.optString("error") ?: started)
        }

        val deadline = SystemClock.elapsedRealtime() + 9_000L
        var rawOut = ""
        while (SystemClock.elapsedRealtime() < deadline) {
            val poll = evalJsRaw(
                tab.webView,
                "(function(){ var m = window.__agEvalMailbox; if(!m) return ''; var v = m['$boxId']; if(v && v !== '__PENDING__'){ delete m['$boxId']; return v; } return '__PENDING__'; })()",
                timeoutMs = 1_500L
            )
            if (poll != "__PENDING__") {
                rawOut = poll
                break
            }
            delay(45L)
        }
        val parsed = runCatching { JSONObject(rawOut) }.getOrNull()
        return if (parsed != null && parsed.optBoolean("ok", false)) {
            JSONObject().put("tab_id", tab.id).put("result", parsed.opt("value") ?: JSONObject.NULL)
        } else {
            JSONObject().put("tab_id", tab.id).put("error", parsed?.optString("error") ?: rawOut.ifBlank { "Async script timed out" })
        }
    }

    private suspend fun executeComputerAction(
        context: Context,
        manager: BrowserSessionManager,
        resolvedActiveTab: BrowserTab?,
        args: JSONObject
    ): JSONObject {
        val action = args.optString("action", "").trim().lowercase()
        val tab = resolvedActiveTab?.takeIf { !it.isHomePage && it.webView != null }

        if (action == "wait") {
            val sec = args.optDouble("duration", 1.5).coerceIn(0.1, 10.0)
            val waitText = args.optString("text", "").trim()
            val waitSelector = args.optString("selector", "").trim()
            val label = extractSummary(
                args,
                when {
                    waitText.isNotBlank() -> "Waiting for \"${waitText.take(22)}\""
                    waitSelector.isNotBlank() -> "Waiting for ${waitSelector.take(22)}"
                    else -> "Waiting ${String.format("%.1f", sec)}s"
                }
            )
            tab?.id?.let { BrowserAgentIndicatorState.activity(it, label) }
            val startMs = SystemClock.elapsedRealtime()
            val maxMs = (sec * 1000.0).toLong()
            if (tab?.webView != null && (waitText.isNotBlank() || waitSelector.isNotBlank())) {
                while (SystemClock.elapsedRealtime() - startMs < maxMs) {
                    val checkJs = """
                        (function() {
                            try {
                                var sel = ${JSONObject.quote(waitSelector)};
                                var txt = ${JSONObject.quote(waitText.lowercase())};
                                if (sel && document.querySelector(sel)) return true;
                                if (txt && document.body && (document.body.innerText || '').toLowerCase().indexOf(txt) >= 0) return true;
                                return false;
                            } catch (e) { return false; }
                        })()
                    """.trimIndent()
                    if (evalJsRaw(tab.webView, checkJs, timeoutMs = 800L) == "true") {
                        val elapsedSec = (SystemClock.elapsedRealtime() - startMs) / 1000.0
                        return JSONObject()
                            .put("status", "condition_met")
                            .put("duration", elapsedSec)
                            .put("tab_id", tab.id)
                    }
                    delay(120L)
                }
            } else {
                delay(maxMs)
            }
            return JSONObject().put("status", "waited").put("duration", sec).put("tab_id", tab?.id.orEmpty())
        }

        if (tab == null) {
            return JSONObject().put("error", "No active webpage loaded. Call browser_open_url first.")
        }

        return when (action) {
            "screenshot" -> {
                val scale = args.optDouble("scale", 1.0)
                BrowserAgentIndicatorState.activity(tab.id, extractSummary(args, "Taking screenshot"))
                captureTabScreenshot(context, manager, tab, scale = scale)
            }

            "zoom" -> {
                val region = args.optJSONArray("region")
                    ?: return JSONObject().put("error", "zoom requires region [x0, y0, x1, y1]")
                val scale = args.optDouble("scale", 1.0)
                BrowserAgentIndicatorState.activity(tab.id, extractSummary(args, "Zooming into region"))
                captureTabScreenshot(context, manager, tab, scale = scale, cropRegion = region)
            }

            "left_click", "double_click", "triple_click", "right_click" -> {
                val ref = args.optString("ref", "").trim()
                val beforeUrl = tab.webView?.url?.takeIf { it.isNotBlank() } ?: tab.url
                var targetX: Double? = null
                var targetY: Double? = null
                var vpW = 390.0
                var vpH = 800.0
                var targetDesc = ref.ifBlank { "page point" }
                var coveredBy = ""
                var coveredByRef = ""

                if (ref.isNotBlank()) {
                    val res = callPageAgentJson(context, tab.webView, "resolve(${JSONObject.quote(ref)}, true)")
                    if (!res.optBoolean("ok", false)) {
                        return JSONObject().put("error", res.optString("error", "Element $ref not found"))
                    }
                    if (res.optBoolean("fileInput", false)) {
                        return JSONObject().put(
                            "error",
                            "Element $ref (${res.optString("desc", "file input")}) opens a file chooser. Use browser_upload_file with ref=\"$ref\" instead of clicking it."
                        )
                    }
                    vpW = res.optDouble("vw", 390.0).takeIf { it > 0 } ?: 390.0
                    vpH = res.optDouble("vh", 800.0).takeIf { it > 0 } ?: 800.0
                    targetX = res.optDouble("x", vpW / 2.0)
                    targetY = res.optDouble("y", vpH / 2.0)
                    targetDesc = res.optString("desc", ref) + res.optString("note", "")
                    coveredBy = res.optString("coveredBy", "")
                    coveredByRef = res.optString("coveredByRef", "")
                } else {
                    val vp = callPageAgentJson(context, tab.webView, "viewport()")
                    vpW = vp.optDouble("w", 390.0).takeIf { it > 0 } ?: 390.0
                    vpH = vp.optDouble("h", 800.0).takeIf { it > 0 } ?: 800.0
                    val pt = resolveCoordinates(tab.id, args, vpW, vpH)
                    if (pt != null) {
                        targetX = pt.first
                        targetY = pt.second
                        val hit = callPageAgentJson(context, tab.webView, "hitTest(${pt.first}, ${pt.second})")
                        if (hit.optBoolean("fileInput", false)) {
                            val hitRef = hit.optString("ref", "")
                            return JSONObject().put(
                                "error",
                                "That point hits a file input (${hit.optString("desc", "")}). Use browser_upload_file${if (hitRef.isNotBlank()) " with ref=\"$hitRef\"" else ""} instead."
                            )
                        }
                        targetDesc = hit.optString("desc", "(${pt.first.toInt()}, ${pt.second.toInt()})")
                    }
                }

                if (targetX == null || targetY == null) {
                    return JSONObject().put("error", "$action requires either ref or coordinate [x, y]")
                }

                val label = extractSummary(args, "Clicking ${targetDesc.take(30)}")
                showPointerFraction(tab, targetX, targetY, vpW, vpH, label)
                BrowserAgentIndicatorState.press(tab.id, true)

                val clickCount = when (action) {
                    "double_click" -> 2
                    "triple_click" -> 3
                    else -> 1
                }
                val isRight = action == "right_click"
                val modifiersMask = parseModifiersMask(args.optString("modifiers", ""))
                val fx = (targetX / vpW).coerceIn(0.01, 0.99)
                val fy = (targetY / vpH).coerceIn(0.01, 0.99)

                var clickedViaCdp = false
                val cdp = BrowserCdp.session(tab)
                if (cdp != null) {
                    runCatching {
                        cdp.dispatchHumanMouseClick(
                            x = targetX,
                            y = targetY,
                            button = if (isRight) "right" else "left",
                            clickCount = clickCount,
                            modifiers = modifiersMask
                        )
                        clickedViaCdp = true
                    }
                }
                if (!clickedViaCdp) {
                    if (isRight) {
                        callPageAgentJson(context, tab.webView, "pointerEvent($targetX, $targetY, 'contextmenu')")
                    } else {
                        repeat(clickCount) { c ->
                            dispatchTouchTap(tab.webView, fx, fy)
                            if (c < clickCount - 1) delay(60L)
                        }
                        if (clickCount == 2) {
                            callPageAgentJson(context, tab.webView, "pointerEvent($targetX, $targetY, 'dblclick')")
                        }
                    }
                }

                BrowserAgentIndicatorState.click(tab.id)
                delay(140L)
                val afterUrl = tab.webView?.url?.takeIf { it.isNotBlank() } ?: tab.url
                val afterTitle = tab.webView?.title?.takeIf { it.isNotBlank() } ?: tab.title
                tab.url = afterUrl
                if (afterTitle.isNotBlank()) tab.title = afterTitle
                val navigated = afterUrl != beforeUrl
                val out = JSONObject()
                    .put("status", "clicked")
                    .put("action", action)
                    .put("tab_id", tab.id)
                    .put("hit", targetDesc)
                    .put("navigated", navigated)
                    .put("url", afterUrl)
                    .put("title", afterTitle)
                if (coveredBy.isNotBlank()) {
                    out.put("covered_by", coveredBy)
                    if (coveredByRef.isNotBlank()) out.put("covered_by_ref", coveredByRef)
                    out.put(
                        "warning",
                        "Target was partially or fully covered by $coveredBy${if (coveredByRef.isNotBlank()) " [$coveredByRef]" else ""}. If the intended action did not happen, dismiss or interact with ${coveredByRef.ifBlank { coveredBy }} first."
                    )
                }
                attachFocusSnapshot(context, tab, out)
            }

            "hover" -> {
                val ref = args.optString("ref", "").trim()
                var vpW = 390.0
                var vpH = 800.0
                val pt = if (ref.isNotBlank()) {
                    val res = callPageAgentJson(context, tab.webView, "resolve(${JSONObject.quote(ref)}, true)")
                    if (res.optBoolean("ok", false)) {
                        vpW = res.optDouble("vw", 390.0).takeIf { it > 0 } ?: 390.0
                        vpH = res.optDouble("vh", 800.0).takeIf { it > 0 } ?: 800.0
                        res.optDouble("x", vpW / 2.0) to res.optDouble("y", vpH / 2.0)
                    } else null
                } else {
                    val vp = callPageAgentJson(context, tab.webView, "viewport()")
                    vpW = vp.optDouble("w", 390.0).takeIf { it > 0 } ?: 390.0
                    vpH = vp.optDouble("h", 800.0).takeIf { it > 0 } ?: 800.0
                    resolveCoordinates(tab.id, args, vpW, vpH)
                } ?: return JSONObject().put("error", "hover requires ref or coordinate")

                val label = extractSummary(args, "Hovering ${ref.ifBlank { "(${pt.first.toInt()}, ${pt.second.toInt()})" }}")
                showPointerFraction(tab, pt.first, pt.second, vpW, vpH, label)
                val cdpHovered = runCatching {
                    BrowserCdp.session(tab)?.let {
                        it.dispatchHumanMouseMove(pt.first, pt.second)
                        true
                    } ?: false
                }.getOrDefault(false)
                if (!cdpHovered) {
                    callPageAgentJson(context, tab.webView, "pointerEvent(${pt.first}, ${pt.second}, 'hover')")
                }
                JSONObject().put("status", "hovered").put("tab_id", tab.id)
            }

            "left_click_drag" -> {
                val startArr = args.optJSONArray("start_coordinate")
                val endArr = args.optJSONArray("coordinate")
                if (startArr == null || endArr == null || startArr.length() < 2 || endArr.length() < 2) {
                    return JSONObject().put("error", "left_click_drag requires start_coordinate and coordinate")
                }
                val vp = callPageAgentJson(context, tab.webView, "viewport()")
                val vpW = vp.optDouble("w", 390.0).takeIf { it > 0 } ?: 390.0
                val vpH = vp.optDouble("h", 800.0).takeIf { it > 0 } ?: 800.0
                val startPt = resolveCoordinates(tab.id, JSONObject().put("coordinate", startArr), vpW, vpH)
                val endPt = resolveCoordinates(tab.id, JSONObject().put("coordinate", endArr), vpW, vpH)
                if (startPt == null || endPt == null) {
                    return JSONObject().put("error", "Invalid drag coordinates")
                }
                val label = extractSummary(args, "Dragging across page")
                showPointerFraction(tab, startPt.first, startPt.second, vpW, vpH, label)
                BrowserAgentIndicatorState.press(tab.id, true)
                dispatchTouchDrag(tab.webView, startPt.first / vpW, startPt.second / vpH, endPt.first / vpW, endPt.second / vpH)
                showPointerFraction(tab, endPt.first, endPt.second, vpW, vpH, label)
                BrowserAgentIndicatorState.press(tab.id, false)
                JSONObject().put("status", "dragged").put("tab_id", tab.id)
            }

            "type" -> {
                val text = args.optString("text", "")
                val ref = args.optString("ref", "").trim()
                val label = extractSummary(args, "Typing \"${text.replace("\n", " ").take(24)}\"")
                BrowserAgentIndicatorState.activity(tab.id, label)

                // If ref is passed to type, focus/click that ref first so human keystrokes go into it
                if (ref.isNotBlank()) {
                    val resPt = callPageAgentJson(context, tab.webView, "resolve(${JSONObject.quote(ref)}, true)")
                    if (resPt.optBoolean("ok", false)) {
                        val rx = resPt.optDouble("x", 180.0)
                        val ry = resPt.optDouble("y", 240.0)
                        val rvw = resPt.optDouble("vw", 390.0).takeIf { it > 0 } ?: 390.0
                        val rvh = resPt.optDouble("vh", 800.0).takeIf { it > 0 } ?: 800.0
                        showPointerFraction(tab, rx, ry, rvw, rvh, label)
                        val cdpClicked = runCatching {
                            BrowserCdp.session(tab)?.let {
                                it.dispatchHumanMouseClick(rx, ry)
                                true
                            } ?: false
                        }.getOrDefault(false)
                        if (!cdpClicked) {
                            dispatchTouchTap(tab.webView, rx / rvw, ry / rvh)
                        }
                        delay(70L)
                    }
                }

                val lines = text.split("\n")
                val cdp = BrowserCdp.session(tab)
                for (idx in lines.indices) {
                    val segment = lines[idx]
                    if (segment.isNotEmpty()) {
                        val cdpSent = if (cdp != null) {
                            runCatching {
                                cdp.dispatchHumanType(segment)
                                true
                            }.getOrDefault(false)
                        } else false
                        if (!cdpSent) {
                            // Human-cadence fallback typing via small micro-chunks so autocomplete listeners fire
                            if (segment.length <= 48) {
                                var pos = 0
                                val rng = ThreadLocalRandom.current()
                                while (pos < segment.length) {
                                    val step = min(rng.nextInt(1, 4), segment.length - pos)
                                    val sub = segment.substring(pos, pos + step)
                                    val ins = callPageAgentJson(context, tab.webView, "insertText(${JSONObject.quote(sub)})")
                                    if (!ins.optBoolean("ok", false)) {
                                        if (ref.isNotBlank()) {
                                            callPageAgentJson(context, tab.webView, "formInput(${JSONObject.quote(ref)}, ${JSONObject.quote(segment)})")
                                            break
                                        }
                                        return JSONObject().put("error", ins.optString("error", "No text field focused. Click a field first."))
                                    }
                                    pos += step
                                    delay(rng.nextLong(16L, 34L))
                                }
                            } else {
                                val ins = callPageAgentJson(context, tab.webView, "insertText(${JSONObject.quote(segment)})")
                                if (!ins.optBoolean("ok", false)) {
                                    if (ref.isNotBlank()) {
                                        callPageAgentJson(context, tab.webView, "formInput(${JSONObject.quote(ref)}, ${JSONObject.quote(segment)})")
                                    } else {
                                        return JSONObject().put("error", ins.optString("error", "No text field focused. Click a field first."))
                                    }
                                }
                            }
                        }
                    }
                    if (idx < lines.lastIndex) {
                        sendSingleKey(tab, "Enter")
                    }
                }
                val out = JSONObject().put("status", "typed").put("tab_id", tab.id).put("text", text)
                attachFocusSnapshot(context, tab, out)
            }

            "key" -> {
                val rawKeys = args.optString("text", "").ifBlank { args.optString("key", "Enter") }.trim()
                val repeat = args.optInt("repeat", 1).coerceIn(1, 100)
                val label = extractSummary(args, "Pressing $rawKeys")
                BrowserAgentIndicatorState.activity(tab.id, label)
                val beforeUrl = tab.webView?.url?.takeIf { it.isNotBlank() } ?: tab.url
                val tokens = rawKeys.split(Regex("\\s+")).filter { it.isNotBlank() }
                val rng = ThreadLocalRandom.current()
                repeat(repeat) {
                    for (token in tokens) {
                        sendSingleKey(tab, token)
                        delay(rng.nextLong(32L, 58L))
                    }
                }
                delay(110L)
                val afterUrl = tab.webView?.url?.takeIf { it.isNotBlank() } ?: tab.url
                tab.url = afterUrl
                val out = JSONObject()
                    .put("status", "key_pressed")
                    .put("tab_id", tab.id)
                    .put("keys", rawKeys)
                    .put("navigated", afterUrl != beforeUrl)
                    .put("url", afterUrl)
                attachFocusSnapshot(context, tab, out)
            }

            "scroll" -> {
                val direction = args.optString("scroll_direction", "down").lowercase()
                val amount = args.optInt("scroll_amount", 3).coerceIn(1, 10)
                val includeScreenshot = args.optBoolean("include_screenshot", true)
                val vp = callPageAgentJson(context, tab.webView, "viewport()")
                val vpW = vp.optDouble("w", 390.0).takeIf { it > 0 } ?: 390.0
                val vpH = vp.optDouble("h", 800.0).takeIf { it > 0 } ?: 800.0
                val pt = resolveCoordinates(tab.id, args, vpW, vpH) ?: (vpW / 2.0 to vpH / 2.0)
                val label = extractSummary(args, "Scrolling $direction")
                showPointerFraction(tab, pt.first, pt.second, vpW, vpH, label)

                // Add subtle human variance (±6%) so scroll distances aren't robotic multiples of 420.0px
                val jitterFactor = ThreadLocalRandom.current().nextDouble(0.94, 1.06)
                val pxStep = amount * 140.0 * jitterFactor
                val dx = when (direction) {
                    "left" -> -pxStep
                    "right" -> pxStep
                    else -> 0.0
                }
                val dy = when (direction) {
                    "up" -> -pxStep
                    "down" -> pxStep
                    else -> 0.0
                }

                // Prefer smooth eased CDP wheel scroll or multi-step JS scroll so lazy-loaders & scroll observers fire
                val cdp = BrowserCdp.session(tab)
                val scrollInfo = if (cdp != null) {
                    runCatching { cdp.dispatchSmoothWheelScroll(pt.first, pt.second, dx, dy) }
                    callPageAgentJson(context, tab.webView, "scrollAt(${pt.first}, ${pt.second}, 0, 0)")
                } else {
                    // 3-step eased scroll so intersection/scroll listeners fire like a real swipe
                    val weights = doubleArrayOf(0.30, 0.45, 0.25)
                    var lastRes = JSONObject()
                    for (w in weights) {
                        lastRes = callPageAgentJson(context, tab.webView, "scrollAt(${pt.first}, ${pt.second}, ${dx * w}, ${dy * w})")
                        delay(24L)
                    }
                    lastRes
                }

                delay(120L)
                val resultObj = if (includeScreenshot) {
                    captureTabScreenshot(context, manager, tab, scale = args.optDouble("scale", 1.0))
                } else {
                    JSONObject()
                        .put("status", "scrolled")
                        .put("tab_id", tab.id)
                        .put("direction", direction)
                }
                resultObj.put("scroll_y", scrollInfo.optInt("scrollY", 0))
                resultObj.put("max_scroll_y", scrollInfo.optInt("maxScrollY", 0))
                resultObj.put("at_top", scrollInfo.optBoolean("atTop", false))
                resultObj.put("at_bottom", scrollInfo.optBoolean("atBottom", false))
                resultObj
            }

            "scroll_to" -> {
                val ref = args.optString("ref", "").trim()
                val label = extractSummary(args, "Scrolling to ${ref.ifBlank { "target" }}")
                BrowserAgentIndicatorState.activity(tab.id, label)
                if (ref.isNotBlank()) {
                    val res = callPageAgentJson(context, tab.webView, "scrollIntoViewRef(${JSONObject.quote(ref)})")
                    if (!res.optBoolean("ok", false)) {
                        return JSONObject().put("error", res.optString("error", "Could not scroll to $ref"))
                    }
                    delay(100L)
                    return JSONObject()
                        .put("status", "scrolled")
                        .put("tab_id", tab.id)
                        .put("ref", ref)
                        .put("target", res.optString("desc", ref))
                } else {
                    val x = args.optDouble("x", 0.0)
                    val y = args.optDouble("y", 500.0)
                    evalJsRaw(tab.webView, "window.scrollTo({left:$x, top:$y, behavior:'smooth'}); 'ok'")
                    delay(120L)
                    return JSONObject().put("status", "scrolled").put("tab_id", tab.id)
                }
            }

            else -> JSONObject().put("error", "Unsupported browser_computer action: $action")
        }
    }

    /**
     * Dispatches a single key or key chord (e.g. `Enter`, `Tab`, `Shift+Tab`, `Escape`, `ArrowDown`, `Backspace`, `Ctrl+A`):
     * 1. First tries per-tab verified CDP `Input.dispatchKeyEvent`.
     * 2. Falls back to real Android `WebView.dispatchKeyEvent(KeyEvent)` + rich DOM semantic handling
     *    so focus traversal (`Tab`), modal dismissal (`Escape`), and autocomplete selection (`ArrowDown`/`Enter`)
     *    work reliably even when CDP is unavailable.
     */
    private suspend fun sendSingleKey(tab: BrowserTab, keyToken: String) {
        val cdpSent = runCatching {
            BrowserCdp.session(tab)?.let { it.dispatchKey(keyToken); true } ?: false
        }.getOrDefault(false)
        if (cdpSent) return

        val chord = BrowserKeys.resolveChord(keyToken)
        val def = chord.keyDef
        val wv = tab.webView

        // Dispatch real Android KeyEvent when keyCode is known
        if (wv != null && def.androidCode != KeyEvent.KEYCODE_UNKNOWN) {
            var metaState = 0
            if ((chord.modifiers and BrowserKeys.MODIFIER_SHIFT) != 0) metaState = metaState or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
            if ((chord.modifiers and BrowserKeys.MODIFIER_CTRL) != 0) metaState = metaState or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            if ((chord.modifiers and BrowserKeys.MODIFIER_ALT) != 0) metaState = metaState or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
            if ((chord.modifiers and BrowserKeys.MODIFIER_META) != 0) metaState = metaState or KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
            val now = SystemClock.uptimeMillis()
            runCatching {
                wv.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, def.androidCode, 0, metaState))
                delay(20L)
                wv.dispatchKeyEvent(KeyEvent(now, now + 20L, KeyEvent.ACTION_UP, def.androidCode, 0, metaState))
            }
        }

        val keyLower = keyToken.lowercase()
        val js = when {
            keyLower == "enter" || keyLower == "return" -> """
                (function(){
                  var el = document.activeElement;
                  if (!el) return;
                  var opts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true };
                  el.dispatchEvent(new KeyboardEvent('keydown', opts));
                  el.dispatchEvent(new KeyboardEvent('keypress', opts));
                  el.dispatchEvent(new KeyboardEvent('keyup', opts));
                  if (el.form && typeof el.form.requestSubmit === 'function') { try { el.form.requestSubmit(); } catch(e){ el.form.submit(); } }
                  else if (el.form) { try { el.form.submit(); } catch(e){} }
                })()
            """.trimIndent()
            keyLower == "tab" || keyLower == "shift+tab" -> {
                val reverse = keyLower.startsWith("shift+")
                """
                (function(){
                  var reverse = $reverse;
                  var active = document.activeElement || document.body;
                  var opts = { key: 'Tab', code: 'Tab', keyCode: 9, which: 9, shiftKey: reverse, bubbles: true, cancelable: true };
                  active.dispatchEvent(new KeyboardEvent('keydown', opts));
                  var focusables = Array.prototype.slice.call(document.querySelectorAll('a[href],button:not([disabled]),input:not([disabled]):not([type=hidden]),select:not([disabled]),textarea:not([disabled]),[tabindex]:not([tabindex="-1"]),[contenteditable=true]')).filter(function(e){ return e.offsetWidth > 0 || e.offsetHeight > 0; });
                  if (focusables.length > 0) {
                    var idx = focusables.indexOf(active);
                    var nextIdx = reverse ? (idx <= 0 ? focusables.length - 1 : idx - 1) : (idx < 0 || idx >= focusables.length - 1 ? 0 : idx + 1);
                    try { focusables[nextIdx].focus(); } catch(e){}
                  }
                  (document.activeElement || active).dispatchEvent(new KeyboardEvent('keyup', opts));
                })()
                """.trimIndent()
            }
            keyLower == "escape" || keyLower == "esc" -> """
                (function(){
                  var el = document.activeElement || document.body;
                  var opts = { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true };
                  el.dispatchEvent(new KeyboardEvent('keydown', opts));
                  el.dispatchEvent(new KeyboardEvent('keyup', opts));
                  var dlg = document.querySelector('dialog[open]');
                  if (dlg && typeof dlg.close === 'function') { try { dlg.close(); } catch(e){} }
                })()
            """.trimIndent()
            keyLower == "backspace" -> """
                (function(){
                  var el = document.activeElement;
                  if (el && typeof el.value === 'string' && el.value.length > 0) {
                    var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                    var setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
                    var next = el.value.slice(0, -1);
                    if (setter) setter.call(el, next); else el.value = next;
                    el.dispatchEvent(new Event('input', {bubbles:true}));
                  }
                })()
            """.trimIndent()
            keyLower == "ctrl+a" || keyLower == "meta+a" -> "(function(){ var el = document.activeElement; if(el && el.select) el.select(); else document.execCommand('selectAll'); })()"
            else -> """
                (function(){
                  var el = document.activeElement || document.body;
                  var k = ${JSONObject.quote(def.key)};
                  var c = ${JSONObject.quote(def.code)};
                  var kc = ${def.keyCode};
                  var opts = { key: k, code: c, keyCode: kc, which: kc, bubbles: true, cancelable: true };
                  el.dispatchEvent(new KeyboardEvent('keydown', opts));
                  el.dispatchEvent(new KeyboardEvent('keyup', opts));
                })()
            """.trimIndent()
        }
        evalJsRaw(tab.webView, js)
    }
}
