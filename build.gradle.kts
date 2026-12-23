buildscript {
    // AGP 9 has built-in Kotlin; this line selects the Kotlin version it uses.
    dependencies { classpath(libs.kotlin.gradle) }
}
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.ksp) apply false
}
