import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.google.devtools.ksp)
    alias(libs.plugins.secrets)
    alias(libs.plugins.google.services)
    alias(libs.plugins.wire)
}

android {
    namespace = "com.example"
    compileSdk { version = release(36) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "ai.agentra"
        minSdk = 24
        targetSdk = 28

        // Auto-increment version code & name from GitHub Actions run number or fallback to version.json
        val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
        val versionJsonText = file("${rootDir}/version.json").takeIf { it.exists() }?.readText().orEmpty()
        val jsonVersionCode = Regex(""""version_code"\s*:\s*(\d+)""").find(versionJsonText)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 40109
        val jsonVersionName = Regex(""""version_name"\s*:\s*"([^"]+)"""").find(versionJsonText)?.groupValues?.getOrNull(1) ?: "4.0.109"
        versionCode = if (runNumber > 0) 40000 + runNumber else jsonVersionCode
        versionName = if (runNumber > 0) "4.0.$runNumber" else jsonVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Local environment and Go supervisor are optimized for arm64,
        // with armeabi-v7a retained for 32-bit legacy hardware.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }

        val isTermuxMode = project.findProperty("flavorMode")?.toString().equals("termux", ignoreCase = true)
        val isSharedUidMode = project.findProperty("sharedUid")?.toString().equals("true", ignoreCase = true)
        val netcapReleaseText = file("${rootDir}/netcap/release.json").takeIf { it.exists() }?.readText().orEmpty()
        val netcapVer = Regex(""""version"\s*:\s*"([^"]+)"""").find(netcapReleaseText)?.groupValues?.getOrNull(1) ?: "1.0.0"
        val resolvedVersionName = if (runNumber > 0) "4.0.$runNumber" else jsonVersionName
        val isBetaBuild = resolvedVersionName.contains("-beta.")

        buildConfigField("int", "BRIDGE_PORT", "2234")
        buildConfigField("int", "DEFAULT_BRIDGE_PORT", "2234")
        buildConfigField("int", "HUB_PORT", "2235")
        buildConfigField("int", "BROWSER_MCP_PORT", "2236")
        buildConfigField("boolean", "IS_NATIVE_TERMUX_PATH", isTermuxMode.toString())
        buildConfigField("boolean", "IS_TERMUX_FLAVOR", isTermuxMode.toString())
        buildConfigField("boolean", "IS_SHARED_USER_ID", isSharedUidMode.toString())
        buildConfigField("String", "TARGET_ABI", "\"arm64\"")
        buildConfigField("boolean", "HAS_CHROOT", "true")
        buildConfigField("boolean", "IS_BETA", isBetaBuild.toString())
        buildConfigField("String", "NETCAP_VERSION", "\"$netcapVer\"")
        buildConfigField("String", "NETCAP_URL", "\"https://github.com/sagarku03/MyAI/releases/download/netcap-v$netcapVer/netcap-$netcapVer-android-arm64.xz\"")
        buildConfigField("String", "NETCAP_SHA256", "\"\"")
        buildConfigField("long", "NETCAP_SIZE", "0L")
    }

    signingConfigs {
        create("release") {
            val releaseJks = file("${rootDir}/release.jks")
            val alias = System.getenv("RELEASE_KEY_ALIAS")
            val storePass = System.getenv("RELEASE_STORE_PASSWORD")
            val keyPass = System.getenv("RELEASE_KEY_PASSWORD")
            if (releaseJks.exists() &&
                !alias.isNullOrBlank() &&
                !storePass.isNullOrBlank() &&
                !keyPass.isNullOrBlank()
            ) {
                storeFile = releaseJks
                keyAlias = alias
                storePassword = storePass
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            isCrunchPngs = false
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Use official release keystore when provided by CI/secrets; otherwise fall back to Android debug signing (AI Studio compatibility).
            val releaseCfg = signingConfigs.getByName("release")
            signingConfig = if (releaseCfg.storeFile?.exists() == true) {
                releaseCfg
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
        disable += "ExpiredTargetSdkVersion"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Critical: Do NOT let AAPT2 compress rootfs or binary archives into corrupted blobs
    androidResources {
        noCompress += listOf("gz", "tgz", "tar.gz", "tar", "xz")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "*.xsd"
            excludes += "**/*.xsd"
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/io.netty.versions.properties"
            excludes += "META-INF/DEPENDENCIES"
            excludes += "META-INF/LICENSE*"
            excludes += "META-INF/NOTICE*"
            // Exclude unused Unicode conversion tables to keep APK size lean
            excludes += "tables/Transcoder_*"
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
            all {
                it.systemProperty(
                    "robolectric.dependency.repo.url",
                    "https://maven-central.storage-download.googleapis.com/maven2"
                )
                it.systemProperty("robolectric.dependency.repo.id", "maven-central-gcs")
                val envDepsDir = System.getenv("ROBOLECTRIC_DEPENDENCY_DIR")?.let { path -> file(path) }
                val localJarDir = file("/home/appuser/.m2/repository/org/robolectric/android-all-instrumented/16-robolectric-13921718-i7")
                val resolvedDir = envDepsDir?.takeIf { d -> d.isDirectory } ?: localJarDir.takeIf { d -> d.exists() }
                if (resolvedDir != null) {
                    it.systemProperty("robolectric.offline", "true")
                    it.systemProperty("robolectric.dependency.dir", resolvedDir.absolutePath)
                }
                it.testLogging {
                    events(
                        org.gradle.api.tasks.testing.logging.TestLogEvent.FAILED,
                        org.gradle.api.tasks.testing.logging.TestLogEvent.SKIPPED
                    )
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                    showExceptions = true
                    showCauses = true
                    showStackTraces = true
                }
            }
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
    propertiesFileName = ".env"
    defaultPropertiesFileName = ".env.example"
    ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

googleServices {
    missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    // --- Compose BOM & Base UI ---
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)

    // --- Core Architecture & Lifecycle ---
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)

    // --- Room Database ---
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)

    // --- CameraX Vision Subsystem ---
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // --- Networking & Streaming ---
    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.logging.interceptor)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.coil.compose)
    implementation(libs.coil.svg)

    // --- Sora Code Editor Suite ---
    implementation(libs.sora.editor)
    implementation(libs.sora.language.textmate)
    implementation(libs.sora.language.java)

    // --- Termux Native PTY & Archive Subsystem ---
    implementation(libs.termux.terminal.emulator)
    implementation(libs.commons.compress)
    implementation(libs.tukaani.xz)
    implementation(libs.jsch.ssh)
    implementation(libs.jsoup.parser)

    // --- Canvas LaTeX & Math Rendering ---
    implementation(libs.markwon.ext.latex)
    implementation(libs.jlatexmath.android)

    // --- Wire Protobuf & gRPC Runtime ---
    implementation(libs.wire.runtime)
    implementation(libs.wire.grpc.client)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.bcprov.jdk18on)

    // --- Shizuku Privileged Shell ---
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    // --- Cactus Compute Official Android On-Device SDK (arm64 libcactus.so JNI) ---
    implementation(libs.cactus.compute)

    // --- Testing ---
    testImplementation(libs.junit)
    testImplementation(libs.androidx.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.runner)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

configurations.all {
    exclude(group = "com.squareup.okhttp3", module = "okhttp-jvm")
    exclude(group = "com.squareup.okhttp3", module = "okhttp-android")
    resolutionStrategy {
        force("com.squareup.okhttp3:okhttp:4.12.0")
        force("com.squareup.okhttp3:okhttp-sse:4.12.0")
        force("com.squareup.okhttp3:logging-interceptor:4.12.0")
    }
}

wire {
    sourcePath {
        srcDir("src/main/proto")
    }
    kotlin {
        rpcRole = "client"
        rpcCallStyle = "suspending"
    }
}

// Bundles compiled am.apk from :termux-am into assets/bin/am.apk for native ai.agentra intent routing
abstract class TermuxAmAssetTask : DefaultTask() {
    @get:InputFiles
    abstract val apkDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val apk = apkDir.get().asFile.listFiles { f -> f.extension == "apk" }?.singleOrNull()
            ?: throw GradleException("termux-am: no single .apk in ${apkDir.get().asFile}")
        val bin = outputDir.get().asFile.resolve("bin")
        bin.deleteRecursively()
        bin.mkdirs()
        apk.copyTo(File(bin, "am.apk"), overwrite = true)
    }
}

object BridgeToolFinder {
    fun find(name: String, extraPaths: List<String> = emptyList()): String? {
        val pathDirs = System.getenv("PATH").orEmpty().split(File.pathSeparator).filter { it.isNotBlank() }
        val candidates = pathDirs.map { File(it, name) } + extraPaths.map { File(it) }
        return candidates.firstOrNull { it.isFile && it.canExecute() }?.absolutePath
    }
}

abstract class GoBuildBridgeTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceFiles: ConfigurableFileCollection

    @get:Input
    abstract val workingDirPath: Property<String>

    @get:Input
    abstract val targetOs: Property<String>

    @get:Input
    abstract val targetArch: Property<String>

    @get:Input
    abstract val buildFlags: ListProperty<String>

    @get:Input
    abstract val buildTarget: Property<String>

    @get:Input
    abstract val outputFileName: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun compile() {
        val outDir = outputDir.get().asFile
        outDir.mkdirs()
        val outFile = File(outDir, outputFileName.get())
        val goBin = BridgeToolFinder.find(
            "go",
            listOf(
                "/usr/local/go/bin/go",
                "/usr/bin/go",
                "/opt/homebrew/bin/go",
                "${System.getProperty("user.home")}/go/bin/go"
            )
        )
        if (goBin == null) {
            if (outFile.exists()) outFile.delete()
            logger.warn("Skipping $name: 'go' toolchain not found in PATH; ${outputFileName.get()} will be omitted from this build.")
            return
        }
        val cmd = mutableListOf(goBin, "build")
        cmd.addAll(buildFlags.get())
        cmd.add("-o")
        cmd.add(outFile.absolutePath)
        cmd.add(buildTarget.get())
        val pb = ProcessBuilder(cmd)
            .directory(File(workingDirPath.get()))
            .redirectErrorStream(true)
        pb.environment()["GOOS"] = targetOs.get()
        pb.environment()["GOARCH"] = targetArch.get()
        pb.environment()["CGO_ENABLED"] = "0"
        val proc = pb.start()
        val output = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        if (code != 0) {
            throw GradleException("$name failed (exit $code):\n$output")
        }
    }
}

abstract class XzBridgeAssetTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val rawBridgeDir: DirectoryProperty

    @get:Input
    abstract val rawFileName: Property<String>

    @get:Input
    abstract val assetFileName: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun compress() {
        val bin = outputDir.get().asFile.resolve("bin")
        bin.deleteRecursively()
        bin.mkdirs()
        val rawFile = File(rawBridgeDir.get().asFile, rawFileName.get())
        if (!rawFile.isFile || rawFile.length() == 0L) {
            logger.warn("Skipping $name: ${rawFile.name} not built (Go toolchain unavailable).")
            return
        }
        val xzBin = BridgeToolFinder.find("xz", listOf("/usr/bin/xz", "/usr/local/bin/xz", "/opt/homebrew/bin/xz"))
        if (xzBin == null) {
            logger.warn("Skipping $name: 'xz' binary not found in PATH.")
            return
        }
        val out = File(bin, assetFileName.get())
        val xz = ProcessBuilder(xzBin, "-6", "-T1", "-c", rawFile.absolutePath)
            .redirectOutput(out)
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start()
        if (xz.waitFor() != 0) throw GradleException("xz failed to compress $rawFile")
    }
}

