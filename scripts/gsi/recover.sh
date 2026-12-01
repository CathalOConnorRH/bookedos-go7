#!/bin/bash
# SPDX-License-Identifier: AGPL-3.0-only
D() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
E=/data/local/tmp/epdctl
st() { D shell 'cat /sys/class/sepdc/debug/status' | sed -E 's/wftask_wf_status\[[0-9]+\] wftask_status\[[0-9]+\] //'; }
echo "== scheme log lines"; D shell 'dmesg | grep -iE "scheme" | grep -vE "usbcore|agg-scheme" | sed -E "s/^\[[ 0-9.]+\] //" | sort | uniq -c | sort -rn | head -12'
echo "== status now: $(st)"
echo "== sleep/wake"; D shell 'input keyevent KEYCODE_SLEEP'; sleep 3; D shell 'input keyevent KEYCODE_WAKEUP'; sleep 4
echo "== status after wake: $(st)"
D shell "$E scheme 1" >/dev/null; D shell "$E refresh 2 1 0" >/dev/null; sleep 2; echo "== after scheme1 + GC16: $(st)"
echo "== epdc power lines"; D shell 'dmesg | grep -iE "powerdown|powerup|epdc error|blank|unblank" | tail -8'
