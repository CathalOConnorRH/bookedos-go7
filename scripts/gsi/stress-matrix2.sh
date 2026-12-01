#!/bin/bash
# SPDX-License-Identifier: AGPL-3.0-only
D() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
st() { D shell 'cat /sys/class/sepdc/debug/status' | grep -oE "epdctask_status\[[0-9]+\]|epdc_active_luts\[[^ ]+" | tr '\n' ' '; }
conf() { D shell "printf '$1' > /data/local/onyx/epd.conf"; }
D shell 'mount -o remount,rw / >/dev/null'; D push tools/epdbridge/epdbridge /system/bin/epdbridge >/dev/null 2>&1; D shell 'chmod 755 /system/bin/epdbridge; chcon u:object_r:system_file:s0 /system/bin/epdbridge; sync; mount -o remount,ro /'
stress() { D shell 'am start -a android.settings.SETTINGS >/dev/null 2>&1'; sleep 1.5; for i in 1 2 3 4 5 6; do D shell 'input swipe 632 1300 632 500 250'; sleep 0.3; D shell 'input tap 632 900'; sleep 0.2; done; sleep 2.5; }
base="mode=quality\nsettle_ms=180\nfull_every=10\nburst_ms=230\nlive=1\n"
for v in "F live A2, settle 255|${base}wave_live=1\nwave_small=255\n" \
         "G live X, settle X|${base}wave_live=4\nwave_small=4\n" \
         "H live 255 (gated 480ms), settle 255|${base}wave_live=255\nwave_small=255\nburst_ms=480\n" \
         "I live A2, settle GC16(2)|${base}wave_live=1\nwave_small=2\n" \
         "J live A2, settle Regal(5)|${base}wave_live=1\nwave_small=5\n"; do
  name=${v%%|*}; cfg=${v#*|}
  D shell 'setprop ctl.stop epdbridge; echo 1 > /sys/class/sepdc/debug/reset_test'; sleep 1; conf "$cfg"; D shell 'setprop ctl.start epdbridge'; sleep 3
  stress; b=$(st); D shell 'input keyevent KEYCODE_HOME'; sleep 2.5; c=$(st); stress; d=$(st); D shell 'input keyevent KEYCODE_HOME'; sleep 2.5; e=$(st)
  echo "$name: stress $b| home $c| stress2 $d| home2 $e"
done