val syncBridgeVersion by tasks.registering(Copy::class) {
    from(rootProject.file("version.json"))
    into(rootProject.file("agy_ide_bridge/pkg/buildinfo"))
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(syncBridgeVersion) }

val agyIdeBridgeOutDir = layout.buildDirectory.dir("intermediates/agyIdeBridgeAndroid")
val buildAgyIdeBridge = tasks.register<GoBuildBridgeTask>("buildAgyIdeBridge") {
    dependsOn(syncBridgeVersion)
    val bridgeSourceDir = rootProject.file("agy_ide_bridge")
    sourceFiles.from(fileTree(bridgeSourceDir) { exclude("bin/**") })
    workingDirPath.set(bridgeSourceDir.absolutePath)
    targetOs.set("android")
    targetArch.set("arm64")
    buildFlags.set(listOf("-ldflags=-s -w"))
    buildTarget.set("main.go")
    outputFileName.set("agy_ide_bridge")
    outputDir.set(agyIdeBridgeOutDir)
}

val agyIdeBridgeLinuxOutDir = layout.buildDirectory.dir("intermediates/agyIdeBridgeLinux")
val buildAgyIdeBridgeLinux = tasks.register<GoBuildBridgeTask>("buildAgyIdeBridgeLinux") {
    dependsOn(syncBridgeVersion)
    val bridgeSourceDir = rootProject.file("agy_ide_bridge")
    sourceFiles.from(fileTree(bridgeSourceDir) { exclude("bin/**") })
    workingDirPath.set(bridgeSourceDir.absolutePath)
    targetOs.set("linux")
    targetArch.set("arm64")
    buildFlags.set(listOf("-ldflags=-s -w"))
    buildTarget.set("main.go")
    outputFileName.set("agy_ide_bridge_linux")
    outputDir.set(agyIdeBridgeLinuxOutDir)
}

