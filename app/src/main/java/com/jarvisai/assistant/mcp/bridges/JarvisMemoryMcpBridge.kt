package com.jarvisai.assistant.mcp.bridges

import android.content.Context
import com.jarvisai.assistant.browser.BrowserSessionManager
import com.jarvisai.assistant.data.homescreen.HomeRoute
import com.jarvisai.assistant.data.homescreen.HomeRouter
import com.jarvisai.assistant.data.local.JarvisDatabase
import com.jarvisai.assistant.ide.ActiveCodeEditorRegistry
import com.jarvisai.assistant.service.JarvisTtsManager
import com.jarvisai.assistant.service.WorkingMemoryBlackboard
import com.jarvisai.assistant.voice.agy.AgyVoiceCall
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

object JarvisMemoryMcpBridge {

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var latestStatusNote: String = ""

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun toolSpec(
        name: String,
        description: String,
        required: List<String> = emptyList(),
        vararg props: Pair<String, Pair<String, String>>
    ): JSONObject = JSONObject().apply {
        put("name", name)
        put("description", description)
        put("inputSchema", JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply {
                props.forEach { (k, typeDesc) ->
                    put(k, JSONObject().apply {
                        put("type", typeDesc.first)
                        if (typeDesc.second.isNotBlank()) put("description", typeDesc.second)
                    })
                }
            })
            if (required.isNotEmpty()) put("required", JSONArray(required))
        })
    }

    fun listTools(): JSONArray = JSONArray().apply {
        put(toolSpec(
            "jarvis_memory_read",
            "Reads active context from Jarvis 5-Tier Memory Blackboard.",
            emptyList(),
            "key" to ("string" to "Optional memory key; omit to read all blackboard entries")
        ))
        put(toolSpec(
            "jarvis_memory_write",
            "Writes a persistent observation or fact into Jarvis Memory Blackboard.",
            listOf("key", "value"),
            "key" to ("string" to "Memory key"),
            "value" to ("string" to "Memory value")
        ))
        put(toolSpec(
            "jarvis_speak",
            "Speak a short spoken note out loud on the phone via Agentra TTS (optional language BCP-47 e.g. hi-IN or en-US).",
            listOf("text"),
            "text" to ("string" to "Short plain spoken message"),
            "language" to ("string" to "Optional BCP-47 locale e.g. hi-IN, en-IN, en-US")
        ))
        put(toolSpec(
            "jarvis_status",
            "Report a short live progress status note (2-6 words) and optionally speak it.",
            listOf("text"),
            "text" to ("string" to "Short present-tense progress text"),
            "speak" to ("boolean" to "Also speak the status aloud (default false)")
        ))
        put(toolSpec(
            "jarvis_get_state",
            "Inspect live app state: active Antigravity voice call, open in-app browser tabs, and active IDE project.",
            emptyList()
        ))
        put(toolSpec(
            "jarvis_open_url",
            "Open a URL in Agentra's in-app browser and bring the browser screen into view. Use browser_mcp tools afterwards to interact with the page.",
            listOf("url"),
            "url" to ("string" to "URL to open (e.g. https://m.youtube.com)"),
            "new_tab" to ("boolean" to "Open in a new tab (default true)")
        ))
        put(toolSpec(
            "jarvis_open_screen",
            "Switch Agentra's visible screen (home, browser, ide, terminal, files, settings).",
            listOf("screen"),
            "screen" to ("string" to "Screen name: home, browser, ide, terminal, files, settings")
        ))
        put(toolSpec(
            "jarvis_list_chats",
            "List Agentra chat sessions newest first, optionally filtered by title query.",
            emptyList(),
            "query" to ("string" to "Optional substring filter on chat title"),
            "limit" to ("integer" to "Maximum sessions to return (default 20)")
        ))
    }

    suspend fun callTool(name: String, args: JSONObject, context: Context? = appContext): JSONObject = JSONObject().apply {
        val ctx = context?.applicationContext ?: appContext
        when (name) {
            "jarvis_memory_read" -> {
                val key = args.optString("key")
                if (key.isNotBlank()) {
                    put("value", WorkingMemoryBlackboard.get(key) ?: JSONObject.NULL)
                } else {
                    put("all_memories", WorkingMemoryBlackboard.getAllJson())
                }
            }
            "jarvis_memory_write" -> {
                val key = args.getString("key")
                val value = args.getString("value")
                WorkingMemoryBlackboard.put(key, value)
                put("saved", true)
            }
            "jarvis_speak" -> {
                val text = args.optString("text", "").trim()
                if (text.isBlank()) {
                    put("error", "text is required")
                } else if (ctx == null) {
                    put("error", "App context unavailable")
                } else {
                    val lang = args.optString("language", "").trim().takeIf { it.isNotBlank() }
                    JarvisTtsManager.speak(ctx, text, lang)
                    put("spoken", true)
                    put("text", text)
                }
            }
            "jarvis_status" -> {
                val text = args.optString("text", "").trim()
                latestStatusNote = text
                val speak = args.optBoolean("speak", false)
                if (speak && text.isNotBlank() && ctx != null) {
                    JarvisTtsManager.speak(ctx, text)
                }
                put("ok", true)
                put("status", text)
            }
            "jarvis_get_state" -> {
                val voice = AgyVoiceCall.state.value
                put("voice_call", JSONObject().apply {
                    put("active", voice.active)
                    put("phase", voice.phase.name)
                    put("minimized", voice.minimized)
                    put("conversation_id", voice.conversationId ?: JSONObject.NULL)
                    put("title", voice.title)
                    put("voice_name", voice.voice)
                    put("language", voice.language)
                })
                val tabs = BrowserSessionManager.instance.tabsState.value
                val activeTabId = BrowserSessionManager.instance.activeTabIdState.value
                put("browser", JSONObject().apply {
                    put("active_tab_id", activeTabId ?: JSONObject.NULL)
                    put("tabs", JSONArray().apply {
                        tabs.forEach { t ->
                            put(JSONObject().apply {
                                put("id", t.id)
                                put("url", t.url)
                                put("title", t.title)
                                put("is_home", t.isHomePage)
                            })
                        }
                    })
                })
                put("active_project", ActiveCodeEditorRegistry.currentProjectPath ?: JSONObject.NULL)
                put("latest_status", latestStatusNote)
            }
            "jarvis_open_url" -> {
                val url = args.optString("url", "").trim()
                if (url.isBlank()) {
                    put("error", "url is required")
                } else {
                    val forwardedArgs = JSONObject(args.toString()).apply {
                        if (!has("new_tab")) put("new_tab", true)
                    }
                    val browserRes = BrowserMcpBridge.callTool("browser_open_url", forwardedArgs)
                    HomeRouter.post(HomeRoute.OpenScreen("browser"))
                    browserRes.keys().forEach { k -> put(k, browserRes.opt(k)) }
                }
            }
            "jarvis_open_screen" -> {
                val raw = args.optString("screen", "").trim().lowercase()
                val normalized = when (raw) {
                    "chat", "main", "voice" -> "home"
                    "home", "browser", "ide", "terminal", "files", "settings" -> raw
                    else -> ""
                }
                if (normalized.isBlank()) {
                    put("error", "Unsupported screen '$raw'. Choose: home, browser, ide, terminal, files, settings")
                } else {
                    HomeRouter.post(HomeRoute.OpenScreen(normalized))
                    put("ok", true)
                    put("screen", normalized)
                }
            }
            "jarvis_list_chats" -> {
                if (ctx == null) {
                    put("error", "App context unavailable")
                } else {
                    val query = args.optString("query", "").trim().lowercase()
                    val limit = args.optInt("limit", 20).coerceIn(1, 100)
                    val sessions = JarvisDatabase.getInstance(ctx).jarvisDao().getAllChatSessions().first()
                    val filtered = sessions
                        .filter { !it.isArchived }
                        .filter { query.isBlank() || it.title.lowercase().contains(query) }
                        .sortedByDescending { it.updatedAt }
                        .take(limit)
                    put("chats", JSONArray().apply {
                        filtered.forEach { s ->
                            put(JSONObject().apply {
                                put("session_id", s.id)
                                put("title", s.title)
                                put("cascade_id", s.externalConversationId)
                                put("folder", s.folder)
                                put("updated_at", s.updatedAt)
                            })
                        }
                    })
                    put("count", filtered.size)
                }
            }
            else -> put("error", "Unknown jarvis_mcp tool '$name'")
        }
    }
}
