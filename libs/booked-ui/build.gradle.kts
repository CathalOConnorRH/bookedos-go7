// SPDX-License-Identifier: AGPL-3.0-only
// Toolchain pinned to the versions the apps use (apps/clock, apps/updater). lib/build.gradle.kts applies its plugins by
// id with no version, so whichever build includes it (this one, or an app's) supplies them from its root.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
}
