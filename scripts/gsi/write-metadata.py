#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
Give the reader a formatted metadata partition and a blank userdata, then reset.

Why: the stock first-stage init (inside the untouched boot image) can fsck a
metadata filesystem but cannot create one from a blank partition, and every
flash so far erased metadata. Without /metadata the boot never reaches the
system and lands in recovery. The DSU test, the only boot that reached the new
system, ran with metadata intact.

Writes downloads/gsi/flash/metadata-fresh.img (16 MB ext4, features limited to
what a 4.19 kernel mounts, root labeled metadata_file) to `metadata` with a
read-back compare, erases `userdata` so LineageOS formats it itself on first
boot, then resets. super and vbmeta_a are NOT touched (already correct).

    python3 scripts/gsi/write-metadata.py --dry-run
    python3 scripts/gsi/write-metadata.py
"""
import argparse, json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gsikit as k

FLASH_DIR = f"{k.BASE}/downloads/gsi/flash"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true")
    a = ap.parse_args()
    print("=" * 66); print("  BOOX GO 7  ->  write formatted metadata, blank userdata, reset"); print("=" * 66)
    ok = k.check_tools() and k.check_partition_table()
    m = json.load(open(os.path.join(FLASH_DIR, "manifest.json")))
    e = m["images"].get("metadata")
    size = {n: s for n, _, s in k.PARTITIONS}["metadata"]
    if not e or not os.path.exists(e["file"]) or os.path.getsize(e["file"]) != size or k.sha(e["file"]) != e["sha256"]:
        print(k.BAD + "metadata-fresh.img missing or does not match the manifest"); ok = False
    else:
        print(k.OK + f"metadata image {size:,} bytes, sha {e['sha256'][:16]}")
    print(k.OK + "PREFLIGHT PASSED" if ok else k.BAD + "PREFLIGHT FAILED")
    if a.dry_run or not ok:
        return 0 if ok else 1
    if not k.wait_for_edl():
        return 1
    if not k.check_device_gpt():
        return 1
    scratch = os.path.join(FLASH_DIR, ".verify.tmp")
    try:
        print("\nWRITING metadata")
        w = k.edl("w", "metadata", e["file"])
        if "Wrote" not in w.stdout or w.returncode != 0:
            print(k.BAD + "write not confirmed; NOT rebooting"); print(w.stdout[-600:]); return 1
        got = k.edl_read("metadata", scratch, size)
        if got != e["sha256"]:
            print(k.BAD + f"read-back {str(got)[:16]} != {e['sha256'][:16]}; NOT rebooting"); return 1
        print(k.OK + "metadata written and read back, sha matches")
        print("\nERASING userdata (LineageOS formats it on first boot)")
        r = k.edl("e", "userdata")
        print((k.OK if r.returncode == 0 else k.BAD) + f"erase userdata rc={r.returncode}")
        if r.returncode != 0:
            return 1
    finally:
        if os.path.exists(scratch):
            os.remove(scratch)
    k.edl_reset()
    print("\nDONE. Unplug the EDL cable, plug the normal one, hold power 3 s.")
    print("First boot formats data (a few minutes). If it still fails, the dump service")
    print("can now write into /metadata; read it with scripts/gsi/read-metadata.py.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
