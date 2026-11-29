package com.jarvisai.assistant.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.adb.AdbConnectManager
import com.jarvisai.assistant.browser.PluginRepositories
import com.jarvisai.assistant.data.clipboard.SafeClipboard
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.data.rea.ReaManager
import com.jarvisai.assistant.data.rea.ReaManager.Component
import com.jarvisai.assistant.data.rea.ReaWebBridge
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.components.mergedIntoRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val SettingsAmber: Color get() = AgySettingsColors.Warning
internal val SettingsQuotaGreen: Color get() = AgySettingsColors.QuotaGreen

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ReaScreen(
    onBack: () -> Unit,
    onOpenGroups: () -> Unit = {},
    onOpenAdbConnect: () -> Unit = {},
    onOpenPlugins: () -> Unit = {}
) {
    val context = LocalContext.current
    val cardBg = AgySettingsColors.CardBg
    val cardBorder = BorderStroke(1.dp, AgySettingsColors.CardBorder)

    LaunchedEffect(Unit) {
        ReaManager.init(context)
        AdbConnectManager.init(context)
        AdbConnectManager.refresh(quiet = true)
        ReaManager.refresh()
        ReaManager.checkForUpdate()
        while (true) {
            delay(2000)
            if (!ReaManager.state.value.busy) ReaManager.refresh()
        }
    }

    val state by ReaManager.state.collectAsState()
    val adb by AdbConnectManager.state.collectAsState()
    val busy = state.busy

    val view = LocalView.current
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }

    var confirm by remember { mutableStateOf<String?>(null) }

    Scaffold(
        containerColor = AgySettingsColors.BgCanvas,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("REA · Reverse Engineer Anything", fontWeight = FontWeight.Bold, fontSize = 16.5.sp)
                        Text(
                            if (state.chroot) "Ubuntu Chroot • JADX, Apktool & Web CDP"
                            else "Ubuntu proot-distro • JADX, Apktool & Web CDP",
                            fontSize = 11.5.sp,
                            color = AgySettingsColors.TextSecondary
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = AgySettingsColors.BgCanvas,
                    titleContentColor = AgySettingsColors.TextPrimary,
                    navigationIconContentColor = AgySettingsColors.TextPrimary
                )
            )
        }
    ) { innerPadding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .bouncyVerticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ReaIntroCard(state, cardBg, cardBorder)

            state.message?.let { msg ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = (if (state.isError) MaterialTheme.colorScheme.error else SettingsQuotaGreen).copy(alpha = 0.1f)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 14.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            msg,
                            fontSize = 12.5.sp,
                            color = if (state.isError) MaterialTheme.colorScheme.error else SettingsQuotaGreen,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = ReaManager::clearMessage) {
                            Icon(Icons.Default.Close, "Dismiss", Modifier.size(18.dp))
                        }
                    }
                }
            }

            if (!state.ready) {
                SettingsHint("Checking REA setup...")
                return@Column
            }
            if (!state.bootstrapInstalled) {
                ReaInfoCard("Install the terminal environment first", cardBg, cardBorder) {
                    SettingsHint("REA installs inside Agentra's Ubuntu proot container. Provision Linux Core Engine first.")
                }
                return@Column
            }

            // Step 1: Setup files
            SettingsStepCard(
                1,
                "Setup files",
                when {
                    state.filesUpdate != null -> "Update"
                    state.filesVersion != null -> "v${state.filesVersion}"
                    else -> null
                },
                cardBg,
                cardBorder,
                badgeColor = if (state.filesUpdate != null) SettingsAmber else SettingsQuotaGreen
            ) {
                SettingsHint("Downloads REA's setup scripts (`rea-setup.sh`, `rea-mcp`, `rea-filter.mjs`, `groups.default.json`) on demand.")
                SourceRow(state.source, enabled = !busy)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        state.filesVersion == null -> Button(enabled = !busy, onClick = ReaManager::downloadSetupFiles) {
                            Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Get setup files")
                        }
                        state.filesUpdate != null -> Button(enabled = !busy, onClick = ReaManager::downloadSetupFiles) {
                            Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Update to v${state.filesUpdate}")
                        }
                        else -> OutlinedButton(enabled = !busy, onClick = ReaManager::downloadSetupFiles) {
                            Text("Download again")
                        }
                    }
                    if (state.filesVersion != null && state.filesUpdate == null) {
                        TextButton(enabled = !busy, onClick = ReaManager::checkForUpdate) { Text("Check for update") }
                    }
                }
                ReaTaskOutput(state, "files")
            }

            // Step 2: Install parts
            InstallStep(state, cardBg, cardBorder)

            // Step 3: Tool groups
            SettingsStepCard(
                3,
                "Tool groups",
                if (state.groups.isNotEmpty()) "${state.groups.size} groups" else null,
                cardBg,
                cardBorder
            ) {
                SettingsHint("REA exposes 200+ tools. Group presets keep agent context tight and focused.")
                if (state.groups.isNotEmpty()) {
                    val grouped = state.allToolNames.size - state.ungrouped.size
                    SettingsMono(
                        "${state.groups.size} groups · $grouped/${state.allToolNames.size} tools grouped" +
                            (if (state.ungrouped.isNotEmpty()) " (${state.ungrouped.size} ungrouped)" else "") +
                            "\n" + (state.toolsServer?.let { "Catalog: $it" } ?: "Install REA & refresh tools to measure context size")
                    )
                } else {
                    SettingsHint("Default groups arrive with the setup files in Step 1.")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = state.groups.isNotEmpty() || state.filesReady, onClick = onOpenGroups) {
                        Icon(Icons.Outlined.Category, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Edit tool groups")
                    }
                    OutlinedButton(enabled = !busy && state.usable, onClick = ReaManager::refreshTools) {
                        Text("Refresh tool list")
                    }
                }
                ReaTaskOutput(state, "tools")
            }

            // Step 4: Connect to agent
            SettingsStepCard(4, "Connect REA to your agent", null, cardBg, cardBorder) {
                ConnectGuide(state)
            }

            // Step 5: Doctor
            SettingsStepCard(5, "Check it works", null, cardBg, cardBorder) {
                SettingsHint("Runs `rea-setup.sh doctor` inside Ubuntu to verify Java, Node, JADX, Apktool & REA.")
                OutlinedButton(enabled = !busy && state.usable, onClick = ReaManager::runDoctor) {
                    Icon(Icons.Outlined.HealthAndSafety, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Run health check")
                }
                ReaTaskOutput(state, "doctor")
                Text("Try in chat", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                listOf(
                    "Use REA to find the APK of com.example.app and list its exported activities.",
                    "With REA, inspect the Flutter / React Native libraries inside app.apk.",
                    "Decompile MainActivity of com.example.app with REA JADX."
                ).forEach { ReaCopyLine(it) }
            }

            SkillPluginCard(state, busy, cardBg, cardBorder, onOpenPlugins)

            ReaInfoCard(
                "Phone access (optional)",
                cardBg,
                cardBorder,
                pill = if (adb.connectedDevice != null) "Connected" to SettingsQuotaGreen else "Optional" to MaterialTheme.colorScheme.primary
            ) {
                SettingsHint("Needed for REA's device tools (listing installed packages, pulling APKs, dynamic instrumentation).")
                val device = adb.connectedDevice
                if (device != null) SettingsMono("adb connected: ${device.serial}")
                else OutlinedButton(onClick = onOpenAdbConnect) { Text("Set up ADB Connect") }
            }

            WebsitesCard(state, cardBg, cardBorder)
            ManualSetupCard(state, cardBg, cardBorder)
            RemoveCard(state, busy, cardBg, cardBorder) { confirm = it }
        }
    }

    confirm?.let { what ->
        val (title, text, action) = when (what) {
            "uninstall" -> Triple(
                "Remove REA?",
                "Removes REA, JADX and apktool${if (state.chroot) " (keeps Java, Node.js and tool groups)" else " inside the Ubuntu container"}.",
                { ReaManager.uninstallRea() }
            )
            else -> Triple(
                "Delete Ubuntu container?",
                "Deletes the entire proot-distro '${ReaManager.CONTAINER}' container and its installed packages.",
                { ReaManager.removeContainer() }
            )
        }
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = { action(); confirm = null }) {
                    Text(if (what == "uninstall") "Remove" else "Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ReaIntroCard(state: ReaManager.State, cardBg: Color, cardBorder: BorderStroke) {
    val context = LocalContext.current
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.BugReport, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text("Reverse engineering with REA", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                when {
                    state.usable && state.requiredDone -> SettingsPill("Ready", SettingsQuotaGreen)
                    state.installed.isNotEmpty() -> SettingsPill("Partly set up", SettingsAmber)
                    else -> SettingsPill("Not set up", MaterialTheme.colorScheme.primary)
                }
            }
            SettingsHint(
                if (state.chroot) "Let AI agents decompile APKs, inspect native `.so` binaries, Hermes bundles & web tabs directly inside the Ubuntu chroot."
                else "Let AI agents decompile APKs, inspect native `.so` binaries, Hermes bundles & live browser tabs inside Ubuntu proot."
            )
            SettingsHint("Install only the parts you need; dependencies are planned automatically.")
            TextButton(onClick = { openReaUrl(context, ReaManager.REA_HOMEPAGE) }, contentPadding = PaddingValues(0.dp)) {
                Text("About REA (github.com/morluto/rea)", fontSize = 12.5.sp)
            }
        }
    }
}

