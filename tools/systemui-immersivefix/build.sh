#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Build the full-screen notice filter into a dex: tools/systemui-immersivefix/out/classes4.dex
#   sh tools/systemui-immersivefix/build.sh
cd "$(dirname "$0")" || exit 1
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
SDK=$HOME/Library/Android/sdk; BT=$(ls -d $SDK/build-tools/* | tail -1); JAR=$SDK/platforms/android-36/android.jar
rm -rf out && mkdir -p out/classes
"$JAVA_HOME/bin/javac" -nowarn --release 17 -cp "$JAR" -d out/classes src/com/bookedos/systemui/ImmersiveFilter.java || exit 1
"$BT/d8" --release --min-api 35 --lib "$JAR" --output out out/classes/com/bookedos/systemui/ImmersiveFilter.class || exit 1
mv out/classes.dex out/classes4.dex && ls -la out/classes4.dex
