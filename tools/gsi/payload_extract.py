#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Extract partition images from an Android A/B OTA (payload.bin inside the OTA zip), verifying every piece.

Full OTAs only (REPLACE, REPLACE_BZ, REPLACE_XZ, REPLACE_ZSTD, ZERO, DISCARD). Every operation's data is checked
against its SHA-256 in the payload manifest, and every finished image against the partition's SHA-256, before it is
kept. Nothing in the OTA is executed. Written 2026-11-11 for the Android 17 QPR2 rebase (no third-party extractor).

  python3 -I tools/gsi/payload_extract.py --list <ota.zip>
  python3 -I tools/gsi/payload_extract.py <ota.zip> <out-dir> system system_ext product
"""
import bz2
import hashlib
import lzma
import os
import shutil
import struct
import subprocess
import sys
import zipfile

OP_NAMES = {0: 'REPLACE', 1: 'REPLACE_BZ', 6: 'ZERO', 7: 'DISCARD', 8: 'REPLACE_XZ', 14: 'REPLACE_ZSTD'}


def varint(b, i):
    r = s = 0
    while True:
        c = b[i]; i += 1; r |= (c & 0x7f) << s; s += 7
        if c < 0x80:
            return r, i


def fields(b):
    i = 0
    while i < len(b):
        k, i = varint(b, i)
        f, t = k >> 3, k & 7
        if t == 0:
            v, i = varint(b, i)
        elif t == 2:
            n, i = varint(b, i); v = b[i:i + n]; i += n
        elif t == 1:
            v = b[i:i + 8]; i += 8
        elif t == 5:
            v = b[i:i + 4]; i += 4
        else:
            raise ValueError('unsupported wire type %d' % t)
        yield f, v


def msg(b):
    d = {}
    for f, v in fields(b):
        d.setdefault(f, []).append(v)
    return d


def one(d, f, default=None):
    return d[f][0] if f in d else default


class Payload:
    def __init__(self, zpath):
        self.z = zipfile.ZipFile(zpath)
        info = self.z.getinfo('payload.bin')
        if info.compress_type != zipfile.ZIP_STORED:
            raise SystemExit('payload.bin is compressed inside the zip; not supported')
        self.f = open(zpath, 'rb')
        self.f.seek(info.header_offset)
        h = self.f.read(30)
        n, e = struct.unpack('<HH', h[26:30])
        self.base = info.header_offset + 30 + n + e
        self.f.seek(self.base)
        magic, ver, msize = struct.unpack('>4sQQ', self.f.read(20))
        if magic != b'CrAU' or ver != 2:
            raise SystemExit('not a version 2 payload')
        sigsize, = struct.unpack('>I', self.f.read(4))
        self.manifest = msg(self.f.read(msize))
        self.data = self.base + 24 + msize + sigsize
        self.block = one(self.manifest, 3, 4096)
        self.parts = {}
        for p in self.manifest.get(13, []):
            pm = msg(p)
            name = one(pm, 1).decode()
            ni = msg(one(pm, 7, b''))
            self.parts[name] = {'size': one(ni, 1, 0), 'hash': one(ni, 2, b''), 'ops': [msg(o) for o in pm.get(8, [])],
                                'fs': (one(pm, 4, b'') or b'').decode()}

    def extract(self, name, out):
        p = self.parts[name]
        tmp = out + '.part'
        with open(tmp, 'wb') as o:
            o.truncate(p['size'])
            for op in p['ops']:
                t = one(op, 1, 0)
                if t not in OP_NAMES:
                    raise SystemExit('%s: operation type %d is not a full-OTA operation' % (name, t))
                exts = [msg(e) for e in op.get(6, [])]
                if t in (6, 7):
                    for e in exts:
                        o.seek(one(e, 1, 0) * self.block); o.write(b'\0' * (one(e, 2, 0) * self.block))
                    continue
                self.f.seek(self.data + one(op, 2, 0))
                blob = self.f.read(one(op, 3, 0))
                want = one(op, 8)
                if want is not None and hashlib.sha256(blob).digest() != want:
                    raise SystemExit('%s: an operation\'s data does not match its SHA-256' % name)
                if t == 1:
                    blob = bz2.decompress(blob)
                elif t == 8:
                    blob = lzma.decompress(blob)
                elif t == 14:
                    blob = subprocess.run(['zstd', '-dc'], input=blob, capture_output=True, check=True).stdout
                pos = 0
                for e in exts:
                    n = one(e, 2, 0) * self.block
                    o.seek(one(e, 1, 0) * self.block); o.write(blob[pos:pos + n]); pos += n
        h = hashlib.sha256()
        with open(tmp, 'rb') as i:
            for chunk in iter(lambda: i.read(1 << 22), b''):
                h.update(chunk)
        if h.digest() != p['hash']:
            os.remove(tmp)
            raise SystemExit('%s: the finished image does not match the partition SHA-256' % name)
        os.replace(tmp, out)
        return h.hexdigest()


def main(argv):
    if len(argv) >= 2 and argv[0] == '--list':
        pl = Payload(argv[1])
        print('block size', pl.block, '| security patch', (one(pl.manifest, 18, b'') or b'').decode())
        for n, p in pl.parts.items():
            kinds = sorted({OP_NAMES.get(one(o, 1, 0), str(one(o, 1, 0))) for o in p['ops']})
            print('%-16s %14d bytes  sha256 %s  ops %s %s' % (n, p['size'], p['hash'].hex(), ','.join(kinds), p['fs']))
        return 0
    if len(argv) < 3:
        print(__doc__); return 2
    pl = Payload(argv[0]); out = argv[1]
    os.makedirs(out, exist_ok=True)
    for n in argv[2:]:
        if n not in pl.parts:
            raise SystemExit('no partition %s in this payload' % n)
        if shutil.disk_usage(out).free < pl.parts[n]['size'] + (4 << 30):
            raise SystemExit('not enough free space for %s' % n)
        dst = os.path.join(out, n + '.img')
        print('%s: %s' % (n, pl.extract(n, dst)), flush=True)
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
