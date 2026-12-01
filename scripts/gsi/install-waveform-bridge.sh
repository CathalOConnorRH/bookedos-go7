#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-only
# Install the 2026-09-17 waveform build of epdbridge, and leave / read-only again.
#
# What this build adds (all off by default, nothing changes until a key is set):
#   wave_ok      widened from {1,2,4,5} to 1..12, after measuring every one of them
#   wave_big=N   the waveform the periodic full clean uses (default GC16 = 2)
#   wave_dither=1 sets EPDC_FLAG_USE_DITHERING_Y1 on paints (Onyx's DU_QUALITY)
#   previous-stroke union in the pen-up cleanup (Onyx's own rule; always on)
#   "waves in force" log line so the effective waveforms are visible
#
# Backup of the binary currently on the device:
#   tools/epdbridge/epdbridge.before-waveforms-0917
#
#   install:   scripts/gsi/install-waveform-bridge.sh
#   roll back: scripts/gsi/install-waveform-bridge.sh --rollback
#
# NOTE: / is currently mounted rw (left over from probing whether install was possible).
# This script remounts it ro at the end either way, so running it also tidies that up.
# If you would rather not install at all, a reboot restores ro on its own.
set -eu
cd "$(dirname "$0")/../.."
SRC=tools/epdbridge/epdbridge.new
[ "${1:-}" = "--rollback" ] && SRC=tools/epdbridge/epdbridge.before-waveforms-0917
[ -f "$SRC" ] || { echo "missing $SRC"; exit 1; }
echo "installing $SRC -> /system/bin/epdbridge"
adb push "$SRC" /data/local/tmp/newbridge >/dev/null
adb shell '
  set -e
  mount -o rw,remount /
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
echo "--- state after install:"
adb shell 'mount | grep -E "^/dev/block/dm-0 on / "; getprop init.svc.epdbridge; ls -lZ /system/bin/epdbridge' 2>/dev/null | tr -d '\r'
echo "--- waveforms the daemon reports (appears on the first foreground change):"
adb shell 'logcat -d -s epdbridge 2>/dev/null | grep -F "waves in force" | tail -2' 2>/dev/null | tr -d '\r'
