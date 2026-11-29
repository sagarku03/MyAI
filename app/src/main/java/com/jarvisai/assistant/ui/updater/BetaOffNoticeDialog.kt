package com.jarvisai.assistant.ui.updater

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import com.example.BuildConfig
import com.jarvisai.assistant.i18n.L
import com.jarvisai.assistant.theme.ClaudeTerracotta

/**
 * Shown once on first launch of a new stable release when prior beta channel opt-in auto-disabled.
 */
@Composable
fun BetaOffNoticeDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.updater.betaOffNotice.betaUpdatesTurnedOff) },
        text = { Text("You are now on Agentra v${BuildConfig.VERSION_NAME}. Beta updates were automatically reset for this stable release.") },
        confirmButton = {
            Button(onClick = onDismiss, colors = ButtonDefaults.buttonColors(containerColor = ClaudeTerracotta)) {
                Text(L.common.ok, fontWeight = FontWeight.Bold)
            }
        }
    )
}
