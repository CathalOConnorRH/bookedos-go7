#!/usr/bin/env python3
"""Framework refresh mode -> waveform index, for one Onyx panel, read offline.

Two repo artifacts answer a question that an earlier pass called root-only:

  * `downloads/goc7/waveform/eink_waveform.wbf` -- the byte at file offset **0x10** is
    `waveform_mode_version`; the kernel says so itself in its printf at 0x320ae4e
    ("waveform_mode_version[0x10]=0x%x").  The Color 7's file says 0x16 = 22.
  * `downloads/goc7/kernel-9661` -- a 19-entry descriptor table at `0x37ea000+0x2f8`,
    each entry `{u32 mode_version; u32 flag; s32 map[17];}`, indexed by the framework
    mode enum (0 normal, 1 DU, 2 A2, 3 REGAL, 4 X, 5 REGAL+, ... 0x10).  A map value is
    the waveform's index inside the `.wbf`; **-1 means the panel has no waveform for
    that mode**, so the driver substitutes 0xff and does not change the waveform.

Why this is readable now: an earlier pass concluded the table is "populated at boot from
the firmware file, so zero-filled in the Image".  That is true of `.bss` and of runtime
state; this table is statically initialised, so it is in `.data`, which a raw ARM64
`Image` carries verbatim.  Only the row *selector* is runtime state (a word at
`0x37ea000+0x89c`), and we do not need to read it because the kernel picks the row by
matching `mode_version` against that file byte, at `get_glr16_mode_index` (**0x551600**):

    ldrb w1, [fw->data + 0x10]
    for row in 0..18: if (desc[row].mode_version == w1) selector = row   # else 0x7fffffff

The Image's selector holds `0xffffffff`, which is this function's *not yet looked up*
value (`cmn w2, #1` at 0x55161c) -- not the failure value, which is `0x7fffffff`
(stored at 0x5517d4).  Getting those two apart matters: `0xffffffff` in an Image is
normal, `0x7fffffff` would mean a panel whose waveform version the kernel does not know.

The Regal swap is *conditional*, and the condition resolves against the shipped device
tree.  Call site (**0x5428ec**):

    ldrb w8, [epdc+0x888]; sxtb w9, w8
    tbz  w9, #31, #skip            ; bit 31 must be SET -> the byte at +0x888 must be NEGATIVE
    ldr  w8, [epdc+0x4c]
    cmp  w8, #1
    b.lt #skip                     ; and epdc+0x4c must be >= 1
    bl   onyx_waveform_mode_swap_regal_and_regal_plus   ; swaps map[5] <-> map[16]

Either guard alone skips the swap.  +0x888 is written through a computed register offset
(there is no `strb [x?, #0x888]` anywhere in the image), so its value is not readable
offline -- which does not weaken the conclusion, because a negative +0x888 can only ever
*permit* the swap, never force it past a failing `waveform_file_format`.

`epdc+0x4c` is filled from the DT property **`waveform_file_format`** (`str w8, [x20,
#0x4c]` at 0x55878c, reading the name at 0x320bcb5), whose failure path prints "get
waveform_file_format failed! set default val 0!".  That property is **absent** from
`downloads/goc7/overlay.dts` and from `color7.dts`, so it defaults to 0, `b.lt` is taken,
and **the swap does not happen on the Color 7**.  `--dt` re-checks this; `--swap` forces
the other variant to see what it would change.

The answer is self-checking: every index must lie in `0 .. mode_num-1` of the `.wbf`, so
a wrong row shows up as an out-of-range index instead of a plausible table.

Not claimed: that an offerable mode looks *good* on glass.  Only a look at the panel
settles that, and `screencap` cannot see the panel (§3 rule 6).

Usage:
    modemap.py <Image> <file.wbf> [--dt file.dts ...] [--swap]
    modemap.py <Image> <file.wbf> --all
"""
import argparse
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from wbf import Wbf