val netcapVerForTask = Regex(""""version"\s*:\s*"([^"]+)"""").find(
    rootProject.file("netcap/release.json").takeIf { it.exists() }?.readText().orEmpty()
)?.groupValues?.getOrNull(1) ?: "1.0.0"

val netcapOutDir = layout.buildDirectory.dir("intermediates/netcap")
val buildNetcap = tasks.register<GoBuildBridgeTask>("buildNetcap") {
    val sourceDir = rootProject.file("netcap")
    sourceFiles.from(fileTree(sourceDir) { exclude("bin/**", "testapp/**") })
    workingDirPath.set(sourceDir.absolutePath)
    targetOs.set("android")
    targetArch.set("arm64")
    buildFlags.set(
        listOf(
            "-trimpath",
            "-buildvcs=false",
            "-ldflags=-s -w -X antigem/netcap/cli.Version=$netcapVerForTask-local"
        )
    )
    buildTarget.set("./cmd/netcap")
    outputFileName.set("netcap")
    outputDir.set(netcapOutDir)
}

object StrictI18nJson {
    fun parse(text: String): Any? = Reader(text).run {
        space()
        val result = value()
        space()
        if (i < s.length) fail("unexpected text after the end")
        result
    }

    private class Reader(val s: String) {
        var i = 0
        fun fail(message: String): Nothing {
            val before = s.substring(0, minOf(i, s.length))
            val line = before.count { it == '\n' } + 1
            val column = before.length - before.lastIndexOf('\n')
            throw IllegalArgumentException("line $line, column $column: $message")
        }
        fun space() { while (i < s.length && s[i] in " \t\r\n") i++ }
        fun value(): Any? {
            if (i >= s.length) fail("unexpected end of the file")
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> array()
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> if (c == '-' || c.isDigit()) number() else fail("unexpected '$c'")
            }
        }
        fun word(word: String, value: Any?): Any? {
            if (!s.startsWith(word, i)) fail("unexpected '${s[i]}'")
            i += word.length
            return value
        }
        fun obj(): Map<String, Any?> {
            i++
            val map = LinkedHashMap<String, Any?>()
            space()
            if (i < s.length && s[i] == '}') { i++; return map }
            while (true) {
                space()
                if (i >= s.length) fail("missing '}'")
                if (s[i] == '}') fail("comma before '}'")
                if (s[i] != '"') fail("expected a key in double quotes")
                val at = i
                val key = string()
                if (key in map) { i = at; fail("\"$key\" is written twice") }
                space()
                if (i >= s.length || s[i] != ':') fail("expected ':' after \"$key\"")
                i++
                space()
                map[key] = value()
                space()
                if (i >= s.length) fail("missing '}'")
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; return map }
                    else -> fail("expected ',' or '}'")
                }
            }
        }
        fun array(): List<Any?> {
            i++
            val list = ArrayList<Any?>()
            space()
            if (i < s.length && s[i] == ']') { i++; return list }
            while (true) {
                space()
                if (i < s.length && s[i] == ']') fail("comma before ']'")
                list += value()
                space()
                if (i >= s.length) fail("missing ']'")
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; return list }
                    else -> fail("expected ',' or ']'")
                }
            }
        }
        fun string(): String {
            i++
            val out = StringBuilder()
            while (true) {
                if (i >= s.length) fail("missing closing '\"'")
                val c = s[i]
                when {
                    c == '"' -> { i++; return out.toString() }
                    c == '\\' -> {
                        if (i + 1 >= s.length) fail("missing closing '\"'")
                        when (val e = s[i + 1]) {
                            '"', '\\', '/' -> out.append(e)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                val hex = s.substring(i + 2, minOf(i + 6, s.length))
                                if (hex.length != 4 || !hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) fail("bad \\u escape")
                                out.append(hex.toInt(16).toChar())
                                i += 4
                            }
                            else -> fail("bad escape '\\$e'")
                        }
                        i += 2
                    }
                    c < ' ' -> fail("a line break or control character inside a string")
                    else -> { out.append(c); i++ }
                }
            }
        }
        fun number(): Any {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            val text = s.substring(start, i)
            if (!Regex("""-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?""").matches(text)) { i = start; fail("bad number '$text'") }
            return text.toLongOrNull() ?: text.toDouble()
        }
    }
}

