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
        versionCode = 41
        versionName = "2026.12.21.1"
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
    implementation(kotlin("stdlib"))
    // Bixby-like offline wake (NovaWake.kt): Vosk keyword
    // spotting, Apache-2.0, no key/account. The 41 MB model
    // downloads in-app once (Wi-Fi), not bundled in the APK.
    implementation("com.alphacephei:vosk-android:0.3.75")
}
