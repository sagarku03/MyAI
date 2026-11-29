package com.jarvisai.assistant.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.agent.AgentKind
import com.jarvisai.assistant.data.memory.AgentMemory
import com.jarvisai.assistant.data.memory.MemoryBridgeClient
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.components.mergedIntoRow
import com.jarvisai.assistant.ui.components.toggleRowSemantics
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
fun AgentMemoryEntryRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val enabled by AgentMemory.enabled.collectAsState()
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = AgySettingsColors.CardBg,
        border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(AgySettingsColors.GeminiBlue.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Outlined.Memory, null, tint = AgySettingsColors.GeminiBlue) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Agent Memory & History", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
                Text(
                    "Cross-agent memories & saved chats (${if (enabled) "On" else "Off"})",
                    fontSize = 12.sp,
                    color = AgySettingsColors.TextSecondary
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = AgySettingsColors.TextSecondary)
        }
    }
}

/**
 * Settings → Agent Memory & History: manages `~/.antigem/memory` synced by the Go bridge across
 * Antigravity, Claude Code, Codex, and OpenCode, plus search and entry editor.
 */
@Composable
fun AgentMemoryScreen(onOpenHistory: (() -> Unit)? = null) {
    val enabled by AgentMemory.enabled.collectAsState()
    val agents by AgentMemory.agents.collectAsState()
    val listLimit by AgentMemory.listLimit.collectAsState()
    val saveHistory by AgentMemory.saveHistory.collectAsState()
    val changes by AgentMemory.changes.collectAsState()
    val scope = rememberCoroutineScope()

    var reload by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var root by remember { mutableStateOf("") }
    var memories by remember { mutableStateOf<List<MemoryBridgeClient.Memory>>(emptyList()) }

    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<MemoryBridgeClient.SearchResult?>(null) }

    var editing by remember { mutableStateOf<MemoryBridgeClient.Memory?>(null) }
    var creating by remember { mutableStateOf(false) }

    LaunchedEffect(changes, reload) {
        loading = true
        val r = MemoryBridgeClient.list()
        ensureActive()
        r.onSuccess { (rt, list) ->
            root = rt
            memories = list
            loadError = null
        }.onFailure { loadError = it.message ?: "Could not reach bridge" }
        loading = false
    }

    LaunchedEffect(query, changes) {
        val q = query.trim()
        if (q.isEmpty()) {
            results = null
            searchError = null
            searching = false
            return@LaunchedEffect
        }
        delay(220)
        searching = true
        val r = MemoryBridgeClient.search(q)
        ensureActive()
        r.onSuccess { results = it; searchError = null }
            .onFailure { searchError = it.message ?: "Search failed" }
        searching = false
    }

    Column(Modifier.fillMaxSize().bouncyVerticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Memories written in `~/.antigem/memory` are shared across all agents via the Go bridge.",
            fontSize = 12.5.sp,
            color = AgySettingsColors.TextSecondary
        )

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = AgySettingsColors.CardBg,
            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.toggleRowSemantics(enabled, { AgentMemory.setEnabled(it) }), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Shared Agent Memory", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
                        Text("Allow agents to remember preferences across chats", fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
                    }
                    Switch(checked = enabled, onCheckedChange = { AgentMemory.setEnabled(it) }, modifier = Modifier.mergedIntoRow())
                }

                HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
                Text("Enabled for Agents", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextSecondary)
                AgentKind.entries.forEach { agent ->
                    val on = agent in agents
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { AgentMemory.setAgent(agent, !on) }
                            .semantics { role = Role.Switch; toggleableState = ToggleableState(on) }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(agent.displayName, fontSize = 13.5.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
                        Switch(checked = on, onCheckedChange = { AgentMemory.setAgent(agent, it) }, modifier = Modifier.mergedIntoRow())
                    }
                }

                HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Passive index limit", fontSize = 13.5.sp, color = AgySettingsColors.TextPrimary)
                        Text("Entries listed on first prompt ($listLimit / ${AgentMemory.MAX_LIST_LIMIT})", fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
                    }
                    IconButton(onClick = { AgentMemory.setListLimit(listLimit - 1) }, enabled = listLimit > 0) {
                        Icon(Icons.Outlined.Remove, "Decrease")
                    }
                    Text("$listLimit", fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary)
                    IconButton(onClick = { AgentMemory.setListLimit(listLimit + 1) }, enabled = listLimit < AgentMemory.MAX_LIST_LIMIT) {
                        Icon(Icons.Outlined.Add, "Increase")
                    }
                }

                HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
                Row(Modifier.toggleRowSemantics(saveHistory, { AgentMemory.setSaveHistory(it) }), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Save agent chat history", fontSize = 13.5.sp, color = AgySettingsColors.TextPrimary)
                        Text("Index user turns & replies for past-chat search", fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
                    }
                    Switch(checked = saveHistory, onCheckedChange = { AgentMemory.setSaveHistory(it) }, modifier = Modifier.mergedIntoRow())
                }

                if (onOpenHistory != null) {
                    OutlinedButton(onClick = onOpenHistory, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.History, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Browse Saved History")
                    }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search memories & history…") },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear") }
                },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = { creating = true },
                colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.GeminiBlue)
            ) {
                Icon(Icons.Outlined.Add, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add")
            }
        }

        if (root.isNotBlank()) {
            Text("Storage: $root", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = AgySettingsColors.TextSecondary)
        }

        if (loading || searching) {
            Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
        }
        loadError?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
        searchError?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }

        val shownMemories = results?.memories ?: memories
        shownMemories.forEach { m ->
            Surface(
                onClick = { editing = m },
                shape = RoundedCornerShape(14.dp),
                color = AgySettingsColors.CardBg,
                border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(m.description.ifBlank { m.name.ifBlank { m.id } }, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
                        Text(if (m.isAlways) "Always" else "Passive", fontSize = 11.sp, color = AgySettingsColors.AccentTeal)
                        IconButton(
                            onClick = {
                                scope.launch {
                                    MemoryBridgeClient.delete(m.id).onSuccess { AgentMemory.changed(); reload++ }
                                }
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Outlined.Delete, "Delete", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                        }
                    }
                    Text(m.text, fontSize = 12.5.sp, color = AgySettingsColors.TextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    if (creating || editing != null) {
        val target = editing
        var file by remember(target) { mutableStateOf(target?.file ?: "note.md") }
        var desc by remember(target) { mutableStateOf(target?.description.orEmpty()) }
        var body by remember(target) { mutableStateOf(target?.text.orEmpty()) }
        var mode by remember(target) { mutableStateOf(target?.mode ?: "always") }
        AlertDialog(
            onDismissRequest = { creating = false; editing = null },
            title = { Text(if (target == null) "New Memory" else "Edit Memory") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(desc, { desc = it }, label = { Text("Description") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(file, { file = it }, label = { Text("File name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = mode == "always", onClick = { mode = "always" }, label = { Text("Always") })
                        FilterChip(selected = mode == "passive", onClick = { mode = "passive" }, label = { Text("Passive") })
                    }
                    OutlinedTextField(body, { body = it }, label = { Text("Memory body") }, minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = body.isNotBlank(), onClick = {
                    scope.launch {
                        MemoryBridgeClient.save(
                            id = target?.id,
                            file = file.ifBlank { "note.md" },
                            scope = target?.scope ?: "global",
                            project = target?.project,
                            mode = mode,
                            description = desc.ifBlank { "Note" },
                            text = body
                        ).onSuccess {
                            AgentMemory.changed()
                            reload++
                        }
                        creating = false
                        editing = null
                    }
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { creating = false; editing = null }) { Text("Cancel") }
            }
        )
    }
}
