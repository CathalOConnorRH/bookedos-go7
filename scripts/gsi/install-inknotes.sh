#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-only
# Everything the notes app needs on the device, in one pass.
#
#   1. the daemon that serves the fast path to ANY app rather than only to epdsettings
#   2. the per-package fast path test, against the candidate, before it goes near /system
#   3. the existing daemon test suites, so the new path did not break the old one
#   4. the app itself
#
# Anything that fails stops the run, and the daemon is only installed once its own test has
# passed. epdbridge is an init service (class core), so even a botched run leaves the device with
# a working daemon after a reboot.
#
#   scripts/gsi/install-inknotes.sh              install and verify
#   scripts/gsi/install-inknotes.sh --app-only   just rebuild and reinstall the app
set -eu
cd "$(dirname "$0")/../.."
JH="/Applications/Android Studio.app/Contents/jbr/Contents/Home"

awake() {
  local w; w=$(adb shell 'dumpsys power 2>/dev/null | grep -m1 mWakefulness=' | tr -d '\r' | tr -d ' ')
  local l; l=$(adb shell 'dumpsys trust 2>/dev/null | grep -oE "deviceLocked=[01]" | head -1' | tr -d '\r')
  echo "device: $w $l"
  case "$w" in *Awake*) ;; *) echo "The screen is asleep. Wake and unlock it, then run this again."; exit 1;; esac
  case "$l" in *=1) echo "The device is locked. Unlock it, then run this again."; exit 1;; esac
}

if [ "${1:-}" != "--app-only" ]; then
  echo "=== 0. device state ==="
  awake

  echo
  echo "=== 1. build the daemon ==="
  ./tools/epdbridge/build.sh

  echo
  echo "=== 2. per-package fast path test, on the CANDIDATE ==="
  ./scripts/gsi/bridge-padrect-test.sh

  echo
  echo "=== 3. install the daemon ==="
  cp tools/epdbridge/epdbridge.new /tmp/epdbridge.candidate
  adb push tools/epdbridge/epdbridge.new /data/local/tmp/newbridge >/dev/null
  adb shell '
    set -e
    mount -o rw,remount /
    cp /system/bin/epdbridge /data/local/tmp/epdbridge.previous
    stop epdbridge
    sleep 1
    cp /data/local/tmp/newbridge /system/bin/epdbridge
    chmod 755 /system/bin/epdbridge
    chcon u:object_r:system_file:s0 /system/bin/epdbridge
    rm -f /data/local/tmp/newbridge
    mount -o ro,remount /
    start epdbridge
  '
  sleep 4
  adb pull /data/local/tmp/epdbridge.previous tools/epdbridge/epdbridge.before-inknotes >/dev/null 2>&1 || true
  echo "previous binary saved to tools/epdbridge/epdbridge.before-inknotes"

  echo
  echo "=== 4. the existing suites must still pass ==="
  for t in bridge-newkeys-test.sh bridge-waveclean-test.sh bridge-liveconfig-test.sh bridge-scrollclean-test.sh; do
    [ -f "scripts/gsi/$t" ] || continue
    echo "--- $t"
    ./scripts/gsi/"$t" || { echo "FAILED: $t"; exit 1; }
  done
fi

echo
echo "=== 5. build and install the app ==="
cd apps/inknotes
JAVA_HOME="$JH" ./gradlew :app:assembleDebug -q
cd ../..
adb install -r apps/inknotes/app/build/outputs/apk/debug/app-debug.apk

echo
echo "=== state ==="
adb shell 'mount | grep -E "^/dev/block/dm-0 on / " ; pm path com.bookedos.inknotes' | tr -d '\r'
adb shell 'logcat -d -s epdbridge 2>/dev/null | tail -5' | tr -d '\r'
echo
echo "Done. Open Ink Notes from the launcher."
