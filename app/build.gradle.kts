import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.N.toolkit"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.N.toolkit"
        minSdk = 28
        targetSdk = 37
        versionCode = 4
        versionName = "1.3.0"

        val gitShortSha = (System.getenv("GIT_COMMIT_SHORT") ?: runCatching {
            val proc = ProcessBuilder("git", "rev-parse", "--short=7", "HEAD")
                .directory(rootDir)
                .redirectErrorStream(true)
                .start()
            proc.inputStream.bufferedReader().readText().trim()
        }.getOrDefault("")).trim().take(7).ifBlank { "dev" }
        buildConfigField("String", "GIT_COMMIT_SHORT", "\"$gitShortSha\"")

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("KEYSTORE_FILE")
            if (!ksPath.isNullOrBlank() && File(ksPath).exists()) {
                val storePwd = System.getenv("KEYSTORE_PASSWORD") ?: ""
                val keyPwd = System.getenv("KEY_PASSWORD")?.takeIf { it.isNotEmpty() } ?: storePwd
                storeFile = File(ksPath)
                storePassword = storePwd
                keyAlias = System.getenv("KEY_ALIAS") ?: ""
                keyPassword = keyPwd
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            val ksPath = System.getenv("KEYSTORE_FILE")
            if (!ksPath.isNullOrBlank() && File(ksPath).exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
        aidl = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")

    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    compileOnly("de.robv.android.xposed:api:82")
}
