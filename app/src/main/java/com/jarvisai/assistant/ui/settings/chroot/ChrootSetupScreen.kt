package com.jarvisai.assistant.ui.settings.chroot

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.BuildConfig
import com.jarvisai.assistant.terminal.chroot.ChrootBind
import com.jarvisai.assistant.terminal.chroot.ChrootConfig
import com.jarvisai.assistant.terminal.chroot.ChrootDnsMode
import com.jarvisai.assistant.terminal.chroot.ChrootFound
import com.jarvisai.assistant.terminal.chroot.ChrootInstall
import com.jarvisai.assistant.terminal.chroot.ChrootInstallRequest
import com.jarvisai.assistant.terminal.chroot.ChrootInstallStep
import com.jarvisai.assistant.terminal.chroot.ChrootInstaller
import com.jarvisai.assistant.terminal.chroot.ChrootManager
import com.jarvisai.assistant.terminal.chroot.ChrootNsMode
import com.jarvisai.assistant.terminal.chroot.ChrootPackageBundle
import com.jarvisai.assistant.terminal.chroot.ChrootScripts
import com.jarvisai.assistant.terminal.chroot.ChrootSource
import com.jarvisai.assistant.terminal.chroot.UbuntuRelease
import com.jarvisai.assistant.ui.components.mergedIntoRow
import com.jarvisai.assistant.ui.components.toggleRowSemantics
import com.jarvisai.assistant.ui.settings.AgySettingsColors
import kotlinx.coroutines.launch

@Composable
fun ChrootSetupDialog(onDismiss: () -> Unit, restore: Boolean = false, onDone: (ChrootInstall) -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = AgySettingsColors.BgCanvas) {
            Box(Modifier.systemBarsPadding().imePadding()) {
                if (BuildConfig.HAS_CHROOT) ChrootSetupScreen(onClose = onDismiss, restore = restore, onDone = onDone)
                else ChrootBuildScreen(onClose = onDismiss)
            }
        }
    }
}

private enum class SourceChoice { PREBUILT, OFFICIAL_2404, OFFICIAL_2604, OFFICIAL_2204, URL, FILE }
private enum class LocationChoice { DEFAULT, APP, CUSTOM }

