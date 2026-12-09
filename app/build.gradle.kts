plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.vchu.musichaptics"
    compileSdk = 34
    defaultConfig { applicationId = "com.vchu.musichaptics"; minSdk = 31; targetSdk = 34; versionCode = 6; versionName = "5.0-envelope-test" }
    signingConfigs.getByName("debug") {
        storeFile = file("debug.keystore"); storePassword = "android"
        keyAlias = "androiddebugkey"; keyPassword = "android"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
