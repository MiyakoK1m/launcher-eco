plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "kz.minimal.launcher"
    compileSdk = 35

    defaultConfig {
        applicationId = "kz.minimal.launcher"
        minSdk = 31          // Android 12+, S24+ работает на Android 14/15/16
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
// Без сторонних библиотек: только Android SDK и Kotlin.
