// SPDX-License-Identifier: AGPL-3.0-only
// Toolchain pinned to the versions the other apps here use (apps/clock, apps/updater). The library plugin is here for
// :booked-ui, which applies its plugins by id and takes their versions from this root.
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
}
