package com.jarvisai.assistant.ui.settings

import android.content.Context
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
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
import androidx.compose.ui.window.DialogProperties
import com.jarvisai.assistant.data.context.GlobalContext
import com.jarvisai.assistant.terminal.LocalEnvironmentManager
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.components.mergedIntoRow
import com.jarvisai.assistant.ui.components.toggleRowSemantics
import java.io.File

enum class GlobalContextProfile(val fileName: String, val label: String, val relativePath: String) {
    CLAUDE_MD("CLAUDE.md", "Claude Code (CLAUDE.md)", ".claude/CLAUDE.md"),
    AGENTS_MD("AGENTS.md", "Codex / OpenCode (AGENTS.md)", ".config/opencode/AGENTS.md"),
    GEMINI_MD("GEMINI.md", "Antigravity (GEMINI.md)", ".gemini/jarvis-antigravity/GEMINI.md")
}

object GlobalContextRepository {
    private val DEFAULT_TEMPLATE = """
        # Global AI Engineering Constitution (CLAUDE.md / AGENTS.md)
        
        ## Core Principles
        - Always write complete, production-grade, strongly-typed code with zero placeholder comments (`// TODO`, `// ...`).
        - Prefer Jetpack Compose Material 3, Kotlin Coroutines/Flows, and clean modular architecture.
        - Render mathematical expressions using LaTeX (${'$'}${'$'} ... ${'$'}${'$'} for display blocks and ${'$'} ... ${'$'} for inline formulas).
        - Before destructive filesystem or git operations, verify current working tree status (`git status --short`).
        
        ## Verification Standards
        - Run unit tests and compiler checks after structural edits.
        - Ensure all interactive touch targets are at least 48dp x 48dp with clear accessibility semantics.
    """.trimIndent()

    fun resolveFile(context: Context, profile: GlobalContextProfile): File {
        val homeDir = LocalEnvironmentManager.getHomeDir(context)
        val file = File(homeDir, profile.relativePath)
        file.parentFile?.mkdirs()
        if (!file.exists()) {
            runCatching { file.writeText(DEFAULT_TEMPLATE) }
        }
        return file
    }

    fun readProfile(context: Context, profile: GlobalContextProfile): String {
        return runCatching {
            resolveFile(context, profile).readText()
        }.getOrDefault(DEFAULT_TEMPLATE)
    }

    fun writeProfile(context: Context, profile: GlobalContextProfile, content: String, mirrorToAll: Boolean) {
        val targets = if (mirrorToAll) GlobalContextProfile.entries else listOf(profile)
        targets.forEach { target ->
            runCatching {
                resolveFile(context, target).writeText(content)
            }
        }
        context.getSharedPreferences("jarvis_global_context", Context.MODE_PRIVATE)
            .edit()
            .putString("global_system_instructions", content)
            .apply()
    }
}

