package com.jarvisai.assistant.data.daemon

import android.util.Log
import com.jarvisai.assistant.agent.Conversation
import com.jarvisai.assistant.agent.core.AgyBridgeService
import com.jarvisai.assistant.data.preferences.AuthPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class ProjectItem(
    val name: String,
    val path: String,
    val isCustom: Boolean = false
)

fun mergeProjects(
    conversations: List<Conversation> = emptyList(),
    daemonProjects: List<ProjectItem> = emptyList(),
    activeProject: ProjectItem? = null
): List<ProjectItem> {
    val list = mutableListOf<ProjectItem>()
    val seenPaths = mutableSetOf<String>()

    conversations.forEach { conv ->
        if (conv.workingDirectory.isNotBlank()) {
            val path = conv.workingDirectory.removePrefix("file://").trimEnd('/')
            if (path.isNotBlank() && seenPaths.add(path)) {
                val name = java.io.File(path).name.ifBlank { "Workspace" }
                list.add(ProjectItem(name = name, path = path, isCustom = false))
            }
        }
    }

    daemonProjects.forEach { proj ->
        if (proj.path.isNotBlank() && seenPaths.add(proj.path)) {
            list.add(proj)
        }
    }

    activeProject?.let {
        if (it.path.isNotBlank() && seenPaths.add(it.path)) {
            list.add(it)
        }
    }

    return list
}

data class FsItemNode(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long = 0,
    val modTime: Long = 0,
    val ext: String = ""
)

data class FileNode(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long = 0,
    val children: List<FileNode> = emptyList()
)

data class FileReadResult(
    val content: String,
    val category: String = "text",
    val mimeType: String = "text/plain"
)

sealed class FileReadOutcome {
    data class Ok(val result: FileReadResult, val size: Long) : FileReadOutcome()
    data class TooLarge(val size: Long, val category: String) : FileReadOutcome()
    data class Failed(val message: String) : FileReadOutcome()
}

sealed class TreeLevelResult {
    data class Listing(val entries: List<FileNode>, val etag: String?, val truncated: Boolean, val legacy: Boolean) : TreeLevelResult()
    object NotModified : TreeLevelResult()
    data class Failed(val message: String) : TreeLevelResult()
}

data class SearchMatch(
    val path: String,
    val lineNumber: Int,
    val lineText: String
)

data class FsBrowseResult(
    val currentPath: String = "",
    val parentPath: String = "",
    val homePath: String = "",
    val directories: List<ProjectItem> = emptyList(),
    val items: List<FsItemNode> = emptyList()
)

sealed class FileSaveResult {
    data class Success(val path: String, val hash: String) : FileSaveResult()
    data class Conflict(val diskHash: String, val diskContent: String, val message: String) : FileSaveResult()
    data class Error(val message: String) : FileSaveResult()
}

fun computeSha256(content: String): String {
    val md = java.security.MessageDigest.getInstance("SHA-256")
    val bytes = md.digest(content.toByteArray(Charsets.UTF_8))
    return bytes.joinToString("") { "%02x".format(it) }
}

object IdeApiClient {
    private const val TAG = "IdeApiClient"
    var baseUrl: String
        get() = AuthPreferences.currentBridgeHttpUrl
        set(value) { AuthPreferences.currentBridgeHttpUrl = value }

    val okHttpClient: OkHttpClient get() = AgyBridgeService.instance.client
    private val client: OkHttpClient get() = okHttpClient
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    const val READ_SAFETY_CAP_BYTES = 32L * 1024 * 1024

