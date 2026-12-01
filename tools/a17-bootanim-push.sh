#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Put the boot animation package on the Android 17 reader (the image recipe bakes the same file).
#   sh tools/a17-bootanim-push.sh
cd "$(dirname "$0")/.." || exit 1
a() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
SRC=downloads/bootanim/bookedos-blink-bootanimation.zip
DST=/system/product/media/bootanimation.zip
[ "$(a shell id -u | tr -d '\r')" = 0 ] || { echo "!! adb is not root"; exit 1; }
a push "$SRC" /data/local/tmp/bootanimation.zip >/dev/null || exit 1
a shell "mount -o remount,rw / && echo remount_rw_ok" | tr -d '\r' | grep -q remount_rw_ok || { echo "!! could not remount / read-write; nothing changed"; exit 1; }
a shell "cp /data/local/tmp/bootanimation.zip $DST && chmod 644 $DST && chcon u:object_r:system_file:s0 $DST && sync; rm -f /data/local/tmp/bootanimation.zip; mount -o remount,ro / 2>/dev/null; ls -lZ $DST; unzip -l $DST | tail -1"
