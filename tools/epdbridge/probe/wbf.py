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
  0x6c  mode table, mode_num x u32             24-bit file offset + 1 tag byte.  The
        offset points at that mode's TEMP TABLE, not at a blob.
  per mode  a temp table at stride 0x70, holding temp_num x u32 (blob offset + tag)
        and zero-padded to the stride: 0x70/4 = 28 slots, and this file fills 14.  The
        spare half being all zero in all nine tables is what says "reserved", not "we
        parsed it wrong".
  blobs   per (mode, temp), sized by the delta to the next distinct offset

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

    def table_shape(self):
        """Measured stride and capacity of the temperature tables, from the mode-table
        pointers themselves.  Reported because it is the one number that distinguishes
        'this container uses 14 temperatures' from 'we misread the table': a stride of
        0x70 leaves room for 28 entries, and the spare half being zero in every table is
        what makes 'reserved' a fact rather than a hope."""
        tabs = sorted(off for off, _ in self.modes if off)
        strides = sorted({tabs[i + 1] - tabs[i] for i in range(len(tabs) - 1)})
        pad = [self.data[tabs[i] + self.temp_num * ENT_MS:tabs[i + 1]]
               for i in range(len(tabs) - 1)]
        return {
            "table_count": len(tabs),
            "stride": [hex(s) for s in strides],
            "capacity_temps": strides[-1] // ENT_MS if strides else None,
            "used_temps": self.temp_num,
            "pad_all_zero": all(p == b"\x00" * len(p) for p in pad) if pad else None,
        }

    def verify(self):
        """Prove or refute the layout by interval arithmetic, which is the only offline
        proof available (the driver never prints a length).

        This exists because the one-line check it replaces was wrong and said so loudly:
        it compared total blob bytes against 'file size minus w.modes[0][0]', but that
        field is mode 0's *temperature-table* pointer (0x90), not the start of the blob
        area (0x490), so a perfectly tiled file reported 'GAP -- the layout above is
        wrong'.  Wrong self-checks are worse than none: this one argued against a correct
        parse, and a reader trusting it would go looking for a bug that was not there.
        """
        blobs = sorted({(o, o + s) for o, s, _, _ in self._sizes.values()})
        gaps = [(hex(blobs[i][1]), hex(blobs[i + 1][0]), blobs[i + 1][0] - blobs[i][1])
                for i in range(len(blobs) - 1) if blobs[i + 1][0] > blobs[i][1]]
        overlaps = [(hex(blobs[i][1]), hex(blobs[i + 1][0]))
                    for i in range(len(blobs) - 1) if blobs[i + 1][0] < blobs[i][1]]
        blob_bytes = sum(b - a for a, b in blobs)
        head = blobs[0][0] if blobs else 0
        return {
            "distinct_blobs": len(blobs),
            "blob_bytes": blob_bytes,
            "header_and_tables_bytes": head,
            "sum": blob_bytes + head,
            "file_size": len(self.data),
            "gaps": gaps,
            "overlaps": len(overlaps),
            "ends_at_eof": bool(blobs) and blobs[-1][1] == len(self.data),
            # the mode table must butt up against the first temperature table, and each
            # temperature table must butt up against the next -- two adjacency facts that
            # no offset in this format otherwise confirms
            "mode_table_adjacent": self.tbl + self.mode_num * ENT_MS == min(
                off for off, _ in self.modes if off),
        }

    def trailer(self, key=b"\xc0\x08\x40\x06"):
        """Structure near the end of each blob, reported as counts only.

        Observed on the shipped Color 7 file, not decoded: `c0 08 40 06` sits exactly 10
        bytes from the end of 119 of 121 blobs, and everything after it is one of exactly
        two shapes (`00 00 00 00 00 77` x106, `00 00 d0 00 1e 19` x13).  The two blobs with
        no key at all are (6,8)-(6,13) -- the aliased 94-byte blob -- and (8,13), so the
        exceptions are the same blobs that are anomalous in every other measurement here.
        That correlation is why this is reported: a future decode of frame counts should
        start at the trailer and should explain those two first.  No field is claimed."""
        out = {"key": key.hex(), "present": 0, "absent_pairs": [], "distance": set(),
               "tail_shapes": {}, "head_shapes": {}}
        seen = set()
        for (m, t), (o, s, al, last) in sorted(self._sizes.items()):
            if (o, s) in seen:
                continue
            seen.add((o, s))
            body = self.data[o:o + s]
            i = body.rfind(key)
            if i < 0:
                out["absent_pairs"].append((m, t))
                continue
            out["present"] += 1
            out["distance"].add(s - i)
            out["tail_shapes"][body[i + len(key):].hex(" ")] = \
                out["tail_shapes"].get(body[i + len(key):].hex(" "), 0) + 1
            out["head_shapes"][body[max(0, i - 2):i].hex(" ")] = \
                out["head_shapes"].get(body[max(0, i - 2):i].hex(" "), 0) + 1
        out["distance"] = sorted(out["distance"])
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
            "temp_table": self.table_shape(),
        }

    def report(self):
        """Summary plus the two structural checks, in human form."""
        for k, v in self.summary().items():
            print(f"{k:20} {v}")
        v = self.verify()
        print(f"\nlayout check   {v['distinct_blobs']} blobs, {v['blob_bytes']} B + "
              f"{v['header_and_tables_bytes']} B tables = {v['sum']} B, file {v['file_size']} B")
        ok = (not v["gaps"] and not v["overlaps"] and v["ends_at_eof"]
              and v["sum"] == v["file_size"])
        print(f"               gaps={v['gaps']} overlaps={v['overlaps']} "
              f"ends_at_eof={v['ends_at_eof']} -> {'EXACT TILING' if ok else 'NOT EXACT'}")
        t = self.trailer()
        print(f"trailer        {t['key']} at {len(t['head_shapes'])} distance(s) from end "
              f"{t['distance']}: {t['present']}/{v['distinct_blobs']} blobs")
        for shape, c in sorted(t["tail_shapes"].items(), key=lambda kv: -kv[1]):
            print(f"               {c:4d}x  ...{t['key']} {shape}")
        if t["absent_pairs"]:
            print(f"               no trailer at all: {t['absent_pairs']}")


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
        w.report()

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
