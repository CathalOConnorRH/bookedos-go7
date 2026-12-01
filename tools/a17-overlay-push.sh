#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Put a rebuilt resource overlay on the Android 17 reader. RROs on the system partition are read at
# boot, so this ends with a reboot. Build first (see GSI-STATE.md, "aapt2 link -I android.jar -I SystemUI.apk"):
#   sh tools/a17-overlay-push.sh booxos-systemui
#   NOREBOOT=1 sh tools/a17-overlay-push.sh booxos-settings   # no restart yet
cd "$(dirname "$0")/.." || exit 1
a() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
D=${1:-booxos-systemui}
case $D in
  booxos-systemui) APK=BooxOsSystemUiOverlay.apk;; booxos-framework) APK=BooxOsFrameworkOverlay.apk;;
  booxos-launcher) APK=BooxOsLauncherOverlay.apk;; booxos-settings) APK=BooxOsSettingsOverlay.apk;;
  booxos-rotation) APK=BooxOsRotationOverlay.apk;;
  booxos-pixel) APK=BooxOsPixelOverlay.apk;; booxos-framework-cp4a) APK=BooxOsFrameworkOverlay.apk;; booxos-nexuslauncher) APK=BooxOsNexusLauncherOverlay.apk;; booxos-settings-cp4a) APK=BooxOsSettingsOverlay.apk;; booxos-systemui-cp4a) APK=BooxOsSystemUiOverlay.apk;; booxos-setupwizard) APK=BooxOsSetupWizardOverlay.apk;;   # Android 17 QPR2 only
  booxos-lineage-setupwizard) APK=BooxOsLineageSetupWizardOverlay.apk;;   # no-Google build (LineageOS 24) only
  booxos-lineage-framework) APK=BooxOsLineageFrameworkOverlay.apk;;   # no-Google build (LineageOS 24) only
  booxos-settings-lineage) APK=BooxOsSettingsOverlay.apk;;   # no-Google build (LineageOS 24) only
  booxos-lineage-systemui) APK=BooxOsLineageSystemUiOverlay.apk;;   # no-Google build (LineageOS 24) only
  booxos-lineage-platform) APK=BooxOsLineagePlatformOverlay.apk;;   # no-Google build (LineageOS 24) only
  booxos-lineage-jelly) APK=BooxOsLineageJellyOverlay.apk;;   # no-Google build only
  booxos-lineage-documentsui) APK=BooxOsLineageDocumentsUiOverlay.apk;;   # no-Google build only
  booxos-lineage-cellbroadcast) APK=BooxOsLineageCellBroadcastOverlay.apk;;   # no-Google build only
  booxos-lineage-launcher) APK=BooxOsLineageLauncherOverlay.apk;;   # no-Google build only
  booxos-lineage-a11ymenu) APK=BooxOsLineageA11yMenuOverlay.apk;;   # no-Google build only
  booxos-lineage-lineageparts) APK=BooxOsLineagePartsOverlay.apk;;   # no-Google build only
  *) echo "unknown overlay $D"; exit 1;;
esac
SRC=overlays/$D/build/$APK; DST=/system/system_ext/overlay/$APK
[ -f "$SRC" ] || { echo "!! $SRC missing, build it first"; exit 1; }
[ "$(a shell id -u | tr -d '\r')" = 0 ] || { echo "!! adb is not root"; exit 1; }
a push "$SRC" /data/local/tmp/overlay.push.apk >/dev/null || exit 1
a shell "mount -o remount,rw / && echo remount_rw_ok" | tr -d '\r' | grep -q remount_rw_ok || { echo "!! could not remount / read-write; nothing changed"; exit 1; }
# Staged beside it, then renamed over it: system_server and SystemUI keep the overlay mapped, and a copy INTO the file
# changed the pages under them; both died reading a resource on 2026-10-08 08:27 (SIGSEGV in libandroidfw, tombstones
# 20 and 21) a minute before the restart. A rename leaves them the old file until they let go of it.
a shell "cp /data/local/tmp/overlay.push.apk $DST.staged && chmod 644 $DST.staged && chcon u:object_r:system_file:s0 $DST.staged && mv $DST.staged $DST && sync; rm -f /data/local/tmp/overlay.push.apk $DST.staged; mount -o remount,ro / 2>/dev/null; ls -lZ $DST"
# NOREBOOT=1: several overlays in a row, the last one (or the caller) restarts once
[ -n "$NOREBOOT" ] && { echo "NOREBOOT: not restarting; the overlay is read at the next boot"; exit 0; }
echo "rebooting so the overlay is re-read"
a shell reboot
