package com.jarvisai.assistant.ui.settings

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.terminal.LocalServerManager
import com.jarvisai.assistant.terminal.TermuxActivity
import com.jarvisai.assistant.terminal.chroot.ChrootManager
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.settings.chroot.ChrootManageScreen
import com.jarvisai.assistant.ui.settings.chroot.ChrootRuntimeCard
import com.jarvisai.assistant.ui.settings.chroot.TermuxRuntimeCard
import kotlinx.coroutines.launch

@Composable
fun ChrootScreen(
    onOpenInstaller: () -> Unit = {},
    onOpenTerminal: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val installs by ChrootManager.installs.collectAsState()
    val probe by ChrootManager.probe.collectAsState()
    var managePath by remember { mutableStateOf<String?>(null) }

    val cardBg = AgySettingsColors.CardBg
    val cardBorder = BorderStroke(1.dp, AgySettingsColors.CardBorder)

    LaunchedEffect(Unit) {
        ChrootManager.init(context)
        if (probe == null) ChrootManager.probe(context)
        ChrootManager.scan(context)
    }

    val targetManage = managePath
    if (targetManage != null && installs.any { it.path == targetManage }) {
        BackHandler { managePath = null }
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { managePath = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Chroot list", tint = AgySettingsColors.TextPrimary)
                }
                Text(
                    "Manage Ubuntu Chroot",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = AgySettingsColors.TextPrimary
                )
            }
            ChrootManageScreen(
                path = targetManage,
                cardBg = cardBg,
                cardBorder = cardBorder,
                onOpenTerminal = {
                    if (onOpenTerminal != null) {
                        onOpenTerminal()
                    } else {
                        runCatching {
                            context.startActivity(Intent(context, TermuxActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                },
                onDeleted = { managePath = null }
            )
        }
        return
    }

    val inChroot = AuthPreferences(context).isChrootModeSync()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .bouncyVerticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = cardBg),
            border = cardBorder
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.AdminPanelSettings,
                        contentDescription = null,
                        tint = if (probe?.rootOk == true) AgySettingsColors.QuotaGreen else AgySettingsColors.Warning,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                probe == null -> "Checking Root Access..."
                                probe?.rootOk == true -> "Root Available (${probe?.rootManager ?: "su"})"
                                else -> "Root Access Unavailable"
                            },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = AgySettingsColors.TextPrimary
                        )
                        Text(
                            text = "Active runtime: ${if (inChroot) "Ubuntu Chroot" else "Agentra Termux/PRoot"} · Base: ${ChrootManager.BASE_DIR}",
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = AgySettingsColors.TextSecondary
                        )
                    }
                    IconButton(
                        onClick = {
                            scope.launch {
                                ChrootManager.probe(context)
                                ChrootManager.scan(context)
                            }
                        },
                        modifier = Modifier.testTag("chroot_rescan_btn")
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Rescan chroot containers", tint = AgySettingsColors.TextSecondary)
                    }
                }
                Text(
                    text = "Optional rooted Ubuntu container engine alongside Agentra's embedded Termux/PRoot runtime. Supports private mount namespaces, shared folders, live backups, and in-chroot IDE bridge execution.",
                    fontSize = 12.sp,
                    color = AgySettingsColors.TextSecondary
                )
                probe?.takeIf { !it.rootOk && !it.error.isNullOrBlank() }?.let {
                    Text(it.error!!, fontSize = 11.5.sp, color = AgySettingsColors.Warning)
                }
                if (probe?.rootOk == true && installs.isNotEmpty() && !inChroot) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val target = ChrootManager.activeInstall(context) ?: installs.firstOrNull() ?: return@launch
                                ChrootManager.activate(context, target)
                                LocalServerManager.restartServerAndWait(context)
                            }
                        },
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Switch active runtime to Ubuntu Chroot")
                    }
                }
            }
        }

        ChrootRuntimeCard(
            cardBg = cardBg,
            cardBorder = cardBorder,
            onManage = { path -> managePath = path },
            onInstalled = { inst ->
                scope.launch { LocalServerManager.restartServerAndWait(context) }
                managePath = inst.path
            }
        )

        TermuxRuntimeCard(
            cardBg = cardBg,
            cardBorder = cardBorder,
            onInstall = onOpenInstaller,
            onUseTermux = {
                scope.launch {
                    LocalServerManager.stopServerCompletely()
                    ChrootManager.useTermux(context)
                    LocalServerManager.startServer(context, forceRestart = true)
                }
            }
        )
    }
}
