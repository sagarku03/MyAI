package com.jarvisai.assistant.ui.settings

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.BuildConfig
import com.jarvisai.assistant.data.updater.BackgroundUpdateCheck
import com.jarvisai.assistant.data.updater.BetaUpdates
import com.jarvisai.assistant.i18n.L
import com.jarvisai.assistant.theme.AppColors
import com.jarvisai.assistant.theme.ClaudeTerracotta
import com.jarvisai.assistant.theme.QuotaGreen
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.components.mergedIntoRow
import com.jarvisai.assistant.ui.components.toggleRowSemantics
import com.jarvisai.assistant.ui.updater.AppUpdateManager
import kotlinx.coroutines.launch

/**
 * Settings > Updates: beta channel opt-in and WorkManager background update check schedule.
 */
@Composable
internal fun UpdateSettingsScreen(
    cardBg: Color = AgySettingsColors.CardBg,
    cardBorder: BorderStroke = BorderStroke(1.dp, AgySettingsColors.CardBorder),
    onCheckNow: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var betaUpdates by remember { mutableStateOf(BetaUpdates.isEnabled(context)) }
    var betaTurnedOff by remember { mutableStateOf(BetaUpdates.turnedOffByStable(context)) }
    var showBetaConfirm by remember { mutableStateOf(false) }

    val saved = remember { BackgroundUpdateCheck.get(context) }
    var backgroundOn by remember { mutableStateOf(saved.enabled) }
    var everyText by remember { mutableStateOf(saved.every.toString()) }
    var unit by remember { mutableStateOf(saved.unit) }
    var every by remember { mutableStateOf(saved.every) }
    var checking by remember { mutableStateOf(false) }
    val everyValid = everyText.toIntOrNull()?.takeIf { it in 1..BackgroundUpdateCheck.MAX_EVERY } != null

    fun saveInterval() = BackgroundUpdateCheck.set(context, BackgroundUpdateCheck.Interval(backgroundOn, every, unit))

    if (showBetaConfirm) {
        AlertDialog(
            onDismissRequest = { showBetaConfirm = false },
            title = { Text(L.settings.updateSettings.getBetaUpdates) },
            text = { Text(L.settings.updateSettings.betasAreEarlyVersionsForTesting2) },
            confirmButton = {
                Button(
                    onClick = {
                        BetaUpdates.setEnabled(context, true)
                        betaUpdates = true
                        betaTurnedOff = false
                        showBetaConfirm = false
                        onCheckNow?.invoke()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ClaudeTerracotta)
                ) {
                    Text(L.settings.updateSettings.turnOn, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBetaConfirm = false }) {
                    Text(L.common.cancel)
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .bouncyVerticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        UpdatesCard(cardBg, cardBorder) {
            CardTitle(Icons.Outlined.NewReleases, L.settings.updateSettings.betaUpdates)
            SwitchRow(
                title = L.settings.updateSettings.getBetaUpdates2,
                subtitle = L.settings.updateSettings.earlyVersionsWithNewFeaturesBefore,
                checked = betaUpdates,
                enabled = !BuildConfig.IS_BETA,
                onCheckedChange = { on ->
                    if (on) {
                        showBetaConfirm = true
                    } else {
                        BetaUpdates.setEnabled(context, false)
                        betaUpdates = false
                        betaTurnedOff = false
                    }
                }
            )
            Text(
                text = when {
                    BuildConfig.IS_BETA -> L.settings.updateSettings.youreOnABetaVVersionname(BuildConfig.VERSION_NAME)
                    betaUpdates -> L.settings.updateSettings.youGetEachNewBetaUntil
                    betaTurnedOff -> L.settings.updateSettings.betaUpdatesTurnedOffByThemselves(BuildConfig.VERSION_NAME)
                    else -> L.settings.updateSettings.youGetTheStableReleasesOnly
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 16.sp
            )
            OutlinedButton(
                onClick = {
                    if (onCheckNow != null) {
                        onCheckNow()
                    } else if (!checking) {
                        checking = true
                        scope.launch {
                            val res = AppUpdateManager().checkForUpdates()
                            checking = false
                            val info = res.getOrNull()
                            val msg = when {
                                info != null && info.isNewer -> "Update available: ${info.newVersion}"
                                res.isSuccess -> "Already on latest (${BuildConfig.VERSION_NAME})"
                                else -> "Update check failed: ${res.exceptionOrNull()?.message ?: "error"}"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                if (checking) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Text("  Check for Updates Now", fontSize = 13.sp)
            }
        }

        UpdatesCard(cardBg, cardBorder) {
            CardTitle(Icons.Outlined.Schedule, L.settings.updateSettings.backgroundChecks)
            SwitchRow(
                title = L.settings.updateSettings.checkInTheBackground,
                subtitle = L.settings.updateSettings.notifiesYouWhenANewVersion,
                checked = backgroundOn,
                onCheckedChange = { on ->
                    backgroundOn = on
                    saveInterval()
                }
            )
            if (backgroundOn) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(L.settings.updateSettings.every, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                    OutlinedTextField(
                        value = everyText,
                        onValueChange = { text ->
                            everyText = text.filter(Char::isDigit).take(3)
                            everyText.toIntOrNull()?.takeIf { it in 1..BackgroundUpdateCheck.MAX_EVERY }?.let {
                                every = it
                                saveInterval()
                            }
                        },
                        singleLine = true,
                        isError = !everyValid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(76.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BackgroundUpdateCheck.IntervalUnit.entries.forEach { u ->
                        FilterChip(
                            selected = unit == u,
                            onClick = {
                                unit = u
                                saveInterval()
                            },
                            label = { Text(u.label) }
                        )
                    }
                }
                if (!everyValid) {
                    Text(
                        text = L.settings.updateSettings.enterANumberFrom1To(BackgroundUpdateCheck.MAX_EVERY),
                        fontSize = 12.sp,
                        color = AppColors.danger
                    )
                }
            }
            Text(
                text = if (backgroundOn) {
                    "Agentra checks GitHub Releases every ${describe(every, unit)} in the background."
                } else {
                    "Background checks off — Agentra still checks on launch."
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 16.sp
            )
        }
    }
}

private fun describe(every: Int, unit: BackgroundUpdateCheck.IntervalUnit): String {
    val name = unit.label.lowercase()
    return if (every == 1) name.removeSuffix("s") else "$every $name"
}

@Composable
private fun UpdatesCard(cardBg: Color, cardBorder: BorderStroke, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = cardBorder
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            content()
        }
    }
}

@Composable
private fun CardTitle(icon: ImageVector, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(imageVector = icon, contentDescription = null, tint = ClaudeTerracotta, modifier = Modifier.size(20.dp))
        Text(text = title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().toggleRowSemantics(checked, onCheckedChange, enabled = enabled),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                lineHeight = 15.sp
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = QuotaGreen),
            modifier = Modifier.mergedIntoRow()
        )
    }
}