abstract class GenerateStringsTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val englishJson: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    private fun kotlinString(s: String) = "\"" + s
        .replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
        .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\""

    private class Node(val name: String) {
        val children = LinkedHashMap<String, Node>()
        val leaves = ArrayList<String>()
    }

    @TaskAction
    fun generate() {
        val file = englishJson.get().asFile
        fun fail(message: String): Nothing = throw GradleException("${file.name}: $message")
        val root = StrictI18nJson.parse(file.readText()) as? Map<*, *> ?: fail("must be a JSON object")
        val strings = root["strings"] as? Map<*, *> ?: fail("needs a \"strings\" object")
        val keywords = setOf(
            "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface",
            "is", "null", "object", "package", "return", "super", "this", "throw", "true", "try", "typealias", "typeof",
            "val", "var", "when", "while"
        )
        val segment = Regex("[a-z][A-Za-z0-9]*")
        val placeholder = Regex("\\{([A-Za-z_][A-Za-z0-9_]*)\\}")
        val forms = listOf("zero", "one", "two", "few", "many", "other")

        val top = Node("L")
        val members = LinkedHashMap<String, String>()
        val fingerprintSource = StringBuilder()
        strings.entries.forEachIndexed { index, (rawKey, value) ->
            val key = rawKey.toString()
            val parts = key.split('.')
            if (parts.size < 2) fail("\"$key\": a key needs an area and a name")
            parts.forEach { p ->
                if (!segment.matches(p)) fail("\"$key\": \"$p\" must start with a lowercase letter")
                if (p in keywords) fail("\"$key\": \"$p\" is a Kotlin keyword")
            }
            var node = top
            parts.dropLast(1).forEach { p ->
                if (p in node.leaves) fail("\"$key\": \"$p\" is already a text")
                node = node.children.getOrPut(p) { Node(p) }
            }
            val leaf = parts.last()
            if (leaf in node.children) fail("\"$key\": \"$leaf\" already holds texts")
            node.leaves += leaf
            fun params(text: String) = placeholder.findAll(text).map { it.groupValues[1] }.distinct().toList().onEach {
                if (it in keywords) fail("\"$key\": {$it} is a Kotlin keyword")
            }
            fun call(fn: String, head: String, names: List<String>): String {
                val sig = names.joinToString(", ") { "$it: Any?" }
                val args = names.joinToString(", ") { "${kotlinString(it)}, $it" }
                return if (names.size <= 3) "fun $leaf($sig): String = I18n.$fn($head, $args)"
                else "fun $leaf($sig): String = I18n.${fn}v($head, arrayOf(${names.joinToString(", ") { kotlinString(it) }}), arrayOf(${names.joinToString(", ")}))"
            }
            members[key] = when (value) {
                is String -> {
                    fingerprintSource.append(key).append('\n')
                    val names = params(value)
                    if (names.isEmpty()) "val $leaf: String get() = I18n.s($index, ${kotlinString(value)})"
                    else call("f", "$index, ${kotlinString(value)}", names)
                }
                is Map<*, *> -> {
                    fingerprintSource.append(key).append("#\n")
                    value.keys.forEach { if (it !in forms) fail("\"$key\": invalid plural form \"$it\"") }
                    val other = value["other"] as? String ?: fail("\"$key\": plural forms need \"other\"")
                    val one = value["one"] as? String ?: other
                    val names = value.values.flatMap { params(it.toString()) }.distinct().filter { it != "count" }
                    val sig = (listOf("count: Int") + names.map { "$it: Any?" }).joinToString(", ")
                    val args = names.joinToString("") { ", ${kotlinString(it)}, $it" }
                    "fun $leaf($sig): String = I18n.p($index, count, ${kotlinString(one)}, ${kotlinString(other)}$args)"
                }
                else -> fail("\"$key\": unexpected value $value")
            }
        }

        var h = -0x340d631b7bdddcdbL
        fingerprintSource.toString().forEach { c -> h = (h xor c.code.toLong()) * 0x100000001b3L }
        val fingerprint = "%016x".format(h)
        val out = StringBuilder()
        out.append("package com.jarvisai.assistant.i18n\n\n")
        out.append("// Generated by the generateStrings Gradle task from src/main/assets/i18n/en.json. Do not edit.\n")
        out.append("@Suppress(\"ClassName\", \"unused\", \"FunctionName\", \"ObjectPropertyName\")\n")
        fun write(node: Node, path: String, indent: String) {
            node.leaves.forEach { out.append(indent).append(members.getValue(if (path.isEmpty()) it else "$path.$it")).append('\n') }
            node.children.values.forEach { child ->
                out.append(indent).append("object ${child.name} {\n")
                write(child, if (path.isEmpty()) child.name else "$path.${child.name}", "$indent    ")
                out.append(indent).append("}\n")
            }
        }
        out.append("object L {\n")
        out.append("    const val COUNT: Int = ${strings.size}\n")
        out.append("    const val FINGERPRINT: String = \"$fingerprint\"\n")
        write(top, "", "    ")
        out.append("}\n")

        val target = outputDir.get().asFile.resolve("com/jarvisai/assistant/i18n/L.kt")
        outputDir.get().asFile.walkBottomUp()
            .filter { it != target && it != outputDir.get().asFile && !target.startsWith(it) }
            .forEach { it.delete() }
        target.parentFile.mkdirs()
        val source = out.toString()
        if (!target.exists() || target.readText() != source) target.writeText(source)
    }
}

