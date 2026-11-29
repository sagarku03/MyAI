package com.jarvisai.assistant.data.homescreen

import androidx.annotation.DrawableRes
import com.jarvisai.assistant.agent.AgentKind
import com.example.R

enum class HomeActionId(
    val id: String,
    val label: String,
    val summary: String,
    val defaultIcon: String
) {
    NEW_CHAT("new_chat", "New Chat", "Start a fresh AI conversation", "add_chat"),
    TERMINAL("terminal", "Terminal", "Open Linux PTY terminal", "terminal"),
    BROWSER("browser", "Browser", "Open Agent Browser", "browser"),
    IDE("ide", "Code IDE", "Open Sora workspace editor", "code"),
    FILES("files", "Files", "Browse files & workspaces", "folder"),
    NOTES("notes", "Notes", "Open workspace notes", "notes"),
    MINI_APPS("mini_apps", "Mini Apps", "Open installed mini apps", "apps"),
    RUN_MANAGER("run_manager", "Run Manager", "Manage running commands & previews", "run"),
    AGENT_HUB("agent_hub", "Agent Hub", "Monitor active agent tasks", "task"),
    VOICE_CALL("voice_call", "Live Voice", "Start Antigravity Live Voice session", "mic"),
    FLOATING("floating", "Float Window", "Open floating mini Agentra overlay", "float"),
    SETTINGS("settings", "Settings", "Open Agentra Preferences", "settings"),
    SCRIPT("script", "Run Script", "Execute a ~/.shortcuts script", "run");

    companion object {
        fun fromId(raw: String?): HomeActionId? = entries.firstOrNull { it.id == raw }
    }
}

data class HomeActionItem(
    val action: HomeActionId,
    val label: String = action.label,
    val agent: AgentKind? = null,
    val iconKey: String = action.defaultIcon,
    val scriptPath: String? = null
) {
    fun storageKey(): String = when {
        agent != null -> "${action.id}:${agent.name}"
        scriptPath != null -> "${action.id}:$scriptPath"
        else -> action.id
    }

    companion object {
        fun parse(raw: String): HomeActionItem? {
            val parts = raw.split(':', limit = 2)
            val id = HomeActionId.fromId(parts.firstOrNull()) ?: return null
            val arg = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
            return when (id) {
                HomeActionId.NEW_CHAT -> {
                    val agent = arg?.let { n -> AgentKind.entries.firstOrNull { it.name == n } }
                    val label = if (agent != null) "New ${agent.displayName}" else id.label
                    HomeActionItem(action = id, label = label, agent = agent, iconKey = id.defaultIcon)
                }
                HomeActionId.SCRIPT -> if (arg != null) {
                    val name = arg.substringAfterLast('/').ifBlank { "Script" }
                    HomeActionItem(action = id, label = name, scriptPath = arg, iconKey = "run")
                } else null
                else -> HomeActionItem(action = id)
            }
        }
    }
}

object HomeDefaultActions {
    val INITIAL: List<HomeActionItem> = listOf(
        HomeActionItem(HomeActionId.NEW_CHAT),
        HomeActionItem(HomeActionId.TERMINAL),
        HomeActionItem(HomeActionId.IDE),
        HomeActionItem(HomeActionId.BROWSER),
        HomeActionItem(HomeActionId.VOICE_CALL),
        HomeActionItem(HomeActionId.FLOATING)
    )
}
