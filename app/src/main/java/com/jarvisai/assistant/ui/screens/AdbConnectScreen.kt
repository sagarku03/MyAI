package com.jarvisai.assistant.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhonelinkErase
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import com.jarvisai.assistant.adb.AdbConnectManager
import com.jarvisai.assistant.adb.AdbConnectManager.Pairing
import com.jarvisai.assistant.adb.DeviceAccess
import com.jarvisai.assistant.adb.RootShell
import com.jarvisai.assistant.adb.ShizukuShell
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.components.mergedIntoRow
import com.jarvisai.assistant.ui.components.toggleRowSemantics
import com.jarvisai.assistant.ui.settings.AgySettingsColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val Amber: Color get() = AgySettingsColors.Warning
private val QuotaGreen: Color get() = AgySettingsColors.QuotaGreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdbConnectScreen(
    onNavigateBack: () -> Unit = {}
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        AdbConnectManager.init(context)
        DeviceAccess.init(context)
    }
    val mode by DeviceAccess.mode.collectAsState()
    val cardBg = AgySettingsColors.CardBg
    val cardBorder = BorderStroke(1.dp, AgySettingsColors.CardBorder)

    Scaffold(
        containerColor = AgySettingsColors.BgCanvas,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("ADB, Shizuku & Root Access", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Text(
                            "Device Shell, Wireless Debugging & God-Mode Unblocker",
                            fontSize = 11.5.sp,
                            color = AgySettingsColors.TextSecondary
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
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
            ModePicker(mode, cardBg, cardBorder)
            when (mode) {
                DeviceAccess.Mode.ADB -> AdbSection(cardBg, cardBorder)
                DeviceAccess.Mode.SHIZUKU -> ShizukuSection(cardBg, cardBorder)
                DeviceAccess.Mode.ROOT -> RootSection(cardBg, cardBorder)
            }
        }
    }
}

@Composable
private fun ModePicker(mode: DeviceAccess.Mode, cardBg: Color, cardBorder: BorderStroke) {
    val modes = DeviceAccess.Mode.entries
    val su = if (AdbConnectManager.inChroot) "android-su -c" else "su -c"
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = cardBorder
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "How Agentra reaches this phone",
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Bold,
                color = AgySettingsColors.TextPrimary
            )
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = AgySettingsColors.BgCanvas,
                border = cardBorder,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    modes.forEach { m ->
                        val selected = m == mode
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
                                .clickable { DeviceAccess.setMode(m) }
                        ) {
                            Box(
                                Modifier.padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    m.label,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) Color.White else AgySettingsColors.TextSecondary
                                )
                            }
                        }
                    }
                }
            }
            Hint(
                when (mode) {
                    DeviceAccess.Mode.ADB -> "adb over Wireless debugging: pair once, then Agentra connects automatically. Runs as the shell user."
                    DeviceAccess.Mode.SHIZUKU -> "Through the Shizuku app as the shell user (or root if Shizuku started as root), with no ADB pairing needed."
                    DeviceAccess.Mode.ROOT -> "Through this phone's su (Magisk / KernelSU / APatch) with full root access."
                }
            )
            Hint("Android Automation and android_adb_shell use this mode. In terminal, use adb, rish, or $su when configured.")
        }
    }
}

