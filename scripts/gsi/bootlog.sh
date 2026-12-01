#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Wait for the reader ($BOOKEDOS_SERIAL, or adb's only device) on adb, then record its boot logs.
OUT=reports/los-boot
mkdir -p "$OUT"
while ! adb devices 2>/dev/null | grep -qE "^${BOOKEDOS_SERIAL:-[^[:space:]]+}\s+device"; do sleep 1; done
echo "device seen $(date +%T)" > "$OUT/seen.txt"
adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} shell getprop > "$OUT/props.txt" 2>&1
adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} logcat -b all -v threadtime > "$OUT/logcat.txt" 2>&1 &
LC=$!
for i in $(seq 1 90); do
  sleep 2
  adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} logcat -b kernel -d > "$OUT/kernel.txt" 2>/dev/null
  adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} shell "getprop sys.boot_completed; getprop ro.build.version.release; getprop ro.lineage.version; getprop vold.decrypt; getprop ro.crypto.state; getprop ro.crypto.type" > "$OUT/state.txt" 2>&1
  adb devices 2>/dev/null | grep -qE "^${BOOKEDOS_SERIAL:-[^[:space:]]+}\s+device" || { echo "device gone at $(date +%T) after $((i*2))s" >> "$OUT/seen.txt"; break; }
done
kill $LC 2>/dev/null
echo "done $(date +%T)" >> "$OUT/seen.txt"
