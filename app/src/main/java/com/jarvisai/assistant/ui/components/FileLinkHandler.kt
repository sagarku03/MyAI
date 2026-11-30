package com.jarvisai.assistant.ui.components

import com.jarvisai.assistant.data.clipboard.SafeClipboard
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jarvisai.assistant.theme.ClaudeTerracotta
import com.jarvisai.assistant.theme.GeminiBlue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import com.jarvisai.assistant.ide.ActiveCodeEditorRegistry
import com.jarvisai.assistant.terminal.LocalEnvironmentManager
import com.jarvisai.assistant.terminal.WorkspaceSyncManager

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.jarvisai.assistant.i18n.L

data class FileLinkHandler(
    val onOpenFile: (path: String) -> Unit = {},
    val onShowDetails: (path: String) -> Unit = {},
    val onOpenConversation: (conversationId: String) -> Unit = {}
)

object ActiveFileLinkHandlerHolder {
    @Volatile
    var current: FileLinkHandler? = null
}

val LocalFileLinkHandler = staticCompositionLocalOf {
    FileLinkHandler()
}

data class FileDetailsInfo(
    val name: String,
    val fullPath: String,
    val extension: String,
    val sizeBytes: Long,
    val lineCount: Int?,
    val lastModified: String,
    val exists: Boolean,
    val isMarkdown: Boolean
)

/** [countLines] reads the whole file (up to 5 MB): call it with true off the main thread. */
fun extractFileDetails(rawPath: String, countLines: Boolean = true): FileDetailsInfo {
    val cleanPath = rawPath.removePrefix("file://").substringBefore("#")
    val file = File(cleanPath)
    val name = file.name.ifBlank { cleanPath.substringAfterLast('/') }
    val ext = file.extension.lowercase()
    val isMd = ext == "md" || ext == "markdown"

    var lineCount: Int? = null
    var size = 0L
    var lastModStr = L.components.fileLinkHandler.unknown
    val exists = file.exists()

    if (exists) {
        size = file.length()
        try {
            if (countLines && file.isFile && size < 5 * 1024 * 1024) {
                lineCount = file.readLines().size
            }
            val sdf = SimpleDateFormat("MMM dd, yyyy HH:mm:ss", Locale.getDefault())
            lastModStr = sdf.format(Date(file.lastModified()))
        } catch (e: Exception) {
            // Ignore read errors for system protected files
        }
    }

    return FileDetailsInfo(
        name = name,
        fullPath = cleanPath,
        extension = ext,
        sizeBytes = size,
        lineCount = lineCount,
        lastModified = lastModStr,
        exists = exists,
        isMarkdown = isMd
    )
}

