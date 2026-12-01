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

rootProject.name = "weather"
// core: the providers' answers read into a forecast (Open-Meteo forecast, geocoding and air quality, the weather.gov
// alerts, ipapi.co), units, freshness, the request rules, places and the cache file, with no Android dependency, so
// all of it is tested on the Mac against fixtures.
// app: the pages (Now, Hours, Days, Places, Settings), the network, the widgets and their shared job.
// booked-ui: the shared house style library, taken as a source project (libs/booked-ui/README.md).
include(":core")
include(":app")
include(":booked-ui")
project(":booked-ui").projectDir = file("../../libs/booked-ui/lib")
