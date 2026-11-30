package com.jarvisai.assistant.ui.files

import android.os.Environment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jarvisai.assistant.data.files.ExplorerEntry
import com.jarvisai.assistant.data.files.ExplorerSide
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.i18n.L
import com.jarvisai.assistant.terminal.LocalEnvironmentManager
import java.io.File

/**
 * Full-screen dialog wrapper over [FileExplorerScreen] compatible with callers expecting
 * AntiGem's `FileExplorerDialog` signature (such as MiniApp folder permission requests).
 */
@Composable
fun FileExplorerDialog(
    stateKey: String,
    onDismiss: () -> Unit,
    initialPath: String? = null,
    title: String? = null,
    confirmLabel: String = L.files.fileExplorer.chooseThisFolder,
    onConfirmFolder: ((String) -> Unit)? = null,
    onPickFile: ((ExplorerEntry) -> Unit)? = null,
    onOpenedInIde: (() -> Unit)? = null,
    onOpenFolderInIde: ((String) -> Unit)? = null,
    showClipboard: Boolean = true,
    allowPhoneTab: Boolean = false,
    initialSide: ExplorerSide = ExplorerSide.BRIDGE,
    onConfirmFolderAt: ((String, ExplorerSide) -> Unit)? = null
) {
    val context = LocalContext.current
    var side by remember(stateKey) { mutableStateOf(initialSide) }
    val remoteBridge = AuthPreferences.currentRemoteMode

    val initialDir = remember(side, initialPath) {
        when {
            !initialPath.isNullOrBlank() -> File(initialPath)
            side == ExplorerSide.PHONE -> Environment.getExternalStorageDirectory()
            else -> runCatching { LocalEnvironmentManager.getHomeDir(context) }.getOrNull() ?: context.filesDir
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().systemBarsPadding(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(Modifier.fillMaxSize()) {
                if (!title.isNullOrBlank() || (allowPhoneTab && !remoteBridge)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!title.isNullOrBlank()) {
                            Text(
                                text = title,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (allowPhoneTab) {
                            FilterChip(
                                selected = side == ExplorerSide.PHONE,
                                onClick = { side = ExplorerSide.PHONE },
                                label = { Text(L.files.fileExplorer.phone) }
                            )
                            FilterChip(
                                selected = side == ExplorerSide.BRIDGE,
                                onClick = { side = ExplorerSide.BRIDGE },
                                label = { Text(L.files.fileExplorer.files) }
                            )
                        }
                    }
                }
                key(side) {
                    FileExplorerScreen(
                        initialDir = initialDir,
                        isActive = true,
                        isProjectPickerMode = onConfirmFolder != null || onConfirmFolderAt != null,
                        onSelectAsProject = { dir ->
                            onConfirmFolderAt?.invoke(dir.absolutePath, side)
                                ?: onConfirmFolder?.invoke(dir.absolutePath)
                            onDismiss()
                        },
                        onBack = onDismiss,
                        onOpenFileInIde = { file ->
                            onPickFile?.invoke(
                                ExplorerEntry(
                                    name = file.name,
                                    path = file.absolutePath,
                                    isDir = file.isDirectory,
                                    size = file.length(),
                                    modTime = file.lastModified(),
                                    ext = file.extension.lowercase()
                                )
                            )
                            onOpenedInIde?.invoke()
                            onDismiss()
                        },
                        onOpenFolderInIde = onOpenFolderInIde?.let { cb ->
                            { dir ->
                                cb(dir.absolutePath)
                                onDismiss()
                            }
                        }
                    )
                }
            }
        }
    }
}
