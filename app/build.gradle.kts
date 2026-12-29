plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI sets RELEASE_TAG (e.g. v1.0.1) on tag builds and GITHUB_RUN_NUMBER on every build.
// versionCode always grows, so Android accepts each new build as an update.
val releaseTag: String? = System.getenv("RELEASE_TAG")?.removePrefix("v")?.takeIf { it.isNotBlank() }
val runNumber: Int? = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()

// APK file name: Krish-Game-Space-debug.apk
base {
    archivesName.set("Krish-Game-Space")
}

android {
    namespace = "com.krish.advancegamespace"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.krish.advancegamespace"
        minSdk = 26
        targetSdk = 34
        versionCode = runNumber ?: 1
        versionName = releaseTag ?: "1.0.0"
    }

    // Same key for every build, so an update installs over the old app (signature must match).
    signingConfigs {
        create("fixed") {
            storeFile = file("advance-game-space.jks")
            storePassword = "advancegs-2026"
            keyAlias = "advance"
            keyPassword = "advancegs-2026"
        }
    }

    buildTypes {
        debug { signingConfig = signingConfigs.getByName("fixed") }
        release { signingConfig = signingConfigs.getByName("fixed") }
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core:1.13.1")
}
