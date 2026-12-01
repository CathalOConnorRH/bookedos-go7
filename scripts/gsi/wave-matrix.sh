#!/bin/bash
# SPDX-License-Identifier: AGPL-3.0-only
# After a clean boot: at scheme 1, does each waveform/update-mode draw, and does any of them
# throw the controller into its error state? Content is scrolled between updates.
D() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
E=/data/local/tmp/epdctl
D wait-for-device; for i in $(seq 1 60); do [ "$(D shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && break; sleep 2; done
D root >/dev/null 2>&1; sleep 2; D shell 'id | cut -c1-20; svc power stayon usb; input keyevent KEYCODE_WAKEUP; settings put secure user_setup_complete 1; settings put global device_provisioned 1' 
st() { D shell 'cat /sys/class/sepdc/debug/status' | sed -E 's/wftask_wf_status\[[0-9]+\] wftask_status\[[0-9]+\] //; s/wb_wf_status\[[0-9]+\] //'; }
errs() { D shell 'dmesg | grep -c "epdc error"'; }
D push tools/epdctl/epdctl /data/local/tmp/epdctl >/dev/null 2>&1; D shell 'chmod 755 /data/local/tmp/epdctl'
D shell 'am start -a com.android.settings.APPLICATION_DEVELOPMENT_SETTINGS >/dev/null 2>&1'; sleep 3
echo "boot status: $(st)  errors=$(errs)"
D shell "$E scheme 1" >/dev/null; sleep 0.5
dir=1
for spec in "2 1" "2 0" "255 0" "255 1" "1 0" "4 0" "5 0" "2 1"; do
  set -- $spec
  if [ $dir = 1 ]; then D shell 'input swipe 632 1300 632 500 200'; dir=0; else D shell 'input swipe 632 500 632 1300 200'; dir=1; fi; sleep 0.8
  a=$(st | grep -oE "frame\[[0-9]+" | grep -oE "[0-9]+"); e0=$(errs)
  D shell "$E refresh $1 $2 0" >/dev/null; sleep 2.5
  b=$(st | grep -oE "frame\[[0-9]+" | grep -oE "[0-9]+"); e1=$(errs)
  echo "wave=$1 full=$2 : frames $a -> $b ($((b-a)))  errors $e0 -> $e1   $(st | grep -oE 'epdctask_status\[[0-9]+\]|epdc_active_luts\[[^ ]+')"
done
echo "== errors"; D shell 'dmesg | grep -E "epdc error|Invalid update scheme|scheme level" | tail -6'
