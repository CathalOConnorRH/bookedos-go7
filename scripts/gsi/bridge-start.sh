#!/bin/bash
# SPDX-License-Identifier: AGPL-3.0-only
D() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
st() { D shell 'cat /sys/class/sepdc/debug/status' | grep -oE "frame\[[0-9]+" | grep -oE "[0-9]+"; }
D shell 'setprop ctl.start epdbridge'; sleep 3
D shell 'getprop init.svc.epdbridge; ps -A | grep -E "epdbridge" | grep -v grep; dmesg | grep epdbridge | tail -3'
a=$(st); D shell 'input swipe 632 1300 632 500 200'; sleep 1.5; b=$(st); D shell 'input swipe 632 500 632 1300 200'; sleep 1.5; c=$(st)
echo "frames idle->scroll->scroll: $a -> $b -> $c ; errors: $(D shell 'dmesg | grep -c "epdc error"')"
D shell 'dmesg | grep epdbridge | tail -6'
