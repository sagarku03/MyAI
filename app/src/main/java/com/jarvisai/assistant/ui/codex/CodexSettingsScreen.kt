package com.jarvisai.assistant.ui.codex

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
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.agent.codex.CodexBridgeClient
import com.jarvisai.assistant.agent.codex.CodexConfigState
import com.jarvisai.assistant.agent.codex.CodexPreferences
import com.jarvisai.assistant.agent.codex.CodexStatus
import com.jarvisai.assistant.agent.opencode.a
import com.jarvisai.assistant.agent.opencode.obj
import com.jarvisai.assistant.agent.opencode.str
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.settings.AgySettingsColors
import kotlinx.coroutines.launch

/**
 * Settings → OpenAI Codex: bridge status, CLI install/restart, model & reasoning effort,
 * approval policy, sandbox mode, working directory, and Codex MCP servers.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CodexSettingsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { CodexPreferences(context) }
    val client = remember { CodexBridgeClient() }
    val cfg by prefs.state.collectAsState()

    var status by remember { mutableStateOf<CodexStatus?>(null) }
    var statusError by remember { mutableStateOf<String?>(null) }
    var mcpServers by remember { mutableStateOf<List<String>>(emptyList()) }
    var workDirDraft by remember(cfg.workingDirectory) { mutableStateOf(cfg.workingDirectory) }
    var busy by remember { mutableStateOf(false) }

    fun refresh() {
        scope.launch {
            busy = true
            client.status()
                .onSuccess { st ->
                    status = st
                    statusError = null
                }
                .onFailure { statusError = it.message ?: "Bridge offline" }
            client.rpc("config/mcpServer/list").onSuccess { res ->
                val list = res.obj().a("data").orEmpty().mapNotNull { it.obj()?.str("name") }
                mcpServers = list
            }
            busy = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    Column(
        Modifier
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
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.AccountCircle, null, tint = AgySettingsColors.QuotaGreen, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Codex CLI & Bridge Server", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
                    IconButton(onClick = { refresh() }, enabled = !busy) { Icon(Icons.Outlined.Refresh, "Refresh") }
                }
                val st = status
                Text(
                    when {
                        statusError != null -> "Bridge offline ($statusError)"
                        st == null -> "Checking…"
                        st.running -> "Running · ${st.version ?: st.binary ?: "codex"}"
                        st.installed -> "Installed (${st.version ?: "codex"}) · stopped"
                        else -> "Codex CLI not installed on bridge"
                    },
                    fontSize = 12.5.sp,
                    color = if (st?.running == true) AgySettingsColors.QuotaGreen else AgySettingsColors.TextSecondary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                client.startCliJob("install")
                                    .onSuccess { Toast.makeText(context, "Codex install/update started on bridge", Toast.LENGTH_SHORT).show() }
                                    .onFailure { Toast.makeText(context, "Failed: ${it.message}", Toast.LENGTH_SHORT).show() }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.QuotaGreen)
                    ) { Text("Install / Update") }

                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                client.restart()
                                    .onSuccess { refresh() }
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
                    Icon(Icons.Outlined.Psychology, null, tint = AgySettingsColors.GeminiBlue, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Model & Reasoning Effort", fontWeight = FontWeight.Bold, fontSize = 14.5.sp, color = AgySettingsColors.TextPrimary)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CodexPreferences.SUPPORTED_MODELS.forEach { m ->
                        FilterChip(
                            selected = cfg.model == m,
                            onClick = { prefs.setModel(m) },
                            label = { Text(m, fontSize = 12.sp) }
                        )
                    }
                }
                HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
                Text("Reasoning Effort (${cfg.reasoningEffort})", fontSize = 13.sp, color = AgySettingsColors.TextPrimary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("low", "medium", "high").forEach { eff ->
                        FilterChip(
                            selected = cfg.reasoningEffort == eff,
                            onClick = { prefs.setReasoningEffort(eff) },
                            label = { Text(eff.replaceFirstChar { it.uppercase() }) }
                        )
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
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Security, null, tint = AgySettingsColors.Warning, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Approval Policy & Sandbox", fontWeight = FontWeight.Bold, fontSize = 14.5.sp, color = AgySettingsColors.TextPrimary)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CodexConfigState.ApprovalPolicy.entries.forEach { policy ->
                        FilterChip(
                            selected = cfg.approvalPolicy == policy,
                            onClick = { prefs.setApprovalPolicy(policy) },
                            label = { Text(policy.label, fontSize = 11.5.sp) }
                        )
                    }
                }
                HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CodexConfigState.SandboxMode.entries.forEach { sb ->
                        FilterChip(
                            selected = cfg.sandboxMode == sb,
                            onClick = { prefs.setSandboxMode(sb) },
                            label = { Text(sb.label, fontSize = 11.5.sp) }
                        )
                    }
                }
                HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
                OutlinedTextField(
                    value = workDirDraft,
                    onValueChange = { workDirDraft = it },
                    label = { Text("Working Directory Override") },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(onClick = {
                    prefs.setWorkingDirectory(workDirDraft.trim())
                    Toast.makeText(context, "Codex working directory updated", Toast.LENGTH_SHORT).show()
                }) { Text("Save Working Directory") }
            }
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = AgySettingsColors.CardBg,
            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Hub, null, tint = AgySettingsColors.Info, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Codex MCP Servers (${mcpServers.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = AgySettingsColors.TextPrimary)
                }
                if (mcpServers.isEmpty()) {
                    Text("No active Codex MCP servers reported by bridge.", fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
                } else {
                    mcpServers.forEach { name ->
                        Text("• $name", fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, color = AgySettingsColors.TextPrimary)
                    }
                }
            }
        }
    }
}
