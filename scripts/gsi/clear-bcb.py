#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Clear the boot-control block in `misc`, to break a recovery loop.

When Android cannot mount /data it writes a request into the `misc` partition and reboots into recovery,
which is what produces "Can't load Android system. Your data may be corrupt" with Try again / Factory data
reset. Until that request is cleared the device returns to recovery on EVERY boot, and Android never gets
another chance to mount or format /data. Recovery's own "Try again" clears it; this is the fallback for
when that is not available or does not stick.

It restores the `misc` captured by the backup step of the api35f flash on 2026-09-13, taken while the
reader was booting normally on api35d, so the block is returned byte-exact to a known good state rather
than blindly zeroed (misc holds vendor data beyond the BCB on Qualcomm devices).

    python3 scripts/gsi/clear-bcb.py
"""
import hashlib, os, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gsikit as k

BASE = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))   # the repository root
WANT_SHA = "6c93debe281b2edb"          # prefix recorded in flash-150146.log's verified backup set
CANDIDATES = [f"{BASE}/backups/gsi/misc.img", f"{BASE}/backups/los-23.2-live-20260911/misc.img"]


def _sha256(path):
    """Local, so this fallback never depends on a helper that may not exist in gsikit."""
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 22), b""):
            h.update(chunk)
    return h.hexdigest()


def main():
    src = None
    for c in CANDIDATES:
        if os.path.exists(c) and _sha256(c).startswith(WANT_SHA):
            src = c
            break
    if src is None:
        print(k.BAD + f"no misc backup matching {WANT_SHA}.. found in {CANDIDATES}")
        return 1
    size = {n: s for n, _, s in k.PARTITIONS}["misc"]
    if os.path.getsize(src) != size:
        print(k.BAD + f"{src} is {os.path.getsize(src)} bytes, misc is {size}")
        return 1
    print("=" * 70)
    print("  BOOX GO 7  ->  clear the recovery request in misc")
    print("=" * 70)
    print(f"  restoring {src}")
    print("  Nothing else is touched. super, vbmeta_a and metadata stay exactly as they are.")

    if not k.wait_for_edl():
        return 1
    if not k.check_device_gpt():
        print(k.BAD + "unexpected device layout; nothing written")
        return 1

    print("\nWRITING misc (1,048,576 bytes (1.0 MB))")
    w = k.edl("w", "misc", src)
    if "Wrote" not in w.stdout or w.returncode != 0:
        print(k.BAD + f"misc: write not confirmed (rc={w.returncode}); NOT rebooting")
        return 1
    scratch = f"{BASE}/downloads/gsi/flash/.verify.tmp"
    try:
        got = k.edl_read("misc", scratch, size)
    finally:
        if os.path.exists(scratch):
            os.remove(scratch)
    if got is None or not got.startswith(WANT_SHA):
        print(k.BAD + f"misc: read-back {got} does not match {WANT_SHA}..; NOT rebooting")
        return 1
    print(k.OK + "misc: written and read back, sha matches")

    k.edl_reset()
    print("\n  DONE. The reader should boot normally now and format /data itself.")
    print("  Release the cable's EDL button, or it will land straight back in 9008.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
