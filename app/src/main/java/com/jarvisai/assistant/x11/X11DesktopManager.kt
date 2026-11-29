package com.jarvisai.assistant.x11

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.example.BuildConfig
import com.jarvisai.assistant.adb.AdbConnectManager
import com.jarvisai.assistant.terminal.CommandExecutionResult
import com.jarvisai.assistant.terminal.LocalEnvironmentManager
import com.jarvisai.assistant.terminal.StorageSpace
import com.jarvisai.assistant.terminal.chroot.ChrootInstall
import com.jarvisai.assistant.terminal.chroot.ChrootManager
import com.jarvisai.assistant.terminal.chroot.ChrootSetup
import com.jarvisai.assistant.ui.updater.AppUpdateManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Manages the Termux:X11 display server, Linux desktop sessions (XFCE / LXQt),
 * X11 browsers (Chromium / Firefox), and Ubuntu chroot X11 socket sharing.
 */
object X11DesktopManager {
    private const val TAG = "X11Desktop"
    const val FORK_REPO = "Santoshkurmi/termux-x11"
    const val FORK_RELEASE_API = "https://api.github.com/repos/$FORK_REPO/releases/latest"
    const val FORK_RELEASES_PAGE = "https://github.com/$FORK_REPO/releases"
    const val FORK_APK_URL = "https://github.com/$FORK_REPO/releases/latest/download/termux-x11-shareduid-universal-debug.apk"
    const val X11_PACKAGE = "${BuildConfig.APPLICATION_ID}.x11"
    const val COMPANION_ANTIGEM = "antigem-termux-x11"
    const val COMPANION_OFFICIAL = "termux-x11-nightly"
    const val DISPLAY = ":0"
    const val LOG_FILE = "antigem-x11.log"

    private const val START_TIMEOUT_MS = 20_000L
    private const val SETTLE_MS = 3_500L
    private const val XTRADEB_KEY_FINGERPRINT = "5301FA4FD93244FBC6F6149982BB6851C14F1186"
    private const val KEEP_CONFIGS = "-o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold"
    private const val UPGRADE = "apt-get upgrade -y $KEEP_CONFIGS"

    private val FAILURE_LINE = Regex("(exited, status=|killed by signal|CANNOT LINK EXECUTABLE|XKB_CONFIG_ROOT is not set|Fatal server error)")

    enum class Desktop(
        val label: String,
        val packages: String,
        val sessionBinary: String,
        val startCommand: String
    ) {
        XFCE("XFCE", "xfce4 xfce4-terminal", "xfce4-session", "dbus-launch --exit-with-session startxfce4"),
        LXQT("LXQt", "lxqt qterminal", "lxqt-session", "dbus-launch --exit-with-session startlxqt")
    }

    enum class Browser(
        val label: String,
        val packageName: String,
        val binaryName: String
    ) {
        CHROMIUM("Chromium", "chromium", "chromium"),
        FIREFOX("Firefox", "firefox", "firefox")
    }

    enum class Task { APP, COMPANION, DESKTOP, START, BROWSER, CHILD_LIMIT }

    data class AppInfo(
        val versionName: String?,
        val sameProcess: Boolean,
        val antigemBuild: Boolean
    )

