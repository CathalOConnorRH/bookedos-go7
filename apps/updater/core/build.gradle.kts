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

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    // the tests read the boot guard script and the repository's docker tool wrapper by path
    systemProperty("updater.dir", rootProject.projectDir.absolutePath)
    systemProperty("repo.dir", rootProject.projectDir.parentFile.parentFile.absolutePath)
    testLogging { events("failed", "skipped") }
}
