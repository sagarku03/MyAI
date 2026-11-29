package com.jarvisai.assistant.crash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Isolated `:crash` process recovery UI shown when Agentra encounters an unhandled exception.
 */
class CrashActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val rawReport = runCatching { CrashHandler.reportFile(this).readText() }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: "No crash report was saved."
        val report = CrashReportScrubber.scrub(this, rawReport)
        val errorLine = report.substringAfter("\n\n", report)
            .lineSequence()
            .firstOrNull { it.isNotBlank() }
            .orEmpty()

        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(
                colorScheme = if (dark) {
                    darkColorScheme(
                        primary = AgentraCoral,
                        onPrimary = Color.White,
                        background = Color(0xFF0A0E17),
                        surface = Color(0xFF111827)
                    )
                } else {
                    lightColorScheme(
                        primary = AgentraCoral,
                        onPrimary = Color.White
                    )
                }
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    CrashScreen(
                        errorLine = errorLine,
                        report = report,
                        onCopy = {
                            copyReport(report)
                            toast("Scrubbed crash report copied to clipboard")
                        },
                        onShare = { shareReport(report) },
                        onReportGitHub = { openGitHubIssue(errorLine, report) },
                        onRestart = { restartApp() },
                        onClose = { finishAndRemoveTask() }
                    )
                }
            }
        }
    }

    private fun openGitHubIssue(errorLine: String, report: String) {
        val body = buildString {
            appendLine("## What happened")
            appendLine("Agentra crashed while using the app.")
            appendLine()
            appendLine("## Crash report")
            appendLine("```text")
            appendLine(report.take(2600).trimEnd())
            appendLine("```")
        }
        val title = errorLine.take(100).ifBlank { "App crash report" }
        val url = Uri.parse(ISSUES_URL).buildUpon()
            .appendQueryParameter("title", "Crash: $title")
            .appendQueryParameter("body", body)
            .build()
        copyReport(report)
        val intent = Intent(Intent.ACTION_VIEW, url)
        runCatching { startActivity(intent) }.onFailure {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ISSUES_URL))) }
                .onFailure { toast("Could not open browser. Crash report copied to clipboard.") }
        }
    }

    private fun copyReport(text: String) {
        runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Agentra crash report", text))
        }
    }

    private fun shareReport(text: String) {
        runCatching {
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Agentra Crash Report")
                        .putExtra(Intent.EXTRA_TEXT, text),
                    "Share crash report"
                )
            )
        }.onFailure { toast("No app available to share crash report") }
    }

    private fun restartApp() {
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        finishAndRemoveTask()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val ISSUES_URL = "https://github.com/sagarku03/MyAI/issues/new"
    }
}

private val AgentraCoral = Color(0xFFD97757)
private val AgentraCyan = Color(0xFF38BDF8)

@Composable
private fun CrashScreen(
    errorLine: String,
    report: String,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onReportGitHub: () -> Unit,
    onRestart: () -> Unit,
    onClose: () -> Unit
) {
    var showDetails by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(8.dp))
            CrashBuddy(Modifier.size(164.dp))
            Spacer(Modifier.height(8.dp))

            Text(
                text = "Agentra hit an unexpected error",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Your workspace, files, and local Linux rootfs are safe. Copy or share the diagnostic trace, or restart Agentra.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            if (errorLine.isNotBlank()) {
                Spacer(Modifier.height(16.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.28f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = errorLine,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            Button(
                onClick = onRestart,
                colors = ButtonDefaults.buttonColors(containerColor = AgentraCoral, contentColor = Color.White),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("crash_restart_button")
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Restart Agentra", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onCopy,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("crash_copy_button")
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy Log", fontWeight = FontWeight.SemiBold)
                }

                OutlinedButton(
                    onClick = onShare,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("crash_share_button")
                ) {
                    Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Share", fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(Modifier.height(8.dp))

            OutlinedButton(
                onClick = onReportGitHub,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("crash_report_github_button")
            ) {
                Icon(Icons.Outlined.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Report on GitHub (Secrets Scrubbed)", fontWeight = FontWeight.SemiBold)
            }

            Spacer(Modifier.height(8.dp))

            TextButton(
                onClick = { showDetails = !showDetails },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("crash_toggle_details_button")
            ) {
                Icon(
                    imageVector = if (showDetails) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(if (showDetails) "Hide Technical Stacktrace" else "Show Technical Stacktrace")
            }

            AnimatedVisibility(visible = showDetails) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Text(
                        text = report,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            lineHeight = 15.sp
                        ),
                        modifier = Modifier
                            .background(Color.Transparent)
                            .padding(12.dp)
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            TextButton(
                onClick = onClose,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("crash_close_button")
            ) {
                Text("Close App", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