    data class State(
        val ready: Boolean = false,
        val bootstrapInstalled: Boolean = false,
        val chroot: Boolean = false,
        val app: AppInfo? = null,
        val companion: String? = null,
        val desktop: Desktop = Desktop.XFCE,
        val browser: Browser = Browser.CHROMIUM,
        val dbusInstalled: Boolean = false,
        val installedDesktops: Set<Desktop> = emptySet(),
        val installedBrowsers: Set<Browser> = emptySet(),
        val running: Boolean = false,
        val task: Task? = null,
        val logTask: Task? = null,
        val log: List<String> = emptyList(),
        val progress: String? = null,
        val message: String? = null,
        val isError: Boolean = false
    ) {
        val appOk: Boolean get() = app != null && (!app.antigemBuild || app.sameProcess) && (!chroot || app.sameProcess)
        val neededCompanion: String get() = if (app != null && !app.antigemBuild) COMPANION_OFFICIAL else COMPANION_ANTIGEM
        val companionOk: Boolean get() = companion == neededCompanion
        val desktopOk: Boolean get() = desktop in installedDesktops
        val canStart: Boolean get() = ready && bootstrapInstalled && appOk && (chroot || companionOk) && dbusInstalled && desktopOk
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .dns(AppUpdateManager.sharedResilientDns)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private lateinit var appContext: Context
    private var job: Job? = null

    fun init(context: Context) {
        if (!::appContext.isInitialized) appContext = context.applicationContext
        scope.launch { refreshNow() }
    }

    fun refresh() {
        if (!::appContext.isInitialized) return
        scope.launch { refreshNow() }
    }

    fun clearMessage() = _state.update { it.copy(message = null, isError = false) }
    private fun report(message: String, isError: Boolean = false) = _state.update { it.copy(message = message, isError = isError) }

    fun setDesktop(desktop: Desktop) = _state.update { it.copy(desktop = desktop) }
    fun setBrowser(browser: Browser) = _state.update { it.copy(browser = browser) }

    @Volatile
    private var stopRequested = false

    private val chroot: ChrootInstall? get() = ChrootSetup.install()

    private val x11Dir get() = File(appContext.filesDir, "x11")
    private val x11Tmp get() = File(x11Dir, "tmp")
    private val x11Sockets get() = File(x11Tmp, ".X11-unix")
    private val xkbDir get() = File(x11Dir, "xkb")

    private const val CHROOT_STATUS_MS = 15_000L
    @Volatile private var chrootStatus: Map<String, String>? = null
    @Volatile private var chrootStatusFor: String? = null
    @Volatile private var chrootStatusAt = 0L

    private suspend fun chrootStatus(install: ChrootInstall, force: Boolean): Map<String, String> {
        val fresh = chrootStatusFor == install.path && System.currentTimeMillis() - chrootStatusAt < CHROOT_STATUS_MS
        if (!force && fresh) chrootStatus?.let { return it }
        val names = (listOf("dbus-launch") + Desktop.entries.map { it.sessionBinary } + Browser.entries.map { it.binaryName }).distinct()
        val r = ChrootSetup.asRoot(
            appContext,
            install,
            "for b in ${names.joinToString(" ")}; do if command -v \$b >/dev/null 2>&1; then echo \$b=yes; else echo \$b=no; fi; done",
            timeoutMs = 30_000L
        )
        val status = r.out.mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        if (r.ok) {
            chrootStatus = status
            chrootStatusFor = install.path
            chrootStatusAt = System.currentTimeMillis()
        }
        return status
    }

    private suspend fun refreshNow(force: Boolean = false) {
        if (!::appContext.isInitialized) return
        val ctx = appContext
        val install = chroot
        if (install != null) {
            val status = chrootStatus(install, force)
            val running = xServerPids().isNotEmpty()
            val previous = _state.getAndUpdate {
                it.copy(
                    ready = true,
                    bootstrapInstalled = true,
                    chroot = true,
                    app = readAppInfo(ctx),
                    companion = null,
                    dbusInstalled = status["dbus-launch"] == "yes",
                    installedDesktops = Desktop.entries.filter { d -> status[d.sessionBinary] == "yes" }.toSet(),
                    installedBrowsers = Browser.entries.filter { b -> status[b.binaryName] == "yes" }.toSet(),
                    running = running
                )
            }
            if (previous.running && !running && !stopRequested && job?.isActive != true) reportStopped()
            return
        }
        val prefix = LocalEnvironmentManager.getPrefixDir(ctx)
        val bin = LocalEnvironmentManager.getBinDir(ctx)
        val dpkgInfo = File(prefix, "var/lib/dpkg/info")
        val companion = listOf(COMPANION_ANTIGEM, COMPANION_OFFICIAL).firstOrNull { File(dpkgInfo, "$it.list").exists() }
            ?.takeIf { File(bin, "termux-x11").exists() }
        val running = xServerPids().isNotEmpty()
        val previous = _state.getAndUpdate {
            it.copy(
                ready = true,
                bootstrapInstalled = LocalEnvironmentManager.isInstalled(ctx),
                chroot = false,
                app = readAppInfo(ctx),
                companion = companion,
                dbusInstalled = File(bin, "dbus-launch").exists(),
                installedDesktops = Desktop.entries.filter { d -> File(bin, d.sessionBinary).exists() }.toSet(),
                installedBrowsers = Browser.entries.filter { b -> File(bin, b.binaryName).exists() }.toSet(),
                running = running
            )
        }
        if (previous.running && !running && !stopRequested && job?.isActive != true) reportStopped()
    }

    private fun reportStopped() {
        val tail = xLogTail()
        val failed = tail.any { FAILURE_LINE.containsMatchIn(it) }
        _state.update {
            it.copy(
                logTask = Task.START,
                log = if (tail.isEmpty()) emptyList() else listOf("=== End of $LOG_FILE ===") + tail,
                message = if (failed) "The desktop stopped unexpectedly: ${reasonHint(tail)}" else "Desktop stopped.",
                isError = failed
            )
        }
    }

    private fun xLogTail(maxLines: Int = 20): List<String> {
        val file = if (chroot != null) File(x11Dir, LOG_FILE) else File(LocalEnvironmentManager.getTmpDir(appContext), LOG_FILE)
        val text = runCatching {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val from = (raf.length() - 16 * 1024).coerceAtLeast(0)
                val bytes = ByteArray((raf.length() - from).toInt())
                raf.seek(from)
                raf.readFully(bytes)
                String(bytes, Charsets.UTF_8).lines().let { if (from > 0) it.drop(1) else it }
            }
        }.getOrDefault(emptyList())
        return text.map { it.trimEnd() }.filter { it.isNotEmpty() }.takeLast(maxLines)
    }

