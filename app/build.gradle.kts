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
        // Номер сборки GitHub = номер версии, поэтому каждая новая сборка «новее» предыдущей.
        val build = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionCode = build
        versionName = "1.$build"
    }

    // Постоянный ключ подписи: без него каждую сборку пришлось бы ставить заново.
    // Ключ лежит в репозитории (signing/release.jks); секрет SIGNING_KEY в GitHub, если задан, важнее.
    val keystore = System.getenv("SIGNING_KEYSTORE")
        ?: rootProject.file("signing/release.jks").takeIf { it.exists() }?.absolutePath
    signingConfigs {
        create("stable") {
            if (keystore != null) {
                storeFile = file(keystore)
                storePassword = "minimal-launcher"
                keyAlias = "minimal"
                keyPassword = "minimal-launcher"
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (keystore != null) "stable" else "debug")
        }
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
