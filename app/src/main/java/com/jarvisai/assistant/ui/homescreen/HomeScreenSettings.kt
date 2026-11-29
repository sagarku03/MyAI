package com.jarvisai.assistant.ui.homescreen

import android.appwidget.AppWidgetManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import com.jarvisai.assistant.data.homescreen.HomeActionId
import com.jarvisai.assistant.data.homescreen.HomeActionItem
import com.jarvisai.assistant.data.homescreen.HomeIcons
import com.jarvisai.assistant.data.homescreen.HomePrefs
import com.jarvisai.assistant.data.homescreen.HomeScripts
import com.jarvisai.assistant.data.homescreen.HomeShortcuts
import com.jarvisai.assistant.data.homescreen.HomeSnapshot
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.settings.AgySettingsColors
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeScreenSettingsCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scripts by HomeScripts.scripts.collectAsState()
    val cachedChats by HomeSnapshot.chats.collectAsState()
    val prefTick by HomePrefs.changes.collectAsState()

    var quickActions by remember(prefTick) { mutableStateOf(HomePrefs.quickActions(context)) }
    var chatsLimit by remember(prefTick) { mutableIntStateOf(HomePrefs.chatsLimit(context)) }
    var pinnedOnly by remember(prefTick) { mutableStateOf(HomePrefs.chatsPinnedOnly(context)) }
    var showStatusDot by remember(prefTick) { mutableStateOf(HomePrefs.showStatusDot(context)) }
    var showNewScriptDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        HomeScripts.refresh(context)
    }

    fun <T : GlanceAppWidgetReceiver> requestPinWidget(receiverCls: Class<T>, preview: GlanceAppWidget, label: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            !AppWidgetManager.getInstance(context).isRequestPinAppWidgetSupported
        ) {
            Toast.makeText(context, "Long-press your home screen -> Widgets -> Agentra -> $label", Toast.LENGTH_LONG).show()
            return
        }
        scope.launch {
            val ok = runCatching {
                GlanceAppWidgetManager(context).requestPinGlanceAppWidget(
                    receiver = receiverCls,
                    preview = preview
                )
            }.getOrDefault(false)
            if (!ok) {
                Toast.makeText(context, "Long-press your home screen -> Widgets -> Agentra -> $label", Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .bouncyVerticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = AgySettingsColors.CardBg,
            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Home-Screen Widgets", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary)
                Text(
                    "Pin live Agentra widgets to monitor background AI turns, launch tools with one tap, or trigger ~/.shortcuts scripts.",
                    fontSize = 12.5.sp,
                    color = AgySettingsColors.TextSecondary
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { requestPinWidget(ChatsWidgetReceiver::class.java, ChatsWidget(), "Chats") },
                        border = BorderStroke(1.dp, AgySettingsColors.CardBorder)
                    ) {
                        Icon(Icons.Outlined.Widgets, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pin Chats Widget", color = AgySettingsColors.TextPrimary, fontSize = 12.5.sp)
                    }
                    OutlinedButton(
                        onClick = { requestPinWidget(ActionsWidgetReceiver::class.java, ActionsWidget(), "Quick actions") },
                        border = BorderStroke(1.dp, AgySettingsColors.CardBorder)
                    ) {
                        Icon(Icons.Outlined.Widgets, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pin Actions Widget", color = AgySettingsColors.TextPrimary, fontSize = 12.5.sp)
                    }
                    OutlinedButton(
                        onClick = { requestPinWidget(ScriptsWidgetReceiver::class.java, ScriptsWidget(), "Scripts") },
                        border = BorderStroke(1.dp, AgySettingsColors.CardBorder)
                    ) {
                        Icon(Icons.Outlined.Widgets, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pin Scripts Widget", color = AgySettingsColors.TextPrimary, fontSize = 12.5.sp)
                    }
                }
            }
        }

        // Quick Actions widget buttons + Desktop Shortcut pinning
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = AgySettingsColors.CardBg,
            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Quick Actions & One-Tap Shortcuts", fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary)
                Text("Toggle buttons shown in Quick Actions widget, or pin any button to your home screen.", fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
                HomeActionId.entries.filter { it != HomeActionId.SCRIPT }.forEach { actionId ->
                    val item = HomeActionItem(actionId)
                    val checked = quickActions.any { it.storageKey() == item.storageKey() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val next = if (checked) {
                                    if (quickActions.size > 1) quickActions.filterNot { it.storageKey() == item.storageKey() } else quickActions
                                } else {
                                    if (quickActions.size < 9) quickActions + item else quickActions
                                }
                                quickActions = next
                                HomePrefs.saveQuickActions(context, next)
                                HomeWidgets.updateAllAsync(context)
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Icon(
                            painter = painterResource(HomeIcons.drawableFor(item.iconKey)),
                            contentDescription = null,
                            tint = AgySettingsColors.GeminiBlue,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(item.label, fontSize = 13.5.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
                        IconButton(
                            onClick = {
                                if (!HomeShortcuts.pinAction(context, item)) {
                                    Toast.makeText(context, "Launcher does not support pinned shortcuts.", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Outlined.PushPin, contentDescription = "Pin shortcut", tint = AgySettingsColors.TextSecondary, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }

        // Chats Widget configuration
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = AgySettingsColors.CardBg,
            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Chats Widget", fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary)
                Text("Maximum chats shown: $chatsLimit", fontSize = 12.5.sp, color = AgySettingsColors.TextSecondary)
                Slider(
                    value = chatsLimit.toFloat(),
                    onValueChange = {
                        val n = it.roundToInt().coerceIn(2, 12)
                        chatsLimit = n
                        HomePrefs.setChatsLimit(context, n)
                    },
                    onValueChangeFinished = { HomeWidgets.updateAllAsync(context) },
                    valueRange = 2f..12f,
                    steps = 9
                )
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Pinned chats only", fontSize = 13.5.sp, color = AgySettingsColors.TextPrimary)
                        Text("Only show starred/pinned conversations.", fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
                    }
                    Switch(
                        checked = pinnedOnly,
                        onCheckedChange = {
                            pinnedOnly = it
                            HomePrefs.setChatsPinnedOnly(context, it)
                            HomeWidgets.updateAllAsync(context)
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = AgySettingsColors.GeminiBlue)
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Show status indicator", fontSize = 13.5.sp, color = AgySettingsColors.TextPrimary)
                        Text("Show working/done icon beside chat titles.", fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
                    }
                    Switch(
                        checked = showStatusDot,
                        onCheckedChange = {
                            showStatusDot = it
                            HomePrefs.setShowStatusDot(context, it)
                            HomeWidgets.updateAllAsync(context)
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = AgySettingsColors.GeminiBlue)
                    )
                }
                if (cachedChats.isNotEmpty()) {
                    HorizontalDivider(color = AgySettingsColors.CardBorder)
                    Text("Pin a recent chat to your home screen:", fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
                    cachedChats.take(5).forEach { entry ->
                        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(entry.title, fontSize = 12.5.sp, color = AgySettingsColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            TextButton(
                                onClick = {
                                    if (!HomeShortcuts.pinChat(context, entry.sessionId, entry.title, entry.cascadeId)) {
                                        Toast.makeText(context, "Pinned shortcuts unsupported by launcher.", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) { Text("Pin", fontSize = 12.sp) }
                        }
                    }
                }
            }
        }

        // ~/.shortcuts Scripts & Device Controls
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = AgySettingsColors.CardBg,
            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Scripts (~/.shortcuts)", fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary)
                        Text(
                            "Files in ~/.shortcuts run in Terminal; ~/.shortcuts/tasks run headless and also appear in Android Device Controls.",
                            fontSize = 12.sp,
                            color = AgySettingsColors.TextSecondary
                        )
                    }
                    IconButton(onClick = { scope.launch { HomeScripts.refresh(context); HomeWidgets.updateScripts(context) } }) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh", tint = AgySettingsColors.TextSecondary)
                    }
                    IconButton(onClick = { showNewScriptDialog = true }) {
                        Icon(Icons.Outlined.Add, contentDescription = "New script", tint = AgySettingsColors.GeminiBlue)
                    }
                }

                if (scripts.isEmpty()) {
                    Text(
                        "No scripts found yet. Tap + to create a starter script in ~/.shortcuts.",
                        fontSize = 12.5.sp,
                        color = AgySettingsColors.TextSecondary
                    )
                } else {
                    scripts.forEach { s ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = AgySettingsColors.CardBgElevated,
                            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    if (s.inTasksDir) Icons.Outlined.PlayArrow else Icons.Outlined.Terminal,
                                    contentDescription = null,
                                    tint = AgySettingsColors.GeminiBlue,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(s.name, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
                                    Text(
                                        s.path,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = AgySettingsColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TextButton(
                                    onClick = { HomeScripts.run(context, s, foregroundTerminal = !s.inTasksDir) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) { Text("Run", fontSize = 12.sp) }
                                IconButton(
                                    onClick = { HomeShortcuts.pinScript(context, s, inTerminal = !s.inTasksDir) },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(Icons.Outlined.PushPin, contentDescription = "Pin script", tint = AgySettingsColors.TextSecondary, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (showNewScriptDialog) {
        var scriptName by remember { mutableStateOf("hello.sh") }
        var scriptBody by remember { mutableStateOf("#!/data/data/${context.packageName}/files/usr/bin/sh\necho \"Hello from Agentra!\"\n") }
        var inTasks by remember { mutableStateOf(true) }

        AlertDialog(
            onDismissRequest = { showNewScriptDialog = false },
            containerColor = AgySettingsColors.CardBg,
            title = { Text("Create Shortcut Script", color = AgySettingsColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = scriptName,
                        onValueChange = { scriptName = it },
                        label = { Text("Filename") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = scriptBody,
                        onValueChange = { scriptBody = it },
                        label = { Text("Shell script") },
                        minLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { inTasks = !inTasks },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = inTasks, onCheckedChange = { inTasks = it })
                        Text("Background task (~/.shortcuts/tasks)", fontSize = 12.5.sp, color = AgySettingsColors.TextPrimary)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = scriptName.isNotBlank(),
                    onClick = {
                        HomeScripts.createSample(context, scriptName, scriptBody, inTasks)
                            .onSuccess {
                                HomeWidgets.updateAllAsync(context)
                                Toast.makeText(context, "Saved ${it.name}", Toast.LENGTH_SHORT).show()
                                showNewScriptDialog = false
                            }
                            .onFailure {
                                Toast.makeText(context, it.message ?: "Failed", Toast.LENGTH_SHORT).show()
                            }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.GeminiBlue)
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showNewScriptDialog = false }) { Text("Cancel") }
            }
        )
    }
}
