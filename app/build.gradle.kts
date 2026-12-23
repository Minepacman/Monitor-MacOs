plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.minepacman.monitormac"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "io.github.minepacman.monitormac"
        minSdk = 26          // Android 8; la refraccion se activa desde Android 13
        targetSdk = 37
        versionCode = 4
        versionName = "1.2.0"
    }
    // La clave de publicacion vive fuera del repositorio; sin ella se usa la local.
    val keyFile = System.getenv("PANEL_KEYSTORE")
    if (keyFile != null) signingConfigs.create("publica") {
        storeFile = file(keyFile)
        storePassword = System.getenv("PANEL_KEYSTORE_PASS")
        keyAlias = "panel"
        keyPassword = System.getenv("PANEL_KEYSTORE_PASS")
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName(if (keyFile != null) "publica" else "debug")
        }
    }
    buildFeatures { compose = true }
    lint { checkReleaseBuilds = false }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("io.github.kyant0:backdrop:2.0.2")
    implementation("io.github.kyant0:shapes:1.2.1")
}