@Composable
private fun AdbSection(cardBg: Color, cardBorder: BorderStroke) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by AdbConnectManager.state.collectAsState()

    var devOptionsOn by remember { mutableStateOf(AdbConnectManager.isDeveloperOptionsOn(context)) }
    var wirelessOn by remember { mutableStateOf(AdbConnectManager.isWirelessDebuggingOn(context)) }
    var notificationsOn by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }

    LaunchedEffect(Unit) {
        AdbConnectManager.refreshAndConnect()
        var tick = 0
        while (true) {
            delay(1500)
            devOptionsOn = AdbConnectManager.isDeveloperOptionsOn(context)
            wirelessOn = AdbConnectManager.isWirelessDebuggingOn(context)
            notificationsOn = NotificationManagerCompat.from(context).areNotificationsEnabled()
            val s = AdbConnectManager.state.value
            if (++tick % 4 == 0 && s.adbInstalled == true && s.busy == null && !s.installing) {
                AdbConnectManager.refresh(quiet = true)
            }
        }
    }

    val installed = state.adbInstalled == true
    val connected = state.connectedDevice

    StatusCard(state, cardBg, cardBorder)

    state.message?.let { msg ->
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = (if (state.isError) MaterialTheme.colorScheme.error else QuotaGreen).copy(alpha = 0.1f)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    msg,
                    fontSize = 12.5.sp,
                    color = if (state.isError) MaterialTheme.colorScheme.error else QuotaGreen,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = AdbConnectManager::clearMessage) {
                    Icon(Icons.Default.Close, "Dismiss", Modifier.size(18.dp))
                }
            }
        }
    }

    // Step 1: adb in the terminal
    StepCard(
        1,
        "Install adb",
        if (installed) "Installed" else if (state.adbBroken != null) "Broken" else null,
        cardBg,
        cardBorder,
        badgeColor = if (installed) QuotaGreen else MaterialTheme.colorScheme.error
    ) {
        when {
            state.adbInstalled == null -> Hint("Checking the terminal for adb...")
            installed && !state.installing -> Mono(state.adbVersion ?: "adb")
            state.adbBroken != null && !state.installing -> {
                Text("adb is installed but can't start:", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                Mono(state.adbBroken!!)
                Hint("Usually a shared library needs updating. Repairing reinstalls adb and its dependencies.")
                Button(onClick = AdbConnectManager::installAdb) {
                    Icon(Icons.Outlined.Build, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Repair adb")
                }
            }
            !state.installing && AdbConnectManager.inChroot -> {
                Hint("adb isn't installed in the Ubuntu chroot yet. This installs Ubuntu's adb and fastboot packages.")
                Button(onClick = AdbConnectManager::installAdb) {
                    Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Install adb and fastboot")
                }
            }
            !state.installing -> {
                Hint("adb isn't installed in the terminal yet. This installs the android-tools package (adb, fastboot).")
                Button(onClick = AdbConnectManager::installAdb) {
                    Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Install android-tools")
                }
            }
        }
        if (state.installing) {
            LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape))
            Hint(state.installLog.lastOrNull { !it.startsWith("$") } ?: "Starting...")
        }
        if (state.installLog.isNotEmpty()) LogBox(state.installLog)
        state.installError?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
    }

    // Step 2: Wireless debugging
    val wirelessReady = devOptionsOn && wirelessOn
    StepCard(2, "Turn on Wireless debugging", if (wirelessReady) "On" else null, cardBg, cardBorder) {
        if (!AdbConnectManager.isWirelessDebuggingSupported()) {
            Hint("Wireless debugging needs Android 11 or newer.")
            return@StepCard
        }
        CheckRow("Developer options", devOptionsOn)
        CheckRow("Wireless debugging", wirelessOn)
        Hint(
            when {
                !devOptionsOn -> "Open About phone and tap Build number 7 times to enable Developer options."
                !wirelessOn -> "In Developer options, turn on Wireless debugging."
                else -> "Ready. Wireless debugging picks a new connect port each time it turns on."
            }
        )
        if (!wirelessReady) {
            OutlinedButton(onClick = { AdbConnectManager.openWirelessDebuggingSettings(context) }) {
                Text(if (devOptionsOn) "Open Wireless debugging" else "Open About phone")
            }
        }
    }

    // Step 3: Pairing
    StepCard(
        3,
        "Pair this device",
        if (state.pairedOnce) "Paired" else "Once",
        cardBg,
        cardBorder,
        badgeColor = if (state.pairedOnce) QuotaGreen else Amber
    ) {
        PairingSteps()
        if (!notificationsOn) {
            Surface(shape = RoundedCornerShape(10.dp), color = Amber.copy(alpha = 0.12f)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Notifications are off for Agentra. Enable them to enter the pairing code from the notification shade.",
                        fontSize = 12.sp
                    )
                    TextButton(
                        onClick = {
                            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            } else {
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            }
                            runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        },
                        contentPadding = PaddingValues(0.dp)
                    ) { Text("Allow notifications") }
                }
            }
        }
        PairingStatus(state.pairing, state.host)
        val pairingActive = state.pairing !is Pairing.Idle && state.pairing !is Pairing.Paired
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (pairingActive) {
                OutlinedButton(onClick = { AdbConnectManager.stopPairing(context) }) { Text("Stop") }
                Button(onClick = { AdbConnectManager.openWirelessDebuggingSettings(context) }) { Text("Open Wireless debugging") }
            } else {
                Button(
                    enabled = installed && wirelessReady,
                    onClick = {
                        AdbConnectManager.startPairing(context)
                        AdbConnectManager.openWirelessDebuggingSettings(context)
                    }
                ) { Text(if (state.pairedOnce) "Pair again" else "Start pairing") }
            }
        }
        if (!installed || !wirelessReady) Hint("Finish the steps above first.")
        ManualPairing(enabled = installed && state.pairing !is Pairing.InProgress)
    }

    // Step 4: Connect
    StepCard(4, "Connect", if (connected != null) "Connected" else null, cardBg, cardBorder) {
        var host by remember(state.host) { mutableStateOf(state.host) }
        var port by remember { mutableStateOf("") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = host,
                onValueChange = { host = it.trim() },
                label = { Text("IP") },
                singleLine = true,
                modifier = Modifier.weight(1.4f)
            )
            OutlinedTextField(
                value = port,
                onValueChange = { port = it.filter(Char::isDigit).take(5) },
                label = { Text("Port") },
                placeholder = { Text("Auto") },
                singleLine = true,
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
        }
        Hint("Leave Port empty to find this phone's Wireless debugging port automatically.")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                enabled = installed && state.busy == null,
                onClick = { AdbConnectManager.setHost(host); AdbConnectManager.connect(port.toIntOrNull()) }
            ) { Text("Connect") }
            if (state.busy != null) {
                OutlinedButton(onClick = AdbConnectManager::cancelConnect) { Text("Cancel") }
            } else if (connected != null) {
                OutlinedButton(onClick = AdbConnectManager::disconnectAll) { Text("Disconnect") }
            }
            if (state.busy != null) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(state.busy!!, fontSize = 12.sp, color = AgySettingsColors.TextSecondary, modifier = Modifier.weight(1f))
            }
        }
        HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.toggleRowSemantics(state.autoReconnect, AdbConnectManager::setAutoReconnect)
        ) {
            Column(Modifier.weight(1f)) {
                Text("Reconnect automatically", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                Hint("Reconnect when Wireless debugging turns on again")
            }
            Spacer(Modifier.width(8.dp))
            Switch(checked = state.autoReconnect, onCheckedChange = AdbConnectManager::setAutoReconnect, modifier = Modifier.mergedIntoRow())
        }
        if (AdbConnectManager.isWirelessDebuggingSupported()) {
            HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.toggleRowSemantics(
                    state.autoWireless && state.secureSettings,
                    { AdbConnectManager.setAutoWireless(it) },
                    enabled = !state.grantingSecureSettings
                )
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Turn Wireless debugging on by itself", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                    Hint("Re-enable on Wi-Fi after reboot or drops (uses WRITE_SECURE_SETTINGS)")
                }
                Spacer(Modifier.width(8.dp))
                if (state.grantingSecureSettings) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Switch(
                    checked = state.autoWireless && state.secureSettings,
                    onCheckedChange = { AdbConnectManager.setAutoWireless(it) },
                    modifier = Modifier.mergedIntoRow()
                )
            }
            if (state.autoWireless && !state.secureSettings) {
                Text("The permission is gone — toggle on again while ADB, Shizuku, or Root is ready.", fontSize = 12.sp, color = Amber)
            }
            if (state.autoWireless && state.secureSettings) WirelessIdleOffChoice(state.wirelessIdleOffMin)
        }
        if (state.devices.isNotEmpty()) {
            HorizontalDivider(color = AgySettingsColors.TextPrimary.copy(alpha = 0.08f))
            Text("Devices", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextSecondary)
            state.devices.forEach { device ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(device.serial, fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
                    Pill(device.state, if (device.state == "device") QuotaGreen else Amber)
                    IconButton(onClick = { AdbConnectManager.disconnect(device.serial) }) {
                        Icon(Icons.Outlined.LinkOff, "Disconnect", Modifier.size(18.dp))
                    }
                }
            }
        }
    }

    // Step 5: God-mode Accessibility & Termux Unblocker
    StepCard(5, "God-Mode Accessibility & Termux Unblocker", null, cardBg, cardBorder, badgeColor = Amber) {
        Hint("Bypasses Android 13–16 Restricted Settings, enables Agentra Accessibility Service, grants WRITE_SECURE_SETTINGS & Termux RUN_COMMAND.")
        Button(
            enabled = connected != null,
            onClick = {
                scope.launch {
                    val res = AdbConnectManager.unblockAndEnableAccessibility(context)
                    Toast.makeText(context, res.getOrElse { it.message.orEmpty() }, Toast.LENGTH_LONG).show()
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.LockOpen, null, Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text("1-Tap Unblock Accessibility, Restricted & Termux")
        }
    }

    if (connected != null) {
        TerminalCard("adb devices\nadb shell\nadb install app.apk", "Use adb directly from any Agentra terminal session.", cardBg, cardBorder)
    }
}

@Composable
private fun ShizukuSection(cardBg: Color, cardBorder: BorderStroke) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by ShizukuShell.status.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            ShizukuShell.refresh()
            delay(1500)
        }
    }
    val (icon, tint, title, subtitle) = when {
        !status.installed -> Quad(Icons.Outlined.Download, Amber, "Shizuku not installed", "Install Shizuku below to get started")
        !status.running -> Quad(Icons.Outlined.PowerSettingsNew, Amber, "Shizuku not running", "Start it in the Shizuku app")
        status.tooOld -> Quad(Icons.Outlined.ErrorOutline, MaterialTheme.colorScheme.error, "Shizuku too old", "Update Shizuku to v11 or newer")
        !status.granted -> Quad(Icons.Outlined.Lock, Amber, "Permission needed", "Allow Agentra below")
        else -> Quad(Icons.Outlined.PhonelinkSetup, QuotaGreen, "Ready", "Commands run as ${status.userLabel} (Shizuku v${status.version})")
    }
    HeaderCard(icon, tint, title, subtitle, cardBg, cardBorder) { ShizukuShell.refresh() }

    StepCard(1, "Install Shizuku", if (status.installed) "Installed" else null, cardBg, cardBorder) {
        Hint("Shizuku is a free Android helper that lets approved apps run shell commands via Binder without ADB pairing loops.")
        if (!status.installed) {
            Button(onClick = { ShizukuShell.openShizuku(context) }) {
                Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Get Shizuku")
            }
        }
    }
    StepCard(2, "Start Shizuku", if (status.running) "Running" else null, cardBg, cardBorder) {
        Hint("Open the Shizuku app and start the service (via Wireless debugging or root).")
        if (status.installed && !status.running) {
            OutlinedButton(onClick = { ShizukuShell.openShizuku(context) }) { Text("Open Shizuku") }
        }
    }
    StepCard(3, "Allow Agentra", if (status.granted) "Allowed" else null, cardBg, cardBorder) {
        Hint("Shizuku asks once whether Agentra may run shell commands through it.")
        if (status.denied) Text("Denied — tap Allow again or grant in Shizuku.", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
        if (!status.granted) {
            Button(enabled = status.running && !status.tooOld, onClick = { ShizukuShell.requestPermission() }) {
                Text("Allow Agentra")
            }
        }
    }
    if (status.ready) {
        TestCard(DeviceAccess.Mode.SHIZUKU, cardBg, cardBorder)
        Button(
            onClick = {
                scope.launch {
                    val res = AdbConnectManager.unblockAndEnableAccessibility(context)
                    Toast.makeText(context, res.getOrElse { it.message.orEmpty() }, Toast.LENGTH_LONG).show()
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.LockOpen, null, Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text("Unblock Accessibility & Termux via Shizuku")
        }
    }
    TerminalCard(
        "rish -c 'pm list packages'\nrish dumpsys battery\nrish            # interactive",
        "rish runs commands on the phone as ${if (status.uid == 0) "root" else "the shell user"} through Agentra (must be running).",
        cardBg,
        cardBorder
    )
}

@Composable
private fun RootSection(cardBg: Color, cardBorder: BorderStroke) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by RootShell.state.collectAsState()
    val (icon, tint, title, subtitle) = when (state.check) {
        RootShell.Check.GRANTED -> Quad(Icons.Outlined.PhonelinkSetup, QuotaGreen, "Root granted", "Commands run as root through su")
        RootShell.Check.CHECKING -> Quad(Icons.Outlined.Sync, MaterialTheme.colorScheme.primary, "Checking", "Answer your root manager's prompt")
        RootShell.Check.DENIED -> Quad(Icons.Outlined.Block, MaterialTheme.colorScheme.error, "Root denied", "Allow Agentra in your root manager")
        RootShell.Check.NO_SU -> Quad(Icons.Outlined.ErrorOutline, MaterialTheme.colorScheme.error, "No su found", "This phone isn't rooted or hides su")
        RootShell.Check.UNKNOWN -> Quad(Icons.Outlined.Lock, AgySettingsColors.TextSecondary, "Not checked", "Tap Check root below")
    }
    HeaderCard(icon, tint, title, subtitle, cardBg, cardBorder, refreshing = state.check == RootShell.Check.CHECKING) {
        scope.launch { RootShell.check() }
    }

    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.error.copy(alpha = 0.08f)) {
        Row(Modifier.padding(14.dp)) {
            Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                "Root gives agents full superuser control over the Android OS and files.",
                fontSize = 12.sp,
                color = AgySettingsColors.TextPrimary.copy(alpha = 0.85f)
            )
        }
    }

    StepCard(1, "Allow Agentra (Root)", if (state.check == RootShell.Check.GRANTED) "Granted" else null, cardBg, cardBorder) {
        Hint("Tap Check root — your root manager (Magisk / KernelSU / APatch) will prompt you to allow Agentra.")
        state.message?.let { Text(it, fontSize = 12.sp, color = if (state.check == RootShell.Check.GRANTED) QuotaGreen else MaterialTheme.colorScheme.error) }
        Button(enabled = state.check != RootShell.Check.CHECKING, onClick = { scope.launch { RootShell.check() } }) {
            Text(if (state.check == RootShell.Check.GRANTED) "Check again" else "Check root")
        }
    }
    if (state.check == RootShell.Check.GRANTED) {
        TestCard(DeviceAccess.Mode.ROOT, cardBg, cardBorder)
        Button(
            onClick = {
                scope.launch {
                    val res = AdbConnectManager.unblockAndEnableAccessibility(context)
                    Toast.makeText(context, res.getOrElse { it.message.orEmpty() }, Toast.LENGTH_LONG).show()
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.LockOpen, null, Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text("Unblock Accessibility & Termux via Root")
        }
    }
    if (AdbConnectManager.inChroot) {
        TerminalCard(
            "android-su -c 'pm list packages'\nandroid-su            # interactive",
            "In the Ubuntu chroot, android-su runs commands directly on the Android host as root.",
            cardBg,
            cardBorder
        )
    } else {
        TerminalCard("su -c 'pm list packages'\nsu", "The terminal can use the device's own su.", cardBg, cardBorder)
    }
}

@Composable
private fun TestCard(mode: DeviceAccess.Mode, cardBg: Color, cardBorder: BorderStroke) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Test", fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                OutlinedButton(
                    enabled = !running,
                    onClick = {
                        running = true
                        scope.launch {
                            val r = DeviceAccess.shell("id", 20, mode)
                            result = r.output.trim().ifBlank { "exit code ${r.exitCode}" }
                            running = false
                        }
                    }
                ) { Text(if (running) "Running..." else "Run id") }
            }
            result?.let { Mono(it) }
        }
    }
}

