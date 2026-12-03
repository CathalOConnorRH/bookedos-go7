// SPDX-License-Identifier: AGPL-3.0-only
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

// Reader's engine, shared without moving it (the Feeds design, finding 2): its engine/
// folder and data/Typography.kt are copied into build/reflow-src before each build, so Feeds pages articles with the
// same code Reader pages books with. Nothing else of Reader is reachable.
val readerSrc = file("../../reader/app/src/main/java")
val reflowSrc = layout.buildDirectory.dir("reflow-src")
val copyEngine by tasks.registering(Sync::class) {
    from(readerSrc) { include("com/bookedos/reader/engine/**", "com/bookedos/reader/data/Typography.kt") }
    into(reflowSrc)
}
// Reader's four reading families (SIL Open Font License, the OFL texts with them), into Feeds' own assets: an app never
// reads another app's files.
val readerFonts = file("../../reader/app/src/main/assets/fonts/reading")
val reflowAssets = layout.buildDirectory.dir("reflow-assets")
val copyFonts by tasks.registering(Sync::class) {
    from(readerFonts) { into("fonts/reading") }
    into(reflowAssets)
}

android {
    namespace = "com.bookedos.reflow"
    compileSdk = 36
    defaultConfig { minSdk = 34 }
    sourceSets { getByName("main") { java.srcDir(reflowSrc); assets.srcDir(reflowAssets) } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

tasks.matching { it.name.startsWith("compile") || it.name.startsWith("extract") || it.name.contains("Sources") }.configureEach { dependsOn(copyEngine, copyFonts) }