@Composable
private fun SourceRow(source: String, enabled: Boolean) {
    var editing by remember { mutableStateOf(false) }
    var text by remember(source) { mutableStateOf(source) }
    var error by remember { mutableStateOf<String?>(null) }
    if (!editing) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Source: $source",
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = AgySettingsColors.TextSecondary,
                modifier = Modifier.weight(1f)
            )
            TextButton(enabled = enabled, onClick = { editing = true }) { Text("Change", fontSize = 12.sp) }
        }
        return
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; error = null },
        singleLine = true,
        label = { Text("owner/repo@branch") },
        isError = error != null,
        supportingText = { Text(error ?: "Fork of antigem_plugins hosting rea-setup.sh") },
        modifier = Modifier.fillMaxWidth()
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
            runCatching { ReaManager.setSource(text) }
                .onSuccess { editing = false; ReaManager.checkForUpdate() }
                .onFailure { error = it.message }
        }) { Text("Save") }
        TextButton(onClick = { text = ReaManager.DEFAULT_SOURCE }) { Text("Default") }
        TextButton(onClick = { editing = false; text = source }) { Text("Cancel") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstallStep(state: ReaManager.State, cardBg: Color, cardBorder: BorderStroke) {
    val busy = state.busy
    val installedCount = state.installed.size
    val total = Component.entries.size
    val selected = remember { mutableStateListOf<Component>() }
    var initialized by remember { mutableStateOf(false) }
    LaunchedEffect(state.ready, state.installed) {
        if (!initialized && state.ready) {
            selected.clear()
            selected.addAll(Component.entries.filter { (it.required || it == Component.NATIVE) && it !in state.installed })
            initialized = true
        } else {
            selected.removeAll { it in state.installed }
        }
    }
    val plan = ReaManager.plan(selected.toList())

    SettingsStepCard(
        2,
        "Install",
        if (installedCount > 0) "$installedCount of $total" else null,
        cardBg,
        cardBorder,
        badgeColor = if (state.requiredDone) SettingsQuotaGreen else SettingsAmber
    ) {
        SettingsHint("Pick the components you need and tap Install.")
        val facts = listOfNotNull(
            state.containerName?.let { if (state.chroot) "Ubuntu chroot: $it" else "Container: $it" },
            state.nodeVersion?.let { "Node.js $it" },
            state.reaVersion?.let { "REA $it" }
        )
        if (facts.isNotEmpty()) SettingsMono(facts.joinToString("\n"))

        Text("Needed for APK analysis", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Component.entries.filter { it.required }.forEach { c ->
            ComponentRow(c, state, c in selected, busy) { on -> if (on) selected.add(c) else selected.remove(c) }
        }
        Text("Optional", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
        Component.entries.filter { !it.required }.forEach { c ->
            ComponentRow(c, state, c in selected, busy) { on -> if (on) selected.add(c) else selected.remove(c) }
        }

        if (isInstallTask(state.task) || isInstallTask(state.logTask)) BatchProgress(state)
        if (!busy) {
            if (plan.isNotEmpty()) {
                val extra = plan.filter { it !in selected }
                SettingsHint(
                    if (extra.isNotEmpty()) {
                        "Installs ${plan.size} parts: ${plan.joinToString(", ") { it.label }} (includes ${extra.joinToString(", ") { it.label }})"
                    } else {
                        "Installs ${plan.size} parts: ${plan.joinToString(", ") { it.label }}"
                    }
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(enabled = plan.isNotEmpty(), onClick = { ReaManager.installAll(plan) }) {
                    Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (plan.isEmpty()) "Nothing to install" else "Install selected (${plan.size})")
                }
                TextButton(onClick = {
                    selected.clear()
                    selected.addAll(Component.entries.filter { it !in state.installed })
                }) { Text("Select all") }
                TextButton(onClick = { selected.clear() }) { Text("Clear") }
            }
            if (!state.filesReady) SettingsHint("Setup files will be downloaded automatically first.")
        } else {
            SettingsHint("Keep Agentra open — screen stays awake while installing.")
            OutlinedButton(
                onClick = ReaManager::stop,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) {
                Icon(Icons.Outlined.StopCircle, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Stop")
            }
        }
    }
}

@Composable
private fun ComponentRow(
    c: Component,
    state: ReaManager.State,
    checked: Boolean,
    busy: Boolean,
    onCheck: (Boolean) -> Unit
) {
    val installed = c in state.installed
    val running = state.installing == c
    var expanded by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(10.dp), color = AgySettingsColors.CardBgElevated.copy(alpha = if (running) 0.9f else 0.55f)) {
        Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 6.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (installed) {
                    Icon(Icons.Outlined.CheckCircle, "Installed", tint = SettingsQuotaGreen, modifier = Modifier.padding(12.dp).size(22.dp))
                } else {
                    Checkbox(checked = checked, enabled = !busy, onCheckedChange = onCheck)
                }
                Column(Modifier.weight(1f)) {
                    Text(c.label, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                    Text(
                        if (state.chroot && c == Component.CONTAINER) "This phone's runtime"
                        else c.size + when {
                            running -> " · installing..."
                            installed -> " · installed"
                            else -> ""
                        },
                        fontSize = 11.5.sp,
                        color = if (running) MaterialTheme.colorScheme.primary else AgySettingsColors.TextSecondary
                    )
                }
                if (running) {
                    CircularProgressIndicator(Modifier.padding(end = 12.dp).size(18.dp), strokeWidth = 2.dp)
                } else if (!(state.chroot && c == Component.CONTAINER)) {
                    TextButton(enabled = !busy, onClick = { ReaManager.install(c) }) {
                        Text(if (installed) (if (c == Component.REA) "Update" else "Reinstall") else "Install", fontSize = 12.5.sp)
                    }
                }
            }
            if (expanded || running) {
                Text(
                    c.description,
                    fontSize = 12.sp,
                    color = AgySettingsColors.TextSecondary,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
                )
                val missing = c.needs.filter { it !in state.installed }
                if (missing.isNotEmpty() && !installed) {
                    Text(
                        "Also installs: ${missing.joinToString(", ") { it.label }}",
                        fontSize = 11.5.sp,
                        color = SettingsAmber,
                        modifier = Modifier.padding(start = 12.dp, bottom = 8.dp)
                    )
                }
            }
        }
    }
}

private fun isInstallTask(key: String?): Boolean = key == "batch" || Component.entries.any { it.step == key }

@Composable
private fun BatchProgress(state: ReaManager.State) {
    if (isInstallTask(state.task)) {
        val n = state.batch.size
        if (n > 1) {
            LinearProgressIndicator(
                progress = { (state.batchIndex.toFloat() / n).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().clip(CircleShape)
            )
        }
        LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape))
        SettingsHint(state.progress ?: state.log.lastOrNull { !it.startsWith("$") } ?: "Starting...")
    }
    if (isInstallTask(state.logTask) && state.log.isNotEmpty()) SettingsLogBox(state.log)
}

@Composable
private fun ReaTaskOutput(state: ReaManager.State, task: String) {
    if (state.task == task) {
        LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape))
        SettingsHint(state.progress ?: state.log.lastOrNull { !it.startsWith("$") } ?: "Starting...")
        OutlinedButton(onClick = ReaManager::stop) { Text("Stop") }
    }
    if (state.logTask == task && state.log.isNotEmpty()) SettingsLogBox(state.log)
}

