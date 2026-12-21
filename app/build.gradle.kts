import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.silas.socialviewer"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.silas.socialviewer"
        minSdk = 26
        targetSdk = 35
        // Increases with every CI run, so each new APK installs as an update.
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "0.2.0"
    }

    // A stable key (from the CI secrets SIGNING_KEYSTORE_B64 / SIGNING_PASSWORD) lets new APKs update
    // the installed app instead of requiring an uninstall, which would wipe the follow list.
    val keystore = System.getenv("SIGNING_KEYSTORE")?.let(::file)?.takeIf { it.exists() }
    signingConfigs {
        if (keystore != null) {
            create("stable") {
                storeFile = keystore
                storePassword = System.getenv("SIGNING_PASSWORD")
                keyAlias = "socialviewer"
                keyPassword = System.getenv("SIGNING_PASSWORD")
            }
        }
    }
    val signing = if (keystore != null) signingConfigs.getByName("stable") else signingConfigs.getByName("debug")

    buildTypes {
        debug {
            signingConfig = signing
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signing
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Real org.json in JVM unit tests (Android's is a stub there).
    testImplementation("org.json:json:20240303")
    // Document-start scripts for the feed check (the only runtime dependency).
    implementation("androidx.webkit:webkit:1.12.1")
    testImplementation("junit:junit:4.13.2")
}
