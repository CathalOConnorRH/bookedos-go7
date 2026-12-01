#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
Byte-exact EDL backup of every partition a GSI flash would touch.

    python3 scripts/gsi/backup.py --dry-run    # guards only, touches nothing
    python3 scripts/gsi/backup.py              # do it

Reads super, vbmeta_a/b, vbmeta_system_a/b, boot_a/b, dtbo_a/b and misc off the
device over EDL, sha256s each one, re-reads each one and compares the two
sha256s, then writes backups/gsi/manifest.json. A partition whose two reads
disagree is reported and the manifest is NOT written, because a backup you
cannot trust is worse than no backup.

userdata is not covered. See gsikit.USERDATA_EXCLUSION for why.

Nothing here writes to the device. The only EDL verbs used are `r` (read).
"""
import argparse
import json
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gsikit as k
from gsikit import TransportDead

# The 2026-09-02 EDL session wrote its images straight into backups/, under the
# very same <name>.img filenames this kit uses. backups/boot_a.img is the
# byte-exact stock boot image scripts/FIX.py needs to un-brick this device, and
# FIX.py hard-checks its sha256, so a single changed byte makes the un-brick
# script refuse to run.
STOCK_DIR = os.path.join(k.BASE, "backups")
STOCK_BOOT = os.path.join(STOCK_DIR, "boot_a.img")


def real(path):
    return os.path.realpath(os.path.abspath(os.path.expanduser(path)))


def contains(parent, child):
    """True when `child` is `parent` itself or sits underneath it."""
    p = real(parent).rstrip(os.sep)
    c = real(child)
    return c == p or c.startswith(p + os.sep)


def kit_owned_names(dest):
    """The filenames this kit is allowed to create or overwrite inside dest."""
    allowed = {k.MANIFEST_NAME, ".verify.tmp"}
    allowed |= {f"{n}.img" for n, _, _ in k.PARTITIONS}
    manifest, _ = k.read_manifest(dest)
    if manifest:
        allowed |= {f"{n}.img" for n in manifest["partitions"]}
    return allowed


def check_destination(dest):
    """
    Refuse a destination that is not this kit's to overwrite.

    gsikit.edl_read() deletes <name>.img before every read, so pointing this
    script at a directory holding someone else's images destroys them before
    the replacement read has even started.
    """
    ok = True

    if contains(dest, STOCK_BOOT):
        print(k.BAD + f"refusing to use {dest}: the stock {STOCK_BOOT} lies "
                      "inside it. That is the byte-exact boot image "
                      "scripts/FIX.py needs to un-brick this device, and this "
                      "script would delete it before re-reading. Use "
                      f"{k.BACKUP} or another empty directory.")
        return False
    if os.path.exists(STOCK_BOOT):
        print(k.OK + f"destination is clear of the protected {STOCK_BOOT}")

    d = real(dest)
    if os.path.isdir(d):
        entries = os.listdir(d)
        allowed = kit_owned_names(d)
        foreign = sorted(e for e in entries if e not in allowed)
        if foreign:
            shown = ", ".join(foreign[:4]) + ("..." if len(foreign) > 4 else "")
            print(k.BAD + f"refusing to use {dest}: it already holds "
                          f"{len(foreign)} file(s) this kit did not write "
                          f"({shown}). Point --backup-dir at an empty "
                          "directory or at an earlier backup from this kit.")
            ok = False
        elif entries:
            print(k.OK + f"{dest} holds only files this kit wrote")
        else:
            print(k.OK + f"{dest} is empty")
    elif os.path.exists(d):
        print(k.BAD + f"refusing to use {dest}: it exists and is not a directory")
        ok = False
    else:
        print(k.OK + f"{dest} does not exist yet and will be created")

    return ok


def preflight(dest):
    print("PREFLIGHT")
    ok = True
    ok &= check_destination(dest)
    ok &= k.check_tools()
    ok &= k.check_partition_table()

    # A backup needs room for the images plus one re-read scratch copy of the
    # biggest partition (super), because verification reads it a second time.
    biggest = max(size for _, _, size in k.PARTITIONS)
    need = k.TOTAL_BYTES + biggest
    ok &= k.check_free_space(dest if os.path.isdir(dest) else os.path.dirname(dest), need)

    parent = os.path.dirname(real(dest)) or "/"
    if os.access(parent, os.W_OK):
        print(k.OK + f"backup directory is writable: {dest}")
    else:
        print(k.BAD + f"cannot write into {parent}")
        ok = False

    existing = [n for n, _, _ in k.PARTITIONS
                if os.path.exists(os.path.join(dest, f"{n}.img"))]
    if existing:
        print(k.WARN + f"{len(existing)} image(s) already in {dest} "
                       f"({', '.join(existing[:4])}{'...' if len(existing) > 4 else ''}); "
                       "they will be overwritten by a real run")
    else:
        print(k.OK + f"no earlier backup images in {dest} to overwrite")

    if not os.path.exists(STOCK_BOOT):
        print(k.WARN + f"{STOCK_BOOT} not found; unrelated to this run")
    elif contains(dest, STOCK_BOOT):
        print(k.BAD + f"{STOCK_BOOT} is INSIDE the destination {dest} and a real "
                      "run would delete it. Refused above.")
    else:
        print(k.OK + "pre-existing backups/ from the 2026-09-02 EDL session is "
                     f"outside {dest} and is not touched by this script")

    print(k.OK + "PREFLIGHT PASSED" if ok else k.BAD + "PREFLIGHT FAILED")
    return bool(ok)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true",
                    help="run every guard and stop before touching the device")
    ap.add_argument("--backup-dir", default=k.BACKUP,
                    help=f"where to write the images (default {k.BACKUP})")
    a = ap.parse_args()

    print("=" * 70)
    print("  BOOX GO 7  ->  EDL backup of the GSI-affected partitions")
    print("=" * 70)
    print(f"  destination: {a.backup_dir}")
    print(f"  partitions : {', '.join(n for n, _, _ in k.PARTITIONS)}")
    print(f"  total      : {k.human(k.TOTAL_BYTES)}")
    print()

    if not preflight(a.backup_dir):
        return 1

    if a.dry_run:
        print("\ndry run: every guard above ran. Stopping before the device is "
              "touched. No EDL session was opened and nothing was read.")
        return 0

    os.makedirs(a.backup_dir, exist_ok=True)

    if not k.wait_for_edl():
        return 1

    print("\nREADING (each partition is read twice and the two sha256s compared)")
    results = {}
    failures = []
    scratch = os.path.join(a.backup_dir, ".verify.tmp")
    try:
        return read_all(a.backup_dir, scratch, failures, results)
    except TransportDead as e:
        print("\n" + k.BAD + f"USB transport died while reading {e}. STOPPING instead of failing every partition.")
        print(k.BAD + "Plug the reader straight into the Mac (no hub), redo the cable sequence, and re-run.")
        print(k.BAD + "manifest NOT written.")
        return 1


def read_all(backup_dir, scratch, failures, results):
    for name, node, size in k.PARTITIONS:
        t0 = time.time()
        dest = os.path.join(backup_dir, f"{name}.img")
        first = k.edl_read(name, dest, size)
        if first is None:
            failures.append(name)
            continue
        second = k.edl_read(name, scratch, size)
        if second is None:
            failures.append(name)
            continue
        if first != second:
            print(k.BAD + f"{name}: two reads disagree ({first[:16]} vs "
                          f"{second[:16]}). Not trusting this image.")
            failures.append(name)
            continue
        results[name] = {"size": size, "sha256": first, "block_device": node}
        print(k.OK + f"{name}: {k.human(size)}, sha {first[:16]}, "
                     f"{int(time.time() - t0)}s, two reads agree")

    if os.path.exists(scratch):
        os.remove(scratch)

    if failures:
        print("\n" + k.BAD + f"{len(failures)} partition(s) failed: "
                             f"{', '.join(failures)}")
        print(k.BAD + "manifest NOT written. Re-run; a partial backup must not "
                      "look like a complete one.")
        return 1

    manifest = {
        "device": "Boox Go 7 Gen II (SM6350 lito)",
        "created_utc": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "source": "EDL 05c6:9008 read via downloads/edl/.venv/bin/edl",
        "loader_sha256": k.LOADER_SHA,
        "userdata": k.USERDATA_EXCLUSION,
        "partitions": results,
    }
    path = os.path.join(backup_dir, k.MANIFEST_NAME)
    with open(path, "w") as f:
        json.dump(manifest, f, indent=2, sort_keys=True)
        f.write("\n")
    print("\n" + k.OK + f"manifest written: {path}")

    print("\nRE-VERIFYING the finished set the same way restore.py will")
    spec = [(n, s) for n, _, s in k.PARTITIONS]
    if not k.verify_backup_set(backup_dir, spec):
        print(k.BAD + "the finished set does not verify. Do not rely on it.")
        return 1

    print("\n" + "=" * 70)
    print("  BACKUP COMPLETE and verified. Nothing was written to the device.")
    print("=" * 70)
    print("""
  Next, before any GSI work:
     downloads/tools/boox-tools lpdump backups/gsi/super.img
  That prints the real super geometry (metadata slot count, group size,
  extents) straight off the device's own copy, which is the one number this
  kit could not read while the device was booted.
""")
    return 0


if __name__ == "__main__":
    sys.exit(main())
