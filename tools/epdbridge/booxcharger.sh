#!/system/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Off-mode charging (the unit powered off while on a charger). The kernel boots with androidboot.mode=charger and no
# Android runs, so nothing would ever paint the e-ink panel and it would keep the bootloader's BOOX logo. Put the
# powered-off picture on it instead, the way Onyx's own charger did (2026-09-21).
# Started from booxboot.rc at "on init" in charger mode, before the AOSP charger: epdbridge --frame holds the display
# open from then on, because the charger's open-fail-close of it at 5.4 s was otherwise the last close, and a last
# close stops the panel driver's update thread for good (every update after it is taken and never driven). The
# frame process waits for that thread, brings a buffer of its own up on the panel's CRTC, sends one full GC16 update,
# checks in the kernel log that the panel supply stayed on for it, and exits. The "on charger" hook is a fallback;
# the lock makes it a no-op when the early start ran. Logs go to the kernel log, then to /metadata once it is there.
mkdir /dev/.booxcharger 2>/dev/null || exit 0
up() { cut -d' ' -f1 /proc/uptime; }
say() { echo "booxcharger: $*" > /dev/kmsg; }
say "start at $(up) s from ${1:-?}, mode=$(getprop ro.bootmode)"
# --charging (2026-10-10: "if plugged in, say charging and its percentage below the device off image"): after
# the frame, a child of the frame process keeps the display open and draws CHARGING 47% (CHARGED 100%, PLUGGED IN) under
# the illustration, again at each change of the battery, and puts the plain picture back when the charger is pulled
# (before the unit powers off) or at a power off on battery. Its log: /metadata/bootdump/charge.log. Without the flag
# the frame process exits after the frame, as before.
# --follow-theme (2026-10-11): the light picture (powered_off_light.pgm) when the unit went off with Dark theme off, as the
# bridge wrote it to /metadata/booxos/off_theme; the frame process holds the display first and waits 3 s at most for it.
/system/bin/epdbridge --frame /system/etc/booxos/powered_off.pgm --wait-epdc --charging --follow-theme 2> /dev/.booxcharger/frame.log; rc=$?   # a file: /dev/kmsg writes are rate-limited
say "frame rc=$rc at $(up) s (0 on the panel, 2 sent but not confirmed, 1 failed)"   # no second pass of the frame: with the line's child gone too, the display's last close stops the panel for this session
for p in /proc/[0-9]*; do ls -l $p/fd 2>/dev/null | grep -q /dev/dri && say "display open in $(cat $p/comm 2>/dev/null) (pid ${p#/proc/})"; done
D=/metadata/bootdump; i=0
while ! grep -q " /metadata " /proc/mounts && [ $i -lt 100 ]; do sleep 0.2; i=$((i+1)); done
mkdir -p $D 2>/dev/null; L=$D/charger.log
[ -f $L ] && [ "$(wc -c < $L)" -gt 200000 ] && mv -f $L $L.old
{ echo "=== charger boot, $(date)"; cat /dev/.booxcharger/frame.log; echo "--- kernel"; dmesg | grep -E "booxcharger|epdbridge|epdc_thread|SEND_UPDATE|put_last_image|fp9931_display_(en|dis)able|lastclose|charger: gr_init|sde error"; } >> $L 2>&1
dmesg > $D/charger-dmesg.txt 2>&1
# test only, one shot: restart out of charger mode so the result can be read without anyone holding the power button
if [ -f $D/charger_autoreboot ]; then
    rm -f $D/charger_autoreboot; sleep 10
    say "test restart"; sync; /system/bin/reboot
fi
