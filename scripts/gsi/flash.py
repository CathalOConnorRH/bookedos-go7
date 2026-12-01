#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
The permanent GSI flash. Writes exactly two partitions, wipes two, reboots.

    python3 scripts/gsi/flash.py --dry-run    # every guard, touches nothing
    python3 scripts/gsi/flash.py              # do it (typed FLASH confirmation)

Order of operations on the device, each write read back and sha256-compared
against the built image before the next step:
  1. super     <- downloads/gsi/flash/super-gsi.img      (GSI + stock vendor side)
  2. vbmeta_a  <- downloads/gsi/flash/vbmeta-disabled.img (verification off)
  3. metadata <- downloads/gsi/flash/metadata-fresh.img (formatted, empty;
     the stock first-stage init cannot format a blank metadata partition)
  4. erase userdata (LineageOS formats it on first boot)
  4. reset

Refuses to start unless:
  - backups/gsi/ holds a manifest-verified byte-exact copy of every partition
    in the kit's table (scripts/gsi/backup.py), including super, vbmeta_a
    and metadata, so scripts/gsi/restore.py can put everything back;
  - downloads/gsi/flash/manifest.json exists and both images match its sha256;
  - the live partition table matches the expected layout (check_device_gpt).
Never reboots after a failed write or a mismatched read-back.
"""
import argparse, json, os, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gsikit as k

FLASH_DIR = f"{k.BASE}/downloads/gsi/flash"
ERASE = ["userdata"]   # metadata is WRITTEN (formatted image), never erased: stock first-stage init cannot format a blank one


def load_flash_manifest():
    p = os.path.join(FLASH_DIR, "manifest.json")
    if not os.path.exists(p):
        print(k.BAD + f"no {p}; run scripts/gsi/build-super.py first"); return None
    with open(p) as f:
        m = json.load(f)
    ok = True
    for name in ("super", "vbmeta_a", "metadata"):
        e = m["images"].get(name)
        if e is None:
            print(k.BAD + f"{name}: not in the flash manifest (run build-super.py, then record metadata-fresh.img)"); ok = False; continue
        if not os.path.exists(e["file"]):
            print(k.BAD + f"{name}: {e['file']} missing"); ok = False; continue
        size = os.path.getsize(e["file"])
        if size != e["size"]:
            print(k.BAD + f"{name}: size {size:,} != manifest {e['size']:,}"); ok = False; continue
        got = k.sha(e["file"])
        if got != e["sha256"]:
            print(k.BAD + f"{name}: sha {got[:16]} != manifest {e['sha256'][:16]}"); ok = False; continue
        print(k.OK + f"{name}: {k.human(size)}, sha {got[:16]}")
    part = {n: s for n, _, s in k.PARTITIONS}
    if m["images"]["super"]["size"] > part["super"]:
        print(k.BAD + "super image larger than the super partition"); ok = False
    if m["images"]["vbmeta_a"]["size"] != part["vbmeta_a"]:
        print(k.BAD + "vbmeta image is not exactly the vbmeta_a partition size"); ok = False
    return m if ok else None


def preflight():
    print("PREFLIGHT")
    ok = k.check_tools()
    ok &= k.check_partition_table()
    print("\nBACKUP SET (must verify before any write)")
    spec = [(n, s) for n, _, s in k.PARTITIONS]
    have_backup = os.path.isdir(k.BACKUP) and k.verify_backup_set(k.BACKUP, spec)
    print((k.OK if have_backup else k.BAD) +
          ("backup set verified; restore.py can undo this flash" if have_backup
           else f"no verified backup in {k.BACKUP}; run scripts/gsi/backup.py first"))
    ok &= have_backup
    print("\nBUILT IMAGES")
    m = load_flash_manifest()
    ok &= m is not None
    biggest = max(s for _, _, s in k.PARTITIONS)
    ok &= k.check_free_space(FLASH_DIR, biggest)
    print(k.OK + "PREFLIGHT PASSED" if ok else k.BAD + "PREFLIGHT FAILED")
    return ok, m


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--yes", action="store_true")
    a = ap.parse_args()
    print("=" * 70)
    print("  BOOX GO 7  ->  permanent GSI flash over EDL")
    print("=" * 70)
    ok, m = preflight()
    if a.dry_run:
        print("\ndry run: stopping before the device is touched. "
              + ("A real run would proceed." if ok else "A real run would refuse."))
        return 0 if ok else 1
    if not ok:
        return 1
    if not a.yes:
        print("\nThis writes super and vbmeta_a, then ERASES userdata and metadata.")
        print("Everything on the reader that was not copied off is gone after this.")
        if input("Type FLASH to continue: ").strip() != "FLASH":
            print(k.BAD + "not confirmed, nothing done"); return 1

    if not k.wait_for_edl():
        return 1
    if not k.check_device_gpt():
        print(k.BAD + "unexpected device layout; nothing written"); return 1

    scratch = os.path.join(FLASH_DIR, ".verify.tmp")
    try:
        for name in ("super", "vbmeta_a", "metadata"):
            e = m["images"][name]
            size = {n: s for n, _, s in k.PARTITIONS}[name]
            print(f"\nWRITING {name} ({k.human(e['size'])})")
            w = k.edl("w", name, e["file"])
            if "Wrote" not in w.stdout or w.returncode != 0:
                print(k.BAD + f"{name}: write not confirmed (rc={w.returncode}); NOT rebooting")
                for line in w.stdout.splitlines()[-8:]:
                    if line.strip():
                        print("      " + line.strip()[:100])
                return 1
            got = k.edl_read(name, scratch, size)
            if got is None:
                print(k.BAD + f"{name}: read-back failed; NOT rebooting"); return 1
            if name == "super" and e["size"] < size:
                # the image is shorter than the partition: compare only its span
                with open(scratch, "rb") as f:
                    h = k.hashlib.sha256(); left = e["size"]
                    while left:
                        b = f.read(min(1 << 20, left)); h.update(b); left -= len(b)
                    got = h.hexdigest()
            if got != e["sha256"]:
                print(k.BAD + f"{name}: read-back sha {got[:16]} != image {e['sha256'][:16]}; NOT rebooting")
                return 1
            print(k.OK + f"{name}: written and read back, sha matches")
        for name in ERASE:
            print(f"\nERASING {name}")
            r = k.edl("e", name)
            print((k.OK if r.returncode == 0 else k.BAD) + f"erase {name} rc={r.returncode}")
            if r.returncode != 0:
                print(k.BAD + "erase failed; NOT rebooting"); return 1

        # Clear any pending boot-control block. When /data fails, init writes
        # "boot-recovery ... --prompt_and_wipe_data --reason=..." into misc and reboots to recovery.
        # flash.py never wrote misc, so on 2026-09-13 that request survived FOUR reflashes and sent the
        # reader to recovery every time WITHOUT Android attempting a boot: the flashes were never tested.
        # Restore the misc captured while the reader was booting normally, rather than zeroing, because
        # misc carries vendor data beyond the block itself.
        bcb_src = os.path.join(k.BASE, "backups/gsi/misc.img")
        bcb_size = {n: sz for n, _, sz in k.PARTITIONS}["misc"]
        if not os.path.exists(bcb_src) or os.path.getsize(bcb_src) != bcb_size:
            print(k.BAD + f"missing or wrong-sized misc backup at {bcb_src}; NOT rebooting"); return 1
        print("\nCLEARING the boot-control block (misc)")
        w = k.edl("w", "misc", bcb_src)
        if "Wrote" not in w.stdout or w.returncode != 0:
            print(k.BAD + f"misc: write not confirmed (rc={w.returncode}); NOT rebooting"); return 1
        import hashlib as _hl
        _h = _hl.sha256()
        with open(bcb_src, "rb") as _f:
            for _c in iter(lambda: _f.read(1 << 22), b""):
                _h.update(_c)
        want = _h.hexdigest()
        got = k.edl_read("misc", scratch, bcb_size)
        if got is None:
            print(k.BAD + "misc: read-back failed; NOT rebooting"); return 1
        if got != want:
            print(k.BAD + f"misc: read-back sha {got[:16]} != {want[:16]}; NOT rebooting"); return 1
        print(k.OK + "misc: pending recovery request cleared, written and read back, sha matches")
    finally:
        if os.path.exists(scratch):
            os.remove(scratch)

    k.edl_reset()
    print("\n" + "=" * 70)
    print("  FLASH COMPLETE. super, vbmeta_a, metadata verified; userdata erased.")
    print("=" * 70)
    print("  If the reset line above says it was sent, the reader is booting; leave the cable button alone.")
    print("  If not: hold power ~20 s until the LED blinks twice, release, tap power once. Undo: scripts/gsi/restore.py")
    return 0


if __name__ == "__main__":
    sys.exit(main())
