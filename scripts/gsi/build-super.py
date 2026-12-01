#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
Build the two images a GSI flash writes, and nothing else.

  1. super-gsi.img : lpmake output holding the GSI as system_a, product_a,
                     system_ext_a and odm_a from downloads/fw-extract/, and
                     vendor_a from downloads/gsi/vendor-fixed.img. Geometry is the
                     device's own, measured with lpdump on 2026-09-05 (metadata
                     65536 x 3 slots, virtual A/B, group qti_dynamic_partitions
                     capped at 6,438,256,640 bytes, super 6,442,450,944 bytes).
  2. vbmeta-disabled.img : avbtool make_vbmeta_image --flags 2 (verification
                     disabled), padded to the 65,536-byte vbmeta_a partition so
                     the flash step can read it back and compare byte for byte.

vendor_a is vendor-fixed.img, NOT the stock vendor.img. The two differ only in
/etc/fstab.default and /etc/fstab.emmc. The stock fstab.emmc, which this device
selects (androidboot.fstab_suffix=emmc), mounts /data with `dirsync`. Android 16 and
later pass that to f2fs as a filesystem option, kernel 4.19 rejects it, /data never
mounts, keystore2 panics, and the boot ends in recovery as init_user0_failed. api35f
and api35g were built without the vendor argument and failed exactly that way
(2026-09-13/14), so the fixed vendor is now the default and the build refuses any
vendor whose /data line carries dirsync.

Both land in downloads/gsi/flash/ with a manifest.json of sizes and sha256s
that scripts/gsi/flash.py refuses to run without. Nothing here touches the
device.

    python3 scripts/gsi/build-super.py <path/to/gsi-system.img> [vendor.img]
    python3 scripts/gsi/build-super.py --m3 <system_a-2700.img> <system_x-2700.img>   (M3 layout, super only)