    private fun reasonHint(tail: List<String>): String = when {
        tail.any { "CANNOT LINK EXECUTABLE" in it } ->
            "A binary could not load a shared library (try reinstalling the companion package or desktop)."
        tail.any { "XKB_CONFIG_ROOT is not set" in it } ->
            "Termux:X11 could not find XKB keyboard data."
        tail.isEmpty() -> "$LOG_FILE is empty."
        else -> "Check the end of $LOG_FILE above."
    }

    private fun readAppInfo(ctx: Context): AppInfo? {
        val pm = ctx.packageManager
        val info = try {
            pm.getPackageInfo(X11_PACKAGE, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        return AppInfo(
            versionName = info.versionName,
            sameProcess = info.applicationInfo?.uid == Process.myUid(),
            antigemBuild = pm.checkSignatures(ctx.packageName, X11_PACKAGE) == PackageManager.SIGNATURE_MATCH
        )
    }

    private fun xServerPids(): List<Int> = File("/proc").listFiles().orEmpty().mapNotNull { dir ->
        val pid = dir.name.toIntOrNull() ?: return@mapNotNull null
        val cmdline = runCatching { File(dir, "cmdline").readBytes() }.getOrNull() ?: return@mapNotNull null
        val argv0 = String(cmdline, Charsets.UTF_8).substringBefore('\u0000')
        pid.takeIf { argv0.startsWith("termux-x11 ") }
    }

    fun installApp() = runTask(Task.APP) {
        val url = latestForkApkUrl()
        appendLog("Downloading Termux:X11 build...")
        appendLog(url)
        val dir = File(appContext.cacheDir, "x11").apply { mkdirs() }
        val apk = File(dir, "termux-x11.apk")
        download(url, apk) { pct -> _state.update { it.copy(progress = "Downloading Termux:X11 ($pct)") } }
        appendLog("Downloaded ${apk.length() / 1024} KB")
        val opened = withContext(Dispatchers.Main) { AppUpdateManager().installApkWithStatus(appContext, apk) }
        if (opened) {
            appendLog("Opened Android package installer. Confirm install.")
        } else {
            report("Allow Agentra to install unknown apps, then tap Install again.", isError = true)
        }
    }

    fun uninstallApp(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_DELETE, Uri.parse("package:$X11_PACKAGE")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { report("Could not open uninstall dialog: ${it.message}", isError = true) }
    }

    fun installCompanion() = runTask(Task.COMPANION) {
        if (chroot != null) {
            appendLog("Not needed in Ubuntu chroot (X11 server runs from the app process).")
            return@runTask
        }
        val enableRepo = "apt-get update && apt-get install -y $KEEP_CONFIGS x11-repo && apt-get update"
        val deb = File(LocalEnvironmentManager.getTmpDir(appContext), "$COMPANION_ANTIGEM.deb")
        appendLog("Finding latest $COMPANION_ANTIGEM package...")
        val url = latestForkDebUrl()
        appendLog(url)
        download(url, deb) { pct -> _state.update { it.copy(progress = "Downloading $COMPANION_ANTIGEM ($pct)") } }
        appendLog("Downloaded ${deb.length() / 1024} KB")
        val command = "$enableRepo && apt-get install -y $KEEP_CONFIGS '${deb.absolutePath}'; s=\$?; rm -f '${deb.absolutePath}'; exit \$s"
        shellTask("Installing $COMPANION_ANTIGEM...", command, 1800)
    }

    private fun ubuntuPackages(desktop: Desktop): String = when (desktop) {
        Desktop.XFCE -> "xfce4 xfce4-terminal xfce4-notifyd"
        Desktop.LXQT -> "lxqt-core openbox qterminal"
    } + " dbus-x11 xkb-data x11-utils adwaita-icon-theme fonts-dejavu-core"

    fun installDesktop() = runTask(Task.DESKTOP) {
        val desktop = _state.value.desktop
        chroot?.let { install ->
            chrootTask(
                install,
                "Installing ${desktop.label} in Ubuntu chroot...",
                "export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y --no-install-recommends $KEEP_CONFIGS ${ubuntuPackages(desktop)}",
                asRoot = true,
                timeoutSeconds = 3600
            )
            xkbDir.deleteRecursively()
            return@runTask
        }
        shellTask(
            "Updating packages and installing ${desktop.label}...",
            "apt-get update && apt-get install -y $KEEP_CONFIGS x11-repo && apt-get update && " +
                "$UPGRADE && apt-get install -y $KEEP_CONFIGS dbus ${desktop.packages}",
            3600
        )
    }

    fun installBrowser() = runTask(Task.BROWSER) {
        val browser = _state.value.browser
        chroot?.let { install ->
            val ppa = "https://ppa.launchpadcontent.net/xtradeb/apps/ubuntu"
            val command = "export DEBIAN_FRONTEND=noninteractive; set -e; " +
                ". /etc/os-release; command -v curl >/dev/null || { apt-get update && apt-get install -y --no-install-recommends ca-certificates curl; }; " +
                "mkdir -p /etc/apt/keyrings; " +
                "curl -fsSL --retry 3 'https://keyserver.ubuntu.com/pks/lookup?op=get&options=mr&search=0x$XTRADEB_KEY_FINGERPRINT' -o /etc/apt/keyrings/xtradeb.asc.part; " +
                "mv -f /etc/apt/keyrings/xtradeb.asc.part /etc/apt/keyrings/xtradeb.asc; chmod 644 /etc/apt/keyrings/xtradeb.asc; " +
                "echo \"deb [signed-by=/etc/apt/keyrings/xtradeb.asc] $ppa \$VERSION_CODENAME main\" > /etc/apt/sources.list.d/xtradeb-apps.list; " +
                "printf 'Package: chromium* firefox*\\nPin: release o=LP-PPA-xtradeb-apps\\nPin-Priority: 1001\\n' > /etc/apt/preferences.d/antigem-xtradeb; " +
                "apt-get update && apt-get install -y $KEEP_CONFIGS ${browser.packageName}"
            chrootTask(install, "Installing ${browser.label} in Ubuntu chroot...", command, asRoot = true, timeoutSeconds = 3600)
            return@runTask
        }
        shellTask(
            "Updating packages and installing ${browser.label}...",
            "apt-get update && apt-get install -y $KEEP_CONFIGS tur-repo && apt-get update && " +
                "$UPGRADE && apt-get install -y $KEEP_CONFIGS ${browser.packageName}",
            3600
        )
    }

    fun start(context: Context) = runTask(Task.START) {
        chroot?.let { install ->
            if (startInChroot(install)) withContext(Dispatchers.Main) { open(context) }
            return@runTask
        }
        if (xServerPids().isEmpty()) {
            stopRequested = false
            val tmp = LocalEnvironmentManager.getTmpDir(appContext)
            File(tmp, ".X0-lock").delete()
            val socket = File(tmp, ".X11-unix/X0")
            socket.delete()
            val desktop = _state.value.desktop
            val log = File(tmp, LOG_FILE)
            _state.update { it.copy(progress = "Starting X11 server...") }
            val command = "nohup termux-x11 $DISPLAY -xstartup \"${desktop.startCommand}\" " +
                "> '${log.absolutePath}' 2>&1 < /dev/null &"
            appendLog("$ $command")
            shell(command, 30)

            val startedAt = System.currentTimeMillis()
            var seen = false
            var listening = false
            while (System.currentTimeMillis() - startedAt < START_TIMEOUT_MS) {
                delay(250)
                val alive = xServerPids().isNotEmpty()
                if (alive) seen = true
                if (alive && socket.exists()) {
                    listening = true
                    break
                }
                if (!alive && (seen || System.currentTimeMillis() - startedAt > 5_000)) break
            }
            if (!listening) {
                failStart(desktop, seen)
                return@runTask
            }
            appendLog("X server listening on display $DISPLAY")

            _state.update { it.copy(progress = "Starting ${desktop.label}...") }
            val settleUntil = System.currentTimeMillis() + SETTLE_MS
            while (System.currentTimeMillis() < settleUntil) {
                delay(250)
                if (xServerPids().isEmpty()) {
                    failStart(desktop, seen = true)
                    return@runTask
                }
            }
            appendLog("${desktop.label} running on display $DISPLAY")
        }
        refreshNow()
        withContext(Dispatchers.Main) { open(context) }
    }

    private suspend fun startInChroot(install: ChrootInstall): Boolean {
        val desktop = _state.value.desktop
        if (xServerPids().isEmpty()) {
            stopRequested = false
            if (!ensureXkb(install)) return false
            _state.update { it.copy(progress = "Starting X11 server...") }
            val apk = runCatching { appContext.packageManager.getApplicationInfo(X11_PACKAGE, 0).sourceDir }.getOrNull()
                ?: run { report("Termux:X11 is not installed.", isError = true); return false }
            x11Sockets.mkdirs()
            runCatching { Os.chmod(x11Tmp.absolutePath, "700".toInt(8)) }
            runCatching { Os.chmod(x11Sockets.absolutePath, "1777".toInt(8)) }
            File(x11Tmp, ".X0-lock").delete()
            val socket = File(x11Sockets, "X0")
            socket.delete()
            val log = File(x11Dir, LOG_FILE)
            val pb = ProcessBuilder(
                "/system/bin/setsid",
                "/system/bin/app_process",
                "-Xnoimage-dex2oat",
                "/",
                "--nice-name=termux-x11 $X11_PACKAGE $DISPLAY",
                "com.termux.x11.CmdEntryPoint",
                DISPLAY
            )
                .directory(x11Dir)
                .redirectErrorStream(true)
                .redirectOutput(log)
                .redirectInput(File("/dev/null"))
            pb.environment().apply {
                remove("LD_PRELOAD")
                remove("LD_LIBRARY_PATH")
                put("CLASSPATH", apk)
                put("TMPDIR", x11Tmp.absolutePath)
                put("XKB_CONFIG_ROOT", xkbDir.absolutePath)
            }
            appendLog("$ app_process ... com.termux.x11.CmdEntryPoint $DISPLAY (TMPDIR=${x11Tmp.absolutePath})")
            pb.start()
            val startedAt = System.currentTimeMillis()
            var listening = false
            while (System.currentTimeMillis() - startedAt < START_TIMEOUT_MS) {
                delay(250)
                if (xServerPids().isNotEmpty() && socket.exists()) {
                    listening = true
                    break
                }
                if (xServerPids().isEmpty() && System.currentTimeMillis() - startedAt > 5_000) break
            }
            if (!listening) {
                failStart(desktop, seen = xServerPids().isNotEmpty())
                return false
            }
            appendLog("X server listening on display $DISPLAY")
        }

        _state.update { it.copy(progress = "Sharing display socket with Ubuntu chroot...") }
        val bind = ChrootManager.runCtl(appContext, listOf("x11-bind", "--root", install.path, "--path", x11Sockets.absolutePath))
        if (!bind.ok) {
            report("Could not share X11 socket with chroot: ${bind.message()}", isError = true)
            return false
        }

        val session = desktop.sessionBinary
        if (!chrootSessionRunning(install, session)) {
            _state.update { it.copy(progress = "Starting ${desktop.label}...") }
            val command = "export DISPLAY=$DISPLAY; d=/tmp/runtime-\$(id -u); mkdir -p \$d && chmod 700 \$d; export XDG_RUNTIME_DIR=\$d; " +
                "mkdir -p ~/.cache; cd ~; setsid nohup ${desktop.startCommand} > ~/.cache/agentra-x11-session.log 2>&1 < /dev/null & echo started"
            val r = ChrootSetup.asUser(appContext, install, command, timeoutMs = 30_000L)
            if (!r.ok) {
                report("Could not start ${desktop.label} in chroot: ${r.message()}", isError = true)
                return false
            }
            delay(SETTLE_MS)
            if (!chrootSessionRunning(install, session)) {
                val tail = ChrootSetup.asUser(appContext, install, "tail -n 20 ~/.cache/agentra-x11-session.log 2>/dev/null").out
                if (tail.isNotEmpty()) {
                    appendLog("=== End of ~/.cache/agentra-x11-session.log ===")
                    tail.forEach(::appendLog)
                }
                report("${desktop.label} stopped right after starting inside chroot.", isError = true)
                return false
            }
        }
        appendLog("${desktop.label} running on display $DISPLAY")
        refreshNow(force = true)
        return true
    }

    private suspend fun chrootSessionRunning(install: ChrootInstall, session: String): Boolean {
        val r = ChrootSetup.asUser(
            appContext,
            install,
            "if command -v pgrep >/dev/null 2>&1; then pgrep -u \$(id -u) -x $session >/dev/null && echo yes || echo no; else echo yes; fi"
        )
        return r.out.lastOrNull()?.trim() == "yes"
    }

    private suspend fun ensureXkb(install: ChrootInstall): Boolean {
        if (File(xkbDir, "rules").isDirectory && File(xkbDir, "keycodes").isDirectory) return true
        _state.update { it.copy(progress = "Copying keyboard files from Ubuntu chroot...") }
        val staging = File(x11Dir, "xkb.new")
        staging.deleteRecursively()
        staging.mkdirs()
        val base = staging.canonicalPath + File.separator
        val r = ChrootManager.streamAsRoot(appContext, install, "[ -d /usr/share/X11/xkb ] || exit 3; exec tar -C /usr/share/X11 -cf - xkb") { input ->
            TarArchiveInputStream(input).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    val target = File(staging, entry.name)
                    if (!target.canonicalPath.startsWith(base) && target.canonicalPath != staging.canonicalPath) continue
                    when {
                        entry.isDirectory -> target.mkdirs()
                        entry.isSymbolicLink -> {
                            target.parentFile?.mkdirs()
                            runCatching { Os.symlink(entry.linkName, target.absolutePath) }
                        }
                        else -> {
                            target.parentFile?.mkdirs()
                            target.outputStream().use { tar.copyTo(it) }
                        }
                    }
                }
            }
        }
        val copied = File(staging, "xkb")
        if (!r.ok || !File(copied, "rules").isDirectory) {
            staging.deleteRecursively()
            report("Ubuntu chroot has no /usr/share/X11/xkb keyboard data (install xkb-data).", isError = true)
            return false
        }
        xkbDir.deleteRecursively()
        if (!copied.renameTo(xkbDir)) {
            report("Could not store XKB keyboard files.", isError = true)
            return false
        }
        staging.deleteRecursively()
        appendLog("Copied keyboard data from Ubuntu chroot.")
        return true
    }

