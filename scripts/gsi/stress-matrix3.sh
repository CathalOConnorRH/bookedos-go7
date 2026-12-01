#!/bin/bash
# SPDX-License-Identifier: AGPL-3.0-only
# Metric: how many times the bridge had to reset the controller during 3 stress rounds.
D() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
rec() { D shell 'dmesg | grep -c "controller stuck"'; }
conf() { D shell "printf '$1' > /data/local/onyx/epd.conf"; }
D shell 'setprop ctl.stop epdbridge; mount -o remount,rw / >/dev/null'; D push tools/epdbridge/epdbridge /system/bin/epdbridge >/dev/null 2>&1; D shell 'chmod 755 /system/bin/epdbridge; chcon u:object_r:system_file:s0 /system/bin/epdbridge; sync; mount -o remount,ro /'
stress() { D shell 'am start -a android.settings.SETTINGS >/dev/null 2>&1'; sleep 1.5; for i in 1 2 3 4 5 6; do D shell 'input swipe 632 1300 632 500 250'; sleep 0.3; D shell 'input tap 632 900'; sleep 0.2; done; sleep 2.5; D shell 'input keyevent KEYCODE_HOME'; sleep 3; }
base="mode=quality\nsettle_ms=180\nfull_every=10\nlive=1\n"
for v in "K A2@480 + GC16|${base}burst_ms=480\nwave_live=1\nwave_small=2\n" \
         "L A2@350 + GC16|${base}burst_ms=350\nwave_live=1\nwave_small=2\n" \
         "H 255@480 + 255|${base}burst_ms=480\nwave_live=255\nwave_small=255\n" \
         "M A2@480 + 255|${base}burst_ms=480\nwave_live=1\nwave_small=255\n" \
         "N A2@230 + GC16 (current)|${base}burst_ms=230\nwave_live=1\nwave_small=2\n"; do
  name=${v%%|*}; cfg=${v#*|}
  D shell 'setprop ctl.stop epdbridge; echo 1 > /sys/class/sepdc/debug/reset_test'; sleep 1; conf "$cfg"; D shell 'setprop ctl.start epdbridge'; sleep 3
  r0=$(rec); stress; stress; stress; r1=$(rec)
  echo "$name: recoveries $((r1-r0)) in 3 rounds"
done
