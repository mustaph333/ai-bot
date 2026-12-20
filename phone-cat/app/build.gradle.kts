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
        versionCode = 37
        versionName = "2026.12.20.5"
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
    // Framework + Kotlin only. Voice is Gemini cloud -> Edge
    // Andrew -> phone TTS; no offline voice engine to ship.
    implementation(kotlin("stdlib"))
}
