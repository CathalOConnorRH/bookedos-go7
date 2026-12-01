// SPDX-License-Identifier: AGPL-3.0-only
// Toolchain pinned to the versions the other apps here use (apps/epdsettings).
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
}
