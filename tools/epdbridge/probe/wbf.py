#!/usr/bin/env python3
"""Reader for Onyx/Boox `eink_waveform.wbf` (MXO1300 waveform container).

Provenance of every offset below: the field names and the +1 normalisation come from
the driver's own printf contract, read out of `downloads/goc7/kernel-9661` -- the
format string at 0x320aecc is

  '%s(): frame_rate=%dHZ, waveform_lookup_table_fmt = %d,
     waveform_mode_table_address=0x%x, mode_num=%d, temp_num=%d, gray_num=%d'

and the code that fills it is at 0x5533c0..0x553548 (a byte-wise copy from the packed
file buffer in x20 into the runtime struct in x19).  Two facts that are easy to get
wrong and are load-bearing:

  * `mode_num`/`temp_num` are stored **zero-based** in the file (8 and 13 here) and the
    driver stores `value + 1` in the struct (0x553560-0x553574).  So a file byte of 8
    means **9** modes.
  * `gray_num` is not in the file.  It is derived (0x5534cc-0x553510): 32 when
    `waveform_lookup_table_fmt == 4`, else 16, and there is a separate
    `is_5bit_to_4bit` path -- a 32-level container rendered into 4-bit planes.

Layout, as verified against the shipped Color 7 file (sha256 85a613f4...):

  0x00  header, 0x30 bytes                     magic 5f ef 75 43 ('_.uCF&')
  0x44  material string, 40 bytes              '..._EC070KC1U3_SC1452-G_ONYX'
  0x6c  mode table, mode_num x u32             24-bit file offset + 1 tag byte
        (the table ends exactly where the first mode's region begins)
  per mode  temp_num x u32, same encoding      temperature -> blob offset
  blobs   per (mode, temp), sized by the delta to the next offset

NOT claimed: the tag byte is *not* confirmed to be a checksum.  The driver has five
distinct checksum errors (`cs1`, `cs2`, `temp region`, `mode tab`, `temp region
pointer`) and none of sum/xor/crc8-07/0x31/0x8c over the blob reproduces the byte, so
the algorithm is still unknown.  Do not use this tool to validate a hand-edited file.

Also NOT claimed: what the mode *indices mean*.  Framework mode -> file index goes
through a table in the kernel's `.data`, which is zero-filled in a raw `Image`; that
needs a live read (see HANDOFF step 1).

Usage:
    wbf.py <file.wbf>                 summary
    wbf.py <file.wbf> --table         every (mode, temp) with offset and size
    wbf.py <file.wbf> --dump M T      hexdump one blob
    wbf.py <file.wbf> --extract DIR   write one file per populated (mode, temp)
"""
import argparse
import json
import os
import sys

MAGIC = b"\x5f\xef\x75\x43"
HDR_MODE_TBL = 0x20      # u16 le, file offset of the mode table
HDR_FMT = 0x24           # u8, waveform_lookup_table_fmt
HDR_MODE_NUM = 0x25      # u8, zero-based
HDR_TEMP_NUM = 0x26      # u8, zero-based
HDR_MATERIAL = 0x40      # length-prefixed: u8 count, then that many ASCII bytes
MATERIAL_MAX = 64
ENT_MS = 4               # bytes per table entry


class WbfError(Exception):
    pass


