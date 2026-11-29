package com.jarvisai.assistant.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.adb.AdbConnectManager
import com.jarvisai.assistant.data.clipboard.SafeClipboard
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.x11.X11DesktopManager
import com.jarvisai.assistant.x11.X11DesktopManager.Browser
import com.jarvisai.assistant.x11.X11DesktopManager.Desktop
import com.jarvisai.assistant.x11.X11DesktopManager.Task
import kotlinx.coroutines.delay

private val Amber: Color get() = AgySettingsColors.Warning
private val QuotaGreen: Color get() = AgySettingsColors.QuotaGreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun X11DesktopScreen(
    onBack: () -> Unit,
    onOpenAdbConnect: () -> Unit = {}
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        X11DesktopManager.init(context)
        AdbConnectManager.init(context)
        AdbConnectManager.refresh(quiet = true)
        while (true) {
            if (X11DesktopManager.state.value.task == null) X11DesktopManager.refresh()
            delay(1500)
        }
    }
    val state by X11DesktopManager.state.collectAsState()
    val adb by AdbConnectManager.state.collectAsState()
    val busy = state.task != null
    val cardBg = AgySettingsColors.CardBg
    val cardBorder = BorderStroke(1.dp, AgySettingsColors.CardBorder)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("X11 Linux Desktop", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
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
        },
        containerColor = AgySettingsColors.BgCanvas
    ) { innerPadding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .bouncyVerticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            IntroCard(state.running, cardBg, cardBorder)

            state.message?.let { msg ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = (if (state.isError) AgySettingsColors.Danger else QuotaGreen).copy(alpha = 0.1f)
                ) {
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            msg,
                            fontSize = 12.5.sp,
                            color = if (state.isError) AgySettingsColors.Danger else QuotaGreen,
                            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }
                        )
                        IconButton(onClick = X11DesktopManager::clearMessage) {
                            Icon(Icons.Default.Close, "Dismiss", Modifier.size(18.dp), tint = AgySettingsColors.TextSecondary)
                        }
                    }
                }
            }

            if (!state.ready) {
                Hint("Checking X11 environment...")
                return@Column
            }
            if (!state.bootstrapInstalled) {
                Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Install the Linux environment first", fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary, modifier = Modifier.semantics { heading() })
                        Hint("The X11 desktop runs inside Agentra's embedded Linux environment or active Ubuntu chroot.")
                    }
                }
                return@Column
            }

            // Step 1: Termux:X11 app
            val app = state.app
            StepCard(
                1,
                "Termux:X11 app",
                when {
                    app == null -> null
                    state.appOk -> "Installed"
                    else -> "Wrong build"
                },
                cardBg,
                cardBorder,
                badgeColor = if (state.appOk) QuotaGreen else Amber
            ) {
                when {
                    app == null -> {
                        Hint("Install the shared-UID Termux:X11 build to display the Linux desktop.")
                        Button(enabled = !busy, onClick = X11DesktopManager::installApp) {
                            Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Download & install")
                        }
                    }
                    state.appOk -> {
                        Mono(
                            "Termux:X11 ${app.versionName ?: ""}".trim() + "\n" + when {
                                app.sameProcess -> "Shared-UID build (compatible with Agentra & Ubuntu chroot)"
                                app.antigemBuild -> "Fork build"
                                else -> "Official Termux:X11 build"
                            }
                        )
                        OutlinedButton(enabled = !busy, onClick = X11DesktopManager::installApp) { Text("Update") }
                    }
                    else -> {
                        Text(
                            if (app.antigemBuild) "This Termux:X11 build does not share Agentra's user ID."
                            else "Official Termux:X11 cannot run in chroot mode; uninstall it to install the compatible build.",
                            fontSize = 12.5.sp,
                            color = AgySettingsColors.Danger
                        )
                        Button(enabled = !busy, onClick = { X11DesktopManager.uninstallApp(context) }) {
                            Icon(Icons.Outlined.Delete, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Uninstall Termux:X11")
                        }
                    }
                }
                TextButton(
                    onClick = { openUrl(context, X11DesktopManager.FORK_RELEASES_PAGE) },
                    contentPadding = PaddingValues(0.dp)
                ) { Text("Open download page", fontSize = 12.5.sp) }
                TaskOutput(state, Task.APP)
            }

            // Step 2: companion package
            StepCard(
                2,
                "termux-x11 command",
                when {
                    state.chroot -> "Not needed"
                    state.companionOk -> "Installed"
                    state.companion != null -> "Wrong package"
                    else -> null
                },
                cardBg,
                cardBorder,
                badgeColor = if (state.companionOk || state.chroot) QuotaGreen else Amber
            ) {
                if (state.chroot) {
                    Hint("Not needed in Ubuntu chroot mode — Agentra starts the X11 server directly and binds the socket into the chroot.")
                    return@StepCard
                }
                Hint("Terminal companion package (${state.neededCompanion}) matching ${if (app == null) "the Termux:X11 build above" else "the installed Termux:X11 app"}.")
                if (state.companion != null && !state.companionOk) {
                    Text(
                        "${state.companion} is installed, but ${state.neededCompanion} is required.",
                        fontSize = 12.5.sp,
                        color = Amber
                    )
                }
                if (!state.companionOk) {
                    Button(enabled = !busy, onClick = X11DesktopManager::installCompanion) {
                        Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Install ${state.neededCompanion}")
                    }
                } else {
                    OutlinedButton(enabled = !busy, onClick = X11DesktopManager::installCompanion) { Text("Reinstall") }
                }
                TaskOutput(state, Task.COMPANION)
            }

            // Step 3: desktop environment
            StepCard(3, "Desktop environment", if (state.desktopOk) "Installed" else null, cardBg, cardBorder) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Desktop.entries.forEach { d ->
                        FilterChip(
                            selected = state.desktop == d,
                            enabled = !busy && !state.running,
                            onClick = { X11DesktopManager.setDesktop(d) },
                            label = {
                                Text(
                                    if (d in state.installedDesktops) "${d.label} ✓" else d.label,
                                    modifier = Modifier.clearAndSetSemantics {
                                        contentDescription = if (d in state.installedDesktops) "${d.label}, Installed" else d.label
                                    }
                                )
                            }
                        )
                    }
                }
                Hint(
                    when (state.desktop) {
                        Desktop.XFCE -> "XFCE is a full, lightweight Linux desktop with panel and window manager."
                        Desktop.LXQT -> "LXQt is an ultra-light Qt desktop environment."
                    } + if (state.chroot) " Installed via Ubuntu apt." else " Installed from Termux x11-repo."
                )
                if (!state.desktopOk) {
                    Button(enabled = !busy, onClick = X11DesktopManager::installDesktop) {
                        Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Install ${state.desktop.label}")
                    }
                }
                TaskOutput(state, Task.DESKTOP)
            }

            // Step 4: start / open / stop
            StepCard(4, "Start the desktop", if (state.running) "Running" else null, cardBg, cardBorder) {
                if (state.running) {
                    Hint(
                        if (state.chroot) "X server is running on display :0 and shared with Ubuntu chroot. Launch GUI apps with DISPLAY=:0."
                        else "X server is running on display :0. Launch GUI apps with DISPLAY=:0."
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy, onClick = { X11DesktopManager.open(context) }) {
                            Icon(Icons.Outlined.DesktopWindows, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Open desktop")
                        }
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { X11DesktopManager.stop(context) },
                            modifier = Modifier.testTag("stop_x11_desktop_btn")
                        ) { Text("Stop") }
                    }
                } else {
                    if (!state.canStart) Hint("Complete the steps above first.")
                    Button(
                        enabled = !busy && state.canStart,
                        onClick = { X11DesktopManager.start(context) },
                        modifier = Modifier.testTag("start_x11_desktop_btn")
                    ) {
                        Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Start ${state.desktop.label}")
                    }
                }
                TaskOutput(state, Task.START)
            }

            // Web browser
            val browserInstalled = state.browser in state.installedBrowsers
            Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Web browser", fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f).semantics { heading() })
                        if (browserInstalled) Pill("Installed", QuotaGreen)
                        else Pill("Optional", MaterialTheme.colorScheme.primary)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Browser.entries.forEach { b ->
                            FilterChip(
                                selected = state.browser == b,
                                enabled = !busy,
                                onClick = { X11DesktopManager.setBrowser(b) },
                                label = {
                                    Text(
                                        if (b in state.installedBrowsers) "${b.label} ✓" else b.label,
                                        modifier = Modifier.clearAndSetSemantics {
                                            contentDescription = if (b in state.installedBrowsers) "${b.label}, Installed" else b.label
                                        }
                                    )
                                }
                            )
                        }
                    }
                    Hint(
                        if (state.chroot) "Installs Chromium or Firefox from the xtradeb PPA inside Ubuntu chroot."
                        else "Installs Chromium or Firefox from Termux tur-repo."
                    )
                    if (!state.desktopOk) Hint("Install a desktop environment above first.")
                    if (!browserInstalled) {
                        Button(enabled = !busy && state.desktopOk, onClick = X11DesktopManager::installBrowser) {
                            Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Install ${state.browser.label}")
                        }
                    } else {
                        OutlinedButton(enabled = !busy && state.desktopOk, onClick = X11DesktopManager::installBrowser) {
                            Text("Reinstall ${state.browser.label}")
                        }
                    }
                    TaskOutput(state, Task.BROWSER)
                }
            }

            // Android 12+ phantom process limit
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Phantom process killer", fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f).semantics { heading() })
                            Pill("Optional", MaterialTheme.colorScheme.primary)
                        }
                        Hint("Android 12+ stops child processes past ~32 active processes; disable monitor_phantom_procs via ADB if the desktop closes unexpectedly.")
                        val device = adb.connectedDevice
                        if (device != null) {
                            Button(enabled = !busy, onClick = { X11DesktopManager.disableChildProcessLimit(device.serial) }) {
                                Text("Turn off phantom process limit")
                            }
                        } else {
                            Hint("Connect ADB Connect first to run device_config over ADB.")
                            OutlinedButton(onClick = onOpenAdbConnect) { Text("Set up ADB Connect") }
                        }
                        TaskOutput(state, Task.CHILD_LIMIT)
                    }
                }
            }

            ManualSetupCard(state.desktop, cardBg, cardBorder)
        }
    }
}

