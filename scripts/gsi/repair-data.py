#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Repair the /metadata + /data pairing after an interrupted first boot.

Symptom this fixes: the reader stops in recovery with "Can't load Android system. Your data may be
corrupt", and recovery's own factory data reset does NOT clear it, no matter how many times it runs.

Why: /metadata holds the file-based-encryption key material for /data. A first boot that is cut off part
way through formatting /data (for example when `edl reset` hangs and the device half-reboots out of an EDL
session) leaves key material in /metadata describing a /data that was never finished. Recovery's factory
reset formats /data but leaves /metadata alone, so the mismatch survives and the boot fails again.

This writes ONLY the fresh formatted metadata image and erases userdata, so the pair is reset together and
the next boot creates a matching set. super and vbmeta_a are already on the device and were verified by
read-back at flash time, so they are deliberately NOT rewritten: this takes about a minute, not seven.
"""
import json, os, sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__))))
import gsikit as k

BASE = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))   # the repository root
FLASH_DIR = os.path.join(BASE, "downloads/gsi/flash")


def main():
    m = json.load(open(os.path.join(FLASH_DIR, "manifest.json")))
    print("=" * 70)
    print("  BOOX GO 7  ->  repair the /metadata + /data pairing")
    print("=" * 70)
    print("  Writes metadata (fresh, formatted) and erases userdata. Nothing else is touched.")
    print("  super and vbmeta_a stay exactly as flashed and verified.")

    if not k.wait_for_edl():
        return 1
    if not k.check_device_gpt():
        print(k.BAD + "unexpected device layout; nothing written")
        return 1

    e = m["images"]["metadata"]
    size = {n: s for n, _, s in k.PARTITIONS}["metadata"]
    print(f"\nWRITING metadata ({k.human(e['size'])})")
    w = k.edl("w", "metadata", e["file"])
    if "Wrote" not in w.stdout or w.returncode != 0:
        print(k.BAD + f"metadata: write not confirmed (rc={w.returncode}); NOT rebooting")
        for line in w.stdout.splitlines()[-8:]:
            if line.strip():
                print("      " + line.strip()[:100])
        return 1

    scratch = os.path.join(FLASH_DIR, ".verify.tmp")
    try:
        got = k.edl_read("metadata", scratch, size)
    finally:
        if os.path.exists(scratch):
            os.remove(scratch)
    if got is None:
        print(k.BAD + "metadata: read-back failed; NOT rebooting")
        return 1
    if got != e["sha256"]:
        print(k.BAD + f"metadata: read-back sha {got[:16]} != image {e['sha256'][:16]}; NOT rebooting")
        return 1
    print(k.OK + "metadata: written and read back, sha matches")

    print("\nERASING userdata")
    r = k.edl("e", "userdata")
    print((k.OK if r.returncode == 0 else k.BAD) + f"erase userdata rc={r.returncode}")
    if r.returncode != 0:
        print(k.BAD + "erase failed; NOT rebooting")
        return 1

    k.edl_reset()
    print("\n" + "=" * 70)
    print("  REPAIR COMPLETE. The reader should now boot and format /data itself.")
    print("=" * 70)
    print("  First boot after this takes longer than usual while it formats.")
    print("  If the reset line above was not confirmed: hold power ~20 s until the LED blinks twice,")
    print("  release, then tap power once.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
