plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.vchu.musichaptics"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.vchu.musichaptics"
        minSdk = 26
        targetSdk = 32
        versionCode = 32
        versionName = "1.0.5-RichTapNative-v32"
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

dependencies {
    implementation(files("libs/richtap-2.0.4.jar"))
}
