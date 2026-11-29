package com.jarvisai.assistant.data.daemon

import android.util.Log
import com.jarvisai.assistant.agent.core.AgyBridgeService
import com.jarvisai.assistant.data.preferences.AuthPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class GitFileStatus(
    val path: String,
    val oldPath: String? = null,
    val status: String,
    val staged: Boolean
)

data class GitStatusResponse(
    val isGitRepo: Boolean = true,
    val branch: String = "HEAD",
    val tracking: String? = null,
    val ahead: Int = 0,
    val behind: Int = 0,
    val unpushedCount: Int = 0,
    val stagedFiles: List<GitFileStatus> = emptyList(),
    val unstagedFiles: List<GitFileStatus> = emptyList(),
    val untrackedFiles: List<GitFileStatus> = emptyList(),
    val hasStash: Boolean = false,
    val error: String? = null
) {
    val totalChangesCount: Int
        get() = stagedFiles.size + unstagedFiles.size + untrackedFiles.size

    val hasChanges: Boolean
        get() = totalChangesCount > 0
}

data class GitBranchInfo(
    val name: String,
    val isCurrent: Boolean,
    val isRemote: Boolean
)

data class GitCommitLog(
    val hash: String,
    val shortHash: String,
    val author: String,
    val date: String,
    val message: String,
    val isUnpushed: Boolean = false
)

data class GitCommitFileChange(
    val path: String,
    val status: String
)

data class GitCommitDetails(
    val hash: String,
    val shortHash: String,
    val author: String,
    val date: String,
    val subject: String,
    val body: String,
    val changedFiles: List<GitCommitFileChange> = emptyList()
)

data class GitConfig(
    val userName: String = "",
    val userEmail: String = "",
    val pullRebase: String = "",
    val remoteUrl: String = ""
)

data class GitActionResult(
    val success: Boolean,
    val output: String = "",
    val error: String = ""
)

data class GitDiffResponse(
    val path: String,
    val staged: Boolean,
    val diff: String,
    val additions: Int,
    val deletions: Int
)

object GitApiClient {
    private const val TAG = "GitApiClient"
    var baseUrl: String
        get() = AuthPreferences.currentBridgeHttpUrl
        set(value) { AuthPreferences.currentBridgeHttpUrl = value }

    private val client: OkHttpClient get() = AgyBridgeService.instance.client
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    suspend fun getStatus(projectPath: String): GitStatusResponse? = withContext(Dispatchers.IO) {
        try {
            val enc = URLEncoder.encode(projectPath, "UTF-8")
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/git/status?project=$enc").get().build()
            client.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val json = JSONObject(response.body?.string() ?: return@withContext null)
                val ahead = json.optInt("ahead", 0)
                GitStatusResponse(
                    isGitRepo = json.optBoolean("isGitRepo", true),
                    branch = json.optString("branch", "HEAD"),
                    tracking = json.optString("tracking").takeIf { it.isNotBlank() },
                    ahead = ahead,
                    behind = json.optInt("behind", 0),
                    unpushedCount = json.optInt("unpushedCount", ahead),
                    stagedFiles = parseFileList(json.optJSONArray("stagedFiles"), staged = true),
                    unstagedFiles = parseFileList(json.optJSONArray("unstagedFiles"), staged = false),
                    untrackedFiles = parseFileList(json.optJSONArray("untrackedFiles"), staged = false),
                    hasStash = json.optBoolean("hasStash", false),
                    error = json.optString("error").takeIf { it.isNotBlank() }
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "getStatus failed: ${e.message}")
            null
        }
    }

