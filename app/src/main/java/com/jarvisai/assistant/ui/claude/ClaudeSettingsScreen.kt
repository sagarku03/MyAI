package com.jarvisai.assistant.ui.claude

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.agent.claude.ClaudeAccountManager
import com.jarvisai.assistant.agent.claude.ClaudeBridgeClient
import com.jarvisai.assistant.agent.claude.ClaudeConfigManager
import com.jarvisai.assistant.agent.claude.ClaudeLoginState
import com.jarvisai.assistant.agent.claude.ClaudePreferences
import com.jarvisai.assistant.agent.claude.ClaudeQuotaGroups
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.components.mergedIntoRow
import com.jarvisai.assistant.ui.components.toggleRowSemantics
import com.jarvisai.assistant.ui.settings.AgySettingsColors
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val CLAUDE_MODELS = listOf(
    "claude-sonnet-4-5-20250929",
    "claude-opus-4-1-20250805",
    "claude-haiku-4-5-20251001"
)

private val CLAUDE_BUDGETS = listOf(0, 2048, 4096, 8192, 16384, 32768)

/**
 * Full Settings → Claude Code management screen backed by [ClaudeBridgeClient],
 * [ClaudeAccountManager], [ClaudeConfigManager], [ClaudePreferences], and [ClaudeQuotaGroups].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClaudeSettingsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { ClaudeBridgeClient() }
    val prefs = remember(context) { ClaudePreferences(context) }

    val loginState by ClaudeAccountManager.loginState.collectAsState()
    val cliStatus by ClaudeAccountManager.cliStatus.collectAsState()
    val settingsState by ClaudeConfigManager.settings.collectAsState()
    val rateLimits by ClaudeQuotaGroups.rateLimits.collectAsState()
    val voiceLang by prefs.voiceLanguage.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Account & CLI", "Defaults", "Providers", "MCP & Plugins", "Memory & Sandbox")

    var apiKeyInput by remember { mutableStateOf("") }
    var bridgeBusy by remember { mutableStateOf(false) }
    var bridgeMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        ClaudeConfigManager.loadSettings(context)
        ClaudeAccountManager.refreshAuthStatus(context)
    }

    Column(Modifier.fillMaxSize()) {
        ScrollableTabRow(
            selectedTabIndex = selectedTab,
            containerColor = AgySettingsColors.BgCanvas,
            edgePadding = 12.dp
        ) {
            tabs.forEachIndexed { idx, label ->
                Tab(
                    selected = selectedTab == idx,
                    onClick = { selectedTab = idx },
                    text = { Text(label, fontSize = 13.sp, maxLines = 1) }
                )
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .bouncyVerticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            bridgeMessage?.let { msg ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AgySettingsColors.Info.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth().clickable { bridgeMessage = null }
                ) {
                    Text(msg, fontSize = 12.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.padding(12.dp))
                }
            }

            when (selectedTab) {
                0 -> {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = AgySettingsColors.CardBg,
                        border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.AccountCircle, null, tint = AgySettingsColors.Terracotta, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Claude Code CLI & Account", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            bridgeBusy = true
                                            ClaudeAccountManager.refreshAuthStatus(context)
                                            bridgeBusy = false
                                        }
                                    },
                                    enabled = !bridgeBusy
                                ) { Icon(Icons.Outlined.Refresh, "Refresh") }
                            }

                            val statusLabel = when (val st = loginState) {
                                is ClaudeLoginState.LoggedIn -> "Signed in: ${st.email} (${st.plan})"
                                is ClaudeLoginState.Checking -> "Checking authentication…"
                                is ClaudeLoginState.AwaitingOAuthCallback -> "OAuth awaiting callback…"
                                is ClaudeLoginState.Error -> "Error: ${st.message}"
                                is ClaudeLoginState.LoggedOut -> "Signed out"
                            }
                            Text(statusLabel, fontSize = 13.sp, color = AgySettingsColors.TextPrimary)
                            Text(
                                "CLI: ${if (cliStatus.installed) cliStatus.version ?: "Installed" else "Not detected locally"}",
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                color = AgySettingsColors.TextSecondary
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            bridgeBusy = true
                                            client.startCliJob("install")
                                                .onSuccess { bridgeMessage = "Claude Code CLI install/update queued on bridge." }
                                                .onFailure { bridgeMessage = "Bridge CLI job failed: ${it.message}" }
                                            bridgeBusy = false
                                        }
                                    },
                                    enabled = !bridgeBusy
                                ) { Text("Install / Update CLI") }

                                if (loginState is ClaudeLoginState.LoggedIn) {
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                ClaudeAccountManager.logout(context)
                                                client.logout()
                                                bridgeMessage = "Signed out of Claude Code."
                                            }
                                        }
                                    ) { Text("Sign Out", color = MaterialTheme.colorScheme.error) }
                                }
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = AgySettingsColors.CardBg,
                        border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Key, null, tint = AgySettingsColors.GeminiBlue, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Anthropic API Key (`~/.claude/settings.json`)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary)
                            }
                            OutlinedTextField(
                                value = apiKeyInput,
                                onValueChange = { apiKeyInput = it },
                                label = { Text("sk-ant-…") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                enabled = apiKeyInput.isNotBlank() && !bridgeBusy,
                                onClick = {
                                    scope.launch {
                                        val ok = ClaudeAccountManager.saveAnthropicApiKey(context, apiKeyInput)
                                        if (ok) {
                                            apiKeyInput = ""
                                            Toast.makeText(context, "Saved Anthropic API key", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.GeminiBlue)
                            ) { Text("Save API Key") }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = AgySettingsColors.CardBg,
                        border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Session Usage & Quotas", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary)
                            Text("5-hour remaining: ${(rateLimits.fiveHourWindowRemainingFraction * 100).toInt()}%", fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
                            LinearProgressIndicator(
                                progress = { rateLimits.fiveHourWindowRemainingFraction.toFloat().coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text("7-day remaining: ${(rateLimits.sevenDayWindowRemainingFraction * 100).toInt()}%", fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
                            LinearProgressIndicator(
                                progress = { rateLimits.sevenDayWindowRemainingFraction.toFloat().coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                1 -> {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = AgySettingsColors.CardBg,
                        border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Psychology, null, tint = AgySettingsColors.GeminiPurple, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Default Model & Thinking Budget", fontWeight = FontWeight.Bold, fontSize = 14.5.sp, color = AgySettingsColors.TextPrimary)
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                CLAUDE_MODELS.forEach { m ->
                                    FilterChip(
                                        selected = settingsState.selectedModel == m,
                                        onClick = { scope.launch { ClaudeConfigManager.updatePreferences(context, selectedModel = m) } },
                                        label = { Text(m.substringAfter("claude-").substringBefore("-20"), fontSize = 12.sp) }
                                    )
                                }
                            }
                            HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
                            Text("Thinking Budget Tokens (${settingsState.thinkingBudgetTokens})", fontSize = 13.sp, color = AgySettingsColors.TextPrimary)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                CLAUDE_BUDGETS.forEach { b ->
                                    FilterChip(
                                        selected = settingsState.thinkingBudgetTokens == b,
                                        onClick = { scope.launch { ClaudeConfigManager.updatePreferences(context, thinkingBudgetTokens = b) } },
                                        label = { Text(if (b == 0) "Off" else "$b", fontSize = 12.sp) }
                                    )
                                }
                            }
                            HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
                            Row(
                                Modifier.toggleRowSemantics(settingsState.autoApproveBashInSession, { checked ->
                                    scope.launch { ClaudeConfigManager.updatePreferences(context, autoApproveBashInSession = checked) }
                                }),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Auto-approve Bash & Edits in Session", fontSize = 13.5.sp, color = AgySettingsColors.TextPrimary)
                                    Text("Passes --dangerously-skip-permissions to CLI invocations", fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
                                }
                                Switch(
                                    checked = settingsState.autoApproveBashInSession,
                                    onCheckedChange = { checked ->
                                        scope.launch { ClaudeConfigManager.updatePreferences(context, autoApproveBashInSession = checked) }
                                    },
                                    modifier = Modifier.mergedIntoRow()
                                )
                            }
                            HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
                            Text("Dictation Voice Language: $voiceLang", fontSize = 13.sp, color = AgySettingsColors.TextPrimary)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("en" to "English", "hi" to "Hindi", "es" to "Spanish", "fr" to "French").forEach { (code, name) ->
                                    FilterChip(selected = voiceLang == code, onClick = { prefs.setVoiceLanguage(code) }, label = { Text(name) })
                                }
                            }
                        }
                    }
                }

                2 -> ClaudeProvidersTab(client = client, onStatusMessage = { bridgeMessage = it })
                3 -> ClaudeMcpAndPluginsTab(client = client, onStatusMessage = { bridgeMessage = it })
                4 -> ClaudeMemoryAndSandboxTab(client = client, onStatusMessage = { bridgeMessage = it })
            }
        }
    }
}

@Composable
private fun ClaudeProvidersTab(client: ClaudeBridgeClient, onStatusMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var providers by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var addDialog by remember { mutableStateOf(false) }

    fun reload() {
        scope.launch {
            loading = true
            client.getProviders()
                .onSuccess { obj ->
                    val arr = obj.optJSONArray("providers") ?: JSONArray()
                    providers = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                    error = null
                }
                .onFailure { error = it.message ?: "Could not reach bridge" }
            loading = false
        }
    }

    LaunchedEffect(Unit) { reload() }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Custom Anthropic-compatible Providers", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
            Button(onClick = { addDialog = true }, colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.GeminiBlue)) {
                Icon(Icons.Outlined.Add, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add")
            }
        }
        if (loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        error?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
        if (!loading && providers.isEmpty() && error == null) {
            Text("No custom Claude providers configured on the bridge.", fontSize = 12.5.sp, color = AgySettingsColors.TextSecondary)
        }
        providers.forEach { p ->
            val id = p.optString("id")
            val name = p.optString("name", id)
            val baseUrl = p.optString("base_url")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = AgySettingsColors.CardBg,
                border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary)
                        Text(baseUrl, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = AgySettingsColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (id.isNotBlank()) {
                        IconButton(onClick = {
                            scope.launch {
                                client.deleteProvider(id).onSuccess { reload() }.onFailure { onStatusMessage(it.message ?: "Delete failed") }
                            }
                        }) { Icon(Icons.Outlined.Delete, "Delete", tint = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }

    if (addDialog) {
        var name by remember { mutableStateOf("") }
        var baseUrl by remember { mutableStateOf("") }
        var apiKey by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addDialog = false },
            title = { Text("Add Claude Custom Provider") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Display Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(baseUrl, { baseUrl = it }, label = { Text("Base URL (e.g. https://openrouter.ai/api)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(apiKey, { apiKey = it }, label = { Text("API Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && baseUrl.isNotBlank(), onClick = {
                    scope.launch {
                        client.saveProvider(JSONObject().put("name", name).put("base_url", baseUrl).put("api_key", apiKey))
                            .onSuccess { addDialog = false; reload() }
                            .onFailure { onStatusMessage("Failed: ${it.message}") }
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { addDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ClaudeMcpAndPluginsTab(client: ClaudeBridgeClient, onStatusMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var mcpServers by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var plugins by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }

    fun reload() {
        scope.launch {
            client.getMcpServers()
                .onSuccess { obj ->
                    val arr = obj.optJSONArray("servers") ?: JSONArray()
                    mcpServers = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                    error = null
                }
                .onFailure { error = it.message }
            client.getPlugins().onSuccess { obj ->
                val arr = obj.optJSONArray("plugins") ?: JSONArray()
                plugins = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            }
        }
    }

    LaunchedEffect(Unit) { reload() }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Hub, null, tint = AgySettingsColors.GeminiBlue, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Claude MCP Servers (${mcpServers.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
            IconButton(onClick = { reload() }) { Icon(Icons.Outlined.Refresh, "Refresh") }
        }
        error?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
        mcpServers.forEach { s ->
            val name = s.optString("name")
            val enabled = s.optBoolean("enabled", true)
            val status = s.optString("status", if (enabled) "enabled" else "disabled")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = AgySettingsColors.CardBg,
                border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary)
                        Text(status, fontSize = 11.5.sp, color = if (enabled) AgySettingsColors.QuotaGreen else AgySettingsColors.TextSecondary)
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { on ->
                            scope.launch {
                                client.setMcpServerEnabled(name, on).onSuccess { reload() }.onFailure { onStatusMessage(it.message ?: "Failed") }
                            }
                        }
                    )
                }
            }
        }

        HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Extension, null, tint = AgySettingsColors.GeminiPurple, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Installed Claude Plugins (${plugins.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary)
        }
        plugins.forEach { pl ->
            val id = pl.optString("id", pl.optString("name"))
            val enabled = pl.optBoolean("enabled", true)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = AgySettingsColors.CardBg,
                border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(pl.optString("name", id), fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary)
                        Text(pl.optString("marketplace", "installed"), fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { on ->
                            scope.launch {
                                client.pluginAction(if (on) "enable" else "disable", JSONObject().put("id", id))
                                    .onSuccess { reload() }
                                    .onFailure { onStatusMessage(it.message ?: "Action failed") }
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ClaudeMemoryAndSandboxTab(client: ClaudeBridgeClient, onStatusMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var memoryContent by remember { mutableStateOf("") }
    var sandboxInfo by remember { mutableStateOf("Checking sandbox…") }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        client.getMemory("user")
            .onSuccess { obj -> memoryContent = obj.optString("content") }
        client.getSandbox()
            .onSuccess { obj ->
                val enabled = obj.optBoolean("enabled", false)
                val deps = obj.optString("summary", if (enabled) "Available" else "Not configured")
                sandboxInfo = "Bubblewrap / Sandbox: $deps"
            }
            .onFailure { sandboxInfo = "Bridge offline (${it.message ?: "unavailable"})" }
        loading = false
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = AgySettingsColors.CardBg,
            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Security, null, tint = AgySettingsColors.AccentTeal, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text(sandboxInfo, fontSize = 12.5.sp, color = AgySettingsColors.TextPrimary)
            }
        }

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = AgySettingsColors.CardBg,
            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Memory, null, tint = AgySettingsColors.GeminiBlue, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("User CLAUDE.md (`~/.claude/CLAUDE.md`)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary)
                }
                if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                OutlinedTextField(
                    value = memoryContent,
                    onValueChange = { memoryContent = it },
                    minLines = 6,
                    maxLines = 14,
                    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp)
                )
                Button(
                    onClick = {
                        scope.launch {
                            client.saveMemory("user", null, memoryContent)
                                .onSuccess { onStatusMessage("Saved CLAUDE.md on bridge.") }
                                .onFailure { onStatusMessage("Save failed: ${it.message}") }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.GeminiBlue)
                ) { Text("Save CLAUDE.md") }
            }
        }
    }
}
