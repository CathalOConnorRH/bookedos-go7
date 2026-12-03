// SPDX-License-Identifier: AGPL-3.0-only
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

// jsoup (MIT, plain Java, no native code): the lenient HTML and XML parser under the feed reader, Readability's port,
// sanitizing and discovery. Real feeds and pages are often malformed; one forgiving parser for all of them.
dependencies {
    implementation(libs.jsoup)
    testImplementation(libs.junit)
}

tasks.test {
    testLogging { events("failed", "skipped") }
}