@Composable
private fun ConnectGuide(state: ReaManager.State) {
    val onDemand = state.serverTokens(ReaManager.Mode.ON_DEMAND, listOf("all"), emptyList(), false)
    val directDefault = state.serverTokens(ReaManager.Mode.DIRECT, state.defaultSelection.ifEmpty { listOf("all") }, emptyList(), false)
    val directAll = state.serverTokens(ReaManager.Mode.DIRECT, listOf("all"), emptyList(), false)
    SettingsHint("REA works with Antigravity, Claude Code, OpenCode and Codex as a standard stdio MCP server.")
    SettingsMono("MCP command: ${ReaManager.LAUNCHER}")
    if (!state.usable) SettingsHint("Install REA and the MCP launcher above first.")
    Text(
        "On-demand mode (recommended): ≈${formatTokens(onDemand ?: 700)} tokens/request using 4 gateway tools.",
        fontSize = 12.sp
    )
    Text(
        "Direct mode: ${directDefault?.let { "≈${formatTokens(it)} tokens (default groups)" } ?: "≈24k tokens"} / " +
            "${directAll?.let { "≈${formatTokens(it)} tokens (all tools)" } ?: "≈75k tokens"}",
        fontSize = 12.sp
    )
    Text("Manual stdio MCP config", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    ReaCopyLine(ReaManager.LAUNCHER, mono = true)
    ReaCopyLine("REA_MODE=lazy\nREA_GROUPS=all", mono = true)
}

@Composable
private fun SkillPluginCard(
    state: ReaManager.State,
    busy: Boolean,
    cardBg: Color,
    cardBorder: BorderStroke,
    onOpenPlugins: () -> Unit
) {
    ReaInfoCard(
        "REA skill for agents (optional)",
        cardBg,
        cardBorder,
        pill = if (state.pluginInstalled) "v${state.pluginVersion ?: "?"}" to SettingsQuotaGreen else "Optional" to MaterialTheme.colorScheme.primary
    ) {
        SettingsHint("Installs the `rea` skill plugin from the plugin repository so agents know REA's workflows.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = ReaManager::installSkillPlugin) {
                Icon(Icons.Outlined.Extension, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (state.pluginInstalled) "Update skill" else "Install skill")
            }
            TextButton(onClick = onOpenPlugins) { Text("Plugins") }
        }
        ReaTaskOutput(state, "plugin")
    }
}

