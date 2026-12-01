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

rootProject.name = "calculator"
// core: the arithmetic, percent rule, units, exchange-rate maths, the ECB feed parser and fetcher, with no Android
// dependency, so all of it is tested on the Mac.
// app: the three pages (Tape, Currency, Units), the tape database and the rates repository, one APK.
// booked-ui: the shared house style library, taken as a source project (libs/booked-ui/README.md).
include(":core")
include(":app")
include(":booked-ui")
project(":booked-ui").projectDir = file("../../libs/booked-ui/lib")
