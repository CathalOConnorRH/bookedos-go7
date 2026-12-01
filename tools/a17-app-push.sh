#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Install a rebuilt E-Ink Settings app on the Android 17 reader: a code-only update, no manifest change.
#
#   sh tools/a17-app-push.sh
#
# Refuses to start unless the screen is kept awake (screen_off_timeout 2147483647; put 600000 back after the
# install) and `pm path` is the /system/priv-app copy. NEVER `pm install` this app (a /data copy shadows
# /system/priv-app and drops its privileged permissions). Manifest changes still need a device restart.
#
# The APK is replaced in place by rename, then the process is restarted with a plain kill (kill -9 if it is still
# alive after 1 s) and the old process's pen pad rectangle (files/pad_rect) is deleted. NEVER `am force-stop` it: a
# force-stop takes EinkEventService out of enabled_accessibility_services, epdbridge then misses SCREEN_ON,
# LOCK_SHOWN and WINDOW events, and a wake hangs about 20 s. After a kill Android brings the process back in about
# 3 s with the service still bound and BooxWallpaper kept (verified 2026-09-26). The script waits up to 30 s for a
# new pid, the service bound, no crashed service and BooxWallpaper as the live wallpaper; only if they are not all
# back does it put the service and the wallpaper back the old way.
cd "$(dirname "$0")/.." || exit 1
APK=apps/epdsettings/app/build/outputs/apk/debug/app-debug.apk
DST=/system/priv-app/EpdSettings/EpdSettings.apk
PKG=com.bookedos.epdsettings
a() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
[ "$(a shell id -u | tr -d '\r')" = 0 ] || { echo "!! adb is not root"; exit 1; }
TO=$(a shell settings get system screen_off_timeout | tr -d '\r')
[ "$TO" = 2147483647 ] || { echo "!! screen_off_timeout is $TO: installs keep the screen awake, so first run adb${BOOKEDOS_SERIAL:+ -s $BOOKEDOS_SERIAL} shell settings put system screen_off_timeout 2147483647 (put 600000 back after the install); nothing changed"; exit 1; }
PP=$(a shell pm path $PKG | tr -d '\r')
[ "$PP" = "package:$DST" ] || { echo "!! pm path is \"$PP\", not package:$DST; nothing changed"; exit 1; }
echo "on-device $(a exec-out sha256sum $DST | cut -c1-16), new $(shasum -a 256 $APK | cut -c1-16)"
a exec-out cat $DST > tools/epdbridge/EpdSettings.rollback.apk
a shell "mount -o remount,rw / && echo remount_rw_ok" | tr -d '\r' | grep -q remount_rw_ok || { echo "!! could not remount /"; exit 1; }
a push "$APK" /data/local/tmp/epdsettings.push >/dev/null
a shell "cp /data/local/tmp/epdsettings.push $DST.staged && chmod 644 $DST.staged && chcon u:object_r:system_file:s0 $DST.staged && mv $DST.staged $DST && sync; rm -f /data/local/tmp/epdsettings.push; mount -o remount,ro / 2>/dev/null; ls -Z $DST; sha256sum $DST | cut -c1-16"
old=$(a shell pidof $PKG | tr -d '\r')
[ -n "$old" ] && a shell "kill $old; sleep 1; for p in $old; do kill -0 \$p 2>/dev/null && echo \"still alive after 1 s: kill -9 \$p\" && kill -9 \$p; done"
a shell "rm -f /data/user_de/0/$PKG/files/pad_rect"
back() {   # a new pid, EinkEventService bound, no crashed service, BooxWallpaper the live wallpaper
  pid=$(a shell pidof $PKG | tr -d '\r')
  acc=$(a shell dumpsys accessibility | tr -d '\r' | grep -E 'Bound services:|Crashed services:')
  bound=$(printf '%s\n' "$acc" | grep 'Bound services:' | grep -c 'label=E-Ink Settings')
  crashed=$(printf '%s\n' "$acc" | grep -c 'Crashed services:{[^}]')
  wp=$(a shell 'dumpsys wallpaper 2>/dev/null' | grep -m1 mWallpaperComponent | grep -c BooxWallpaper)
  [ -n "$pid" ] && [ "$pid" != "$old" ] && [ "$bound" -ge 1 ] && [ "$crashed" = 0 ] && [ "$wp" = 1 ]
}
wait_back() { t=0; while ! back; do [ $t -ge 30 ] && return 1; sleep 3; t=$((t + 3)); done; return 0; }
state() { echo "pid ${old:-none} -> ${pid:-none}, bound=$bound crashed=$crashed wallpaper=$wp"; }
if wait_back; then echo "back after ${t}s: $(state)"; exit 0; fi
# not back: put the service and the wallpaper back the old way (the bridge's own self-heal waits for two minutes of
# feed silence, 2026-09-17)
echo "!! not back after ${t}s ($(state)): re-enabling the service and the wallpaper"
a shell 'cmd settings delete secure enabled_accessibility_services; cmd settings put secure enabled_accessibility_services com.bookedos.epdsettings/com.bookedos.epdsettings.EinkEventService; cmd settings put secure accessibility_enabled 1; cmd activity broadcast -a com.bookedos.epdsettings.APPLY_WALLPAPER -n com.bookedos.epdsettings/.WallpaperReceiver' >/dev/null 2>&1
if wait_back; then echo "back ${t}s after the restore: $(state)"; exit 0; fi
echo "!! still not back ${t}s after the restore: $(state)"; exit 1
