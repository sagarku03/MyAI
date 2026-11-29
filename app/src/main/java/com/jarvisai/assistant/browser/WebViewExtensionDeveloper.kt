package com.jarvisai.assistant.browser

import android.content.Context
import com.jarvisai.assistant.extension.BrowserExtension
import com.jarvisai.assistant.extension.BrowserExtensionManager
import com.jarvisai.assistant.terminal.LocalEnvironmentManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The developer MCP is separate from each installed extension's normal MCP server. SDK docs and the
 * draft template come from the app's assets (`assets/extension-docs/`); draft files live in
 * `~/extension-projects` and go through [PluginBridge] when the Go bridge is reachable, with local
 * filesystem fallback so authoring, packaging, installing, testing and inspecting logs work offline too.
 */
object WebViewExtensionDeveloper {
    private const val DOCS = "extension-docs"
    private val draftsMutex = Mutex()
    private val manager get() = BrowserExtensionManager

    fun tools(context: Context): JSONArray =
        context.assets.open("$DOCS/developer-tools.json").bufferedReader().use { JSONArray(it.readText()) }

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            try {
                val value = callRaw(context, name, args)
                if (value.has("content") && value.optJSONArray("content") != null) value
                else response(value)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                response(JSONObject().put("error", error.message ?: error.javaClass.simpleName), failed = true)
            }
        }

    /**
     * Executes a `webview_extension_*` tool and returns the raw JSON payload (or MCP result JSONObject).
     */
    suspend fun callPayload(context: Context, name: String, args: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            try {
                callRaw(context, name, args)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                JSONObject().put("error", error.message ?: error.javaClass.simpleName)
            }
        }

    private suspend fun callRaw(context: Context, name: String, args: JSONObject): JSONObject {
        manager.init(context)
        return when (name) {
            "webview_extension_docs" -> docs(context, args)
            "webview_extension_list" -> list(context, args)
            "webview_extension_create" -> draftsMutex.withLock { create(context, args) }
            "webview_extension_read_file" -> draftsMutex.withLock { readFile(context, args) }
            "webview_extension_write_files" -> draftsMutex.withLock { writeFiles(context, args) }
            "webview_extension_package" -> draftsMutex.withLock { packageDraft(context, args) }
            "webview_extension_install" -> draftsMutex.withLock { install(args) }
            "webview_extension_set_enabled" -> {
                val id = args.getString("extension_id")
                val enabled = args.getBoolean("enabled")
                manager.setEnabled(id, enabled)
                metadata(id)
            }
            "webview_extension_reload" -> {
                val id = args.getString("extension_id")
                manager.reload(id)
                metadata(id)
            }
            "webview_extension_rename" -> {
                manager.renameFolder(args.getString("extension_id"), args.getString("folder_name"))
                    .toJsonObject()
                    .put("mcp_url", manager.mcpUrl(args.getString("extension_id")))
            }
            "webview_extension_test" -> {
                val id = args.getString("extension_id")
                val tool = args.optString("tool_name").takeIf { it.isNotBlank() }
                if (tool != null) {
                    return manager.callTool(id, tool, args.optJSONObject("arguments") ?: JSONObject())
                }
                JSONObject()
                    .put("extension_id", id)
                    .put("mcp_url", manager.mcpUrl(id))
                    .put("tools", manager.tools(id))
                    .put("tested", "Worker loaded and tools discovered; no tool was invoked")
            }
            "webview_extension_logs" -> {
                val limit = args.optInt("limit", 50)
                require(limit in 1..200) { "limit must be 1–200" }
                manager.getLogsPayload(args.optString("extension_id").ifBlank { null }, limit)
            }
            else -> error("Unknown extension developer tool: $name")
        }
    }

    private fun response(value: Any, failed: Boolean = false) = JSONObject().apply {
        if (failed) put("isError", true)
        put("content", JSONArray().put(JSONObject().put("type", "text").put("text", value.toString())))
    }

    private fun assetFiles(context: Context, path: String = ""): List<String> {
        val entries = context.assets.list(if (path.isEmpty()) DOCS else "$DOCS/$path").orEmpty()
        return entries.flatMap { child ->
            val name = if (path.isEmpty()) child else "$path/$child"
            if (context.assets.list("$DOCS/$name").orEmpty().isEmpty()) listOf(name) else assetFiles(context, name)
        }.sorted()
    }

    private fun page(text: String, args: JSONObject): JSONObject {
        val offset = args.optInt("offset", 0)
        val limit = args.optInt("limit", 16_000)
        require(offset >= 0 && limit in 1..40_000) { "offset must be non-negative and limit must be 1–40000 characters" }
        val end = minOf(text.length.toLong(), offset.toLong() + limit).toInt()
        return JSONObject()
            .put("content", if (offset >= text.length) "" else text.substring(offset, end))
            .put("offset", offset)
            .put("total_characters", text.length)
            .put("next_offset", if (end < text.length) end else JSONObject.NULL)
    }

    private fun docs(context: Context, args: JSONObject): JSONObject {
        val files = assetFiles(context)
        val result = JSONObject().put("files", JSONArray(files))
        if (args.optBoolean("list_only")) return result
        val path = args.optString("path", "README.md")
        require(path in files) { "Unknown SDK document. Use list_only=true to list available paths" }
        val text = context.assets.open("$DOCS/$path").bufferedReader().use { it.readText() }
        val content = page(text, args)
        content.keys().forEach { key -> result.put(key, content.get(key)) }
        return result.put("path", path)
    }

    private fun projectId(value: String): String {
        require(Regex("[A-Za-z0-9_-]{1,64}").matches(value)) {
            "project_id must contain 1–64 letters, numbers, underscores or hyphens"
        }
        return value
    }

    private fun projectsRoot(context: Context): File =
        File(LocalEnvironmentManager.getHomeDir(context), "extension-projects").apply { mkdirs() }

    private fun draftSrcDir(context: Context, id: String): File =
        File(File(projectsRoot(context), id), "src")

    private fun safeDraftFile(srcDir: File, relPath: String): File {
        val cleaned = relPath.trim().removePrefix("/")
        require(cleaned.isNotEmpty() && !cleaned.contains("..")) { "Invalid path: $relPath" }
        val canonicalBase = srcDir.canonicalFile
        val target = File(canonicalBase, cleaned).canonicalFile
        require(target.path.startsWith(canonicalBase.path + File.separator)) { "Path escapes project directory: $relPath" }
        return target
    }

    private suspend fun create(context: Context, args: JSONObject): JSONObject {
        val id = projectId(args.getString("project_id"))
        val name = args.getString("name").trim()
        require(name.isNotEmpty()) { "name is required" }
        val tool = projectId(args.optString("tool_name", "hello"))
        val manifest = context.assets.open("$DOCS/examples/hello-mcp/manifest.json").bufferedReader().use { JSONObject(it.readText()) }
        manifest.put("id", id).put("name", name).put("description", args.optString("description", "MCP extension for $name"))
        manifest.getJSONArray("mcp_tools").getJSONObject(0).put("name", tool)
        val worker = context.assets.open("$DOCS/examples/hello-mcp/worker.js").bufferedReader().use { it.readText() }
        val updatedWorker = worker.replace("message.tool !== 'hello'", "message.tool !== '$tool'")
        val files = JSONArray()
            .put(JSONObject().put("path", "manifest.json").put("content", manifest.toString(2)))
            .put(JSONObject().put("path", "worker.js").put("content", updatedWorker))

        val res = runCatching { PluginBridge.draftCreate(id, files) }.getOrElse {
            val src = draftSrcDir(context, id)
            require(!src.exists() || src.listFiles().isNullOrEmpty()) { "Draft project already exists: $id" }
            src.mkdirs()
            File(src, "manifest.json").writeText(manifest.toString(2))
            File(src, "worker.js").writeText(updatedWorker)
            JSONObject()
                .put("project_id", id)
                .put("dir", src.absolutePath)
                .put("files", JSONArray(listOf("manifest.json", "worker.js")))
        }
        return res.put(
            "next_steps",
            "Edit with webview_extension_write_files, then webview_extension_install(project_id). Read developer-mcp.md for the complete loop."
        )
    }

    private suspend fun readFile(context: Context, args: JSONObject): JSONObject {
        val id = projectId(args.getString("project_id"))
        val path = args.optString("path")
        val result = runCatching { PluginBridge.draftRead(id, path) }.getOrElse {
            val src = draftSrcDir(context, id)
            require(src.isDirectory) { "Draft project not found: $id" }
            if (path.isEmpty()) {
                val files = src.walkTopDown()
                    .filter { it.isFile }
                    .map { it.relativeTo(src).invariantSeparatorsPath }
                    .sorted()
                    .toList()
                return JSONObject().put("project_id", id).put("files", JSONArray(files))
            }
            val f = safeDraftFile(src, path)
            require(f.isFile) { "File not found: $path" }
            return page(f.readText(), args).put("path", path)
        }
        if (path.isEmpty()) return result
        return page(result.getString("content"), args).put("path", path)
    }

    private suspend fun writeFiles(context: Context, args: JSONObject): JSONObject {
        val id = projectId(args.getString("project_id"))
        val files = args.getJSONArray("files")
        return runCatching { PluginBridge.draftWrite(id, files) }.getOrElse {
            val src = draftSrcDir(context, id)
            require(src.isDirectory) { "Draft project not found: $id" }
            val written = JSONArray()
            for (i in 0 until files.length()) {
                val entry = files.getJSONObject(i)
                val rel = entry.getString("path")
                val target = safeDraftFile(src, rel)
                if (entry.optBoolean("delete", false)) {
                    target.delete()
                } else {
                    target.parentFile?.mkdirs()
                    target.writeText(entry.getString("content"))
                    written.put(rel)
                }
            }
            JSONObject().put("project_id", id).put("written", written)
        }
    }

    private suspend fun packageDraft(context: Context, args: JSONObject): JSONObject {
        val id = projectId(args.getString("project_id"))
        return runCatching { PluginBridge.draftPackage(id) }.getOrElse {
            val src = draftSrcDir(context, id)
            require(src.isDirectory && File(src, "manifest.json").isFile) { "Draft project missing manifest.json: $id" }
            val dist = File(File(projectsRoot(context), id), "dist").apply { mkdirs() }
            val outZip = File(dist, "$id.zip")
            ZipOutputStream(outZip.outputStream()).use { zos ->
                src.walkTopDown().filter { it.isFile }.forEach { file ->
                    val rel = file.relativeTo(src).invariantSeparatorsPath
                    zos.putNextEntry(ZipEntry(rel))
                    file.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
            JSONObject().put("project_id", id).put("zip_path", outZip.absolutePath).put("bytes", outZip.length())
        }
    }

    private fun metadata(id: String): JSONObject {
        val ext = manager.extensions.value.firstOrNull { it.id == id }
            ?: error("Installed extension not found: $id")
        return ext.toJsonObject().put("mcp_url", manager.mcpUrl(id))
    }

    private suspend fun list(context: Context, args: JSONObject): JSONObject {
        if (args.optBoolean("refresh")) manager.refreshExtensions() else manager.loadExtensions()
        val installed = manager.extensions.value
        val projects = runCatching { PluginBridge.draftProjects() }.getOrElse {
            projectsRoot(context).listFiles()?.filter { it.isDirectory && File(it, "src").isDirectory }?.map { it.name }?.sorted().orEmpty()
        }
        return JSONObject()
            .put("extensions", JSONArray().apply {
                installed.forEach { ext ->
                    put(
                        ext.toJsonObject()
                            .put("loaded", manager.isWorkerRunning(ext.id) || ext.isEnabled)
                            .put("mcp_url", manager.mcpUrl(ext.id))
                    )
                }
            })
            .put("projects", JSONArray(projects))
            .put("host_error", manager.lastError ?: JSONObject.NULL)
    }

    private suspend fun install(args: JSONObject): JSONObject {
        val id = args.optString("project_id").takeIf { it.isNotBlank() }?.let(::projectId)
        val path = args.optString("zip_path").takeIf { it.isNotBlank() }
        require((id == null) != (path == null)) { "Provide exactly one of project_id or zip_path" }
        manager.loadExtensions()
        val updateId = args.optString("extension_id").takeIf { it.isNotBlank() }
        val previous: BrowserExtension? = updateId?.let { target ->
            manager.extensions.value.firstOrNull { it.id == target } ?: error("Installed extension not found: $target")
        }
        val folder = previous?.folderName?.ifBlank { null }
            ?: args.optString("folder_name").ifBlank { id ?: path!!.substringAfterLast('/').substringBeforeLast('.') }
        val extension = manager.installDraft(id, path, folder, updateId)
        return extension.toJsonObject()
            .put("mcp_url", manager.mcpUrl(extension.id))
            .put("updated", previous != null)
            .put(
                "next_steps",
                "Use webview_extension_test(extension_id) to discover tools, then pass tool_name and arguments for a real test call."
            )
    }
}
