package com.jarvisai.assistant.ui.checkpoint

import android.text.format.DateUtils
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.data.checkpoint.CheckpointFileChange
import com.jarvisai.assistant.data.checkpoint.CheckpointPreview
import com.jarvisai.assistant.data.checkpoint.CheckpointProjectState
import com.jarvisai.assistant.data.checkpoint.CheckpointSummary
import com.jarvisai.assistant.data.checkpoint.ProjectCheckpoints
import com.jarvisai.assistant.ui.settings.AgySettingsColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TrackProjectDialog(
    project: CheckpointProjectState,
    onDismiss: () -> Unit,
    onDone: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    val name = project.path.trimEnd('/').substringAfterLast('/').ifBlank { project.path }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        containerColor = AgySettingsColors.CardBg,
        icon = { Icon(Icons.Outlined.History, contentDescription = null, tint = AgySettingsColors.GeminiBlue) },
        title = {
            Text(
                text = "Save restore points for $name?",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = AgySettingsColors.TextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Agentra can snapshot project files before each message so you can undo changes with a diff preview.",
                    fontSize = 13.5.sp,
                    color = AgySettingsColors.TextSecondary
                )
                if (!project.isGit) {
                    Text(
                        "Note: This folder is not a git repository yet, so snapshots may capture untracked temporary or build files unless ignored.",
                        fontSize = 12.5.sp,
                        color = AgySettingsColors.Warning
                    )
                }
                Text(
                    project.path,
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = AgySettingsColors.TextSecondary.copy(alpha = 0.75f)
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !saving,
                onClick = {
                    saving = true
                    scope.launch {
                        ProjectCheckpoints.setDecision(project.path, "on")
                            .onFailure { Toast.makeText(context, it.message ?: "Failed", Toast.LENGTH_SHORT).show() }
                        saving = false
                        onDone()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.GeminiBlue)
            ) { Text("Enable Checkpoints") }
        },
        dismissButton = {
            TextButton(
                enabled = !saving,
                onClick = {
                    saving = true
                    scope.launch {
                        ProjectCheckpoints.setDecision(project.path, "off")
                        saving = false
                        onDone()
                    }
                }
            ) { Text("Not for this folder", color = AgySettingsColors.TextSecondary) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CheckpointRestoreSheet(
    projectPath: String,
    checkpoint: CheckpointSummary,
    onDismiss: () -> Unit,
    onRestored: (CheckpointPreview) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var preview by remember { mutableStateOf<CheckpointPreview?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var restoring by remember { mutableStateOf(false) }
    var undone by remember { mutableStateOf(false) }
    val expandedFiles = remember { mutableStateMapOf<String, String?>() }
    val loadingDiffs = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(projectPath, checkpoint.id) {
        loading = true
        error = null
        ProjectCheckpoints.preview(projectPath, checkpoint.id).fold(
            onSuccess = { preview = it; loading = false },
            onFailure = { error = it.message ?: "Could not preview checkpoint"; loading = false }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AgySettingsColors.CardBg
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = AgySettingsColors.GeminiBlue.copy(alpha = 0.14f)
                ) {
                    Icon(
                        Icons.Outlined.Restore,
                        contentDescription = null,
                        tint = AgySettingsColors.GeminiBlue,
                        modifier = Modifier.padding(8.dp).size(20.dp)
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (checkpoint.isPreRestore) "Undo Restore" else "Restore Project Files",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = AgySettingsColors.TextPrimary
                    )
                    Text(
                        text = formatCheckpointTime(checkpoint.time) +
                            (checkpoint.title?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                        fontSize = 12.sp,
                        color = AgySettingsColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            when {
                loading -> {
                    Box(modifier = Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(color = AgySettingsColors.GeminiBlue)
                            Text("Comparing current workspace against snapshot...", fontSize = 12.5.sp, color = AgySettingsColors.TextSecondary)
                        }
                    }
                }
                error != null -> {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = AgySettingsColors.Danger.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, AgySettingsColors.Danger.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(error.orEmpty(), fontSize = 13.sp, color = AgySettingsColors.Danger, modifier = Modifier.padding(12.dp))
                    }
                }
                preview != null -> {
                    val p = preview!!
                    p.warnings.forEach { w ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = AgySettingsColors.Warning.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, AgySettingsColors.Warning.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = AgySettingsColors.Warning, modifier = Modifier.size(18.dp))
                                Text(w.text, fontSize = 12.sp, color = AgySettingsColors.TextPrimary)
                            }
                        }
                    }

                    if (p.laterChats.isNotEmpty() || p.laterInChat > 0) {
                        Text(
                            buildString {
                                if (p.laterInChat > 0) append("${p.laterInChat} later message(s) in this chat. ")
                                if (p.laterChats.isNotEmpty()) append("${p.laterChats.size} other chat(s) modified files since this snapshot.")
                            },
                            fontSize = 12.sp,
                            color = AgySettingsColors.Warning
                        )
                    }

                    if (p.files.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = AgySettingsColors.CardBgElevated,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "Workspace already matches this snapshot.",
                                fontSize = 13.sp,
                                color = AgySettingsColors.QuotaGreen,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    } else {
                        Text(
                            "${p.files.size} file(s): ${p.modified} modified · ${p.recreated} deleted · ${p.deleted} added since snapshot",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = AgySettingsColors.TextSecondary
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(p.files, key = { it.path }) { fc ->
                                val diffText = expandedFiles[fc.path]
                                val isExpanded = expandedFiles.containsKey(fc.path)
                                val isLoadingDiff = loadingDiffs[fc.path] == true
                                FileDiffRow(
                                    file = fc,
                                    expanded = isExpanded,
                                    loadingDiff = isLoadingDiff,
                                    diffText = diffText,
                                    onToggle = {
                                        if (isExpanded) {
                                            expandedFiles.remove(fc.path)
                                        } else {
                                            loadingDiffs[fc.path] = true
                                            scope.launch {
                                                ProjectCheckpoints.diff(projectPath, checkpoint.id, fc.path).fold(
                                                    onSuccess = { expandedFiles[fc.path] = it.ifBlank { "(binary or empty diff)" } },
                                                    onFailure = { expandedFiles[fc.path] = "Failed to load diff: ${it.message}" }
                                                )
                                                loadingDiffs.remove(fc.path)
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }

                    if (p.kept.isNotEmpty()) {
                        Text(
                            "Kept untracked/ignored: ${p.kept.take(4).joinToString()}" +
                                if (p.kept.size > 4) " (+${p.kept.size - 4})" else "",
                            fontSize = 11.5.sp,
                            color = AgySettingsColors.TextSecondary
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            enabled = !restoring,
                            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                            modifier = Modifier.weight(1f)
                        ) { Text("Close", color = AgySettingsColors.TextPrimary) }

                        Button(
                            enabled = !restoring && p.files.isNotEmpty() && !undone,
                            onClick = {
                                restoring = true
                                scope.launch {
                                    ProjectCheckpoints.restore(projectPath, checkpoint.id).fold(
                                        onSuccess = { res ->
                                            restoring = false
                                            undone = true
                                            Toast.makeText(
                                                context,
                                                "Restored ${p.files.size} file(s)" + if (!res.undoId.isNullOrBlank()) " (undo point saved)" else "",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            onRestored(res)
                                            onDismiss()
                                        },
                                        onFailure = {
                                            restoring = false
                                            error = it.message ?: "Restore failed"
                                        }
                                    )
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.GeminiBlue),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (restoring) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(if (restoring) "Restoring..." else "Restore Now")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FileDiffRow(
    file: CheckpointFileChange,
    expanded: Boolean,
    loadingDiff: Boolean,
    diffText: String?,
    onToggle: () -> Unit
) {
    val (icon, tint, tag) = when (file.change) {
        "recreated" -> Triple(Icons.Outlined.AddCircleOutline, AgySettingsColors.QuotaGreen, "Recreate")
        "deleted" -> Triple(Icons.Outlined.DeleteOutline, AgySettingsColors.Danger, "Remove")
        else -> Triple(Icons.Outlined.Edit, AgySettingsColors.Warning, "Revert")
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = AgySettingsColors.CardBgElevated,
        border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(icon, contentDescription = tag, tint = tint, modifier = Modifier.size(16.dp))
                Text(
                    file.path,
                    fontSize = 12.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = AgySettingsColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (!file.binary && (file.added > 0 || file.removed > 0)) {
                    Text("+${file.added}/-${file.removed}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = tint)
                } else if (file.binary) {
                    Text("binary", fontSize = 11.sp, color = AgySettingsColors.TextSecondary)
                }
                Icon(
                    if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = AgySettingsColors.TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
            AnimatedVisibility(visible = expanded) {
                Box(modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp)) {
                    when {
                        loadingDiff -> CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        diffText != null -> {
                            SelectionContainer {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF0D1117))
                                        .horizontalScroll(rememberScrollState())
                                        .padding(8.dp)
                                ) {
                                    Text(
                                        diffText,
                                        fontSize = 10.5.sp,
                                        lineHeight = 14.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = Color(0xFFE5E7EB)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun formatCheckpointTime(ms: Long): String {
    if (ms <= 0) return "-"
    val now = System.currentTimeMillis()
    return if (now - ms < DateUtils.DAY_IN_MILLIS) {
        DateUtils.getRelativeTimeSpanString(ms, now, DateUtils.MINUTE_IN_MILLIS).toString()
    } else {
        SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(ms))
    }
}