@Composable
private fun WebsitesCard(state: ReaManager.State, cardBg: Color, cardBorder: BorderStroke) {
    val context = LocalContext.current
    val bridge by ReaWebBridge.state.collectAsState()
    ReaInfoCard(
        "Websites (optional)",
        cardBg,
        cardBorder,
        pill = if (bridge.running) "Listening" to SettingsAmber else null
    ) {
        SettingsHint("Lets REA inspect live tabs in Agentra's browser (DOM, network, JS bundles, background tab screenshots).")
        ReaSwitchRow(
            "Website analysis",
            "Adds the 'web' tool group and instructs agents to inspect tabs via REA CDP bridge.",
            state.webEnabled,
            enabled = state.ready
        ) { ReaManager.setWebEnabled(it) }
        if (!state.webEnabled) return@ReaInfoCard
        if (!state.usable) SettingsHint("Install REA and the MCP launcher above first.")

        ReaSwitchRow(
            "Browser DevTools connection (port ${bridge.port})",
            "Opens ${bridge.endpoint} so REA can attach to open browser tabs.",
            bridge.running
        ) { ReaManager.setBrowserConnection(context, it) }
        Surface(shape = RoundedCornerShape(10.dp), color = SettingsAmber.copy(alpha = 0.12f)) {
            Text(
                "Note: while listening on 127.0.0.1:${bridge.port}, local apps can reach this browser DevTools proxy (auto-stops after 10 min idle).",
                fontSize = 12.sp,
                color = SettingsAmber,
                modifier = Modifier.padding(10.dp)
            )
        }
        bridge.error?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
        if (bridge.running) {
            ReaCopyLine(bridge.endpoint, mono = true)
            SettingsMono(
                "${bridge.connections} open connection(s) · ${bridge.requests} requests" +
                    (bridge.lastActivity?.let { " · last: $it" } ?: "")
            )
        }
    }
}

