#!/usr/bin/env python3
"""Offline ABI extractor for a raw ARM64 `Image` (Onyx/Boox kernels, but generic).

Why this exists: the Color 7's `/dev/ebc` numbers and mode constants are the one thing
gate G1b still needs, and the only artifact we are allowed to read is the stock kernel
in `downloads/goc7/kernel-9661` (decrypted out of the OTA).  There is no root, so the
answer has to come out of the image itself.

A raw ARM64 Image is position-independent with `text_offset` at file offset 0x8...; we
set the analysis base so that **VA == file offset**, which makes `adrp`+`add` pairs
resolve to file offsets directly.  From there:

    kimage.py <image> refs <substring>...   find code that takes the address of a string
    kimage.py <image> disasm <hexva> -n N   disassemble
    kimage.py <image> imm <hex> [...]       find cmp/mov uses of an immediate
    kimage.py <image> str <hexva>           print the C string at a VA

Requires capstone (`pip install capstone`).  Read-only: the image is never written.
"""
import argparse
import struct
import sys

try:
    from capstone import CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN, CS_MODE_ARM, Cs
except ImportError:
    sys.exit("capstone missing:  downloads/edl/.venv/bin/pip install capstone")

ADRP_MASK, ADRP_BITS = 0x9F000000, 0x90000000
ADD_MASK, ADD_BITS = 0xFFC00000, 0x91000000     # add Xd, Xn, #imm12
SUB_MASK, SUB_BITS = 0xFFC00000, 0xF1000000     # subs Xd, Xn, #imm12 (cmp is subs xzr)
MOVZ_MASK, MOVZ_BITS = 0xFFD00000, 0xD2800000   # mov Xd, #imm16
MOVN_MASK, MOVN_BITS = 0xFFD00000, 0x92800000


def sxt(v, bits):
    m = 1 << (bits - 1)
    return (v ^ m) - m


