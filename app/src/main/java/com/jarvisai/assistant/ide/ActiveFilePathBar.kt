package com.jarvisai.assistant.ide

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.data.clipboard.SafeClipboard
import com.jarvisai.assistant.data.files.FileExplorerApi
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.terminal.LocalEnvironmentManager
import com.jarvisai.assistant.ui.components.a11yMinTouchTarget
import com.jarvisai.assistant.ui.components.rememberTalkBackOn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

internal fun realPathOf(tab: OpenTab, projectPath: String?): String {
    for (prefix in listOf("diff:", "commit:", "revision:")) {
        if (tab.path.startsWith(prefix)) {
            val f = tab.path.removePrefix(prefix).substringAfter(':')
            return if (!File(f).isAbsolute && !projectPath.isNullOrBlank()) File(projectPath, f).path else f
        }
    }
    return tab.path
}

internal object BridgeHome {
    private val _home = MutableStateFlow<String?>(null)
    val home: StateFlow<String?> = _home.asStateFlow()
    @Volatile private var readFrom: String? = null

    suspend fun load(force: Boolean = false) {
        val url = AuthPreferences.currentBridgeHttpUrl
        if (!force && url == readFrom) return
        if (url != readFrom) _home.value = null
        val home = runCatching { FileExplorerApi.roots().first }.getOrDefault("").trimEnd('/')
        if (home.isNotEmpty()) {
            _home.value = home
            readFrom = url
        }
    }
}

internal fun oneDataForm(path: String): String =
    if (path.startsWith("/data/data/")) "/data/user/0/" + path.removePrefix("/data/data/") else path

private fun bothDataForms(path: String): List<String> = when {
    path.startsWith("/data/user/0/") -> listOf(path, "/data/data/" + path.removePrefix("/data/user/0/"))
    path.startsWith("/data/data/") -> listOf(path, "/data/user/0/" + path.removePrefix("/data/data/"))
    else -> listOf(path)
}

internal fun shortenHome(path: String, context: Context, bridgeHome: String?): String {
    val homes = buildList {
        bridgeHome?.trimEnd('/')?.takeIf { it.isNotEmpty() }?.let { addAll(bothDataForms(it)) }
        addAll(bothDataForms(LocalEnvironmentManager.getHomeDir(context).absolutePath.trimEnd('/')))
    }.distinct().sortedByDescending { it.length }
    for (h in homes) {
        if (path == h) return "~"
        if (path.startsWith("$h/")) return "~/" + path.removePrefix("$h/")
    }
    return path
}

private fun isFromAnotherApp(tab: OpenTab, fullPath: String, sharedCopies: String): Boolean =
    !tab.path.startsWith("diff:") && (!fullPath.startsWith("/") || fullPath.startsWith("$sharedCopies/"))

private fun folderOutsideProject(tab: OpenTab, fullPath: String, projectPath: String?, sharedCopies: String): String? {
    if (tab.path.startsWith("diff:") || isFromAnotherApp(tab, fullPath, sharedCopies)) return null
    val folder = File(fullPath).parent?.takeIf { it != "/" } ?: return null
    if (!projectPath.isNullOrBlank()) {
        val project = oneDataForm(projectPath.trimEnd('/'))
        val file = oneDataForm(fullPath)
        if (project.isEmpty() || file == project || file.startsWith("$project/")) return null
    }
    return folder
}

@Composable
internal fun ActiveFilePathBar(
    tab: OpenTab,
    projectPath: String?,
    onOpenFolder: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val talkBackOn = rememberTalkBackOn()
    val bridgeHome by BridgeHome.home.collectAsState()
    LaunchedEffect(Unit) { BridgeHome.load() }
    val sharedCopies = remember(context) { File(context.cacheDir, "shared_open").path }
    val fullPath = realPathOf(tab, projectPath)
    val fromAnotherApp = isFromAnotherApp(tab, fullPath, sharedCopies)
    val folder = folderOutsideProject(tab, fullPath, projectPath, sharedCopies)
    val shown = if (fromAnotherApp) "From another app · unsaved"
    else remember(fullPath, bridgeHome) { shortenHome(fullPath, context, bridgeHome) }
    val scroll = rememberScrollState()
    LaunchedEffect(fullPath) { scroll.scrollTo(0) }
    val bg = MaterialTheme.colorScheme.background
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(bg)
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .then(
                    if (fromAnotherApp) Modifier
                    else Modifier.clickable(onClickLabel = "Copy path") {
                        if (SafeClipboard.copy(context, "File Path", fullPath)) {
                            Toast.makeText(context, "Path copied", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
        ) {
            Text(
                text = shown,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .horizontalScroll(scroll)
                    .padding(horizontal = 12.dp, vertical = 3.dp)
            )
            if (scroll.canScrollForward) {
                Box(
                    Modifier
                        .matchParentSize()
                        .drawBehind {
                            val w = 28.dp.toPx().coerceAtMost(size.width)
                            drawRect(
                                brush = Brush.horizontalGradient(listOf(bg.copy(alpha = 0f), bg), startX = size.width - w, endX = size.width),
                                topLeft = Offset(size.width - w, 0f),
                                size = Size(w, size.height)
                            )
                        }
                )
            }
        }
        if (folder != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .a11yMinTouchTarget(talkBackOn)
                    .clickable(onClickLabel = "Open this file's folder as the project") { onOpenFolder(folder) }
                    .padding(horizontal = 10.dp, vertical = 3.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.FolderOpen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "Open folder",
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }
        }
    }
}