val generateStrings = tasks.register<GenerateStringsTask>("generateStrings") {
    englishJson.set(layout.projectDirectory.file("src/main/assets/i18n/en.json"))
    outputDir.set(layout.buildDirectory.dir("generated/i18n/kotlin"))
}

val copyScriptsToAssets by tasks.registering(Sync::class) {
    from(rootProject.file("scripts/backup_bootstrap.sh")) { rename { "backup_bootstrap" } }
    from(rootProject.file("scripts/backup_chats.sh")) { rename { "backup_chats" } }
    from(rootProject.file("scripts/restore_chats.sh")) { rename { "restore_chats" } }
    from(rootProject.file("scripts/backup_projects.sh")) { rename { "backup_projects" } }
    from(rootProject.file("scripts/restore_projects.sh")) { rename { "restore_projects" } }
    from(rootProject.file("scripts/git_clone.sh")) { rename { "git_clone" } }
    into(layout.buildDirectory.dir("generated/scriptAssets/bin"))
}
android.sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/scriptAssets").get().asFile)
tasks.named("preBuild").configure { dependsOn(copyScriptsToAssets) }

val bundleExtensionDocs by tasks.registering(Sync::class) {
    from(rootProject.file("extension_docs"))
    into(layout.buildDirectory.dir("generated/extensionDocAssets/extension-docs"))
}
android.sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/extensionDocAssets").get().asFile)
tasks.named("preBuild").configure { dependsOn(bundleExtensionDocs) }