"""
import hashlib, json, os, re, subprocess, sys, time

BASE = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))   # the repository root
TOOLS = f"{BASE}/downloads/tools/boox-tools"      # docker wrapper: lpmake, lpdump, ...
AVBTOOL = f"{BASE}/downloads/tools/avbtool"
FW = f"{BASE}/downloads/fw-extract"
OUT = f"{BASE}/downloads/gsi/flash"
FIXED_VENDOR = f"{BASE}/downloads/gsi/vendor-fixed.img"

SUPER_SIZE = 6442450944
GROUP_CAP = 6438256640
VBMETA_PART = 65536
STOCK = [("system_ext_a", f"{FW}/system_ext.img"),
         ("product_a",    f"{FW}/product.img"),
         ("vendor_a",     FIXED_VENDOR),
         ("odm_a",        f"{FW}/odm.img")]
OK, BAD, INFO = "  [ok]  ", "  [!!]  ", "  ..    "
DATA_LINE = re.compile(rb"/dev/block/[A-Za-z0-9/_.-]*userdata[ \t]+/data[ \t][^\n\x00]{0,400}")


def sha(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def fstab_data_lines(img):
    """Every /data fstab line in a partition image, found by scanning the raw bytes, so both
    fstab.default and fstab.emmc are checked without mounting anything."""
    found, carry = set(), b""
    with open(img, "rb") as f:
        while True:
            chunk = f.read(64 << 20)
            buf = carry + chunk
            last = not chunk
            for m in DATA_LINE.finditer(buf):
                # a match close to the end of the buffer may be cut short; the next pass sees it whole
                if last or m.end() < len(buf) - 1024:
                    found.add(m.group(0))
            if last:
                break
            carry = buf[-2048:]
    return sorted(found)


def rel(p):
    """The container mounts the repo at /work; give it repo-relative paths."""
    p = os.path.realpath(p)
    base = os.path.realpath(BASE)   # the repo may be reached through a link (the project lives on another drive)
    if p.startswith(base + "/"):
        p = BASE + p[len(base):]
    if not p.startswith(BASE + "/"):
        sys.exit(f"{p} must live inside {BASE} for the container to see it")
    return p[len(BASE) + 1:]


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    gsi = os.path.abspath(sys.argv[1])
    if len(sys.argv) > 2:   # optional vendor override
        vend = os.path.abspath(sys.argv[2])
        STOCK[:] = [(n, vend if n == "vendor_a" else p) for n, p in STOCK]
    vendor = dict(STOCK)["vendor_a"]
    print(f"      vendor_a taken from {vendor}")
    os.makedirs(OUT, exist_ok=True)
    t0 = time.time()

    print("CHECKS")
    for p in [gsi] + [s for _, s in STOCK]:
        if not os.path.exists(p):
            print(BAD + f"missing {p}"); return 1
    with open(gsi, "rb") as f:
        f.seek(1080); ext4 = f.read(2) == b"\x53\xef"
    if not ext4:
        print(BAD + "GSI system image is not ext4 (this kernel has no erofs)"); return 1
    print(OK + "GSI system image is ext4")
    lines = fstab_data_lines(vendor)
    if not lines:
        print(BAD + f"no /data fstab line found in {vendor}"); return 1
    for l in lines:
        print(INFO + "vendor /data: " + re.sub(rb"[ \t]+", b" ", l).decode(errors="replace")[:150])
    if any(b"dirsync" in l for l in lines):
        print(BAD + "this vendor mounts /data with dirsync, which kernel 4.19's f2fs rejects, so /data never "
                    "mounts and the boot ends in recovery (init_user0_failed). Use " + FIXED_VENDOR)
        return 1
    print(OK + "vendor fstab mounts /data without dirsync")
    sizes = {"system_a": os.path.getsize(gsi)}
    for name, p in STOCK:
        sizes[name] = os.path.getsize(p)
    total = sum(sizes.values())
    for name, n in sizes.items():
        print(INFO + f"{name:14s} {n:>14,} bytes")
    print((OK if total <= GROUP_CAP else BAD) +
          f"total {total:,} of group cap {GROUP_CAP:,} (headroom {(GROUP_CAP - total) / 1048576:,.1f} MB)")
    if total > GROUP_CAP:
        return 1

    print("\nLPMAKE")
    super_img = f"{OUT}/super-gsi.img"
    # Do NOT unlink an existing super: the Docker VM keeps deleted bind-mounted files open
    # (6.4 GB leaked per rebuild until the VM restarts). Truncating reuses the inode instead.
    if os.path.exists(super_img):
        open(super_img, "r+b").truncate(0)
    cmd = [TOOLS, "lpmake", "--metadata-size", "65536", "--metadata-slots", "3",
           "--super-name", "super", "--virtual-ab",
           "--device", f"super:{SUPER_SIZE}",
           "--group", f"qti_dynamic_partitions:{GROUP_CAP}",
           "--partition", f"system_a:readonly:{sizes['system_a']}:qti_dynamic_partitions",
           "--image", f"system_a={rel(gsi)}"]
    for name, p in STOCK:
        cmd += ["--partition", f"{name}:readonly:{sizes[name]}:qti_dynamic_partitions",
                "--image", f"{name}={rel(p)}"]
    cmd += ["--output", rel(super_img)]
    r = subprocess.run(cmd, capture_output=True, text=True)
    if r.returncode != 0 or not os.path.exists(super_img):
        print(BAD + "lpmake failed"); print((r.stdout + r.stderr)[-1500:]); return 1
    got = os.path.getsize(super_img)
    print(OK + f"super-gsi.img {got:,} bytes (lpmake writes a sparse-free raw image sized to the last extent)")
    if got > SUPER_SIZE:
        print(BAD + f"larger than the super partition ({SUPER_SIZE:,})"); return 1

    print("\nLPDUMP of the result")
    d = subprocess.run([TOOLS, "lpdump", rel(super_img)], capture_output=True, text=True)
    keep = [l for l in d.stdout.splitlines()
            if any(k in l for k in ("Metadata slot count", "Header flags", "Name:", "Maximum size", "Size:", "Group:"))]
    for l in keep[:40]:
        print("      " + l.strip())
    names = [l.split("Name:")[1].strip() for l in keep if "Name:" in l]
    for want in ["system_a", "system_ext_a", "product_a", "vendor_a", "odm_a"]:
        if want not in names:
            print(BAD + f"{want} missing from the built super"); return 1
    print(OK + "all five logical partitions present")

    print("\nVBMETA (verification disabled, padded to the 65,536-byte partition)")
    vb = f"{OUT}/vbmeta-disabled.img"
    r = subprocess.run(["python3", AVBTOOL, "make_vbmeta_image", "--flags", "2",
                        "--padding_size", str(VBMETA_PART), "--output", vb], capture_output=True, text=True)
    if r.returncode != 0:
        print(BAD + "avbtool failed: " + (r.stdout + r.stderr)[-400:]); return 1
    with open(vb, "r+b") as f:
        f.seek(0, 2)
        if f.tell() < VBMETA_PART:
            f.write(b"\0" * (VBMETA_PART - f.tell()))
    info = subprocess.run(["python3", AVBTOOL, "info_image", "--image", vb], capture_output=True, text=True).stdout
    flags = [l.strip() for l in info.splitlines() if l.strip().startswith("Flags")]
    print(OK + f"vbmeta-disabled.img {os.path.getsize(vb):,} bytes, {flags[0] if flags else 'flags ?'}")
    if os.path.getsize(vb) != VBMETA_PART:
        print(BAD + "vbmeta image is not exactly the partition size"); return 1

    meta = f"{OUT}/metadata-fresh.img"
    if not os.path.exists(meta):
        print(BAD + "metadata-fresh.img missing (the flash writes a formatted metadata partition; build it first)"); return 1
    manifest = {
        "built": time.strftime("%Y-%m-%d %H:%M"),
        "gsi_source": gsi, "gsi_sha256": sha(gsi),
        "vendor_source": vendor, "vendor_sha256": sha(vendor),
        "images": {
            "super":    {"file": super_img, "size": os.path.getsize(super_img), "sha256": sha(super_img)},
            "vbmeta_a": {"file": vb,        "size": os.path.getsize(vb),        "sha256": sha(vb)},
            "metadata": {"file": meta,      "size": os.path.getsize(meta),      "sha256": sha(meta)},
        },
        "logical": sizes,
    }
    with open(f"{OUT}/manifest.json", "w") as f:
        json.dump(manifest, f, indent=2)
    print(OK + f"manifest written: {OUT}/manifest.json")
    print(f"DONE in {int(time.time() - t0)}s")
    return 0


M3_OUT = f"{BASE}/downloads/gsi/flash-m3"
M3_SYSTEM = 2700 * 1048576          # each system slot (docs/specs/UPDATES.md, storage layout)
M3_PLACEHOLDER = 4 * 1048576        # product_a, system_ext_a: never mounted (skip_mount.cfg), kept as empty ext4
ODM = f"{FW}/odm.img"               # = the unit's odm_a (sha d8cd70ab, read 2026-11-11)
VENDOR_UNIT_SHA = "e450b188ca0d8c723e0acd93111e1c22b008fd836a4e90121dae3b954bacf640"   # the unit's vendor_a, 2026-11-11
ODM_UNIT_SHA = "d8cd70abd4f9a35510245e401a0198929271d2181bcb4ba4895cf2cf24f2c26d"


def placeholder(path):
    """an empty 4 MiB ext4 (no journal), labelled like the partition, so a mount would still succeed"""
    if os.path.exists(path):
        open(path, "r+b").truncate(0)
    r = subprocess.run(["/usr/local/opt/e2fsprogs/sbin/mke2fs", "-q", "-F", "-t", "ext4", "-b", "4096", "-m", "0",
                        "-O", "^has_journal,^metadata_csum,^64bit,^orphan_file", "-L", os.path.basename(path).split(".")[0],
                        "-U", "b00c0ed0-0000-4000-8000-000000000001", "-E", "hash_seed=b00c0ed0-0000-4000-8000-000000000002",
                        "-T", "default", path, "4M"], capture_output=True, text=True,
                       env=dict(os.environ, E2FSPROGS_FAKE_TIME="1230768000"))   # fixed times: the same bytes every build
    if r.returncode:
        sys.exit(BAD + "mke2fs placeholder: " + r.stderr)
    os.utime(path, (0, 0))


def lp_extents(super_img):
    """{name: [(first_sector_in_super, sectors)]} from lpdump"""
    d = subprocess.run([TOOLS, "lpdump", rel(super_img)], capture_output=True, text=True).stdout
    out, cur, inside = {}, None, False
    for l in d.splitlines():
        if l.startswith("Partition table"):
            inside = True; continue
        if inside and re.match(r"^[A-Z]", l):      # the next section (block devices, groups) ends the table
            inside = False
        if not inside:
            continue
        m = re.match(r"\s*Name:\s*(\S+)", l)
        if m:
            cur = m.group(1); out[cur] = []; continue
        m = re.match(r"\s*(\d+) \.\. (\d+) linear super (\d+)", l)
        if m and cur:
            out[cur].append((int(m.group(3)), int(m.group(2)) - int(m.group(1)) + 1))
    return out, d


def main_m3(system_a, system_x, out=None):
    """The M3 layout (UPDATES.md): system_a + spare system_x of 2700 MiB, vendor_a and odm_a as the unit's exact bytes,
    4 MiB placeholders for product_a and system_ext_a. Only super is built: the no-wipe migration writes super alone
    (vbmeta, metadata, misc and userdata stay as they are). [out]: another folder than downloads/gsi/flash-m3 (a
    release's flash set, docs/RELEASE-1.0.0.md)."""
    global M3_OUT
    if out:
        M3_OUT = out
    os.makedirs(M3_OUT, exist_ok=True)
    t0 = time.time()
    print("CHECKS (M3 layout)")
    for p in (system_a, system_x, FIXED_VENDOR, ODM):
        if not os.path.exists(p):
            print(BAD + f"missing {p}"); return 1
    for p in (system_a, system_x):
        with open(p, "rb") as f:
            f.seek(1080)
            if f.read(2) != b"\x53\xef":
                print(BAD + f"{p} is not ext4"); return 1
        if os.path.getsize(p) != M3_SYSTEM:
            print(BAD + f"{p} is {os.path.getsize(p):,} bytes, a slot is {M3_SYSTEM:,}"); return 1
    print(OK + "both system images are ext4 and exactly 2700 MiB")
    if sha(FIXED_VENDOR) != VENDOR_UNIT_SHA or sha(ODM) != ODM_UNIT_SHA:
        print(BAD + "vendor or odm image is not the unit's current bytes"); return 1
    print(OK + "vendor_a and odm_a are the unit's current bytes")
    if any(b"dirsync" in l for l in fstab_data_lines(FIXED_VENDOR)):
        print(BAD + "vendor mounts /data with dirsync"); return 1
    ph = {n: f"{M3_OUT}/{n}.img" for n in ("product_a", "system_ext_a")}
    for p in ph.values():
        placeholder(p)
    parts = [("system_a", system_a), ("system_x", system_x), ("vendor_a", FIXED_VENDOR), ("odm_a", ODM),
             ("product_a", ph["product_a"]), ("system_ext_a", ph["system_ext_a"])]
    sizes = {n: os.path.getsize(p) for n, p in parts}
    total = sum(sizes.values())
    for n, b in sizes.items():
        print(INFO + f"{n:14s} {b:>14,} bytes")
    print((OK if total <= GROUP_CAP else BAD) + f"total {total:,} ({total / 1048576:,.1f} MiB) of group cap {GROUP_CAP:,} "
          f"(headroom {(GROUP_CAP - total) / 1048576:,.1f} MiB)")
    if total > GROUP_CAP:
        return 1
    super_img = f"{M3_OUT}/super-m3.img"
    if os.path.exists(super_img):
        open(super_img, "r+b").truncate(0)
    cmd = [TOOLS, "lpmake", "--metadata-size", "65536", "--metadata-slots", "3", "--super-name", "super", "--virtual-ab",
           "--device", f"super:{SUPER_SIZE}", "--group", f"qti_dynamic_partitions:{GROUP_CAP}"]
    for n, p in parts:
        cmd += ["--partition", f"{n}:readonly:{sizes[n]}:qti_dynamic_partitions", "--image", f"{n}={rel(p)}"]
    cmd += ["--output", rel(super_img)]
    r = subprocess.run(cmd, capture_output=True, text=True)
    if r.returncode or not os.path.exists(super_img):
        print(BAD + "lpmake failed: " + (r.stdout + r.stderr)[-1500:]); return 1
    print(OK + f"super-m3.img {os.path.getsize(super_img):,} bytes")
    if os.path.getsize(super_img) > SUPER_SIZE:
        print(BAD + "larger than super"); return 1
    ext, dump = lp_extents(super_img)
    for l in dump.splitlines():
        if any(k in l for k in ("Metadata slot count", "Metadata max size", "Header flags", "Maximum size")):
            print("      " + l.strip())
    print("CHECK every logical partition, cut back out of the finished super")
    ok = set(ext) == {n for n, _ in parts}
    if not ok:
        print(BAD + f"partitions in the built super {sorted(ext)} are not {sorted(n for n, _ in parts)}")
    with open(super_img, "rb") as f:
        for n, p in parts:
            h, got = hashlib.sha256(), 0
            for start, count in ext.get(n, []):
                f.seek(start * 512); left = count * 512
                while left:
                    b = f.read(min(left, 1 << 20)); h.update(b); left -= len(b); got += len(b)
            good = got == sizes[n] and h.hexdigest() == sha(p)
            ok &= good
            print((OK if good else BAD) + f"{n:14s} {len(ext.get(n, []))} extent(s), {got:,} bytes, sha256 {h.hexdigest()[:16]} "
                  f"{'= source' if good else '!= source'}")
    if not ok:
        return 1
    manifest = {"built": time.strftime("%Y-%m-%d %H:%M"), "layout": "m3", "writes": ["super"],
                "images": {"super": {"file": super_img, "size": os.path.getsize(super_img), "sha256": sha(super_img)}},
                "logical": {n: {"source": p, "size": sizes[n], "sha256": sha(p), "extents": ext[n]} for n, p in parts}}
    with open(f"{M3_OUT}/manifest.json", "w") as f:
        json.dump(manifest, f, indent=2)
    print(OK + f"manifest written: {M3_OUT}/manifest.json  ({int(time.time() - t0)} s)")
    return 0


if __name__ == "__main__":
    if len(sys.argv) in (4, 5) and sys.argv[1] == "--m3":
        sys.exit(main_m3(os.path.abspath(sys.argv[2]), os.path.abspath(sys.argv[3]),
                         os.path.abspath(sys.argv[4]) if len(sys.argv) == 5 else None))
    sys.exit(main())
