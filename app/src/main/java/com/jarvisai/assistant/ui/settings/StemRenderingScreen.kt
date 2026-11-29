package com.jarvisai.assistant.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jarvisai.assistant.data.context.GlobalContext
import com.jarvisai.assistant.data.render.RenderBundle
import com.jarvisai.assistant.data.render.RenderComponent
import com.jarvisai.assistant.ui.components.ChatWebViewCache
import com.jarvisai.assistant.ui.components.LocalChatWebViewCache
import com.jarvisai.assistant.ui.components.LocalWebViewSlot
import com.jarvisai.assistant.ui.components.MarkdownContent
import com.jarvisai.assistant.ui.components.StemRenderPreferences
import com.jarvisai.assistant.ui.components.bouncyVerticalScroll
import com.jarvisai.assistant.ui.components.mergedIntoRow
import com.jarvisai.assistant.ui.components.toggleRowSemantics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Settings -> STEM & diagrams: download the offline render bundle (one ZIP verified by SHA-256),
 * switch each kind of block on or off, choose whether to tell agents about them, and view the live guide.
 */
@Composable
fun StemRenderingScreen() {
    val context = LocalContext.current
    remember {
        RenderBundle.init(context)
        StemRenderPreferences.init(context)
        GlobalContext.init(context)
    }
    val installed by RenderBundle.installed.collectAsState()
    val status by RenderBundle.status.collectAsState()
    val active by RenderBundle.active.collectAsState()
    val tellAgents by RenderBundle.tellAgents.collectAsState()
    var confirmRemove by remember { mutableStateOf(false) }
    var showGuide by remember { mutableStateOf(false) }
    var showPrompt by remember { mutableStateOf(false) }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var cacheTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(installed, cacheTick) {
        cacheBytes = withContext(Dispatchers.IO) { RenderBundle.cacheSizeBytes() }
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val cardColor = MaterialTheme.colorScheme.surfaceContainerLow
    val canReadAppFiles = remember { GlobalContext.canReadAppFiles }

    Column(
        Modifier
            .fillMaxSize()
            .bouncyVerticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text(
            "Extra blocks for study notes and STEM diagrams in Agentra chats. Chemical equations (\\ce{...}) draw natively; molecules, function plots, interactive geometry, physics simulations, and TikZ use the offline render bundle.",
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            color = muted
        )
        Spacer(Modifier.height(16.dp))

        // ----- the bundle -----
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = cardColor,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp)) {
                Column(Modifier.fillMaxWidth()) {
                    Text("Offline render bundle", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${RenderBundle.BUNDLE_TAG} · ${mb(RenderBundle.BUNDLE_SIZE)} download" +
                            if (installed) " · installed" else "",
                        fontSize = 12.sp,
                        color = if (installed) AgySettingsColors.QuotaGreen else muted
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Bundles SmilesDrawer, function-plot, JSXGraph, Matter.js, TikZJax (with CircuiTikZ, PGFPlots, and chemfig), and offline Mermaid.js.",
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(10.dp))
                val warn = AgySettingsColors.Warning
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(warn.copy(alpha = 0.12f))
                        .padding(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(Icons.Outlined.Warning, null, tint = warn, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Heavy on the phone: each diagram runs in a sandboxed offline WebView (and TikZ runs a TeX engine the first time a figure is compiled). Turn on only the kinds you need.",
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp
                    )
                }
                Spacer(Modifier.height(10.dp))
                when (val s = status) {
                    is RenderBundle.Status.Downloading -> {
                        val fraction = if (s.total > 0) (s.done.toFloat() / s.total).coerceIn(0f, 1f) else 0f
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Downloading ${mb(s.done)} of ${mb(s.total)}",
                                fontSize = 12.sp,
                                color = muted,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { RenderBundle.cancel() }) { Text("Cancel") }
                        }
                    }
                    RenderBundle.Status.Extracting -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        Text("Unpacking bundle...", fontSize = 12.sp, color = muted)
                    }
                    else -> {
                        if (s is RenderBundle.Status.Failed) {
                            Text(s.message, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.height(6.dp))
                        }
                        if (installed) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = { confirmRemove = true }) { Text("Remove") }
                                Spacer(Modifier.width(8.dp))
                                TextButton(
                                    onClick = { RenderBundle.clearCache(); cacheTick++ },
                                    enabled = cacheBytes > 0
                                ) { Text("Clear TikZ cache (${mb(cacheBytes)})") }
                            }
                        } else {
                            Button(
                                onClick = { RenderBundle.download(context) },
                                colors = ButtonDefaults.buttonColors(containerColor = AgySettingsColors.Terracotta)
                            ) {
                                Icon(Icons.Outlined.CloudDownload, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (s is RenderBundle.Status.Failed) "Try again" else "Download bundle")
                            }
                        }
                    }
                }
            }
        }

        // ----- what to use -----
        Spacer(Modifier.height(22.dp))
        Text("What to render", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(
            if (installed) "Bundle components can be toggled individually. Disabled kinds stay as code blocks."
            else "Bundle components are disabled until the offline bundle is downloaded above.",
            fontSize = 12.sp,
            color = muted
        )
        Spacer(Modifier.height(10.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = cardColor,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(vertical = 6.dp)) {
                RenderComponent.entries.forEachIndexed { i, c ->
                    if (i > 0) {
                        HorizontalDivider(
                            Modifier.padding(horizontal = 14.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                        )
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                            .toggleRowSemantics(
                                c in active,
                                { RenderBundle.setEnabled(c, it) },
                                enabled = !c.fromBundle || installed
                            ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(c.title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(c.summary, fontSize = 12.sp, lineHeight = 16.sp, color = muted)
                            val note = when {
                                !c.fromBundle -> "${c.library} · built-in, no download"
                                !installed -> "${c.library} ${c.version} · needs the bundle"
                                else -> "${c.library} ${c.version}"
                            }
                            Text(
                                note,
                                fontSize = 11.5.sp,
                                color = if (c in active) AgySettingsColors.QuotaGreen else muted
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Switch(
                            checked = c in active,
                            onCheckedChange = { RenderBundle.setEnabled(c, it) },
                            enabled = !c.fromBundle || installed,
                            modifier = Modifier
                                .testTag("stem_toggle_${c.id}")
                                .mergedIntoRow()
                        )
                    }
                }
            }
        }

        // ----- agents -----
        Spacer(Modifier.height(22.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = cardColor,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.toggleRowSemantics(tellAgents, { RenderBundle.setTellAgents(it) })
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Tell agents about these blocks", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Global context: first message of each coding-agent chat",
                            fontSize = 12.sp,
                            color = muted
                        )
                    }
                    Switch(
                        checked = tellAgents,
                        onCheckedChange = { RenderBundle.setTellAgents(it) },
                        modifier = Modifier.mergedIntoRow()
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Sends a short summary of the active block types and exact library versions" +
                        (if (canReadAppFiles) " plus where the full GUIDE.md lives on disk." else "."),
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
                TextButton(
                    onClick = { showPrompt = !showPrompt },
                    contentPadding = PaddingValues(horizontal = 0.dp)
                ) {
                    Text(if (showPrompt) "Hide the text" else "Show exactly what is sent")
                }
                if (showPrompt) {
                    val text = remember(active, tellAgents, installed) {
                        if (!tellAgents) "Off — nothing is sent to agents about extra render blocks."
                        else RenderBundle.promptSection(canReadFiles = canReadAppFiles)
                            ?: "Nothing switched on — nothing extra is sent."
                    }
                    SelectionContainer {
                        Text(
                            text,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                .padding(10.dp)
                        )
                    }
                }
            }
        }

        // ----- guide -----
        Spacer(Modifier.height(16.dp))
        FilledTonalButton(
            onClick = { showGuide = true },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("stem_open_guide_btn")
        ) {
            Icon(Icons.AutoMirrored.Outlined.MenuBook, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Guide: syntax and live examples")
        }
        Spacer(Modifier.height(24.dp))
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove the bundle?") },
            text = { Text("Blocks that need the offline bundle will appear as plain code blocks until you download it again.") },
            confirmButton = {
                TextButton(onClick = {
                    RenderBundle.remove()
                    confirmRemove = false
                    cacheTick++
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } }
        )
    }
    if (showGuide) StemGuideDialog(onDismiss = { showGuide = false })
}

private fun mb(bytes: Long): String = if (bytes <= 0) "0 MB" else "%.1f MB".format(bytes / 1_048_576.0)

@Composable
private fun StemGuideDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val guideMarkdown = remember { RenderBundle.guideText(context) }
    val webCache = remember { ChatWebViewCache(context) }
    DisposableEffect(webCache) {
        onDispose { webCache.close() }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Close, "Close")
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "STEM & Diagrams Guide",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                )
                CompositionLocalProvider(
                    LocalChatWebViewCache provides webCache,
                    LocalWebViewSlot provides "stem-guide"
                ) {
                    Column(
                        Modifier
                            .weight(1f)
                            .bouncyVerticalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        MarkdownContent(content = guideMarkdown)
                    }
                }
            }
        }
    }
}
