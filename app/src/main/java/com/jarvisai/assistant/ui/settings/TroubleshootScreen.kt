package com.jarvisai.assistant.ui.settings

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.data.clipboard.SafeClipboard
import com.jarvisai.assistant.data.debug.Troubleshoot
import com.jarvisai.assistant.data.debug.Troubleshoot.Action
import com.jarvisai.assistant.data.debug.Troubleshoot.Finding
import com.jarvisai.assistant.data.debug.Troubleshoot.Level
import com.jarvisai.assistant.data.debug.Troubleshoot.Lines
import com.jarvisai.assistant.data.debug.Troubleshoot.Result
import com.jarvisai.assistant.data.debug.Troubleshoot.Section
import com.jarvisai.assistant.terminal.LocalServerManager
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun TroubleshootScreen(onNavigate: (SettingsSection) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var runCount by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(true) }
    var step by remember { mutableStateOf("Starting checks...") }
    var result by remember { mutableStateOf<Result?>(null) }
    var pendingStopPids by remember { mutableStateOf<List<Int>?>(null) }
    val expandedSections = remember { mutableStateMapOf<Troubleshoot.Kind, Boolean>() }
    val expandedLogs = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(runCount) {
        running = true
        step = "Starting checks..."
        val res = Troubleshoot.run(context) { step = it }
        result = res
        running = false
    }

    pendingStopPids?.let { pids ->
        AlertDialog(
            onDismissRequest = { pendingStopPids = null },
            containerColor = AgySettingsColors.CardBg,
            title = { Text("Stop stray agy processes?", color = AgySettingsColors.TextPrimary) },
            text = {
                Text(
                    "Agentra will stop ${pids.joinToString { "pid $it" }} and restart its own IDE bridge and hub.",
                    fontSize = 13.sp,
                    color = AgySettingsColors.TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingStopPids = null
                        scope.launch {
                            Troubleshoot.stopAgyProcessesAndRestart(context, pids)
                            delay(1500)
                            runCount++
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Danger)
                ) { Text("Stop & Restart") }
            },
            dismissButton = {
                TextButton(onClick = { pendingStopPids = null }) { Text("Cancel") }
            }
        )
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
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Checks the IDE bridge, Antigravity hub, enabled CLI agents, proxy configuration and recent logs. Shared reports scrub tokens and private addresses.",
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = AgySettingsColors.TextSecondary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { if (!running) runCount++ },
                        enabled = !running,
                        colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.GeminiBlue),
                        modifier = Modifier.testTag("troubleshoot_rerun_btn")
                    ) {
                        if (running) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                        } else {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (running) "Checking..." else "Run Checks")
                    }
                    result?.let { r ->
                        OutlinedButton(
                            onClick = { Troubleshoot.share(context, r) },
                            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                            modifier = Modifier.testTag("troubleshoot_share_btn")
                        ) {
                            Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share .md", color = AgySettingsColors.TextPrimary)
                        }
                        IconButton(
                            onClick = {
                                val md = Troubleshoot.reportMarkdown(context, r)
                                SafeClipboard.copy(context, "Troubleshoot report", md)
                                Toast.makeText(context, "Report copied to clipboard", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy report", tint = AgySettingsColors.TextSecondary)
                        }
                    }
                }
                if (running) {
                    Text(step, fontSize = 12.sp, color = AgySettingsColors.Info)
                }
            }
        }

        result?.let { r ->
            if (r.findings.isNotEmpty()) {
                Text("Findings (${r.tookMs} ms)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextSecondary)
                r.findings.forEach { finding ->
                    FindingCard(
                        f = finding,
                        onAction = { action, pids ->
                            when (action) {
                                Action.RESTART_SERVER -> {
                                    LocalServerManager.restartServer(context)
                                    scope.launch {
                                        delay(1800)
                                        runCount++
                                    }
                                }
                                Action.STOP_AGY_PROCESSES -> pendingStopPids = pids
                                Action.OPEN_SERVERS -> onNavigate(SettingsSection.SERVERS)
                                Action.OPEN_AGY_CLI -> onNavigate(SettingsSection.AGY_CLI)
                                Action.OPEN_AGENTS -> onNavigate(SettingsSection.AGENTS)
                            }
                        }
                    )
                }
            }

            if (r.sections.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("Diagnostic Details", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextSecondary)
                r.sections.forEach { section ->
                    val expanded = expandedSections[section.kind] ?: false
                    SectionCard(
                        s = section,
                        expanded = expanded,
                        onToggle = { expandedSections[section.kind] = !expanded }
                    )
                }
            }

            if (r.logs.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("Logs (scrubbed)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextSecondary)
                r.logs.forEach { log ->
                    val expanded = expandedLogs[log.id] ?: false
                    LogCard(
                        title = log.title,
                        count = log.lines.size,
                        lines = log.lines,
                        expanded = expanded,
                        onToggle = { expandedLogs[log.id] = !expanded },
                        onCopy = {
                            SafeClipboard.copy(context, log.title, log.lines.joinToString("\n"))
                            Toast.makeText(context, "Copied ${log.title}", Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun levelColor(level: Level?): Color = when (level) {
    Level.OK -> AgySettingsColors.QuotaGreen
    Level.INFO -> AgySettingsColors.Info
    Level.WARN -> AgySettingsColors.Warning
    Level.BAD -> AgySettingsColors.Danger
    null -> AgySettingsColors.TextSecondary
}

@Composable
private fun LevelIcon(level: Level, modifier: Modifier = Modifier) {
    val icon = when (level) {
        Level.OK -> Icons.Outlined.CheckCircle
        Level.INFO -> Icons.Outlined.Info
        Level.WARN -> Icons.Outlined.WarningAmber
        Level.BAD -> Icons.Outlined.ErrorOutline
    }
    Icon(icon, contentDescription = level.name, tint = levelColor(level), modifier = modifier)
}

@Composable
private fun FindingCard(f: Finding, onAction: (Action, List<Int>) -> Unit) {
    val accent = levelColor(f.level)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = AgySettingsColors.CardBg,
        border = BorderStroke(1.dp, accent.copy(alpha = if (f.level == Level.BAD || f.level == Level.WARN) 0.45f else 0.25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LevelIcon(f.level, Modifier.size(18.dp))
                Text(f.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
            }
            if (f.detail.isNotBlank()) {
                Text(f.detail, fontSize = 12.5.sp, lineHeight = 17.sp, color = AgySettingsColors.TextSecondary)
            }
            if (f.fix.isNotBlank()) {
                Text(f.fix, fontSize = 12.5.sp, lineHeight = 17.sp, color = accent, fontWeight = FontWeight.Medium)
            }
            f.action?.let { act ->
                val label = when (act) {
                    Action.RESTART_SERVER -> "Restart IDE Bridge"
                    Action.STOP_AGY_PROCESSES -> "Stop Stray Processes & Restart"
                    Action.OPEN_SERVERS -> "Open Servers & Connectivity"
                    Action.OPEN_AGY_CLI -> "Open Antigravity CLI"
                    Action.OPEN_AGENTS -> "Open Agents Settings"
                }
                OutlinedButton(
                    onClick = { onAction(act, f.pids) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    Text(label, fontSize = 12.5.sp, color = accent)
                }
            }
        }
    }
}

@Composable
private fun SectionCard(s: Section, expanded: Boolean, onToggle: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = AgySettingsColors.CardBg,
        border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.Button, onClick = onToggle)
                    .semantics { }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                s.level?.let { LevelIcon(it, Modifier.size(18.dp)) }
                Text(s.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
                Text("${s.rows.size}", fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
                Icon(
                    if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = AgySettingsColors.TextSecondary
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HorizontalDivider(color = AgySettingsColors.CardBorder)
                    s.rows.forEach { row ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(row.label, fontSize = 12.sp, color = AgySettingsColors.TextSecondary, modifier = Modifier.weight(0.42f))
                            Text(
                                row.value,
                                fontSize = 12.sp,
                                color = row.level?.let(::levelColor) ?: AgySettingsColors.TextPrimary,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(0.58f)
                            )
                        }
                    }
                    s.lines.forEach { l: Lines ->
                        Spacer(Modifier.height(4.dp))
                        Text(l.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextSecondary)
                        CodeBlockBox(l.lines.joinToString("\n"))
                    }
                }
            }
        }
    }
}

@Composable
private fun LogCard(
    title: String,
    count: Int,
    lines: List<String>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onCopy: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = AgySettingsColors.CardBg,
        border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.Button, onClick = onToggle)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
                Text("$count lines", fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
                IconButton(onClick = onCopy, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy", tint = AgySettingsColors.TextSecondary, modifier = Modifier.size(16.dp))
                }
                Icon(
                    if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = AgySettingsColors.TextSecondary
                )
            }
            AnimatedVisibility(visible = expanded) {
                Box(modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                    CodeBlockBox(lines.joinToString("\n").ifBlank { "(empty)" })
                }
            }
        }
    }
}

@Composable
private fun CodeBlockBox(text: String) {
    SelectionContainer {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF0D1117))
                .horizontalScroll(rememberScrollState())
                .padding(10.dp)
        ) {
            Text(
                text = text,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFFE5E7EB)
            )
        }
    }
}
