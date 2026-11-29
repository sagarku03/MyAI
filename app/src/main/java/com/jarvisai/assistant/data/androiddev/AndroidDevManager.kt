package com.jarvisai.assistant.data.androiddev

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.jarvisai.assistant.browser.PluginRepositories
import com.jarvisai.assistant.browser.PluginVersions
import com.jarvisai.assistant.data.rea.ReaManager
import com.jarvisai.assistant.extension.BrowserExtensionManager
import com.jarvisai.assistant.terminal.CommandExecutionResult
import com.jarvisai.assistant.terminal.LocalEnvironmentManager
import com.jarvisai.assistant.terminal.LocalTerminalBridge
import com.jarvisai.assistant.terminal.StorageSpace
import com.jarvisai.assistant.terminal.TermuxRelocation
import com.jarvisai.assistant.terminal.chroot.ChrootInstall
import com.jarvisai.assistant.terminal.chroot.ChrootSetup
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Settings -> Android Development: provisions real on-device Android app build toolchains
 * (`android-setup.sh`, OpenJDK 21, Android SDK/Gradle, Flutter, React Native, NDK, `adev`, `adev-new`)
 * inside the Ubuntu proot-distro container (or rooted Ubuntu chroot when active).
 * Also maintains [ToolchainStatus] / [status] compatibility for the IDE's Android SDK dialog.
 */
object AndroidDevManager {
    private const val TAG = "AndroidDevManager"
    private const val PREFS = "android_dev_settings"

    const val DEFAULT_SOURCE = ReaManager.DEFAULT_SOURCE
    private const val SCRIPTS_PATH = "android-dev/skills/android-dev/scripts"
    const val PLUGIN_ID = "android-dev"
    const val CONTAINER = ReaManager.CONTAINER
    const val PROJECTS_DIR = "AndroidProjects"
    private val CHROOT_SHARE = ChrootSetup.shareDir("antigem-android")

    private const val JAVA_HOME = "usr/lib/jvm/java-21-openjdk-arm64"
    private const val SDK = "root/android-sdk"
    private const val PLATFORM = "android-36"

    enum class Framework(
        val key: String,
        val id: String,
        val displayName: String,
        val label: String,
        val description: String,
        val size: String
    ) {
        KOTLIN(
            key = "compose",
            id = "kotlin",
            displayName = "Kotlin & Jetpack Compose (Android SDK 36)",
            label = "Kotlin / Java / Compose",
            description = "Native Android apps with Gradle, Kotlin, OpenJDK 21 & Android SDK",
            size = "≈1.2 GB with Gradle cache"
        ),
        FLUTTER(
            key = "flutter",
            id = "flutter",
            displayName = "Flutter & Dart SDK",
            label = "Flutter",
            description = "Dart apps with Flutter stable channel & arm64 release compiler",
            size = "+≈1.6 GB"
        ),
        REACT_NATIVE(
            key = "rn",
            id = "react-native",
            displayName = "React Native & Expo",
            label = "React Native",
            description = "JavaScript / TypeScript apps with Node.js, NDK & CMake",
            size = "+≈1.8 GB (400 MB/arch)"
        )
    }

    enum class Component(
        val step: String,
        private val termuxLabel: String,
        private val termuxDescription: String,
        val size: String,
        private val chrootLabel: String? = null,
        private val chrootDescription: String? = null
    ) {
        CONTAINER(
            "container",
            "Ubuntu container",
            "proot-distro and an Ubuntu 24.04 container (~150 MB, shared with REA).",
            "≈150 MB",
            "Ubuntu chroot",
            "This phone's Ubuntu chroot — Android build tools install directly inside it."
        ),
        BASE("base", "Base tools", "curl, git, zip, unzip, xz-utils and python3.", "≈70 MB"),
        JAVA("java", "Java 21", "OpenJDK 21 headless for Gradle and Android CLI tools.", "≈290 MB"),
        SDK(
            "sdk",
            "Android SDK",
            "Android cmdline-tools, platform $PLATFORM, build-tools & aapt2.",
            "≈500 MB",
            chrootDescription = "Android cmdline-tools, platform $PLATFORM and native arm64 aapt2."
        ),
        LAUNCHER(
            "launcher",
            "adev commands",
            "`adev` and `adev-new` wrappers running inside the Ubuntu environment.",
            "<1 MB",
            chrootDescription = "`adev` and `adev-new` wrappers inside the Ubuntu chroot."
        ),
        FLUTTER("flutter", "Flutter", "Flutter stable cloned from GitHub + Dart SDK.", "≈1.5 GB"),
        FLUTTER_RELEASE(
            "flutter-release",
            "Flutter release builds",
            "Flutter arm64 release `gen_snapshot` runner with qemu-x86_64.",
            "≈110 MB",
            chrootDescription = "Flutter arm64 release `gen_snapshot` runner."
        ),
        NODE("node", "Node.js 24", "Installed via nvm (shared with REA).", "≈240 MB"),
        NDK("ndk", "C / C++ NDK", "Android NDK & CMake for JNI and React Native builds.", "≈1.5 GB"),
        ADB(
            "adb",
            "adb",
            "adb in the terminal to install built APKs directly.",
            "≈10 MB",
            "adb and fastboot",
            "Ubuntu's adb and fastboot inside the chroot."
        );

        val label: String get() = chrootLabel?.takeIf { ChrootSetup.install() != null } ?: termuxLabel
        val description: String get() = chrootDescription?.takeIf { ChrootSetup.install() != null } ?: termuxDescription

        val needs: List<Component>
            get() = when (this) {
                CONTAINER, ADB -> emptyList()
                BASE, JAVA -> listOf(CONTAINER)
                SDK -> listOf(CONTAINER, BASE, JAVA)
                LAUNCHER -> listOf(CONTAINER)
                FLUTTER -> listOf(CONTAINER, BASE, JAVA, SDK, LAUNCHER)
                FLUTTER_RELEASE -> listOf(CONTAINER, BASE, JAVA, SDK, LAUNCHER, FLUTTER)
                NODE -> listOf(CONTAINER, BASE)
                NDK -> listOf(CONTAINER, BASE, JAVA, SDK)
            }
    }