class Kernel:
    def __init__(self, path):
        self.data = open(path, "rb").read()
        hdr = self.data[0x1000]
        if hdr != 0x644D5241 and self.data[0x38:0x3C] != b"ARM\x64":
            print("warning: no ARM64 Image magic at 0x38", file=sys.stderr)
        self.text_off = struct.unpack("<Q", self.data[0x08:0x10])[0]
        self.image_size = struct.unpack("<Q", self.data[0x10:0x18])[0]
        # VA == file offset
        self.cs = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN | CS_MODE_ARM)
        self.cs.detail = True
        self._refs = None

    def word(self, off):
        return struct.unpack_from("<I", self.data, off)[0] if off + 4 <= len(self.data) else 0

    def cstr(self, off, cap=256):
        if not 0 <= off < len(self.data):
            return ""
        end = self.data.find(b"\x00", off, off + cap)
        raw = self.data[off:end if end > 0 else off + cap]
        try:
            return raw.decode("ascii")
        except UnicodeDecodeError:
            return ""

    def find_strings(self, needle, limit=4000):
        """Offsets of strings containing `needle`.  The hit is rarely at the start --
        vendor debug text is `"%s(): SET_EBC_SEND_BUFFER! ..."` -- so back up to the
        enclosing NUL and report the string head, which is what code actually points at."""
        out, start, seen = [], 0, set()
        n = needle.encode()
        while len(out) < limit:
            i = self.data.find(n, start)
            if i < 0:
                break
            beg = self.data.rfind(b"\x00", max(0, i - 4096), i) + 1
            s = self.cstr(beg, 400)
            # Kernel log text starts with KERN_SOH (0x01) followed by a level digit
            # (\x01'3' = KERN_ERR, \x01'6' = KERN_INFO), and pr_cont adds a bare 0x01.
            # Those bytes are not printable but they *are* part of the string the code
            # points at, so the printability test has to look past them.  Without this,
            # find_strings misses most dev_* messages -- and a miss reads as "that string
            # is not in this kernel", which is how a driver gets declared absent.
            body = s
            if body.startswith("\x01"):
                body = body[1:]
                if body[:1] in "01234567":
                    body = body[1:]
            ok = bool(body) and len(s) < 400 and all(
                32 <= ord(c) < 127 or c in "\n\t\r" for c in body)
            if ok and beg not in seen:
                seen.add(beg)
                out.append((beg, s))
            start = i + 1
        return out

    def adrp_refs(self, targets):
        """Single pass over the image: yield (code_off, rd, page_target) for adrp whose
        page lands on a page we care about.  Cheap integer test, decode only on hit."""
        pages = {t & ~0xFFF for t in targets}      # addresses, not page numbers
        n = len(self.data) & ~3
        hits = []
        for off in range(0, n, 4):
            w = struct.unpack_from("<I", self.data, off)[0]
            if w & ADRP_MASK != ADRP_BITS:
                continue
            imm = sxt(((w >> 5 & 0x7FFFF) << 2) | (w >> 29 & 3), 21)
            page = ((off >> 12) << 12) + (imm << 12)
            if page in pages:
                hits.append((off, w & 0x1F, page))
        return hits

    def resolved_refs(self, targets, window=96):
        """adrp hits followed within `window` bytes by `add/sub Rd, <that reg>, #imm12`.

        Two traps cost a full session of false negatives, both here:
          * the add's **destination may be a different register** than the adrp's
            (`adrp x8,p; add x0,x8,#off`), so only Rn may be matched against rd;
          * a hit on the right *page* is still worth reporting even when the add lands on
            a neighbouring string -- debug strings are packed, so a page hit localises the
            function even when the exact string is a different one.
        Returns (exact, page).
        """
        want = set(targets)
        exact, page = [], []
        for off, rd, pg in self.adrp_refs(targets):
            found = None
            for k in range(4, window, 4):
                w = self.word(off + k)
                if (w & ADRP_MASK) == ADRP_BITS:
                    break                                     # next adrp: this one is dead
                if (w & SUB_MASK) == SUB_BITS and ((w >> 5) & 0x1F) == rd:
                    found = pg - ((w >> 10) & 0xFFF)
                    break
                if (w & ADD_MASK) == ADD_BITS and ((w >> 5) & 0x1F) == rd:
                    found = pg + ((w >> 10) & 0xFFF)
                    break
            if found in want:
                exact.append((off, found))
            else:
                page.append((off, pg, found))
        return exact, page

    def disasm(self, off, count=80):
        return list(self.cs.disasm(self.data[off:off + count * 4], off))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("image")
    ap.add_argument("cmd", choices=["refs", "disasm", "imm", "str", "strings"])
    ap.add_argument("args", nargs="*")
    ap.add_argument("-n", type=int, default=120)
    a = ap.parse_args()
    k = Kernel(a.image)

    if a.cmd == "strings":
        for off, s in k.find_strings(" ".join(a.args)):
            print(f"0x{off:x}  {s}")
        return

    if a.cmd == "str":
        print(repr(k.cstr(int(a.args[0], 16))))
        return

    if a.cmd == "refs":
        label = {}
        for needle in a.args:
            for off, s_ in k.find_strings(needle):
                label[off] = s_
        print("### strings: " + ", ".join(f"{n!r}={sum(1 for o in label if True) and ''}" for n in []) + f"{len(label)} instances")
        exact, page = k.resolved_refs(list(label))
        for code, addr in sorted(exact):
            print(f"  EXACT code 0x{code:x} -> str 0x{addr:x}  {label[addr][:90]!r}")
        for code, pg, landed in sorted(page)[:120]:
            near = min((o for o in label if (o >> 12) == (pg >> 12)), default=None)
            landed_s = f"0x{landed:x}" if landed is not None else "ldr/table?"
            print(f"  page  code 0x{code:x} -> page 0x{pg:x} add-> {landed_s}"
                  + (f" (near {label[near][:60]!r})" if near is not None else ""))
        print(f"exact refs: {len(exact)}   page-only: {len(page)}")
        return

    if a.cmd == "imm":
        want = [int(x, 16) for x in a.args]
        hits = {w: [] for w in want}
        for off in range(0, len(k.data) & ~3, 4):
            w = k.word(off)
            if (w & MOVZ_MASK) == MOVZ_BITS:
                v = (w >> 5) & 0xFFFF
                if v in hits:
                    hits[v].append((off, "mov"))
            elif (w & SUB_MASK) == SUB_BITS:
                v = ((w >> 10) & 0xFFF) << ((w >> 23) & 1) * 12
                if v in hits:
                    hits[v].append((off, "cmp/subs"))
        for w, hs in hits.items():
            print(f"0x{w:x}: {len(hs)} hits  " + ", ".join(f"0x{o:x}{t}" for o, t in hs[:12]))
        return

    if a.cmd == "disasm":
        off = int(a.args[0], 16)
        for i in k.disasm(off, a.n):
            s = k.cstr(off) if False else ""
            print(f"0x{i.address:x}:  {i.mnemonic}\t{i.op_str}")
        return


if __name__ == "__main__":
    main()
