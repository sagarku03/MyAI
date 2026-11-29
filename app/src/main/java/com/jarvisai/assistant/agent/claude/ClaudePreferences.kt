package com.jarvisai.assistant.agent.claude

import android.content.Context
import com.jarvisai.assistant.agent.AgentKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** App-side Claude Code options (Claude's own options live in `~/.claude/settings.json`). */
class ClaudePreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("claude_code_prefs", Context.MODE_PRIVATE)

    private val _voiceLanguage = MutableStateFlow(prefs.getString(KEY_VOICE_LANGUAGE, "en") ?: "en")
    val voiceLanguage: StateFlow<String> = _voiceLanguage.asStateFlow()

    private val _newChatAgent = MutableStateFlow(
        runCatching { AgentKind.valueOf(prefs.getString(KEY_NEW_CHAT_AGENT, AgentKind.AGY.name)!!) }.getOrDefault(AgentKind.AGY)
    )
    val newChatAgent: StateFlow<AgentKind> = _newChatAgent.asStateFlow()

    fun cachedInfoJson(): String? = prefs.getString(KEY_INFO_CACHE, null)

    fun saveInfoJson(rawJson: String) {
        prefs.edit().putString(KEY_INFO_CACHE, rawJson).apply()
    }

    fun cachedDefaultMode(): String = prefs.getString(KEY_DEFAULT_MODE, null) ?: "auto"

    fun saveDefaultMode(mode: String) {
        prefs.edit().putString(KEY_DEFAULT_MODE, mode).apply()
    }

    fun setVoiceLanguage(language: String) {
        prefs.edit().putString(KEY_VOICE_LANGUAGE, language).apply()
        _voiceLanguage.value = language
    }

    fun setNewChatAgent(agent: AgentKind) {
        prefs.edit().putString(KEY_NEW_CHAT_AGENT, agent.name).apply()
        _newChatAgent.value = agent
    }

    fun pickerProvider(): String? = prefs.getString(KEY_PICKER_PROVIDER, null)

    fun setPickerProvider(key: String) {
        prefs.edit().putString(KEY_PICKER_PROVIDER, key).apply()
    }

    private companion object {
        const val KEY_DEFAULT_MODE = "default_permission_mode"
        const val KEY_VOICE_LANGUAGE = "voice_language"
        const val KEY_NEW_CHAT_AGENT = "new_chat_agent"
        const val KEY_INFO_CACHE = "initialize_info_cache"
        const val KEY_PICKER_PROVIDER = "picker_provider"
    }
}
