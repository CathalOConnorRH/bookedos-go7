#!/bin/bash
# SPDX-License-Identifier: AGPL-3.0-only
D() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
D push tools/epdbridge/vbtest /data/local/tmp/vbtest >/dev/null 2>&1; D shell 'chmod 755 /data/local/tmp/vbtest'
D shell 'timeout 20 /data/local/tmp/vbtest /dev/dri/card0 12 0 > /data/local/tmp/vb.txt 2>&1' &
sleep 4; echo "-- 4 s idle, now 3 swipes"; for i in 1 2 3; do D shell 'input swipe 632 1200 632 600 200'; sleep 1; done
sleep 3; echo "-- idle"; wait
echo "== vblank log (crtc 0)"; D shell 'cat /data/local/tmp/vb.txt'
echo "== crtc 1 quick"; D shell 'timeout 5 /data/local/tmp/vbtest /dev/dri/card0 3 1'
