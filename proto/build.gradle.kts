plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.wire)
}

android {
    namespace = "com.jarvisai.proto"
    compileSdk { version = release(36) { minorApiLevel = 1 } }

    defaultConfig {
        minSdk = 24
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

wire {
    sourcePath {
        srcDir(rootProject.file("app/src/main/proto"))
    }
    kotlin {
        rpcRole = "client"
        rpcCallStyle = "suspending"
    }
}

dependencies {
    api(libs.wire.runtime)
    api(libs.wire.grpc.client)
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
