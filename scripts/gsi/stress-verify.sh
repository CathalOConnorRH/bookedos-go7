#!/bin/bash
# SPDX-License-Identifier: AGPL-3.0-only
D() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
st() { D shell 'cat /sys/class/sepdc/debug/status' | grep -oE "epdctask_status\[[0-9]+\]" ; }
D shell 'setprop ctl.stop epdbridge; mount -o remount,rw / >/dev/null; echo 1 > /sys/class/sepdc/debug/reset_test'; D push tools/epdbridge/epdbridge /system/bin/epdbridge >/dev/null 2>&1
D shell "chmod 755 /system/bin/epdbridge; chcon u:object_r:system_file:s0 /system/bin/epdbridge; sync; mount -o remount,ro /; printf 'mode=quality\nsettle_ms=180\nfull_every=10\nburst_ms=230\nwarm=8\napp=com.google.android.apps.books:regal\n' > /data/local/onyx/epd.conf; setprop ctl.start epdbridge"; sleep 3
stress() { D shell 'am start -a android.settings.SETTINGS >/dev/null 2>&1'; sleep 1.5; for i in 1 2 3 4 5 6; do D shell 'input swipe 632 1300 632 500 250'; sleep 0.3; D shell 'input tap 632 900'; sleep 0.2; done; sleep 2.5; }
r=""; for n in 1 2 3; do stress; a=$(st); D shell 'input keyevent KEYCODE_HOME'; sleep 2.5; b=$(st); r="$r round$n: $a/$b"; done; echo "quality mode x3:$r"
D shell 'dmesg | grep "epdbridge: controller stuck" | wc -l | sed "s/^/self-recoveries so far: /"'