@Composable
private fun IntroCard(running: Boolean, cardBg: Color, cardBorder: BorderStroke) {
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.DesktopWindows, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text("Linux Desktop (X11)", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f).semantics { heading() })
                if (running) Pill("Running", QuotaGreen)
            }
            Hint("Run Linux desktop apps, XFCE/LXQt, Chromium, and GUI tools accelerated inside Termux:X11.")
            Text("The desktop runs locally with Agentra on display :0.", fontSize = 12.sp, color = QuotaGreen)
        }
    }
}

@Composable
private fun StepCard(
    step: Int,
    title: String,
    badge: String?,
    cardBg: Color,
    cardBorder: BorderStroke,
    badgeColor: Color = QuotaGreen,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$step. $title", fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f).semantics { heading() })
                if (badge != null) Pill(badge, badgeColor)
            }
            content()
        }
    }
}

@Composable
private fun Pill(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(50), color = color.copy(alpha = 0.14f)) {
        Text(text, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = color, modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp))
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, fontSize = 12.5.sp, lineHeight = 17.sp, color = AgySettingsColors.TextSecondary)
}

@Composable
private fun Mono(text: String) {
    Surface(shape = RoundedCornerShape(8.dp), color = AgySettingsColors.CardBgElevated) {
        Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.fillMaxWidth().padding(10.dp))
    }
}

