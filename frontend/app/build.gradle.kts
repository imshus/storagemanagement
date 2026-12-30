import java.util.Properties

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

// Play upload key from frontend/keystore.properties (git-ignored). Without it, release builds
// fall back to the debug key, which Google Play does not accept.
val keyProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}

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
        targetSdk = 36
        versionCode = 52
        versionName = "4.0.2"
        buildConfigField("String", "BACKEND_URL", "\"$backendUrl\"")
    }

    // Three versions from the same code:
    //  usb   = with the WhatsApp notification reader (names new files) and the cache helper (clears
    //          the cache of other apps, an accessibility service). Install over USB (adb): Play Protect
    //          blocks an APK with either of them when it is opened from WhatsApp, Files or a browser
    //          (India fraud protection).
    //  share = without both, so it installs from WhatsApp or Files. Names come from chat import.
    //  play  = for Google Play (bundlePlayRelease): with the reader, without the cache helper, for
    //          which Play wants a declaration and a video, and without "Allow cleaning" on the Google
    //          page until Google has checked the app (see Google.cleans).
    flavorDimensions += "install"
    productFlavors {
        create("usb") {
            dimension = "install"
            versionNameSuffix = "-usb"
            buildConfigField("boolean", "GOOGLE_CLEANING", "true")
            buildConfigField("boolean", "WA_READER", "true")
            buildConfigField("boolean", "CACHE_HELPER", "true")
        }
        create("share") {
            dimension = "install"
            versionNameSuffix = "-share"
            buildConfigField("boolean", "GOOGLE_CLEANING", "true")
            buildConfigField("boolean", "WA_READER", "false")
            buildConfigField("boolean", "CACHE_HELPER", "false")
        }
        create("play") {
            dimension = "install"
            buildConfigField("boolean", "GOOGLE_CLEANING", "false")
            buildConfigField("boolean", "WA_READER", "true")
            buildConfigField("boolean", "CACHE_HELPER", "false")
        }
    }

    signingConfigs {
        if (keyProps.getProperty("storeFile") != null) {
            create("upload") {
                storeFile = rootProject.file(keyProps.getProperty("storeFile"))
                storePassword = keyProps.getProperty("storePassword")
                keyAlias = keyProps.getProperty("keyAlias")
                keyPassword = keyProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("upload") ?: signingConfigs.getByName("debug")
        }
    }
}

dependencies {
    // The only library: Google's own sign-in window, for cleaning Drive and Gmail.
    implementation("com.google.android.gms:play-services-auth:22.0.0")
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}
