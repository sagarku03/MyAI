package com.jarvisai.assistant.data.homescreen

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray

/**
 * SharedPreferences-backed configuration for Agentra home-screen widgets (Quick Actions & Chats).
 */
object HomePrefs {
    private const val PREFS = "agentra_home_prefs"
    private const val KEY_ACTIONS = "widget_actions"
    private const val KEY_CHATS_LIMIT = "widget_chats_limit"
    private const val KEY_CHATS_PINNED_ONLY = "widget_chats_pinned_only"
    private const val KEY_WIDGET_VERSION = "widget_preview_version"
    private const val KEY_SHOW_STATUS_DOT = "widget_chats_status_dot"

    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    private fun sp(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun quickActions(context: Context): List<HomeActionItem> {
        val raw = sp(context).getString(KEY_ACTIONS, null) ?: return HomeDefaultActions.INITIAL
        return runCatching {
            val arr = JSONArray(raw)
            val list = (0 until arr.length()).mapNotNull { i -> HomeActionItem.parse(arr.optString(i)) }
            list.ifEmpty { HomeDefaultActions.INITIAL }
        }.getOrDefault(HomeDefaultActions.INITIAL)
    }

    fun saveQuickActions(context: Context, items: List<HomeActionItem>) {
        val arr = JSONArray().apply { items.forEach { put(it.storageKey()) } }
        sp(context).edit().putString(KEY_ACTIONS, arr.toString()).apply()
        _changes.update { it + 1 }
    }

    fun chatsLimit(context: Context): Int = sp(context).getInt(KEY_CHATS_LIMIT, 6).coerceIn(2, 12)

    fun setChatsLimit(context: Context, limit: Int) {
        sp(context).edit().putInt(KEY_CHATS_LIMIT, limit.coerceIn(2, 12)).apply()
        _changes.update { it + 1 }
    }

    fun chatsPinnedOnly(context: Context): Boolean = sp(context).getBoolean(KEY_CHATS_PINNED_ONLY, false)

    fun setChatsPinnedOnly(context: Context, pinnedOnly: Boolean) {
        sp(context).edit().putBoolean(KEY_CHATS_PINNED_ONLY, pinnedOnly).apply()
        _changes.update { it + 1 }
    }

    fun showStatusDot(context: Context): Boolean = sp(context).getBoolean(KEY_SHOW_STATUS_DOT, true)

    fun setShowStatusDot(context: Context, show: Boolean) {
        sp(context).edit().putBoolean(KEY_SHOW_STATUS_DOT, show).apply()
        _changes.update { it + 1 }
    }

    fun lastWidgetVersion(context: Context): Int = sp(context).getInt(KEY_WIDGET_VERSION, -1)

    fun markWidgetVersion(context: Context, versionCode: Int) {
        sp(context).edit().putInt(KEY_WIDGET_VERSION, versionCode).apply()
    }
}
