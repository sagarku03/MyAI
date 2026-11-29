package com.jarvisai.assistant.ui.settings.chroot

import android.net.Uri
import android.os.StatFs
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExitToApp
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.ViewList
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.BuildConfig
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.terminal.LocalEnvironmentManager
import com.jarvisai.assistant.terminal.LocalServerManager
import com.jarvisai.assistant.terminal.LocalTerminalManager
import com.jarvisai.assistant.terminal.chroot.ChrootConfig
import com.jarvisai.assistant.terminal.chroot.ChrootDnsMode
import com.jarvisai.assistant.terminal.chroot.ChrootExitBehavior
import com.jarvisai.assistant.terminal.chroot.ChrootInstall
import com.jarvisai.assistant.terminal.chroot.ChrootInstaller
import com.jarvisai.assistant.terminal.chroot.ChrootManager
import com.jarvisai.assistant.terminal.chroot.ChrootNsMode
import com.jarvisai.assistant.terminal.chroot.ChrootPackageBundle
import com.jarvisai.assistant.terminal.chroot.ChrootScripts
import com.jarvisai.assistant.terminal.chroot.ChrootUsage
import com.jarvisai.assistant.ui.components.mergedIntoRow
import com.jarvisai.assistant.ui.components.toggleRowSemantics
import com.jarvisai.assistant.ui.settings.AgySettingsColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChrootRuntimeCard(
    cardBg: Color,
    cardBorder: BorderStroke,
    onManage: (String) -> Unit,
    onInstalled: (ChrootInstall) -> Unit
) {
    val context = LocalContext.current
    val installs by ChrootManager.installs.collectAsState()
    val activePath by ChrootManager.activePath.collectAsState()
    val found by ChrootManager.found.collectAsState()
    var showSetup by remember { mutableStateOf(false) }

    LaunchedEffect(installs.size) { if (installs.isNotEmpty()) ChrootManager.scan(context) }

    if (showSetup) {
        ChrootSetupDialog(onDismiss = { showSetup = false }) { inst ->
            showSetup = false
            onInstalled(inst)
        }
    }

    ChrootSection(
        "Ubuntu chroot (root)",
        when {
            !BuildConfig.HAS_CHROOT -> "Needs a rooted phone and the chroot build of Agentra."
            installs.isEmpty() -> "Not installed yet (optional, requires root)."
            else -> "Real Ubuntu container (apt, glibc, sudo, isolated or shared mounts)."
        },
        Icons.Outlined.Storage,
        AgySettingsColors.QuotaGreen,
        cardBg,
        cardBorder
    ) {
        installs.forEach { inst ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (installs.size > 1) {
                    RadioButton(
                        selected = inst.path == activePath,
                        onClick = { ChrootManager.setSelected(context, inst.path) },
                        colors = RadioButtonDefaults.colors(selectedColor = AgySettingsColors.Terracotta)
                    )
                }
                Column(Modifier.weight(1f).clickable { onManage(inst.path) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(inst.name, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
                        val f = found?.firstOrNull { it.path == inst.path }
                        when {
                            f == null -> Unit
                            f.running -> { Spacer(Modifier.width(6.dp)); ChrootTag("running", AgySettingsColors.QuotaGreen) }
                            f.mounted -> { Spacer(Modifier.width(6.dp)); ChrootTag("mounted", AgySettingsColors.Warning) }
                            else -> { Spacer(Modifier.width(6.dp)); ChrootTag("stopped", AgySettingsColors.TextSecondary) }
                        }
                        if (inst.path == activePath && AuthPreferences(context).isChrootModeSync()) {
                            Spacer(Modifier.width(6.dp))
                            ChrootTag("in use", AgySettingsColors.Info)
                        }
                        if (inst.legacy) {
                            Spacer(Modifier.width(6.dp))
                            ChrootTag("legacy", AgySettingsColors.Warning)
                        }
                    }
                    Text("${inst.os} · ${inst.user}", fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
                    Text(inst.path, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = AgySettingsColors.TextSecondary)
                }
                TextButton(onClick = { onManage(inst.path) }) { Text("Manage >", color = AgySettingsColors.Terracotta, fontSize = 12.5.sp) }
            }
            HorizontalDivider(color = AgySettingsColors.CardBorder.copy(alpha = 0.4f))
        }
        if (installs.size > 1) ChrootNote("Selected container is used when Ubuntu chroot mode is active.")
        Spacer(Modifier.height(6.dp))
        Button(
            onClick = { showSetup = true },
            colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta),
            shape = RoundedCornerShape(10.dp)
        ) {
            Text(
                when {
                    !BuildConfig.HAS_CHROOT -> "Get the chroot build"
                    installs.isEmpty() -> "Install or find Ubuntu chroot"
                    else -> "Install another / find existing"
                }
            )
        }
    }
}