    suspend fun initRepo(projectPath: String): GitActionResult = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("project", projectPath).toString()
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/git/init").post(payload.toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(req).execute().use { response ->
                val json = runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrDefault(JSONObject())
                GitActionResult(
                    success = response.isSuccessful && json.optBoolean("success", true),
                    output = json.optString("output", "Initialized Git repository"),
                    error = json.optString("error", "")
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "initRepo failed: ${e.message}")
            GitActionResult(success = false, error = e.message ?: "Git init failed")
        }
    }

    suspend fun getConfig(projectPath: String): GitConfig? = withContext(Dispatchers.IO) {
        try {
            val enc = URLEncoder.encode(projectPath, "UTF-8")
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/git/config?project=$enc").get().build()
            client.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val json = JSONObject(response.body?.string() ?: return@withContext null)
                GitConfig(
                    userName = json.optString("userName", ""),
                    userEmail = json.optString("userEmail", ""),
                    pullRebase = json.optString("pullRebase", ""),
                    remoteUrl = json.optString("remoteUrl", "")
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "getConfig failed: ${e.message}")
            null
        }
    }

    suspend fun setConfig(
        projectPath: String,
        userName: String? = null,
        userEmail: String? = null,
        pullRebase: String? = null,
        remoteUrl: String? = null,
        isGlobal: Boolean = false
    ): GitActionResult = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("project", projectPath)
                if (userName != null) put("userName", userName)
                if (userEmail != null) put("userEmail", userEmail)
                if (pullRebase != null) put("pullRebase", pullRebase)
                if (remoteUrl != null) put("remoteUrl", remoteUrl)
                put("isGlobal", isGlobal)
            }.toString()
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/git/config").post(payload.toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(req).execute().use { response ->
                val json = runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrDefault(JSONObject())
                GitActionResult(
                    success = response.isSuccessful && json.optBoolean("success", true),
                    output = json.optString("output", "Configuration updated"),
                    error = json.optString("error", "")
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "setConfig failed: ${e.message}")
            GitActionResult(success = false, error = e.message ?: "Failed to update config")
        }
    }

    private fun parseFileList(arr: JSONArray?, staged: Boolean): List<GitFileStatus> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                add(
                    GitFileStatus(
                        path = obj.getString("path"),
                        oldPath = obj.optString("oldPath").takeIf { it.isNotBlank() },
                        status = obj.getString("status"),
                        staged = staged
                    )
                )
            }
        }
    }

    suspend fun getBranches(projectPath: String): List<GitBranchInfo> = withContext(Dispatchers.IO) {
        try {
            val enc = URLEncoder.encode(projectPath, "UTF-8")
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/git/branches?project=$enc").get().build()
            client.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val arr = JSONObject(response.body?.string() ?: return@withContext emptyList()).optJSONArray("branches")
                    ?: return@withContext emptyList()
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        add(GitBranchInfo(obj.getString("name"), obj.optBoolean("isCurrent", false), obj.optBoolean("isRemote", false)))
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "getBranches failed: ${e.message}")
            emptyList()
        }
    }

    suspend fun checkoutBranch(projectPath: String, branch: String, create: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("project", projectPath).put("branch", branch).put("create", create).toString()
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/git/checkout").post(payload.toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(req).execute().use { response ->
                val json = runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrDefault(JSONObject())
                response.isSuccessful && json.optBoolean("success", false)
            }
        } catch (e: Exception) {
            Log.e(TAG, "checkoutBranch failed: ${e.message}")
            false
        }
    }

    suspend fun stage(projectPath: String, paths: List<String> = emptyList()): Boolean =
        postBool("/api/git/stage", JSONObject().put("project", projectPath).put("paths", JSONArray(paths)))

    suspend fun unstage(projectPath: String, paths: List<String> = emptyList()): Boolean =
        postBool("/api/git/unstage", JSONObject().put("project", projectPath).put("paths", JSONArray(paths)))

    suspend fun discard(projectPath: String, paths: List<String> = emptyList()): Boolean =
        postBool("/api/git/discard", JSONObject().put("project", projectPath).put("paths", JSONArray(paths)))

    suspend fun commit(projectPath: String, message: String): Boolean = commitDetailed(projectPath, message).success

    suspend fun commitDetailed(projectPath: String, message: String): GitActionResult = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("project", projectPath).put("message", message).toString()
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/git/commit").post(payload.toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(req).execute().use { response ->
                val json = runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrDefault(JSONObject())
                val ok = response.isSuccessful && json.optBoolean("success", false)
                GitActionResult(ok, json.optString("output", ""), json.optString("error", if (!ok) "Commit failed HTTP ${response.code}" else ""))
            }
        } catch (e: Exception) {
            Log.e(TAG, "commit failed: ${e.message}")
            GitActionResult(success = false, error = e.message ?: "Commit failed")
        }
    }

    suspend fun push(projectPath: String): Boolean = pushDetailed(projectPath).success

    suspend fun pushDetailed(projectPath: String): GitActionResult =
        postAction("/api/git/push", JSONObject().put("project", projectPath), "Push")

    suspend fun pull(projectPath: String): Boolean = pullDetailed(projectPath).success

    suspend fun pullDetailed(projectPath: String): GitActionResult =
        postAction("/api/git/pull", JSONObject().put("project", projectPath), "Pull")

    suspend fun stash(projectPath: String, message: String = ""): Boolean =
        postBool("/api/git/stash", JSONObject().put("project", projectPath).put("message", message))

    suspend fun stashPop(projectPath: String): Boolean =
        postBool("/api/git/stash/pop", JSONObject().put("project", projectPath))

    private suspend fun postBool(endpoint: String, payload: JSONObject): Boolean = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}$endpoint").post(payload.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(req).execute().use { response ->
                val json = runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrDefault(JSONObject())
                response.isSuccessful && json.optBoolean("success", false)
            }
        } catch (e: Exception) {
            Log.e(TAG, "$endpoint failed: ${e.message}")
            false
        }
    }

    private suspend fun postAction(endpoint: String, payload: JSONObject, verb: String): GitActionResult = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}$endpoint").post(payload.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(req).execute().use { response ->
                val json = runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrDefault(JSONObject())
                GitActionResult(
                    success = response.isSuccessful && json.optBoolean("success", true),
                    output = json.optString("output", ""),
                    error = json.optString("error", if (!response.isSuccessful) "$verb failed with code ${response.code}" else "")
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "$endpoint failed: ${e.message}")
            GitActionResult(success = false, error = e.message ?: "$verb failed")
        }
    }

    suspend fun getDiff(projectPath: String, filePath: String, staged: Boolean = false): GitDiffResponse? = withContext(Dispatchers.IO) {
        try {
            val encProj = URLEncoder.encode(projectPath, "UTF-8")
            val encFile = URLEncoder.encode(filePath, "UTF-8")
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/git/diff?project=$encProj&file=$encFile&staged=$staged").get().build()
            client.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val json = JSONObject(response.body?.string() ?: return@withContext null)
                GitDiffResponse(
                    path = json.optString("path", filePath),
                    staged = json.optBoolean("staged", staged),
                    diff = json.optString("diff", ""),
                    additions = json.optInt("additions", 0),
                    deletions = json.optInt("deletions", 0)
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "getDiff failed: ${e.message}")
            null
        }
    }

    suspend fun getLog(projectPath: String, limit: Int = 20, skip: Int = 0): List<GitCommitLog> = withContext(Dispatchers.IO) {
        try {
            val enc = URLEncoder.encode(projectPath, "UTF-8")
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/git/log?project=$enc&limit=$limit&skip=$skip").get().build()
            client.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val arr = JSONObject(response.body?.string() ?: return@withContext emptyList()).optJSONArray("commits")
                    ?: return@withContext emptyList()
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        add(GitCommitLog(obj.getString("hash"), obj.getString("shortHash"), obj.getString("author"), obj.getString("date"), obj.getString("message"), obj.optBoolean("isUnpushed", false)))
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "getLog failed: ${e.message}")
            emptyList()
        }
    }

    suspend fun getCommitDetails(projectPath: String, hash: String): GitCommitDetails? = withContext(Dispatchers.IO) {
        try {
            val encProj = URLEncoder.encode(projectPath, "UTF-8")
            val encHash = URLEncoder.encode(hash, "UTF-8")
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/git/commit/details?project=$encProj&hash=$encHash").get().build()
            client.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val json = JSONObject(response.body?.string() ?: return@withContext null)
                val filesArr = json.optJSONArray("changedFiles") ?: JSONArray()
                val changedFiles = buildList {
                    for (i in 0 until filesArr.length()) {
                        val fo = filesArr.getJSONObject(i)
                        add(GitCommitFileChange(fo.getString("path"), fo.optString("status", "M")))
                    }
                }
                GitCommitDetails(
                    hash = json.getString("hash"),
                    shortHash = json.optString("shortHash", hash.take(7)),
                    author = json.optString("author", ""),
                    date = json.optString("date", ""),
                    subject = json.optString("subject", ""),
                    body = json.optString("body", ""),
                    changedFiles = changedFiles
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "getCommitDetails failed: ${e.message}")
            null
        }
    }

    suspend fun getCommitFileDiff(projectPath: String, hash: String, filePath: String): String? = withContext(Dispatchers.IO) {
        try {
            val encProj = URLEncoder.encode(projectPath, "UTF-8")
            val encHash = URLEncoder.encode(hash, "UTF-8")
            val encFile = URLEncoder.encode(filePath, "UTF-8")
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/git/commit/diff?project=$encProj&hash=$encHash&file=$encFile").get().build()
            client.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                JSONObject(response.body?.string() ?: return@withContext null).optString("diff", "")
            }
        } catch (e: Exception) {
            Log.e(TAG, "getCommitFileDiff failed: ${e.message}")
            null
        }
    }

    suspend fun getCommitFileContent(projectPath: String, hash: String, filePath: String): String? = withContext(Dispatchers.IO) {
        try {
            val encProj = URLEncoder.encode(projectPath, "UTF-8")
            val encHash = URLEncoder.encode(hash, "UTF-8")
            val encFile = URLEncoder.encode(filePath, "UTF-8")
            val req = Request.Builder().url("${baseUrl.trimEnd('/')}/api/git/commit/content?project=$encProj&hash=$encHash&file=$encFile").get().build()
            client.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                JSONObject(response.body?.string() ?: return@withContext null).optString("content", "")
            }
        } catch (e: Exception) {
            Log.e(TAG, "getCommitFileContent failed: ${e.message}")
            null
        }
    }
}
