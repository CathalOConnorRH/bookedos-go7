#!/bin/bash
# SPDX-License-Identifier: AGPL-3.0-only
# Which update strategy survives a scroll+tap stress without the controller sticking (status 11)?
D() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
st() { D shell 'cat /sys/class/sepdc/debug/status' | grep -oE "epdctask_status\[[0-9]+\]|epdc_active_luts\[[^ ]+|frame\[[0-9]+" | tr '\n' ' '; }
conf() { D shell "printf '$1' > /data/local/onyx/epd.conf"; }
D shell 'mount -o remount,rw / >/dev/null'; D push tools/epdbridge/epdbridge /system/bin/epdbridge >/dev/null 2>&1; D shell 'chmod 755 /system/bin/epdbridge; chcon u:object_r:system_file:s0 /system/bin/epdbridge; sync; mount -o remount,ro /'
stress() { D shell 'am start -a android.settings.SETTINGS >/dev/null 2>&1'; sleep 1.5; for i in 1 2 3 4 5 6; do D shell 'input swipe 632 1300 632 500 250'; sleep 0.3; D shell 'input tap 632 900'; sleep 0.2; done; sleep 2.5; }
for v in "A live=1 full rect|mode=quality\nsettle_ms=180\nfull_every=10\nburst_ms=230\nlive=1\n" \
         "B live=0 settle only|mode=quality\nsettle_ms=180\nfull_every=10\nburst_ms=230\nlive=0\n" \
         "C live=1 rect 1264x1600|mode=quality\nsettle_ms=180\nfull_every=10\nburst_ms=230\nlive=1\nrect_h=1600\n" \
         "D live=1 rect 632x840|mode=quality\nsettle_ms=180\nfull_every=10\nburst_ms=230\nlive=1\nrect_w=632\nrect_h=840\n" \
         "E live=1 A2 only|mode=a2\nsettle_ms=180\nfull_every=10\nburst_ms=230\nlive=1\n"; do
  name=${v%%|*}; cfg=${v#*|}
  D shell 'setprop ctl.stop epdbridge; echo 1 > /sys/class/sepdc/debug/reset_test' ; sleep 1; conf "$cfg"; D shell 'setprop ctl.start epdbridge'; sleep 3
  e0=$(D shell 'dmesg | grep -c "epdc error"'); a=$(st)
  stress; b=$(st); e1=$(D shell 'dmesg | grep -c "epdc error"')
  D shell 'input keyevent KEYCODE_HOME'; sleep 2; c=$(st)
  echo "$name: after stress $b | after home $c | errors $e0->$e1"
done
D shell 'dmesg | grep -E "epdc error|lut|LUT" | tail -4 | cut -c1-140'
