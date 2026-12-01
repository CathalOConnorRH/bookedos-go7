#!/bin/bash
# SPDX-License-Identifier: AGPL-3.0-only
D() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
tp() { D shell 'dmesg | grep -iE "onyx-tp|istaric|tp_irq|onyx_pm" | tail -n +1' | tail -${1:-3}; }
echo "== baseline"; tp 2
echo "== (c) sleep/wake"; D shell 'input keyevent KEYCODE_SLEEP'; sleep 4; D shell 'input keyevent KEYCODE_WAKEUP'; sleep 3; tp 4
echo "== (b) open /dev/istaric_dev"; D shell 'timeout 2 cat /dev/istaric_dev >/dev/null 2>&1; echo rc=$?'; tp 3
echo "== (a) driver reset"; D shell 'echo 1 > /sys/bus/i2c/devices/2-0055/reset; echo rc=$?'; sleep 3; tp 8
echo "== stylus_enable 1"; D shell 'echo 1 > /sys/bus/i2c/devices/2-0055/stylus_enable; echo rc=$?'; sleep 1; tp 4
