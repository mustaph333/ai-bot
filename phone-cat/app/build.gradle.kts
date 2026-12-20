plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.jinxxs.phonecat"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.jinxxs.phonecat"
        minSdk = 26
        targetSdk = 34
        // Bump BOTH on every push: the settings screen shows versionName,
        // so Isaac can tell at a glance if he has the latest build.
        versionCode = 34
        versionName = "2026.12.20.2"
        // S9 is arm64; shipping one ABI keeps the APK small.
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Framework + Kotlin, plus sherpa-onnx for the offline Kokoro voice.
    implementation(kotlin("stdlib"))
    // Kokoro offline voice engine (Fenrir) + bzip2 model unpacking.
    implementation("com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v1.13.5")
    implementation("org.apache.commons:commons-compress:1.26.2")
}
