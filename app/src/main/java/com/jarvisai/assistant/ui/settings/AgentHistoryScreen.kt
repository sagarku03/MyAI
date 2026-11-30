package com.jarvisai.assistant.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.data.memory.AgentMemory
import com.jarvisai.assistant.data.memory.MemoryBridgeClient
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private const val HISTORY_EDIT_LIMIT = 300_000

/**
 * Settings → Agent Memory & History → Saved chats indexed by the Go bridge (`~/.agentra/memory/history`).
 */
@Composable
fun AgentHistoryScreen() {
    val saveHistory by AgentMemory.saveHistory.collectAsState()
    val changes by AgentMemory.changes.collectAsState()
    val scope = rememberCoroutineScope()

    var reload by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var chats by remember { mutableStateOf<List<MemoryBridgeClient.HistoryChat>>(emptyList()) }
    var filter by remember { mutableStateOf("") }
    var openChat by remember { mutableStateOf<Pair<MemoryBridgeClient.HistoryChat, String>?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(changes, reload) {
        loading = true
        val r = MemoryBridgeClient.historyList()
        ensureActive()
        r.onSuccess { chats = it; loadError = null }
            .onFailure { loadError = it.message ?: "Could not reach bridge" }
        loading = false
    }

    val q = filter.trim()
    val shown = remember(chats, q) {
        if (q.isEmpty()) chats
        else chats.filter { c ->
            c.title.contains(q, ignoreCase = true) ||
                c.projectName.contains(q, ignoreCase = true) ||
                c.agent.contains(q, ignoreCase = true)
        }
    }

    Column(Modifier.fillMaxSize().bouncyVerticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Saved user & assistant chat summaries searchable across all agents via `~/.agentra/memory/history`.",
            fontSize = 12.5.sp,
            color = AgySettingsColors.TextSecondary
        )
        if (!saveHistory) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = AgySettingsColors.Warning.copy(alpha = 0.12f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "History recording is currently OFF in Agent Memory settings.",
                    fontSize = 12.sp,
                    color = AgySettingsColors.Warning,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = filter,
                onValueChange = { filter = it },
                placeholder = { Text("Filter saved chats…") },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = {
                    if (filter.isNotEmpty()) IconButton(onClick = { filter = "" }) { Icon(Icons.Outlined.Close, "Clear") }
                },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = { confirmClear = true }, enabled = chats.isNotEmpty()) {
                Icon(Icons.Outlined.DeleteSweep, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Clear")
            }
        }

        if (loading) {
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
        }
        loadError?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }

        shown.forEach { c ->
            Surface(
                onClick = {
                    scope.launch {
                        MemoryBridgeClient.historyGet(c.chatId).onSuccess { openChat = it }
                    }
                },
                shape = RoundedCornerShape(14.dp),
                color = AgySettingsColors.CardBg,
                border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(c.title.ifBlank { c.chatId }, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${c.agent.uppercase()} · ${c.projectName.ifBlank { "Global" }}", fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
                    }
                    IconButton(
                        onClick = {
                            scope.launch {
                                MemoryBridgeClient.deleteHistory(c.chatId).onSuccess { AgentMemory.changed(); reload++ }
                            }
                        },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(Icons.Outlined.Delete, "Delete", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }

    openChat?.let { (chat, initialText) ->
        var text by remember(chat.chatId) { mutableStateOf(initialText) }
        val editable = initialText.length <= HISTORY_EDIT_LIMIT
        AlertDialog(
            onDismissRequest = { openChat = null },
            title = { Text(chat.title.ifBlank { chat.chatId }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (editable) text = it },
                    readOnly = !editable,
                    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)
                )
            },
            confirmButton = {
                if (editable) {
                    TextButton(onClick = {
                        scope.launch {
                            MemoryBridgeClient.historySave(chat.chatId, text).onSuccess { AgentMemory.changed(); reload++ }
                            openChat = null
                        }
                    }) { Text("Save") }
                }
            },
            dismissButton = { TextButton(onClick = { openChat = null }) { Text("Close") } }
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear all saved history?") },
            text = { Text("All indexed agent chat summaries in ~/.agentra/memory/history will be removed.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        MemoryBridgeClient.historyClear().onSuccess { AgentMemory.changed(); reload++ }
                        confirmClear = false
                    }
                }) { Text("Clear all", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }
}
