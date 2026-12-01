#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Read and rewrite the logical-partition (LP) table at the start of super, offline (2026-11-12).

Used to install a system image by hand while the update engine cannot run (QPR2 testing on an empty /data): the
image is written into system_x's extents, then system_a and system_x swap names, exactly what the engine does
(LpTable.swapNames + writeSlot) and what the boot guard undoes. Format: AOSP liblp metadata_format.h.

    python3 -I tools/gsi/lp_swap.py show <lp-head.bin>                  partitions, extents (bytes into super)
    python3 -I tools/gsi/lp_swap.py swap <lp-head.bin> <out.bin> A B     slot 0 (primary + backup) with A and B's
                                                                         names swapped, checksums recomputed
The input is the first 1 MiB of super (dd ... bs=1048576 count=1). The output has the same size; only slot 0's
primary and backup metadata differ, and both are re-parsed and checked before it is written.
"""
import hashlib, struct, sys

GEOMETRY_OFF, GEOMETRY_SIZE = 4096, 4096
GEOM_MAGIC, HEADER_MAGIC = 0x616C4467, 0x414C5030
SECTOR = 512


def geometry(b):
    magic, ssize = struct.unpack_from("<II", b, GEOMETRY_OFF)
    if magic != GEOM_MAGIC:
        sys.exit("!! no LP geometry")
    stored = b[GEOMETRY_OFF + 8:GEOMETRY_OFF + 40]
    g = bytearray(b[GEOMETRY_OFF:GEOMETRY_OFF + ssize]); g[8:40] = b"\0" * 32
    if hashlib.sha256(g).digest() != stored:
        sys.exit("!! LP geometry checksum")
    max_size, slots, block = struct.unpack_from("<III", b, GEOMETRY_OFF + 40)
    return max_size, slots, block


def offsets(max_size, slots, slot=0):
    primary = GEOMETRY_OFF + 2 * GEOMETRY_SIZE + slot * max_size
    backup = GEOMETRY_OFF + 2 * GEOMETRY_SIZE + slots * max_size + slot * max_size
    return primary, backup


def parse(b, off):
    magic, major, minor, hsize = struct.unpack_from("<IHHI", b, off)
    if magic != HEADER_MAGIC:
        sys.exit(f"!! no LP metadata header at {off}")
    hsum = b[off + 12:off + 44]
    tsize = struct.unpack_from("<I", b, off + 44)[0]
    tsum = b[off + 48:off + 80]
    descs = [struct.unpack_from("<III", b, off + 80 + 12 * i) for i in range(4)]   # partitions, extents, groups, devices
    h = bytearray(b[off:off + hsize]); h[12:44] = b"\0" * 32
    if hashlib.sha256(h).digest() != hsum:
        sys.exit(f"!! header checksum at {off}")
    tables = b[off + hsize:off + hsize + tsize]
    if hashlib.sha256(tables).digest() != tsum:
        sys.exit(f"!! tables checksum at {off}")
    parts, exts = [], []
    po, pn, ps = descs[0]
    for i in range(pn):
        e = off + hsize + po + i * ps
        name = b[e:e + 36].split(b"\0")[0].decode()
        attrs, first, num, group = struct.unpack_from("<IIII", b, e + 36)
        parts.append(dict(name=name, entry=e, attrs=attrs, first=first, num=num, group=group))
    eo, en, es = descs[1]
    for i in range(en):
        e = off + hsize + eo + i * es
        sectors, ttype, tdata, tsrc = struct.unpack_from("<QIQI", b, e)
        exts.append(dict(sectors=sectors, type=ttype, data=tdata, src=tsrc))
    return dict(version=f"{major}.{minor}", hsize=hsize, tsize=tsize, parts=parts, exts=exts)


def reseal(b, off, hsize, tsize):
    tables = bytes(b[off + hsize:off + hsize + tsize])
    b[off + 48:off + 80] = hashlib.sha256(tables).digest()
    b[off + 12:off + 44] = b"\0" * 32
    b[off + 12:off + 44] = hashlib.sha256(bytes(b[off:off + hsize])).digest()


def show(path):
    b = open(path, "rb").read()
    max_size, slots, block = geometry(b)
    p, k = offsets(max_size, slots)
    m, mb = parse(b, p), parse(b, k)
    if b[p:p + m["hsize"] + m["tsize"]] != b[k:k + mb["hsize"] + mb["tsize"]]:
        print("  note: primary and backup slot 0 differ")
    print(f"LP {m['version']}: max {max_size}, slots {slots}, block {block}; slot 0 primary @{p}, backup @{k}")
    for part in m["parts"]:
        ex = m["exts"][part["first"]:part["first"] + part["num"]]
        where = ", ".join(f"{e['data'] * SECTOR}+{e['sectors'] * SECTOR}" for e in ex)
        print(f"  {part['name']:<16} attrs {part['attrs']} extents [{where}]")
    return b, max_size, slots, m


def swap(src, dst, a, bname):
    b = bytearray(open(src, "rb").read())
    max_size, slots, _ = geometry(b)
    for off in offsets(max_size, slots):
        m = parse(b, off)
        ea = [p for p in m["parts"] if p["name"] == a]
        eb = [p for p in m["parts"] if p["name"] == bname]
        if len(ea) != 1 or len(eb) != 1:
            sys.exit(f"!! {a} and {bname} must each be there once (at {off})")
        na, nb = bytes(b[ea[0]["entry"]:ea[0]["entry"] + 36]), bytes(b[eb[0]["entry"]:eb[0]["entry"] + 36])
        b[ea[0]["entry"]:ea[0]["entry"] + 36] = nb
        b[eb[0]["entry"]:eb[0]["entry"] + 36] = na
        reseal(b, off, m["hsize"], m["tsize"])
        m2 = parse(b, off)
        names = {p["name"]: (p["first"], p["num"]) for p in m2["parts"]}
        if names[a] != (eb[0]["first"], eb[0]["num"]) or names[bname] != (ea[0]["first"], ea[0]["num"]):
            sys.exit("!! the swap did not take")
    orig = open(src, "rb").read()
    diff = [i for i in range(len(b)) if b[i] != orig[i]]
    p, k = offsets(max_size, slots)
    if not all(p <= i < p + max_size or k <= i < k + max_size for i in diff):
        sys.exit("!! bytes outside slot 0's metadata changed")
    open(dst, "wb").write(b)
    print(f"swapped {a} <-> {bname} in slot 0 primary @{p} and backup @{k}; {len(diff)} bytes differ, all inside them")


if __name__ == "__main__":
    a = sys.argv[1:]
    if len(a) == 2 and a[0] == "show":
        show(a[1])
    elif len(a) == 5 and a[0] == "swap":
        swap(a[1], a[2], a[3], a[4])
    else:
        sys.exit(__doc__)