DESC_BASE = 0x37ea000 + 0x2f8
DESC_STRIDE = 0x4c
DESC_COUNT = 19
SELECTOR = 0x37ea000 + 0x89c
SELECTOR_UNSET = 0xffffffff        # cmn w2,#1 at 0x55161c
SELECTOR_FAILED = 0x7fffffff       # stored at 0x5517d4 when no row matches
MODE_VERSION_OFF = 0x10            # ldrb [fw+0x10] at 0x551630
FILE_FORMAT_FIELD = 0x4c           # DT waveform_file_format -> epdc+0x4c (0x55878c)

FRAMEWORK = {0: "normal/GLR", 1: "DU", 2: "A2", 3: "REGAL", 4: "X", 5: "REGAL+",
             6: "mode6", 7: "mode7", 8: "mode8", 9: "mode9", 10: "mode10",
             11: "mode11", 12: "mode12", 13: "mode13", 14: "mode14 (0e)",
             15: "mode15", 16: "mode16"}


def descriptors(image_path):
    d = open(image_path, "rb").read()
    rows = []
    for i in range(DESC_COUNT):
        off = DESC_BASE + i * DESC_STRIDE
        mv, flag = struct.unpack("<2I", d[off:off + 8])
        m = list(struct.unpack("<17i", d[off + 8:off + 8 + 68]))
        rows.append({"row": i, "mode_version": mv, "flag": flag, "map": m, "off": off})
    sel = struct.unpack("<I", d[SELECTOR:SELECTOR + 4])[0]
    return rows, sel


