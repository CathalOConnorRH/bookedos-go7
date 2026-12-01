#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""axml-drop.py <in.xml> <out.xml> key1 [key2 ...]
Remove self-closing elements whose android:key attribute equals one of the keys from a
compiled (binary) Android XML file, keeping every other byte as compiled by the app's own
build. Used to trim Settings' About page for a resource overlay."""
import struct, sys

def read_strings(buf, off):
    typ, hsize, size = struct.unpack_from("<HHI", buf, off)
    assert typ == 0x0001
    count, style_count, flags, strings_start, styles_start = struct.unpack_from("<IIIII", buf, off + 8)
    utf8 = flags & (1 << 8)
    offs = struct.unpack_from("<%dI" % count, buf, off + 28)
    out = []
    for o in offs:
        p = off + strings_start + o
        if utf8:
            n = buf[p]; p += 1
            if n & 0x80: p += 1
            n = buf[p]; p += 1
            if n & 0x80: n = ((n & 0x7f) << 8) | buf[p]; p += 1
            out.append(buf[p:p + n].decode("utf-8", "replace"))
        else:
            n = struct.unpack_from("<H", buf, p)[0]; p += 2
            if n & 0x8000: n = ((n & 0x7fff) << 16) | struct.unpack_from("<H", buf, p)[0]; p += 2
            out.append(buf[p:p + 2 * n].decode("utf-16-le", "replace"))
    return out, size

def main():
    src, dst, keys = sys.argv[1], sys.argv[2], set(sys.argv[3:])
    buf = bytearray(open(src, "rb").read())
    assert struct.unpack_from("<H", buf, 0)[0] == 0x0003
    strings, spsize = read_strings(buf, 8)
    key_idx = strings.index("key") if "key" in strings else -1
    pos = 8 + spsize
    chunks = []  # (start, end, type, name_idx, key_value)
    while pos < len(buf):
        typ, hsize, size = struct.unpack_from("<HHI", buf, pos)
        keyval = None; name_idx = -1
        if typ == 0x0102:
            ns, name_idx, attr_start, attr_size, attr_count = struct.unpack_from("<IIHHH", buf, pos + 16)
            for i in range(attr_count):
                a = pos + 16 + attr_start + i * attr_size
                ans, aname, raw = struct.unpack_from("<III", buf, a)
                if aname == key_idx and raw != 0xffffffff:
                    keyval = strings[raw]
        elif typ == 0x0103:
            name_idx = struct.unpack_from("<I", buf, pos + 20)[0]
        chunks.append((pos, pos + size, typ, name_idx, keyval)); pos += size
    drop = set()
    for i, (s, e, typ, name_idx, keyval) in enumerate(chunks):
        if typ == 0x0102 and keyval in keys:
            nxt = chunks[i + 1]
            assert nxt[2] == 0x0103 and nxt[3] == name_idx, "element with children, not handled"
            drop.add(i); drop.add(i + 1); print("dropped", keyval)
    out = bytearray(buf[:8 + spsize])
    for i, (s, e, *_ ) in enumerate(chunks):
        if i not in drop: out += buf[s:e]
    struct.pack_into("<I", out, 4, len(out))
    open(dst, "wb").write(out); print("wrote", dst, len(buf), "->", len(out), "bytes")

main()