@Composable
private fun TerminalCard(commands: String, hint: String, cardBg: Color, cardBorder: BorderStroke) {
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Use it in the terminal", fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Mono(commands)
            Hint(hint)
        }
    }
}

@Composable
private fun HeaderCard(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    cardBg: Color,
    cardBorder: BorderStroke,
    refreshing: Boolean = false,
    onRefresh: () -> Unit
) {
    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(tint.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(subtitle, fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
            }
            if (refreshing) CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
            else IconButton(onClick = onRefresh) { Icon(Icons.Outlined.Refresh, "Refresh") }
        }
    }
}

@Composable
private fun StatusCard(state: AdbConnectManager.State, cardBg: Color, cardBorder: BorderStroke) {
    val connected = state.connectedDevice
    val (icon, tint, title, subtitle) = when {
        state.adbBroken != null -> Quad(Icons.Outlined.ErrorOutline, MaterialTheme.colorScheme.error, "adb can't start", "Tap Repair adb below")
        state.adbInstalled == false -> Quad(Icons.Outlined.Download, Amber, "adb not installed", "Install it below to get started")
        connected != null -> Quad(Icons.Outlined.PhonelinkSetup, QuotaGreen, "Connected", connected.serial)
        state.busy != null -> Quad(Icons.Outlined.Sync, MaterialTheme.colorScheme.primary, "Connecting", state.busy)
        else -> Quad(
            Icons.Outlined.PhonelinkErase,
            AgySettingsColors.TextSecondary,
            "Not connected",
            if (state.pairedOnce) "Turn on Wireless debugging to connect" else "Pair once, then connect"
        )
    }
    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(tint.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(
                    subtitle,
                    fontSize = 12.sp,
                    fontFamily = if (connected != null) FontFamily.Monospace else null,
                    color = AgySettingsColors.TextSecondary
                )
            }
            if (state.refreshing) CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
            else IconButton(onClick = { AdbConnectManager.refreshAndConnect(quiet = false) }) {
                Icon(Icons.Outlined.Refresh, "Refresh and connect")
            }
        }
    }
}