    data class ToolchainStatus(
        val isJava21Installed: Boolean = false,
        val isAndroidSdkInstalled: Boolean = false,
        val isGradleInstalled: Boolean = false,
        val isFlutterInstalled: Boolean = false,
        val isNodeInstalled: Boolean = false,
        val isAdevScriptsInstalled: Boolean = false,
        val sdkRootPath: String = "",
        val shareScriptsPath: String = ""
    )

    fun componentsFor(framework: Framework): List<Component> = when (framework) {
        Framework.KOTLIN -> listOf(Component.CONTAINER, Component.BASE, Component.JAVA, Component.SDK, Component.LAUNCHER)
        Framework.FLUTTER -> componentsFor(Framework.KOTLIN) + Component.FLUTTER + Component.FLUTTER_RELEASE
        Framework.REACT_NATIVE -> componentsFor(Framework.KOTLIN) + Component.NODE + Component.NDK
    }

    data class State(
        val ready: Boolean = false,
        val bootstrapInstalled: Boolean = false,
        val chroot: Boolean = false,
        val projectsDir: String? = null,
        val source: String = DEFAULT_SOURCE,
        val filesVersion: String? = null,
        val filesUpdate: String? = null,
        val installed: Set<Component> = emptySet(),
        val containerName: String? = null,
        val flutterVersion: String? = null,
        val nodeVersion: String? = null,
        val platforms: List<String> = emptyList(),
        val task: String? = null,
        val installing: Component? = null,
        val batch: List<Component> = emptyList(),
        val batchIndex: Int = 0,
        val progress: String? = null,
        val log: List<String> = emptyList(),
        val logTask: String? = null,
        val message: String? = null,
        val isError: Boolean = false,
        val testApks: Map<String, String> = emptyMap(),
        val pluginInstalled: Boolean = false,
        val pluginVersion: String? = null
    ) {
        val filesReady: Boolean get() = filesVersion != null
        val busy: Boolean get() = task != null
        fun ready(framework: Framework): Boolean = componentsFor(framework).all { it in installed }
        val anyReady: Boolean get() = Framework.entries.any { ready(it) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _status = MutableStateFlow(ToolchainStatus())
    val status: StateFlow<ToolchainStatus> = _status.asStateFlow()

    private lateinit var appContext: Context
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    private val prefs get() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val prefix get() = LocalEnvironmentManager.getPrefixDir(appContext)
    private val home get() = LocalEnvironmentManager.getHomeDir(appContext)
    private val shareDir get() = File(prefix, "share/antigem-android")
    private val pidFile get() = File(shareDir, ".task.pid")
    private fun rootfs() = File(prefix, "var/lib/proot-distro/containers/$CONTAINER/rootfs")
    val setupScriptPath: String get() = File(shareDir, "android-setup.sh").absolutePath
    val projectsPath: String get() = File(home, PROJECTS_DIR).absolutePath

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        _state.update { it.copy(source = prefs.getString("source", null) ?: DEFAULT_SOURCE) }
    }

    fun clearMessage() = _state.update { it.copy(message = null, isError = false) }
    private fun report(message: String, isError: Boolean = false) = _state.update { it.copy(message = message, isError = isError) }

    fun refresh(force: Boolean = false) = scope.launch { refreshNow(force) }

    private const val CHROOT_STATUS_MS = 15_000L
    @Volatile private var chrootStatus: Map<String, String>? = null
    @Volatile private var chrootStatusFor: String? = null
    @Volatile private var chrootStatusAt = 0L

    private suspend fun chrootStatus(install: ChrootInstall, force: Boolean): Map<String, String>? {
        val fresh = chrootStatusFor == install.path && System.currentTimeMillis() - chrootStatusAt < CHROOT_STATUS_MS
        if (!force && fresh) return chrootStatus
        var status = ChrootSetup.status(appContext, install, CHROOT_SHARE, "android-setup.sh")
        if (status == null && File(shareDir, "android-setup.sh").exists() && copyFilesToChroot(install)) {
            status = ChrootSetup.status(appContext, install, CHROOT_SHARE, "android-setup.sh")
        }
        chrootStatus = status
        chrootStatusFor = install.path
        chrootStatusAt = System.currentTimeMillis()
        return status
    }

    private suspend fun refreshChroot(install: ChrootInstall, force: Boolean) {
        val status = chrootStatus(install, force).orEmpty()
        val installed = buildSet {
            add(Component.CONTAINER)
            Component.entries.filter { status[it.step] == "yes" }.forEach { add(it) }
        }
        val filesVersion = runCatching { JSONObject(File(shareDir, "files.json").readText()).optString("version").ifBlank { null } }
            .getOrNull()?.takeIf { File(shareDir, "android-setup.sh").exists() }
        val testApks = Framework.entries.mapNotNull { f -> status["apk_${f.key}"]?.ifBlank { null }?.let { f.key to it } }.toMap()
        val plugin = BrowserExtensionManager.extensions.value.firstOrNull { it.id == PLUGIN_ID }
        _state.update {
            it.copy(
                ready = true,
                bootstrapInstalled = true,
                chroot = true,
                projectsDir = status["projects"]?.ifBlank { null },
                filesVersion = filesVersion,
                filesUpdate = it.filesUpdate?.takeIf { v -> v != filesVersion },
                installed = installed,
                containerName = status["os"]?.ifBlank { null } ?: install.name,
                flutterVersion = status["flutter_version"]?.ifBlank { null },
                nodeVersion = status["node_version"]?.ifBlank { null },
                platforms = status["platforms"].orEmpty().split(' ').filter { p -> p.isNotBlank() }.sorted(),
                testApks = testApks,
                pluginInstalled = plugin != null,
                pluginVersion = plugin?.version
            )
        }
        syncLegacyStatus()
    }

    private fun filesSupportChroot(): Boolean = runCatching {
        val arr = JSONObject(File(shareDir, "files.json").readText()).optJSONArray("files")
        (0 until (arr?.length() ?: 0)).any { arr!!.getString(it) == "adev-chroot" }
    }.getOrDefault(false)

    private fun chrootFilesError(): String {
        val v = runCatching { JSONObject(File(shareDir, "files.json").readText()).optString("version") }.getOrNull()?.ifBlank { null }
        return "Downloaded setup files (v${v ?: "unknown"}) don't support chroot mode yet. Download newer setup files first."
    }

    private suspend fun copyFilesToChroot(install: ChrootInstall): Boolean {
        if (!filesSupportChroot()) return false
        val names = runCatching {
            val arr = JSONObject(File(shareDir, "files.json").readText()).optJSONArray("files")
            (0 until (arr?.length() ?: 0)).map { arr!!.getString(it) }
        }.getOrDefault(emptyList()).filter { Regex("[A-Za-z0-9._-]+").matches(it) } + "files.json"
        val r = ChrootSetup.copyIn(appContext, install, shareDir, names.distinct(), CHROOT_SHARE) { name -> !name.endsWith(".json") }
        if (!r.ok) Log.w(TAG, "copying setup files into chroot: ${r.message()}")
        return r.ok
    }

    private suspend fun refreshNow(force: Boolean = false) {
        if (!::appContext.isInitialized) return
        val ctx = appContext
        ChrootSetup.install()?.let { refreshChroot(it, force); return }
        val root = rootfs()
        val bin = File(prefix, "bin")
        val sdk = File(root, SDK)
        val installed = buildSet {
            if (File(root, "usr/bin/apt-get").exists()) add(Component.CONTAINER)
            if (File(root, "usr/bin/git").exists() && File(root, "usr/bin/zip").exists() && File(root, "usr/bin/objcopy").exists()) {
                add(Component.BASE)
            }
            if (File(root, "$JAVA_HOME/bin/javac").exists()) add(Component.JAVA)
            if (File(sdk, "cmdline-tools/latest/lib/sdkmanager-classpath.jar").exists() &&
                File(sdk, "platforms/$PLATFORM").isDirectory &&
                File(bin, "aapt2").exists()
            ) add(Component.SDK)
            if (File(bin, "adev").exists() && File(shareDir, "adev-new").exists()) add(Component.LAUNCHER)
            if (File(root, "root/tools/flutter/bin/cache/dart-sdk/bin/dart").exists()) add(Component.FLUTTER)
            if (File(root, "root/tools/flutter/bin/cache/artifacts/engine/android-arm64-release/linux-arm64/gen_snapshot").exists() &&
                File(bin, "qemu-x86_64").exists()
            ) add(Component.FLUTTER_RELEASE)
            if (File(root, "root/tools/node/bin/node").exists()) add(Component.NODE)
            if (File(sdk, "ndk-arm64.txt").exists() && File(root, "usr/bin/cmake").exists()) add(Component.NDK)
            if (File(bin, "adb").exists()) add(Component.ADB)
        }
        val flutterVersion = runCatching {
            JSONObject(File(root, "root/tools/flutter/bin/cache/flutter.version.json").readText()).optString("frameworkVersion").ifBlank { null }
        }.getOrNull()
        val nodeVersion = runCatching { File(root, "root/tools/node").canonicalFile.name }.getOrNull()?.takeIf { it.startsWith("v") }
        val filesVersion = runCatching { JSONObject(File(shareDir, "files.json").readText()).optString("version").ifBlank { null } }
            .getOrNull()?.takeIf { File(shareDir, "android-setup.sh").exists() }
        val testApks = Framework.entries.mapNotNull { f -> testApk(f)?.takeIf { File(it).exists() }?.let { f.key to it } }.toMap()
        val plugin = BrowserExtensionManager.extensions.value.firstOrNull { it.id == PLUGIN_ID }
        _state.update {
            it.copy(
                ready = true,
                bootstrapInstalled = LocalEnvironmentManager.isInstalled(ctx),
                chroot = false,
                projectsDir = projectsPath,
                filesVersion = filesVersion,
                filesUpdate = it.filesUpdate?.takeIf { v -> v != filesVersion },
                installed = installed,
                containerName = runCatching {
                    File(root, "etc/os-release").readLines().firstOrNull { l -> l.startsWith("PRETTY_NAME=") }
                        ?.substringAfter('=')?.trim('"')
                }.getOrNull(),
                flutterVersion = flutterVersion,
                nodeVersion = nodeVersion,
                platforms = File(sdk, "platforms").list()?.sorted().orEmpty(),
                testApks = testApks,
                pluginInstalled = plugin != null,
                pluginVersion = plugin?.version
            )
        }
        syncLegacyStatus()
    }

    private fun syncLegacyStatus() {
        val s = _state.value
        val bin = File(prefix, "bin")
        val sdkRoot = if (s.chroot) "/opt/antigem/android-sdk" else File(rootfs(), SDK).absolutePath
        _status.value = ToolchainStatus(
            isJava21Installed = Component.JAVA in s.installed || File(bin, "java").exists(),
            isAndroidSdkInstalled = Component.SDK in s.installed || File(bin, "aapt2").exists(),
            isGradleInstalled = Component.SDK in s.installed || File(bin, "gradle").exists(),
            isFlutterInstalled = Component.FLUTTER in s.installed || File(bin, "flutter").exists(),
            isNodeInstalled = Component.NODE in s.installed || (File(bin, "node").exists() && File(bin, "npx").exists()),
            isAdevScriptsInstalled = Component.LAUNCHER in s.installed || File(bin, "adev").exists(),
            sdkRootPath = sdkRoot,
            shareScriptsPath = shareDir.absolutePath
        )
    }

    fun testApk(framework: Framework): String? {
        val dir = File(home, "$PROJECTS_DIR/hello-${framework.key}")
        return when (framework) {
            Framework.KOTLIN -> File(dir, "app/build/outputs/apk/debug/app-debug.apk")
            Framework.FLUTTER -> File(dir, "build/app/outputs/flutter-apk/app-debug.apk")
            Framework.REACT_NATIVE -> File(dir, "android/app/build/outputs/apk/debug/app-debug.apk")
        }.absolutePath
    }

    // ---------------- setup files ----------------

    fun setSource(source: String) {
        val value = source.trim().ifBlank { DEFAULT_SOURCE }
        val parsed = PluginRepositories.parse(value)
        val label = if (parsed.ref.isBlank()) "${parsed.slug}@main" else parsed.label
        prefs.edit().putString("source", label).apply()
        _state.update { it.copy(source = label, filesUpdate = null) }
    }

    private fun rawUrl(file: String): String {
        val repo = PluginRepositories.parse(_state.value.source)
        val ref = repo.ref.ifBlank { "main" }
        return "https://raw.githubusercontent.com/${repo.slug}/$ref/$SCRIPTS_PATH/$file"
    }

    fun downloadSetupFiles() = runTask("files") { fetchSetupFiles() }

    private suspend fun fetchSetupFiles() {
        _state.update { it.copy(progress = "Reading setup file list...") }
        val listUrl = rawUrl("files.json")
        appendLog("Source: ${_state.value.source}")
        appendLog(listUrl)
        val index = JSONObject(httpGet(listUrl))
        val version = index.optString("version").ifBlank { throw IllegalStateException("files.json has no version") }
        val files = index.optJSONArray("files") ?: throw IllegalStateException("files.json lists no files")
        shareDir.mkdirs()
        for (i in 0 until files.length()) {
            val name = files.getString(i)
            require(Regex("[A-Za-z0-9._-]+").matches(name)) { "Bad file name in files.json: $name" }
            _state.update { it.copy(progress = "Downloading $name (${i + 1}/${files.length()})...") }
            val target = File(shareDir, name)
            val partial = File(shareDir, "$name.part")
            partial.writeText(httpGet(rawUrl(name)))
            if (!partial.renameTo(target)) {
                partial.copyTo(target, overwrite = true)
                partial.delete()
            }
            if (!name.endsWith(".json")) runCatching { Os.chmod(target.absolutePath, 493) }
            appendLog("✓ $name")
        }
        File(shareDir, "files.json").writeText(index.toString(1))
        relocateSetupFiles()
        appendLog("Setup files v$version ready in ${shareDir.absolutePath}")
        ChrootSetup.install()?.let { install ->
            if (!filesSupportChroot()) throw IllegalStateException(chrootFilesError())
            if (!copyFilesToChroot(install)) throw IllegalStateException("Could not copy setup files into Ubuntu chroot")
            appendLog("Copied setup files into Ubuntu chroot ($CHROOT_SHARE)")
        }
        _state.update { it.copy(filesUpdate = null) }
        if (Component.LAUNCHER in _state.value.installed) shellTask("Updating adev commands...", "launcher", 600)
    }

    fun checkForUpdate() = scope.launch {
        runCatching { JSONObject(httpGet(rawUrl("files.json"))).optString("version") }
            .onSuccess { remote ->
                val local = _state.value.filesVersion
                val newer = remote.isNotBlank() && (local == null || (PluginVersions.compare(remote, local) ?: 0) > 0)
                _state.update { it.copy(filesUpdate = remote.takeIf { newer }) }
            }
            .onFailure { Log.w(TAG, "update check failed: ${it.message}") }
    }

    // ---------------- install ----------------

    fun plan(wanted: Collection<Component>, reinstall: Boolean = false): List<Component> {
        val installed = _state.value.installed
        val result = mutableSetOf<Component>()
        for (c in wanted) {
            c.needs.filter { it !in installed }.forEach { result.add(it) }
            if (reinstall || c !in installed) result.add(c)
        }
        return result.sortedBy { it.ordinal }
    }

    fun install(component: Component) = installAll(plan(listOf(component), reinstall = true), single = component)

    fun installAll(components: List<Component>, single: Component? = null) {
        if (components.isEmpty()) {
            report("Everything selected is already installed.")
            return
        }
        runTask(single?.step ?: "batch") {
            val chroot = ChrootSetup.install()
            val needed = components.sumOf { if (chroot != null && it == Component.CONTAINER) 0L else StorageSpace.parseSize(it.size) }
            StorageSpace.shortage(
                chroot?.let { File(it.path) } ?: appContext.filesDir,
                needed + StorageSpace.MARGIN_BYTES,
                if (components.size == 1) components[0].label else "these ${components.size} parts"
            )?.let {
                report(it, isError = true)
                return@runTask
            }
            if (!_state.value.filesReady) fetchSetupFiles()
            _state.update { it.copy(batch = components, batchIndex = 0) }
            for ((i, c) in components.withIndex()) {
                _state.update { it.copy(installing = c, batchIndex = i) }
                val label = if (components.size > 1) "${i + 1}/${components.size}: ${c.label}" else c.label
                if (!shellTask("$label...", c.step, 3600)) return@runTask
                refreshNow(force = true)
            }
            report(
                if (components.size == 1) "${components[0].label} installed."
                else "Installed ${components.size} components."
            )
        }
    }

    fun testBuild(framework: Framework) = runTask("test-${framework.key}") {
        if (shellTask("Building ${framework.label} hello-world...", "test ${framework.key}", 3600)) {
            refreshNow(force = true)
            report("${framework.label} works — APK built at ${_state.value.testApks[framework.key] ?: testApk(framework)}")
        }
    }

    fun installApk(path: String) {
        val chroot = ChrootSetup.install()
        if (chroot != null) {
            scope.launch {
                val dest = File(appContext.cacheDir, "chroot-apk/${File(path).name}").apply { parentFile?.mkdirs() }
                val quoted = "'" + path.replace("'", "'\\''") + "'"
                val r = ChrootSetup.streamAsRoot(appContext, chroot, "exec cat -- $quoted") { input ->
                    dest.outputStream().use { input.copyTo(it) }
                }
                if (!r.ok || !dest.isFile) {
                    report("Could not copy APK out of chroot (${r.message()})", isError = true)
                    return@launch
                }
                withContext(Dispatchers.Main) { openInstaller(dest.absolutePath) }
            }
            return
        }
        openInstaller(path)
    }

    private fun openInstaller(path: String) {
        val ctx = appContext
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ctx.packageManager.canRequestPackageInstalls()) {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                report("Allow Agentra to install unknown apps, then tap Install again.")
                return
            }
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", File(path))
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { report("Could not open installer: ${it.message}", isError = true) }
    }

