package com.jarvisai.assistant.ui.homescreen

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.data.homescreen.HomeActionId
import com.jarvisai.assistant.data.homescreen.HomeActionItem
import com.jarvisai.assistant.data.homescreen.HomePrefs
import com.jarvisai.assistant.ui.settings.AgySettingsColors
import kotlin.math.roundToInt

/**
 * Widget configuration / reconfiguration Activity registered in [widget_actions_info.xml] and
 * [widget_chats_info.xml].
 */
class WidgetConfigActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val appWidgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        setResult(Activity.RESULT_CANCELED)

        val info = if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)
        } else null
        val isActions = info?.provider?.className?.contains("ActionsWidget") != false &&
            !(info?.provider?.className?.contains("ChatsWidget") == true)

        setContent {
            var selectedActions by remember { mutableStateOf(HomePrefs.quickActions(this)) }
            var chatsLimit by remember { mutableIntStateOf(HomePrefs.chatsLimit(this)) }
            var pinnedOnly by remember { mutableStateOf(HomePrefs.chatsPinnedOnly(this)) }
            var showStatusDot by remember { mutableStateOf(HomePrefs.showStatusDot(this)) }

            val allChoices = remember {
                HomeActionId.entries
                    .filter { it != HomeActionId.SCRIPT }
                    .map { HomeActionItem(it) }
            }

            Scaffold(
                containerColor = AgySettingsColors.BgCanvas,
                modifier = Modifier.fillMaxSize().safeDrawingPadding(),
                topBar = {
                    TopAppBar(
                        title = {
                            Text(
                                if (isActions) "Configure Quick Actions" else "Configure Chats Widget",
                                color = AgySettingsColors.TextPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = { finish() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close", tint = AgySettingsColors.TextPrimary)
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = AgySettingsColors.BgCanvas)
                    )
                }
            ) { inner ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(inner)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (isActions) {
                        Text(
                            "Select up to 9 Quick Action buttons (${selectedActions.size} selected):",
                            fontSize = 13.sp,
                            color = AgySettingsColors.TextSecondary
                        )
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = AgySettingsColors.CardBg,
                            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column {
                                allChoices.forEachIndexed { idx, item ->
                                    val checked = selectedActions.any { it.storageKey() == item.storageKey() }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                selectedActions = if (checked) {
                                                    if (selectedActions.size > 1) selectedActions.filterNot { it.storageKey() == item.storageKey() } else selectedActions
                                                } else {
                                                    if (selectedActions.size < 9) selectedActions + item else selectedActions
                                                }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(checked = checked, onCheckedChange = null)
                                        Spacer(Modifier.width(8.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(item.label, color = AgySettingsColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                            Text(item.action.summary, color = AgySettingsColors.TextSecondary, fontSize = 12.sp)
                                        }
                                    }
                                    if (idx < allChoices.lastIndex) HorizontalDivider(color = AgySettingsColors.CardBorder)
                                }
                            }
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = AgySettingsColors.CardBg,
                            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("Maximum chats shown: $chatsLimit", color = AgySettingsColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Slider(
                                    value = chatsLimit.toFloat(),
                                    onValueChange = { chatsLimit = it.roundToInt().coerceIn(2, 12) },
                                    valueRange = 2f..12f,
                                    steps = 9
                                )
                                HorizontalDivider(color = AgySettingsColors.CardBorder)
                                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("Pinned chats only", color = AgySettingsColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                        Text("Hide unpinned conversations from the home widget.", color = AgySettingsColors.TextSecondary, fontSize = 12.sp)
                                    }
                                    Switch(
                                        checked = pinnedOnly,
                                        onCheckedChange = { pinnedOnly = it },
                                        colors = SwitchDefaults.colors(checkedTrackColor = AgySettingsColors.GeminiBlue)
                                    )
                                }
                                HorizontalDivider(color = AgySettingsColors.CardBorder)
                                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("Show status indicator", color = AgySettingsColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                        Text("Show active vs finished dot next to each chat.", color = AgySettingsColors.TextSecondary, fontSize = 12.sp)
                                    }
                                    Switch(
                                        checked = showStatusDot,
                                        onCheckedChange = { showStatusDot = it },
                                        colors = SwitchDefaults.colors(checkedTrackColor = AgySettingsColors.GeminiBlue)
                                    )
                                }
                            }
                        }
                    }

                    Button(
                        onClick = {
                            if (isActions) {
                                HomePrefs.saveQuickActions(this@WidgetConfigActivity, selectedActions)
                            } else {
                                HomePrefs.setChatsLimit(this@WidgetConfigActivity, chatsLimit)
                                HomePrefs.setChatsPinnedOnly(this@WidgetConfigActivity, pinnedOnly)
                                HomePrefs.setShowStatusDot(this@WidgetConfigActivity, showStatusDot)
                            }
                            HomeWidgets.updateAllAsync(this@WidgetConfigActivity)
                            val okIntent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                            setResult(Activity.RESULT_OK, okIntent)
                            finish()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.GeminiBlue),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Save Widget Settings") }
                }
            }
        }
    }
}
