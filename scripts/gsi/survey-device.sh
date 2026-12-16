#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Read-only device survey: everything BookedOS needs to know about a unit before it is planned for,
# captured to downloads/survey/<model>/. Written for the Go Color 7 (docs/GO-COLOR-7.md) and meant to be
# run against the Go 7 too, so the two can be diffed.
#
#   sh scripts/gsi/survey-device.sh              # the one device on adb
#   BOOKEDOS_SERIAL=XXXX sh scripts/gsi/survey-device.sh
#
# Nothing here writes to the device, mounts anything, or sends a byte to a bootloader. It reads props,
# sysfs, the service list, the input devices and a few world-readable files, and takes a screenshot.
# Run as a normal adb shell: no root needed. Files not world-readable are reported as denied, not skipped
# in silence, because "denied" is itself a fact about the device.
#
# NOTE: this build family refuses `adb pull` (exit 1, no message). Everything binary goes through
# `adb exec-out cat`, which works. That is deliberate, not an accident of this script.
set -eu
D() { adb ${BOOKEDOS_SERIAL:+-s "$BOOKEDOS_SERIAL"} "$@"; }

MODEL=$(D shell getprop ro.product.model | tr -d '\r\n')
[ -n "$MODEL" ] || { echo "survey: no device answering, or model is empty; nothing written" >&2; exit 1; }
OUT=${OUT:-downloads/survey/$MODEL}
mkdir -p "$OUT"
echo "survey: $MODEL -> $OUT (read-only)"

r() { printf "%-42s %s\n" "$1" "$(D shell getprop "$1" 2>&1 | tr -d '\r')"; }
sec() { echo; echo "===== $1 ====="; }

{ sec "props"
  for p in ro.product.model ro.product.device ro.product.name ro.product.brand ro.product.manufacturer \
           ro.build.version.release ro.build.version.sdk ro.build.version.sdk_full ro.build.version.incremental \
           ro.build.type ro.build.flavor ro.build.fingerprint ro.vendor.build.fingerprint \
           ro.hardware ro.board.platform ro.soc.model ro.soc.manufacturer ro.board.api_level \
           ro.board.first_api_level ro.vndk.version ro.product.cpu.abi ro.boot.dynamic_partitions \
           ro.boot.slot_suffix ro.boot.flash.locked ro.boot.verifiedbootstate ro.boot.veritymode \
           ro.boot.vbmeta.device_state ro.adb.secure; do r "$p"; done
  sec "kernel"; D shell uname -a 2>&1 | tr -d '\r'
  sec "cpu"; D shell cat /proc/cpuinfo 2>&1 | grep -m6 -E "Processor|model|CPU part|Hardware" | tr -d '\r'
  sec "screen"; D shell wm size 2>&1 | tr -d '\r'; D shell wm density 2>&1 | tr -d '\r'
  sec "e-ink classes"; D shell 'ls -l /sys/class/ebc /sys/class/sepdc 2>&1' | tr -d '\r'
  sec "sepdc debug nodes (as shell)"
  D shell 'for f in /sys/class/sepdc/debug/*; do v=$(head -c 80 "$f" 2>&1 | tr "\n" " "); echo "$(basename "$f"): $v"; done' | tr -d '\r'
  sec "ebc attrs"; D shell 'for f in /sys/class/ebc/*; do v=$(head -c 80 "$f" 2>&1 | tr "\n" " "); echo "$(basename "$f"): $v"; done' | tr -d '\r'
  sec "drm"; D shell 'ls -l /dev/dri /sys/class/drm 2>&1' | tr -d '\r'
  D shell 'cat /sys/class/drm/card0-DSI-1/modes 2>&1 | head -3' | tr -d '\r'
  sec "backlight"; D shell 'for f in /sys/class/backlight/*/brightness /sys/class/backlight/*/max_brightness; do printf "%-52s %s\n" "$f" "$(cat "$f" 2>&1)"; done' | tr -d '\r'
  sec "input devices"; D shell getevent -pl 2>&1 | tr -d '\r'
  sec "storage"; D shell 'ls -l /dev/block/by-name 2>&1' | tr -d '\r'
  sec "block sizes (name, node, 512B sectors, bytes, GiB)"
  # the multiplication happens in awk, not on the device: the device's shell is 32-bit and turns a 4 GiB
  # partition into 0 (measured on the Color 7: super came out 0 and userdata 33406464)
  D shell 'for l in /dev/block/by-name/*; do p=$(readlink -f "$l"); n=$(basename "$p")
           case "$n" in *p[0-9]*) d=${n%"p"*};; *) d=$(echo "$n" | sed "s/[0-9]*\$//");; esac
           echo "$(basename "$l") $n $(cat "/sys/block/$d/$n/size" 2>/dev/null)"; done' \
    | tr -d '\r' | awk '{ b = $3 * 512; printf "%-18s %-14s %-12s %15.0f %8.2f GiB\n", $1, $2, $3, b, b/1073741824 }'
  sec "mapper"; D shell 'ls -l /dev/block/mapper 2>&1' | tr -d '\r'
  sec "filesystem usage"; D shell df -k 2>&1 | tr -d '\r'
  sec "mount types"; D shell 'mount | grep -E "erofs|ext4|f2fs"' | tr -d '\r'
  sec "services"; D shell service list 2>&1 | grep -iE "epd|eink|onyx|panel|refresh" | tr -d '\r'
  sec "onyx packages"; D shell pm list packages 2>&1 | grep -iE "onyx|boox|eink" | tr -d '\r'
  sec "e-ink binaries"; D shell 'find /system /system_ext /product /vendor -maxdepth 5 \( -iname "*epd*" -o -iname "*eink*" -o -iname "*mxo*" -o -iname "*moxion*" \) 2>/dev/null' | tr -d '\r'
  sec "quick-setting tiles"; D shell "settings get system sysui_qs_tiles" 2>&1 | tr -d '\r'
  sec "screencap"
} > "$OUT/survey.txt" 2>&1