private data class Quad(val icon: ImageVector, val tint: Color, val title: String, val subtitle: String)

@Composable
private fun StepCard(
    number: Int,
    title: String,
    badge: String?,
    cardBg: Color,
    cardBorder: BorderStroke,
    badgeColor: Color = QuotaGreen,
    content: @Composable ColumnScope.() -> Unit
) {
    val done = badge != null && badgeColor == QuotaGreen
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = cardBg), border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(if (done) QuotaGreen else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    if (done) Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
                    else Text("$number", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(12.dp))
                Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                badge?.let { Pill(it, badgeColor) }
            }
            content()
        }
    }
}

@Composable
private fun PairingSteps() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(
            "Tap Start pairing — a notification appears and Wireless debugging opens.",
            "Tap Pair device with pairing code.",
            "Pull down the notification shade and enter the 6-digit code in Agentra's notification."
        ).forEachIndexed { i, text -> Hint("${i + 1}. $text") }
        Text(
            "Stay in Settings while you enter the code so Android keeps the pairing dialog open.",
            fontSize = 12.sp,
            color = Amber,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun PairingStatus(pairing: Pairing, host: String) {
    val (text, color) = when (pairing) {
        Pairing.Idle -> return
        Pairing.Searching -> "Waiting for the pairing dialog..." to MaterialTheme.colorScheme.primary
        is Pairing.Ready -> "Pairing dialog found on port ${pairing.port}" to MaterialTheme.colorScheme.primary
        is Pairing.InProgress -> "Pairing with $host:${pairing.port}..." to MaterialTheme.colorScheme.primary
        Pairing.Paired -> "Paired! You won't need to do this step again." to QuotaGreen
        is Pairing.Failed -> pairing.message to MaterialTheme.colorScheme.error
    }
    Surface(shape = RoundedCornerShape(10.dp), color = color.copy(alpha = 0.1f)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (pairing is Pairing.Searching || pairing is Pairing.InProgress) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = color)
                Spacer(Modifier.width(10.dp))
            }
            Text(text, fontSize = 12.5.sp, color = color)
        }
    }
}

