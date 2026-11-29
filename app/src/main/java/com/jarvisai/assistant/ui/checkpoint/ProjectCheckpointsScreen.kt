package com.jarvisai.assistant.ui.checkpoint

import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.data.checkpoint.CheckpointProjectInfo
import com.jarvisai.assistant.data.checkpoint.CheckpointSettings
import com.jarvisai.assistant.data.checkpoint.CheckpointSummary
import com.jarvisai.assistant.data.checkpoint.ProjectCheckpoints
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.settings.AgySettingsColors
import kotlinx.coroutines.launch

@Composable
internal fun ProjectCheckpointsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by ProjectCheckpoints.settings.collectAsState()
    val changes by ProjectCheckpoints.changes.collectAsState()
    var projects by remember { mutableStateOf<List<CheckpointProjectInfo>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var historyProject by remember { mutableStateOf<CheckpointProjectInfo?>(null) }
    var deleteAllTarget by remember { mutableStateOf<CheckpointProjectInfo?>(null) }

    fun toastError(err: Throwable) {
        Toast.makeText(context, err.message ?: "Request failed", Toast.LENGTH_SHORT).show()
    }

    LaunchedEffect(changes) {
        loading = true
        ProjectCheckpoints.projects().fold(
            onSuccess = { projects = it; error = null; loading = false },
            onFailure = { error = it.message ?: "Bridge offline"; loading = false }
        )
    }

    val curSettings = settings ?: CheckpointSettings()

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
                Text("Tracking Mode", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary)
                Text(
                    "Snapshots capture project files before an agent runs a turn so you can revert changes from any message bubble.",
                    fontSize = 12.5.sp,
                    color = AgySettingsColors.TextSecondary
                )
                ModeOption(
                    title = "Off",
                    description = "Do not automatically create restore points",
                    selected = curSettings.mode == CheckpointSettings.MODE_OFF,
                    onClick = { scope.launch { ProjectCheckpoints.updateSettings(mode = CheckpointSettings.MODE_OFF).onFailure(::toastError) } }
                )
                ModeOption(
                    title = "Selected projects",
                    description = "Ask once per project or track folders enabled below",
                    selected = curSettings.mode == CheckpointSettings.MODE_SELECTED,
                    onClick = { scope.launch { ProjectCheckpoints.updateSettings(mode = CheckpointSettings.MODE_SELECTED).onFailure(::toastError) } }
                )
                ModeOption(
                    title = "All projects",
                    description = "Automatically snapshot every git & local workspace before turns",
                    selected = curSettings.mode == CheckpointSettings.MODE_ALL,
                    onClick = { scope.launch { ProjectCheckpoints.updateSettings(mode = CheckpointSettings.MODE_ALL).onFailure(::toastError) } }
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = AgySettingsColors.CardBg,
            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Limits & Retention", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary)
                LimitPickerRow("Keep snapshots for", "${curSettings.retentionDays} days", listOf(7, 14, 30, 90)) { days ->
                    scope.launch { ProjectCheckpoints.updateSettings(retentionDays = days).onFailure(::toastError) }
                }
                HorizontalDivider(color = AgySettingsColors.CardBorder)
                LimitPickerRow("Max per chat", "${curSettings.maxPerChat}", listOf(25, 50, 100, 250)) { count ->
                    scope.launch { ProjectCheckpoints.updateSettings(maxPerChat = count).onFailure(::toastError) }
                }
                HorizontalDivider(color = AgySettingsColors.CardBorder)
                LimitPickerRow("Max storage per project", "${curSettings.maxProjectMb} MB", listOf(100, 250, 500, 1000, 2000)) { mb ->
                    scope.launch { ProjectCheckpoints.updateSettings(maxProjectMb = mb).onFailure(::toastError) }
                }
                HorizontalDivider(color = AgySettingsColors.CardBorder)
                LimitPickerRow("Skip individual files over", "${curSettings.maxFileMb} MB", listOf(5, 10, 20, 50)) { mb ->
                    scope.launch { ProjectCheckpoints.updateSettings(maxFileMb = mb).onFailure(::toastError) }
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Projects (${projects.size})",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = AgySettingsColors.TextSecondary,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = {
                    scope.launch {
                        loading = true
                        ProjectCheckpoints.projects().fold(
                            onSuccess = { projects = it; error = null; loading = false },
                            onFailure = { error = it.message; loading = false }
                        )
                    }
                }
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Refresh", tint = AgySettingsColors.TextSecondary)
            }
        }

        when {
            loading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AgySettingsColors.GeminiBlue)
            }
            error != null -> Surface(
                shape = RoundedCornerShape(14.dp),
                color = AgySettingsColors.Danger.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, AgySettingsColors.Danger.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(error.orEmpty(), fontSize = 13.sp, color = AgySettingsColors.Danger, modifier = Modifier.padding(14.dp))
            }
            projects.isEmpty() -> Surface(
                shape = RoundedCornerShape(14.dp),
                color = AgySettingsColors.CardBg,
                border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "No projects have recorded checkpoints yet.",
                    fontSize = 13.sp,
                    color = AgySettingsColors.TextSecondary,
                    modifier = Modifier.padding(14.dp)
                )
            }
            else -> projects.forEach { p ->
                ProjectCheckpointCard(
                    project = p,
                    onToggle = { on ->
                        scope.launch { ProjectCheckpoints.setDecision(p.path, if (on) "on" else "off").onFailure(::toastError) }
                    },
                    onOpenHistory = { historyProject = p },
                    onDeleteAll = { deleteAllTarget = p }
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    historyProject?.let { target ->
        ProjectHistorySheet(
            project = target,
            onDismiss = { historyProject = null }
        )
    }

    deleteAllTarget?.let { target ->
        var forgetFolder by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { deleteAllTarget = null },
            containerColor = AgySettingsColors.CardBg,
            title = { Text("Delete checkpoints for ${target.name}?", color = AgySettingsColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Removes ${target.count} snapshot(s) (${Formatter.formatShortFileSize(context, target.sizeBytes)}). Your actual project files will not be modified.",
                        fontSize = 13.sp,
                        color = AgySettingsColors.TextSecondary
                    )
                    Row(
                        Modifier.fillMaxWidth().clickable { forgetFolder = !forgetFolder },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = forgetFolder, onCheckedChange = { forgetFolder = it })
                        Text("Also clear tracking decision (ask again)", fontSize = 12.5.sp, color = AgySettingsColors.TextPrimary)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val p = target
                        deleteAllTarget = null
                        scope.launch {
                            ProjectCheckpoints.delete(p.path, all = true, forget = forgetFolder)
                                .onFailure(::toastError)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Danger)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteAllTarget = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ModeOption(title: String, description: String, selected: Boolean, onClick: () -> Unit) {
    val accent = AgySettingsColors.GeminiBlue
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) accent.copy(alpha = 0.1f) else AgySettingsColors.CardBgElevated,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) accent.copy(alpha = 0.7f) else AgySettingsColors.CardBorder),
        modifier = Modifier.fillMaxWidth().semantics { this.selected = selected }
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
                Text(description, fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
            }
            if (selected) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(accent), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

@Composable
private fun LimitPickerRow(label: String, valueLabel: String, choices: List<Int>, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { expanded = true }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 13.5.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
        Box {
            Text(valueLabel, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.GeminiBlue)
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                choices.forEach { n ->
                    DropdownMenuItem(
                        text = { Text("$n") },
                        onClick = { expanded = false; onSelect(n) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ProjectCheckpointCard(
    project: CheckpointProjectInfo,
    onToggle: (Boolean) -> Unit,
    onOpenHistory: () -> Unit,
    onDeleteAll: () -> Unit
) {
    val context = LocalContext.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = AgySettingsColors.CardBg,
        border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Outlined.Folder, contentDescription = null, tint = AgySettingsColors.GeminiBlue, modifier = Modifier.size(20.dp))
                Column(Modifier.weight(1f)) {
                    Text(project.name, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
                    Text(
                        project.path,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = AgySettingsColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = project.tracked,
                    onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(checkedTrackColor = AgySettingsColors.GeminiBlue)
                )
            }
            Text(
                buildString {
                    append("${project.count} snapshot(s)")
                    if (project.sizeBytes > 0) append(" · ${Formatter.formatShortFileSize(context, project.sizeBytes)}")
                    if (project.lastTime > 0) append(" · last ${formatCheckpointTime(project.lastTime)}")
                    project.reason?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
                },
                fontSize = 12.sp,
                color = AgySettingsColors.TextSecondary
            )
            if (project.hasData || project.count > 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onOpenHistory,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        border = BorderStroke(1.dp, AgySettingsColors.CardBorder)
                    ) {
                        Icon(Icons.Outlined.History, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Browse History", fontSize = 12.sp, color = AgySettingsColors.TextPrimary)
                    }
                    OutlinedButton(
                        onClick = onDeleteAll,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        border = BorderStroke(1.dp, AgySettingsColors.Danger.copy(alpha = 0.4f))
                    ) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = AgySettingsColors.Danger, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Clear", fontSize = 12.sp, color = AgySettingsColors.Danger)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProjectHistorySheet(project: CheckpointProjectInfo, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val changes by ProjectCheckpoints.changes.collectAsState()
    var items by remember { mutableStateOf<List<CheckpointSummary>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var restoreTarget by remember { mutableStateOf<CheckpointSummary?>(null) }

    LaunchedEffect(project.path, changes) {
        loading = true
        ProjectCheckpoints.history(project.path).fold(
            onSuccess = { items = it; error = null; loading = false },
            onFailure = { error = it.message; loading = false }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = AgySettingsColors.CardBg
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 24.dp)) {
            Text("${project.name} Checkpoints", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary)
            Spacer(Modifier.height(10.dp))
            when {
                loading -> CircularProgressIndicator(color = AgySettingsColors.GeminiBlue)
                error != null -> Text(error.orEmpty(), color = AgySettingsColors.Danger, fontSize = 13.sp)
                items.isEmpty() -> Text("No snapshots recorded.", color = AgySettingsColors.TextSecondary, fontSize = 13.sp)
                else -> LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(items, key = { it.id }) { cp ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = AgySettingsColors.CardBgElevated,
                            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        cp.title?.takeIf { it.isNotBlank() } ?: if (cp.isPreRestore) "Pre-restore safety point" else "Turn snapshot",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = AgySettingsColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${formatCheckpointTime(cp.time)} · ${cp.agent ?: "agent"}${if (cp.midTurn) " · mid-turn" else ""}",
                                        fontSize = 11.5.sp,
                                        color = AgySettingsColors.TextSecondary
                                    )
                                }
                                IconButton(onClick = { restoreTarget = cp }, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.Outlined.Restore, contentDescription = "Restore", tint = AgySettingsColors.GeminiBlue, modifier = Modifier.size(18.dp))
                                }
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            ProjectCheckpoints.delete(project.path, ids = listOf(cp.id))
                                                .onFailure { Toast.makeText(context, it.message ?: "Delete failed", Toast.LENGTH_SHORT).show() }
                                        }
                                    },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete", tint = AgySettingsColors.Danger, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    restoreTarget?.let { cp ->
        CheckpointRestoreSheet(
            projectPath = project.path,
            checkpoint = cp,
            onDismiss = { restoreTarget = null }
        )
    }
}
