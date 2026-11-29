package com.jarvisai.assistant.ui.settings

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.terminal.ExtraKeySpec
import com.jarvisai.assistant.terminal.SessionShortcut
import com.jarvisai.assistant.terminal.TerminalExtraKeys
import kotlinx.coroutines.launch

@Composable
internal fun ExtraKeysEditorDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { AuthPreferences.getInstance(context) }
    val scope = rememberCoroutineScope()
    val savedJson by prefs.terminalExtraKeys.collectAsState()
    val savedShortcutsJson by prefs.terminalSessionShortcuts.collectAsState()

    var rows by remember(savedJson) { mutableStateOf(TerminalExtraKeys.parseRows(savedJson)) }
    var shortcuts by remember(savedShortcutsJson) { mutableStateOf(TerminalExtraKeys.parseShortcuts(savedShortcutsJson)) }

    var editingCoord by remember { mutableStateOf<Pair<Int, Int>?>(null) } // (row, col), col == -1 -> append
    var showImport by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = AgySettingsColors.CardBg,
            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .widthIn(max = 580.dp)
                .heightIn(max = 680.dp)
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("Extra Keys & Shortcuts", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary)
                        Text("Tap a key to edit, swipe-up alternate, or macro.", fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
                    }
                    Row {
                        IconButton(onClick = { showImport = true }) {
                            Icon(Icons.Outlined.FileUpload, contentDescription = "Import termux.properties", tint = AgySettingsColors.GeminiBlue)
                        }
                        IconButton(
                            onClick = {
                                rows = TerminalExtraKeys.DEFAULT_ROWS
                                shortcuts = TerminalExtraKeys.DEFAULT_SHORTCUTS
                            }
                        ) {
                            Icon(Icons.Outlined.RestartAlt, contentDescription = "Reset defaults", tint = AgySettingsColors.Warning)
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    rows.forEachIndexed { rIdx, rowKeys ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF0D1117),
                            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                    Text("Row ${rIdx + 1} (${rowKeys.size})", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF9CA3AF))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        TextButton(
                                            onClick = { editingCoord = rIdx to -1 },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(3.dp))
                                            Text("Add key", fontSize = 11.5.sp)
                                        }
                                        if (rows.size > 1) {
                                            IconButton(
                                                onClick = { rows = rows.filterIndexed { i, _ -> i != rIdx } },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete row", tint = AgySettingsColors.Danger, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    rowKeys.forEachIndexed { cIdx, spec ->
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = Color(0xFF1F2937),
                                            border = BorderStroke(1.dp, Color(0xFF374151)),
                                            modifier = Modifier
                                                .widthIn(min = 44.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { editingCoord = rIdx to cIdx }
                                        ) {
                                            Column(
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                            ) {
                                                spec.popup?.let { p ->
                                                    Text(p.effectiveLabel(), fontSize = 8.5.sp, color = Color(0xFF60A5FA), maxLines = 1)
                                                }
                                                Text(
                                                    spec.effectiveLabel(),
                                                    fontSize = 12.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color(0xFFF3F4F6),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = { rows = rows + listOf(listOf(ExtraKeySpec("TAB"))) },
                        border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add Key Row", color = AgySettingsColors.TextPrimary)
                    }

                    HorizontalDivider(color = AgySettingsColors.CardBorder)

                    Text("Hardware Session Shortcuts", fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary)
                    shortcuts.forEachIndexed { idx, sc ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Text(sc.action.label, fontSize = 12.5.sp, color = AgySettingsColors.TextSecondary, modifier = Modifier.weight(1f))
                            OutlinedTextField(
                                value = sc.combo,
                                onValueChange = { next ->
                                    shortcuts = shortcuts.mapIndexed { i, item -> if (i == idx) SessionShortcut(item.action, next) else item }
                                },
                                singleLine = true,
                                modifier = Modifier.width(120.dp)
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = onDismiss) { Text("Cancel", color = AgySettingsColors.TextSecondary) }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            scope.launch {
                                prefs.saveTerminalExtraKeys(TerminalExtraKeys.encodeRows(rows))
                                prefs.saveTerminalSessionShortcuts(TerminalExtraKeys.encodeShortcuts(shortcuts))
                                Toast.makeText(context, "Terminal extra keys saved", Toast.LENGTH_SHORT).show()
                                onDismiss()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.GeminiBlue)
                    ) { Text("Save") }
                }
            }
        }
    }

    editingCoord?.let { (rIdx, cIdx) ->
        val rowKeys = rows.getOrNull(rIdx).orEmpty()
        val initial = rowKeys.getOrNull(cIdx) ?: ExtraKeySpec("ESC")
        EditKeyDialog(
            initial = initial,
            canMoveLeft = cIdx > 0,
            canMoveRight = cIdx in 0 until rowKeys.lastIndex,
            onMove = if (cIdx >= 0) { delta ->
                val target = (cIdx + delta).coerceIn(0, rowKeys.lastIndex)
                if (target != cIdx) {
                    val mutable = rowKeys.toMutableList()
                    val moved = mutable.removeAt(cIdx)
                    mutable.add(target, moved)
                    rows = rows.mapIndexed { i, r -> if (i == rIdx) mutable else r }
                    editingCoord = rIdx to target
                }
            } else null,
            onDelete = if (cIdx >= 0 && rowKeys.size > 1) {
                {
                    rows = rows.mapIndexed { i, r -> if (i == rIdx) r.filterIndexed { ci, _ -> ci != cIdx } else r }
                    editingCoord = null
                }
            } else null,
            onSave = { updated ->
                rows = rows.mapIndexed { i, r ->
                    if (i != rIdx) r
                    else if (cIdx < 0) r + updated
                    else r.mapIndexed { ci, old -> if (ci == cIdx) updated else old }
                }
                editingCoord = null
            },
            onDismiss = { editingCoord = null }
        )
    }

    if (showImport) {
        ImportDialog(
            onDismiss = { showImport = false },
            onImport = { imported ->
                rows = imported.rows
                shortcuts = imported.shortcuts
                showImport = false
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditKeyDialog(
    initial: ExtraKeySpec,
    canMoveLeft: Boolean,
    canMoveRight: Boolean,
    onMove: ((Int) -> Unit)?,
    onDelete: (() -> Unit)?,
    onSave: (ExtraKeySpec) -> Unit,
    onDismiss: () -> Unit
) {
    var key by remember { mutableStateOf(initial.key) }
    var macro by remember { mutableStateOf(initial.macro) }
    var popup by remember { mutableStateOf(initial.popup?.key.orEmpty()) }
    var display by remember { mutableStateOf(initial.display.orEmpty()) }
    var pickInto by remember { mutableStateOf("key") }

    fun keyFromInput(raw: String): String = raw.trim().ifEmpty { raw }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AgySettingsColors.CardBg,
        title = { Text("Edit Extra Key", fontSize = 18.sp, color = AgySettingsColors.TextPrimary) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("Key or macro tokens") },
                    singleLine = !macro,
                    modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) pickInto = "key" }
                )
                Row(
                    Modifier.fillMaxWidth().toggleable(value = macro, role = Role.Checkbox) { macro = it },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = macro, onCheckedChange = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Several keys in a row (macro, e.g. CTRL c)", fontSize = 13.sp, color = AgySettingsColors.TextPrimary)
                }
                OutlinedTextField(
                    value = popup,
                    onValueChange = { popup = it },
                    label = { Text("Swipe-up alternate key (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) pickInto = "popup" }
                )
                OutlinedTextField(
                    value = display,
                    onValueChange = { display = it },
                    label = { Text("Custom label (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    if (pickInto == "popup") "Pick key for swipe-up:" else "Pick key:",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.5.sp,
                    color = AgySettingsColors.GeminiBlue
                )
                TerminalExtraKeys.KEY_GROUPS.forEach { (title, names) ->
                    Text(title, fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        names.forEach { name ->
                            val label = TerminalExtraKeys.labelOf(name)
                            val text = when (name) {
                                "DRAWER" -> "$label Sessions"
                                "KEYBOARD" -> "$label Keyboard"
                                "PASTE" -> "$label Paste"
                                else -> if (label != name) "$label $name" else name
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = AgySettingsColors.CardBgElevated,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(role = Role.Button) {
                                        when {
                                            pickInto == "popup" -> popup = name
                                            macro -> key = (key.trim() + " " + name).trim()
                                            else -> key = name
                                        }
                                    }
                            ) {
                                Text(text, fontSize = 12.5.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp))
                            }
                        }
                    }
                }
                if (onMove != null || onDelete != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        if (onMove != null) {
                            IconButton(onClick = { onMove(-1) }, enabled = canMoveLeft) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Move left")
                            }
                            IconButton(onClick = { onMove(1) }, enabled = canMoveRight) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Move right")
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        if (onDelete != null) {
                            TextButton(onClick = onDelete) { Text("Delete", color = AgySettingsColors.Danger) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = key.isNotBlank(),
                onClick = {
                    val k = if (macro) key.trim().replace(Regex("\\s+"), " ") else keyFromInput(key)
                    val p = popup.takeIf { it.isNotBlank() }?.let { ExtraKeySpec(keyFromInput(it)) }
                    onSave(ExtraKeySpec(k, p, display.takeIf { it.isNotBlank() }, macro))
                }
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ImportDialog(onDismiss: () -> Unit, onImport: (TerminalExtraKeys.Imported) -> Unit) {
    var text by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AgySettingsColors.CardBg,
        title = { Text("Import from termux.properties", fontSize = 18.sp, color = AgySettingsColors.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Paste extra-keys = [[...]] and optional shortcut.* lines:", fontSize = 13.sp, color = AgySettingsColors.TextSecondary)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; problem = null },
                    placeholder = {
                        Text(
                            "extra-keys = [['ESC','/','-','HOME','UP','END','PGUP'],['TAB','CTRL','ALT','LEFT','DOWN','RIGHT','PGDN']]",
                            fontSize = 11.5.sp
                        )
                    },
                    minLines = 4,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth()
                )
                problem?.let { Text(it, fontSize = 12.sp, color = AgySettingsColors.Danger) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank(),
                onClick = {
                    runCatching { TerminalExtraKeys.importText(text) }
                        .onSuccess(onImport)
                        .onFailure { problem = it.message ?: "Could not parse input" }
                }
            ) { Text("Import") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
