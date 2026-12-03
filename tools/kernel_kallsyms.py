# SPDX-License-Identifier: AGPL-3.0-only
# Recover kallsyms from an uncompressed arm64 4.19 Image (base-relative layout). Prints "addr type name" and file offset.
import struct, sys
k = open(sys.argv[1], 'rb').read()
u16 = lambda o: struct.unpack_from('<H', k, o)[0]
u64 = lambda o: struct.unpack_from('<Q', k, o)[0]
digits = b'0\x001\x002\x003\x004\x005\x006\x007\x008\x009\x00'
p = k.find(digits)
while p >= 0:
    # candidate token table: find its start S by walking back token by token (<= 256 tokens)
    starts = [p]; q = p - 1
    while len(starts) < 256 and q > 0:
        r = k.rfind(b'\x00', 0, q)
        starts.append(r + 1); q = r
    found = None
    for S in starts:
        o, offs = S, []
        for i in range(256):
            offs.append(o - S); e = k.find(b'\x00', o); o = e + 1
        I = (o + 1) & ~1
        while I < o + 8192:
            if u16(I) == 0 and all(u16(I + 2 * i) == offs[i] for i in range(256)):
                found = (S, I, offs); break
            I += 2
        if found: break
    if found: break
    p = k.find(digits, p + 1)
S, I, toff = found
tokens = [k[S + toff[i]: k.find(b'\x00', S + toff[i])] for i in range(256)]
# markers: u64, increasing, ending just before S (aligned), first is 0
m = (S - 8) & ~7
while u64(m) == 0: m -= 8
last = m
while u64(m) != 0: m -= 8
M = m
C = (last - M) // 8 + 1
def parse_names(start, n):
    o = start; out = []
    for _ in range(n):
        L = k[o]; out.append(b''.join(tokens[b] for b in k[o + 1: o + 1 + L])); o += 1 + L
    return out, o
res = None
for q in range(M - 8, max(0, M - 16 * 1024 * 1024), -8):
    N = u64(q)
    if 256 * (C - 1) < N <= 256 * C:
        for al in (8, 256):
            st = (q + 8 + al - 1) & ~(al - 1)
            try: names, e = parse_names(st, N)
            except Exception: continue
            if e <= M and M - e < 256 and not any(k[e:M]):
                res = (q, N, names); break
        if res: break
q, N, names = res
b = q - 8
while u64(b) == 0: b -= 8
base = u64(b)
# the offsets end where the 8-byte-aligned relative base begins; a last offset of 0 is data, not padding
oe = b
while not any(k[oe - 4:oe]) and oe - 4 * N - 4 >= 0 and struct.unpack_from('<i', k, oe - 4 * N - 4)[0] == 0: oe -= 4
SHIFT = int(sys.argv[2]) if len(sys.argv) > 2 else 1   # 1: verified on Onyx 4.3.1 (onyx_epdc_transform_rotation logs its own name at its address)
offs = struct.unpack_from('<%di' % N, k, oe - 4 * N + 4 * SHIFT)
addrs = [base + o if o >= 0 else base - 1 - o for o in offs]
text = None
for a, n in zip(addrs, names):
    if n[1:] in (b'_text', b'_head', b'stext'): text = text or a
for a, n in zip(addrs, names):
    print('%016x %08x %s %s' % (a, a - text, chr(n[0]), n[1:].decode(errors='replace')))
