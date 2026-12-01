#!/bin/bash
# SPDX-License-Identifier: AGPL-3.0-only
# Do banded partial updates make in-motion (fast) updates safe? Metric: controller resets
# per 3 stress rounds, plus panel frames drawn (more frames = more visible motion).
D() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
rec() { D shell 'dmesg | grep -c "controller stuck"'; }
frm() { D shell 'cat /sys/class/sepdc/debug/status' | grep -oE "frame\[[0-9]+" | grep -oE "[0-9]+"; }
conf() { D shell "printf '$1' > /data/media/0/Android/data/com.bookedos.epdsettings/files/epd.conf"; }
D shell 'setprop ctl.stop epdbridge; mount -o remount,rw / >/dev/null 2>&1; true'; D push tools/epdbridge/epdbridge /system/bin/epdbridge >/dev/null 2>&1; D shell 'chmod 755 /system/bin/epdbridge; chcon u:object_r:system_file:s0 /system/bin/epdbridge; sync'
stress() { D shell 'am start -a android.settings.SETTINGS >/dev/null 2>&1'; sleep 1.5; for i in 1 2 3 4 5 6; do D shell 'input swipe 632 1300 632 500 250'; sleep 0.3; D shell 'input tap 632 900'; sleep 0.2; done; sleep 2.5; D shell 'input keyevent KEYCODE_HOME'; sleep 3; }
for v in "A fast bands=1 (baseline)|mode=fast\nsettle_ms=180\nfull_every=10\nburst_ms=230\nwarm=8\ncold=13\nbands=1\n" \
         "B fast bands=4|mode=fast\nsettle_ms=180\nfull_every=10\nburst_ms=230\nwarm=8\ncold=13\nbands=4\n" \
         "C fast bands=8|mode=fast\nsettle_ms=180\nfull_every=10\nburst_ms=230\nwarm=8\ncold=13\nbands=8\n" \
         "D quality bands=4|mode=quality\nsettle_ms=180\nfull_every=10\nburst_ms=230\nwarm=8\ncold=13\nbands=4\n"; do
  name=${v%%|*}; cfg=${v#*|}
  D shell 'setprop ctl.stop epdbridge; echo 1 > /sys/class/sepdc/debug/reset_test; dmesg -C'; sleep 1; conf "$cfg"; D shell 'setprop ctl.start epdbridge'; sleep 4
  r0=$(rec); f0=$(frm); stress; stress; stress; r1=$(rec); f1=$(frm)
  echo "$name: resets $((r1-r0)), panel frames $((f1-f0)) in 3 rounds"
done
