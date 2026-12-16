#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Build the standalone Color 7 test activity with the Android SDK and a debug key.
set -eu

if [ "$#" -ne 2 ]; then
    echo "Usage: $0 ANDROID_DEBUG_KEYSTORE OUTPUT_APK" >&2
    exit 2
fi
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK path}"
sdk_tools=$ANDROID_HOME/build-tools/36.0.0
android_jar=$ANDROID_HOME/platforms/android-36/android.jar
sources=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
repo=$(CDPATH= cd -- "$sources/../../../.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/res/drawable-nodpi" "$work/generated" "$work/classes" "$work/dex"
cp "$repo/apps/epdsettings/app/src/main/res/raw/screen_off.png" "$work/res/drawable-nodpi/"
"$sdk_tools/aapt2" compile --dir "$work/res" -o "$work/resources.zip"
"$sdk_tools/aapt2" link -I "$android_jar" --manifest "$sources/AndroidManifest.xml" \
    --java "$work/generated" -o "$work/resources.apk" "$work/resources.zip"
javac --release 11 -classpath "$android_jar" -d "$work/classes" \
    "$work/generated/com/bookedos/sleepscreen/R.java" "$sources/"*.java
jar cf "$work/classes.jar" -C "$work/classes" .
"$sdk_tools/d8" --min-api 30 --lib "$android_jar" --output "$work/dex" "$work/classes.jar"
(cd "$work/dex" && zip -q "$work/resources.apk" classes.dex)
"$sdk_tools/zipalign" -f 4 "$work/resources.apk" "$work/aligned.apk"
"$sdk_tools/apksigner" sign --ks "$1" --ks-key-alias androiddebugkey \
    --ks-pass pass:android --key-pass pass:android --out "$2" "$work/aligned.apk"
"$sdk_tools/apksigner" verify "$2"
