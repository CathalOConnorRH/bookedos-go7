#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Put App stores & microG (apps/appsetup, com.bookedos.appsetup) on the Go 7 as a priv-app: the APK in
# /system/priv-app/BookedAppSetup and its privapp permissions (INSTALL_PACKAGES, DELETE_PACKAGES). A first push needs a
# restart (priv-apps and their permissions are read at boot): adb reboot.
#
#   sh tools/a17-appsetup-push.sh
#   sh tools/a17-appsetup-push.sh --remove
#
# Both files go together: a priv-app asking for a privileged permission its XML does not list stops the device at boot.
# NEVER `pm install` this app: a /data copy has no privileged permissions.
cd "$(dirname "$0")/.." || exit 1
APK=apps/appsetup/app/build/outputs/apk/debug/app-debug.apk
DIR=/system/priv-app/BookedAppSetup
XML=/system/etc/permissions/privapp-permissions-bookedappsetup.xml
a() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
[ "$(a shell id -u | tr -d '\r')" = 0 ] || { echo "!! adb is not root"; exit 1; }
a shell pm path com.bookedos.appsetup 2>/dev/null | grep -q /data/app && { echo "removing the /data copy"; a shell pm uninstall com.bookedos.appsetup; }
a shell "mount -o remount,rw / && echo remount_rw_ok" | tr -d '\r' | grep -q remount_rw_ok || { echo "!! could not remount /"; exit 1; }
if [ "$1" = --remove ]; then
  a shell "rm -f $DIR/BookedAppSetup.apk $XML; rmdir $DIR 2>/dev/null; sync; mount -o remount,ro / 2>/dev/null"
  echo "removed. Restart the device: adb${BOOKEDOS_SERIAL:+ -s $BOOKEDOS_SERIAL} reboot"; exit 0
fi
[ -f "$APK" ] || { echo "!! build it first: cd apps/appsetup && ./gradlew :app:assembleDebug"; exit 1; }
a shell "mkdir -p $DIR && chmod 755 $DIR && chcon u:object_r:system_file:s0 $DIR"
for pair in "$APK:$DIR/BookedAppSetup.apk" "apps/appsetup/system/privapp-permissions-bookedappsetup.xml:$XML"; do
  src=${pair%%:*}; dst=${pair#*:}
  a push "$src" /data/local/tmp/appsetup.push >/dev/null || { echo "!! push of $src failed"; exit 1; }
  a shell "cp /data/local/tmp/appsetup.push $dst.staged && chmod 644 $dst.staged && chown 0:0 $dst.staged && chcon u:object_r:system_file:s0 $dst.staged && mv $dst.staged $dst; rm -f /data/local/tmp/appsetup.push"
  echo "$(a shell "sha256sum $dst" | cut -c1-16)  $(shasum -a 256 "$src" | cut -c1-16)  $dst"
done
a shell "sync; mount -o remount,ro / 2>/dev/null; ls -lZ $DIR $XML"