    fun stop() {
        val chroot = ChrootSetup.install()
        if (chroot != null) {
            scope.launch { ChrootSetup.stopScript(appContext, chroot, CHROOT_SHARE) }
        } else {
            val pid = runCatching { pidFile.readText().trim().toInt() }.getOrNull()
            if (pid != null) scope.launch { killTree(pid) }
        }
        job?.cancel()
        report("Stopped — run the step again to continue.", isError = true)
    }

    fun runDoctor() = runTask("doctor") { shellTask("Checking installed tools...", "doctor", 300) }

    fun cleanCache() = runTask("clean-cache") {
        if (shellTask("Cleaning Gradle caches...", "clean-cache", 600)) report("Gradle caches cleared.")
    }

    fun uninstallFlutter() = runTask("uninstall-flutter") {
        if (shellTask("Removing Flutter...", "uninstall-flutter", 600)) report("Flutter removed.")
    }

    fun uninstall() = runTask("uninstall") {
        if (shellTask("Removing Android SDK & tools...", "uninstall", 900)) report("Removed Android SDK, Flutter, Gradle & NDK.")
    }

    fun installSkillPlugin() = runTask("plugin") {
        PluginRepositories.init(appContext)
        val wanted = PluginRepositories.parse(_state.value.source)
        _state.update { it.copy(progress = "Adding ${wanted.label} to plugin repositories...") }
        val repo = PluginRepositories.repos.firstOrNull { it.slug.equals(wanted.slug, ignoreCase = true) }
            ?: withContext(Dispatchers.Main) {
                val plain = if (wanted.ref == "main") wanted.copy(ref = "") else wanted
                PluginRepositories.add(plain)
                plain
            }
        appendLog("Repository: ${repo.label}")
        _state.update { it.copy(progress = "Reading ${repo.label}...") }
        PluginRepositories.refresh(repo)
        val listing = PluginRepositories.listings[repo.label]
            ?: throw IllegalStateException(PluginRepositories.errors[repo.label] ?: "Could not read ${repo.label}")
        val plugin = listing.plugins.firstOrNull { it.id == PLUGIN_ID || it.path.substringAfterLast('/') == PLUGIN_ID }
            ?: throw IllegalStateException("${repo.label} has no android-dev plugin")
        val existing = PluginRepositories.installedFor(repo, plugin)
        _state.update { it.copy(progress = "Installing Android Dev skill v${plugin.version}...") }
        val result = PluginRepositories.install(repo, plugin, existing?.folderName?.ifBlank { PLUGIN_ID } ?: PLUGIN_ID, existing?.id)
        appendLog("✓ ${result.name} ${result.version} in ${result.dirPath}")
        report("Android Development skill v${result.version} installed.")
    }

