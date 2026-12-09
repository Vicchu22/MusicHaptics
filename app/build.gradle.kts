plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.vchu.musichaptics"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.vchu.musichaptics"
        minSdk = 31
        targetSdk = 34
        versionCode = 12
        versionName = "9.0-mediaplayer-haptic-test"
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
