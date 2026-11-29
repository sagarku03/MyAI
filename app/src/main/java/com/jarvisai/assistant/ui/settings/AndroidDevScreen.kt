package com.jarvisai.assistant.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.adb.AdbConnectManager
import com.jarvisai.assistant.browser.PluginRepositories
import com.jarvisai.assistant.data.androiddev.AndroidDevManager
import com.jarvisai.assistant.data.androiddev.AndroidDevManager.Component
import com.jarvisai.assistant.data.androiddev.AndroidDevManager.Framework
import com.jarvisai.assistant.data.clipboard.SafeClipboard
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.components.mergedIntoRow
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AndroidDevScreen(
    onBack: () -> Unit,
    onOpenAdbConnect: () -> Unit = {},
    onOpenPlugins: () -> Unit = {}
) {
    val context = LocalContext.current
    val cardBg = AgySettingsColors.CardBg
    val cardBorder = BorderStroke(1.dp, AgySettingsColors.CardBorder)

    LaunchedEffect(Unit) {
        AndroidDevManager.init(context)
        AdbConnectManager.init(context)
        AdbConnectManager.refresh(quiet = true)
        AndroidDevManager.refresh()
        AndroidDevManager.checkForUpdate()
        while (true) {
            delay(2000)
            if (!AndroidDevManager.state.value.busy) AndroidDevManager.refresh()
        }
    }

    val state by AndroidDevManager.state.collectAsState()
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
                        Text("Android Development", fontWeight = FontWeight.Bold, fontSize = 16.5.sp)
                        Text(
                            if (state.chroot) "Ubuntu Chroot • Kotlin, Flutter & React Native"
                            else "Ubuntu proot-distro • Kotlin, Flutter & React Native",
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
            IntroCard(state, cardBg, cardBorder)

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
                        IconButton(onClick = AndroidDevManager::clearMessage) {
                            Icon(Icons.Default.Close, "Dismiss", Modifier.size(18.dp))
                        }
                    }
                }
            }

            if (!state.ready) {
                SettingsHint("Checking Android Dev setup...")
                return@Column
            }
            if (!state.bootstrapInstalled) {
                DevInfoCard("Install the terminal environment first", cardBg, cardBorder) {
                    SettingsHint("Tools install into Agentra's Ubuntu proot container. Provision Linux Core Engine first.")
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
                SettingsHint("Downloads `android-setup.sh`, `adev`, and `adev-new` on demand.")
                DevSourceRow(state.source, enabled = !busy)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        state.filesVersion == null -> Button(enabled = !busy, onClick = AndroidDevManager::downloadSetupFiles) {
                            Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Get setup files")
                        }
                        state.filesUpdate != null -> Button(enabled = !busy, onClick = AndroidDevManager::downloadSetupFiles) {
                            Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Update to v${state.filesUpdate}")
                        }
                        else -> OutlinedButton(enabled = !busy, onClick = AndroidDevManager::downloadSetupFiles) {
                            Text("Download again")
                        }
                    }
                    if (state.filesVersion != null && state.filesUpdate == null) {
                        TextButton(enabled = !busy, onClick = AndroidDevManager::checkForUpdate) { Text("Check for update") }
                    }
                }
                TaskOutput(state, "files")
            }

            // Step 2: Frameworks & parts
            InstallStep(state, cardBg, cardBorder)

            // Step 3: Hello World Test Builds
            SettingsStepCard(
                3,
                "Build a test app",
                if (state.testApks.isNotEmpty()) "${state.testApks.size} built" else null,
                cardBg,
                cardBorder
            ) {
                SettingsHint("Creates and compiles a hello-world APK inside ~/${AndroidDevManager.PROJECTS_DIR}.")
                Framework.entries.forEach { f -> TestBuildRow(f, state, busy) }
                if (state.task?.startsWith("test-") == true || state.logTask?.startsWith("test-") == true) {
                    TaskOutput(state, state.task ?: state.logTask!!)
                }
            }

            // Step 4: Usage guide
            SettingsStepCard(4, "Use it", null, cardBg, cardBorder) {
                UseGuide(state)
            }

            SkillCard(state, busy, cardBg, cardBorder, onOpenPlugins)

            DevInfoCard(
                "Install on this phone",
                cardBg,
                cardBorder,
                pill = if (adb.connectedDevice != null) "adb connected" to SettingsQuotaGreen else "Optional" to MaterialTheme.colorScheme.primary
            ) {
                SettingsHint("The Install buttons above open Android's package installer; connect ADB for CLI `adev` installs.")
                val device = adb.connectedDevice
                if (device != null) SettingsMono("adb connected: ${device.serial}")
                else OutlinedButton(onClick = onOpenAdbConnect) { Text("Set up ADB Connect") }
            }

            DevInfoCard("Check the tools", cardBg, cardBorder) {
                SettingsHint("Runs `android-setup.sh doctor` to inspect Java, SDK, Flutter, Node & NDK versions.")
                OutlinedButton(enabled = !busy && Component.CONTAINER in state.installed && state.filesReady, onClick = AndroidDevManager::runDoctor) {
                    Icon(Icons.Outlined.HealthAndSafety, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Check")
                }
                TaskOutput(state, "doctor")
            }

            TerminalCard(state, cardBg, cardBorder)
            RemoveCard(state, busy, cardBg, cardBorder) { confirm = it }
        }
    }

    confirm?.let { what ->
        val (title, text, action) = when (what) {
            "uninstall-flutter" -> Triple("Remove Flutter?", "Deletes Flutter SDK and pub cache.", { AndroidDevManager.uninstallFlutter() })
            "clean-cache" -> Triple("Clean Gradle cache?", "Frees space used by Gradle downloads.", { AndroidDevManager.cleanCache() })
            else -> Triple(
                "Remove Android SDK & tools?",
                "Deletes Android SDK, Flutter, Gradle & NDK (${if (state.chroot) "keeps chroot & projects" else "keeps your AndroidProjects"}).",
                { AndroidDevManager.uninstall() }
            )
        }
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = { action(); confirm = null }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun IntroCard(state: AndroidDevManager.State, cardBg: Color, cardBorder: BorderStroke) {
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Android, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text("Build Android apps on this phone", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                when {
                    state.anyReady -> SettingsPill("Ready", SettingsQuotaGreen)
                    state.installed.isNotEmpty() -> SettingsPill("Partly set up", SettingsAmber)
                    else -> SettingsPill("Not set up", MaterialTheme.colorScheme.primary)
                }
            }
            SettingsHint(
                if (state.chroot) "Create and compile Kotlin/Compose, Flutter & React Native APKs natively inside the Ubuntu chroot."
                else "Create and compile Kotlin/Compose, Flutter & React Native APKs natively inside Ubuntu proot-distro."
            )
            SettingsHint("Install only the frameworks you plan to build with.")
        }
    }
}

