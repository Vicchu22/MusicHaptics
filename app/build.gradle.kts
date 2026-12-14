plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.musichaptics.player"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.musichaptics.player"
        minSdk = 26
        targetSdk = 32
        versionCode = 30
        versionName = "1.0.8-mihaptic"
    }

    signingConfigs.getByName("debug") {
        storeFile = file("debug.keystore")
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

