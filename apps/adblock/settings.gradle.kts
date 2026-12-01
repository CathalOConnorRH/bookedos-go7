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

rootProject.name = "adblock"
// core: the block list matcher, the DNS packets, your blocks and exceptions, the recently blocked log and the day's
// counts, with no Android dependency, so all of it is tested on the Mac. Matcher and packets come from the ESP32
// AdBlocker's Android app (esp32-adblocker/android, its away blocking), same rules as the firmware.
// app: the Ad blocker pages and the on-device DNS filter (a VpnService that carries DNS only).
// booked-ui: the shared house style library, taken as a source project (libs/booked-ui/README.md).
include(":core")
include(":app")
include(":booked-ui")
project(":booked-ui").projectDir = file("../../libs/booked-ui/lib")