@Composable
private fun ReaSwitchRow(title: String, text: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onChange(!checked) }
            .semantics { role = Role.Switch; toggleableState = ToggleableState(checked) }
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Text(text, fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onChange, modifier = Modifier.mergedIntoRow())
    }
}

@Composable
private fun ManualSetupCard(state: ReaManager.State, cardBg: Color, cardBorder: BorderStroke) {
    var open by remember { mutableStateOf(false) }
    val repo = runCatching { PluginRepositories.parse(state.source) }.getOrNull()
    val raw = "https://raw.githubusercontent.com/${repo?.slug ?: "Santoshkurmi/antigem_plugins"}/${repo?.ref?.ifBlank { "main" } ?: "main"}/rea/skills/rea/scripts"
    val chrootSetup = "sudo env ANTIGEM_RUNTIME=chroot bash /opt/antigem/share/antigem-rea/rea-setup.sh"
    val steps = if (state.chroot) listOf(
        "1. Help inside Ubuntu chroot:" to "$chrootSetup help",
        "2. Install APK analysis tools:" to "$chrootSetup android",
        "3. Optional extras:" to "$chrootSetup adb hermes debug firmware",
        "4. Check health:" to "rea-mcp doctor"
    ) else listOf(
        "1. Download scripts:" to "mkdir -p \$PREFIX/share/antigem-rea && cd \$PREFIX/share/antigem-rea && for f in files.json rea-setup.sh rea-mcp rea-shell rea-filter.mjs groups.default.json; do curl -fsSLO $raw/\$f; done",
        "2. Install APK analysis stack:" to "bash \$PREFIX/share/antigem-rea/rea-setup.sh android",
        "3. Optional extras:" to "bash \$PREFIX/share/antigem-rea/rea-setup.sh adb hermes debug firmware",
        "4. Verify:" to "rea-mcp doctor"
    )
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Set up in the terminal", fontSize = 14.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Show", fontSize = 12.5.sp) }
            }
            if (!open) {
                SettingsHint("Prefer manual setup? Show equivalent shell commands.")
                return@Column
            }
            steps.forEach { (label, command) ->
                SettingsHint(label)
                ReaCopyLine(command, mono = true)
            }
        }
    }
}

