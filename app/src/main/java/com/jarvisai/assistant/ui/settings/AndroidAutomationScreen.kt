package com.jarvisai.assistant.ui.settings

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeveloperMode
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.adb.AdbConnectManager
import com.jarvisai.assistant.adb.AdbPairingService
import com.jarvisai.assistant.adb.DeviceAccess
import com.jarvisai.assistant.adb.RootShell
import com.jarvisai.assistant.adb.ShizukuShell
import com.jarvisai.assistant.security.JarvisDeviceAdminReceiver
import com.jarvisai.assistant.service.JarvisAccessibilityService
import com.jarvisai.assistant.ui.components.bouncyOverscroll
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AndroidAutomationScreen(
    onBack: () -> Unit,
    onOpenAdbConnect: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val adbDeviceState by AdbConnectManager.deviceState.collectAsState()
    val accessMode by DeviceAccess.mode.collectAsState()
    val shizukuStatus by ShizukuShell.status.collectAsState()
    val rootState by RootShell.state.collectAsState()
    val adbConnected = adbDeviceState.isConnected
    val accessReady = when (accessMode) {
        DeviceAccess.Mode.ADB -> adbConnected
        DeviceAccess.Mode.SHIZUKU -> shizukuStatus.ready
        DeviceAccess.Mode.ROOT -> rootState.check == RootShell.Check.GRANTED
    }
    val adbStatus = DeviceAccess.describe() + " • " + adbDeviceState.statusMessage
    var enablingViaShell by remember { mutableStateOf(false) }
    var shellError by remember { mutableStateOf<String?>(null) }

    var isAccessibilityActive by remember {
        mutableStateOf(
            JarvisAccessibilityService.isAccessibilityEnabled(context)
        )
    }
    var isDeviceAdminActive by remember {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        val comp = ComponentName(context, JarvisDeviceAdminReceiver::class.java)
        mutableStateOf(dpm?.isAdminActive(comp) == true)
    }

    LaunchedEffect(Unit) {
        AdbConnectManager.init(context)
        DeviceAccess.init(context)
        AdbConnectManager.checkAdbInstalled()
        ShizukuShell.refresh()
        isAccessibilityActive = JarvisAccessibilityService.isAccessibilityEnabled(context)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Android UI Automation, ADB & Device Guard",
                            style = MaterialTheme.typography.titleMedium.copy(
                                color = Color(0xFFF8FAFC),
                                fontWeight = FontWeight.Bold
                            )
                        )
                        Text(
                            text = "Accessibility Tree, Wireless ADB & Anti-Uninstall Shield",
                            style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFF38BDF8))
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("android_automation_back")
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
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
                .bouncyOverscroll(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF111827),
                    border = BorderStroke(
                        1.dp,
                        if (isAccessibilityActive) Color(0xFF10B981).copy(alpha = 0.5f) else Color(0xFF1E293B)
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AccessibilityNew,
                                contentDescription = null,
                                tint = Color(0xFF38BDF8),
                                modifier = Modifier.size(22.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Agentra Live Screen Agent",
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        color = Color(0xFFF8FAFC),
                                        fontWeight = FontWeight.Bold
                                    )
                                )
                                Text(
                                    text = if (isAccessibilityActive) "Connected • Multi-Touch Gesture & Node Tree Ready" else "Inactive • Enable in Android Accessibility Settings",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = if (isAccessibilityActive) Color(0xFF10B981) else Color(0xFFF59E0B)
                                    )
                                )
                            }
                        }

                        Button(
                            onClick = {
                                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                runCatching { context.startActivity(intent) }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("open_accessibility_settings_btn"),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6366F1)),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Configure Accessibility Service", fontWeight = FontWeight.SemiBold)
                        }
                        if (!isAccessibilityActive && accessReady) {
                            OutlinedButton(
                                enabled = !enablingViaShell,
                                onClick = {
                                    enablingViaShell = true
                                    shellError = null
                                    scope.launch {
                                        val res = AdbConnectManager.unblockAndEnableAccessibility(context)
                                        res.onFailure { shellError = it.message ?: "Auto-enable failed" }
                                        isAccessibilityActive = JarvisAccessibilityService.isAccessibilityEnabled(context)
                                        enablingViaShell = false
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(if (enablingViaShell) "Enabling via ${accessMode.label}..." else "Enable via ${accessMode.label}")
                            }
                            shellError?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFFF87171)))
                            }
                        }
                    }
                }
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF111827),
                    border = BorderStroke(
                        1.dp,
                        if (adbConnected) Color(0xFF10B981).copy(alpha = 0.5f) else Color(0xFF1E293B)
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.WifiTethering,
                                contentDescription = null,
                                tint = Color(0xFF10B981),
                                modifier = Modifier.size(22.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Loopback Wireless ADB Bridge",
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        color = Color(0xFFF8FAFC),
                                        fontWeight = FontWeight.Bold
                                    )
                                )
                                Text(
                                    text = adbStatus,
                                    style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFF94A3B8))
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { AdbPairingService.start(context) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("start_adb_pairing_service_btn"),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6366F1)),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Start mDNS Pairing", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Button(
                                onClick = { AdbConnectManager.checkAdbInstalled() },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("adb_auto_connect_btn"),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.Default.DeveloperMode, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Refresh ADB", fontSize = 12.sp)
                            }
                        }
                        if (onOpenAdbConnect != null) {
                            OutlinedButton(
                                onClick = onOpenAdbConnect,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Configure ADB / Shizuku / Root (${accessMode.label})", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF111827),
                    border = BorderStroke(
                        1.dp,
                        if (isDeviceAdminActive) Color(0xFF10B981).copy(alpha = 0.5f) else Color(0xFF1E293B)
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Security,
                                contentDescription = null,
                                tint = Color(0xFFF59E0B),
                                modifier = Modifier.size(22.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Anti-Uninstall & Rootfs Device Admin Shield",
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        color = Color(0xFFF8FAFC),
                                        fontWeight = FontWeight.Bold
                                    )
                                )
                                Text(
                                    text = if (isDeviceAdminActive) "Protected • Accidental app uninstallation is blocked" else "Unprotected • Activate Device Administrator to guard Termux rootfs",
                                    style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFF94A3B8))
                                )
                            }
                            if (isDeviceAdminActive) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = "Active",
                                    tint = Color(0xFF10B981)
                                )
                            }
                        }

                        Button(
                            onClick = {
                                val comp = ComponentName(context, JarvisDeviceAdminReceiver::class.java)
                                val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                                    putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, comp)
                                    putExtra(
                                        DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                                        "Protects your Termux Linux environment and coding workspaces from accidental uninstallation."
                                    )
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                runCatching { context.startActivity(intent) }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("activate_device_admin_btn"),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Manage Device Administrator Shield", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
