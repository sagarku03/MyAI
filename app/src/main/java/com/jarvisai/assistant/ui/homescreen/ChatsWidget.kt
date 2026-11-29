package com.jarvisai.assistant.ui.homescreen

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.example.R
import com.jarvisai.assistant.data.homescreen.HomeActionId
import com.jarvisai.assistant.data.homescreen.HomeActionItem
import com.jarvisai.assistant.data.homescreen.HomeChatEntry
import com.jarvisai.assistant.data.homescreen.HomeLaunchers
import com.jarvisai.assistant.data.homescreen.HomePrefs
import com.jarvisai.assistant.data.homescreen.HomeSnapshot

class ChatsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ChatsWidget()
}

class RefreshChatsCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        HomeWidgets.updateChats(context)
    }
}

class ChatsWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val all = HomeSnapshot.readCached(context)
        val pinnedOnly = HomePrefs.chatsPinnedOnly(context)
        val limit = HomePrefs.chatsLimit(context)
        val showDot = HomePrefs.showStatusDot(context)
        val list = (if (pinnedOnly) all.filter { it.isPinned } else all).take(limit)

        provideContent {
            GlanceTheme {
                ChatsContent(
                    context = context,
                    chats = list,
                    showStatusDot = showDot,
                    isPreview = false
                )
            }
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val now = System.currentTimeMillis()
        val demo = listOf(
            HomeChatEntry(1L, "Build Android Widget", "MyAI", "", isPinned = true, isRunning = true, updatedAtMs = now),
            HomeChatEntry(2L, "Debug Bridge Network", "General", "", isPinned = false, isRunning = false, updatedAtMs = now - 300_000L),
            HomeChatEntry(3L, "Refactor Parser", "Antigravity", "", isPinned = false, isRunning = false, updatedAtMs = now - 3_600_000L)
        )
        provideContent {
            GlanceTheme {
                ChatsContent(context = context, chats = demo, showStatusDot = true, isPreview = true)
            }
        }
    }
}

@Composable
private fun ChatsContent(
    context: Context,
    chats: List<HomeChatEntry>,
    showStatusDot: Boolean,
    isPreview: Boolean
) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(20.dp)
            .background(WidgetUi.bgOuter)
            .padding(12.dp)
    ) {
        WidgetUi.HeaderRow(
            title = "Agentra Chats",
            iconRes = R.drawable.ic_home_chat,
            trailingActionIcon = R.drawable.ic_home_add_chat,
            trailingContentDesc = "New chat",
            onTrailingClick = if (isPreview) null else actionStartActivity(
                HomeLaunchers.actionIntent(context, HomeActionItem(HomeActionId.NEW_CHAT))
            ),
            onHeaderClick = if (isPreview) null else actionRunCallback<RefreshChatsCallback>()
        )
        Spacer(GlanceModifier.height(8.dp))

        if (chats.isEmpty()) {
            Box(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .cornerRadius(14.dp)
                    .background(WidgetUi.bgCard)
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No recent chats yet. Tap + to start one.",
                    style = TextStyle(color = WidgetUi.textSecondary, fontSize = 12.sp)
                )
            }
        } else {
            LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                items(chats, itemId = { it.sessionId }) { entry ->
                    Column(modifier = GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        ChatRowCard(
                            context = context,
                            entry = entry,
                            showStatusDot = showStatusDot,
                            isPreview = isPreview
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatRowCard(
    context: Context,
    entry: HomeChatEntry,
    showStatusDot: Boolean,
    isPreview: Boolean
) {
    val clickMod = if (isPreview) GlanceModifier else GlanceModifier.clickable(
        actionStartActivity(HomeLaunchers.openChatIntent(context, entry.sessionId, entry.cascadeId))
    )
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .cornerRadius(12.dp)
            .background(WidgetUi.bgCard)
            .then(clickMod)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showStatusDot) {
            WidgetUi.TintedIcon(
                resId = if (entry.isRunning) R.drawable.ic_home_circle else R.drawable.ic_home_check,
                tint = if (entry.isRunning) WidgetUi.statusAmber else WidgetUi.statusGreen,
                size = 14.dp
            )
            Spacer(GlanceModifier.width(8.dp))
        }
        Column(modifier = GlanceModifier.defaultWeight()) {
            Text(
                text = entry.title,
                style = TextStyle(color = WidgetUi.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                maxLines = 1
            )
            val sub = buildString {
                append(if (entry.isRunning) "Working" else entry.folder)
                val ts = WidgetUi.shortTime(context, entry.updatedAtMs)
                if (ts.isNotBlank()) append(" · $ts")
            }
            Text(
                text = sub,
                style = TextStyle(color = WidgetUi.textSecondary, fontSize = 11.sp),
                maxLines = 1
            )
        }
        if (entry.isPinned) {
            Spacer(GlanceModifier.width(6.dp))
            WidgetUi.TintedIcon(resId = R.drawable.ic_home_pin, tint = WidgetUi.accentBlue, size = 14.dp)
        }
    }
}