class Wbf:
    def __init__(self, path):
        self.data = open(path, "rb").read()
        if len(self.data) < 0x30:
            raise WbfError("too short for a header")
        if self.data[:4] != MAGIC:
            raise WbfError(f"bad magic {self.data[:4].hex()}, want {MAGIC.hex()}")
        self.tbl = int.from_bytes(self.data[HDR_MODE_TBL:HDR_MODE_TBL + 2], "little")
        self.fmt = self.data[HDR_FMT]
        self.mode_num = self.data[HDR_MODE_NUM] + 1      # driver adds 1
        self.temp_num = self.data[HDR_TEMP_NUM] + 1      # driver adds 1
        self.gray_num = 32 if self.fmt == 4 else 16      # derived, 0x5534cc
        # 0x40 holds 0x2a = 42, then '570_VSK012_HV2E01_EC070KC1U3_SC1452-G_ONYX'.
        # Read the prefix rather than slicing a fixed window: a fixed slice clipped the
        # name and picked up the following byte as a trailing '('.
        mlen = self.data[HDR_MATERIAL]
        if not 0 < mlen <= MATERIAL_MAX:
            raise WbfError(f"implausible material length {mlen} at 0x{HDR_MATERIAL:x}")
        self.material = self.data[HDR_MATERIAL + 1:HDR_MATERIAL + 1 + mlen]
        self.modes = [self._u24tag(self.tbl + i * ENT_MS) for i in range(self.mode_num)]
        self.temps = []
        for m in range(self.mode_num):
            base = self.modes[m][0]
            self.temps.append([self._u24tag(base + t * ENT_MS) for t in range(self.temp_num)])
        self._sizes = self._compute_sizes()

    def _u24tag(self, at):
        b = self.data[at:at + ENT_MS]
        if len(b) < ENT_MS:
            raise WbfError(f"entry at 0x{at:x} runs past end of file")
        return (b[0] | b[1] << 8 | b[2] << 16, b[3])

    def _compute_sizes(self):
        """Blob size = delta to the next *distinct* offset in file order.

        The driver never prints a length, so the delta is the only length available
        offline.  Two things make that more than a subtraction, both seen in the
        shipped Color 7 file:

        * **Aliases.** Mode 6 points temps 8..13 at one offset (0x6756b), so a
          (mode, temp) pair can share a blob with its neighbours.  Counting populated
          pairs would then overstate distinct waveforms, and a naive delta would give
          an aliased entry size 0.  Aliases are recorded and sizes come from the
          distinct offset sequence.
        * The last blob has no successor, so its size is a lower bound against the end
          of file.

        A genuine *decrease* (not equality) means the delta rule is wrong for this
        file, so it raises instead of reporting numbers that look fine.
        """
        flat = []
        for m in range(self.mode_num):
            for t in range(self.temp_num):
                off = self.temps[m][t][0]
                if off:
                    flat.append((m, t, off))
        order = sorted(set(o for _, _, o in flat))
        if any(order[i] >= order[i + 1] for i in range(len(order) - 1)):
            raise WbfError("distinct offsets not increasing -- cannot derive sizes")
        nxt = {o: (order[i + 1] if i + 1 < len(order) else len(self.data))
               for i, o in enumerate(order)}
        first_at = {}
        for m, t, o in sorted(flat):
            first_at.setdefault(o, (m, t))
        out = {}
        for m, t, o in flat:
            out[(m, t)] = (o, nxt[o] - o, (m, t) != first_at[o], o == order[-1])
        return out

    def summary(self):
        pop = [k for k in self._sizes]
        uniq = sorted(set(o for o, _, _, _ in self._sizes.values()))
        sizes = sorted(s for o, s, al, _ in self._sizes.values() if not al)
        return {
            "material": self.material.decode("ascii", "replace"),
            "file_size": len(self.data),
            "lookup_table_fmt": self.fmt,
            "mode_num": self.mode_num,
            "temp_num": self.temp_num,
            "gray_num": self.gray_num,
            "mode_table_addr": hex(self.tbl),
            "mode_table_end": hex(self.tbl + self.mode_num * ENT_MS),
            "first_blob": hex(min(s[0] for s in self._sizes.values())),
            "populated_pairs": len(pop),
            "declared_pairs": self.mode_num * self.temp_num,
            "distinct_blobs": len(uniq),
            "aliased_pairs": sum(1 for _, _, al, _ in self._sizes.values() if al),
            "blob_size_min": sizes[0],
            "blob_size_max": sizes[-1],
            "blob_size_median": sizes[len(sizes) // 2],
        }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("path")
    ap.add_argument("--table", action="store_true")
    ap.add_argument("--dump", nargs=2, type=int, metavar=("MODE", "TEMP"))
    ap.add_argument("--extract", metavar="DIR")
    ap.add_argument("--json", action="store_true")
    a = ap.parse_args()

    try:
        w = Wbf(a.path)
    except WbfError as e:
        sys.exit(f"{a.path}: {e}")

    if a.json:
        print(json.dumps(w.summary(), indent=2))
        return

    if not (a.table or a.dump or a.extract):
        for k, v in w.summary().items():
            print(f"{k:20} {v}")
        print("\nmode table ends where the first region begins:",
              hex(w.tbl + w.mode_num * ENT_MS), "==", hex(w.modes[0][0]),
              "->", "OK" if w.tbl + w.mode_num * ENT_MS == w.modes[0][0] else "MISMATCH")
        end = max(o for o, _, _, _ in w._sizes.values())
        last = w.data[end:]
        print("blobs tile to EOF:",
              "OK" if sum(s for _, s, al, _ in w._sizes.values() if not al) == len(w.data) - w.modes[0][0]
              else "GAP -- the layout above is wrong")

    if a.dump is not None:
        m, t = a.dump
        off, size, alias, last = w._sizes[(m, t)]
        if alias:
            print(f"note: m{m}t{t} aliases an earlier blob at the same offset")
        blob = w.data[off:off + min(size, 256)]
        for i in range(0, len(blob), 16):
            row = blob[i:i + 16]
            print(f"{off+i:06x}  {row.hex(' '):<47}  "
                  f"{''.join(chr(b) if 32 <= b < 127 else '.' for b in row)}")
        if size > 256:
            print(f"... {size} bytes total" + (" (size is a lower bound: last blob)" if last else ""))
        return

    if a.table:
        print(f"# {w.material.decode('ascii', 'replace')}  "
              f"{w.mode_num} modes x {w.temp_num} temps, gray_num {w.gray_num}")
        print(f"{'mode':>4} {'temp':>4} {'offset':>8} {'size':>8}  tag")
        for m in range(w.mode_num):
            for t in range(w.temp_num):
                key = (m, t)
                if key not in w._sizes:
                    print(f"{m:>4} {t:>4} {'-':>8} {'EMPTY':>8}")
                    continue
                off, size, alias, last = w._sizes[key]
                tag = w.temps[m][t][1]
                print(f"{m:>4} {t:>4} {hex(off):>8} {size:>8}  0x{tag:02x}"
                      + ("  (last, size>=)" if last else "")
                      + ("  alias" if alias else ""))
        return

    if a.extract:
        os.makedirs(a.extract, exist_ok=True)
        for (m, t), (off, size, alias, _) in sorted(w._sizes.items()):
            open(os.path.join(a.extract, f"mode{m:02d}_temp{t:02d}.bin"), "wb") \
                .write(w.data[off:off + size])
        print(f"wrote {len(w._sizes)} blobs to {a.extract}/")


if __name__ == "__main__":
    main()
