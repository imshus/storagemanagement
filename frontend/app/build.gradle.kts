plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Backend URL from frontend/.env (BACKEND_URL=...), falling back to the hosted server.
val backendUrl: String = rootProject.file(".env").takeIf { it.isFile }?.readLines()
    ?.map { it.trim() }
    ?.firstOrNull { it.startsWith("BACKEND_URL=") }
    ?.substringAfter("=")?.trim()?.trim('"')?.trimEnd('/')
    ?.takeIf { it.isNotEmpty() }
    ?: "https://phoneclean.amitaash.com"

android {
    namespace = "com.sift.clean"
    compileSdk = 36

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "com.sift.clean"
        minSdk = 26
        targetSdk = 35
        versionCode = 16
        versionName = "1.6-chatimport"
        buildConfigField("String", "BACKEND_URL", "\"$backendUrl\"")
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}