    private suspend fun failStart(desktop: Desktop, seen: Boolean) {
        val tail = xLogTail()
        if (tail.isNotEmpty()) {
            appendLog("=== End of $LOG_FILE ===")
            tail.forEach(::appendLog)
        }
        val sessionEnded = tail.any { Regex("^\\d+ (exited, status=|killed by signal)").containsMatchIn(it) }
        val what = when {
            !seen -> "The X server did not start."
            sessionEnded -> "${desktop.label} stopped right after starting."
            else -> "The X server stopped right after starting."
        }
        refreshNow()
        report("$what ${reasonHint(tail)}", isError = true)
    }

    fun open(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(X11_PACKAGE)
        if (intent == null) {
            report("Termux:X11 is not installed.", isError = true)
            return
        }
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { report("Could not open Termux:X11: ${it.message}", isError = true) }
    }

    fun stop(context: Context) = scope.launch {
        stopRequested = true
        try {
            runCatching {
                context.sendBroadcast(Intent("com.termux.x11.ACTION_STOP").setPackage(X11_PACKAGE))
            }
            xServerPids().forEach { pid -> runCatching { Os.kill(pid, OsConstants.SIGTERM) } }
            for (attempt in 0 until 12) {
                if (xServerPids().isEmpty()) break
                delay(250)
            }
            xServerPids().forEach { pid -> runCatching { Os.kill(pid, OsConstants.SIGKILL) } }
            chroot?.let { install ->
                runCatching {
                    ChrootSetup.asUser(
                        appContext,
                        install,
                        "command -v pkill >/dev/null 2>&1 && pkill -u \$(id -u) -f 'dbus-launch --exit-with-session'; true",
                        timeoutMs = 20_000L
                    )
                }
            }
            refreshNow(force = true)
            report("Desktop stopped.")
        } finally {
            stopRequested = false
        }
    }

