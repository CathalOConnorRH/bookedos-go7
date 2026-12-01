#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Put the BookedOS updater (apps/updater) on the Android 17 reader: the Updates app in /system/priv-app, the root
# engine's launcher and the boot guard in /system/bin, their init file, and the version file when there is none.
#
#   sh tools/a17-updater-push.sh
#   sh tools/a17-updater-push.sh --remove     # take every file back out
#
# Every file is staged beside its place and renamed over it. The init file and the app's manifest are read at a
# start of the device, so a first push (or a changed .rc or manifest) needs a restart: adb reboot.
# NEVER `pm install` this app: a /data copy would shadow the system one, and the engine only ever runs the /system APK.
#
# The version file (/system/etc/bookedos/version.json) is what updates are matched against. This script writes one
# only when the device has none: the development unit is declared to be on the last image built
# (a17-20261007-api35o) as BookedOS 17.0.0. After that it is the updates themselves that change it.
cd "$(dirname "$0")/.." || exit 1
U=apps/updater
APK=$U/app/build/outputs/apk/debug/app-debug.apk
DIR=/system/priv-app/BookedUpdater
PKG=com.bookedos.updater
a() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
# local file : device path : mode
FILES="$APK:$DIR/BookedUpdater.apk:644
$U/system/bookedos-bootguard.sh:/system/bin/bookedos-bootguard.sh:755
$U/system/bookedos-engine.sh:/system/bin/bookedos-engine.sh:755
$U/system/bookedos-updater.rc:/system/etc/init/bookedos-updater.rc:644
$U/system/google-os-updater.list:/system/etc/bookedos/google-os-updater.list:644
$U/system/sysconfig-bookedupdater.xml:/system/etc/sysconfig/bookedupdater.xml:644
$U/system/default-permissions-bookedupdater.xml:/system/etc/default-permissions/default-permissions-bookedupdater.xml:644"

[ "$(a shell id -u | tr -d '\r')" = 0 ] || { echo "!! adb is not root"; exit 1; }
if a shell pm path $PKG 2>/dev/null | grep -q /data/app; then
  echo "removing the /data copy (it would shadow the system one)"; a shell pm uninstall $PKG
fi
a shell "mount -o remount,rw / && echo remount_rw_ok" | tr -d '\r' | grep -q remount_rw_ok || { echo "!! could not remount /"; exit 1; }

if [ "$1" = --remove ]; then
  if [ "$(a shell 'sh /system/bin/bookedos-bootguard.sh status 2>/dev/null | head -1' | tr -d '\r')" = "pending=yes" ]; then
    echo "!! an update is waiting to be confirmed; let it finish (or be undone) first. Nothing removed."; exit 1
  fi
  a shell "stop bookedos-requests 2>/dev/null"
  printf '%s\n' "$FILES" | while IFS=: read -r src dst mode; do a shell "rm -f $dst" </dev/null; done
  a shell "rmdir $DIR 2>/dev/null; sync; mount -o remount,ro / 2>/dev/null; ls $DIR /system/bin/bookedos-bootguard.sh /system/etc/init/bookedos-updater.rc 2>&1 | head -5"
  echo "removed (the version file /system/etc/bookedos/version.json stays). Restart the device: adb${BOOKEDOS_SERIAL:+ -s $BOOKEDOS_SERIAL} reboot"
  exit 0
fi

[ -f "$APK" ] || { echo "!! build it first: cd $U && ./gradlew :app:assembleDebug"; exit 1; }
a shell "mkdir -p $DIR /system/etc/bookedos && chmod 755 $DIR /system/etc/bookedos && chcon u:object_r:system_file:s0 $DIR /system/etc/bookedos"
printf '%s\n' "$FILES" | while IFS=: read -r src dst mode; do
  a push "$src" /data/local/tmp/updater.push >/dev/null </dev/null || { echo "!! push of $src failed"; exit 1; }
  a shell "mkdir -p \$(dirname $dst) && cp /data/local/tmp/updater.push $dst.staged && chmod $mode $dst.staged && chown 0:0 $dst.staged && chcon u:object_r:system_file:s0 $dst.staged && mv $dst.staged $dst; rm -f /data/local/tmp/updater.push" </dev/null
  echo "$(a shell "sha256sum $dst" </dev/null | cut -c1-16)  $(shasum -a 256 "$src" | cut -c1-16)  $dst"
done
if a shell "[ -f /system/etc/bookedos/version.json ]"; then
  echo "version file kept: $(a shell cat /system/etc/bookedos/version.json | tr -d '\n\r')"
else
  a shell "printf '{\n \"name\": \"17.0.0\",\n \"build\": 2026110500,\n \"base\": \"a17-20261007-api35o\",\n \"device\": \"Go7\"\n}\n' > /system/etc/bookedos/version.json.staged && chmod 644 /system/etc/bookedos/version.json.staged && chcon u:object_r:system_file:s0 /system/etc/bookedos/version.json.staged && mv /system/etc/bookedos/version.json.staged /system/etc/bookedos/version.json"
  echo "version file written: $(a shell cat /system/etc/bookedos/version.json | tr -d '\n\r')"
fi
a shell "sync; mount -o remount,ro / 2>/dev/null; ls -lZ $DIR /system/bin/bookedos-bootguard.sh /system/bin/bookedos-engine.sh /system/etc/init/bookedos-updater.rc"
# on a device that is already set up the platform's default grant does not run again
a shell "pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null"
echo "restart the device for a new .rc or manifest to take: adb${BOOKEDOS_SERIAL:+ -s $BOOKEDOS_SERIAL} reboot"
