#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
Put the GSI-affected partitions back exactly as backup.py found them.

    python3 scripts/gsi/restore.py --dry-run   # guards + guard self-test, touches nothing
    python3 scripts/gsi/restore.py             # do it

Writes super, vbmeta_a/b, vbmeta_system_a/b, boot_a/b, dtbo_a/b and misc back
from backups/gsi/, reading each partition back off the device after its write
and comparing sha256 against the manifest. Any mismatch stops the run on the
spot and the device is NOT rebooted, exactly as scripts/FIX.py does, because a
half-written super with a reset behind it is the brick.

Every image is verified against the manifest BEFORE the first byte is written,
so a missing or corrupted backup is caught while the device is still untouched.

--dry-run additionally self-tests those refusals against a throwaway copy in a
temp directory: it builds a good set, then breaks it four different ways, and
requires the guard to refuse each time. Nothing in that self-test goes near the
device or the real backups/.

userdata is not covered. See gsikit.USERDATA_EXCLUSION for why.
"""
import argparse
import json
import os
import shutil
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gsikit as k

SPEC = [(name, size) for name, _, size in k.PARTITIONS]


# --------------------------------------------------------------------------
# guard self-test: prove verify_backup_set refuses, using a throwaway copy
# --------------------------------------------------------------------------

def _make_set(directory, files):
    """files = {name: bytes}. Writes images plus a matching manifest."""
    os.makedirs(directory, exist_ok=True)
    parts = {}
    for name, blob in files.items():
        with open(os.path.join(directory, f"{name}.img"), "wb") as f:
            f.write(blob)
        parts[name] = {
            "size": len(blob),
            "sha256": k.sha(os.path.join(directory, f"{name}.img")),
            "block_device": "test",
        }
    with open(os.path.join(directory, k.MANIFEST_NAME), "w") as f:
        json.dump({"partitions": parts}, f, indent=2, sort_keys=True)
    return [(n, len(b)) for n, b in files.items()]


def selftest_guards():
    """
    Run the real verify_backup_set() against a deliberately broken temp copy.
    Returns True only if it accepts the good set and refuses all four breakages.
    """
    print("\nGUARD SELF-TEST (throwaway copy in a temp dir, device untouched)")
    root = tempfile.mkdtemp(prefix="gsi-restore-selftest-")
    passed = True
    try:
        good = os.path.join(root, "good")
        files = {"alpha": b"A" * 4096, "beta": b"B" * 8192}
        spec = _make_set(good, files)

        cases = []

        # 1. intact set must be accepted
        cases.append(("intact set is accepted", good, spec, True))

        # 2. one image file missing must be refused
        missing = os.path.join(root, "missing")
        shutil.copytree(good, missing)
        os.remove(os.path.join(missing, "beta.img"))
        cases.append(("missing image is refused", missing, spec, False))

        # 3. one byte flipped must be refused on sha256
        corrupt = os.path.join(root, "corrupt")
        shutil.copytree(good, corrupt)
        with open(os.path.join(corrupt, "beta.img"), "r+b") as f:
            f.seek(17)
            f.write(b"X")
        cases.append(("flipped byte is refused on sha256", corrupt, spec, False))

        # 4. right sha in the manifest but wrong length on disk must be refused
        short = os.path.join(root, "short")
        shutil.copytree(good, short)
        with open(os.path.join(short, "alpha.img"), "r+b") as f:
            f.truncate(2048)
        cases.append(("truncated image is refused", short, spec, False))

        # 5. no manifest at all must be refused
        nomanifest = os.path.join(root, "nomanifest")
        shutil.copytree(good, nomanifest)
        os.remove(os.path.join(nomanifest, k.MANIFEST_NAME))
        cases.append(("set with no manifest is refused", nomanifest, spec, False))

        for label, directory, sp, expect in cases:
            got = k.verify_backup_set(directory, sp, verbose=False)
            if got == expect:
                print(k.OK + f"{label} (verify returned {got})")
            else:
                print(k.BAD + f"{label}: verify returned {got}, expected {expect}")
                passed = False
    finally:
        shutil.rmtree(root, ignore_errors=True)

    print((k.OK if passed else k.BAD) +
          ("guard self-test PASSED" if passed else "guard self-test FAILED"))
    return passed


# --------------------------------------------------------------------------

def preflight(backup_dir, dry_run):
    print("PREFLIGHT")
    ok = True
    ok &= k.check_tools()
    ok &= k.check_partition_table()

    if os.path.isdir(backup_dir):
        print(k.OK + f"backup directory present: {backup_dir}")
        print("\nVERIFYING the backup set BEFORE anything is written")
        set_ok = k.verify_backup_set(backup_dir, SPEC)
        if set_ok:
            print(k.OK + f"all {len(SPEC)} images verified against the manifest")
        else:
            print(k.BAD + "backup set does NOT verify")
    else:
        set_ok = False
        print(k.WARN + f"no backup directory at {backup_dir}")
        print(k.WARN + "run `python3 scripts/gsi/backup.py` first; there is "
                       "nothing to restore from yet")

    if not dry_run:
        # A real run must have a complete, verified set. A dry run reports the
        # state and keeps going so the guard self-test still gets to run.
        ok &= set_ok

    print(k.OK + "PREFLIGHT PASSED" if ok else k.BAD + "PREFLIGHT FAILED")
    return bool(ok), set_ok


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true",
                    help="run every guard, self-test the refusals, touch nothing")
    ap.add_argument("--backup-dir", default=k.BACKUP,
                    help=f"where the images live (default {k.BACKUP})")
    ap.add_argument("--yes", action="store_true",
                    help="skip the typed confirmation on a real run")
    a = ap.parse_args()

    print("=" * 70)
    print("  BOOX GO 7  ->  EDL restore of the GSI-affected partitions")
    print("=" * 70)
    print(f"  source     : {a.backup_dir}")
    print(f"  partitions : {', '.join(n for n, _, _ in k.PARTITIONS)}")
    print(f"  total      : {k.human(k.TOTAL_BYTES)}")
    print()

    ok, set_ok = preflight(a.backup_dir, a.dry_run)

    if a.dry_run:
        if not selftest_guards():
            return 1
        if not ok:
            return 1
        print("\nSUMMARY")
        print(k.OK + "tool, programmer and partition-table guards all ran")
        print(k.OK + "the refusal guards were exercised against a broken temp copy")
        if set_ok:
            print(k.OK + f"the real set in {a.backup_dir} verifies and a real run "
                         "would proceed to wait for 9008")
        else:
            print(k.WARN + f"the real set in {a.backup_dir} is absent or does not "
                           "verify, so a real run would refuse here and exit 1")
        print("\ndry run: no EDL session was opened, nothing was read, nothing "
              "was written.")
        return 0

    if not ok:
        return 1

    if not a.yes:
        print("\nThis writes 11 partitions, including the whole 6,144 MB super.")
        answer = input("Type RESTORE to continue: ").strip()
        if answer != "RESTORE":
            print(k.BAD + "not confirmed, nothing done")
            return 1

    manifest, err = k.read_manifest(a.backup_dir)
    if err:
        print(k.BAD + err)
        return 1

    biggest = max(size for _, _, size in k.PARTITIONS)
    if not k.check_free_space(a.backup_dir, biggest):
        print(k.BAD + "not enough room for the read-back scratch copy; nothing written")
        return 1

    if not k.wait_for_edl():
        return 1
    if not k.check_device_gpt():
        print(k.BAD + "this is not the expected device layout; nothing written")
        return 1

    print("\nWRITING (each partition is read back and compared before the next)")
    scratch = os.path.join(a.backup_dir, ".verify.tmp")
    try:
        rc = write_all(a.backup_dir, manifest, scratch)
    finally:
        if os.path.exists(scratch):
            os.remove(scratch)
    return rc


def write_all(backup_dir, manifest, scratch):
    a_backup_dir = backup_dir
    for name, node, size in k.PARTITIONS:
        img = os.path.join(a_backup_dir, f"{name}.img")
        want = manifest["partitions"][name]["sha256"]

        w = k.edl("w", name, img)
        wrote = "Wrote" in w.stdout and w.returncode == 0
        if not wrote:
            print(k.BAD + f"{name}: write not confirmed (rc={w.returncode})")
            for line in w.stdout.splitlines()[-12:]:
                if line.strip():
                    print("      " + line.strip()[:100])
            print(k.BAD + "STOPPING. The device is NOT being rebooted. Re-run "
                          "this script once the cable is back in 9008.")
            return 1

        got = k.edl_read(name, scratch, size)
        if got is None:
            print(k.BAD + f"{name}: written but could not be read back.")
            print(k.BAD + "STOPPING. NOT rebooting. Re-run this script.")
            return 1
        if got != want:
            print(k.BAD + f"{name}: read-back sha {got[:16]} != backup {want[:16]}")
            print(k.BAD + "STOPPING. NOT rebooting. Re-run this script.")
            return 1
        print(k.OK + f"{name}: written and read back, sha {got[:16]} matches")

    # Best-effort reset, same as FIX.py. With a deep-flash cable attached the
    # device re-enters EDL on reboot; the cable swap below is the real last step.
    k.edl("reset")

    print("\n" + "=" * 70)
    print("  RESTORE COMPLETE. Every partition was read back and matched.")
    print("=" * 70)
    print("""
  One last step, because of the EDL cable:
     1. Unplug the EDL cable.
     2. Plug in a NORMAL USB cable (or none at all).
     3. Hold power ~3 seconds to boot. First boot can take a few minutes.

  Then confirm:
     adb wait-for-device && adb shell getprop ro.boot.slot_suffix
""")
    return 0


if __name__ == "__main__":
    sys.exit(main())
