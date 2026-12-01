#!/bin/bash
# SPDX-License-Identifier: AGPL-3.0-only
# Throwaway install: walk Developer options to "Rooted debugging" with uiautomator feedback.
D() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }
dump() { D shell 'uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml'; }
for i in $(seq 1 12); do
  X=$(dump)
  if echo "$X" | grep -q 'text="Rooted debugging"'; then
    B=$(echo "$X" | grep -oE 'text="Rooted debugging"[^>]*bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' | grep -oE 'bounds="[^"]+"' | head -1)
    echo "found on page $i: $B"
    read x1 y1 x2 y2 < <(echo "$B" | grep -oE '[0-9]+' | tr '\n' ' ')
    cx=$(( (x1+x2)/2 )); cy=$(( (y1+y2)/2 ))
    echo "$X" | grep -oE 'text="Rooted debugging"[^>]*' | head -1 | grep -oE 'checked="[a-z]+"'
    D shell "input tap $cx $cy"; sleep 2
    Y=$(dump); echo "$Y" | grep -oE 'text="[^"]+"' | head -12
    for lbl in "OK" "Enable" "Yes"; do
      BB=$(echo "$Y" | grep -oE "text=\"$lbl\"[^>]*bounds=\"[^\"]+\"" | grep -oE 'bounds="[^"]+"' | head -1)
      if [ -n "$BB" ]; then read a b c d < <(echo "$BB" | grep -oE '[0-9]+' | tr '\n' ' '); D shell "input tap $(( (a+c)/2 )) $(( (b+d)/2 ))"; echo "tapped $lbl"; sleep 2; break; fi
    done
    break
  fi
  D shell 'input swipe 632 1400 632 400 300'; sleep 1.5
done
echo "== adb root"; D root; sleep 3; D shell 'id; getprop service.adb.root'