    // ---------------- IDE AndroidSdkBuilderDialog compatibility APIs ----------------

    suspend fun refreshStatus(context: Context): ToolchainStatus = withContext(Dispatchers.IO) {
        init(context)
        refreshNow(force = false)
        _status.value
    }

    suspend fun installFramework(
        context: Context,
        framework: Framework,
        onLogLine: (String) -> Unit = {}
    ): Result<CommandExecutionResult> = withContext(Dispatchers.IO) {
        init(context)
        val started = System.currentTimeMillis()
        runCatching {
            if (!File(shareDir, "android-setup.sh").exists()) {
                fetchSetupFilesForStreaming(onLogLine)
            }
            val missing = plan(componentsFor(framework))
            if (missing.isEmpty()) {
                onLogLine("✓ ${framework.displayName} is already ready.")
            } else {
                for (comp in missing) {
                    onLogLine("Installing ${comp.label} (${comp.step})...")
                    val ok = shellTaskStreaming(comp.step, 3600, onLogLine)
                    if (!ok) throw IllegalStateException("Step '${comp.step}' failed.")
                }
            }
            refreshNow(force = true)
            val dur = System.currentTimeMillis() - started
            CommandExecutionResult(0, "${framework.displayName} ready", dur)
        }.onFailure { err ->
            onLogLine("✗ ${err.message ?: "Installation failed"}")
        }
    }