@Composable
fun ChrootSetupScreen(
    onClose: () -> Unit,
    restore: Boolean = false,
    onDone: (ChrootInstall) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by ChrootInstaller.state.collectAsState()
    val logs by ChrootInstaller.logs.collectAsState()
    val probe by ChrootManager.probe.collectAsState()
    val found by ChrootManager.found.collectAsState()
    val installs by ChrootManager.installs.collectAsState()

    var checking by remember { mutableStateOf(false) }
    var prebuiltAvailable by remember { mutableStateOf<Boolean?>(null) }

    var source by remember { mutableStateOf(if (restore) SourceChoice.FILE else SourceChoice.OFFICIAL_2404) }
    var url by remember { mutableStateOf("") }
    var sha by remember { mutableStateOf("") }
    var fileUri by remember { mutableStateOf<Uri?>(null) }
    var fileName by remember { mutableStateOf("") }

    var location by remember { mutableStateOf(LocationChoice.DEFAULT) }
    var name by remember { mutableStateOf(if (restore) "ubuntu-restored" else "ubuntu-24.04") }
    var nameEdited by remember { mutableStateOf(restore) }
    var customPath by remember { mutableStateOf("${ChrootManager.BASE_DIR}/ubuntu") }

    var user by remember { mutableStateOf("ubuntu") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var sudoNoPassword by remember { mutableStateOf(true) }

    var mountSdcard by remember { mutableStateOf(true) }
    var sdcardRo by remember { mutableStateOf(false) }
    var mountStorage by remember { mutableStateOf(true) }
    var dnsAuto by remember { mutableStateOf(true) }
    var dnsCustom by remember { mutableStateOf("1.1.1.1, 8.8.8.8") }
    var nsMode by remember { mutableStateOf(ChrootNsMode.PRIVATE) }
    var sharedFolders by remember { mutableStateOf(emptyList<ChrootBind>()) }

    var bundles by remember { mutableStateOf(setOf(ChrootPackageBundle.PYTHON, ChrootPackageBundle.NODE)) }
    var extraPackages by remember { mutableStateOf("") }

    var adoptTarget by remember { mutableStateOf<ChrootFound?>(null) }
    var adoptBusy by remember { mutableStateOf(false) }
    var adoptError by remember { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            fileUri = uri
            fileName = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment.orEmpty()
            source = SourceChoice.FILE
        }
    }

    fun runCheck() {
        if (checking) return
        checking = true
        scope.launch {
            val p = ChrootManager.probe(context)
            if (p.rootOk) {
                ChrootManager.scan(context)
                if (!p.canPrivateNs) nsMode = ChrootNsMode.GLOBAL
            }
            checking = false
        }
    }

    LaunchedEffect(Unit) { if (restore && fileUri == null) filePicker.launch(arrayOf("*/*")) }
    LaunchedEffect(Unit) {
        if (!state.running && state.result == null && state.error == null) ChrootInstaller.reset()
        runCheck()
        prebuiltAvailable = ChrootInstaller.prebuiltAvailable()
    }

    LaunchedEffect(source) {
        if (!nameEdited) {
            name = when (source) {
                SourceChoice.OFFICIAL_2604 -> "ubuntu-26.04"
                SourceChoice.OFFICIAL_2204 -> "ubuntu-22.04"
                SourceChoice.PREBUILT, SourceChoice.OFFICIAL_2404 -> "ubuntu-24.04"
                else -> "linux"
            }
        }
    }

    val path = when (location) {
        LocationChoice.DEFAULT -> "${ChrootManager.BASE_DIR}/$name"
        LocationChoice.APP -> ChrootManager.appStorageDir(context, name)
        LocationChoice.CUSTOM -> customPath.trim().trimEnd('/')
    }
    val inAppStorage = ChrootManager.isInAppStorage(context, path)

    val activity = remember(context) {
        var c: Context? = context
        while (c is ContextWrapper && c !is Activity) c = c.baseContext
        c as? Activity
    }
    DisposableEffect(state.running) {
        val w = activity?.window
        if (state.running) w?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    val installing = state.running || state.result != null || state.error != null
    BackHandler { onClose() }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = AgySettingsColors.TextPrimary)
            }
            Column(Modifier.weight(1f)) {
                Text(if (restore) "Restore Ubuntu backup" else "Ubuntu chroot (root)", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary)
                Text("Real Ubuntu Linux container on rooted Android", fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
            }
        }
        HorizontalDivider(color = AgySettingsColors.CardBorder.copy(alpha = 0.5f))

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = chrootColumnSpacing
        ) {
            if (installing) {
                InstallProgress(state.step, state.progress, state.detail, state.done, state.error, state.result != null, logs)
            } else {
                ChrootSection("This phone", "Root access, mount namespace tools, and free space", Icons.Outlined.Search) {
                    when {
                        checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = AgySettingsColors.Terracotta)
                            Spacer(Modifier.width(10.dp))
                            Text("Checking (accept the root manager prompt)...", fontSize = 12.5.sp, color = AgySettingsColors.TextPrimary)
                        }
                        probe == null -> Text("Not checked yet.", fontSize = 12.5.sp, color = AgySettingsColors.TextSecondary)
                        probe?.rootOk != true -> Text(probe?.error ?: "No root access.", fontSize = 12.5.sp, color = AgySettingsColors.Danger)
                        else -> {
                            val p = probe!!
                            ChrootKeyValue("Root", p.rootManager ?: "granted", AgySettingsColors.QuotaGreen)
                            ChrootKeyValue("CPU", "${p.machine ?: "?"} · kernel ${p.kernel ?: "?"}")
                            ChrootKeyValue("SELinux", p.selinux ?: "?")
                            ChrootKeyValue(
                                "Mount tools",
                                if (p.canPrivateNs) "unshare + nsenter (${p.busybox ?: "toybox"})" else "Global namespace only",
                                if (p.canPrivateNs) AgySettingsColors.QuotaGreen else AgySettingsColors.Warning
                            )
                            val free = runCatching { StatFs("/data").availableBytes }.getOrDefault(-1L)
                            if (free >= 0) {
                                ChrootKeyValue("Free on /data", formatBytes(free), if (free < (2L shl 30)) AgySettingsColors.Warning else AgySettingsColors.TextPrimary)
                            }
                        }
                    }
                    if (!checking) {
                        TextButton(onClick = { runCheck() }) {
                            Text(if (probe == null) "Check" else "Check again", color = AgySettingsColors.Terracotta)
                        }
                    }
                }

                val foundList = found.orEmpty()
                if (foundList.isNotEmpty()) {
                    ChrootSection("Found on this phone", "Adopt or activate an existing rootfs container", Icons.Outlined.Storage) {
                        foundList.forEach { f ->
                            val known = installs.firstOrNull { it.path == f.path }
                            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(f.os.ifBlank { "Linux" }, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f))
                                    if (f.running) ChrootTag("running", AgySettingsColors.QuotaGreen)
                                    else if (f.mounted) ChrootTag("mounted", AgySettingsColors.Warning)
                                    if (!f.hasManifest) { Spacer(Modifier.width(4.dp)); ChrootTag("unadopted", AgySettingsColors.Warning) }
                                }
                                Text("${f.path} · ${f.arch}", fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = AgySettingsColors.TextSecondary)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                                    if (f.hasManifest) {
                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    val inst = known ?: f.toInstall()
                                                    ChrootManager.addOrUpdate(context, inst)
                                                    ChrootManager.activate(context, inst)
                                                    onDone(inst)
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta),
                                            shape = RoundedCornerShape(10.dp)
                                        ) { Text("Use this", fontSize = 12.5.sp) }
                                    } else {
                                        Button(
                                            onClick = { adoptTarget = f; adoptError = null },
                                            colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta),
                                            shape = RoundedCornerShape(10.dp)
                                        ) { Text("Adopt", fontSize = 12.5.sp) }
                                    }
                                }
                                if (adoptTarget?.path == f.path) {
                                    AdoptPanel(f, adoptBusy, adoptError) { u ->
                                        adoptBusy = true
                                        adoptError = null
                                        scope.launch {
                                            val r = ChrootManager.adopt(context, f, u)
                                            adoptBusy = false
                                            r.onSuccess { inst ->
                                                ChrootManager.activate(context, inst)
                                                adoptTarget = null
                                                onDone(inst)
                                            }.onFailure { adoptError = it.message }
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(color = AgySettingsColors.CardBorder.copy(alpha = 0.4f))
                        }
                    }
                }

                ChrootSection("Source", "Choose Ubuntu release, custom archive URL, or local backup file", Icons.Outlined.Cloud) {
                    ChrootRadioRow(
                        "Prebuilt Ubuntu image",
                        "Ubuntu 24.04 preconfigured with tools",
                        selected = source == SourceChoice.PREBUILT,
                        enabled = prebuiltAvailable == true,
                        tag = when (prebuiltAvailable) {
                            true -> "recommended"
                            false -> "not published"
                            null -> "checking..."
                        },
                        tagColor = if (prebuiltAvailable == true) AgySettingsColors.QuotaGreen else AgySettingsColors.TextSecondary
                    ) { source = SourceChoice.PREBUILT }
                    ChrootRadioRow(UbuntuRelease.NOBLE.label, "Official Ubuntu Base from cdimage.ubuntu.com", source == SourceChoice.OFFICIAL_2404, tag = "LTS") {
                        source = SourceChoice.OFFICIAL_2404
                    }
                    ChrootRadioRow(UbuntuRelease.RESOLUTE.label, "Newest Ubuntu Base image", source == SourceChoice.OFFICIAL_2604) {
                        source = SourceChoice.OFFICIAL_2604
                    }
                    ChrootRadioRow(UbuntuRelease.JAMMY.label, "Older LTS Ubuntu Base image", source == SourceChoice.OFFICIAL_2204) {
                        source = SourceChoice.OFFICIAL_2204
                    }
                    ChrootRadioRow("Another URL", "Direct link to .tar.gz or .tar.xz rootfs", source == SourceChoice.URL) { source = SourceChoice.URL }
                    if (source == SourceChoice.URL) {
                        OutlinedTextField(url, { url = it }, label = { Text("Rootfs URL") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(sha, { sha = it }, label = { Text("SHA-256 (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
                    }
                    ChrootRadioRow("A file on this phone", "Local .tar.gz/.tar.xz backup archive", source == SourceChoice.FILE) {
                        if (fileUri == null) filePicker.launch(arrayOf("*/*")) else source = SourceChoice.FILE
                    }
                    if (source == SourceChoice.FILE) {
                        OutlinedButton(onClick = { filePicker.launch(arrayOf("*/*")) }, shape = RoundedCornerShape(10.dp)) {
                            Icon(Icons.Outlined.FolderOpen, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (fileUri == null) "Choose archive file" else fileName.ifBlank { "Chosen" }, fontSize = 12.5.sp)
                        }
                    }
                }

                ChrootSection("Location", "Rootfs requires an ext4/f2fs directory under /data", Icons.Outlined.Storage) {
                    ChrootRadioRow("${ChrootManager.BASE_DIR}/<name>", "Persists across app updates/uninstall", location == LocationChoice.DEFAULT, tag = "recommended") {
                        location = LocationChoice.DEFAULT
                    }
                    ChrootRadioRow("Agentra app storage", "Removed if app is uninstalled", location == LocationChoice.APP) {
                        location = LocationChoice.APP
                        nsMode = ChrootNsMode.PRIVATE
                    }
                    ChrootRadioRow("Custom folder on /data", null, location == LocationChoice.CUSTOM) { location = LocationChoice.CUSTOM }
                    if (location == LocationChoice.CUSTOM) {
                        OutlinedTextField(customPath, { customPath = it }, label = { Text("Folder") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
                    } else {
                        OutlinedTextField(name, { name = it.trim(); nameEdited = true }, label = { Text("Container name") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
                    }
                    ChrootNote("Installs into $path")
                    val pathError = ChrootManager.validateRootPath(path)
                        ?: if (location != LocationChoice.CUSTOM && !ChrootManager.isInstallName(name)) "Name may use letters, digits, '.', '_' or '-'." else null
                    if (pathError != null) ChrootNote(pathError, AgySettingsColors.Danger)
                    if (installs.any { it.path == path }) ChrootNote("An install already exists at this path.", AgySettingsColors.Danger)
                }

                ChrootSection("User", "Default unprivileged user inside the chroot (shares Agentra UID)", Icons.Outlined.Person) {
                    if (source == SourceChoice.FILE) ChrootNote("Restoring a backup preserves its existing user.", AgySettingsColors.Info)
                    OutlinedTextField(
                        user,
                        { user = it.trim().lowercase() },
                        label = { Text("User name") },
                        singleLine = true,
                        isError = !ChrootManager.isUserName(user),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        password,
                        { password = it.replace("\n", "") },
                        label = { Text("Password (optional)") },
                        singleLine = true,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, null)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    )
                    ChrootSwitchRow("sudo without a password", "Agents can install apt packages without prompts.", sudoNoPassword) { sudoNoPassword = it }
                    if (!sudoNoPassword && password.isBlank()) ChrootNote("Set a password when sudo requires authentication.", AgySettingsColors.Danger)
                }

                ChrootSection("Options", "All options can be changed later", Icons.Outlined.Settings) {
                    ChrootSwitchRow("Phone storage at /sdcard", "Access internal storage inside Ubuntu.", mountSdcard) { mountSdcard = it }
                    if (mountSdcard) ChrootSwitchRow("Read-only", "Prevent Ubuntu from modifying /sdcard.", sdcardRo) { sdcardRo = it }
                    if (mountSdcard) {
                        ChrootSwitchRow(
                            "USB drives & SD cards (/storage)",
                            if (sdcardRo) "Disabled when /sdcard is read-only." else "Mount removable storage.",
                            mountStorage && !sdcardRo,
                            enabled = !sdcardRo
                        ) { mountStorage = it }
                    }
                    ChrootNote("USB devices (adb/fastboot) are accessible when android tools are used.")
                    ChrootSwitchRow("Automatic DNS", "Uses phone DNS servers on each start.", dnsAuto) { dnsAuto = it }
                    if (!dnsAuto) {
                        OutlinedTextField(dnsCustom, { dnsCustom = it }, label = { Text("DNS servers (comma separated)") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("Mount namespace", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
                    ChrootRadioRow(
                        ChrootNsMode.PRIVATE.label,
                        "Mounts remain isolated to Agentra.",
                        nsMode == ChrootNsMode.PRIVATE,
                        enabled = probe?.canPrivateNs != false
                    ) { nsMode = ChrootNsMode.PRIVATE }
                    ChrootRadioRow(
                        ChrootNsMode.GLOBAL.label,
                        "Mounts visible to the whole phone.",
                        nsMode == ChrootNsMode.GLOBAL,
                        enabled = !inAppStorage
                    ) { nsMode = ChrootNsMode.GLOBAL }
                    Spacer(Modifier.height(10.dp))
                    ChrootFoldersEditor(user = user, binds = sharedFolders) { sharedFolders = it }
                }

                ChrootSection("Packages", "Installed with apt right after extraction", Icons.Outlined.Inventory2) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp).toggleRowSemantics(true, null, role = Role.Checkbox, enabled = false)) {
                        Checkbox(true, null, enabled = false, modifier = Modifier.mergedIntoRow())
                        Column(Modifier.weight(1f)) {
                            Text("${ChrootPackageBundle.ESSENTIALS.title} (always)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
                            Text(ChrootPackageBundle.ESSENTIALS.description, fontSize = 11.sp, color = AgySettingsColors.TextSecondary)
                        }
                    }
                    ChrootPackageBundle.entries.filter { it != ChrootPackageBundle.ESSENTIALS }.forEach { b ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                                .toggleRowSemantics(b in bundles, { on -> bundles = if (on) bundles + b else bundles - b }, role = Role.Checkbox)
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
                    OutlinedTextField(extraPackages, { extraPackages = it }, label = { Text("More packages (space separated)") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
                    val bad = extraPackages.split(Regex("[\\s,]+")).filter { it.isNotBlank() && !ChrootScripts.isPackageName(it) }
                    if (bad.isNotEmpty()) ChrootNote("Invalid package names: ${bad.joinToString(" ")}", AgySettingsColors.Danger)
                }
            }
        }

        HorizontalDivider(color = AgySettingsColors.CardBorder.copy(alpha = 0.5f))
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                state.result != null -> Button(
                    onClick = { val r = state.result!!; ChrootInstaller.reset(); onDone(r) },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta)
                ) { Text("Done", fontWeight = FontWeight.SemiBold) }
                state.running -> {
                    val canCancel = state.step == null || state.step!!.ordinal <= ChrootInstallStep.VERIFY.ordinal
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onClose, modifier = Modifier.weight(1f).height(48.dp), shape = RoundedCornerShape(14.dp)) {
                            Text("Continue in background")
                        }
                        if (canCancel) {
                            OutlinedButton(onClick = { ChrootInstaller.cancel() }, modifier = Modifier.height(48.dp), shape = RoundedCornerShape(14.dp)) {
                                Text("Cancel", color = AgySettingsColors.Danger)
                            }
                        }
                    }
                }
                state.error != null -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { ChrootInstaller.retry(context) },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta)
                    ) { Text("Retry") }
                    OutlinedButton(onClick = { ChrootInstaller.reset() }, modifier = Modifier.weight(1f).height(48.dp), shape = RoundedCornerShape(14.dp)) {
                        Text("Change options")
                    }
                }
                else -> {
                    val extra = extraPackages.split(Regex("[\\s,]+")).filter { it.isNotBlank() }
                    val src: ChrootSource? = when (source) {
                        SourceChoice.PREBUILT -> ChrootSource.Prebuilt
                        SourceChoice.OFFICIAL_2404 -> ChrootSource.Official(UbuntuRelease.NOBLE)
                        SourceChoice.OFFICIAL_2604 -> ChrootSource.Official(UbuntuRelease.RESOLUTE)
                        SourceChoice.OFFICIAL_2204 -> ChrootSource.Official(UbuntuRelease.JAMMY)
                        SourceChoice.URL -> url.trim().takeIf { it.startsWith("https://") || it.startsWith("http://") }
                            ?.let { ChrootSource.Url(it, sha.trim().ifBlank { null }) }
                        SourceChoice.FILE -> fileUri?.let { ChrootSource.LocalFile(it, fileName) }
                    }
                    val dnsList = dnsCustom.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
                    val problem = when {
                        probe?.rootOk != true -> "Root access is needed (check above)."
                        src == null -> if (source == SourceChoice.FILE) "Choose an archive file." else "Enter an http(s) URL."
                        src is ChrootSource.Url && !src.url.startsWith("https://", ignoreCase = true) &&
                            src.sha256?.trim()?.matches(Regex("^[0-9a-fA-F]{64}$")) != true -> "Plain http:// link requires a SHA-256 hash."
                        ChrootManager.validateRootPath(path) != null -> ChrootManager.validateRootPath(path)
                        location != LocationChoice.CUSTOM && !ChrootManager.isInstallName(name) -> "Check the container name."
                        installs.any { it.path == path } -> "That folder is already registered."
                        !ChrootManager.isUserName(user) -> "Check the user name."
                        !sudoNoPassword && password.isBlank() -> "Set a password or keep passwordless sudo enabled."
                        !dnsAuto && (dnsList.isEmpty() || dnsList.any { !ChrootManager.isDnsServer(it) }) -> "Check DNS server addresses."
                        extra.any { !ChrootScripts.isPackageName(it) } -> "Check custom apt package names."
                        else -> null
                    }
                    if (problem != null) Text(problem, fontSize = 12.sp, color = AgySettingsColors.Warning)
                    Button(
                        onClick = {
                            val binds = sharedFolders.map { b ->
                                val m = Regex("^/home/[^/]+(/.*)$").find(b.target)
                                if (m != null && !b.target.startsWith("/home/$user/")) b.copy(target = "/home/$user${m.groupValues[1]}") else b
                            }
                            ChrootInstaller.start(
                                context,
                                ChrootInstallRequest(
                                    source = src!!,
                                    path = path,
                                    name = if (location == LocationChoice.CUSTOM) path.substringAfterLast('/') else name,
                                    user = user,
                                    password = password,
                                    sudoNoPassword = sudoNoPassword,
                                    config = ChrootConfig(
                                        nsMode = nsMode,
                                        mountSdcard = mountSdcard,
                                        sdcardReadOnly = sdcardRo,
                                        mountStorage = mountStorage,
                                        dnsMode = if (dnsAuto) ChrootDnsMode.AUTO else ChrootDnsMode.CUSTOM,
                                        customDns = if (dnsAuto) emptyList() else dnsList,
                                        binds = binds
                                    ),
                                    bundles = bundles,
                                    extraPackages = extra,
                                    activate = !restore
                                )
                            )
                        },
                        enabled = problem == null,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta)
                    ) { Text("Install Ubuntu chroot", fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
                }
            }
        }
    }
}

@Composable
private fun AdoptPanel(found: ChrootFound, busy: Boolean, error: String?, onAdopt: (String) -> Unit) {
    var user by remember { mutableStateOf(found.legacyUser ?: "ubuntu") }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = AgySettingsColors.CardBgElevated,
        border = BorderStroke(1.dp, AgySettingsColors.CardBorder.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                "Agentra writes its manifest, aligns user UID for shared file access, and registers the rootfs.",
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                color = AgySettingsColors.TextSecondary
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                user,
                { user = it.trim().lowercase() },
                label = { Text("User") },
                singleLine = true,
                isError = !ChrootManager.isUserName(user),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            )
            if (error != null) ChrootNote(error, AgySettingsColors.Danger)
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onAdopt(user) },
                enabled = !busy && ChrootManager.isUserName(user),
                colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta),
                shape = RoundedCornerShape(10.dp)
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = AgySettingsColors.TextPrimary)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (busy) "Adopting..." else "Adopt & use", fontSize = 12.5.sp)
            }
        }
    }
}

