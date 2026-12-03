#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# The widget picker's previews: the five widgets drawn by their real code with the sample forecast (ScreensTest,
# light and dark at the Go 7's size) copied into res as wprev_<kind>.png (drawable-nodpi by day, drawable-night-nodpi
# at night). Run after any widget design change:  sh tools/weather/widget-previews.sh
cd "$(dirname "$0")/../../apps/weather" || exit 1
JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}" ./gradlew -q :app:testDebugUnitTest --tests '*ScreensTest.light' --tests '*ScreensTest.dark' || exit 1
R=app/src/main/res; mkdir -p $R/drawable-nodpi $R/drawable-night-nodpi
for k in small temperature next_hours today full; do
  cp app/build/screens/preview-light-$k.png $R/drawable-nodpi/wprev_$k.png
  cp app/build/screens/preview-dark-$k.png $R/drawable-night-nodpi/wprev_$k.png
done
ls -la $R/drawable-nodpi/wprev_* $R/drawable-night-nodpi/wprev_*
