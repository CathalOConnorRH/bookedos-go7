#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-only
# Install the BooxOS Settings RRO to /system/system_ext/overlay and leave / read-only.
#
# It is a STATIC overlay, so `adb install -r` is refused ("static and cannot be upgraded")
# and the APK has to be replaced in place. A reboot is required: static overlays are scanned
# at boot and the package manager will not re-read the file otherwise.
#
# Current contents (overlays/booxos-settings/res/values/):
#   config_show_sim_info=false     no Phone number / IMEI / EID / SIM status on About
#   config_show_call_volume=false  no Call volume slider in Sound & vibration
#
# Backup of whatever is on the device now goes to
#   overlays/booxos-settings/build/BooxOsSettingsOverlay.on-device-backup.apk
#
#   install:   scripts/gsi/install-settings-overlay.sh
#   roll back: scripts/gsi/install-settings-overlay.sh --rollback
set -eu
cd "$(dirname "$0")/../.."
DIR=overlays/booxos-settings/build
DST=/system/system_ext/overlay/BooxOsSettingsOverlay.apk
SRC=$DIR/BooxOsSettingsOverlay.apk
[ "${1:-}" = "--rollback" ] && SRC=$DIR/BooxOsSettingsOverlay.on-device-backup.apk
[ -f "$SRC" ] || { echo "missing $SRC"; exit 1; }

if [ "${1:-}" != "--rollback" ]; then
  echo "backing up the on-device overlay"
  adb pull "$DST" "$DIR/BooxOsSettingsOverlay.on-device-backup.apk" >/dev/null
fi

echo "installing $SRC -> $DST"
adb push "$SRC" /data/local/tmp/newoverlay.apk >/dev/null
adb shell '
  set -e
  mount -o rw,remount /
  cp /data/local/tmp/newoverlay.apk '"$DST"'
  chmod 644 '"$DST"'
  chcon u:object_r:system_file:s0 '"$DST"'
  rm -f /data/local/tmp/newoverlay.apk
  mount -o ro,remount /
'
echo "--- state:"
adb shell 'mount | grep -E "^/dev/block/dm-0 on / "; ls -lZ '"$DST" 2>/dev/null | tr -d '\r'
echo
echo "A REBOOT IS REQUIRED: static overlays are only scanned at boot."
echo "  adb reboot"