@Composable
private fun DevSourceRow(source: String, enabled: Boolean) {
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
        supportingText = { Text(error ?: "Repository hosting android-setup.sh") },
        modifier = Modifier.fillMaxWidth()
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
            runCatching { AndroidDevManager.setSource(text) }
                .onSuccess { editing = false; AndroidDevManager.checkForUpdate() }
                .onFailure { error = it.message }
        }) { Text("Save") }
        TextButton(onClick = { text = AndroidDevManager.DEFAULT_SOURCE }) { Text("Default") }
        TextButton(onClick = { editing = false; text = source }) { Text("Cancel") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstallStep(state: AndroidDevManager.State, cardBg: Color, cardBorder: BorderStroke) {
    val busy = state.busy
    val frameworks = remember { mutableStateListOf(Framework.KOTLIN) }
    val extras = remember { mutableStateListOf<Component>() }
    val wanted = (frameworks.flatMap { AndroidDevManager.componentsFor(it) } + extras).distinct()
    val plan = AndroidDevManager.plan(wanted)
    val readyCount = Framework.entries.count { state.ready(it) }

    SettingsStepCard(
        2,
        "Install",
        if (readyCount > 0) "$readyCount/${Framework.entries.size} ready" else null,
        cardBg,
        cardBorder,
        badgeColor = if (readyCount > 0) SettingsQuotaGreen else SettingsAmber
    ) {
        SettingsHint("Pick what you want to build:")
        val facts = listOfNotNull(
            state.containerName?.let { if (state.chroot) "Ubuntu chroot: $it" else "Container: $it" },
            state.platforms.takeIf { it.isNotEmpty() }?.let { "SDK platforms: ${it.joinToString()}" },
            state.flutterVersion?.let { "Flutter $it" },
            state.nodeVersion?.let { "Node.js $it" }
        )
        if (facts.isNotEmpty()) SettingsMono(facts.joinToString("\n"))

        Text("What will you build?", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Framework.entries.forEach { f ->
            FrameworkRow(f, state, f in frameworks, busy) { on ->
                if (on) frameworks.add(f) else frameworks.remove(f)
            }
        }
        Text("Extras", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
        listOf(Component.ADB, Component.NDK).forEach { c ->
            PartRow(c, state, checked = c in extras, busy = busy) { on -> if (on) extras.add(c) else extras.remove(c) }
        }

        if (isDevInstallTask(state.task) || isDevInstallTask(state.logTask)) DevBatchProgress(state)
        if (!busy) {
            if (plan.isNotEmpty()) {
                SettingsHint("Installs ${plan.size} part${if (plan.size == 1) "" else "s"}: ${plan.joinToString(", ") { it.label }}")
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(enabled = plan.isNotEmpty(), onClick = { AndroidDevManager.installAll(plan) }) {
                    Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (plan.isEmpty()) "Nothing to install" else "Install selected (${plan.size})")
                }
            }
            if (!state.filesReady) SettingsHint("Setup files will be downloaded automatically first.")
        } else if (isDevInstallTask(state.task)) {
            SettingsHint("Keep Agentra open — screen stays awake while installing.")
            OutlinedButton(
                onClick = AndroidDevManager::stop,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) {
                Icon(Icons.Outlined.StopCircle, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Stop")
            }
        }
        var showParts by remember { mutableStateOf(false) }
        TextButton(onClick = { showParts = !showParts }, contentPadding = PaddingValues(0.dp)) {
            Text(if (showParts) "Hide parts" else "All parts (install / repair individually)", fontSize = 12.5.sp)
        }
        if (showParts) {
            Component.entries.forEach { c -> PartRow(c, state, checked = false, busy = busy, onCheck = null) }
        }
    }
}

@Composable
private fun FrameworkRow(f: Framework, state: AndroidDevManager.State, checked: Boolean, busy: Boolean, onCheck: (Boolean) -> Unit) {
    val ready = state.ready(f)
    val missing = AndroidDevManager.componentsFor(f).filter { it !in state.installed }
    Surface(shape = RoundedCornerShape(10.dp), color = AgySettingsColors.CardBgElevated.copy(alpha = 0.55f)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = !busy && !ready) { onCheck(!checked) }
                .semantics {
                    if (!ready) {
                        role = Role.Checkbox
                        toggleableState = ToggleableState(checked)
                    }
                }
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.Top
        ) {
            if (ready) {
                Icon(Icons.Outlined.CheckCircle, "Ready", tint = SettingsQuotaGreen, modifier = Modifier.padding(12.dp).size(22.dp))
            } else {
                Checkbox(checked = checked, enabled = !busy, onCheckedChange = onCheck, modifier = Modifier.mergedIntoRow())
            }
            Column(Modifier.weight(1f).padding(top = 10.dp, end = 8.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(f.label, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                Text(
                    if (ready) "Ready" else "${f.size} · needs ${missing.joinToString(", ") { it.label }}",
                    fontSize = 11.5.sp,
                    color = if (ready) SettingsQuotaGreen else AgySettingsColors.TextSecondary
                )
                Text(f.description, fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
            }
        }
    }
}

@Composable
private fun PartRow(c: Component, state: AndroidDevManager.State, checked: Boolean, busy: Boolean, onCheck: ((Boolean) -> Unit)?) {
    val installed = c in state.installed
    val running = state.installing == c
    var expanded by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(10.dp), color = AgySettingsColors.CardBgElevated.copy(alpha = if (running) 0.9f else 0.55f)) {
        Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 6.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    installed -> Icon(Icons.Outlined.CheckCircle, "Installed", tint = SettingsQuotaGreen, modifier = Modifier.padding(12.dp).size(22.dp))
                    onCheck != null -> Checkbox(checked = checked, enabled = !busy, onCheckedChange = onCheck)
                    else -> Icon(Icons.Outlined.RadioButtonUnchecked, "Not installed", tint = AgySettingsColors.TextSecondary, modifier = Modifier.padding(12.dp).size(22.dp))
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
                    TextButton(enabled = !busy, onClick = { AndroidDevManager.install(c) }) {
                        Text(if (installed) (if (c == Component.FLUTTER) "Update" else "Reinstall") else "Install", fontSize = 12.5.sp)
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

@Composable
private fun TestBuildRow(f: Framework, state: AndroidDevManager.State, busy: Boolean) {
    val running = state.task == "test-${f.key}"
    val apk = state.testApks[f.key]
    val ready = state.ready(f)
    Surface(shape = RoundedCornerShape(10.dp), color = AgySettingsColors.CardBgElevated.copy(alpha = if (running) 0.9f else 0.55f)) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(f.label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(
                    when {
                        running -> "Building..."
                        apk != null -> "~/${AndroidDevManager.PROJECTS_DIR}/hello-${f.key} · APK built"
                        !ready -> "Install ${f.label} above first"
                        else -> "~/${AndroidDevManager.PROJECTS_DIR}/hello-${f.key}"
                    },
                    fontSize = 11.5.sp,
                    color = if (apk != null && !running) SettingsQuotaGreen else AgySettingsColors.TextSecondary
                )
            }
            if (running) {
                CircularProgressIndicator(Modifier.padding(end = 12.dp).size(18.dp), strokeWidth = 2.dp)
            } else {
                if (apk != null) TextButton(onClick = { AndroidDevManager.installApk(apk) }) { Text("Install", fontSize = 12.5.sp) }
                TextButton(enabled = !busy && ready, onClick = { AndroidDevManager.testBuild(f) }) {
                    Text(if (apk != null) "Rebuild" else "Build", fontSize = 12.5.sp)
                }
            }
        }
    }
}

private fun isDevInstallTask(key: String?): Boolean = key == "batch" || Component.entries.any { it.step == key }

@Composable
private fun DevBatchProgress(state: AndroidDevManager.State) {
    if (isDevInstallTask(state.task)) {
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
    if (isDevInstallTask(state.logTask) && state.log.isNotEmpty()) SettingsLogBox(state.log)
}

@Composable
private fun TaskOutput(state: AndroidDevManager.State, task: String) {
    if (state.task == task) {
        LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape))
        SettingsHint(state.progress ?: state.log.lastOrNull { !it.startsWith("$") } ?: "Starting...")
        OutlinedButton(onClick = AndroidDevManager::stop) { Text("Stop") }
    }
    if (state.logTask == task && state.log.isNotEmpty()) SettingsLogBox(state.log)
}

@Composable
private fun UseGuide(state: AndroidDevManager.State) {
    SettingsHint("Any agent with terminal access builds with `adev` and creates projects with `adev-new`:")
    if (Component.LAUNCHER !in state.installed) SettingsHint("Install Kotlin / Java / Compose above first.")
    DevCopyLine("adev-new compose ~/${AndroidDevManager.PROJECTS_DIR}/my-app", mono = true)
    DevCopyLine("cd ~/${AndroidDevManager.PROJECTS_DIR}/my-app && adev ./gradlew assembleDebug", mono = true)
    Text("Try in chat", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    listOf(
        "Create a Jetpack Compose app called HabitTracker in ~/AndroidProjects and build its debug APK.",
        "Make a Flutter counter app in ~/AndroidProjects/flutter_counter and build it.",
        "Create a React Native app in ~/AndroidProjects/rn_demo and build the Android debug APK."
    ).forEach { DevCopyLine(it) }
}

@Composable
private fun SkillCard(
    state: AndroidDevManager.State,
    busy: Boolean,
    cardBg: Color,
    cardBorder: BorderStroke,
    onOpenPlugins: () -> Unit
) {
    DevInfoCard(
        "Android Development skill for agents",
        cardBg,
        cardBorder,
        pill = if (state.pluginInstalled) "v${state.pluginVersion ?: "?"}" to SettingsQuotaGreen else "Recommended" to MaterialTheme.colorScheme.primary
    ) {
        SettingsHint("Installs the `android-dev` skill plugin from the plugin repository so agents know `adev` & SDK workflows.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = AndroidDevManager::installSkillPlugin) {
                Icon(Icons.Outlined.Extension, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (state.pluginInstalled) "Update skill" else "Install skill")
            }
            TextButton(onClick = onOpenPlugins) { Text("Plugins") }
        }
        TaskOutput(state, "plugin")
    }
}

@Composable
private fun TerminalCard(state: AndroidDevManager.State, cardBg: Color, cardBorder: BorderStroke) {
    var open by remember { mutableStateOf(false) }
    val repo = runCatching { PluginRepositories.parse(state.source) }.getOrNull()
    val raw = "https://raw.githubusercontent.com/${repo?.slug ?: "Santoshkurmi/antigem_plugins"}/${repo?.ref?.ifBlank { "main" } ?: "main"}/android-dev/skills/android-dev/scripts"
    val s = "\$PREFIX/share/antigem-android/android-setup.sh"
    val c = "sudo env ANTIGEM_RUNTIME=chroot bash /opt/antigem/share/antigem-android/android-setup.sh"
    val steps = if (state.chroot) listOf(
        "1. Show help:" to "$c help",
        "2. Install Kotlin/Compose SDK:" to "$c kotlin",
        "3. Install Flutter + React Native extras:" to "$c flutter flutter-release node ndk",
        "4. Check & build test APK:" to "$c doctor && $c test compose"
    ) else listOf(
        "1. Download setup scripts:" to "mkdir -p \$PREFIX/share/antigem-android && cd \$PREFIX/share/antigem-android && for f in files.json android-setup.sh adev adev-new; do curl -fsSLO $raw/\$f; done",
        "2. Install Kotlin/Compose SDK:" to "bash $s kotlin",
        "3. Install Flutter + React Native extras:" to "bash $s flutter flutter-release node ndk",
        "4. Check & build test APK:" to "bash $s doctor && bash $s test compose"
    )
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Set up in the terminal", fontSize = 14.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Show", fontSize = 12.5.sp) }
            }
            if (!open) {
                SettingsHint("Show manual terminal commands for `android-setup.sh`.")
                return@Column
            }
            steps.forEach { (label, command) ->
                SettingsHint(label)
                DevCopyLine(command, mono = true)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemoveCard(state: AndroidDevManager.State, busy: Boolean, cardBg: Color, cardBorder: BorderStroke, onConfirm: (String) -> Unit) {
    if (state.installed.none { it == Component.SDK || it == Component.FLUTTER || it == Component.LAUNCHER }) return
    var open by remember { mutableStateOf(false) }
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Free space / remove", fontSize = 14.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Show", fontSize = 12.5.sp) }
            }
            if (!open) return@Column
            SettingsHint("Your ~/AndroidProjects folder is never deleted when removing toolchains.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(enabled = !busy && state.filesReady, onClick = { onConfirm("clean-cache") }) { Text("Clean Gradle cache") }
                if (Component.FLUTTER in state.installed) {
                    OutlinedButton(enabled = !busy && state.filesReady, onClick = { onConfirm("uninstall-flutter") }) { Text("Remove Flutter") }
                }
                OutlinedButton(
                    enabled = !busy && state.filesReady,
                    onClick = { onConfirm("uninstall") },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("Remove all") }
            }
            TaskOutput(state, "clean-cache")
            TaskOutput(state, "uninstall-flutter")
            TaskOutput(state, "uninstall")
        }
    }
}

@Composable
private fun DevInfoCard(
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
private fun DevCopyLine(text: String, mono: Boolean = false) {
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
