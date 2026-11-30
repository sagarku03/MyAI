package com.jarvisai.assistant.data.files

import android.util.Log
import com.jarvisai.assistant.data.daemon.IdeApiClient
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.data.remote.core.LocalDirectProxySelector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class ExplorerEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long = 0,
    val modTime: Long = 0,
    val ext: String = "",
    val hidden: Boolean = name.startsWith("."),
    val symlink: Boolean = false,
    val mode: String = "",
    val childCount: Int = 0
) {
    val kind: FileKind get() = if (isDir) FileKind.FOLDER else FileKinds.of(name)
}

data class ExplorerListing(
    val path: String,
    val parent: String,
    val home: String,
    val entries: List<ExplorerEntry>
)

data class ExplorerRoot(val name: String, val path: String, val kind: String, val total: Long, val free: Long)

data class ExplorerStat(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long,
    val modTime: Long,
    val mode: String,
    val modeOctal: String,
    val symlinkTarget: String,
    val mime: String,
    val readable: Boolean,
    val writable: Boolean,
    val executable: Boolean,
    val files: Int,
    val dirs: Int,
    val partial: Boolean,
    val category: String = "",
    val sniffedMime: String = ""
)

data class FsResult(val ok: Boolean, val path: String? = null, val error: String? = null, val failed: Int = 0, val count: Int = 0)

/**
 * Bridge-backed file explorer API (`/api/fs/roots`, `/api/fs/browse`, `/api/fs/stat`, `/api/fs/raw`)
 * so IDE, previews and file pickers work seamlessly across Termux, Linux Chroot, Server, and Connect to PC.
 */
object FileExplorerApi {
    private const val TAG = "FileExplorerApi"
    private val JSON = "application/json; charset=utf-8".toMediaType()

    private val base: String get() = AuthPreferences.currentBridgeHttpUrl.trimEnd('/')
    private val client: OkHttpClient get() = IdeApiClient.okHttpClient

