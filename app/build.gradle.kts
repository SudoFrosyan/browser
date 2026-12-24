plugins {
    id("com.android.application") version "8.11.0"
    id("org.jetbrains.kotlin.android") version "2.1.20"
}

// Движок собирается заранее скриптом build-native.sh, Gradle только упаковывает готовые библиотеки.
val nativeBuild = providers.gradleProperty("ladybirdNativeBuildDir")

// Номер растёт с каждым запуском сборки, чтобы новый APK ставился поверх старого.
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
val keystore: String? = System.getenv("LADYBIRD_KEYSTORE")

android {
    namespace = "org.serenityos.ladybird"
    compileSdk = 35
    ndkVersion = "29.0.13599879"

    defaultConfig {
        applicationId = "io.github.frosyan.browser"
        minSdk = 30
        targetSdk = 35
        versionCode = buildNumber
        versionName = "1.$buildNumber"
        ndk { abiFilters += "arm64-v8a" }
    }

    if (keystore != null) {
        signingConfigs {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("LADYBIRD_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("LADYBIRD_KEY_ALIAS")
                keyPassword = System.getenv("LADYBIRD_KEY_PASSWORD") ?: System.getenv("LADYBIRD_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions { jvmTarget = "11" }

    sourceSets {
        getByName("main") {
            // Вспомогательные процессы движка и библиотеки, собранные build-native.sh.
            jniLibs.srcDir("build/helpers")
            if (nativeBuild.isPresent)
                jniLibs.srcDir("build/prebuilt-jni")
        }
    }
    // Процессы движка запускаются из каталога нативных библиотек, поэтому они должны распаковываться.
    packaging {
        jniLibs { useLegacyPackaging = true }
        dex { useLegacyPackaging = true }
    }
}