def dt_file_format(paths):
    """None if absent (driver default 0); else the value.  Text-level match on .dts."""
    for p in paths:
        try:
            txt = open(p, errors="replace").read()
        except OSError as e:
            print(f"warning: {p}: {e}", file=sys.stderr)
            continue
        for i, line in enumerate(txt.splitlines(), 1):
            if "waveform_file_format" in line:
                digits = "".join(c for c in line.split("waveform_file_format")[-1]
                                 if c.isdigit())
                return int(digits) if digits else 0, f"{p}:{i}"
    return None, None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("image")
    ap.add_argument("wbf")
    ap.add_argument("--dt", nargs="+", default=[],
                    help="decompiled DT(s) to check waveform_file_format against")
    ap.add_argument("--swap", action="store_true",
                    help="apply the Regal swap regardless of the DT condition")
    ap.add_argument("--all", action="store_true")
    a = ap.parse_args()

    w = Wbf(a.wbf)
    table, sel = descriptors(a.image)
    want = w.data[MODE_VERSION_OFF]
    hits = [r for r in table if r["mode_version"] == want]

    print(f"{a.wbf}: waveform_mode_version[0x10] = {want} (0x{want:02x}); "
          f"{w.mode_num} waveform slots, valid indices 0..{w.mode_num - 1}")
    if sel == SELECTOR_UNSET:
        note = "not yet looked up, normal for an Image"
    elif sel == SELECTOR_FAILED:
        note = "lookup FAILED for this panel -- no row matched its mode_version"
    else:
        note = "carries a resolved row"
    print(f"kernel selector 0x{SELECTOR:x} = 0x{sel:08x}  ({note})")

    if a.all:
        print(f"\n{'row':>3} {'ver':>4} {'flg':>3}  map[0..16]"
              f"{'':<4}  fits {w.mode_num} slots?")
        for r in table:
            fits = all(v == -1 or 0 <= v < w.mode_num for v in r["map"])
            mark = "   <== matched by mode_version" if r in hits else ""
            print(f"{r['row']:>3} {r['mode_version']:>4} {r['flag']:>3}  "
                  f"{str(r['map']):<60} {'yes' if fits else 'NO'}{mark}")
        return

    if not hits:
        sys.exit(f"no descriptor has mode_version {want}: this kernel does not know this "
                 f"panel's waveform version.  This is the SELECTOR_FAILED case -- do not "
                 f"pick a row by eye; run with --all to see what the kernel does know.")
    if len(hits) > 1:
        print(f"warning: {len(hits)} descriptors claim mode_version {want}; the kernel's "
              "walk takes the last write, reported here", file=sys.stderr)

    # 0x5428ec: swap only if epdc+0x4c >= 1, i.e. DT waveform_file_format >= 1
    do_swap = a.swap
    basis = "--swap given"
    if a.dt:
        ff, where = dt_file_format(a.dt)
        do_swap = ff is not None and ff >= 1
        basis = (f"waveform_file_format = {ff} at {where}" if ff is not None
                 else "waveform_file_format absent from the DT -> driver default 0 -> < 1")
    r = hits[-1]
    eff = list(r["map"])
    if do_swap:
        eff[5], eff[16] = eff[16], eff[5]
    print(f"\ndescriptor: row {r['row']} @ 0x{r['off']:x} "
          f"(mode_version {r['mode_version']}, flag {r['flag']})")
    print(f"Regal map[5]<->map[16] swap: {'APPLIED' if do_swap else 'NOT applied'}"
          f"  [{basis}]")
    print(f"note: the swap's first guard (0x5428fc) additionally needs the byte at "
          f"epdc+0x888 to be negative; it is written through a computed offset and cannot "
          f"be read offline, but it can only permit the swap, never force it past a failing "
          f"{FILE_FORMAT_FIELD:#x}.\n")

    # get_waveform_mode_index (0x5514e8): for mode == 0xe the map is *bypassed* and the
    # mode itself is returned (`csel w0, w19, w8, eq` at 0x551530), so row 17's map[14]
    # is never consulted.  And fn_5513d0 replaces a -1 result with 0xff (0x5514a0), which
    # is why 0xff appears in traces without ever appearing in the file.
    bad = [i for i, v in enumerate(eff) if i != 14 and v != -1
           and not 0 <= v < w.mode_num]
    print(f"{'fw mode':>7} {'name':<14} {'stored':>6} {'used':>5}  meaning")
    for i in range(17):
        v = eff[i]
        star = "*" if eff[i] != r["map"][i] else " "
        if i == 14:
            note = (f"map bypassed: 0x551530 returns 14 itself, not map[14]="
                    f"{r['map'][14]}. 14 is out of range for a {w.mode_num}-slot file, "
                    f"so it is a sentinel consumed elsewhere, not an offerable waveform.")
            print(f"{i:>7} {FRAMEWORK[i]:<14} {r['map'][i]:>6} {'14':>5}{star} {note}")
            continue
        if v == -1:
            note = "no waveform -> caller substitutes 0xff (0x5514a0), waveform unchanged"
        else:
            ent = w._sizes.get((v, 0))
            note = f"waveform slot {v}" + (f", {ent[1]} B at 0x{ent[0]:x} (at temp 0)"
                                           if ent else "")
        print(f"{i:>7} {FRAMEWORK[i]:<14} {r['map'][i]:>6} {v:>5}{star} {note}")
    if bad:
        print(f"\nWARNING: out-of-range indices at framework modes {bad} for a "
              f"{w.mode_num}-slot file", file=sys.stderr)
    print(f"\nmodes with a waveform : {[i for i, v in enumerate(eff) if v != -1 and i != 14]}")
    print(f"modes without one     : {[i for i, v in enumerate(eff) if v == -1]}")
    print("mode 14               : sentinel, map bypassed -- exclude it too")
    print("\nIf the selector is unset or failed, every mode except 14 returns -1, so a "
          "panel whose version the kernel does not know accepts *no* mode at all -- that "
          "is the failure to look for if updates silently never change waveform.")
    print("\nNot claimed: whether an offerable mode looks good on glass, and whether the "
          "framework names above are right for modes 6..16 -- only 0..5 are named by "
          "the enum in §10.3; the rest are reported as numbers.")


if __name__ == "__main__":
    main()
