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

rootProject.name = "appsetup"
// core: the pins, the signed microG index, the F-Droid lookup and the journal, with no Android dependency, so all of
// it is tested on the Mac.
// app: the App stores & microG pages, the downloads and the installs, one APK (a priv-app in the image).
// booked-ui: the shared house style library, taken as a source project (libs/booked-ui/README.md).
include(":core")
include(":app")
include(":booked-ui")
project(":booked-ui").projectDir = file("../../libs/booked-ui/lib")
