#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Length-preserving byte patch of a dex file stored inside a jar, with every checksum repaired.

    python3 scripts/gsi/dex-patch.py JAR ENTRY OFFSET EXPECTED_HEX NEW_HEX [--out NEWJAR]

ENTRY is the zip member (classes.dex), OFFSET the byte offset inside that dex (as dexdump prints it),
EXPECTED_HEX the bytes that must be there now (refused otherwise), NEW_HEX the same number of bytes.
The entry must be STORED (Google's framework jars store their dex files), so the jar keeps its size and
layout: only the member's bytes, the dex header's adler32 + sha1, and the member's CRC32 in both the
local file header and the central directory change. Without --out the jar is rewritten in place.

Dex header layout used: magic[8] checksum[4] signature[20] ... file_size at 0x20. adler32 covers bytes 12..end, sha1
bytes 32..end, of the dex section that holds the patch: the whole file for dex 035-039, one section of a dex 041
container (QPR2). Every section's checksums are verified before and after. Zip: local header at the central-directory offset, CRC at local+14 and cd+16.
"""
import hashlib, struct, sys, zlib

def sections(dex: bytes):
    """(start, size) of each dex in the file: one for dex 035-039; a dex 041 container holds several, each with its
    own header, back to back, each header's file_size being that section's size (read 2026-11-12 from QPR2's
    services.jar: the stored checksums are adler32 of section+12..section+file_size, sha1 of section+32..end)."""
    out, start = [], 0
    while start < len(dex):
        if dex[start:start + 4] != b"dex\n":
            sys.exit(f"!! no dex header at 0x{start:x}")
        size = struct.unpack_from("<I", dex, start + 0x20)[0]
        if size <= 0x70 or start + size > len(dex):
            sys.exit(f"!! bad dex section size 0x{size:x} at 0x{start:x}")
        out.append((start, size))
        start += size
    return out


def checksums_ok(dex: bytes) -> bool:
    for start, size in sections(dex):
        sec = dex[start:start + size]
        if struct.unpack_from("<I", sec, 8)[0] != zlib.adler32(sec[12:]) & 0xffffffff or sec[12:32] != hashlib.sha1(sec[32:]).digest():
            return False
    return True


def patch_dex(dex: bytearray, off: int, expected: bytes, new: bytes) -> None:
    assert len(expected) == len(new), "patch must keep the method's byte length"
    got = bytes(dex[off:off + len(expected)])
    if got != expected:
        sys.exit(f"!! dex bytes at 0x{off:x} are {got.hex()} not {expected.hex()}: refusing")
    if not checksums_ok(dex):
        sys.exit("!! the dex checksums do not verify before patching: unread layout, refusing")
    start, size = next(((a, n) for a, n in sections(dex) if a <= off < a + n), (None, None))
    if start is None or off + len(new) > start + size:
        sys.exit(f"!! 0x{off:x} is not inside one dex section")
    dex[off:off + len(new)] = new
    # the checksums of the section that holds the patch (the whole file for dex 035-039)
    dex[start + 12:start + 32] = hashlib.sha1(dex[start + 32:start + size]).digest()
    dex[start + 8:start + 12] = struct.pack("<I", zlib.adler32(bytes(dex[start + 12:start + size])) & 0xffffffff)
    if not checksums_ok(dex):
        sys.exit("!! the dex checksums do not verify after patching")


def find_entry(buf: bytes, name: str):
    eocd = buf.rfind(b"PK\x05\x06")
    if eocd < 0: sys.exit("!! no end-of-central-directory")
    n_entries, cd_size, cd_off = struct.unpack_from("<HII", buf, eocd + 10)
    p = cd_off
    for _ in range(n_entries):
        if buf[p:p + 4] != b"PK\x01\x02": sys.exit("!! bad central directory")
        method, crc, csize, usize, nlen, elen, clen = struct.unpack_from("<H", buf, p + 10) + struct.unpack_from("<IIIHHH", buf, p + 16)
        ename = buf[p + 46:p + 46 + nlen].decode()
        lho = struct.unpack_from("<I", buf, p + 42)[0]
        if ename == name:
            if method != 0: sys.exit(f"!! {name} is not STORED (method {method}); in-place patch impossible")
            if csize != usize: sys.exit("!! stored entry with mismatched sizes")
            lnlen, lelen = struct.unpack_from("<HH", buf, lho + 26)
            data = lho + 30 + lnlen + lelen
            return dict(cd=p, lho=lho, data=data, size=usize, crc=crc)
        p += 46 + nlen + elen + clen
    sys.exit(f"!! {name} not in jar")

def main():
    a = sys.argv[1:]
    out = None
    if "--out" in a:
        i = a.index("--out"); out = a[i + 1]; del a[i:i + 2]
    jar, entry, off_s, exp_h, new_h = a
    off = int(off_s, 0); expected = bytes.fromhex(exp_h); new = bytes.fromhex(new_h)
    buf = bytearray(open(jar, "rb").read())
    e = find_entry(buf, entry)
    dex = bytearray(buf[e["data"]:e["data"] + e["size"]])
    if zlib.crc32(dex) & 0xffffffff != e["crc"]: sys.exit("!! stored CRC does not match the entry: jar already inconsistent")
    old_adler = dex[8:12].hex()
    patch_dex(dex, off, expected, new)
    crc = zlib.crc32(dex) & 0xffffffff
    buf[e["data"]:e["data"] + e["size"]] = dex
    struct.pack_into("<I", buf, e["lho"] + 14, crc)
    struct.pack_into("<I", buf, e["cd"] + 16, crc)
    open(out or jar, "wb").write(buf)
    print(f"patched {entry}@0x{off:x} {expected.hex()} -> {new.hex()}; dex adler {old_adler} -> {dex[8:12].hex()}, entry crc {e['crc']:08x} -> {crc:08x}; wrote {out or jar}")

if __name__ == "__main__":
    main()
