#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Build the launcher search helper into a dex: tools/launcher-searchfix/out/classes3.dex
#   sh tools/launcher-searchfix/build.sh
cd tools/launcher-searchfix || exit 1
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
SDK=$HOME/Library/Android/sdk; BT=$(ls -d $SDK/build-tools/* | tail -1); JAR=$SDK/platforms/android-36/android.jar
rm -rf out && mkdir -p out/stubs out/classes
"$JAVA_HOME/bin/javac" -nowarn --release 17 -cp "$JAR" -d out/stubs stubs/android/app/search/*.java || exit 1
"$JAVA_HOME/bin/javac" -nowarn --release 17 -cp "$JAR:out/stubs" -d out/classes src/com/bookedos/launcher/SearchFix.java || exit 1
"$BT/d8" --release --min-api 35 --lib "$JAR" --classpath out/stubs --output out out/classes/com/bookedos/launcher/SearchFix.class || exit 1
mv out/classes.dex out/classes3.dex && ls -la out/classes3.dex
