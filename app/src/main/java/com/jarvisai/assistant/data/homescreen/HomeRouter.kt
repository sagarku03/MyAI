package com.jarvisai.assistant.data.homescreen

import android.content.Context
import android.content.Intent
import com.jarvisai.assistant.agent.AgentKind
import com.jarvisai.assistant.data.security.AppIntentKey
import com.jarvisai.assistant.ui.settings.SettingsSection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface HomeRoute {
    data class OpenScreen(val screen: String) : HomeRoute
    data class OpenSettings(val section: SettingsSection) : HomeRoute
    data class NewChat(val agent: AgentKind? = null) : HomeRoute
    data class OpenChat(val sessionId: Long? = null, val cascadeId: String? = null) : HomeRoute
    data object VoiceCall : HomeRoute
    data class RunScriptInTerminal(val path: String) : HomeRoute
}

/**
 * Validates and routes home-screen widget / shortcut / deep-link intents into [MainActivity] / [JarvisApp].
 */
object HomeRouter {
    const val EXTRA_DIRECT_ROUTE = "agentra_direct_route"

    private val _pendingRoute = MutableStateFlow<HomeRoute?>(null)
    val pendingRoute: StateFlow<HomeRoute?> = _pendingRoute.asStateFlow()

    fun consume() {
        _pendingRoute.value = null
    }

    fun post(route: HomeRoute) {
        _pendingRoute.value = route
    }

    fun handle(context: Context, intent: Intent?): Boolean {
        intent ?: return false

        // Support agentra:// URIs only when internally signed or safely scoped
        val data = intent.data
        if (data != null && data.scheme.equals("agentra", ignoreCase = true)) {
            if (!AppIntentKey.verify(context, intent)) return false
            val host = data.host.orEmpty().lowercase()
            return when (host) {
                "chat" -> {
                    val sid = data.getQueryParameter("sessionId")?.toLongOrNull()
                    val cid = data.getQueryParameter("cascadeId")
                    _pendingRoute.value = if (sid != null || !cid.isNullOrBlank()) {
                        HomeRoute.OpenChat(sid, cid)
                    } else {
                        HomeRoute.NewChat(HomeLaunchers.parseAgent(data.getQueryParameter("agent")))
                    }
                    true
                }
                "terminal" -> { _pendingRoute.value = HomeRoute.OpenScreen("terminal"); true }
                "ide" -> { _pendingRoute.value = HomeRoute.OpenScreen("ide"); true }
                "browser" -> { _pendingRoute.value = HomeRoute.OpenScreen("browser"); true }
                "files" -> { _pendingRoute.value = HomeRoute.OpenScreen("files"); true }
                "notes" -> { _pendingRoute.value = HomeRoute.OpenScreen("notes"); true }
                "voice" -> { _pendingRoute.value = HomeRoute.VoiceCall; true }
                "settings" -> {
                    val sec = data.getQueryParameter("section")?.let { name ->
                        SettingsSection.entries.firstOrNull { it.name == name }
                    } ?: SettingsSection.MAIN
                    _pendingRoute.value = HomeRoute.OpenSettings(sec)
                    true
                }
                else -> false
            }
        }

        if (!AppIntentKey.verify(context, intent)) return false

        val direct = intent.getStringExtra(EXTRA_DIRECT_ROUTE)
        if (!direct.isNullOrBlank()) {
            _pendingRoute.value = HomeRoute.OpenScreen(direct)
            intent.removeExtra(EXTRA_DIRECT_ROUTE)
            return true
        }

        val kind = intent.getStringExtra(HomeLaunchers.EXTRA_KIND) ?: return false
        return when (kind) {
            HomeLaunchers.KIND_OPEN_CHAT -> {
                val sid = intent.getLongExtra(HomeLaunchers.EXTRA_SESSION_ID, -1L).takeIf { it > 0L }
                val cid = intent.getStringExtra(HomeLaunchers.EXTRA_CASCADE_ID)
                _pendingRoute.value = HomeRoute.OpenChat(sid, cid)
                true
            }
            HomeLaunchers.KIND_SCRIPT -> {
                val path = intent.getStringExtra(HomeLaunchers.EXTRA_SCRIPT_PATH).orEmpty()
                if (path.isNotBlank()) {
                    _pendingRoute.value = HomeRoute.RunScriptInTerminal(path)
                    true
                } else false
            }
            HomeLaunchers.KIND_ACTION -> {
                when (HomeActionId.fromId(intent.getStringExtra(HomeLaunchers.EXTRA_ACTION))) {
                    HomeActionId.NEW_CHAT -> {
                        val agent = HomeLaunchers.parseAgent(intent.getStringExtra(HomeLaunchers.EXTRA_AGENT))
                        _pendingRoute.value = HomeRoute.NewChat(agent)
                        true
                    }
                    HomeActionId.TERMINAL -> { _pendingRoute.value = HomeRoute.OpenScreen("terminal"); true }
                    HomeActionId.BROWSER -> { _pendingRoute.value = HomeRoute.OpenScreen("browser"); true }
                    HomeActionId.IDE -> { _pendingRoute.value = HomeRoute.OpenScreen("ide"); true }
                    HomeActionId.FILES -> { _pendingRoute.value = HomeRoute.OpenScreen("files"); true }
                    HomeActionId.NOTES -> { _pendingRoute.value = HomeRoute.OpenScreen("notes"); true }
                    HomeActionId.MINI_APPS -> { _pendingRoute.value = HomeRoute.OpenScreen("mini_apps"); true }
                    HomeActionId.RUN_MANAGER -> { _pendingRoute.value = HomeRoute.OpenScreen("run_manager"); true }
                    HomeActionId.AGENT_HUB -> { _pendingRoute.value = HomeRoute.OpenScreen("agent_hub"); true }
                    HomeActionId.VOICE_CALL -> { _pendingRoute.value = HomeRoute.VoiceCall; true }
                    HomeActionId.SETTINGS -> { _pendingRoute.value = HomeRoute.OpenSettings(SettingsSection.MAIN); true }
                    else -> false
                }
            }
            else -> false
        }
    }
}
