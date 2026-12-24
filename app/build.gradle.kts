plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

fun env(name: String): String? = providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }

android {
    namespace = "io.github.shekhmuhsen.opendashcam"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "io.github.shekhmuhsen.opendashcam"
        minSdk = 31
        targetSdk = 37
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        versionCode = env("BUILD_NUMBER")?.toInt() ?: 1
        versionName = env("RELEASE_VERSION") ?: "0.0.${env("BUILD_NUMBER") ?: "1"}"
    }

    // The emulator test points this at its own small server.
    defaultConfig.buildConfigField("String", "UPDATE_URL", "\"${env("UPDATE_URL") ?: "https://api.github.com/repos/Shekh-Muhsen/OpenDashCam/releases/latest"}\"")

    // The workflows decode the keystore from GitHub Secrets into a temporary file.
    val keyFile = env("KEYSTORE_FILE")
    if (keyFile != null) {
        signingConfigs.create("ci") {
            storeFile = file(keyFile)
            storeType = "PKCS12"
            storePassword = env("KEYSTORE_PASSWORD")
            keyAlias = "opendashcam"
            keyPassword = env("KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        debug {
            // Lets test builds and store releases live side by side.
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
            if (keyFile != null) signingConfig = signingConfigs.getByName("ci")
        }
        release {
            isMinifyEnabled = false
            if (keyFile != null) signingConfig = signingConfigs.getByName("ci")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    lint { abortOnError = true }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.service)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore)
    implementation(libs.media3.muxer)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.maplibre)
    implementation(libs.okhttp)
    // Lets Hilt read code from this Kotlin version.
    ksp(libs.kotlin.metadata)
    annotationProcessor(libs.kotlin.metadata)
    implementation(libs.vosk)
    implementation(libs.work)
    implementation(project(":brouter"))
    testImplementation(libs.junit)
}
