#!/usr/bin/env python3
"""Print the ioctl command dispatch of a function: every compare against an immediate,
in order, with the branch that follows.  For a `switch (cmd)` this *is* the command table.

    ebcdisp.py <image> <func_va_hex> [-end VA] [-ctx]

`-ctx` also prints the debug string each arm references, which is what identifies a
command by name instead of by number.  Uses kimage.py (same directory).
"""
import sys

sys.path.insert(0, __file__.rsplit("/", 1)[0])
from kimage import Kernel  # noqa: E402


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("-")]
    ctx = "-ctx" in sys.argv
    lo = int(args[1], 16)
    hi = int(args[2], 16) if len(args) > 2 else lo + 0x4000
    k = Kernel(args[0])

    # String pages in the kernel's rodata band, to attach names to arms.
    strs = {}
    for needle in ("EBC", "epd", "EPD", "waveform", "scheme", "SCHEME"):
        for off, s in k.find_strings(needle, limit=2000):
            strs[off] = s

    ins = k.disasm(lo, (hi - lo) // 4)
    arm, pending = [], None
    for i, in_ in enumerate(ins):
        m, ops = in_.mnemonic, in_.op_str
        if m in ("cmp", "subs") and "#" in ops and not ops.startswith("x0"):
            # immediate compares only
            try:
                imm = int(ops.rsplit("#", 1)[1].split(",")[0].replace("0x", "0x"), 16) \
                    if "0x" in ops else int(ops.rsplit("#", 1)[1].split(",")[0])
            except ValueError:
                continue
            reg = ops.split(",")[0].strip()
            nxt = ins[i + 1].mnemonic if i + 1 < len(ins) else ""
            pending = (in_.address, reg, imm, nxt)
            arm.append([in_.address, reg, imm, nxt, None])
        elif m in ("b", "b.eq", "b.ne", "b.hi", "b.ls", "b.lo", "b.hs", "cbz", "cbnz",
                   "tbz", "tbnz") and arm and arm[-1][4] is None and i + 60 < len(ins):
            # look ahead a short way for an adrp+add to a known string
            if ctx:
                for j in range(i + 1, min(i + 24, len(ins))):
                    w = k.word(ins[j].address)
                    if w & 0x9F000000 == 0x90000000:
                        base = (ins[j].address & ~0xFFF) + \
                            (((((w >> 5 & 0x7FFFF) << 2) | (w >> 29 & 3)) ^ 0x100000)
                             - 0x100000) * 4096
                        for t in range(j + 1, min(j + 8, len(ins))):
                            w2 = k.word(t if False else ins[t].address)
                            if w2 & 0xFFC00000 == 0x91000000:
                                tgt = base + ((w2 >> 10) & 0xFFF)
                                if tgt in strs:
                                    arm[-1][4] = strs[tgt][:70]
                                    break
                        break
    seen = {}
    for a, reg, imm, nxt, name in arm:
        seen.setdefault(imm, []).append((a, reg, name))
    print(f"function 0x{lo:x}-0x{hi:x}: {len(arm)} immediate compares, "
          f"{len(seen)} distinct values")
    for imm in sorted(seen):
        for a, reg, name in seen[imm][:3]:
            print(f"  cmd 0x{imm:<6x} ({imm})  at 0x{a:x}  {reg}"
                  + (f"   {name!r}" if name else ""))


if __name__ == "__main__":
    main()
