# booked-ui (libs/booked-ui, package com.bookedos.ui)

The shared house style of the Booked apps (docs/specs/BOOKED-APPS-PLAN.md section 2), narrow on purpose. Plain
framework views in Kotlin: no Compose, no AndroidX, no Material, no Google libraries. compileSdk 36, minSdk 34.

## What is in it
- `Palette`: INK, PAPER, CHROME, HAIRLINE, OUTLINE, DISABLED; light, and dark (white ink on black, BookedNotes'
  values) following the system Dark theme. `Palette.apply(activity)` first in onCreate; leave uiMode out of the
  activity's configChanges so a theme change recreates it.
- `Ui`: measures (56 dp header, 64 dp tabs and action area, 48 dp targets, 20 dp margins), type helpers (`text`,
  `digits` with tabular figures), buttons (filled = main or chosen, outlined = the rest), inset handling.
  `Ui.dpText` grows a row with the font scale: large type shows fewer rows, never smaller controls.
- `Icon` and `IconDrawable`: our own paths on a 24 unit grid (tape, currency, units, settings, backspace, swap,
  close, back, previous, next, pin, pinned, check, delete, copy, label, export, refresh, info, add).
- `HeaderView` (with `setNavigation`: the system pages' back arrow, `Icon.ARROW_BACK`, left of the title; hidden by
  default), `ActionRow`, `TabBarView` (chosen tab filled and marked selected for accessibility).
- `SheetHost` and `Sheet`: same-window sheets with a fixed Confirm/Cancel foot; the content under an open sheet loses
  input, keyboard focus and accessibility focus until it closes. `SheetHost.confirm` is the in-window confirm. A sheet
  that holds a paged list is made with `scrolls = false`.
- `PagedListView` and `Paging`: Previous / n of m / Next (48 dp buttons; `hideSinglePage` drops the bar when all fits), the device's page keys (PAGE_UP, PAGE_DOWN), never fling;
  volume keys are left alone. `showIndex` opens on the page of a chosen item.
- `Rows`: list and settings rows, and the `Toggle` switch.
- `DaemonRegion`: an app's own region requests to the e-ink daemon (BookedClock's Panel.kt, made app-neutral). Does
  nothing until `attach()`, and nothing at all without /system/bin/epdbridge.

## How an app takes it
A source project in the app's own Gradle build (each app here is a separate Gradle project with its own wrapper). In
the app's `settings.gradle.kts`:

```kotlin
include(":booked-ui")
project(":booked-ui").projectDir = file("../../libs/booked-ui/lib")
```

in the app's root `build.gradle.kts`, the library plugin beside the others (lib/build.gradle.kts applies plugins by id
without versions, so it builds with the host's AGP and Kotlin):

```kotlin
alias(libs.plugins.android.library) apply false
```

and in the app module `implementation(project(":booked-ui"))`. apps/calculator is the first user, apps/updater (1.3.0) the second. An included build
(`includeBuild`) was not used: it would need dependency substitution and a second copy of the toolchain pins, and a
source project gives the same result with one line.

Existing apps keep their own Design.kt and move to this one at a time later, with before and after screenshots.

## Build and test on its own
`JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew :lib:testDebugUnitTest :sample:assembleDebug`
(5 tests, the paging arithmetic; the views are exercised by apps/calculator's Robolectric tests and screenshots.)

The sample app (com.bookedos.uisample) shows every part on one screen, for the light, dark and largest-font check on
the device. Not yet checked on the device.
