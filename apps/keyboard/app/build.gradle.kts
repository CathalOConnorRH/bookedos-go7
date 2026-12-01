// SPDX-License-Identifier: AGPL-3.0-only
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.bookedos.keyboard"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.bookedos.keyboard"
        // Built for one device, the Go 7 on the Android 17 image (SDK 37). Nothing older ever runs it.
        minSdk = 34
        targetSdk = 36
        versionCode = 4
        versionName = "0.1.2"
    }

    buildTypes {
        release { isMinifyEnabled = false }
        debug {
            isMinifyEnabled = false
            // Not debuggable, as the other apps since 2026-10-02: Android runs a debuggable app in a slow mode and never
            // compiles it.   -Pdebuggable=true   a debuggable build, for a debugger
            isDebuggable = (project.findProperty("debuggable") as String?)?.toBoolean() ?: false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The word list is read raw, as it ships (already compact); compressing it again buys nothing and costs a copy.
    androidResources { noCompress += listOf("wl", "ng") }

    testOptions { unitTests { isIncludeAndroidResources = true; isReturnDefaultValues = true } }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

// No AndroidX, no Material: plain framework views, as the other apps of the build.
dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