    val transferClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxySelector(LocalDirectProxySelector)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.MINUTES)
            .writeTimeout(10, TimeUnit.MINUTES)
            .addInterceptor { chain ->
                val b = chain.request().newBuilder()
                val header = AuthPreferences.currentFramedHeader
                if (header.isNotBlank()) b.header(header, "true")
                AuthPreferences.edgeHeader()?.let { (n, v) -> b.header(n, v) }
                chain.proceed(b.build())
            }
            .build()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun rawUrl(path: String): String = "$base/api/fs/raw?path=${enc(path)}"

    fun isLocallyReadable(path: String): Boolean =
        !AuthPreferences.isRemoteEndpoint() && runCatching { File(path).let { it.isFile && it.canRead() } }.getOrDefault(false)

    private fun errorOf(code: Int, body: String?): String {
        val msg = runCatching { JSONObject(body ?: "").optString("error") }.getOrNull().orEmpty()
        return when {
            msg.isNotBlank() -> msg
            code == 404 -> "The IDE bridge endpoint was not found (restart bridge)."
            code == 401 -> "The IDE bridge refused the request (auth required)."
            else -> "Request failed ($code)"
        }
    }

    private suspend fun get(path: String, c: OkHttpClient = client): Pair<Int, JSONObject?> = withContext(Dispatchers.IO) {
        try {
            c.newCall(Request.Builder().url("$base$path").get().build()).execute().use { resp ->
                val raw = resp.body?.string()
                resp.code to (runCatching { JSONObject(raw ?: "") }.getOrNull() ?: JSONObject().put("error", errorOf(resp.code, raw)))
            }
        } catch (e: Exception) {
            Log.w(TAG, "GET $path failed: ${e.message}")
            0 to JSONObject().put("error", "IDE bridge is not reachable. Make sure it is running.")
        }
    }

    private suspend fun post(path: String, body: JSONObject): Pair<Int, JSONObject?> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("$base$path").post(body.toString().toRequestBody(JSON)).build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string()
                resp.code to (runCatching { JSONObject(raw ?: "") }.getOrNull() ?: JSONObject().put("error", errorOf(resp.code, raw)))
            }
        } catch (e: Exception) {
            Log.w(TAG, "POST $path failed: ${e.message}")
            0 to JSONObject().put("error", "IDE bridge is not reachable. Make sure it is running.")
        }
    }

    private fun JSONObject.err(code: Int) = optString("error").ifBlank { errorOf(code, null) }

    private fun parseEntry(o: JSONObject) = ExplorerEntry(
        name = o.optString("name"),
        path = o.optString("path"),
        isDir = o.optBoolean("isDir"),
        size = o.optLong("size"),
        modTime = o.optLong("modTime"),
        ext = o.optString("ext"),
        hidden = o.optBoolean("hidden", o.optString("name").startsWith(".")),
        symlink = o.optBoolean("symlink"),
        mode = o.optString("mode"),
        childCount = o.optInt("childCount")
    )

    suspend fun list(dir: String): Result<ExplorerListing> {
        val q = if (dir.isBlank()) "" else "?dir=${enc(dir)}"
        val (code, o) = get("/api/fs/browse$q")
        if (code != 200 || o == null || !o.has("currentPath")) {
            return Result.failure(Exception(o?.err(code) ?: "Cannot open folder"))
        }
        val arr = o.optJSONArray("items") ?: JSONArray()
        val entries = (0 until arr.length()).map { parseEntry(arr.getJSONObject(it)) }
        return Result.success(ExplorerListing(o.optString("currentPath"), o.optString("parentPath"), o.optString("homePath"), entries))
    }

    suspend fun roots(): Pair<String, List<ExplorerRoot>> {
        val (code, o) = get("/api/fs/roots")
        if (code != 200 || o == null) return "" to emptyList()
        val arr = o.optJSONArray("roots") ?: JSONArray()
        return o.optString("home") to (0 until arr.length()).map {
            val r = arr.getJSONObject(it)
            ExplorerRoot(r.optString("name"), r.optString("path"), r.optString("kind"), r.optLong("total"), r.optLong("free"))
        }
    }

    suspend fun stat(path: String): Result<ExplorerStat> {
        val (code, o) = get("/api/fs/stat?path=${enc(path)}")
        if (code != 200 || o == null || !o.optBoolean("success")) {
            return Result.failure(Exception(o?.err(code) ?: "Details unavailable"))
        }
        return Result.success(
            ExplorerStat(
                name = o.optString("name"),
                path = o.optString("path"),
                isDir = o.optBoolean("isDir"),
                size = o.optLong("size"),
                modTime = o.optLong("modTime"),
                mode = o.optString("mode"),
                modeOctal = o.optString("modeOctal"),
                symlinkTarget = o.optString("symlinkTarget"),
                mime = o.optString("mime"),
                readable = o.optBoolean("readable"),
                writable = o.optBoolean("writable"),
                executable = o.optBoolean("executable"),
                files = o.optInt("files"),
                dirs = o.optInt("dirs"),
                partial = o.optBoolean("partial"),
                category = o.optString("category"),
                sniffedMime = o.optString("sniffedMime")
            )
        )
    }

    suspend fun download(path: String, dest: File, onProgress: (Long, Long) -> Unit = { _, _ -> }): FsResult = withContext(Dispatchers.IO) {
        try {
            transferClient.newCall(Request.Builder().url(rawUrl(path)).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext FsResult(false, error = errorOf(resp.code, resp.body?.string()))
                val body = resp.body ?: return@withContext FsResult(false, error = "Empty response")
                val total = body.contentLength()
                dest.parentFile?.mkdirs()
                val tmp = File(dest.path + ".part")
                body.byteStream().use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            onProgress(done, total)
                        }
                    }
                }
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) return@withContext FsResult(false, error = "Could not save download")
                FsResult(true, dest.absolutePath)
            }
        } catch (e: Exception) {
            FsResult(false, error = e.message ?: "Download failed")
        }
    }
}
