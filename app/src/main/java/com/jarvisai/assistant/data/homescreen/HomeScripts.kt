package com.jarvisai.assistant.data.homescreen

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.example.BuildConfig
import com.jarvisai.assistant.data.run.RunManager
import com.jarvisai.assistant.terminal.LocalEnvironmentManager
import com.jarvisai.assistant.terminal.LocalTerminalBridge
import com.jarvisai.assistant.terminal.LocalTerminalManager
import com.jarvisai.assistant.terminal.chroot.ChrootManager
import com.jarvisai.assistant.terminal.chroot.ChrootSetup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class ShortcutScript(
    val id: String,
    val name: String,
    val path: String,
    val inTasksDir: Boolean,
    val inChroot: Boolean = false
)

/**
 * Discovers and executes user scripts in `~/.shortcuts` (interactive terminal scripts) and
 * `~/.shortcuts/tasks` (headless background tasks), matching Termux:Widget semantics across both
 * Termux rootfs and active Ubuntu chroot.
 */
object HomeScripts {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _scripts = MutableStateFlow<List<ShortcutScript>>(emptyList())
    val scripts: StateFlow<List<ShortcutScript>> = _scripts.asStateFlow()

    @Volatile
    private var lastScanMs = 0L

    fun shortcutsDir(context: Context): File =
        File(LocalEnvironmentManager.getHomeDir(context), ".shortcuts")

    fun tasksDir(context: Context): File = File(shortcutsDir(context), "tasks")

    fun ensureDirs(context: Context) {
        runCatching {
            shortcutsDir(context).mkdirs()
            tasksDir(context).mkdirs()
        }
    }

    fun listSync(context: Context): List<ShortcutScript> {
        val out = mutableListOf<ShortcutScript>()
        val root = shortcutsDir(context)
        val tasks = File(root, "tasks")

        fun scanDir(dir: File, inTasks: Boolean) {
            if (!dir.isDirectory) return
            dir.listFiles()
                ?.filter { it.isFile && !it.name.startsWith(".") }
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { file ->
                    out += ShortcutScript(
                        id = (if (inTasks) "task:" else "term:") + file.absolutePath,
                        name = file.name,
                        path = file.absolutePath,
                        inTasksDir = inTasks,
                        inChroot = false
                    )
                }
        }
        scanDir(root, inTasks = false)
        scanDir(tasks, inTasks = true)
        _scripts.value = out
        return out
    }

    suspend fun refresh(context: Context): List<ShortcutScript> {
        val local = listSync(context).toMutableList()
        if (BuildConfig.HAS_CHROOT) {
            val install = runCatching { ChrootManager.activeInstall(context) }.getOrNull()
            if (install != null) {
                val cmd = """
                    for d in "${"$"}HOME/.shortcuts" "${"$"}HOME/.shortcuts/tasks"; do
                      [ -d "${"$"}d" ] || continue
                      for f in "${"$"}d"/*; do
                        [ -f "${"$"}f" ] || continue
                        case "${"$"}f" in */.*) continue;; esac
                        printf '%s|%s\n' "${"$"}d" "${"$"}f"
                      done
                    done
                """.trimIndent()
                val res = runCatching { ChrootSetup.asUser(context, install, cmd, timeoutMs = 8_000L) }.getOrNull()
                if (res != null && res.ok) {
                    res.out.forEach { line ->
                        val parts = line.split('|', limit = 2)
                        if (parts.size == 2) {
                            val dir = parts[0]
                            val path = parts[1]
                            val name = path.substringAfterLast('/')
                            val inTasks = dir.endsWith("/tasks")
                            local += ShortcutScript(
                                id = "chroot:${install.name}:$path",
                                name = "$name (Ubuntu)",
                                path = path,
                                inTasksDir = inTasks,
                                inChroot = true
                            )
                        }
                    }
                }
            }
        }
        lastScanMs = System.currentTimeMillis()
        _scripts.value = local
        return local
    }

