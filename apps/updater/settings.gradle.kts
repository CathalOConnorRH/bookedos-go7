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

rootProject.name = "updater"
// core: the update engine's logic with no Android dependency, so every part of it is tested on the Mac.
// app: the Updates screen and the root entry point (engine/EngineMain, run by init through app_process), one APK.
include(":core")
include(":app")
// booked-ui: the shared house style library, taken as a source project (libs/booked-ui/README.md).
include(":booked-ui")
project(":booked-ui").projectDir = file("../../libs/booked-ui/lib")
