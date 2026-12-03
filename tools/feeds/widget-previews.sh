#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Feeds' widget previews (the Widgets sheet's pictures), drawn by the widgets' own code on sample content, light and dark:
# runs WidgetPreviewTest, then copies its pictures into the app's res. Run after changing a widget's layout or text.
set -e
APP=$(cd "$(dirname "$0")/../../apps/feeds" && pwd)
cd "$APP"
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew -q :app:testDebugUnitTest --tests '*WidgetPreviewTest*'
mkdir -p app/src/main/res/drawable-nodpi app/src/main/res/drawable-night-nodpi
for n in wprev_unread wprev_headlines; do
  cp app/build/previews/$n.png app/src/main/res/drawable-nodpi/$n.png
  cp app/build/previews/$n-night.png app/src/main/res/drawable-night-nodpi/$n.png
done
echo "previews copied into $APP/app/src/main/res"
