package com.jarvisai.assistant.data.homescreen

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Manages Android app launcher dynamic shortcuts and home-screen pinned shortcuts for quick
 * actions, chats, and `~/.shortcuts` scripts.
 */
object HomeShortcuts {
    private const val TAG = "HomeShortcuts"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun refreshDynamic(context: Context) {
        val app = context.applicationContext
        scope.launch {
            runCatching {
                val actions = listOf(
                    HomeActionItem(HomeActionId.NEW_CHAT),
                    HomeActionItem(HomeActionId.TERMINAL),
                    HomeActionItem(HomeActionId.VOICE_CALL),
                    HomeActionItem(HomeActionId.FLOATING)
                )
                val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(app).coerceAtLeast(4)
                val shortcuts = actions.take(max).map { item ->
                    ShortcutInfoCompat.Builder(app, "act_${item.action.id}")
                        .setShortLabel(item.label)
                        .setLongLabel(item.action.summary)
                        .setIcon(IconCompat.createWithResource(app, HomeIcons.drawableFor(item.iconKey)))
                        .setIntent(HomeLaunchers.actionIntent(app, item))
                        .build()
                }
                ShortcutManagerCompat.setDynamicShortcuts(app, shortcuts)
            }.onFailure {
                Log.w(TAG, "refreshDynamic failed: ${it.message}")
            }
        }
    }

    fun isPinSupported(context: Context): Boolean =
        ShortcutManagerCompat.isRequestPinShortcutSupported(context)

    fun pinAction(context: Context, item: HomeActionItem): Boolean {
        if (!isPinSupported(context)) return false
        val shortcut = ShortcutInfoCompat.Builder(context, "pin_act_${item.storageKey().hashCode()}")
            .setShortLabel(item.label)
            .setLongLabel(item.action.summary)
            .setIcon(IconCompat.createWithResource(context, HomeIcons.drawableFor(item.iconKey)))
            .setIntent(HomeLaunchers.actionIntent(context, item))
            .build()
        return ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
    }

    fun pinChat(context: Context, sessionId: Long, title: String, cascadeId: String? = null): Boolean {
        if (!isPinSupported(context)) return false
        val cleanTitle = title.trim().ifBlank { "Chat #$sessionId" }
        val shortcut = ShortcutInfoCompat.Builder(context, "pin_chat_$sessionId")
            .setShortLabel(cleanTitle.take(24))
            .setLongLabel(cleanTitle.take(64))
            .setIcon(IconCompat.createWithResource(context, HomeIcons.drawableFor("chat")))
            .setIntent(HomeLaunchers.openChatIntent(context, sessionId, cascadeId))
            .build()
        return ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
    }

    fun scriptShortcutIntent(context: Context, script: ShortcutScript, inTerminal: Boolean): Intent {
        val shortcut = ShortcutInfoCompat.Builder(context, "script_${script.id.hashCode()}_$inTerminal")
            .setShortLabel(script.name.take(24))
            .setLongLabel("Run ${script.name}")
            .setIcon(IconCompat.createWithResource(context, HomeIcons.drawableFor(if (inTerminal) "terminal" else "run")))
            .setIntent(HomeLaunchers.scriptIntent(context, script.path, inTerminal))
            .build()
        return ShortcutManagerCompat.createShortcutResultIntent(context, shortcut)
    }

    fun pinScript(context: Context, script: ShortcutScript, inTerminal: Boolean): Boolean {
        if (!isPinSupported(context)) return false
        val shortcut = ShortcutInfoCompat.Builder(context, "pin_script_${script.id.hashCode()}_$inTerminal")
            .setShortLabel(script.name.take(24))
            .setLongLabel("Run ${script.name}")
            .setIcon(IconCompat.createWithResource(context, HomeIcons.drawableFor(if (inTerminal) "terminal" else "run")))
            .setIntent(HomeLaunchers.scriptIntent(context, script.path, inTerminal))
            .build()
        return ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
    }
}
