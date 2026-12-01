#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Put tools/epdbridge/booxboot.rc and tools/epdbridge/bootdump.sh on the Android 17 reader (both are read at the next
# boot), and apply what the rc stops right away: the vendor's Wi-Fi firmware logger (vendor.cnss_diag, 2026-10-09 audit).
#
#   sh tools/a17-bootrc-push.sh
#   sh tools/a17-bootrc-push.sh --rollback    # the copy saved before the push
#
# Staged beside the old file and renamed over it, as every other push here. The previous on-device copy is saved to
# tools/epdbridge/booxboot.rc.rollback (bootdump.sh's to tools/epdbridge/bootdump.sh.rollback). Rolling back puts those
# copies back and starts the logger again.
cd "$(dirname "$0")/.." || exit 1
a() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@" </dev/null; }
DST=/system/etc/init/booxboot.rc
SRC=tools/epdbridge/booxboot.rc; [ "$1" = --rollback ] && SRC=tools/epdbridge/booxboot.rc.rollback
[ -f "$SRC" ] || { echo "!! $SRC missing"; exit 1; }
[ "$(a shell id -u | tr -d '\r')" = 0 ] || { echo "!! adb is not root"; exit 1; }
ON=$(a exec-out sha256sum $DST | cut -c1-16); NEW=$(shasum -a 256 $SRC | cut -c1-16); echo "on-device $ON, new $NEW"
# the rollback is the copy that was there before this change: a second run of the same push keeps it
[ "$1" = --rollback ] || [ "$ON" = "$NEW" ] || a exec-out cat $DST > tools/epdbridge/booxboot.rc.rollback
a push "$SRC" /data/local/tmp/booxboot.rc.push >/dev/null || exit 1
a shell "mount -o remount,rw / && echo remount_rw_ok" | tr -d '\r' | grep -q remount_rw_ok || { echo "!! could not remount / read-write; nothing changed"; exit 1; }
a shell "cp /data/local/tmp/booxboot.rc.push $DST.staged && chmod 644 $DST.staged && chcon u:object_r:system_file:s0 $DST.staged && mv $DST.staged $DST && sync; rm -f /data/local/tmp/booxboot.rc.push $DST.staged; mount -o remount,ro / 2>/dev/null; ls -lZ $DST; sha256sum $DST | cut -c1-16"
if [ "$1" = --rollback ]; then
  a shell 'start vendor.cnss_diag; sleep 1; echo "cnss_diag: $(getprop init.svc.vendor.cnss_diag)"'
else
  a shell 'stop vendor.cnss_diag; sleep 1; echo "cnss_diag: $(getprop init.svc.vendor.cnss_diag)"'
fi
# the boot-state dumps (tapered 2026-10-09): the same staged rename, its own label
BD=/system/bin/bootdump.sh; BSRC=tools/epdbridge/bootdump.sh; [ "$1" = --rollback ] && BSRC=tools/epdbridge/bootdump.sh.rollback
if [ -f "$BSRC" ]; then
  [ "$1" = --rollback ] || [ "$(a exec-out sha256sum $BD | cut -c1-16)" = "$(shasum -a 256 $BSRC | cut -c1-16)" ] || a exec-out cat $BD > tools/epdbridge/bootdump.sh.rollback
  a push "$BSRC" /data/local/tmp/bootdump.sh.push >/dev/null || exit 1
  a shell "mount -o remount,rw / && cp /data/local/tmp/bootdump.sh.push $BD.staged && chmod 755 $BD.staged && chcon u:object_r:shell_exec:s0 $BD.staged && mv $BD.staged $BD && sync; rm -f /data/local/tmp/bootdump.sh.push $BD.staged; mount -o remount,ro / 2>/dev/null; ls -lZ $BD; sha256sum $BD | cut -c1-16"
fi