@Composable
fun FileDetailsDialog(
    filePath: String,
    onDismiss: () -> Unit,
    onOpenInIde: (path: String) -> Unit,
    onOpenMarkdownViewer: (path: String) -> Unit,
    onOpenWith: (path: String) -> Unit = onOpenInIde
) {
    val context = LocalContext.current
    // the dialog opens with the quick details; the line count (which reads the file) follows from the IO thread
    val quickDetails = remember(filePath) { extractFileDetails(filePath, countLines = false) }
    val details by produceState(quickDetails, filePath) {
        value = withContext(Dispatchers.IO) { extractFileDetails(filePath) }
    }
    val kind = remember(details.name) { com.jarvisai.assistant.data.files.FileKinds.of(details.name) }
    // only text belongs in the editor; videos, PDFs, archives… get the app chooser
    val opensInIde = kind.isTextual

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = ClaudeTerracotta.copy(alpha = 0.15f),
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = com.jarvisai.assistant.data.files.FileKinds.icon(kind, details.name),
                            contentDescription = null,
                            tint = ClaudeTerracotta,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = details.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (details.extension.isNotBlank()) ".${details.extension} file" else L.components.fileLinkHandler.fileReference,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = L.components.fileLinkHandler.fullPath,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = details.fullPath,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(L.common.size, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = formatFileSize(details.sizeBytes),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    if (details.lineCount != null) {
                        Column {
                            Text(L.components.fileLinkHandler.lines, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = "${details.lineCount} lines",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    Column {
                        Text(L.components.fileLinkHandler.modified, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = details.lastModified.take(12),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(
                    onClick = {
                        if (SafeClipboard.copy(context, "File Path", details.fullPath)) Toast.makeText(context, L.components.fileLinkHandler.pathCopiedToClipboard, Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(L.components.fileLinkHandler.copyPath)
                }
                Spacer(modifier = Modifier.width(4.dp))
                Button(
                    onClick = {
                        onDismiss()
                        when {
                            details.isMarkdown -> onOpenMarkdownViewer(details.fullPath)
                            opensInIde -> onOpenInIde(details.fullPath)
                            else -> onOpenWith(details.fullPath)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ClaudeTerracotta)
                ) {
                    Icon(
                        imageVector = when {
                            details.isMarkdown -> Icons.Outlined.Visibility
                            opensInIde -> Icons.Outlined.Code
                            else -> Icons.Outlined.Apps
                        },
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        when {
                            details.isMarkdown -> L.components.fileLinkHandler.readMarkdown
                            opensInIde -> L.components.fileLinkHandler.openInIde
                            else -> L.components.fileLinkHandler.openWith
                        }
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(L.common.close)
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarkdownDocViewerModal(
    filePath: String,
    content: String,
    onDismiss: () -> Unit,
    onOpenInIde: (path: String) -> Unit
) {
    val context = LocalContext.current
    val fileName = remember(filePath) { File(filePath).name }
    val blocks = remember(content) { parseMarkdownBlocks(content) }
    val listState = rememberLazyListState()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top App Bar
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = fileName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = filePath,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = L.common.close)
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                if (SafeClipboard.copy(context, "Markdown Content", content)) Toast.makeText(context, L.components.fileLinkHandler.markdownContentCopied, Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = L.components.fileLinkHandler.copyContent)
                        }
                        IconButton(
                            onClick = {
                                onDismiss()
                                onOpenInIde(filePath)
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = L.components.fileLinkHandler.editInIde,
                                tint = ClaudeTerracotta
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                // Rendered Markdown Content
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    itemsIndexed(blocks) { idx, block ->
                        MarkdownBlockView(
                            block = block,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt().coerceIn(0, units.size - 1)
    return "%.1f %s".format(bytes / Math.pow(1024.0, digitGroups.toDouble()), units[digitGroups])
}


// --- Legacy FileLinkRow helpers preserved for TextChatScreen ---

private val MARKDOWN_LINK_FILE_URI_REGEX = Regex("""\[[^\]]+]\(file:///([^)\s]+)\)""")
private val FILE_URI_REGEX = Regex("""file:///([^\s\)\]`"'>]+)""")

private val KNOWN_CODE_FILE_EXTENSIONS = setOf(
    "html", "htm", "css", "scss", "sass", "less", "js", "mjs", "cjs", "jsx",
    "ts", "tsx", "json", "md", "markdown", "txt", "xml", "svg", "yaml", "yml",
    "toml", "ini", "env", "sh", "bash", "zsh", "py", "kt", "kts", "java",
    "c", "h", "cpp", "hpp", "cs", "go", "rs", "rb", "php", "sql", "gradle",
    "properties", "dockerfile", "makefile", "csv", "log", "png", "jpg", "jpeg", "webp", "gif"
)

fun extractFileLinks(text: String): List<String> {
    val withoutInlineMarkdownLinks = MARKDOWN_LINK_FILE_URI_REGEX.replace(text, " ")
    return FILE_URI_REGEX.findAll(withoutInlineMarkdownLinks)
        .map { "/" + it.groupValues[1] }
        .distinct()
        .take(4)
        .toList()
}

fun looksLikeOpenableFileReference(raw: String): Boolean {
    val cleaned = raw.trim().removePrefix("file://").substringBefore('#').substringBefore('?')
    if (cleaned.isBlank() || cleaned.contains("://") || cleaned.contains('\n')) return false
    if (cleaned.startsWith("/") || cleaned.startsWith("~/") || cleaned.startsWith("./")) return true
    val name = cleaned.substringAfterLast('/')
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext.isNotEmpty() && ext in KNOWN_CODE_FILE_EXTENSIONS && !name.contains(' ')
}

/**
 * Resolves a file reference from chat (absolute `file://`, `/...`, `~/...`, or relative like `diwali-page/index.html`
 * or `index.html`) against the active workspace, home directory, and shallow project subdirectories.
 */
fun resolveChatFileTarget(rawPath: String, context: Context): File? {
    val stripped = rawPath.trim()
        .removePrefix("file://")
        .substringBefore('#')
        .substringBefore('?')
        .trim()
    if (stripped.isBlank()) return null

    val homeDir = runCatching { LocalEnvironmentManager.getHomeDir(context) }.getOrNull()
    val projectsDir = runCatching { LocalEnvironmentManager.getIsolatedProjectsDir(context) }.getOrNull()

    val expanded = if (stripped.startsWith("~/") && homeDir != null) {
        File(homeDir, stripped.removePrefix("~/")).absolutePath
    } else {
        stripped
    }

    // 1. Exact absolute path
    val direct = File(expanded)
    if (direct.isAbsolute && direct.exists() && direct.isFile) {
        return direct
    }

    // 2. Relative to active workspace / IDE project / home / projects directories
    val rel = expanded.removePrefix("./").removePrefix("/")
    val candidateRoots = buildList<File> {
        ActiveCodeEditorRegistry.currentProjectPath?.takeIf { it.isNotBlank() }?.let { add(File(it)) }
        WorkspaceSyncManager.currentWorkspacePath.value?.takeIf { it.isNotBlank() }?.let { add(File(it)) }
        if (homeDir != null) add(homeDir)
        if (projectsDir != null) add(projectsDir)
    }.distinctBy { it.absolutePath }.filter { it.exists() && it.isDirectory }

    for (root in candidateRoots) {
        val candidate = File(root, rel)
        if (candidate.exists() && candidate.isFile) return candidate
    }

    // 3. Shallow 1-level subdirectory lookup (e.g. tapping `index.html` when file is in `Test/diwali-page/index.html`)
    for (root in candidateRoots) {
        val subDirs = root.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        for (sub in subDirs.take(24)) {
            val candidate = File(sub, rel)
            if (candidate.exists() && candidate.isFile) return candidate
        }
    }

    return null
}

/**
 * AntiGem-style direct file opening: syncs workspace root if needed and immediately opens the file
 * in the full-screen Code IDE editor tab (never a cramped dialog popup).
 */
fun openChatFileInIde(context: Context, rawPath: String): Boolean {
    val target = resolveChatFileTarget(rawPath, context)
    if (target != null && target.exists() && target.isFile) {
        val currentRoot = ActiveCodeEditorRegistry.currentProjectPath?.let { File(it) }
        val isInsideCurrentRoot = currentRoot != null &&
            target.absolutePath.startsWith(currentRoot.absolutePath.trimEnd('/') + "/")
        if (!isInsideCurrentRoot) {
            target.parentFile?.takeIf { it.exists() && it.isDirectory }?.let { parentDir ->
                ActiveCodeEditorRegistry.currentProjectPath = parentDir.absolutePath
                WorkspaceSyncManager.updateWorkspaceRoot(parentDir.absolutePath)
            }
        }
        WorkspaceSyncManager.requestOpenFileInIde(target.absolutePath)
        return true
    }
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val cleanPath = rawPath.removePrefix("file://")
    cm.setPrimaryClip(ClipData.newPlainText("File Path", cleanPath))
    Toast.makeText(context, "Copied path: $cleanPath", Toast.LENGTH_SHORT).show()
    return false
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FileLinkRow(
    text: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val filePaths = remember(text) { extractFileLinks(text) }

    if (filePaths.isEmpty()) return

    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        filePaths.forEach { rawPath ->
            val file = remember(rawPath) { File(rawPath) }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFF131D2E),
                border = BorderStroke(0.8.dp, Color(0xFF60A5FA).copy(alpha = 0.4f)),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { openChatFileInIde(context, rawPath) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Description,
                        contentDescription = null,
                        tint = Color(0xFF60A5FA),
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = file.name.ifBlank { rawPath },
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF93C5FD),
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
