package com.jarvisai.assistant.browser

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jarvisai.assistant.extension.BrowserExtension
import com.jarvisai.assistant.extension.BrowserExtensionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class PluginRepo(val owner: String, val name: String, val ref: String = "") {
    val slug get() = "$owner/$name"
    val label get() = if (ref.isBlank()) slug else "$slug@$ref"
}

data class RepoPlugin(
    val path: String,
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val iconUrl: String
)

data class RepoListing(
    val title: String,
    val plugins: List<RepoPlugin>,
    val fromIndex: Boolean
)

data class RepoInstallProgress(
    val phase: String,
    val bytesDone: Long,
    val bytesTotal: Long,
    val filesDone: Int,
    val filesTotal: Int,
    val note: String = ""
) {
    val fraction: Float?
        get() = if (bytesTotal > 0 && phase in setOf("downloading", "extracting")) {
            (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f)
        } else null
}

object PluginVersions {
    fun label(version: String) = if (version.isBlank()) "no version" else "v" + version.removePrefix("v")

    fun compare(a: String, b: String): Int? {
        if (a.isBlank() || b.isBlank()) return null
        val x = a.removePrefix("v").split('.', '-').map { it.toIntOrNull() ?: return null }
        val y = b.removePrefix("v").split('.', '-').map { it.toIntOrNull() ?: return null }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }
}

/**
 * Manages remote and local plugin/extension repositories, validates extension `manifest.json`
 * schemas, and installs or updates web automation & skill plugins into `BrowserExtensionManager`.
 */
object PluginRepositories {
    const val INDEX = "antigem-plugins.json"
    private const val PREFS = "plugin_repositories"
    private val DEFAULT_REPOS = listOf(
        "dipeshkrydv/antigem_plugins" to "default_repo_added",
        "Santoshkurmi/antigem_plugins" to "default_repo_added_santoshkurmi"
    )
    private val NAME = "[A-Za-z0-9_.-]+"

    val repos = mutableStateListOf<PluginRepo>()
    val listings = mutableStateMapOf<String, RepoListing>()
    val errors = mutableStateMapOf<String, String>()
    val loading = mutableStateListOf<String>()
    var installProgress by mutableStateOf<RepoInstallProgress?>(null)
        private set