@Composable
private fun RemoveCard(state: ReaManager.State, busy: Boolean, cardBg: Color, cardBorder: BorderStroke, onConfirm: (String) -> Unit) {
    if (state.installed.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Remove", fontSize = 14.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Show", fontSize = 12.5.sp) }
            }
            if (!open) return@Column
            SettingsHint("Remove REA binaries while keeping your projects and container (or delete container separately).")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !busy && state.filesReady && (Component.REA in state.installed || Component.LAUNCHER in state.installed),
                    onClick = { onConfirm("uninstall") }
                ) { Text("Remove REA") }
                if (!state.chroot) {
                    OutlinedButton(
                        enabled = !busy && state.filesReady && Component.CONTAINER in state.installed,
                        onClick = { onConfirm("remove-container") },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) { Text("Delete container") }
                }
            }
            ReaTaskOutput(state, "uninstall")
            ReaTaskOutput(state, "remove-container")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReaServerDialog(
    agent: String,
    existing: Map<String, Map<String, String>>,
    takenNames: Set<String>,
    canReplace: Boolean,
    onDismiss: () -> Unit,
    onSave: (name: String, env: Map<String, String>) -> Unit,
    onOpenRea: (() -> Unit)? = null,
    onOpenGroups: (() -> Unit)? = null
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        ReaManager.init(context)
        ReaManager.refresh()
    }
    val state by ReaManager.state.collectAsState()
    var name by remember {
        mutableStateOf(
            existing.keys.firstOrNull()
                ?: generateSequence(1) { it + 1 }.map { if (it == 1) "rea" else "rea-$it" }.first { it !in takenNames }
        )
    }
    val current = existing[name]
    var mode by remember { mutableStateOf(ReaManager.Mode.ON_DEMAND) }
    var allTools by remember { mutableStateOf(false) }
    val chosen = remember { mutableStateListOf<String>() }
    val direct = remember { mutableStateListOf<String>() }
    var fullSchemas by remember { mutableStateOf(false) }
    var loadedFor by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(name, state.ready, state.groups) {
        if (!state.ready || loadedFor == name) return@LaunchedEffect
        val env = existing[name]
        if (env == null && loadedFor != null) return@LaunchedEffect
        chosen.clear()
        direct.clear()
        if (env != null) {
            mode = ReaManager.modeOf(env)
            val groups = ReaManager.groupsOf(env)
            allTools = groups.isEmpty()
            chosen.addAll(groups)
            direct.addAll(ReaManager.directGroupsOf(env))
            fullSchemas = ReaManager.fullOutputSchemas(env)
        } else {
            mode = ReaManager.Mode.ON_DEMAND
            allTools = false
            chosen.addAll(state.groups.map { it.id }.filter { it != "decompiler" })
            fullSchemas = false
        }
        loadedFor = name
    }

    val nameError = when {
        name.isBlank() -> "Enter a name"
        !Regex("[A-Za-z0-9_-]+").matches(name) -> "Letters, digits, _ and - only"
        current == null && name in takenNames -> "Another server already uses this name"
        current != null && !canReplace -> "Already added — remove first to replace"
        else -> null
    }
    val scope = if (allTools) listOf("all") else chosen.toList()
    val directIds = direct.filter { allTools || it in chosen }
    val usable = state.toolsFor(scope).size
    val directCount = state.toolsFor(scope).intersect(if (directIds.isEmpty()) emptySet() else state.toolsFor(directIds)).size
    val onDemandTokens = state.serverTokens(ReaManager.Mode.ON_DEMAND, scope, directIds, fullSchemas)
    val directTokens = state.serverTokens(ReaManager.Mode.DIRECT, scope, emptyList(), fullSchemas)
    val tokens = if (mode == ReaManager.Mode.ON_DEMAND) onDemandTokens else directTokens
    fun tk(t: Int?) = t?.let { "≈${formatTokens(it)} tokens" } ?: "size unknown until REA is installed"
    val dialogScroll = rememberScrollState()
    val scrollScope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (current != null && canReplace) "REA server '$name' ($agent)" else "Add REA to $agent") },
        text = {
            Column {
                Box(Modifier.weight(1f, fill = false).scrollIndicator(dialogScroll, AlertDialogDefaults.containerColor)) {
                    Column(
                        Modifier.bouncyVerticalScroll(dialogScroll).padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (!state.usable) {
                            Text("REA is not installed yet.", fontSize = 12.5.sp, color = SettingsAmber)
                            if (onOpenRea != null) OutlinedButton(onClick = onOpenRea) { Text("Open REA setup") }
                        }
                        if (AuthPreferences.currentRemoteMode) {
                            Text("Remote server mode is on.", fontSize = 12.5.sp, color = SettingsAmber)
                        }
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it.trim() },
                            singleLine = true,
                            label = { Text("Server name") },
                            isError = nameError != null,
                            supportingText = { Text(nameError ?: "MCP server identifier") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("How the agent sees REA's tools", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        ModeCard(
                            selected = mode == ReaManager.Mode.ON_DEMAND,
                            title = "On demand",
                            badge = "Recommended",
                            cost = tk(onDemandTokens),
                            text = "Exposes 4 lightweight gateway tools to search & call any enabled REA tool."
                        ) { mode = ReaManager.Mode.ON_DEMAND }
                        ModeCard(
                            selected = mode == ReaManager.Mode.DIRECT,
                            title = "Directly",
                            badge = null,
                            cost = tk(directTokens),
                            text = "Registers every enabled tool directly as a top-level MCP tool."
                        ) { mode = ReaManager.Mode.DIRECT }

                        Text("Tools the agent may use", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { allTools = false }) {
                            RadioButton(selected = !allTools, onClick = { allTools = false })
                            Text("Chosen tool groups", fontSize = 13.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { allTools = true }) {
                            RadioButton(selected = allTools, onClick = { allTools = true })
                            Text("All REA tools (${state.allToolNames.size})", fontSize = 13.sp)
                        }
                        if (!allTools && state.groups.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                state.groups.forEach { g ->
                                    FilterChip(
                                        selected = g.id in chosen,
                                        onClick = { if (g.id in chosen) chosen.remove(g.id) else chosen.add(g.id) },
                                        label = { Text("${g.name} · ${g.tools.size}", fontSize = 12.sp) }
                                    )
                                }
                            }
                            if (onOpenGroups != null) TextButton(onClick = onOpenGroups, contentPadding = PaddingValues(0.dp)) {
                                Text("Edit tool groups", fontSize = 12.5.sp)
                            }
                        }

                        if (mode == ReaManager.Mode.ON_DEMAND) {
                            val offerable = state.groups.filter { allTools || it.id in chosen }
                            if (offerable.isNotEmpty()) {
                                Text("Also offer directly (optional)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    offerable.forEach { g ->
                                        FilterChip(
                                            selected = g.id in direct,
                                            onClick = { if (g.id in direct) direct.remove(g.id) else direct.add(g.id) },
                                            label = { Text(g.name, fontSize = 12.sp) }
                                        )
                                    }
                                }
                            }
                        }

                        Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)) {
                            Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Context per request: ${tk(tokens)}", fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                                Text("$usable tools usable ($directCount direct)", fontSize = 12.sp)
                                if (tokens != null && tokens > 40_000) {
                                    Text("High token budget — consider On-demand mode.", fontSize = 11.5.sp, color = SettingsAmber)
                                }
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier
                                .clickable { fullSchemas = !fullSchemas }
                                .semantics { role = Role.Checkbox; toggleableState = ToggleableState(fullSchemas) }
                        ) {
                            Checkbox(checked = fullSchemas, onCheckedChange = { fullSchemas = it }, modifier = Modifier.mergedIntoRow())
                            Column(Modifier.padding(top = 12.dp)) {
                                Text("Full output schemas", fontSize = 13.sp)
                                Text(
                                    "Includes verbose structured output schemas (${ReaManager.FULL_SCHEMA_FACTOR}x size).",
                                    fontSize = 11.5.sp,
                                    color = AgySettingsColors.TextSecondary
                                )
                            }
                        }
                    }
                }
                if (dialogScroll.canScrollForward) {
                    TextButton(
                        onClick = { scrollScope.launch { dialogScroll.animateScrollTo(dialogScroll.maxValue) } },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                    ) {
                        Icon(Icons.Outlined.KeyboardDoubleArrowDown, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("More options below", fontSize = 12.5.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = nameError == null && (allTools || chosen.isNotEmpty()),
                onClick = {
                    onSave(
                        name,
                        ReaManager.serverEnv(
                            if (allTools) emptyList() else chosen.toList(),
                            fullSchemas,
                            mode,
                            directGroups = if (mode == ReaManager.Mode.ON_DEMAND) directIds else emptyList(),
                            base = current.orEmpty()
                        )
                    )
                }
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ModeCard(selected: Boolean, title: String, badge: String?, cost: String, text: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else AgySettingsColors.CardBgElevated,
        border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Row(Modifier.padding(end = 10.dp, top = 6.dp, bottom = 10.dp), verticalAlignment = Alignment.Top) {
            RadioButton(selected = selected, onClick = onClick)
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                    badge?.let { SettingsPill(it, SettingsQuotaGreen) }
                }
                Text("Cost per request: $cost", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
                Text(text, fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
            }
        }
    }
}

internal fun Modifier.scrollIndicator(state: ScrollState, background: Color): Modifier = drawWithContent {
    drawContent()
    val max = state.maxValue
    if (max <= 0 || max == Int.MAX_VALUE) return@drawWithContent
    if (state.canScrollForward) {
        val fade = 36.dp.toPx()
        drawRect(
            brush = Brush.verticalGradient(listOf(background.copy(alpha = 0f), background), startY = size.height - fade, endY = size.height),
            topLeft = Offset(0f, size.height - fade),
            size = Size(size.width, fade)
        )
    }
    val track = size.height - 8.dp.toPx()
    val thumbH = (track * size.height / (size.height + max)).coerceAtLeast(24.dp.toPx())
    val thumbY = 4.dp.toPx() + (track - thumbH) * state.value / max
    val thumbW = 4.dp.toPx()
    drawRoundRect(
        color = Color.Gray.copy(alpha = 0.55f),
        topLeft = Offset(size.width - thumbW, thumbY),
        size = Size(thumbW, thumbH),
        cornerRadius = CornerRadius(thumbW / 2)
    )
}

@Composable
private fun ReaInfoCard(
    title: String,
    cardBg: Color,
    cardBorder: BorderStroke,
    pill: Pair<String, Color>? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                pill?.let { SettingsPill(it.first, it.second) }
            }
            content()
        }
    }
}

