package com.jarvisai.assistant.ui.files

import android.content.Intent
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.BuildConfig
import com.jarvisai.assistant.data.files.AgentraDocumentsProvider
import com.jarvisai.assistant.terminal.chroot.ChrootManager
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.settings.AgySettingsColors

@Composable
internal fun FilePickerSettingsCard() {
    val context = LocalContext.current
    var showHidden by remember { mutableStateOf(AgentraDocumentsProvider.isHiddenShown(context)) }
    var showChroot by remember { mutableStateOf(AgentraDocumentsProvider.isChrootShown(context)) }
    val chrootAvailable = remember { BuildConfig.HAS_CHROOT && runCatching { ChrootManager.activeInstall(context) != null }.getOrDefault(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .bouncyVerticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = AgySettingsColors.CardBg,
            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Expose Agentra Home in Android Files Picker",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = AgySettingsColors.TextPrimary
                )
                Text(
                    "Other Android apps (text editors, Git clients, file managers) can browse, open, and save files directly inside Agentra's Linux home folder via Android's document picker.",
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = AgySettingsColors.TextSecondary
                )
                Text(
                    "Provider authority: ${AgentraDocumentsProvider.authority(context)}",
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = AgySettingsColors.Info
                )
                OutlinedButton(
                    onClick = {
                        val rootUri = DocumentsContract.buildRootUri(
                            AgentraDocumentsProvider.authority(context),
                            AgentraDocumentsProvider.ROOT_HOME
                        )
                        val browse = Intent(Intent.ACTION_VIEW, rootUri)
                        runCatching { context.startActivity(browse) }.onFailure {
                            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                            runCatching { context.startActivity(picker) }.onFailure {
                                Toast.makeText(context, "Open your system Files app and pick Agentra Home in the sidebar.", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    border = BorderStroke(1.dp, AgySettingsColors.CardBorder)
                ) {
                    Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open in Files", color = AgySettingsColors.TextPrimary)
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = AgySettingsColors.CardBg,
            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Show hidden folders & dotfiles", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
                        Text("Include entries starting with '.' (such as .ssh, .config, .antigem).", fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
                    }
                    Switch(
                        checked = showHidden,
                        onCheckedChange = {
                            showHidden = it
                            AgentraDocumentsProvider.setHiddenShown(context, it)
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = AgySettingsColors.GeminiBlue)
                    )
                }
                if (chrootAvailable) {
                    HorizontalDivider(color = AgySettingsColors.CardBorder)
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Show Ubuntu chroot home", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = AgySettingsColors.TextPrimary)
                            Text("Expose /home/<user> from the active rooted Ubuntu chroot.", fontSize = 12.sp, color = AgySettingsColors.TextSecondary)
                        }
                        Switch(
                            checked = showChroot,
                            onCheckedChange = {
                                showChroot = it
                                AgentraDocumentsProvider.setChrootShown(context, it)
                            },
                            colors = SwitchDefaults.colors(checkedTrackColor = AgySettingsColors.GeminiBlue)
                        )
                    }
                }
            }
        }
    }
}
