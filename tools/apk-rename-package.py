#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Give a built resource overlay (or any resource-only APK) a new package name and change nothing else.

    python3 -I tools/apk-rename-package.py IN.apk OLD.PACKAGE NEW.PACKAGE OUT.apk

Used for the 2026-11-19 package rename on overlays the image takes as frozen, checked copies (the rebake inputs and
a few pinned build outputs whose source has moved on since): rebuilding those from today's source would change more
than their name. Every resource stays byte for byte; only these change:
  - AndroidManifest.xml: the string pool entry that equals OLD (refused unless exactly one does, and no other
    string contains OLD);
  - resources.arsc: the package chunk's fixed 128-character name field, when it holds OLD;
  - the signature: the old JAR signature files are dropped, then the APK is aligned and signed with the debug key,
    exactly as tools/a17-overlay-build.sh signs (system partition packages are parsed with skipVerify).
An APK with code (classes*.dex) is refused: its classes would still carry the old name.
"""
import os, struct, subprocess, sys, tempfile, zipfile

SDK = os.path.expanduser("~/Library/Android/sdk")


def tool(name):
    d = f"{SDK}/build-tools"
    for v in sorted(os.listdir(d), reverse=True):
        if os.path.exists(f"{d}/{v}/{name}"):
            return f"{d}/{v}/{name}"
    sys.exit(f"!! no {name} under {d}")


def read_pool(b, off):
    typ, hsize, size, count, styles, flags, sstart, ystart = struct.unpack_from("<HHIIIIII", b, off)
    if typ != 0x0001:
        sys.exit("!! AndroidManifest.xml: no string pool where one belongs")
    utf8 = bool(flags & 0x100)
    offs = struct.unpack_from(f"<{count}I", b, off + hsize)
    base = off + sstart
    out = []
    for o in offs:
        p = base + o
        if utf8:
            n = b[p]; p += 1
            if n & 0x80: p += 1                       # the UTF-16 length's second byte
            n = b[p]; p += 1
            if n & 0x80: n = ((n & 0x7F) << 8) | b[p]; p += 1
            out.append(b[p:p + n].decode("utf-8"))
        else:
            n = struct.unpack_from("<H", b, p)[0]; p += 2
            if n & 0x8000: n = ((n & 0x7FFF) << 16) | struct.unpack_from("<H", b, p)[0]; p += 2
            out.append(b[p:p + 2 * n].decode("utf-16-le"))
    style_bytes = b[off + ystart: off + size] if styles else b""
    style_offs = struct.unpack_from(f"<{styles}I", b, off + hsize + 4 * count) if styles else ()
    return dict(size=size, flags=flags, utf8=utf8, strings=out, styles=styles, style_offs=style_offs,
                style_bytes=style_bytes, hsize=hsize)


def enc(s, utf8):
    if utf8:
        u = s.encode("utf-8"); n16 = len(s.encode("utf-16-le")) // 2
        def ln(n): return bytes([n]) if n < 0x80 else bytes([0x80 | (n >> 8), n & 0xFF])
        return ln(n16) + ln(len(u)) + u + b"\0"
    u = s.encode("utf-16-le"); n = len(u) // 2
    head = struct.pack("<H", n) if n < 0x8000 else struct.pack("<HH", 0x8000 | (n >> 16), n & 0xFFFF)
    return head + u + b"\0\0"


def write_pool(p):
    data, offs = b"", []
    for s in p["strings"]:
        offs.append(len(data)); data += enc(s, p["utf8"])
    while len(data) % 4: data += b"\0"
    count, styles = len(p["strings"]), p["styles"]
    sstart = p["hsize"] + 4 * count + 4 * styles
    ystart = sstart + len(data) if styles else 0
    body = struct.pack(f"<{count}I", *offs) + struct.pack(f"<{styles}I", *p["style_offs"]) + data + p["style_bytes"]
    size = p["hsize"] + len(body)
    head = struct.pack("<HHIIIIII", 0x0001, p["hsize"], size, count, styles, p["flags"], sstart, ystart)
    return head + b"\0" * (p["hsize"] - 28) + body


def rename_manifest(b, old, new):
    typ, hsize, size = struct.unpack_from("<HHI", b, 0)
    if typ != 0x0003 or size != len(b):
        sys.exit("!! AndroidManifest.xml is not a compiled XML file")
    p = read_pool(b, hsize)
    hits = [i for i, s in enumerate(p["strings"]) if s == old]
    near = [s for s in p["strings"] if old in s and s != old]
    if len(hits) != 1 or near:
        sys.exit(f"!! AndroidManifest.xml: {len(hits)} strings equal {old}, {len(near)} more contain it; expected exactly one, none")
    p["strings"][hits[0]] = new
    pool = write_pool(p)
    rest = b[hsize + p["size"]:]
    return struct.pack("<HHI", 0x0003, hsize, hsize + len(pool) + len(rest)) + pool + rest


def rename_arsc(b, old, new):
    typ, hsize, size, npkg = struct.unpack_from("<HHII", b, 0)
    if typ != 0x0002:
        sys.exit("!! resources.arsc is not a resource table")
    off, changed = hsize, 0
    while off < len(b):
        ctyp, chs, csize = struct.unpack_from("<HHI", b, off)
        if ctyp == 0x0200:
            name = b[off + 12: off + 12 + 256].decode("utf-16-le").split("\0")[0]
            if name == old:
                field = new.encode("utf-16-le")
                if len(field) > 254:
                    sys.exit("!! new package name longer than the resource table allows")
                b = b[:off + 12] + field + b"\0" * (256 - len(field)) + b[off + 12 + 256:]
                changed += 1
            elif old in name:
                sys.exit(f"!! resources.arsc package {name} contains {old}")
        off += csize
    return b, changed


def main():
    if len(sys.argv) != 5:
        sys.exit(__doc__)
    src, old, new, out = sys.argv[1:]
    work = tempfile.mkdtemp(prefix="apk-rename-")
    raw = os.path.join(work, "renamed-unsigned.apk")
    with zipfile.ZipFile(src) as z, zipfile.ZipFile(raw, "w") as o:
        names = z.namelist()
        if any(n.startswith("classes") and n.endswith(".dex") for n in names):
            sys.exit("!! the APK carries code; this tool renames resource-only packages")
        arsc_changed = 0
        for i in z.infolist():
            n = i.filename
            if n.startswith("META-INF/") and (n == "META-INF/MANIFEST.MF" or n.rsplit(".", 1)[-1] in ("SF", "RSA", "DSA", "EC")):
                continue
            data = z.read(n)
            if n == "AndroidManifest.xml":
                data = rename_manifest(data, old, new)
            elif n == "resources.arsc":
                data, arsc_changed = rename_arsc(data, old, new)
            elif old.encode() in data or old.encode("utf-16-le") in data:
                sys.exit(f"!! {n} also names {old}: not a plain rename")
            zi = zipfile.ZipInfo(n, date_time=i.date_time)
            zi.compress_type, zi.external_attr, zi.create_system = i.compress_type, i.external_attr, i.create_system
            o.writestr(zi, data)
    aligned = os.path.join(work, "renamed-aligned.apk")
    subprocess.run([tool("zipalign"), "-f", "4", raw, aligned], check=True)
    key = os.path.expanduser("~/.android/debug.keystore")
    # apksigner is a shell wrapper around java: Android Studio's own runtime when no JAVA_HOME is set (as the build script)
    env = dict(os.environ)
    env.setdefault("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home")
    env["PATH"] = env["JAVA_HOME"] + "/bin:" + env.get("PATH", "")
    subprocess.run([tool("apksigner"), "sign", "--ks", key, "--ks-pass", "pass:android", "--key-pass", "pass:android",
                    "--ks-key-alias", "androiddebugkey", "--out", out, aligned], check=True, env=env)
    print(f"{os.path.basename(src)}: {old} -> {new} (manifest 1, resource table {arsc_changed}) -> {out}")


if __name__ == "__main__":
    main()
