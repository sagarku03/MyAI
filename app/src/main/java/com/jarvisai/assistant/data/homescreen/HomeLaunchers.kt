package com.jarvisai.assistant.data.homescreen

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.jarvisai.assistant.agent.AgentKind
import com.jarvisai.assistant.data.security.AppIntentKey
import com.jarvisai.assistant.ui.bubble.FloatingChatActivity

/**
 * Constructs signed Intents and PendingIntents for widgets, shortcuts, and quick actions.
 */
object HomeLaunchers {
    const val EXTRA_KIND = "home_kind"
    const val EXTRA_ACTION = "home_action"
    const val EXTRA_AGENT = "home_agent"
    const val EXTRA_SESSION_ID = "home_session_id"
    const val EXTRA_CASCADE_ID = "home_cascade_id"
    const val EXTRA_SCRIPT_PATH = "home_script_path"
    const val EXTRA_SCRIPT_TERMINAL = "home_script_terminal"

    const val KIND_ACTION = "action"
    const val KIND_OPEN_CHAT = "open_chat"
    const val KIND_SCRIPT = "script"

    fun actionIntent(context: Context, action: HomeActionItem): Intent =
        Intent(context, HomeLaunchActivity::class.java).apply {
            this.action = "ai.agentra.home.ACTION_${action.action.name}"
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_KIND, KIND_ACTION)
            putExtra(EXTRA_ACTION, action.action.id)
            action.agent?.let { putExtra(EXTRA_AGENT, it.name) }
            action.scriptPath?.let { putExtra(EXTRA_SCRIPT_PATH, it) }
            AppIntentKey.sign(context, this)
        }

    fun openChatIntent(context: Context, sessionId: Long, cascadeId: String? = null): Intent =
        Intent(context, HomeLaunchActivity::class.java).apply {
            action = "ai.agentra.home.OPEN_CHAT_$sessionId"
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_KIND, KIND_OPEN_CHAT)
            putExtra(EXTRA_SESSION_ID, sessionId)
            cascadeId?.takeIf { it.isNotBlank() }?.let { putExtra(EXTRA_CASCADE_ID, it) }
            AppIntentKey.sign(context, this)
        }

    fun scriptIntent(context: Context, path: String, inTerminal: Boolean): Intent =
        Intent(context, HomeLaunchActivity::class.java).apply {
            action = "ai.agentra.home.SCRIPT_${path.hashCode()}"
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_KIND, KIND_SCRIPT)
            putExtra(EXTRA_SCRIPT_PATH, path)
            putExtra(EXTRA_SCRIPT_TERMINAL, inTerminal)
            AppIntentKey.sign(context, this)
        }

    fun pendingLaunch(context: Context, intent: Intent, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    fun openFloating(context: Context) {
        FloatingChatActivity.launchFloatingWindow(context)
    }

    fun parseAgent(name: String?): AgentKind? =
        name?.let { n -> AgentKind.entries.firstOrNull { it.name == n } }
}
