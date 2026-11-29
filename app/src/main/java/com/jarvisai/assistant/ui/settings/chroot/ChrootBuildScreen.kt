package com.jarvisai.assistant.ui.settings.chroot

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.ui.settings.AgySettingsColors
import com.jarvisai.assistant.ui.updater.AppUpdateManager
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

private sealed class ChrootBuildStep {
    object Idle : ChrootBuildStep()
    object Looking : ChrootBuildStep()
    data class Downloading(val progress: Float, val done: Long, val total: Long) : ChrootBuildStep()
    data class Downloaded(val file: File, val opened: Boolean) : ChrootBuildStep()
    data class Failed(val message: String) : ChrootBuildStep()
}

private const val RELEASES_PAGE = "https://github.com/sagarku03/MyAI/releases/latest"

@Composable
fun ChrootBuildScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember { AppUpdateManager() }
    var step by remember { mutableStateOf<ChrootBuildStep>(ChrootBuildStep.Idle) }
    val busy = step is ChrootBuildStep.Looking || step is ChrootBuildStep.Downloading

    fun install(file: File) {
        step = ChrootBuildStep.Downloaded(file, opened = manager.installApkWithStatus(context, file))
    }

    fun start() {
        if (busy) return
        scope.launch {
            step = ChrootBuildStep.Looking
            val url = manager.findChrootBuild().getOrElse {
                step = ChrootBuildStep.Failed(it.message ?: "Could not reach GitHub releases.")
                return@launch
            }
            step = ChrootBuildStep.Downloading(0f, 0L, 0L)
            val file = manager.downloadApkFile(context, url) { progress, done, total ->
                step = ChrootBuildStep.Downloading(progress, done, total)
            }.getOrElse {
                step = ChrootBuildStep.Failed("Download failed: ${it.message ?: "Network error"}")
                return@launch
            }
            install(file)
        }
    }

    BackHandler { if (!busy) onClose() }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (!busy) onClose() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = AgySettingsColors.TextPrimary)
            }
            Column(Modifier.weight(1f)) {
                Text("Ubuntu chroot (root)", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AgySettingsColors.TextPrimary)
                Text("Needs the chroot-enabled build of Agentra", fontSize = 11.5.sp, color = AgySettingsColors.TextSecondary)
            }
        }
        HorizontalDivider(color = AgySettingsColors.CardBorder.copy(alpha = 0.5f))

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = chrootColumnSpacing
        ) {
            ChrootSection("Chroot build", "This build does not include the Linux chroot bridge.", Icons.Outlined.Storage, AgySettingsColors.QuotaGreen) {
                Text(
                    "On a rooted phone, agents can run inside a real Ubuntu chroot container with full glibc and sudo support.",
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    color = AgySettingsColors.TextPrimary
                )
                Spacer(Modifier.height(8.dp))
                ChrootNote("Install the chroot build over this APK to enable Ubuntu chroot support while keeping your data.")
                ChrootNote("Setting up a chroot container afterwards requires root access (Magisk, KernelSU, or APatch).")
            }

            when (val s = step) {
                ChrootBuildStep.Idle -> Unit
                ChrootBuildStep.Looking -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = AgySettingsColors.Terracotta)
                    Spacer(Modifier.width(10.dp))
                    Text("Looking for the chroot build on GitHub...", fontSize = 12.5.sp, color = AgySettingsColors.TextPrimary)
                }
                is ChrootBuildStep.Downloading -> Column {
                    Text(
                        if (s.total > 0) "Downloading (${mb(s.done)} / ${mb(s.total)})" else "Downloading (${mb(s.done)})",
                        fontSize = 12.5.sp,
                        color = AgySettingsColors.TextPrimary
                    )
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { s.progress },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = AgySettingsColors.Terracotta
                    )
                }
                is ChrootBuildStep.Downloaded -> ChrootNote(
                    if (s.opened) "Downloaded. Confirm the update in Android's installer."
                    else "Allow Agentra to install unknown apps, then tap Install.",
                    if (s.opened) AgySettingsColors.QuotaGreen else AgySettingsColors.Warning
                )
                is ChrootBuildStep.Failed -> ChrootNote(s.message, AgySettingsColors.Danger)
            }
        }

        HorizontalDivider(color = AgySettingsColors.CardBorder.copy(alpha = 0.5f))
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val s = step
            Button(
                onClick = { if (s is ChrootBuildStep.Downloaded) install(s.file) else start() },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta)
            ) {
                Text(
                    when (s) {
                        is ChrootBuildStep.Downloaded -> "Install"
                        is ChrootBuildStep.Failed -> "Try again"
                        else -> "Download and install chroot build"
                    },
                    fontWeight = FontWeight.SemiBold
                )
            }
            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_PAGE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp)
            ) { Text("Open releases page") }
        }
    }
}

private fun mb(bytes: Long): String = String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
