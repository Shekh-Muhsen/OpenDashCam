plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

fun env(name: String): String? = providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }

android {
    namespace = "io.github.shekhmuhsen.opendashcam"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "io.github.shekhmuhsen.opendashcam"
        minSdk = 31
        targetSdk = 37
        versionCode = env("BUILD_NUMBER")?.toInt() ?: 1
        versionName = env("RELEASE_VERSION") ?: "0.0.${env("BUILD_NUMBER") ?: "1"}"
    }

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
    buildFeatures { compose = true }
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
    implementation(libs.camera.view)
    testImplementation(libs.junit)
}
