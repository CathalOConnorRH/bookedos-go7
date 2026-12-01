#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""uitap.py <label-regex>: dump the reader's UI, tap the first node whose text or
content-desc matches, print what was tapped. Exit 1 if nothing matched."""
import os, re, subprocess, sys
D = ["adb"] + (["-s", os.environ["BOOKEDOS_SERIAL"]] if os.environ.get("BOOKEDOS_SERIAL") else [])
subprocess.run(D + ["shell", "uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1"], capture_output=True)
xml = subprocess.run(D + ["shell", "cat /data/local/tmp/ui.xml"], capture_output=True, text=True).stdout
pat = re.compile(sys.argv[1])
for node in re.finditer(r"<node [^>]*>", xml):
    n = node.group(0)
    t = re.search(r'text="([^"]*)"', n); d = re.search(r'content-desc="([^"]*)"', n)
    label = (t.group(1) if t else "") + "|" + (d.group(1) if d else "")
    if pat.search(label):
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        x1, y1, x2, y2 = map(int, b.groups())
        if len(sys.argv) < 3 or sys.argv[2] != "--find":
            subprocess.run(D + ["shell", f"input tap {(x1+x2)//2} {(y1+y2)//2}"], capture_output=True)
        print(f"{'found' if len(sys.argv) > 2 else 'tapped'} {label.strip('|')} at {(x1+x2)//2},{(y1+y2)//2}"); sys.exit(0)
print("no match for", sys.argv[1]); sys.exit(1)
