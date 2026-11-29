package com.jarvisai.assistant.data.homescreen

import android.content.Context
import android.content.Intent
import com.jarvisai.assistant.agent.AgentKind
import com.jarvisai.assistant.terminal.TermuxActivity

/**
 * Helpers for opening Agentra screens directly or via app-internal intents.
 */
object HomeLinks {
    fun resignOnce(context: Context) {
        HomeShortcuts.refreshDynamic(context)
    }

    fun openNewChat(context: Context, agent: AgentKind? = null) {
        context.startActivity(HomeLaunchers.actionIntent(context, HomeActionItem(HomeActionId.NEW_CHAT, agent = agent)))
    }

    fun openChat(context: Context, sessionId: Long, cascadeId: String? = null) {
        context.startActivity(HomeLaunchers.openChatIntent(context, sessionId, cascadeId))
    }

    fun openTermuxActivity(context: Context) {
        val intent = Intent(context, TermuxActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        runCatching { context.startActivity(intent) }
    }
}