    fun disableChildProcessLimit(serial: String) = runTask(Task.CHILD_LIMIT) {
        val inner = "/system/bin/device_config set_sync_disabled_for_tests persistent; " +
            "/system/bin/device_config put activity_manager max_phantom_processes 2147483647; " +
            "/system/bin/settings put global settings_enable_monitor_phantom_procs false; " +
            "echo max_phantom_processes=\$(/system/bin/device_config get activity_manager max_phantom_processes); " +
            "echo settings_enable_monitor_phantom_procs=\$(/system/bin/settings get global settings_enable_monitor_phantom_procs)"
        val install = chroot
        if (install != null) {
            chrootTask(install, "Disabling phantom process limit via ADB...", "adb -s '$serial' shell '$inner'", asRoot = false, timeoutSeconds = 60)
        } else {
            shellTask("Disabling phantom process limit via ADB...", "adb -s '$serial' shell '$inner'", 60)
        }
    }

    private fun runTask(task: Task, block: suspend () -> Unit) {
        if (job?.isActive == true) return
        job = scope.launch {
            _state.update { it.copy(task = task, logTask = task, log = emptyList(), progress = null, message = null, isError = false) }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "$task failed", e)
                appendLog("Error: ${e.message ?: e.javaClass.simpleName}")
                report(e.message ?: "Task failed.", isError = true)
            } finally {
                withContext(NonCancellable) { runCatching { refreshNow(force = true) } }
                _state.update { it.copy(task = null, progress = null) }
            }
        }
    }

    private suspend fun shellTask(progress: String, command: String, timeoutSeconds: Long) {
        _state.update { it.copy(progress = progress) }
        appendLog("$ $command")
        val result = shell(command, timeoutSeconds) { line -> if (line.isNotBlank()) appendLog(line) }
        if (result.exitCode != 0) {
            report(
                if (ranOutOfSpace()) StorageSpace.outOfSpaceMessage()
                else "Command failed (exit ${result.exitCode}). Check log above.",
                isError = true
            )
        } else {
            appendLog("Done.")
        }
    }

    private suspend fun chrootTask(install: ChrootInstall, progress: String, command: String, asRoot: Boolean, timeoutSeconds: Long) {
        _state.update { it.copy(progress = progress) }
        appendLog("$ $command   (in Ubuntu chroot${if (asRoot) ", as root" else ""})")
        val onLine: (String) -> Unit = { line -> if (line.isNotBlank()) appendLog(line) }
        val wrapped = "( $command ) < /dev/null 2>&1"
        val r = if (asRoot) ChrootSetup.asRoot(appContext, install, wrapped, timeoutMs = timeoutSeconds * 1000, onLine = onLine)
        else ChrootSetup.asUser(appContext, install, wrapped, timeoutMs = timeoutSeconds * 1000, onLine = onLine)
        if (!r.ok) {
            report(
                if (ranOutOfSpace()) StorageSpace.outOfSpaceMessage()
                else "Command failed (exit ${r.exitCode}). Check log above.",
                isError = true
            )
        } else {
            appendLog("Done.")
        }
    }

    private fun ranOutOfSpace() = _state.value.log.takeLast(40).any(StorageSpace::isOutOfSpaceLine)

    private suspend fun shell(command: String, timeoutSeconds: Long, onLine: ((String) -> Unit)? = null): CommandExecutionResult =
        LocalEnvironmentManager.executeCommand(
            "( $command ) < /dev/null",
            appContext,
            timeoutSeconds = timeoutSeconds,
            customEnv = mapOf("DEBIAN_FRONTEND" to "noninteractive"),
            onOutputLine = onLine ?: {}
        )

    private fun appendLog(line: String) =
        _state.update { it.copy(log = (it.log + line).takeLast(400)) }

    private fun userAgent() = "Agentra/${BuildConfig.VERSION_NAME}"

    private suspend fun latestForkApkUrl(): String = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(FORK_RELEASE_API)
                .header("User-Agent", userAgent())
                .header("Accept", "application/vnd.github+json")
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@runCatching FORK_APK_URL
                val assets = JSONObject(response.body?.string().orEmpty()).optJSONArray("assets") ?: return@runCatching FORK_APK_URL
                (0 until assets.length()).map { assets.getJSONObject(it) }
                    .firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) }
                    ?.optString("browser_download_url")
                    ?.takeIf { it.isNotBlank() }
                    ?: FORK_APK_URL
            }
        }.getOrDefault(FORK_APK_URL)
    }

    private suspend fun latestForkDebUrl(): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(FORK_RELEASE_API)
            .header("User-Agent", userAgent())
            .header("Accept", "application/vnd.github+json")
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("Could not read latest release (HTTP ${response.code})")
            val assets = JSONObject(response.body?.string().orEmpty()).optJSONArray("assets")
                ?: throw IllegalStateException("Latest release has no asset files.")
            (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name").let { n -> n.startsWith(COMPANION_ANTIGEM) && n.endsWith("-all.deb") } }
                ?.optString("browser_download_url")
                ?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Latest release has no $COMPANION_ANTIGEM*-all.deb package.")
        }
    }

    private suspend fun download(url: String, target: File, onProgress: (String) -> Unit) = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("User-Agent", userAgent()).build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("Download failed (HTTP ${response.code})")
            val body = response.body ?: throw IllegalStateException("Download failed: empty response body.")
            val total = body.contentLength()
            target.parentFile?.mkdirs()
            val partial = File(target.parentFile, target.name + ".part")
            body.byteStream().use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else -1
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(if (pct >= 0) "$pct%" else "${done / 1024} KB")
                        }
                    }
                }
            }
            if (!partial.renameTo(target)) {
                partial.copyTo(target, overwrite = true)
                partial.delete()
            }
        }
    }
}
