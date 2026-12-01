#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""READ-ONLY diagnosis of why Android cannot mount or format /data.

Nothing is written, erased or reset. It is safe to run at any time and cannot make the situation worse.

Background: on 2026-09-13 both api35f and api35d (the latter proven to flash, erase userdata, format /data
and reach the setup wizard earlier the same day) ended in recovery with "Can't load Android system. Your
data may be corrupt". Recovery's factory data reset never cleared it. super, vbmeta and metadata were all
rewritten and verified by read-back, and userdata was erased, so the system image was ruled out.

The open question is what is actually in userdata after an `edl e userdata` that reports rc=0. If the erase
is a no-op, /data still holds an old filesystem, which would explain every symptom at once.

It reads:
  * the GPT, to locate userdata and confirm the layout
  * the first 4 MB of userdata, where an ext4 or f2fs superblock would live
  * a 1 MB sample about 1 GB in, to catch backup superblocks a shallow erase would miss
  * metadata (16 MB) and misc (1 MB), whole, since they are small

It leaves the device IN EDL so a fix can follow in the same session without another cable dance.
"""
import os, re, subprocess, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gsikit as k

BASE = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))   # the repository root
OUT = f"{BASE}/downloads/gsi/diag"
SECTOR = 512


def classify(path, label):
    """Say what a blob actually is, rather than guessing."""
    if not os.path.exists(path) or os.path.getsize(path) == 0:
        print(f"  {label}: MISSING or empty")
        return
    d = open(path, "rb").read()
    n = len(d)
    zeros = d.count(0)
    ff = d.count(0xFF)
    print(f"  {label}: {n:,} bytes, {100.0 * zeros / n:.2f}% zero, {100.0 * ff / n:.2f}% 0xFF")
    # ext4 superblock: magic 0xEF53 at offset 0x438 of the fs (fs starts at 0 here)
    ext4 = len(d) > 0x43A and d[0x438:0x43A] == b"\x53\xEF"
    # f2fs superblock magic 0xF2F52010 little endian at offset 0x400
    f2fs = len(d) > 0x404 and d[0x400:0x404] == b"\x10\x20\xF5\xF2"
    # crypto footer / metadata encryption marker
    has_text = [t for t in (b"ext4", b"f2fs", b"crypto", b"DEFAULT_KEY", b"dm-default-key") if t in d[:1 << 20]]
    if ext4:
        print("      -> ext4 superblock PRESENT (magic 0xEF53 at 0x438)")
    if f2fs:
        print("      -> f2fs superblock PRESENT (magic 0xF2F52010 at 0x400)")
    if not ext4 and not f2fs:
        print("      -> no ext4/f2fs superblock at the usual offsets")
    if has_text:
        print(f"      -> strings found: {[t.decode() for t in has_text]}")
    if zeros == n:
        print("      -> ENTIRELY ZERO (a real erase)")


def main():
    os.makedirs(OUT, exist_ok=True)
    print("=" * 72)
    print("  BOOX GO 7  ->  READ-ONLY diagnosis of the /data failure")
    print("=" * 72)
    print("  Nothing is written, erased or reset. The device is left in EDL on purpose.")

    if not k.wait_for_edl():
        return 1

    print("\n--- GPT")
    g = k.edl("printgpt")
    gpt = g.stdout + g.stderr
    open(f"{OUT}/printgpt.txt", "w").write(gpt)
    start = sectors = None
    for line in gpt.splitlines():
        if re.search(r"\buserdata\b", line):
            print("  " + line.strip()[:120])
            nums = [int(x, 0) for x in re.findall(r"0x[0-9a-fA-F]+|\b\d{3,}\b", line)]
            if len(nums) >= 2:
                start, sectors = nums[0], nums[1]
    if start is None:
        print(k.BAD + "could not find userdata in the GPT; see downloads/gsi/diag/printgpt.txt")
        return 1
    print(f"  userdata: start sector {start:,}, {sectors:,} sectors "
          f"({sectors * SECTOR / 1024 ** 3:.1f} GB)")

    print("\n--- reading the head of userdata (4 MB, where a superblock lives)")
    head = f"{OUT}/userdata-head.bin"
    k.edl("rs", str(start), str(8192), head)

    deep_off = start + (1 << 30) // SECTOR       # about 1 GB in
    print("--- reading a 1 MB sample about 1 GB into userdata (backup superblocks)")
    deep = f"{OUT}/userdata-deep.bin"
    k.edl("rs", str(deep_off), str(2048), deep)

    print("--- reading metadata (16 MB) and misc (1 MB) whole")
    meta, misc = f"{OUT}/metadata.bin", f"{OUT}/misc.bin"
    k.edl("r", "metadata", meta)
    k.edl("r", "misc", misc)

    print("\n" + "=" * 72)
    print("  WHAT IS ACTUALLY THERE")
    print("=" * 72)
    classify(head, "userdata head (4 MB)")
    classify(deep, "userdata +1 GB (1 MB)")
    classify(meta, "metadata (16 MB)")
    classify(misc, "misc (1 MB)")

    print("\n--- misc first 128 bytes (the boot control block: a command here forces recovery)")
    if os.path.exists(misc):
        b = open(misc, "rb").read(128)
        print("  " + b[:64].hex())
        txt = "".join(chr(c) if 32 <= c < 127 else "." for c in b)
        print("  " + txt)

    print("\n  Device left in EDL. Files in downloads/gsi/diag/")
    return 0


if __name__ == "__main__":
    sys.exit(main())