    suspend fun createProject(
        context: Context,
        framework: Framework,
        projectName: String,
        packageName: String = "com.example.myaiapp",
        workingDir: String? = null,
        onLogLine: (String) -> Unit = {}
    ): Result<CommandExecutionResult> = withContext(Dispatchers.IO) {
        init(context)
        LocalTerminalBridge.instance.init(context)
        val safeName = projectName.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val safePkg = packageName.trim().replace(Regex("[^a-zA-Z0-9_.]"), "")
        val targetBase = workingDir ?: projectsPath
        val cmd = "mkdir -p '$targetBase' && adev-new ${framework.key} '$targetBase/$safeName' '$safePkg'"
        val res = LocalTerminalBridge.instance.executeStreamingCommand(
            command = cmd,
            workingDir = targetBase,
            timeoutMs = 300_000L,
            onLine = onLogLine
        )
        if (res.exitCode == 0) Result.success(res) else Result.failure(IllegalStateException(res.output))
    }

    suspend fun runAdevCommand(
        context: Context,
        subcommand: String = "build",
        projectDir: String,
        onLogLine: (String) -> Unit = {}
    ): Result<CommandExecutionResult> = withContext(Dispatchers.IO) {
        init(context)
        LocalTerminalBridge.instance.init(context)
        val expanded = when (subcommand.trim()) {
            "build" -> "./gradlew assembleDebug"
            else -> subcommand
        }
        val res = LocalTerminalBridge.instance.executeStreamingCommand(
            command = "adev $expanded",
            workingDir = projectDir,
            timeoutMs = 600_000L,
            onLine = onLogLine
        )
        if (res.exitCode == 0) Result.success(res) else Result.failure(IllegalStateException(res.output))
    }

