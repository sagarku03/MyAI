package com.jarvisai.assistant.data.memory

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import com.jarvisai.assistant.agent.AgentKind
import com.jarvisai.assistant.data.preferences.AuthPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Bridge-backed Agent memory: memories that agents keep across chats under ~/.antigem/memory
 * (handled by Go bridge `pkg/memory`). Works identically in Termux, chroot, or remote servers.
 */
object AgentMemory {
    const val DEFAULT_LIST_LIMIT = 10
    const val MAX_LIST_LIMIT = 30
    private const val MAX_RESEND = 600

    private var sp: SharedPreferences? = null

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _agents = MutableStateFlow(AgentKind.entries.toSet())
    val agents: StateFlow<Set<AgentKind>> = _agents.asStateFlow()

    private val _listLimit = MutableStateFlow(DEFAULT_LIST_LIMIT)
    val listLimit: StateFlow<Int> = _listLimit.asStateFlow()

    private val _saveHistory = MutableStateFlow(false)
    val saveHistory: StateFlow<Boolean> = _saveHistory.asStateFlow()

    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    private val resend = LinkedHashSet<String>()

    @Volatile
    var onSyncRefreshRequested: (() -> Unit)? = null

    fun init(context: Context) {
        if (sp != null) return
        val p = context.applicationContext.getSharedPreferences("agent_memory", Context.MODE_PRIVATE)
        _enabled.value = p.getBoolean("enabled", true)
        p.getStringSet("agents", null)?.let { names ->
            _agents.value = names.mapNotNull { n -> AgentKind.entries.firstOrNull { it.name == n } }.toSet()
        }
        _listLimit.value = p.getInt("list_limit", DEFAULT_LIST_LIMIT).coerceIn(0, MAX_LIST_LIMIT)
        _saveHistory.value = if (p.contains("save_history")) p.getBoolean("save_history", false) else false
        synchronized(resend) { p.getStringSet("resend", emptySet())?.let { resend.addAll(it) } }
        sp = p
    }

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        sp?.edit()?.putBoolean("enabled", on)?.apply()
    }

    fun setAgent(agent: AgentKind, on: Boolean) {
        _agents.update { if (on) it + agent else it - agent }
        sp?.edit()?.putStringSet("agents", _agents.value.map { it.name }.toSet())?.apply()
    }

    fun setListLimit(n: Int) {
        _listLimit.value = n.coerceIn(0, MAX_LIST_LIMIT)
        sp?.edit()?.putInt("list_limit", _listLimit.value)?.apply()
    }

    fun setSaveHistory(on: Boolean) {
        _saveHistory.value = on
        sp?.edit()?.putBoolean("save_history", on)?.apply()
    }

    fun changed() = _changes.update { it + 1 }

    fun refreshOpenChat() {
        onSyncRefreshRequested?.invoke()
    }

    fun isOnFor(agent: AgentKind?): Boolean = agent != null && _enabled.value && agent in _agents.value

    fun wants(agent: AgentKind?, chatId: String?, hasEarlierMessages: Boolean): Boolean {
        if (!isOnFor(agent)) return false
        if (!hasEarlierMessages) return true
        val id = chatId?.takeIf { it.isNotBlank() } ?: return false
        return synchronized(resend) { id in resend }
    }

    fun forget(chatId: String?) {
        val id = chatId?.takeIf { it.isNotBlank() } ?: return
        synchronized(resend) {
            resend.remove(id)
            resend.add(id)
            while (resend.size > MAX_RESEND) resend.remove(resend.first())
        }
        persistResend()
    }

    fun markSent(chatId: String?) {
        val id = chatId?.takeIf { it.isNotBlank() } ?: return
        val removed = synchronized(resend) { resend.remove(id) }
        if (removed) persistResend()
    }

    private fun persistResend() {
        val copy = synchronized(resend) { resend.toSet() }
        sp?.edit()?.putStringSet("resend", copy)?.apply()
    }

    fun waitMs(): Long = if (AuthPreferences.isRemoteEndpoint()) 3_000L else 1_500L

    private fun resolveProjectPath(workspaceUri: String?): String? {
        val raw = workspaceUri?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return if (raw.startsWith("file://")) runCatching { Uri.parse(raw).path }.getOrNull() ?: raw.removePrefix("file://")
        else raw
    }

    suspend fun contextFor(agent: AgentKind, workspaceUri: String?, typed: String): String? =
        MemoryBridgeClient.context(
            project = resolveProjectPath(workspaceUri),
            agent = agent,
            message = typed,
            limit = _listLimit.value,
            history = _saveHistory.value,
            timeoutMs = waitMs()
        ).onFailure { Log.w("AgentMemory", "No memory text for this message: ${it.message}") }
            .getOrNull()?.takeIf { it.isNotBlank() }
}
