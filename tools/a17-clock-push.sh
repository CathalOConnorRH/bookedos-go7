#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Put BookedClock (apps/clock) into /system/priv-app on the Android 17 reader, with its three system files.
#
#   sh tools/a17-clock-push.sh
#
# NEVER `pm install` / `adb install` it once it is in /system: a /data copy shadows /system/priv-app and loses the
# privileged permission (the ring screen then only shows as a banner while the device is in use). This script
# removes any /data copy first. The APK is replaced in place by rename, and every push is followed by a device
# restart: the old manifest and compiled code stay in force until the package is rescanned at boot.
cd "$(dirname "$0")/.." || exit 1
APK=apps/clock/app/build/outputs/apk/debug/app-debug.apk
DIR=/system/priv-app/BookedClock
DST=$DIR/BookedClock.apk
PKG=com.bookedos.clock
a() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
[ -f "$APK" ] || { echo "!! build it first: cd apps/clock && ./gradlew assembleDebug"; exit 1; }
[ "$(a shell id -u | tr -d '\r')" = 0 ] || { echo "!! adb is not root"; exit 1; }
if a shell pm path $PKG 2>/dev/null | grep -q /data/app; then
  echo "removing the /data copy (it would shadow the system one)"; a shell pm uninstall $PKG
fi
a shell "[ -f $DST ] && cat $DST" > apps/clock/system/BookedClock.rollback.apk 2>/dev/null
[ -s apps/clock/system/BookedClock.rollback.apk ] || rm -f apps/clock/system/BookedClock.rollback.apk
a shell "mount -o remount,rw / && echo remount_rw_ok" | tr -d '\r' | grep -q remount_rw_ok || { echo "!! could not remount /"; exit 1; }
a push "$APK" /data/local/tmp/bookedclock.apk >/dev/null
a push apps/clock/system/privapp-permissions-bookedclock.xml /data/local/tmp/bc-privapp.xml >/dev/null
a push apps/clock/system/sysconfig-bookedclock.xml /data/local/tmp/bc-sysconfig.xml >/dev/null
a push apps/clock/system/default-permissions-bookedclock.xml /data/local/tmp/bc-defperm.xml >/dev/null
a shell "set -e
  mkdir -p $DIR && chmod 755 $DIR && chcon u:object_r:system_file:s0 $DIR
  cp /data/local/tmp/bookedclock.apk $DST.staged && chmod 644 $DST.staged && chcon u:object_r:system_file:s0 $DST.staged && mv $DST.staged $DST
  for p in permissions/privapp-permissions-bookedclock.xml:bc-privapp.xml sysconfig/bookedclock.xml:bc-sysconfig.xml default-permissions/default-permissions-bookedclock.xml:bc-defperm.xml; do
    f=/system/etc/\${p%%:*}; s=/data/local/tmp/\${p##*:}
    mkdir -p \$(dirname \$f); cp \$s \$f; chmod 644 \$f; chcon u:object_r:system_file:s0 \$f; rm -f \$s
  done
  rm -f /data/local/tmp/bookedclock.apk; sync"
a shell "mount -o remount,ro / 2>/dev/null; ls -Zd $DIR; ls -Z $DST /system/etc/permissions/privapp-permissions-bookedclock.xml /system/etc/sysconfig/bookedclock.xml /system/etc/default-permissions/default-permissions-bookedclock.xml; sha256sum $DST | cut -c1-16" | tr -d '\r'
echo "local $(shasum -a 256 $APK | cut -c1-16)"
# No force-stop here: since Android 15 a force-stop cancels every alarm the app has scheduled, and they only come back
# when someone opens the app. A restart instead rescans the package (new manifest, fresh compiled code) and the
# boot receiver schedules every alarm again from the stored list.
echo "restart the device (adb${BOOKEDOS_SERIAL:+ -s $BOOKEDOS_SERIAL} reboot), then check it: sh tools/a17-clock-check.sh"