@Composable
private fun ManualPairing(enabled: Boolean) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var port by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    TextButton(onClick = { open = !open }, contentPadding = PaddingValues(0.dp)) {
        Text(if (open) "Hide manual pairing" else "Pair manually instead", fontSize = 12.5.sp)
    }
    if (!open) return
    Hint("Use this on a split screen or if you already know the pairing port and 6-digit code.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = port,
            onValueChange = { port = it.filter(Char::isDigit).take(5) },
            label = { Text("Port") },
            singleLine = true,
            modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.filter(Char::isDigit).take(6) },
            label = { Text("Code") },
            singleLine = true,
            modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
    }
    Button(
        enabled = enabled && port.isNotEmpty() && code.length == 6,
        onClick = { AdbConnectManager.pairManually(context, port.toInt(), code) }
    ) { Text("Pair") }
}

@Composable
private fun CheckRow(label: String, on: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (on) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
            null,
            tint = if (on) QuotaGreen else AgySettingsColors.TextSecondary.copy(alpha = 0.5f),
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(if (on) "On" else "Off", fontSize = 12.sp, color = if (on) QuotaGreen else AgySettingsColors.TextSecondary)
    }
}

@Composable
private fun Pill(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(6.dp), color = color.copy(alpha = 0.12f)) {
        Text(text, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = color, modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp))
    }
}

@Composable
private fun Hint(text: String) =
    Text(text, fontSize = 12.sp, color = AgySettingsColors.TextSecondary)

@Composable
private fun Mono(text: String) = Surface(shape = RoundedCornerShape(8.dp), color = AgySettingsColors.CardBgElevated) {
    Text(text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = AgySettingsColors.TextPrimary, modifier = Modifier.fillMaxWidth().padding(10.dp))
}

@Composable
private fun LogBox(lines: List<String>) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WirelessIdleOffChoice(minutes: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Turn Wireless debugging off when unused", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
        Hint("Idle timeout when Agentra switched Wireless debugging on automatically:")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AdbConnectManager.WIRELESS_IDLE_OFF_CHOICES.forEach { m ->
                FilterChip(
                    selected = m == minutes,
                    onClick = { AdbConnectManager.setWirelessIdleOff(m) },
                    label = { Text(if (m == 0) "Off" else "$m min", fontSize = 12.5.sp) }
                )
            }
        }
    }
}
