#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Book openings traced with the panel driver's own debug log on, then the driver's verdict on every dark clean pass:
# which gray slot it converted into, how long its working-buffer update took, whether it added a waveform LUT (accepted)
# or added none (dropped: it took the picture for unchanged), and how many frames it drove.
#   sh tools/reader-open-driverlog.sh 2 [extra override keys, e.g. "dark_gld=1"]
# Wraps tools/reader-open-trace.sh (byte-exact backup and restore of the reader's data, throwaway book, override file put
# back); the driver's debug mask is set to 0xffff for the run and back to 0 after; the extra keys are appended to
# /data/local/onyx/epd.override for the run and the file is put back byte for byte.
R=$(cd "$(dirname "$0")/.." && pwd)
a() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
TOP=$(a shell 'dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity' </dev/null | tr -d '\r')
case "$TOP" in *inknotes*|*NoteActivity*) echo "!! a note is open"; exit 1;; esac
KEEP=$(mktemp); a exec-out cat /data/local/onyx/epd.override </dev/null > $KEEP 2>/dev/null
[ -n "$2" ] && a shell "printf '%s\n' '$2' >> /data/local/onyx/epd.override" </dev/null && sleep 2
a shell 'input keyevent KEYCODE_WAKEUP; settings put system screen_off_timeout 2147483647; sleep 6' </dev/null
a shell 'echo 0xffff > /sys/class/sepdc/debug/debug_level; dmesg -C 2>/dev/null' </dev/null
cd $R && sh tools/reader-open-trace.sh ${1:-2} 2>&1 | grep -v "^   \|^==\|pushed" | head -3
a shell 'echo 0 > /sys/class/sepdc/debug/debug_level' </dev/null
a push $KEEP /data/local/onyx/epd.override </dev/null >/dev/null; a shell 'chmod 644 /data/local/onyx/epd.override' </dev/null
echo "override restored: $(a exec-out cat /data/local/onyx/epd.override </dev/null | shasum -a 256 | cut -c1-8) vs $(shasum -a 256 < $KEEP | cut -c1-8)"; rm -f $KEEP
OUT=$(ls -td $R/reports/open-trace-* | head -1)
a shell dmesg </dev/null | tr -d '\r' > $OUT/dmesg-debug.txt
echo "trace: $OUT ($(wc -l < $OUT/dmesg-debug.txt | tr -d ' ') kernel lines)"
python3 - "$OUT" <<'EOF'
import sys, re
O = sys.argv[1]
sends = [l.split() for l in open(O + '/epd-sends.log') if not l.startswith('E ')]
dark = [(float(s[0]), int(s[1]), s[3], s[4]) for s in sends if len(s) > 4 and (s[2] == 'dark' or s[3] in ('6', '7'))]   # the cleans, the daemon's own and the app's page requests sent as the clean (dark: request 7, light: request 6)
dm = [l.rstrip() for l in open(O + '/dmesg-debug.txt')]
def ts(l):
    m = re.match(r'^\[ *([0-9.]+)\]', l); return float(m.group(1)) if m else None
idx = {}
for i, l in enumerate(dm):
    m = re.search(r'SET_EBC_SEND_UPDATE -- magic\[(\d+)\]', l)
    if m: idx.setdefault(int(m.group(1)), i)
for t, marker, wave, full in dark:
    i = idx.get(marker)
    if i is None: print('%.3f marker %d wave %s full %s: not in the kernel log' % (t, marker, wave, full)); continue
    t0 = ts(dm[i]); lut = ''; frames = 0; cost = ''; fbi = ''
    for l in dm[i + 1:]:
        tl = ts(l)
        if tl is None: continue
        if 'SET_EBC_SEND_UPDATE' in l or tl - t0 > 1.5: break
        if 'epdc_cb: frame' in l: frames += 1
        elif 'add lut' in l: m = re.search(r'wf_mode\[(\d+)\] update_mode\[(\d+)\] frame_total\[(\d+)\]', l); lut = 'LUT wf %s full %s frames %s' % m.groups() if m else 'LUT'
        elif 'o_e_u_w_s(): end! cost' in l: cost = re.search(r'cost \[([0-9.]+) ms\]', l).group(1) + ' ms'
        elif 'convert gray to fb_index' in l: fbi = 'slot ' + re.search(r'fb_index\[(\d+)\]', l).group(1)
    print('%.3f marker %d wave %s full %s: %s, update wb %s, %s, %d frames' % (t, marker, wave, full, fbi, cost, lut or 'NO LUT (dropped)', frames))
EOF
