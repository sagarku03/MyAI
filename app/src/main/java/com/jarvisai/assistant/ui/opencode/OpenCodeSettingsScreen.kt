package com.jarvisai.assistant.ui.opencode

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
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
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.agent.opencode.OpenCodeAuth
import com.jarvisai.assistant.agent.opencode.OpenCodeBridgeApi
import com.jarvisai.assistant.agent.opencode.OpenCodeCustomProvider
import com.jarvisai.assistant.agent.opencode.OpenCodeMcpServer
import com.jarvisai.assistant.agent.opencode.OpenCodePreferences
import com.jarvisai.assistant.agent.opencode.OpenCodeStatus
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.settings.AgySettingsColors
import kotlinx.coroutines.launch

/**
 * Settings → OpenCode: server/CLI lifecycle, built-in & custom OpenAI/Anthropic providers,
 * default agent (`build` / `plan`) & approval mode, and OpenCode MCP servers.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OpenCodeSettingsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val auth = remember(context) { OpenCodeAuth(context) }
    val prefs = remember(context) { OpenCodePreferences(context) }

    val providers by auth.providers.collectAsState()
    val activeProviderId by auth.activeProviderId.collectAsState()
    val agentMode by prefs.agent.collectAsState()
    val permMode by prefs.permissionMode.collectAsState()
    val defaultModel by prefs.model.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Server & Agent", "Built-in Providers", "Custom Providers", "MCP Servers")

    var status by remember { mutableStateOf<OpenCodeStatus?>(null) }
    var statusError by remember { mutableStateOf<String?>(null) }
    var customProviders by remember { mutableStateOf<List<OpenCodeCustomProvider>>(emptyList()) }
    var mcpServers by remember { mutableStateOf<List<OpenCodeMcpServer>>(emptyList()) }
    var loadingBridge by remember { mutableStateOf(true) }

    var editingKeyFor by remember { mutableStateOf<String?>(null) }
    var addCustomDialog by remember { mutableStateOf(false) }

    fun refreshBridge() {
        scope.launch {
            loadingBridge = true
            OpenCodeBridgeApi.status()
                .onSuccess { status = it; statusError = null }
                .onFailure { statusError = it.message ?: "Bridge offline" }
            OpenCodeBridgeApi.customProviders().onSuccess { customProviders = it }
            OpenCodeBridgeApi.mcpList().onSuccess { mcpServers = it }
            loadingBridge = false
        }
    }

    LaunchedEffect(Unit) { refreshBridge() }

    Column(Modifier.fillMaxSize()) {
        ScrollableTabRow(selectedTabIndex = selectedTab, containerColor = AgySettingsColors.BgCanvas, edgePadding = 12.dp) {
            tabs.forEachIndexed { idx, label ->
                Tab(selected = selectedTab == idx, onClick = { selectedTab = idx }, text = { Text(label, fontSize = 13.sp, maxLines = 1) })
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .bouncyVerticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (selectedTab) {
                0 -> {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = AgySettingsColors.CardBg,
                        border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Dns, null, tint = AgySettingsColors.AccentIndigo, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("OpenCode Bridge Server", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
                                IconButton(onClick = { refreshBridge() }) { Icon(Icons.Outlined.Refresh, "Refresh") }
                            }
                            val st = status
                            Text(
                                when {
                                    statusError != null -> "Bridge offline ($statusError)"
                                    st == null -> "Checking…"
                                    st.running -> "Running · ${st.version ?: "opencode"}"
                                    st.installed -> "Installed · stopped"
                                    else -> "OpenCode CLI not installed on bridge"
                                },
                                fontSize = 12.5.sp,
                                color = if (st?.running == true) AgySettingsColors.QuotaGreen else AgySettingsColors.TextSecondary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        scope.launch {
                                            OpenCodeBridgeApi.startCliJob("install")
                                                .onSuccess { Toast.makeText(context, "OpenCode install/update started", Toast.LENGTH_SHORT).show() }
                                                .onFailure { Toast.makeText(context, "Failed: ${it.message}", Toast.LENGTH_SHORT).show() }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.AccentIndigo)
                                ) { Text("Install / Update") }
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            OpenCodeBridgeApi.restart()
                                                .onSuccess { refreshBridge() }
                                                .onFailure { Toast.makeText(context, "Restart failed: ${it.message}", Toast.LENGTH_SHORT).show() }
                                        }
                                    }
                                ) { Text("Restart Server") }
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = AgySettingsColors.CardBg,
                        border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Tune, null, tint = AgySettingsColors.GeminiBlue, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Agent & Permissions", fontWeight = FontWeight.Bold, fontSize = 14.5.sp, color = AgySettingsColors.TextPrimary)
                            }
                            Text("Default Agent Mode", fontSize = 12.5.sp, color = AgySettingsColors.TextSecondary)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("build" to "Build (edit & run)", "plan" to "Plan (read-only analysis)").forEach { (id, label) ->
                                    FilterChip(selected = agentMode == id, onClick = { prefs.setAgent(id) }, label = { Text(label) })
                                }
                            }
                            HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
                            Text("Permission Approval Mode", fontSize = 12.5.sp, color = AgySettingsColors.TextSecondary)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(
                                    OpenCodePreferences.MODE_ASK to "Ask on edits/shell",
                                    OpenCodePreferences.MODE_DEFAULT to "OpenCode Default",
                                    OpenCodePreferences.MODE_AUTO to "Auto-approve all"
                                ).forEach { (mode, label) ->
                                    FilterChip(selected = permMode == mode, onClick = { prefs.setPermissionMode(mode) }, label = { Text(label) })
                                }
                            }
                            if (defaultModel.isNotBlank()) {
                                HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
                                Text("Default Model: $defaultModel", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = AgySettingsColors.Info)
                            }
                        }
                    }
                }

                1 -> {
                    providers.forEach { p ->
                        val isActive = p.providerId == activeProviderId
                        Surface(
                            onClick = {
                                auth.selectProvider(p.providerId)
                                prefs.setModel("${p.providerId}/${p.selectedModel}")
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = AgySettingsColors.CardBg,
                            border = BorderStroke(1.dp, if (isActive) AgySettingsColors.GeminiBlue else AgySettingsColors.CardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(p.displayName, fontWeight = FontWeight.Bold, fontSize = 14.5.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
                                    Text(
                                        if (isActive) "Active" else if (p.isAuthenticated) "Configured" else "Tap to select",
                                        fontSize = 11.5.sp,
                                        color = if (isActive) AgySettingsColors.GeminiBlue else AgySettingsColors.TextSecondary
                                    )
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    p.availableModels.forEach { m ->
                                        FilterChip(
                                            selected = p.selectedModel == m,
                                            onClick = {
                                                auth.selectProvider(p.providerId)
                                                auth.updateProviderCredential(p.providerId, p.apiKeyOrToken, m)
                                                prefs.setModel("${p.providerId}/$m")
                                            },
                                            label = { Text(m, fontSize = 11.sp) }
                                        )
                                    }
                                }
                                OutlinedButton(onClick = { editingKeyFor = p.providerId }) {
                                    Icon(Icons.Outlined.Key, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (p.isAuthenticated) "Update API Key" else "Set API Key")
                                }
                            }
                        }
                    }
                }

                2 -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Cloud, null, tint = AgySettingsColors.GeminiBlue, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Custom Bridge Providers (${customProviders.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
                        Button(onClick = { addCustomDialog = true }, colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.GeminiBlue)) {
                            Icon(Icons.Outlined.Add, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Add")
                        }
                    }
                    if (loadingBridge) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    customProviders.forEach { cp ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = AgySettingsColors.CardBg,
                            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("${cp.name} (${cp.kind})", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary)
                                    Text(cp.base_url, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = AgySettingsColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(onClick = {
                                    scope.launch { OpenCodeBridgeApi.deleteCustomProvider(cp.id).onSuccess { refreshBridge() } }
                                }) { Icon(Icons.Outlined.Delete, "Delete", tint = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }

                3 -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Hub, null, tint = AgySettingsColors.Info, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("OpenCode MCP Servers (${mcpServers.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
                        IconButton(onClick = { refreshBridge() }) { Icon(Icons.Outlined.Refresh, "Refresh") }
                    }
                    mcpServers.forEach { s ->
                        val enabled = s.status != "disabled"
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = AgySettingsColors.CardBg,
                            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(s.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary)
                                    Text(s.error ?: s.status ?: "configured", fontSize = 11.5.sp, color = if (enabled) AgySettingsColors.QuotaGreen else AgySettingsColors.TextSecondary)
                                }
                                Switch(
                                    checked = enabled,
                                    onCheckedChange = { on ->
                                        scope.launch { OpenCodeBridgeApi.setMcpEnabled(s.name, on).onSuccess { refreshBridge() } }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    editingKeyFor?.let { pid ->
        val p = providers.firstOrNull { it.providerId == pid }
        var draft by remember(pid) { mutableStateOf(p?.apiKeyOrToken.orEmpty()) }
        AlertDialog(
            onDismissRequest = { editingKeyFor = null },
            title = { Text("API Key for ${p?.displayName ?: pid}") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text("API Key / Token") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    auth.updateProviderCredential(pid, draft)
                    editingKeyFor = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingKeyFor = null }) { Text("Cancel") } }
        )
    }

    if (addCustomDialog) {
        var name by remember { mutableStateOf("") }
        var kind by remember { mutableStateOf("openai") }
        var baseUrl by remember { mutableStateOf("") }
        var apiKey by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addCustomDialog = false },
            title = { Text("Add OpenCode Custom Provider") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Provider Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = kind == "openai", onClick = { kind = "openai" }, label = { Text("OpenAI") })
                        FilterChip(selected = kind == "anthropic", onClick = { kind = "anthropic" }, label = { Text("Anthropic") })
                    }
                    OutlinedTextField(baseUrl, { baseUrl = it }, label = { Text("Base URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(apiKey, { apiKey = it }, label = { Text("API Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && baseUrl.isNotBlank(), onClick = {
                    scope.launch {
                        OpenCodeBridgeApi.saveCustomProvider(
                            OpenCodeCustomProvider(name = name, kind = kind, base_url = baseUrl, api_key = apiKey)
                        ).onSuccess {
                            addCustomDialog = false
                            refreshBridge()
                        }
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { addCustomDialog = false }) { Text("Cancel") } }
        )
    }
}