@Composable
private fun ReaCopyLine(text: String, mono: Boolean = false) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            if (mono) SettingsMono(text) else Text(text, fontSize = 12.5.sp, color = AgySettingsColors.TextPrimary.copy(alpha = 0.85f))
        }
        IconButton(onClick = { SafeClipboard.copy(context, "Text", text) }) {
            Icon(Icons.Outlined.ContentCopy, "Copy", Modifier.size(18.dp))
        }
    }
}

@Composable
internal fun SettingsStepCard(
    number: Int,
    title: String,
    badge: String?,
    cardBg: Color,
    cardBorder: BorderStroke,
    badgeColor: Color = SettingsQuotaGreen,
    content: @Composable ColumnScope.() -> Unit
) {
    val done = badge != null && badgeColor == SettingsQuotaGreen
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(if (done) SettingsQuotaGreen else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    if (done) Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
                    else Text("$number", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(12.dp))
                Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                badge?.let { SettingsPill(it, badgeColor) }
            }
            content()
        }
    }
}

@Composable
internal fun SettingsPill(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(6.dp), color = color.copy(alpha = 0.12f)) {
        Text(text, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = color, modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp))
    }
}

@Composable
internal fun SettingsHint(text: String) =
    Text(text, fontSize = 12.sp, color = AgySettingsColors.TextSecondary)

@Composable
internal fun SettingsMono(text: String) = Surface(shape = RoundedCornerShape(8.dp), color = AgySettingsColors.CardBgElevated) {
    Text(
        text,
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        color = AgySettingsColors.TextPrimary,
        modifier = Modifier.fillMaxWidth().padding(10.dp)
    )
}

@Composable
internal fun SettingsLogBox(lines: List<String>) {
    val scroll = rememberScrollState()
    LaunchedEffect(lines.size) { scroll.animateScrollTo(scroll.maxValue) }
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 180.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF0A0C10))
            .verticalScroll(scroll)
            .padding(10.dp)
    ) {
        Text(lines.joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 10.5.sp, color = AgySettingsColors.TextPrimary, lineHeight = 14.sp)
    }
}

internal fun formatTokens(tokens: Int): String = if (tokens >= 1000) "${(tokens + 500) / 1000}k" else "$tokens"

private fun openReaUrl(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
