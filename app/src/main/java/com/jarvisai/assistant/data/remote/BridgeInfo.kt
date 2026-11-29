package com.jarvisai.assistant.data.remote

import android.content.Context
import android.widget.Toast
import com.example.BuildConfig
import com.jarvisai.assistant.agent.core.AgyBridgeService
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.terminal.LocalServerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

object BridgeInfo {
    data class AgyCli(val installed: Boolean, val path: String, val version: String)
    data class Job(val kind: String, val running: Boolean, val exitCode: Int?, val log: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    const val appVersion: String = BuildConfig.VERSION_NAME

    private val _version = MutableStateFlow<String?>(null)
    val version: StateFlow<String?> = _version.asStateFlow()

    private val _agyCli = MutableStateFlow<AgyCli?>(null)
    val agyCli: StateFlow<AgyCli?> = _agyCli.asStateFlow()

    private val _agyError = MutableStateFlow<String?>(null)
    val agyError: StateFlow<String?> = _agyError.asStateFlow()

    private val _job = MutableStateFlow<Job?>(null)
    val job: StateFlow<Job?> = _job.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private val _agyUpdatedTo = MutableStateFlow<String?>(null)
    val agyUpdatedTo: StateFlow<String?> = _agyUpdatedTo.asStateFlow()

    private val _snoozedFor = MutableStateFlow<String?>(null)
    val snoozedFor: StateFlow<String?> = _snoozedFor.asStateFlow()

    private fun base() = AuthPreferences.currentBridgeHttpUrl.trimEnd('/')

    fun reset() {
        _version.value = null
    }

    fun refreshVersion() {
        scope.launch {
            val v = runCatching {
                val req = Request.Builder().url("${base()}/api/health").get().build()
                AgyBridgeService.instance.fastClient.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) null
                    else JSONObject(r.body?.string().orEmpty()).optString("version").takeIf { it.isNotBlank() }
                }
            }.getOrNull()
            if (v != null) _version.value = v
        }
    }

    fun refreshVersionIfUnknown() {
        if (_version.value == null) refreshVersion()
    }

    private fun parseJob(o: JSONObject?): Job? = o?.let {
        Job(
            kind = it.optString("kind"),
            running = it.optBoolean("running"),
            exitCode = if (it.has("exit_code")) it.optInt("exit_code") else null,
            log = cleanAgyLog(it.optString("log"))
        )
    }

    private fun isAgyStartupLog(line: String) = line.trimStart().startsWith("ERROR: logging before google.Init")

    private fun cleanAgyLog(log: String): String =
        if (!log.contains("logging before google.Init")) log
        else log.lines().filterNot(::isAgyStartupLog).joinToString("\n")

    private val versionRe = Regex("""^v?\d+(\.\d+)+\S*$""")
    private fun agyVersionOf(raw: String): String =
        raw.lines().map { it.trim() }.firstOrNull { versionRe.matches(it) } ?: ""

    fun refreshAgyCli() {
        scope.launch {
            _checking.value = true
            try {
                val res = runCatching {
                    val req = Request.Builder().url("${base()}/api/agy/cli").get().build()
                    AgyBridgeService.instance.client.newCall(req).execute().use { r ->
                        when {
                            r.code == 404 -> error("The bridge does not support agy management.")
                            !r.isSuccessful -> error("The bridge answered HTTP ${r.code}")
                            else -> JSONObject(r.body?.string().orEmpty())
                        }
                    }
                }
                res.onSuccess { o ->
                    _agyCli.value = AgyCli(o.optBoolean("installed"), o.optString("path"), agyVersionOf(o.optString("version")))
                    _agyError.value = null
                    parseJob(o.optJSONObject("job"))?.let { if (_job.value?.running != true) _job.value = it }
                }.onFailure {
                    _agyError.value = "Cannot reach bridge: ${it.message ?: it.javaClass.simpleName}"
                }
            } finally {
                _checking.value = false
            }
        }
    }

    fun installAgy(onFinished: (Boolean) -> Unit = {}) = runAgyJob("install", onFinished)

    fun updateAgy(context: Context) {
        val app = context.applicationContext
        runAgyJob("update") { ok ->
            val to = _job.value?.log?.let { log ->
                Regex("""^Updated agy (\S+) -> (\S+)\.$""", RegexOption.MULTILINE).findAll(log).lastOrNull()?.groupValues?.get(2)
            }
            if (!ok || to == null) return@runAgyJob
            _agyUpdatedTo.value = to
            scope.launch(Dispatchers.Main) {
                Toast.makeText(app, "agy updated to $to. Restarting server...", Toast.LENGTH_SHORT).show()
            }
            LocalServerManager.restartServer(app)
        }
    }

    private fun runAgyJob(action: String, onFinished: (Boolean) -> Unit) {
        val label = action.replaceFirstChar { it.uppercase() }
        if (action == "update") _agyUpdatedTo.value = null
        scope.launch {
            val started = runCatching {
                val req = Request.Builder()
                    .url("${base()}/api/agy/cli/$action")
                    .post("{}".toRequestBody("application/json".toMediaType()))
                    .build()
                AgyBridgeService.instance.client.newCall(req).execute().use { r ->
                    if (r.code == 404) error("Bridge does not support agy $action")
                    JSONObject(r.body?.string().orEmpty())
                }
            }
            val o = started.getOrElse {
                _agyError.value = "$label failed to start: ${it.message}"
                return@launch
            }
            if (!o.optBoolean("success")) {
                _agyError.value = o.optString("error").ifBlank { "$label failed to start" }
                return@launch
            }
            _agyError.value = null
            _job.value = parseJob(o.optJSONObject("job"))
            while (true) {
                delay(1500)
                val snap = runCatching {
                    val req = Request.Builder().url("${base()}/api/agy/cli").get().build()
                    AgyBridgeService.instance.client.newCall(req).execute().use { r -> JSONObject(r.body?.string().orEmpty()) }
                }.getOrNull() ?: continue
                val j = parseJob(snap.optJSONObject("job")) ?: continue
                _job.value = j
                if (!j.running) {
                    _agyCli.value = AgyCli(snap.optBoolean("installed"), snap.optString("path"), agyVersionOf(snap.optString("version")))
                    onFinished(j.exitCode == 0)
                    break
                }
            }
        }
    }

    private const val LEGACY_VERSION = "2.0.0"

    fun compareBridgeToApp(bridge: String): Int {
        if (bridge == appVersion) return 0
        if (bridge == LEGACY_VERSION) return -1
        return compareVersions(bridge, appVersion)
    }

    fun compareVersions(a: String, b: String): Int {
        fun numbers(v: String) = v.split('.').map { part -> part.filter(Char::isDigit).toIntOrNull() ?: 0 }
        fun compare(x: List<Int>, y: List<Int>): Int {
            for (i in 0 until maxOf(x.size, y.size)) {
                val p = x.getOrElse(i) { 0 }
                val q = y.getOrElse(i) { 0 }
                if (p != q) return if (p < q) -1 else 1
            }
            return 0
        }
        val (aMain, aPre) = a.substringBefore('+').let { it.substringBefore('-') to it.substringAfter('-', "") }
        val (bMain, bPre) = b.substringBefore('+').let { it.substringBefore('-') to it.substringAfter('-', "") }
        compare(numbers(aMain), numbers(bMain)).let { if (it != 0) return it }
        return when {
            aPre == bPre -> 0
            aPre.isEmpty() -> 1
            bPre.isEmpty() -> -1
            else -> compare(numbers(aPre), numbers(bPre))
        }
    }

    fun snooze(bridgeVersion: String) {
        _snoozedFor.value = bridgeVersion
    }
}
