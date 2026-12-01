// SPDX-License-Identifier: AGPL-3.0-only
pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "booked-ui"
// lib: the shared views (package com.bookedos.ui). An app takes it as a source project; its settings.gradle.kts has
//   include(":booked-ui"); project(":booked-ui").projectDir = file("../../libs/booked-ui/lib")
// sample: one screen with every part, to check light, dark and the largest font on the device.
include(":lib")
include(":sample")