    private suspend fun fetchSetupFilesForStreaming(onLogLine: (String) -> Unit) {
        val listUrl = rawUrl("files.json")
        onLogLine("Fetching setup scripts from ${_state.value.source}...")
        val index = JSONObject(httpGet(listUrl))
        val files = index.optJSONArray("files") ?: throw IllegalStateException("files.json lists no files")
        shareDir.mkdirs()
        for (i in 0 until files.length()) {
            val name = files.getString(i)
            require(Regex("[A-Za-z0-9._-]+").matches(name)) { "Bad file name: $name" }
            val target = File(shareDir, name)
            target.writeText(httpGet(rawUrl(name)))
            if (!name.endsWith(".json")) runCatching { Os.chmod(target.absolutePath, 493) }
            onLogLine("✓ $name")
        }
        File(shareDir, "files.json").writeText(index.toString(1))
        relocateSetupFiles()
    }

    private suspend fun shellTaskStreaming(step: String, timeoutSeconds: Long, onLine: (String) -> Unit): Boolean {
        val script = File(shareDir, "android-setup.sh")
        ChrootSetup.install()?.let { install ->
            if (!filesSupportChroot()) throw IllegalStateException(chrootFilesError())
            if (!copyFilesToChroot(install)) throw IllegalStateException("Could not copy setup files into chroot")
            val r = ChrootSetup.runScript(
                appContext, install, CHROOT_SHARE, "android-setup.sh",
                step.split(' ').filter { it.isNotBlank() }, timeoutSeconds * 1000L, onLine
            )
            return r.ok
        }
        relocateSetupFiles()
        val result = LocalEnvironmentManager.executeCommand(
            command = "echo \$\$ > '${pidFile.absolutePath}'; exec bash '${script.absolutePath}' $step < /dev/null",
            context = appContext,
            timeoutSeconds = timeoutSeconds,
            customEnv = mapOf("DEBIAN_FRONTEND" to "noninteractive"),
            onOutputLine = { if (it.isNotBlank()) onLine(it.trimEnd()) }
        )
        return result.exitCode == 0
    }

