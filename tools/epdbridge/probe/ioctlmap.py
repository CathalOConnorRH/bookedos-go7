#!/usr/bin/env python3
"""Annotate an ioctl dispatcher: for each `mov #cmd; cmp` arm, show the branch target,
the calls it makes, and every rodata string that arm references.  This turns a bare
command number into a named command, which is the whole point.

    ioctlmap.py <image> <lo_hex> <hi_hex>

Heuristic, not a decompiler: arms are delimited by the compares themselves, and an arm's
strings are those referenced between its compare and the next one.  Cross-check a
candidate dispatcher by looking for a dense run of numbers in one function:

    kimage.py <image> imm 0x700c 0x7006 ...      # clusters by address proximity
"""
import sys

sys.path.insert(0, __file__.rsplit("/", 1)[0])
from kimage import Kernel  # noqa: E402

MOVZ = (0x52800000, 0xD2800000)


def main():
    k = Kernel(sys.argv[1])
    lo, hi = int(sys.argv[2], 16), int(sys.argv[3], 16)
    strs = {}
    for needle in ("EBC", "ebc", "EPD", "epd", "waveform", "lens", "scheme", "capture"):
        for off, s in k.find_strings(needle, limit=3000):
            strs[off] = s
    code = k.disasm(lo, (hi - lo) // 4)
    # positions of cmd compares
    arms = []
    for i, ins in enumerate(code):
        if ins.mnemonic == "mov" and "#" in ins.op_str:
            try:
                raw = ins.op_str.split("#")[1]
                # `mov w9, #-0x7002` followed by `add w9, w21, w9` is how clang builds
                # `cmd - base` before a jump table: it is a range base, not a command.
                v = int(raw, 16)
                label = f"-0x{-v:04x}" if v < 0 else f"0x{v:04x}"
            except ValueError:
                continue
            rd = ins.op_str.split(",")[0].strip()
            for j in (1, 2):
                if i + j >= len(code):
                    break
                nx = code[i + j]
                if nx.mnemonic in ("cmp", "subs") and rd in nx.op_str.replace("x", "w"):
                    arms.append((i, v, label))
                    break
    print(f"dispatcher 0x{lo:x}-0x{hi:x}: {len(arms)} command compares")
    for n, (i, v, label) in enumerate(arms):
        end = arms[n + 1][0] if n + 1 < len(arms) else len(code)
        names, calls = [], []
        for m in range(i, min(end, i + 200)):
            ins = code[m]
            w = k.word(ins.address)
            if w & 0x9F000000 == 0x90000000:
                imm = ((w >> 5 & 0x7FFFF) << 2) | (w >> 29 & 3)
                imm = (imm ^ 0x100000) - 0x100000
                base = (ins.address & ~0xFFF) + (imm << 12)
                for t in range(m + 1, min(m + 10, end)):
                    w2 = k.word(code[t].address)
                    if w2 & 0xFFC00000 == 0x91000000:
                        tgt = base + ((w2 >> 10) & 0xFFF)
                        if tgt in strs and strs[tgt][:60] not in names:
                            names.append(strs[tgt][:60])
                        break
            elif ins.mnemonic == "bl":
                calls.append(ins.op_str)
        print(f"\n  cmd {label} at 0x{code[i].address:x}")
        for s in names[:6]:
            print(f"      str  {s!r}")
        uniq = sorted(set(calls))
        if uniq:
            print(f"      calls {len(calls)}: " + ", ".join(uniq[:8]))


if __name__ == "__main__":
    main()
