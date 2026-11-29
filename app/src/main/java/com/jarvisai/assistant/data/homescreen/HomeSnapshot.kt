package com.jarvisai.assistant.data.homescreen

import android.content.Context
import android.util.Log
import com.jarvisai.assistant.data.local.JarvisDatabase
import com.jarvisai.assistant.ui.chat.JarvisViewModelHolder
import com.jarvisai.assistant.ui.homescreen.HomeWidgets
import com.jarvisai.assistant.viewmodel.JarvisViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

data class HomeChatEntry(
    val sessionId: Long,
    val title: String,
    val folder: String,
    val cascadeId: String,
    val isPinned: Boolean,
    val isRunning: Boolean,
    val updatedAtMs: Long
)

/**
 * Persists a lightweight snapshot of recent & pinned chats for [com.jarvisai.assistant.ui.homescreen.ChatsWidget]
 * so the home-screen widget updates live while background turns run and opens even from cold boot.
 */
object HomeSnapshot {
    private const val TAG = "HomeSnapshot"
    private const val PREFS = "agentra_home_snapshot"
    private const val KEY_CHATS_JSON = "chats_json"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var observerJob: Job? = null

    private val _chats = MutableStateFlow<List<HomeChatEntry>>(emptyList())
    val chats: StateFlow<List<HomeChatEntry>> = _chats.asStateFlow()

    fun start(context: Context, viewModel: JarvisViewModel) {
        val app = context.applicationContext
        if (_chats.value.isEmpty()) _chats.value = readCached(app)
        if (observerJob?.isActive == true) return
        observerJob = scope.launch {
            combine(viewModel.chatSessions, viewModel.runningSessionIds) { sessions, runningIds ->
                sessions.take(20).map { s ->
                    HomeChatEntry(
                        sessionId = s.id,
                        title = s.title.ifBlank { "Untitled Chat" },
                        folder = s.folder.ifBlank { "General" },
                        cascadeId = s.externalConversationId,
                        isPinned = s.isPinned,
                        isRunning = s.id in runningIds,
                        updatedAtMs = s.updatedAt
                    )
                }
            }.collectLatest { list ->
                _chats.value = list
                writeCached(app, list)
                runCatching { HomeWidgets.updateChats(app) }
                    .onFailure { Log.w(TAG, "updateChats skipped: ${it.message}") }
            }
        }
    }

    fun readCached(context: Context): List<HomeChatEntry> {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CHATS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                HomeChatEntry(
                    sessionId = o.optLong("id", -1L),
                    title = o.optString("title"),
                    folder = o.optString("folder", "General"),
                    cascadeId = o.optString("cid"),
                    isPinned = o.optBoolean("pinned", false),
                    isRunning = o.optBoolean("running", false),
                    updatedAtMs = o.optLong("updated", 0L)
                ).takeIf { it.sessionId > 0L }
            }
        }.getOrDefault(emptyList())
    }

    private fun writeCached(context: Context, list: List<HomeChatEntry>) {
        val arr = JSONArray().apply {
            list.forEach { e ->
                put(JSONObject().apply {
                    put("id", e.sessionId)
                    put("title", e.title)
                    put("folder", e.folder)
                    put("cid", e.cascadeId)
                    put("pinned", e.isPinned)
                    put("running", e.isRunning)
                    put("updated", e.updatedAtMs)
                })
            }
        }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_CHATS_JSON, arr.toString()).apply()
    }

    fun togglePin(context: Context, sessionId: Long, pinned: Boolean) {
        val vm = JarvisViewModelHolder.get()
        if (vm != null) {
            vm.togglePinSession(sessionId, pinned)
        } else {
            scope.launch {
                runCatching { JarvisDatabase.getInstance(context).jarvisDao().setChatSessionPinned(sessionId, pinned) }
            }
        }
    }
}