@Composable
private fun LogBox(lines: List<String>) {
    Surface(shape = RoundedCornerShape(8.dp), color = AgySettingsColors.CardBgElevated) {
        Text(
            lines.takeLast(60).joinToString("\n"),
            fontFamily = FontFamily.Monospace,
            fontSize = 10.5.sp,
            lineHeight = 14.sp,
            color = AgySettingsColors.TextPrimary,
            modifier = Modifier.fillMaxWidth().padding(10.dp)
        )
    }
}

@Composable
private fun TaskOutput(state: X11DesktopManager.State, task: Task) {
    if (state.task == task) {
        LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape))
        Hint(state.progress ?: state.log.lastOrNull { !it.startsWith("$") } ?: "Starting...")
    }
    if (state.logTask == task && state.log.isNotEmpty()) LogBox(state.log)
}

@Composable
private fun ManualSetupCard(desktop: Desktop, cardBg: Color, cardBorder: BorderStroke) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val start = "termux-x11 :0 -xstartup \"${desktop.startCommand}\""
    val commands = listOf(
        "1. Install Termux:X11 (${X11DesktopManager.FORK_RELEASES_PAGE})" to null,
        "2. Enable x11-repo" to "pkg install x11-repo",
        "3. Install companion command" to "apt install ./antigem-termux-x11-*-all.deb",
        "4. Install dbus and ${desktop.label}" to "pkg upgrade -y && pkg install dbus ${desktop.packages}",
        "5. Start X11 and open Termux:X11" to start
    )
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Set up manually", fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary, modifier = Modifier.weight(1f).semantics { heading() })
                TextButton(
                    onClick = { open = !open },
                    modifier = Modifier.semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                ) { Text(if (open) "Hide" else "Show", fontSize = 12.5.sp) }
            }
            if (!open) {
                Hint("Prefer the terminal? View the manual shell commands here.")
                return@Column
            }
            commands.forEach { (label, command) ->
                Hint(label)
                if (command != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Mono(command) }
                        IconButton(onClick = { SafeClipboard.copy(context, "Command", command) }) {
                            Icon(Icons.Outlined.ContentCopy, "Copy", Modifier.size(18.dp), tint = AgySettingsColors.TextSecondary)
                        }
                    }
                }
            }
            Hint("Do not install termux-x11-nightly alongside the shared-UID Termux:X11 APK.")
        }
    }
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