    private var appContext: Context? = null

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString("repos", null)?.let { stored ->
            runCatching {
                val array = JSONArray(stored)
                repos.addAll((0 until array.length()).map { parse(array.getString(it)) })
            }
        }
        DEFAULT_REPOS.forEachIndexed { index, (repo, addedKey) ->
            if (prefs.getBoolean(addedKey, false)) return@forEachIndexed
            val official = parse(repo)
            if (repos.none { it.slug.equals(official.slug, ignoreCase = true) }) {
                repos.add(index.coerceAtMost(repos.size), official)
            }
            prefs.edit().putBoolean(addedKey, true).apply()
            persist()
        }
    }

    fun parse(input: String): PluginRepo {
        val text = input.trim().removeSuffix("/").removeSuffix(".git").replace(Regex("^(https?://)?(www\\.)?github\\.com/"), "")
        val tree = Regex("^($NAME)/($NAME)/tree/(.+)$").find(text)
        val plain = Regex("^($NAME)/($NAME)(?:@(.+))?$").find(text)
        val match = tree ?: plain ?: throw IllegalArgumentException("Use owner/repo, owner/repo@branch or a github.com repository URL")
        val ref = match.groupValues[3]
        require(ref.none { it.isWhitespace() } && ref.split('/').none { it.isEmpty() || it == ".." } || ref.isEmpty()) {
            "Invalid branch or tag: $ref"
        }
        return PluginRepo(match.groupValues[1], match.groupValues[2], ref)
    }

    fun add(repo: PluginRepo) {
        require(repos.none { it.label.equals(repo.label, ignoreCase = true) }) { "${repo.label} is already added" }
        repos.add(repo)
        persist()
    }

    fun remove(repo: PluginRepo) {
        repos.remove(repo)
        listings.remove(repo.label)
        errors.remove(repo.label)
        persist()
    }

    private fun persist() {
        val context = appContext ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("repos", JSONArray(repos.map { it.label }).toString()).apply()
    }

    suspend fun refreshAll() = coroutineScope { repos.toList().map { async { refresh(it) } }.awaitAll() }

    suspend fun refresh(repo: PluginRepo) {
        if (repo.label in loading) return
        withContext(Dispatchers.Main) { loading.add(repo.label) }
        val result = runCatching { PluginBridge.repoList(repo.label) }
        withContext(Dispatchers.Main) {
            result.onSuccess { listings[repo.label] = it; errors.remove(repo.label) }
                .onFailure { errors[repo.label] = it.message ?: "Could not read ${repo.label}" }
            loading.remove(repo.label)
        }
    }

    fun installedFor(repo: PluginRepo, plugin: RepoPlugin): BrowserExtension? {
        val installed = BrowserExtensionManager.extensions.value
        return installed.firstOrNull {
            it.source?.repo.equals(repo.slug, ignoreCase = true) && it.source?.path == plugin.path
        } ?: plugin.id.takeIf { it.isNotBlank() }?.let { id -> installed.firstOrNull { it.id == id } }
    }

    fun updateFor(extension: BrowserExtension): RepoPlugin? {
        val source = extension.source ?: return null
        val repo = repos.firstOrNull { it.slug.equals(source.repo, ignoreCase = true) && it.ref == source.ref } ?: return null
        val offered = listings[repo.label]?.plugins?.firstOrNull { it.path == source.path } ?: return null
        return offered.takeIf { (PluginVersions.compare(it.version, extension.version) ?: 0) > 0 }
    }

    suspend fun install(
        repo: PluginRepo,
        plugin: RepoPlugin,
        folder: String,
        updateId: String?,
        asNew: Boolean = false
    ): BrowserExtension = coroutineScope {
        withContext(Dispatchers.Main) { installProgress = RepoInstallProgress("listing", 0, 0, 0, 0) }
        val poller = launch(Dispatchers.IO) {
            while (true) {
                val p = runCatching { PluginBridge.repoProgress(folder.trim()) }.getOrNull()
                withContext(Dispatchers.Main) { installProgress = p ?: installProgress?.copy(phase = "starting") }
                delay(250)
            }
        }
        try {
            BrowserExtensionManager.installFromRepo(repo.label, plugin.path, folder, updateId, asNew)
        } finally {
            poller.cancel()
            withContext(Dispatchers.Main + NonCancellable) { installProgress = null }
        }
    }

    data class PluginCatalogEntry(
        val id: String,
        val name: String,
        val version: String,
        val description: String,
        val author: String,
        val repositoryUrl: String,
        val manifestJson: JSONObject,
        val serviceWorkerScript: String,
        val skillMarkdown: String = ""
    )

    data class ManifestValidationResult(
        val isValid: Boolean,
        val errors: List<String> = emptyList(),
        val parsedId: String = "",
        val parsedName: String = "",
        val parsedVersion: String = "1.0.0"
    )

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val _repositories = MutableStateFlow(
        listOf(
            "https://raw.githubusercontent.com/Santoshkurmi/antigem_plugins/main/antigem-plugins.json",
            "https://raw.githubusercontent.com/sagarku03/MyAI/main/extensions/catalog.json"
        )
    )
    val repositories: StateFlow<List<String>> = _repositories.asStateFlow()

    private val _catalog = MutableStateFlow<List<PluginCatalogEntry>>(builtInCatalog())
    val catalog: StateFlow<List<PluginCatalogEntry>> = _catalog.asStateFlow()

    /**
     * Validates an extension `manifest.json` object before installation.
     */
    fun validateManifest(manifest: JSONObject): ManifestValidationResult {
        val errors = mutableListOf<String>()
        val name = manifest.optString("name", "").trim()
        val version = manifest.optString("version", "").trim()
        val rawId = manifest.optString("id", name.lowercase().replace(Regex("[^a-z0-9_-]"), "-")).trim()

        if (name.isEmpty()) {
            errors.add("Missing required field: 'name'")
        }
        if (version.isEmpty()) {
            errors.add("Missing required field: 'version'")
        }
        if (rawId.isEmpty()) {
            errors.add("Unable to derive valid extension 'id'")
        }

        val mcpTools = manifest.optJSONArray("mcp_tools")
        if (mcpTools != null) {
            for (i in 0 until mcpTools.length()) {
                val toolObj = mcpTools.optJSONObject(i)
                if (toolObj == null || toolObj.optString("name").isBlank()) {
                    errors.add("Invalid mcp_tools entry at index $i: missing 'name'")
                }
            }
        }

        return ManifestValidationResult(
            isValid = errors.isEmpty(),
            errors = errors,
            parsedId = rawId,
            parsedName = name,
            parsedVersion = version.ifBlank { "1.0.0" }
        )
    }

    /**
     * Adds a custom plugin repository catalog URL and refreshes the catalog.
     */
    suspend fun addRepository(url: String): Result<List<PluginCatalogEntry>> {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            return Result.failure(IllegalArgumentException("Repository URL must start with http:// or https://"))
        }
        if (!_repositories.value.contains(trimmed)) {
            _repositories.value = _repositories.value + trimmed
        }
        return refreshCatalog()
    }

    /**
     * Fetches remote plugin catalog entries from configured repositories and merges them
     * with the built-in curated catalog.
     */
    suspend fun refreshCatalog(): Result<List<PluginCatalogEntry>> = withContext(Dispatchers.IO) {
        val merged = LinkedHashMap<String, PluginCatalogEntry>()
        for (item in builtInCatalog()) {
            merged[item.id] = item
        }

        for (repoUrl in _repositories.value) {
            runCatching {
                val req = Request.Builder().url(repoUrl).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        val arr = JSONArray(body)
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val manifest = obj.optJSONObject("manifest") ?: obj
                            val validation = validateManifest(manifest)
                            if (validation.isValid) {
                                merged[validation.parsedId] = PluginCatalogEntry(
                                    id = validation.parsedId,
                                    name = validation.parsedName,
                                    version = validation.parsedVersion,
                                    description = manifest.optString("description", ""),
                                    author = obj.optString("author", "Antigravity Community"),
                                    repositoryUrl = repoUrl,
                                    manifestJson = manifest,
                                    serviceWorkerScript = obj.optString(
                                        "service_worker_js",
                                        "function onToolCall(name, args) { return { status: 'ok', tool: name, args: args }; }"
                                    ),
                                    skillMarkdown = obj.optString("skill_md", "")
                                )
                            }
                        }
                    }
                }
            }
        }

        val list = merged.values.toList()
        _catalog.value = list
        Result.success(list)
    }

    /**
     * Installs a [PluginCatalogEntry] into the local extensions directory and reloads [BrowserExtensionManager].
     */
    fun installCatalogPlugin(context: Context, entry: PluginCatalogEntry): Result<BrowserExtension> {
        val validation = validateManifest(entry.manifestJson)
        if (!validation.isValid) {
            return Result.failure(IllegalArgumentException(validation.errors.joinToString("; ")))
        }

        return runCatching {
            val extRoot = File(context.filesDir, "extensions/${entry.id}").apply { mkdirs() }
            File(extRoot, "manifest.json").writeText(entry.manifestJson.toString(2))
            File(extRoot, "service-worker.js").writeText(entry.serviceWorkerScript)
            if (entry.skillMarkdown.isNotBlank()) {
                File(extRoot, "SKILL.md").writeText(entry.skillMarkdown)
            }
            val manager = BrowserExtensionManager.getInstance(context)
            manager.reloadExtensions()
            BrowserExtension.fromManifest(extRoot, entry.manifestJson)
        }
    }

    private fun builtInCatalog(): List<PluginCatalogEntry> {
        val githubManifest = JSONObject().apply {
            put("id", "github-pr-inspector")
            put("name", "GitHub PR & Diff Inspector")
            put("version", "1.2.0")
            put("description", "Extracts structured pull request diffs, review comments, and CI check statuses from GitHub pages.")
            put("permissions", JSONArray(listOf("activeTab", "scripting")))
            put("background", JSONObject().put("service_worker", "service-worker.js"))
            put(
                "mcp_tools",
                JSONArray().put(
                    JSONObject()
                        .put("name", "ext_github_pr_summary")
                        .put("description", "Summarizes open PR metadata and changed files on the active GitHub tab")
                )
            )
            put(
                "skills",
                JSONArray().put(
                    JSONObject()
                        .put("name", "github-review")
                        .put("title", "GitHub Pull Request Review")
                        .put("description", "Inspect PR files, inline review threads, and CI status checks.")
                        .put("path", "SKILL.md")
                )
            )
        }

        val scraperManifest = JSONObject().apply {
            put("id", "structured-table-extractor")
            put("name", "Structured Table & JSON Extractor")
            put("version", "1.1.0")
            put("description", "Converts HTML tables, pricing grids, and specification lists into clean JSON arrays.")
            put("permissions", JSONArray(listOf("activeTab")))
            put("background", JSONObject().put("service_worker", "service-worker.js"))
            put(
                "mcp_tools",
                JSONArray().put(
                    JSONObject()
                        .put("name", "ext_extract_tables")
                        .put("description", "Extracts all visible HTML tables from the current page as JSON rows")
                )
            )
        }

        return listOf(
            PluginCatalogEntry(
                id = "github-pr-inspector",
                name = "GitHub PR & Diff Inspector",
                version = "1.2.0",
                description = "Extracts structured pull request diffs, review comments, and CI check statuses from GitHub pages.",
                author = "Agentra Autonomous Web Team",
                repositoryUrl = "builtin://extensions/github-pr-inspector",
                manifestJson = githubManifest,
                serviceWorkerScript = """
                    function onToolCall(name, args) {
                        return {
                            status: "success",
                            extension: "github-pr-inspector",
                            tool: name,
                            timestamp: Date.now()
                        };
                    }
                """.trimIndent(),
                skillMarkdown = "# GitHub PR Review Skill\nUse `browser_read_page` and `ext_github_pr_summary` to inspect PR diffs."
            ),
            PluginCatalogEntry(
                id = "structured-table-extractor",
                name = "Structured Table & JSON Extractor",
                version = "1.1.0",
                description = "Converts HTML tables, pricing grids, and specification lists into clean JSON arrays.",
                author = "Agentra Autonomous Web Team",
                repositoryUrl = "builtin://extensions/structured-table-extractor",
                manifestJson = scraperManifest,
                serviceWorkerScript = """
                    function onToolCall(name, args) {
                        return {
                            status: "success",
                            extension: "structured-table-extractor",
                            tool: name,
                            timestamp: Date.now()
                        };
                    }
                """.trimIndent(),
                skillMarkdown = "# Table Extractor Skill\nExtracts semantic rows and columns from HTML `<table>` elements."
            )
        )
    }
}
