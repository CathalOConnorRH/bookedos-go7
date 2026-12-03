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

rootProject.name = "feeds"
// core: feeds read (RSS, RDF, Atom, JSON Feed), OPML, discovery, sanitizing and webpage text, with no Android
// dependency, tested on the Mac against fixtures.
// reflow: Reader's book engine (apps/reader engine/ and data/Typography.kt) compiled as a library, so articles are laid
// out in pages exactly as books are. The files stay in Reader; this module copies them in at build time.
// app: the screens, the database, refresh, pictures, widgets.
// booked-ui: the shared house style library (libs/booked-ui/README.md).
include(":core")
include(":reflow")
include(":app")
include(":booked-ui")
project(":booked-ui").projectDir = file("../../libs/booked-ui/lib")
