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

        buildConfigField("int", "BRIDGE_PORT", "2234")
        buildConfigField("int", "DEFAULT_BRIDGE_PORT", "2234")
        buildConfigField("int", "HUB_PORT", "2235")
        buildConfigField("int", "BROWSER_MCP_PORT", "2236")
        buildConfigField("boolean", "IS_NATIVE_TERMUX_PATH", isTermuxMode.toString())
        buildConfigField("boolean", "IS_TERMUX_FLAVOR", isTermuxMode.toString())
        buildConfigField("boolean", "IS_SHARED_USER_ID", isSharedUidMode.toString())
        buildConfigField("String", "TARGET_ABI", "\"arm64\"")
        buildConfigField("boolean", "HAS_CHROOT", "true")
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
                val localJarDir = file("/home/appuser/.m2/repository/org/robolectric/android-all-instrumented/16-robolectric-13921718-i7")
                if (localJarDir.exists()) {
                    it.systemProperty("robolectric.offline", "true")
                    it.systemProperty("robolectric.dependency.dir", localJarDir.absolutePath)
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

abstract class XzBridgeAssetTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val rawBridge: RegularFileProperty

    @get:Input
    abstract val assetFileName: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun compress() {
        val bin = outputDir.get().asFile.resolve("bin")
        bin.deleteRecursively()
        bin.mkdirs()
        val out = File(bin, assetFileName.get())
        val xz = ProcessBuilder("xz", "-6", "-T1", "-c", rawBridge.get().asFile.absolutePath)
            .redirectOutput(out)
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start()
        if (xz.waitFor() != 0) throw GradleException("xz failed to compress ${rawBridge.get().asFile}")
    }
}

val syncBridgeVersion by tasks.registering(Copy::class) {
    from(rootProject.file("version.json"))
    into(rootProject.file("agy_ide_bridge/pkg/buildinfo"))
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(syncBridgeVersion) }

val agyIdeBridgeRaw = layout.buildDirectory.file("intermediates/agyIdeBridge/agy_ide_bridge")
val buildAgyIdeBridge = tasks.register<Exec>("buildAgyIdeBridge") {
    dependsOn(syncBridgeVersion)
    val bridgeSourceDir = rootProject.file("agy_ide_bridge")
    val rawFile = agyIdeBridgeRaw.get().asFile
    inputs.files(fileTree(bridgeSourceDir) { exclude("bin/**") })
    outputs.file(rawFile)
    doFirst { rawFile.parentFile.mkdirs() }
    workingDir = bridgeSourceDir
    environment("GOOS", "android")
    environment("GOARCH", "arm64")
    environment("CGO_ENABLED", "0")
    commandLine("go", "build", "-ldflags=-s -w", "-o", rawFile.absolutePath, "main.go")
}

val agyIdeBridgeLinuxRaw = layout.buildDirectory.file("intermediates/agyIdeBridge/agy_ide_bridge_linux")
val buildAgyIdeBridgeLinux = tasks.register<Exec>("buildAgyIdeBridgeLinux") {
    dependsOn(syncBridgeVersion)
    val bridgeSourceDir = rootProject.file("agy_ide_bridge")
    val rawFile = agyIdeBridgeLinuxRaw.get().asFile
    inputs.files(fileTree(bridgeSourceDir) { exclude("bin/**") })
    outputs.file(rawFile)
    doFirst { rawFile.parentFile.mkdirs() }
    workingDir = bridgeSourceDir
    environment("GOOS", "linux")
    environment("GOARCH", "arm64")
    environment("CGO_ENABLED", "0")
    commandLine("go", "build", "-ldflags=-s -w", "-o", rawFile.absolutePath, "main.go")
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
            rawBridge.set(agyIdeBridgeRaw)
            assetFileName.set("agy_ide_bridge.xz")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(androidBridgeTask, XzBridgeAssetTask::outputDir)

        val linuxBridgeTask = tasks.register<XzBridgeAssetTask>("linuxBridgeAsset$capName") {
            dependsOn(buildAgyIdeBridgeLinux)
            rawBridge.set(agyIdeBridgeLinuxRaw)
            assetFileName.set("agy_ide_bridge_linux.xz")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(linuxBridgeTask, XzBridgeAssetTask::outputDir)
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

