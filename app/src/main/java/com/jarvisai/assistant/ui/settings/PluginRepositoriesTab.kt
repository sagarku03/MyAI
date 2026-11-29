package com.jarvisai.assistant.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.browser.PluginRepo
import com.jarvisai.assistant.browser.PluginRepositories
import com.jarvisai.assistant.browser.PluginVersions
import com.jarvisai.assistant.browser.RepoInstallProgress
import com.jarvisai.assistant.browser.RepoPlugin
import com.jarvisai.assistant.ui.components.bouncyOverscroll
import kotlinx.coroutines.launch

/**
 * Antigem-style GitHub plugin repository manager (sparse repo listings, SDK download, repository guide).
 */
@Composable
fun PluginRepositoriesTab(
    busy: Boolean,
    runOperation: (suspend () -> String?) -> Unit,
    folderTaken: (String) -> Boolean,
    freeFolder: (String) -> String
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf<String?>(null) }
    var guide by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<Pair<PluginRepo, RepoPlugin>?>(null) }
    var folder by remember { mutableStateOf("") }

    fun install(repo: PluginRepo, plugin: RepoPlugin, name: String) = runOperation {
        val installed = PluginRepositories.install(repo, plugin, name, updateId = null)
        "Installed ${installed.folderName.ifBlank { name }} (${PluginVersions.label(installed.version)}) from ${repo.label}"
    }

    fun installOrUpdate(repo: PluginRepo, plugin: RepoPlugin) {
        val installed = PluginRepositories.installedFor(repo, plugin)
        if (installed != null) {
            runOperation {
                val updated = PluginRepositories.install(repo, plugin, installed.folderName.ifBlank { installed.id }, installed.id)
                "Updated ${updated.folderName.ifBlank { updated.id }}: ${PluginVersions.label(installed.version)} -> ${PluginVersions.label(updated.version)}"
            }
        } else {
            val name = plugin.path.substringAfterLast('/')
                .replace(Regex("[^A-Za-z0-9._-]"), "-")
                .trimStart('.', '-', '_')
                .take(64)
                .ifBlank { "plugin" }
            if (folderTaken(name)) {
                pending = repo to plugin
                folder = freeFolder(name)
            } else {
                install(repo, plugin, name)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Host your own repository",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        "How to lay out a GitHub repo (${PluginRepositories.INDEX})",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                IconButton(onClick = {
                    guide = runCatching { readBundledGuide(context) }.getOrElse { "Guide not found: ${it.message}" }
                }) {
                    Icon(Icons.Outlined.Visibility, "View guide")
                }
                IconButton(onClick = {
                    scope.launch { saveToDownloads(context, "agentra-plugin-repository.md", readBundledGuide(context)) }
                }) {
                    Icon(Icons.Outlined.Download, "Download guide")
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Plugin SDK for PC",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        "Download all plugin docs and example starters as a ZIP",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                IconButton(onClick = {
                    scope.launch { saveToDownloads(context, "agentra-plugin-sdk.zip", bundledSdkZip(context), "application/zip") }
                }) {
                    Icon(Icons.Outlined.FolderZip, "Download plugin SDK ZIP")
                }
            }
        }
        OutlinedTextField(
            value = input,
            onValueChange = { input = it; addError = null },
            label = { Text("GitHub repository") },
            placeholder = { Text("owner/repo, owner/repo@branch, or github.com URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            isError = addError != null,
            supportingText = { Text(addError ?: "Only add plugin repositories you trust.") }
        )
        Button(
            enabled = input.isNotBlank(),
            onClick = {
                runCatching { PluginRepositories.parse(input).also { PluginRepositories.add(it) } }
                    .onSuccess { repo ->
                        input = ""
                        scope.launch { PluginRepositories.refresh(repo) }
                    }
                    .onFailure { addError = it.message }
            }
        ) {
            Text("Add repository")
        }

        if (PluginRepositories.repos.isEmpty()) {
            Text("No repositories added.", style = MaterialTheme.typography.bodySmall)
        }
        PluginRepositories.repos.forEach { repo ->
            val listing = PluginRepositories.listings[repo.label]
            Card(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                listing?.title?.ifBlank { null } ?: repo.label,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.semantics { heading() }
                            )
                            if (!listing?.title.isNullOrBlank() && listing?.title != repo.label) {
                                Text(repo.label, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (repo.label in PluginRepositories.loading) {
                            CircularProgressIndicator(
                                Modifier
                                    .size(20.dp)
                                    .semantics { contentDescription = "Checking" },
                                strokeWidth = 2.dp
                            )
                        } else {
                            IconButton(onClick = { scope.launch { PluginRepositories.refresh(repo) } }) {
                                Icon(Icons.Outlined.Refresh, "Check for updates")
                            }
                        }
                        IconButton(onClick = { PluginRepositories.remove(repo) }) {
                            Icon(Icons.Outlined.Delete, "Remove repository")
                        }
                    }
                    PluginRepositories.errors[repo.label]?.let { err ->
                        Text(
                            err,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                    if (listing != null && listing.plugins.isEmpty()) {
                        Text("This repository lists no plugins.", style = MaterialTheme.typography.bodySmall)
                    }
                    listing?.plugins?.forEach { plugin ->
                        RepoPluginRow(repo, plugin, busy) { installOrUpdate(repo, plugin) }
                    }
                }
            }
        }
    }

    guide?.let {
        MarkdownViewerDialog("Plugin Repository Guide", it, "agentra-plugin-repository.md") { guide = null }
    }
    pending?.let { (repo, plugin) ->
        val taken = folderTaken(folder)
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Install ${plugin.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("A plugin already uses the folder ${plugin.path.substringAfterLast('/')}. Choose another folder name:")
                    OutlinedTextField(
                        value = folder,
                        onValueChange = { folder = it },
                        label = { Text("Folder name") },
                        singleLine = true,
                        isError = taken,
                        supportingText = if (taken) {{ Text("A plugin already uses this folder name") }} else null
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = folder.isNotBlank() && !taken,
                    onClick = {
                        val name = folder.trim()
                        pending = null
                        install(repo, plugin, name)
                    }
                ) { Text("Install") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun RepoPluginRow(repo: PluginRepo, plugin: RepoPlugin, busy: Boolean, onInstall: () -> Unit) {
    val installed = PluginRepositories.installedFor(repo, plugin)
    val comparison = installed?.let { PluginVersions.compare(plugin.version, it.version) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        PluginIcon(plugin.iconUrl, 36.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${plugin.name} · ${PluginVersions.label(plugin.version)}",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (plugin.description.isNotBlank()) {
                Text(plugin.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (installed != null) {
                Text(
                    when {
                        comparison == null -> "Installed (${PluginVersions.label(installed.version)}) as ${installed.folderName.ifBlank { installed.id }}"
                        comparison > 0 -> "Update available: ${PluginVersions.label(installed.version)} -> ${PluginVersions.label(plugin.version)}"
                        comparison == 0 -> "Installed · up to date"
                        else -> "Installed (${PluginVersions.label(installed.version)}) is newer"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (comparison != null && comparison > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        when {
            installed == null -> Button(enabled = !busy, onClick = onInstall, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Install") }
            comparison != null && comparison > 0 -> Button(enabled = !busy, onClick = onInstall, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Update") }
            else -> TextButton(enabled = !busy, onClick = onInstall) { Text("Reinstall") }
        }
    }
}

/** Real progress of a repository install or update; the bar only moves without a percentage while size is unknown. */
@Composable
internal fun PluginInstallProgress(progress: RepoInstallProgress, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    fun size(bytes: Long) = android.text.format.Formatter.formatShortFileSize(context, bytes)
    val fraction = progress.fraction
    val files = if (progress.filesTotal > 0) "${progress.filesDone}/${progress.filesTotal} files" else null
    val label = when (progress.phase) {
        "listing" -> "Reading repository..."
        "downloading" -> listOfNotNull(
            "Downloading",
            files,
            if (progress.bytesTotal > 0) "${size(progress.bytesDone)} / ${size(progress.bytesTotal)}" else size(progress.bytesDone)
        ).joinToString(" · ")
        "extracting" -> listOfNotNull("Extracting", files).joinToString(" · ")
        "installing" -> "Installing..."
        else -> "Starting plugin..."
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics { }
            )
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth().clearAndSetSemantics { })
        }
        if (progress.note.isNotBlank()) {
            Text(progress.note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        }
        Row(Modifier.fillMaxWidth()) {
            Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (fraction != null) {
                Text("${(fraction * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
fun PluginRepositoriesTab(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repoUrls by PluginRepositories.repositories.collectAsState()
    val catalogEntries by PluginRepositories.catalog.collectAsState()
    var newRepoUrl by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .bouncyOverscroll(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 8.dp)
    ) {
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF111827),
                border = BorderStroke(1.dp, Color(0xFF6366F1).copy(alpha = 0.4f))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Add GitHub Skill / Extension Catalog URL",
                        style = MaterialTheme.typography.titleSmall.copy(
                            color = Color(0xFFF8FAFC),
                            fontWeight = FontWeight.Bold
                        )
                    )
                    OutlinedTextField(
                        value = newRepoUrl,
                        onValueChange = { newRepoUrl = it },
                        label = { Text("https://raw.githubusercontent.com/.../catalog.json") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color(0xFF38BDF8),
                            unfocusedBorderColor = Color(0xFF334155),
                            focusedTextColor = Color(0xFFF8FAFC),
                            unfocusedTextColor = Color(0xFFF8FAFC)
                        )
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val url = newRepoUrl.trim()
                                if (url.isNotEmpty()) {
                                    scope.launch {
                                        val res = PluginRepositories.addRepository(url)
                                        statusText = res.fold(
                                            onSuccess = { "Synced ${it.size} plugins from $url" },
                                            onFailure = { "Error: ${it.message}" }
                                        )
                                        newRepoUrl = ""
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("add_plugin_repo_button"),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6366F1)),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Register URL", fontWeight = FontWeight.SemiBold)
                        }

                        Button(
                            onClick = {
                                scope.launch {
                                    statusText = "Refreshing remote catalogs..."
                                    val res = PluginRepositories.refreshCatalog()
                                    statusText = res.fold(
                                        onSuccess = { "Catalog updated (${it.size} entries)" },
                                        onFailure = { "Refresh failed: ${it.message}" }
                                    )
                                }
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("refresh_plugin_catalog_button"),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh Catalog", modifier = Modifier.size(18.dp))
                        }
                    }

                    Text(
                        text = "Active Sources (${repoUrls.size}): ${repoUrls.joinToString(" • ")}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = Color(0xFF94A3B8),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        )
                    )
                }
            }
        }

        if (statusText != null) {
            item {
                Text(
                    text = statusText.orEmpty(),
                    style = MaterialTheme.typography.labelMedium.copy(color = Color(0xFF10B981)),
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        }

        items(catalogEntries, key = { it.id }) { entry ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF111827),
                border = BorderStroke(1.dp, Color(0xFF1E293B))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Extension,
                                contentDescription = null,
                                tint = Color(0xFF38BDF8),
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "${entry.name} v${entry.version}",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = Color(0xFFF8FAFC),
                                    fontWeight = FontWeight.SemiBold
                                )
                            )
                        }
                        Text(
                            text = entry.description,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = Color(0xFF94A3B8),
                                fontSize = 11.sp
                            )
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "by ${entry.author} • ${entry.repositoryUrl}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = Color(0xFF38BDF8),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp
                            )
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Button(
                        onClick = {
                            scope.launch {
                                val res = PluginRepositories.installCatalogPlugin(context, entry)
                                statusText = res.fold(
                                    onSuccess = { "Installed ${entry.name} (${it.id})" },
                                    onFailure = { "Install error: ${it.message}" }
                                )
                            }
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("install_plugin_${entry.id}"),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6366F1)),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Install", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