@Composable
private fun InstallProgress(
    step: ChrootInstallStep?,
    progress: Float?,
    detail: String,
    done: Set<ChrootInstallStep>,
    error: String?,
    finished: Boolean,
    logs: List<String>
) {
    ChrootSection(
        when {
            finished -> "Ubuntu chroot is ready"
            error != null -> "Installation stopped"
            else -> "Installing..."
        },
        if (finished) "The IDE bridge and terminal can now run inside Ubuntu." else null,
        if (finished) Icons.Filled.CheckCircle else if (error != null) Icons.Filled.Error else Icons.Outlined.Inventory2,
        tint = if (finished) AgySettingsColors.QuotaGreen else if (error != null) AgySettingsColors.Danger else AgySettingsColors.Terracotta
    ) {
        ChrootInstallStep.entries.forEach { s ->
            val isCurrent = s == step && !finished && error == null
            val isDone = s in done
            val failed = error != null && s == step
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 5.dp)) {
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    when {
                        isDone -> Icon(Icons.Filled.CheckCircle, null, tint = AgySettingsColors.QuotaGreen, modifier = Modifier.size(18.dp))
                        failed -> Icon(Icons.Filled.Error, null, tint = AgySettingsColors.Danger, modifier = Modifier.size(18.dp))
                        isCurrent -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = AgySettingsColors.Terracotta)
                        else -> Text("·", color = AgySettingsColors.TextSecondary)
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    s.label,
                    fontSize = 13.sp,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isDone || isCurrent) AgySettingsColors.TextPrimary else AgySettingsColors.TextSecondary
                )
            }
            if (isCurrent) {
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        color = AgySettingsColors.Terracotta,
                        modifier = Modifier.fillMaxWidth().padding(start = 30.dp, top = 2.dp, bottom = 2.dp)
                    )
                }
                if (detail.isNotBlank()) {
                    Text(detail, fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary, maxLines = 2, modifier = Modifier.padding(start = 30.dp))
                }
            }
        }
        if (error != null) {
            Spacer(Modifier.height(8.dp))
            Text(error, fontSize = 12.5.sp, lineHeight = 17.sp, color = AgySettingsColors.Danger)
        }
    }
    ChrootSection("Install log", null) { ChrootLog(logs, maxHeight = 320) }
}
