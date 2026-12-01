// SPDX-License-Identifier: AGPL-3.0-only
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Applied by id with no version: the including build's root (libs/booked-ui, or an app such as apps/calculator) puts
// the Android and Kotlin plugins on the classpath, so the library always builds with its host's toolchain.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bookedos.ui"
    compileSdk = 36

    defaultConfig {
        minSdk = 34
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions { unitTests { isReturnDefaultValues = true } }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

// No AndroidX, no Material, no Google libraries: plain framework views only.
dependencies {
    testImplementation("junit:junit:4.13.2")
}