androidComponents {
    onVariants { variant ->
        variant.sources.kotlin?.addGeneratedSourceDirectory(generateStrings, GenerateStringsTask::outputDir)

        val capName = variant.name.replaceFirstChar { it.uppercase() }
        val amBuildType = if (variant.buildType == "release") "release" else "debug"
        val termuxAmTask = tasks.register<TermuxAmAssetTask>(
            "termuxAm$capName"
        ) {
            dependsOn(":termux-am:assemble${amBuildType.replaceFirstChar { it.uppercase() }}")
            apkDir.set(project(":termux-am").layout.buildDirectory.dir("outputs/apk/$amBuildType"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(termuxAmTask, TermuxAmAssetTask::outputDir)

        val androidBridgeTask = tasks.register<XzBridgeAssetTask>("androidBridgeAsset$capName") {
            dependsOn(buildAgyIdeBridge)
            rawBridgeDir.set(agyIdeBridgeOutDir)
            rawFileName.set("agy_ide_bridge")
            assetFileName.set("agy_ide_bridge.xz")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(androidBridgeTask, XzBridgeAssetTask::outputDir)

        val linuxBridgeTask = tasks.register<XzBridgeAssetTask>("linuxBridgeAsset$capName") {
            dependsOn(buildAgyIdeBridgeLinux)
            rawBridgeDir.set(agyIdeBridgeLinuxOutDir)
            rawFileName.set("agy_ide_bridge_linux")
            assetFileName.set("agy_ide_bridge_linux.xz")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(linuxBridgeTask, XzBridgeAssetTask::outputDir)

        val netcapAssetTask = tasks.register<XzBridgeAssetTask>("netcapAsset$capName") {
            dependsOn(buildNetcap)
            rawBridgeDir.set(netcapOutDir)
            rawFileName.set("netcap")
            assetFileName.set("netcap.xz")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(netcapAssetTask, XzBridgeAssetTask::outputDir)
    }
}

// Multi-flavor build task aliases preserving single-variant container compatibility
listOf(
    "assembleStandardDebug" to "assembleDebug",
    "assembleTermuxDebug" to "assembleDebug",
    "assembleTermuxSharedDebug" to "assembleDebug",
    "assembleStandardRelease" to "assembleRelease",
    "assembleTermuxRelease" to "assembleRelease",
    "assembleTermuxSharedRelease" to "assembleRelease"
).forEach { (aliasName, targetTask) ->
    if (tasks.findByName(aliasName) == null) {
        tasks.register(aliasName) {
            group = "build"
            description = "Builds $aliasName APK artifact"
            dependsOn(targetTask)
        }
    }
}

