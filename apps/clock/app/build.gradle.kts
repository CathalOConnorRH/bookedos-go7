// SPDX-License-Identifier: AGPL-3.0-only
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.bookedos.clock"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.bookedos.clock"
        // Built for one device, the Go 7 on the Android 17 image, and baked into it. Nothing older ever runs it.
        minSdk = 34
        targetSdk = 36
        // Raise versionCode with any change the launcher shows (name, icon): it keeps its own cache of both and reads
        // them again only when the version or the install time changes, and a priv-app push changes neither (2026-09-23,
        // the rename to "Clock" still showed "BookedClock"). versionName is what the About line reads.
        versionCode = 8
        versionName = "1.2.2"
    }

    buildTypes {
        release { isMinifyEnabled = false }
        debug {
            isMinifyEnabled = false
            // Not debuggable since 2026-10-02 ("Yes for all"): Android runs a debuggable app in a slow mode and
            // never compiles it. Same build type, same key. A system app: the switch takes at a restart of the device,
            // then `cmd package compile -m speed -f com.bookedos.clock`.
            //   -Pdebuggable=true   a debuggable build (the one installed until 2026-10-01), for a debugger
            isDebuggable = (project.findProperty("debuggable") as String?)?.toBoolean() ?: false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The schedule is java.time and the store is org.json on a real Context: Robolectric runs both on this machine.
    testOptions { unitTests { isIncludeAndroidResources = true; isReturnDefaultValues = true } }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

// No AndroidX, no Material: plain framework views and the platform's own notification and alarm APIs. The app is a
// system app on one image, so every byte and every library is something that has to keep working through its updates.
dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