@Composable
fun GlobalContextEntryRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    remember { GlobalContext.init(context) }
    val builtInOn by GlobalContext.builtInEnabled.collectAsState()
    val entries by GlobalContext.entries.collectAsState()
    val own = entries.count { it.enabled }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Outlined.Psychology, null, tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Global Context", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Built-in ${if (builtInOn) "on" else "off"} · $own custom rules",
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlobalContextScreen(
    onBack: () -> Unit = {}
) {
    val context = LocalContext.current
    remember { GlobalContext.init(context) }

    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Prompt Rules (Antigem), 1 = CLAUDE.md / AGENTS.md Editor
    var activeProfile by remember { mutableStateOf(GlobalContextProfile.CLAUDE_MD) }
    var editorText by remember { mutableStateOf("") }
    var mirrorAllAgents by remember { mutableStateOf(true) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(activeProfile) {
        editorText = GlobalContextRepository.readProfile(context, activeProfile)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Global Context & Rules",
                            style = MaterialTheme.typography.titleMedium.copy(
                                color = Color(0xFFF8FAFC),
                                fontWeight = FontWeight.Bold
                            )
                        )
                        if (selectedTab == 1) {
                            Text(
                                text = GlobalContextRepository.resolveFile(context, activeProfile).absolutePath,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = Color(0xFF38BDF8),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp
                                ),
                                maxLines = 1
                            )
                        } else {
                            Text(
                                text = "Hidden context injected automatically per conversation",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp
                                ),
                                maxLines = 1
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("global_context_back")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color(0xFFF8FAFC)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF0B0F19))
            )
        },
        containerColor = Color(0xFF0B0F19)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color(0xFF0B0F19),
                contentColor = Color(0xFF38BDF8)
            ) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Prompt Rules") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Markdown Files") })
            }

            if (selectedTab == 0) {
                GlobalPromptRulesTab()
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GlobalContextProfile.entries.forEach { profile ->
                            val selected = activeProfile == profile
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    activeProfile = profile
                                    statusBanner = null
                                },
                                label = {
                                    Text(
                                        text = profile.fileName,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Description,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("context_profile_${profile.name}"),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Color(0xFF6366F1).copy(alpha = 0.24f),
                                    selectedLabelColor = Color(0xFF38BDF8),
                                    containerColor = Color(0xFF111827),
                                    labelColor = Color(0xFF94A3B8)
                                )
                            )
                        }
                    }

                    OutlinedTextField(
                        value = editorText,
                        onValueChange = {
                            editorText = it
                            statusBanner = null
                        },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("global_context_markdown_editor"),
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            color = Color(0xFFF8FAFC),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Color(0xFF070A12),
                            unfocusedContainerColor = Color(0xFF070A12),
                            focusedBorderColor = Color(0xFF6366F1),
                            unfocusedBorderColor = Color(0xFF1E293B)
                        ),
                        shape = RoundedCornerShape(14.dp)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = mirrorAllAgents,
                            onClick = { mirrorAllAgents = !mirrorAllAgents },
                            label = { Text("Mirror across CLAUDE.md, AGENTS.md & GEMINI.md") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Sync,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }

                    if (statusBanner != null) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF10B981).copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.4f))
                        ) {
                            Text(
                                text = statusBanner.orEmpty(),
                                style = MaterialTheme.typography.labelMedium.copy(color = Color(0xFF34D399)),
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    Button(
                        onClick = {
                            GlobalContextRepository.writeProfile(context, activeProfile, editorText, mirrorAllAgents)
                            statusBanner = if (mirrorAllAgents) {
                                "Saved and mirrored across all 3 global instruction files."
                            } else {
                                "Saved ${activeProfile.fileName} to ${activeProfile.relativePath}"
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .testTag("save_global_context_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6366F1)),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Save & Apply Global Context", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun GlobalPromptRulesTab() {
    val builtInOn by GlobalContext.builtInEnabled.collectAsState()
    val entries by GlobalContext.entries.collectAsState()
    var showBuiltIn by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<GlobalContext.Entry?>(null) }
    val builtIn = remember { GlobalContext.builtInText() }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        Modifier
            .fillMaxSize()
            .bouncyVerticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text(
            "Added hidden in front of your coding-agent messages so agents know where they run, what blocks this chat renders, and your custom standing rules.",
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            color = muted
        )
        Spacer(Modifier.height(16.dp))

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(
                    Modifier.toggleRowSemantics(builtInOn, { GlobalContext.setBuiltInEnabled(it) }),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Built-in environment context", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Lock, null, tint = muted, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "Read-only · Termux/Chroot/Server paths & STEM blocks",
                                fontSize = 12.sp,
                                color = muted
                            )
                        }
                    }
                    Switch(
                        checked = builtInOn,
                        onCheckedChange = { GlobalContext.setBuiltInEnabled(it) },
                        modifier = Modifier.mergedIntoRow()
                    )
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { showBuiltIn = !showBuiltIn }) {
                    Text(if (showBuiltIn) "Hide built-in text" else "View built-in text")
                }
                if (showBuiltIn) {
                    SelectionContainer {
                        Text(
                            builtIn,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                .padding(10.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(22.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Your context", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("Custom instructions prepended to first or every message", fontSize = 12.sp, color = muted)
            }
            FilledTonalButton(onClick = { editing = GlobalContext.Entry(title = "", text = "") }) {
                Icon(Icons.Outlined.Add, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add")
            }
        }
        Spacer(Modifier.height(10.dp))
        if (entries.isEmpty()) {
            Text(
                "Nothing yet. Examples: \"Always reply concisely\", \"Use pytest for backend checks\", or project coding conventions.",
                fontSize = 12.5.sp,
                color = muted,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }
        entries.forEach { e ->
            EntryCard(
                e = e,
                onToggle = { GlobalContext.upsert(e.copy(enabled = it)) },
                onClick = { editing = e }
            )
            Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(24.dp))
    }

    editing?.let { e ->
        EntryEditor(
            entry = e,
            isNew = entries.none { it.id == e.id },
            onSave = { GlobalContext.upsert(it); editing = null },
            onDelete = { GlobalContext.delete(e.id); editing = null },
            onDismiss = { editing = null }
        )
    }
}

@Composable
private fun EntryCard(e: GlobalContext.Entry, onToggle: (Boolean) -> Unit, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier.padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    e.title.ifBlank { "Untitled" },
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    e.text.trim(),
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ContextChip(if (e.everyMessage) "Every message" else "First message", highlight = e.everyMessage)
                    if (e.forJarvis) ContextChip("Jarvis too", highlight = false)
                }
            }
            Switch(checked = e.enabled, onCheckedChange = onToggle)
        }
    }
}

@Composable
private fun ContextChip(label: String, highlight: Boolean) {
    val c = if (highlight) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
    Text(
        label,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = c,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(c.copy(alpha = 0.13f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@Composable
private fun EntryEditor(
    entry: GlobalContext.Entry,
    isNew: Boolean,
    onSave: (GlobalContext.Entry) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    var title by remember { mutableStateOf(entry.title) }
    var text by remember { mutableStateOf(entry.text) }
    var everyMessage by remember { mutableStateOf(entry.everyMessage) }
    var forJarvis by remember { mutableStateOf(entry.forJarvis) }
    var confirmDelete by remember { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .fillMaxWidth(0.94f)
            .widthIn(max = 560.dp),
        title = { Text(if (isNew) "New context rule" else "Edit context rule", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    singleLine = true,
                    label = { Text("Title") },
                    placeholder = { Text("e.g. Reply style, Tech stack...") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Instructions for agents") },
                    minLines = 5,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(14.dp))
                Text("When to send", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                WhenOption(
                    "First message of each chat",
                    "Sent once at chat start and re-sent only if modified",
                    !everyMessage
                ) { everyMessage = false }
                WhenOption(
                    "Every message",
                    "Included with every prompt sent to coding agents",
                    everyMessage
                ) { everyMessage = true }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { forJarvis = !forJarvis }
                        .semantics {
                            role = Role.Switch
                            toggleableState = ToggleableState(forJarvis)
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Also for Jarvis", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "Share this instruction with Jarvis companion tasks",
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp,
                            color = muted
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = forJarvis, onCheckedChange = { forJarvis = it }, modifier = Modifier.mergedIntoRow())
                }
            }
        },
        confirmButton = {
            Button(
                enabled = text.isNotBlank(),
                onClick = {
                    onSave(
                        entry.copy(
                            title = title.trim(),
                            text = text.trim(),
                            everyMessage = everyMessage,
                            forJarvis = forJarvis
                        )
                    )
                }
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (!isNew) {
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete \"${entry.title.ifBlank { "Untitled" }}\"?") },
            text = { Text("New messages will no longer carry this rule.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun WhenOption(title: String, subtitle: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .selectable(selected = selected, onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp)
            Text(subtitle, fontSize = 11.5.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