    // ---------------- internal task & process helpers ----------------

    private fun runTask(task: String, block: suspend () -> Unit) {
        if (job?.isActive == true) {
            report("Another Android Dev task is already running — wait or tap Stop.", isError = true)
            return
        }
        if (ReaManager.state.value.busy) {
            report("REA setup is currently running in the shared Ubuntu container.", isError = true)
            return
        }
        job = scope.launch {
            _state.update {
                it.copy(
                    task = task,
                    logTask = task,
                    log = emptyList(),
                    progress = null,
                    message = null,
                    isError = false,
                    installing = null,
                    batch = emptyList(),
                    batchIndex = 0
                )
            }
            acquireWakeLock()
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "$task failed", e)
                appendLog("✗ ${e.message ?: e.javaClass.simpleName}")
                report(e.message ?: "$task failed", isError = true)
            } finally {
                releaseWakeLock()
                pidFile.delete()
                withContext(NonCancellable) { runCatching { refreshNow(force = true) } }
                _state.update { it.copy(task = null, progress = null, installing = null) }
            }
        }
    }

    private fun relocateSetupFiles() {
        runCatching { TermuxRelocation.relocateIfNeeded(appContext, shareDir) }
            .onFailure { Log.w(TAG, "relocating setup files: ${it.message}") }
    }

    private suspend fun shellTask(progress: String, step: String, timeoutSeconds: Long): Boolean {
        val script = File(shareDir, "android-setup.sh")
        if (!script.exists()) throw IllegalStateException("Setup files missing. Tap Get setup files first.")
        ChrootSetup.install()?.let { return chrootTask(it, progress, step, timeoutSeconds) }
        relocateSetupFiles()
        _state.update { it.copy(progress = progress) }
        appendLog("$ bash android-setup.sh $step")
        val command = "echo \$\$ > '${pidFile.absolutePath}'; exec bash '${script.absolutePath}' $step < /dev/null"
        val result = LocalEnvironmentManager.executeCommand(
            command = command,
            context = appContext,
            timeoutSeconds = timeoutSeconds,
            customEnv = mapOf("DEBIAN_FRONTEND" to "noninteractive"),
            onOutputLine = { line -> if (line.isNotBlank()) appendLog(line.trimEnd()) }
        )
        if (result.exitCode != 0) {
            val last = if (_state.value.log.takeLast(40).any(StorageSpace::isOutOfSpaceLine)) StorageSpace.outOfSpaceMessage()
            else _state.value.log.lastOrNull { it.startsWith("✗") }?.removePrefix("✗ ")
            report(last ?: "Step '$step' failed (exit ${result.exitCode}).", isError = true)
            return false
        }
        return true
    }

    private suspend fun chrootTask(install: ChrootInstall, progress: String, step: String, timeoutSeconds: Long): Boolean {
        if (!filesSupportChroot()) throw IllegalStateException(chrootFilesError())
        if (!copyFilesToChroot(install)) throw IllegalStateException("Could not copy setup files into Ubuntu chroot")
        _state.update { it.copy(progress = progress) }
        appendLog("$ bash android-setup.sh $step   (Ubuntu chroot)")
        val r = ChrootSetup.runScript(
            appContext, install, CHROOT_SHARE, "android-setup.sh",
            step.split(' ').filter { it.isNotBlank() }, timeoutSeconds * 1000L
        ) { line -> if (line.isNotBlank()) appendLog(line.trimEnd()) }
        if (!r.ok) {
            val last = if (_state.value.log.takeLast(40).any(StorageSpace::isOutOfSpaceLine)) StorageSpace.outOfSpaceMessage()
            else _state.value.log.lastOrNull { it.startsWith("✗") }?.removePrefix("✗ ")
            report(last ?: "Step '$step' failed (exit ${r.exitCode}).", isError = true)
            return false
        }
        return true
    }

    private fun appendLog(line: String) = _state.update { it.copy(log = (it.log + line).takeLast(600)) }

    private fun acquireWakeLock() {
        runCatching {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Agentra:android-dev-setup").apply {
                setReferenceCounted(false)
                acquire(3 * 60 * 60 * 1000L)
            }
        }.onFailure { Log.w(TAG, "wake lock: ${it.message}") }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    private suspend fun killTree(root: Int) {
        fun children(): Map<Int, List<Int>> = File("/proc").listFiles().orEmpty().mapNotNull { dir ->
            val pid = dir.name.toIntOrNull() ?: return@mapNotNull null
            val stat = runCatching { File(dir, "stat").readText() }.getOrNull() ?: return@mapNotNull null
            val ppid = stat.substringAfterLast(')').trim().split(' ').getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
            ppid to pid
        }.groupBy({ it.first }, { it.second })

        fun tree(): List<Int> {
            val map = children()
            val out = mutableListOf(root)
            var i = 0
            while (i < out.size) {
                out.addAll(map[out[i]].orEmpty())
                i++
            }
            return out
        }
        tree().forEach { runCatching { Os.kill(it, OsConstants.SIGTERM) } }
        delay(1500)
        tree().forEach { pid -> if (File("/proc/$pid").exists()) runCatching { Os.kill(pid, OsConstants.SIGKILL) } }
    }

    private suspend fun httpGet(url: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("User-Agent", "Agentra/${BuildConfig.VERSION_NAME}").build()
        http.newCall(request).execute().use { response ->
            if (response.code == 404) throw IllegalStateException("Not found: $url — check the repository URL/branch.")
            if (!response.isSuccessful) throw IllegalStateException("Download failed (HTTP ${response.code}): $url")
            response.body?.string() ?: throw IllegalStateException("Empty response from $url")
        }
    }
}