    fun run(context: Context, script: ShortcutScript, foregroundTerminal: Boolean = !script.inTasksDir) {
        if (foregroundTerminal) {
            val cmd = if (script.inChroot) {
                "sh '${sq(script.path)}' ; true"
            } else {
                "chmod +x '${sq(script.path)}' 2>/dev/null; '${sq(script.path)}'"
            }
            Handler(Looper.getMainLooper()).post {
                runCatching {
                    LocalTerminalManager.createNewSession(
                        context = context.applicationContext,
                        initialCommand = cmd,
                        sessionTitle = script.name
                    )
                    HomeRouter.post(HomeRoute.OpenScreen("terminal"))
                    HomeLinks.openTermuxActivity(context)
                }.onFailure {
                    runInBackground(context, script)
                }
            }
        } else {
            runInBackground(context, script)
        }
    }

    fun runByPath(context: Context, path: String, foregroundTerminal: Boolean? = null) {
        scope.launch {
            val all = if (System.currentTimeMillis() - lastScanMs > 10_000L) refresh(context) else _scripts.value
            val found = all.firstOrNull { it.path == path } ?: ShortcutScript(
                id = path,
                name = path.substringAfterLast('/').ifBlank { "Script" },
                path = path,
                inTasksDir = path.contains("/.shortcuts/tasks/"),
                inChroot = path.startsWith("/home/")
            )
            run(context, found, foregroundTerminal ?: !found.inTasksDir)
        }
    }

    fun runInBackground(context: Context, script: ShortcutScript, onResult: ((Boolean, String) -> Unit)? = null) {
        val app = context.applicationContext
        scope.launch {
            if (script.inChroot) {
                val install = runCatching { ChrootManager.activeInstall(app) }.getOrNull()
                if (install == null) {
                    val msg = "Ubuntu chroot is not active"
                    toast(app, msg)
                    onResult?.invoke(false, msg)
                    return@launch
                }
                val res = ChrootSetup.asUser(app, install, "chmod +x '${sq(script.path)}' 2>/dev/null; '${sq(script.path)}'")
                val output = (res.out + res.err).takeLast(4).joinToString("\n").ifBlank {
                    if (res.ok) "${script.name} finished" else "${script.name} failed (exit ${res.exitCode})"
                }
                toast(app, output)
                onResult?.invoke(res.ok, output)
            } else {
                val cmd = "chmod +x '${sq(script.path)}' 2>/dev/null; '${sq(script.path)}' 2>&1"
                val workDir = LocalEnvironmentManager.getHomeDir(app)
                val runId = RunManager.startRun(
                    context = app,
                    name = script.name,
                    command = cmd,
                    workingDir = workDir
                )
                toast(app, "Started ${script.name}")
                val res = LocalTerminalBridge.instance.executeCommand(cmd, workingDir = workDir.absolutePath)
                val ok = res.exitCode == 0
                val snippet = RunManager.runs.value.firstOrNull { it.id == runId }?.outputLines?.takeLast(4)?.joinToString("\n")
                    ?.ifBlank { null }
                    ?: res.output.trim().lines().takeLast(3).joinToString("\n").ifBlank {
                        if (ok) "${script.name} finished" else "${script.name} failed (exit ${res.exitCode})"
                    }
                onResult?.invoke(ok, snippet)
            }
        }
    }

    fun createSample(context: Context, name: String, content: String, inTasks: Boolean): Result<File> = runCatching {
        ensureDirs(context)
        val clean = name.replace('/', '_').replace('\u0000', '_').trim().ifBlank { "script.sh" }
        val target = File(if (inTasks) tasksDir(context) else shortcutsDir(context), clean)
        target.writeText(content)
        target.setExecutable(true, false)
        listSync(context)
        target
    }

    private fun sq(s: String): String = s.replace("'", "'\\''")

    private fun toast(context: Context, msg: String) {
        Handler(Looper.getMainLooper()).post {
            runCatching { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
        }
    }
}
