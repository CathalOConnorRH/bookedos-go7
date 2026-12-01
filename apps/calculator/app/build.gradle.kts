// SPDX-License-Identifier: AGPL-3.0-only
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.bookedos.calculator"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.bookedos.calculator"
        // Built for BookedOS on the Go 7. Nothing older ever runs it.
        minSdk = 34
        targetSdk = 36
        // Raise versionCode with any change the launcher shows (name, icon): it caches both until the version changes.
        versionCode = 7
        versionName = "1.1.3"
    }

    buildTypes {
        release { isMinifyEnabled = false }
        debug {
            isMinifyEnabled = false
            // Not debuggable, as the other Booked apps: a debuggable app runs in a slow mode and is never compiled.
            //   -Pdebuggable=true   a debuggable build, for a debugger
            isDebuggable = (project.findProperty("debuggable") as String?)?.toBoolean() ?: false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions { unitTests { isIncludeAndroidResources = true; isReturnDefaultValues = true } }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

// No AndroidX, no Material, no Google libraries: plain framework views, platform SQLite and HttpsURLConnection.
dependencies {
    implementation(project(":core"))
    implementation(project(":booked-ui"))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