    private suspend fun <T> Call.executeCancellable(block: (Response) -> T): T = coroutineScope {
        val call = this@executeCancellable
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) call.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) { call.execute().use(block) }
        } finally {
            finished.set(true)
            canceller.cancel()
        }
    }

    private fun errorText(response: Response): String =
        runCatching { JSONObject(response.body?.string().orEmpty()).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "IDE bridge answered HTTP ${response.code}"

    suspend fun checkHealth(): Boolean = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url("${baseUrl.trimEnd('/')}/api/health").get().build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e(TAG, "checkHealth failed: ${e.message}")
            false
        }
    }

    suspend fun getProjects(): List<ProjectItem> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url("${baseUrl.trimEnd('/')}/api/projects").get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val bodyStr = response.body?.string() ?: return@withContext emptyList()
                val list = mutableListOf<ProjectItem>()
                val jsonArr = if (bodyStr.trim().startsWith("[")) {
                    JSONArray(bodyStr)
                } else {
                    JSONObject(bodyStr).optJSONArray("projects") ?: JSONArray()
                }
                for (i in 0 until jsonArr.length()) {
                    val obj = jsonArr.getJSONObject(i)
                    list.add(ProjectItem(obj.getString("name"), obj.getString("path"), obj.optBoolean("isCustom", false)))
                }
                list
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching projects", e)
            emptyList()
        }
    }

    suspend fun addSavedProject(path: String, name: String = ""): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("path", path).put("name", name).toString()
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/projects/add")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e(TAG, "addSavedProject failed: ${e.message}")
            false
        }
    }

    suspend fun removeSavedProject(path: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("path", path).toString()
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/projects/remove")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e(TAG, "removeSavedProject failed: ${e.message}")
            false
        }
    }

    suspend fun createProject(name: String, template: String, path: String? = null): ProjectItem? = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("name", name)
                put("template", template)
                if (!path.isNullOrBlank()) put("path", path)
            }.toString()
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/projects/create")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val obj = JSONObject(response.body?.string() ?: return@withContext null)
                ProjectItem(name = obj.getString("name"), path = obj.getString("path"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error creating project", e)
            null
        }
    }

    suspend fun browseDirectory(dir: String? = null): FsBrowseResult? = withContext(Dispatchers.IO) {
        try {
            val url = if (!dir.isNullOrBlank()) {
                "${baseUrl.trimEnd('/')}/api/fs/browse?dir=${URLEncoder.encode(dir, "UTF-8")}"
            } else {
                "${baseUrl.trimEnd('/')}/api/fs/browse"
            }
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val obj = JSONObject(response.body?.string() ?: return@withContext null)
                val dirsArr = obj.optJSONArray("directories") ?: JSONArray()
                val dirs = buildList {
                    for (i in 0 until dirsArr.length()) {
                        val d = dirsArr.getJSONObject(i)
                        add(ProjectItem(d.optString("name"), d.optString("path")))
                    }
                }
                val itemsArr = obj.optJSONArray("items") ?: JSONArray()
                val items = buildList {
                    for (i in 0 until itemsArr.length()) {
                        val itemObj = itemsArr.getJSONObject(i)
                        add(
                            FsItemNode(
                                name = itemObj.optString("name"),
                                path = itemObj.optString("path"),
                                isDir = itemObj.optBoolean("isDir"),
                                size = itemObj.optLong("size", 0),
                                modTime = itemObj.optLong("modTime", 0),
                                ext = itemObj.optString("ext", "")
                            )
                        )
                    }
                }
                FsBrowseResult(
                    currentPath = obj.optString("currentPath", ""),
                    parentPath = obj.optString("parentPath", ""),
                    homePath = obj.optString("homePath", ""),
                    directories = dirs,
                    items = items
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "browseDirectory failed: ${e.message}")
            null
        }
    }

    suspend fun createDirectory(path: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("path", path).toString()
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/fs/mkdir")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e(TAG, "createDirectory failed: ${e.message}")
            false
        }
    }

    suspend fun getFileTree(dir: String? = null): List<FileNode> = withContext(Dispatchers.IO) {
        try {
            val url = if (!dir.isNullOrBlank()) "${baseUrl.trimEnd('/')}/api/tree?dir=${URLEncoder.encode(dir, "UTF-8")}"
            else "${baseUrl.trimEnd('/')}/api/tree"
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                parseFileNodes(JSONArray(response.body?.string() ?: return@withContext emptyList()))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting file tree", e)
            emptyList()
        }
    }

    private fun parseFileNodes(array: JSONArray): List<FileNode> = buildList {
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val children = obj.optJSONArray("children")?.let(::parseFileNodes) ?: emptyList()
            add(FileNode(obj.getString("name"), obj.getString("path"), obj.getBoolean("isDir"), obj.optLong("size", 0), children))
        }
    }

    suspend fun listTreeLevel(dir: String, etag: String?): TreeLevelResult {
        val url = "${baseUrl.trimEnd('/')}/api/tree?depth=1&dir=${URLEncoder.encode(dir, "UTF-8")}"
        val request = Request.Builder().url(url).get().apply { if (!etag.isNullOrBlank()) header("If-None-Match", etag) }.build()
        return try {
            client.newCall(request).executeCancellable { response ->
                when {
                    response.code == 304 -> TreeLevelResult.NotModified
                    !response.isSuccessful -> TreeLevelResult.Failed(errorText(response))
                    else -> TreeLevelResult.Listing(
                        entries = parseFileNodes(JSONArray(response.body?.string().orEmpty())),
                        etag = response.header("ETag"),
                        truncated = response.header("X-Tree-Truncated") == "1",
                        legacy = response.header("X-Tree-Depth") != "1"
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Listing $dir failed: ${e.message}")
            TreeLevelResult.Failed("The IDE bridge is not reachable")
        }
    }

    suspend fun readFileLimited(path: String, maxBytes: Long): FileReadOutcome {
        val url = "${baseUrl.trimEnd('/')}/api/file/read?path=${URLEncoder.encode(path, "UTF-8")}&max=$maxBytes"
        return try {
            client.newCall(Request.Builder().url(url).get().build()).executeCancellable { response ->
                val category = response.header("X-File-Category")
                val declared = response.header("X-File-Size")?.toLongOrNull()
                val body = response.body
                when {
                    response.code == 413 -> FileReadOutcome.TooLarge(declared ?: -1, category.orEmpty())
                    !response.isSuccessful || body == null -> FileReadOutcome.Failed(errorText(response))
                    (declared ?: body.contentLength()) > maxBytes ->
                        FileReadOutcome.TooLarge(declared ?: body.contentLength(), category.orEmpty())
                    else -> {
                        val source = body.source()
                        if (source.request(maxBytes + 1)) {
                            FileReadOutcome.TooLarge(-1, category.orEmpty())
                        } else {
                            val bytes = source.readByteArray()
                            val text = String(bytes, body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
                            val cat = category ?: if (text.contains('\u0000')) "binary" else "text"
                            val mime = response.header("X-File-Mime") ?: response.header("Content-Type") ?: "text/plain"
                            FileReadOutcome.Ok(FileReadResult(content = text, category = cat, mimeType = mime), bytes.size.toLong())
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error reading file: $path", e)
            FileReadOutcome.Failed(e.message ?: "Read failed")
        }
    }

    suspend fun readFileDetailed(path: String): FileReadResult? =
        (readFileLimited(path, READ_SAFETY_CAP_BYTES) as? FileReadOutcome.Ok)?.result

    suspend fun readFile(path: String): String? = readFileDetailed(path)?.content

    suspend fun saveFileDetailed(
        path: String,
        content: String,
        expectedHash: String? = null,
        force: Boolean = false
    ): FileSaveResult = withContext(Dispatchers.IO) {
        try {
            val payload = buildJsonObject {
                put("path", JsonPrimitive(path))
                put("content", JsonPrimitive(content))
                if (!expectedHash.isNullOrBlank()) put("expectedHash", JsonPrimitive(expectedHash))
                if (force) put("force", JsonPrimitive(true))
            }.toString()
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/file/save")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                when {
                    response.code == 409 -> {
                        val json = runCatching { JSONObject(bodyStr) }.getOrDefault(JSONObject())
                        FileSaveResult.Conflict(
                            diskHash = json.optString("diskHash"),
                            diskContent = json.optString("diskContent"),
                            message = json.optString("message", "File on disk has been modified externally")
                        )
                    }
                    response.isSuccessful -> {
                        val json = runCatching { JSONObject(bodyStr) }.getOrDefault(JSONObject())
                        FileSaveResult.Success(path = path, hash = json.optString("hash").ifBlank { computeSha256(content) })
                    }
                    else -> FileSaveResult.Error("Save failed with HTTP ${response.code}: $bodyStr")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error saving file: $path", e)
            FileSaveResult.Error(e.message ?: "Network error saving file")
        }
    }

    suspend fun saveFile(
        path: String,
        content: String,
        expectedHash: String? = null,
        force: Boolean = false
    ): Boolean = saveFileDetailed(path, content, expectedHash, force) is FileSaveResult.Success

    suspend fun patchFile(path: String, startLine: Int, endLine: Int, replacement: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("path", path).put("startLine", startLine).put("endLine", endLine).put("replacement", replacement).toString()
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/file/patch").post(payload.toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e(TAG, "Error patching file: $path", e)
            false
        }
    }

    suspend fun createFileOrDir(path: String, isDir: Boolean): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("path", path).put("isDir", isDir).toString()
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/file/create").post(payload.toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun deleteFileOrDir(path: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("path", path).toString()
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/file/delete").post(payload.toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun renameFileOrDir(path: String, newPath: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("path", path).put("newPath", newPath).toString()
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/file/rename").post(payload.toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun copyFileOrDir(sourcePath: String, targetPath: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("sourcePath", sourcePath).put("targetPath", targetPath).toString()
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/file/copy").post(payload.toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e(TAG, "copyFileOrDir failed: ${e.message}")
            false
        }
    }

    suspend fun searchCode(query: String, dir: String? = null): List<SearchMatch> = withContext(Dispatchers.IO) {
        try {
            val encodedQ = URLEncoder.encode(query, "UTF-8")
            val url = if (!dir.isNullOrBlank()) {
                "${baseUrl.trimEnd('/')}/api/search?q=$encodedQ&dir=${URLEncoder.encode(dir, "UTF-8")}"
            } else {
                "${baseUrl.trimEnd('/')}/api/search?q=$encodedQ"
            }
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val array = JSONArray(response.body?.string() ?: return@withContext emptyList())
                buildList {
                    for (i in 0 until array.length()) {
                        val obj = array.getJSONObject(i)
                        add(SearchMatch(obj.getString("path"), obj.getInt("lineNumber"), obj.getString("lineText")))
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getMcpConfig(): String? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/mcp/config").get().build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string() ?: return@use null
                    if (body.trim().startsWith("{")) {
                        val obj = JSONObject(body)
                        if (obj.has("content")) return@withContext obj.getString("content")
                    }
                    return@withContext body
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "getMcpConfig failed: ${e.message}")
        }
        readFile("~/.gemini/config/mcp_config.json")
            ?: readFile("~/.gemini/agentra-antigravity/mcp_config.json")
    }

    suspend fun saveMcpConfig(content: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("content", content).toString()
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/mcp/config").post(payload.toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(req).execute().use { if (it.isSuccessful) return@withContext true }
        } catch (e: Exception) {
            Log.w(TAG, "saveMcpConfig failed: ${e.message}")
        }
        saveFile("~/.gemini/config/mcp_config.json", content) || saveFile("~/.gemini/agentra-antigravity/mcp_config.json", content)
    }
}