# Binary captures, the only way that works on this build family. A denied read leaves a 0-byte file and a
# line in denied.txt rather than stopping the run.
: > "$OUT/denied.txt"
grab() {
  size=$(D shell "stat -c %s '$1' 2>/dev/null" | tr -d '\r')
  D exec-out "cat '$1'" > "$OUT/$(basename "$1")" 2>/dev/null
  got=$(wc -c < "$OUT/$(basename "$1")" | tr -d ' ')
  if [ "${size:-0}" = "$got" ] && [ "$got" != 0 ]; then echo "  grabbed $(basename "$1") ($got B)"
  else echo "  DENIED or partial $(basename "$1") (wanted ${size:-?}, got $got)"; echo "$1" >> "$OUT/denied.txt"; rm -f "$OUT/$(basename "$1")"; fi
}
# SKIP_FILES=1 captures only survey.txt (fast; the binary grabs below are the slow part, ~90 MB).
[ "${SKIP_FILES:-0}" = 1 ] && { echo "survey: SKIP_FILES=1, no binaries captured"; exit 0; }
D exec-out screencap -p > "$OUT/screencap.png" 2>/dev/null
echo "  screencap.png $(wc -c < "$OUT/screencap.png" | tr -d ' ') B"
for f in /system/framework/services.jar /system/framework/framework.jar /system/lib64/libonyx_epd_listener.so; do
  D shell "ls '$f' >/dev/null 2>&1" && grab "$f"
done
KCB=$(D shell pm path com.onyx 2>/dev/null | tr -d '\r' | sed 's/^package://' | head -1)
[ -n "$KCB" ] && grab "$KCB"

echo
echo "survey: wrote $OUT/survey.txt and the captures listed in it."
echo "survey: nothing was written to the device. Compare two units with:"
echo "          diff downloads/survey/Go7/survey.txt downloads/survey/GoColor7/survey.txt"