@Composable
fun TermuxRuntimeCard(
    cardBg: Color,
    cardBorder: BorderStroke,
    onInstall: () -> Unit,
    onUseTermux: () -> Unit = {}
) {
    val context = LocalContext.current
    val installerState by LocalEnvironmentManager.installerState.collectAsState()
    val installed = remember(installerState) { LocalEnvironmentManager.isTermuxInstalled(context) }
    val inChroot = AuthPreferences(context).isChrootModeSync()

    ChrootSection(
        "Agentra Linux (Termux / PRoot)",
        if (installed) "Built-in rootless Linux environment in Agentra app storage."
        else "Not installed yet (no root required).",
        Icons.Outlined.Terminal,
        AgySettingsColors.AccentIndigo,
        cardBg,
        cardBorder
    ) {
        if (!installed) {
            Button(
                onClick = onInstall,
                colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("Install Agentra environment")
            }
        } else {
            if (inChroot) {
                Button(
                    onClick = onUseTermux,
                    colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.AccentIndigo),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Switch active runtime back to Termux")
                }
            } else {
                ChrootNote("Currently active runtime. Chroot containers can still be installed and managed above.")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChrootManageScreen(
    path: String?,
    cardBg: Color,
    cardBorder: BorderStroke,
    onOpenTerminal: () -> Unit,
    onDeleted: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val installs by ChrootManager.installs.collectAsState()
    val activePath by ChrootManager.activePath.collectAsState()
    val install = installs.firstOrNull { it.path == (path ?: activePath) } ?: installs.firstOrNull()
    val status by ChrootManager.status.collectAsState()
    val task by ChrootManager.task.collectAsState()
    val probe by ChrootManager.probe.collectAsState()
    var busy by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var showProcesses by remember { mutableStateOf(false) }
    var confirmUnmount by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var deleteText by remember { mutableStateOf("") }
    var deleteMounts by remember { mutableStateOf<Result<List<Pair<Int, String>>>?>(null) }
    var exitBehavior by remember { mutableStateOf(ChrootManager.exitBehavior(context)) }

    if (install == null) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text("No Ubuntu chroot installed.", color = AgySettingsColors.TextSecondary)
        }
        return
    }
    val isActiveRuntime = AuthPreferences(context).isChrootModeSync() && install.path == activePath
    val s = status?.takeIf { it.path == install.path }
    var usage by remember(install.path) { mutableStateOf<ChrootUsage?>(null) }
    var usageBusy by remember(install.path) { mutableStateOf(false) }

    var showRestore by remember { mutableStateOf(false) }
    var backupFormat by remember { mutableStateOf(ChrootManager.BackupFormat.GZIP) }
    fun startBackup(uri: Uri, format: ChrootManager.BackupFormat) {
        ChrootManager.runTask(context, "Backing up ${install.name}") { log ->
            ChrootManager.backup(context, install, uri, format, clean = false, totalKbHint = usage?.totalKb, onLine = log)
        }
    }
    val gzLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ChrootManager.BackupFormat.GZIP.mime)) { uri ->
        if (uri != null) startBackup(uri, ChrootManager.BackupFormat.GZIP)
    }
    val xzLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ChrootManager.BackupFormat.XZ.mime)) { uri ->
        if (uri != null) startBackup(uri, ChrootManager.BackupFormat.XZ)
    }
    val imageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) ChrootManager.runTask(context, "Exporting clean image") { log ->
            ChrootManager.exportCleanImage(context, install, tree, usage?.totalKb, log)
        }
    }
    if (showRestore) {
        ChrootSetupDialog(onDismiss = { showRestore = false }, restore = true) { inst ->
            showRestore = false
            message = "Restored as '${inst.name}'. Activate it from the Chroot list." to false
        }
    }

    fun measure() {
        if (usageBusy) return
        usageBusy = true
        scope.launch {
            usage = ChrootManager.refreshUsage(context, install)
            usageBusy = false
        }
    }

    LaunchedEffect(install.path) {
        ChrootManager.refreshStatus(context, install)
        if (probe == null) ChrootManager.probe(context)
        measure()
    }

    fun action(label: String, block: suspend () -> ChrootManager.SuResult?) {
        if (busy != null) return
        busy = label
        message = null
        scope.launch {
            val r = try { block() } catch (e: Exception) { ChrootManager.SuResult(-1, emptyList(), e.message ?: "$e") }
            busy = null
            if (r != null) message = (if (r.ok) "$label: done" else "$label failed: ${r.message()}") to !r.ok
            ChrootManager.refreshStatus(context, install)
        }
    }

    suspend fun followBridge(): ChrootManager.SuResult {
        repeat(16) {
            delay(1500)
            val st = ChrootManager.refreshStatus(context, install)
            if (st?.bridgePid != null) return ChrootManager.SuResult(0, emptyList(), "")
        }
        return ChrootManager.SuResult(1, emptyList(), "The IDE bridge did not come up in the chroot.")
    }

    confirmUnmount?.let { mp ->
        AlertDialog(
            onDismissRequest = { confirmUnmount = null },
            title = { Text("Unmount?") },
            text = { Text("Unmount $mp? Programs inside the chroot using it may fail.") },
            confirmButton = {
                Button(
                    onClick = { confirmUnmount = null; action("Unmount") { ChrootManager.unmount(context, mp, install) } },
                    colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta)
                ) { Text("Unmount") }
            },
            dismissButton = { TextButton(onClick = { confirmUnmount = null }) { Text("Cancel") } }
        )
    }
    if (confirmDelete) {
        LaunchedEffect(Unit) {
            deleteMounts = null
            deleteMounts = ChrootManager.mountsEverywhere(context, install)
        }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${install.name}?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "Everything in ${install.path}${usage?.let { " (${formatKb(it.totalKb)})" } ?: ""} will be permanently deleted.",
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("Mounted inside right now:", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    when (val m = deleteMounts) {
                        null -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = AgySettingsColors.Terracotta)
                            Spacer(Modifier.width(8.dp))
                            Text("Checking...", fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
                        }
                        else -> m.fold(
                            onSuccess = { list ->
                                if (list.isEmpty()) Text("Nothing mounted.", fontSize = 12.sp, color = AgySettingsColors.QuotaGreen)
                                list.forEach { (pid, mp) ->
                                    Text(
                                        "• ${mp.removePrefix(install.path).ifEmpty { "/" }} (${if (pid == 1) "Android namespace" else "pid $pid"})",
                                        fontSize = 11.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = AgySettingsColors.Warning
                                    )
                                }
                                if (list.isNotEmpty()) ChrootNote("Active mounts are unmounted before removal.")
                            },
                            onFailure = { Text("Could not check mounts: ${it.message}", fontSize = 12.sp, color = AgySettingsColors.Danger) }
                        )
                    }
                    if (isActiveRuntime) ChrootNote("This chroot is currently in use; the runtime will switch back to Termux.", AgySettingsColors.Warning)
                    Spacer(Modifier.height(10.dp))
                    Text("Type '${install.name}' to confirm:", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(deleteText, { deleteText = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        val wasActive = isActiveRuntime
                        ChrootManager.runTask(context, "Deleting ${install.name}") { log ->
                            if (wasActive) LocalServerManager.stopServerCompletely()
                            ChrootManager.delete(context, install, log).also { r ->
                                if (r.ok && wasActive) ChrootManager.reopenApp(context)
                                else if (r.ok) scope.launch { onDeleted() }
                            }
                        }
                    },
                    enabled = deleteText.trim() == install.name && deleteMounts != null,
                    colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Danger)
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
        )
    }
    task?.let { t ->
        AlertDialog(
            onDismissRequest = { if (!t.running) ChrootManager.clearTask() },
            title = { Text(t.title) },
            text = {
                Column {
                    if (t.running) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = AgySettingsColors.Terracotta)
                            Spacer(Modifier.width(8.dp))
                            Text("Running...", fontSize = 12.5.sp)
                        }
                    } else {
                        Text(
                            if (t.exitCode == 0) "Finished" else "Failed (exit ${t.exitCode})",
                            color = if (t.exitCode == 0) AgySettingsColors.QuotaGreen else AgySettingsColors.Danger,
                            fontSize = 12.5.sp,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }
                    ChrootLog(t.lines, maxHeight = 360)
                }
            },
            confirmButton = { TextButton(onClick = { ChrootManager.clearTask() }, enabled = !t.running) { Text("Close") } }
        )
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = chrootColumnSpacing) {
        val procs = s?.processCount ?: 0
        val mounted = s != null && s.error == null && (s.holderPid != null || s.mounts.isNotEmpty())
        val (stateText, stateColor) = when {
            s == null -> "Checking..." to AgySettingsColors.TextSecondary
            s.error != null -> s.error to AgySettingsColors.Danger
            procs > 0 -> "Running · $procs process${if (procs == 1) "" else "es"}${s.sinceEpochSec?.let { " · ${formatAge(it)}" } ?: ""}" to AgySettingsColors.QuotaGreen
            mounted -> "Mounted (idle)" to AgySettingsColors.Warning
            else -> "Stopped" to AgySettingsColors.TextSecondary
        }
        ChrootSection(
            install.name,
            "${install.os} · ${install.arch} · user ${install.user}" + if (install.uid >= 0) " (uid ${install.uid})" else "",
            Icons.Outlined.Memory,
            stateColor,
            cardBg,
            cardBorder
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stateText, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = stateColor, modifier = Modifier.weight(1f, fill = false))
                if (isActiveRuntime) { Spacer(Modifier.width(8.dp)); ChrootTag("in use", AgySettingsColors.QuotaGreen) }
                if (install.legacy) { Spacer(Modifier.width(8.dp)); ChrootTag("legacy", AgySettingsColors.Warning) }
            }
            val free = runCatching { StatFs("/data").availableBytes }.getOrDefault(-1L)
            Text(
                (usage?.let { "Uses ${formatKb(it.totalKb)}" } ?: if (usageBusy) "Measuring size..." else "Size unknown") +
                    (if (free >= 0) " · ${formatBytes(free)} free on /data" else ""),
                fontSize = 12.5.sp,
                color = AgySettingsColors.TextPrimary,
                modifier = Modifier.padding(top = 2.dp)
            )
            if (isActiveRuntime && s != null && s.error == null) {
                Text(
                    if (s.bridgePid != null) "IDE bridge running (pid ${s.bridgePid})" else "IDE bridge not running",
                    fontSize = 12.sp,
                    color = if (s.bridgePid != null) AgySettingsColors.QuotaGreen else AgySettingsColors.TextSecondary
                )
            }
            Text(install.path, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = AgySettingsColors.TextSecondary)
            if (install.legacy) ChrootNote("Installed by an earlier version without a manifest.", AgySettingsColors.Warning)
            message?.let { (text, isError) ->
                Text(text, fontSize = 12.sp, color = if (isError) AgySettingsColors.Danger else AgySettingsColors.QuotaGreen, modifier = Modifier.padding(top = 4.dp))
            }
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (procs > 0 || mounted) {
                    Button(
                        onClick = {
                            action("Stop") {
                                ChrootManager.stop(context, install).also { if (isActiveRuntime) LocalServerManager.onChrootStopped() }
                            }
                        },
                        enabled = busy == null,
                        colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Warning),
                        shape = RoundedCornerShape(10.dp)
                    ) { Text("Stop") }
                }
                if (procs == 0 || (isActiveRuntime && s?.bridgePid == null)) {
                    Button(
                        onClick = {
                            action("Start") {
                                if (isActiveRuntime) {
                                    LocalServerManager.startServer(context, forceRestart = true)
                                    followBridge()
                                } else {
                                    val r = ChrootManager.start(context, install)
                                    ChrootManager.SuResult(if (r.ok) 0 else 1, emptyList(), r.message)
                                }
                            }
                        },
                        enabled = busy == null,
                        colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Outlined.PlayArrow, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Start")
                    }
                }
                if (!isActiveRuntime) {
                    OutlinedButton(
                        onClick = {
                            action("Activate") {
                                ChrootManager.activate(context, install)
                                LocalServerManager.startServer(context, forceRestart = true)
                                followBridge()
                            }
                        },
                        enabled = busy == null,
                        shape = RoundedCornerShape(10.dp)
                    ) { Text("Use as active runtime") }
                }
                if (isActiveRuntime && s?.bridgePid != null) {
                    OutlinedButton(
                        onClick = { action("Restart bridge") { LocalServerManager.restartServerAndWait(context); followBridge() } },
                        enabled = busy == null,
                        shape = RoundedCornerShape(10.dp)
                    ) { Text("Restart bridge") }
                }
                if (isActiveRuntime) {
                    OutlinedButton(
                        onClick = { LocalTerminalManager.createNewSession(context, sessionTitle = install.user); onOpenTerminal() },
                        shape = RoundedCornerShape(10.dp)
                    ) { Text("Terminal") }
                    OutlinedButton(
                        onClick = { LocalTerminalManager.createNewSession(context, initialCommand = "sudo -i", sessionTitle = "root"); onOpenTerminal() },
                        shape = RoundedCornerShape(10.dp)
                    ) { Text("Root shell") }
                }
                TextButton(
                    onClick = { action("Refresh") { ChrootManager.refreshStatus(context, install); null } },
                    enabled = busy == null
                ) { Text("Refresh", color = AgySettingsColors.Terracotta) }
            }
            if (busy != null) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = AgySettingsColors.Terracotta)
                    Spacer(Modifier.width(8.dp))
                    Text("$busy...", fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
                }
            }
            HorizontalDivider(color = AgySettingsColors.CardBorder.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { deleteText = ""; confirmDelete = true },
                    enabled = busy == null,
                    border = BorderStroke(1.dp, AgySettingsColors.Danger.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Outlined.Delete, null, tint = AgySettingsColors.Danger, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Delete this Ubuntu", color = AgySettingsColors.Danger)
                }
                if (!isActiveRuntime) {
                    TextButton(onClick = { ChrootManager.forget(context, install.path); onDeleted() }) {
                        Text("Forget (keep files)", color = AgySettingsColors.TextSecondary, fontSize = 12.5.sp)
                    }
                }
            }
        }

        ChrootSection(
            "Mounts",
            "Active mounts (${s?.let { if (it.holderPid != null) "private namespace" else if (it.mounts.isNotEmpty()) "Android namespace" else "none" } ?: "checking"})",
            Icons.Outlined.ViewList,
            AgySettingsColors.AccentIndigo,
            cardBg,
            cardBorder
        ) {
            val mounts = s?.mounts.orEmpty()
            if (mounts.isEmpty()) Text("Nothing is mounted.", fontSize = 12.5.sp, color = AgySettingsColors.TextSecondary)
            mounts.forEach { m ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            m.mountPoint.removePrefix(install.path).ifEmpty { "/ (rootfs bind)" },
                            fontSize = 12.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            color = AgySettingsColors.TextPrimary
                        )
                        Text("${m.fsType} · ${m.source}${if (m.readOnly) " · read-only" else ""}", fontSize = 11.sp, color = AgySettingsColors.TextSecondary)
                    }
                    if (m.mountPoint != install.path) {
                        TextButton(onClick = { confirmUnmount = m.mountPoint }, enabled = busy == null) {
                            Text("Unmount", color = AgySettingsColors.Danger, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        val conf = s?.config
        if (conf != null && s.error == null) {
            ChrootConfigSection(install, conf, cardBg, cardBorder, busy == null) { newConf ->
                action("Save settings") { ChrootManager.saveConfig(context, install, newConf) }
            }
        }

        ChrootSection("Storage", usage?.let { "${formatKb(it.totalKb)} total" } ?: "Disk usage breakdown", Icons.Outlined.Storage, AgySettingsColors.Info, cardBg, cardBorder) {
            val u = usage
            if (u != null && u.totalKb > 0) {
                val parts = listOf(
                    "home" to "Home folders",
                    "usr" to "Programs (/usr)",
                    "var/lib/apt/lists" to "apt package lists",
                    "var/cache/apt" to "apt download cache",
                    "opt" to "/opt",
                    "tmp" to "/tmp",
                    "root" to "Root's home"
                ).mapNotNull { (k, label) -> u.partsKb[k]?.takeIf { it > 0 }?.let { label to it } }
                val other = (u.totalKb - parts.sumOf { it.second }).coerceAtLeast(0)
                (parts + ("Everything else" to other)).sortedByDescending { it.second }.forEach { (label, kb) ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Row {
                            Text(label, fontSize = 12.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
                            Text(formatKb(kb), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
                        }
                        LinearProgressIndicator(
                            progress = { (kb.toFloat() / u.totalKb).coerceIn(0f, 1f) },
                            color = AgySettingsColors.Info,
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp)
                        )
                    }
                }
            } else if (usageBusy) {
                Text("Measuring...", fontSize = 12.5.sp, color = AgySettingsColors.TextSecondary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton(onClick = { measure() }, enabled = !usageBusy, shape = RoundedCornerShape(10.dp)) {
                    Text(if (usageBusy) "Measuring..." else "Measure again")
                }
                OutlinedButton(
                    onClick = {
                        ChrootManager.runTask(context, "Cleaning apt cache") { log ->
                            ChrootManager.execAsRoot(context, install.path, ChrootScripts.CLEAN_SCRIPT, log)
                        }
                    },
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Clean apt cache") }
            }
        }

        ChrootSection("Backup & Restore", "Archive full container or clean image", Icons.Outlined.Backup, AgySettingsColors.Info, cardBg, cardBorder) {
            ChrootManager.BackupFormat.entries.forEach { f ->
                ChrootRadioRow(f.label, null, backupFormat == f) { backupFormat = f }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                Button(
                    onClick = {
                        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                        val fileName = "${install.name}-$date.${backupFormat.ext}"
                        if (backupFormat == ChrootManager.BackupFormat.GZIP) gzLauncher.launch(fileName) else xzLauncher.launch(fileName)
                    },
                    enabled = task?.running != true,
                    colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Back up") }
                OutlinedButton(onClick = { showRestore = true }, shape = RoundedCornerShape(10.dp)) { Text("Restore a backup") }
            }
            ChrootNote("Backing up works even while running (in private namespace). Restoring extracts into a new folder.")
            if (mounted && s?.holderPid == null) {
                ChrootNote("Mounts are currently in Android's namespace; stop the chroot before backing up.", AgySettingsColors.Warning)
            }
            HorizontalDivider(color = AgySettingsColors.CardBorder.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 10.dp))
            Text("Clean image to share", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
            ChrootNote("Exports ${ChrootInstaller.prebuiltAsset()} without user homes, credentials, history, or caches.")
            OutlinedButton(
                onClick = { imageLauncher.launch(null) },
                enabled = task?.running != true,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.padding(top = 6.dp)
            ) { Text("Export clean image") }
        }

        ChrootPackagesSection(install, cardBg, cardBorder)
        ChrootUserSection(install, cardBg, cardBorder)

        ChrootSection("When Agentra exits", "Choose how background services respond on app exit", Icons.Outlined.ExitToApp, AgySettingsColors.Warning, cardBg, cardBorder) {
            ChrootExitBehavior.entries.forEach { b ->
                ChrootRadioRow(b.label, b.description, exitBehavior == b) {
                    exitBehavior = b
                    ChrootManager.setExitBehavior(context, b)
                }
            }
        }

        ChrootSection("Processes", "$procs running inside chroot", Icons.Outlined.Memory, AgySettingsColors.AccentTeal, cardBg, cardBorder) {
            TextButton(onClick = { showProcesses = !showProcesses }) {
                Text(if (showProcesses) "Hide" else "Show", color = AgySettingsColors.Terracotta)
            }
            if (showProcesses) {
                s?.processes.orEmpty().forEach { p ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${p.pid}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = AgySettingsColors.TextSecondary, modifier = Modifier.width(56.dp))
                        Text(p.command, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = AgySettingsColors.TextPrimary, maxLines = 2, modifier = Modifier.weight(1f))
                        TextButton(
                            onClick = { action("Kill ${p.pid}") { ChrootManager.killProcess(context, p.pid, install) } },
                            enabled = busy == null
                        ) { Text("Kill", color = AgySettingsColors.Danger, fontSize = 11.5.sp) }
                    }
                }
            }
        }

        ChrootSection("Repair", "Re-applies network groups, user UID, sudo rule, and bridge binary", Icons.Outlined.Build, AgySettingsColors.AccentTeal, cardBg, cardBorder) {
            OutlinedButton(
                onClick = {
                    ChrootManager.runTask(context, "Repairing ${install.name}") { log ->
                        val st = ChrootManager.start(context, install, withBridge = true, onLine = log)
                        if (!st.ok) return@runTask ChrootManager.SuResult(1, emptyList(), st.message)
                        log("== Bridge status: ${if (st.bridgeUpdated) "updated" else "up to date"}")
                        ChrootManager.execAsRoot(
                            context,
                            install.path,
                            ChrootScripts.userScript(install.user, android.os.Process.myUid(), "", sudoNoPassword = true, keepSudoers = true),
                            log
                        )
                    }
                },
                shape = RoundedCornerShape(10.dp)
            ) { Text("Repair") }
        }

        ChrootSection("About this phone", null, Icons.Outlined.Info, AgySettingsColors.TextSecondary, cardBg, cardBorder) {
            val p = probe
            ChrootKeyValue("Root", p?.rootManager ?: "Checking...")
            ChrootKeyValue("Mount tools", p?.let { if (it.canPrivateNs) "unshare + nsenter (${it.busybox ?: "toybox"})" else "No private namespace (global only)" } ?: "Checking...")
            ChrootKeyValue("SELinux", p?.selinux ?: "Checking...")
            ChrootKeyValue("Kernel", p?.kernel ?: "Checking...")
            ChrootKeyValue("Source", install.source)
            ChrootKeyValue("Control script", ChrootManager.ctlFile(context).absolutePath, mono = true)
        }
    }
}

@Composable
private fun ChrootConfigSection(
    install: ChrootInstall,
    conf: ChrootConfig,
    cardBg: Color,
    cardBorder: BorderStroke,
    enabled: Boolean,
    onSave: (ChrootConfig) -> Unit
) {
    val context = LocalContext.current
    var sdcard by remember(conf) { mutableStateOf(conf.mountSdcard) }
    var sdcardRo by remember(conf) { mutableStateOf(conf.sdcardReadOnly) }
    var storage by remember(conf) { mutableStateOf(conf.mountStorage) }
    var dnsAuto by remember(conf) { mutableStateOf(conf.dnsMode == ChrootDnsMode.AUTO) }
    var dns by remember(conf) { mutableStateOf(conf.customDns.joinToString(", ").ifBlank { "1.1.1.1, 8.8.8.8" }) }
    var shm by remember(conf) { mutableStateOf(conf.shmMb.toString()) }
    var ns by remember(conf) { mutableStateOf(conf.nsMode) }
    var binds by remember(conf) { mutableStateOf(conf.binds) }
    val inApp = ChrootManager.isInAppStorage(context, install.path)
    val dnsList = dns.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }

    ChrootSection(
        "Settings",
        "Saved inside the rootfs (.agentra/chroot.conf); applied on next chroot start.",
        Icons.Outlined.Settings,
        AgySettingsColors.Terracotta,
        cardBg,
        cardBorder
    ) {
        ChrootSwitchRow("Phone storage at /sdcard", null, sdcard) { sdcard = it }
        if (sdcard) ChrootSwitchRow("Read-only /sdcard", "Programs in the chroot cannot modify files on /sdcard.", sdcardRo) { sdcardRo = it }
        if (sdcard) ChrootSwitchRow(
            "USB drives & SD cards (/storage)",
            if (sdcardRo) "Disabled when /sdcard is read-only." else "Mount removable storage under /storage.",
            storage && !sdcardRo,
            enabled = !sdcardRo
        ) { storage = it }
        ChrootNote("USB devices (adb/fastboot) are accessible by group membership for user ${install.user}.")
        ChrootSwitchRow("Automatic DNS", "Reads Android's active network DNS on every start.", dnsAuto) { dnsAuto = it }
        if (!dnsAuto) OutlinedTextField(dns, { dns = it }, label = { Text("DNS servers (comma separated)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            shm,
            { shm = it.filter(Char::isDigit).take(5) },
            label = { Text("/dev/shm size (MB)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
        )
        Spacer(Modifier.height(6.dp))
        Text("Mount namespace", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
        ChrootRadioRow(ChrootNsMode.PRIVATE.label, "Mounts stay isolated from the rest of Android.", ns == ChrootNsMode.PRIVATE) { ns = ChrootNsMode.PRIVATE }
        ChrootRadioRow(ChrootNsMode.GLOBAL.label, "Mounts visible system-wide until Stop.", ns == ChrootNsMode.GLOBAL, enabled = !inApp) { ns = ChrootNsMode.GLOBAL }
        Spacer(Modifier.height(6.dp))
        ChrootFoldersEditor(user = install.user, binds = binds) { binds = it }
        val valid = dnsAuto || (dnsList.isNotEmpty() && dnsList.all { ChrootManager.isDnsServer(it) })
        Button(
            onClick = {
                onSave(
                    conf.copy(
                        nsMode = ns,
                        mountSdcard = sdcard,
                        sdcardReadOnly = sdcardRo,
                        mountStorage = storage,
                        shmMb = shm.toIntOrNull()?.coerceIn(16, 8192) ?: conf.shmMb,
                        dnsMode = if (dnsAuto) ChrootDnsMode.AUTO else ChrootDnsMode.CUSTOM,
                        customDns = if (dnsAuto) conf.customDns else dnsList,
                        binds = binds
                    )
                )
            },
            enabled = enabled && valid,
            colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.padding(top = 8.dp)
        ) { Text("Save settings") }
        if (ns != conf.nsMode) ChrootNote("Mount namespace changes take effect after Stop and Start.", AgySettingsColors.Warning)
        if (binds != conf.binds) ChrootNote("Save settings, then Stop and Start to mount updated shared folders.", AgySettingsColors.Warning)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChrootPackagesSection(install: ChrootInstall, cardBg: Color, cardBorder: BorderStroke) {
    val context = LocalContext.current
    var bundles by remember { mutableStateOf(emptySet<ChrootPackageBundle>()) }
    var extra by remember { mutableStateOf("") }
    val names = extra.split(Regex("[\\s,]+")).filter { it.isNotBlank() }
    ChrootSection("Packages", "apt inside the chroot (as root)", Icons.Outlined.Inventory2, AgySettingsColors.QuotaGreen, cardBg, cardBorder) {
        ChrootPackageBundle.entries.forEach { b ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().toggleRowSemantics(b in bundles, { on -> bundles = if (on) bundles + b else bundles - b }, role = Role.Checkbox)
            ) {
                Checkbox(
                    b in bundles,
                    { on -> bundles = if (on) bundles + b else bundles - b },
                    colors = CheckboxDefaults.colors(checkedColor = AgySettingsColors.Terracotta),
                    modifier = Modifier.mergedIntoRow()
                )
                Column(Modifier.weight(1f)) {
                    Text(b.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
                    Text(b.description, fontSize = 11.sp, color = AgySettingsColors.TextSecondary)
                }
            }
        }
        OutlinedTextField(extra, { extra = it }, label = { Text("More packages (space separated)") }, modifier = Modifier.fillMaxWidth())
        val bad = names.filter { !ChrootScripts.isPackageName(it) }
        if (bad.isNotEmpty()) ChrootNote("Invalid package names: ${bad.joinToString(" ")}", AgySettingsColors.Danger)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            Button(
                onClick = {
                    val pkgs = bundles.flatMap { it.packages } + names
                    val node = bundles.any { it.nodeJs }
                    ChrootManager.runTask(context, "Installing packages") { log ->
                        ChrootManager.execAsRoot(context, install.path, ChrootScripts.packagesScript(pkgs, node, upgrade = false), log)
                    }
                    bundles = emptySet()
                    extra = ""
                },
                enabled = (bundles.isNotEmpty() || names.isNotEmpty()) && bad.isEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta),
                shape = RoundedCornerShape(10.dp)
            ) { Text("Install") }
            OutlinedButton(
                onClick = {
                    ChrootManager.runTask(context, "Updating Ubuntu packages") { log ->
                        ChrootManager.execAsRoot(context, install.path, ChrootScripts.packagesScript(emptyList(), nodeJs = false, upgrade = true), log)
                    }
                },
                shape = RoundedCornerShape(10.dp)
            ) { Text("Update & upgrade all") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChrootUserSection(install: ChrootInstall, cardBg: Color, cardBorder: BorderStroke) {
    val context = LocalContext.current
    var password by remember { mutableStateOf("") }
    ChrootSection(
        "User: ${install.user}",
        "Matches Agentra UID (${android.os.Process.myUid()}) so shared files have consistent permissions.",
        Icons.Outlined.Person,
        AgySettingsColors.AccentPink,
        cardBg,
        cardBorder
    ) {
        OutlinedTextField(
            password,
            { password = it.replace("\n", "") },
            label = { Text("New password") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            OutlinedButton(
                onClick = {
                    val p = password
                    password = ""
                    ChrootManager.runTask(context, "Changing password") { log ->
                        ChrootManager.execAsRoot(context, install.path, ChrootScripts.passwordScript(install.user, p), log)
                    }
                },
                enabled = password.isNotBlank(),
                shape = RoundedCornerShape(10.dp)
            ) { Text("Set password") }
            OutlinedButton(
                onClick = {
                    ChrootManager.runTask(context, "sudo without password") { log ->
                        ChrootManager.execAsRoot(context, install.path, ChrootScripts.sudoScript(install.user, true), log)
                    }
                },
                shape = RoundedCornerShape(10.dp)
            ) { Text("sudo without password") }
            OutlinedButton(
                onClick = {
                    ChrootManager.runTask(context, "sudo asks for password") { log ->
                        ChrootManager.execAsRoot(context, install.path, ChrootScripts.sudoScript(install.user, false), log)
                    }
                },
                shape = RoundedCornerShape(10.dp)
            ) { Text("sudo ask password") }
        }
        ChrootNote("Asking for a password with sudo requires setting a user password first.")
    }
}

private fun formatAge(sinceEpochSec: Long): String {
    val secs = (System.currentTimeMillis() / 1000 - sinceEpochSec).coerceAtLeast(0)
    return when {
        secs < 60 -> "${secs}s"
        secs < 3600 -> "${secs / 60}m"
        secs < 86400 -> "${secs / 3600}h ${(secs % 3600) / 60}m"
        else -> "${secs / 86400}d ${(secs % 86400) / 3600}h"
    }
}
