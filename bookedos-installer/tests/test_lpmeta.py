# SPDX-License-Identifier: AGPL-3.0-only
"""lpmeta: the super partition's LP table, built as lpmake builds it and checked by an independent reader. Fast and
self-contained (no docker): byte identity with lpmake is pinned by the SHA-256 of lpmake's own output, measured with
the pinned boox-tools:1 lpmake on 2026-12-01 (tools/installer-fw-tests/test_lp_real.py runs the live comparison).
Run from the installer folder:

    python3 -m unittest discover -s tests -v
"""
import hashlib
import struct
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE))
import lpmeta as L   # noqa: E402

MIB = 1 << 20
SYS = 2831155200


def go7(suffix, vendor):
    return [(f"system{suffix}", SYS), ("system_x", SYS), (f"vendor{suffix}", vendor), (f"odm{suffix}", 1056768),
            (f"product{suffix}", 4 * MIB), (f"system_ext{suffix}", 4 * MIB)]


A42 = go7("_a", 594538496)
B431 = go7("_b", 594747392)
# sha256 of the first 1 MiB of `lpmake ... -F` with build-super.py's arguments (lpmake writes the table to every slot)
LPMAKE_A42 = "d89b72952548d8b3b504306525f75ecab99488a64825f476fb6023874633e815"   # also the 1.0.0 / 1.0.1 release supers
LPMAKE_B431 = "f94d42e4fbc5372e9914a82d163fae9aa99bb01317e6a47c83f9e4c88246da5b"
LPMAKE_B431_ALIGN4K = "af110241f1f726728ddbfb6f1d8d50e6147370523f3524995daebbcbbc7dbb25"


def sha(b):
    return hashlib.sha256(b).hexdigest()


class Build(unittest.TestCase):
    def test_lpmake_identity(self):
        self.assertEqual(sha(L.serialize_head(L.build_layout(A42), others="same")), LPMAKE_A42)
        self.assertEqual(sha(L.serialize_head(L.build_layout(B431), others="same")), LPMAKE_B431)
        self.assertEqual(sha(L.serialize_head(L.build_layout(B431, alignment=4096), others="same")),
                         LPMAKE_B431_ALIGN4K)

    def test_layout_is_sequential_and_aligned(self):
        md = L.build_layout(B431)
        dev = md.block_devices[0]
        self.assertEqual((dev.first_logical_sector, dev.alignment, dev.size), (2048, MIB, L.GO7_SUPER_SIZE))
        at = MIB
        for name, size in B431:
            ranges = md.byte_ranges(name)
            self.assertEqual(len(ranges), 1, name)
            self.assertEqual(ranges[0], (at, size))
            at = -(-(at + size) // MIB) * MIB
        self.assertEqual([g.name for g in md.groups], ["default", "qti_dynamic_partitions"])
        self.assertEqual({p.attributes for p in md.partitions}, {L.ATTR_READONLY})
        self.assertEqual((md.minor_version, md.header_size, md.header_flags), (2, 256, 1))

    def test_sizes_round_up_to_blocks(self):
        md = L.build_layout([("odm_b", 999), ("product_b", 0), ("vendor_b", 4097)])
        self.assertEqual([p.size for p in md.partitions], [4096, 0, 8192])
        self.assertEqual(md.partition("product_b").extents, [])

    def test_exact_fit_and_overflow(self):
        cap = L.GO7_GROUP_CAP
        L.build_layout([("system_b", cap - 1004 * MIB), ("vendor_b", 1000 * MIB), ("odm_b", 4 * MIB)])
        with self.assertRaisesRegex(L.LpError, "does not fit group"):
            L.build_layout([("system_b", cap - 1004 * MIB), ("vendor_b", 1000 * MIB), ("odm_b", 4 * MIB + 1)])
        room = L.GO7_SUPER_SIZE - MIB
        L.build_layout([("system_b", room - 600 * MIB), ("vendor_b", 600 * MIB)], group_cap=L.GO7_SUPER_SIZE)
        with self.assertRaisesRegex(L.LpError, "not enough free space"):
            L.build_layout([("system_b", room - 600 * MIB - 4096), ("vendor_b", 600 * MIB + 4096)],
                           group_cap=L.GO7_SUPER_SIZE)   # fits by bytes, not once vendor starts on the next MiB

    def test_refusals(self):
        for parts in ([("bad name", 4096)], [("x" * 36, 4096)], [("a", 4096), ("a", 4096)], [("a", -1)]):
            with self.subTest(parts=parts), self.assertRaises(L.LpError):
                L.build_layout(parts)
        with self.assertRaises(L.LpError):
            L.build_layout(A42, alignment_offset=4096)
        with self.assertRaisesRegex(L.LpError, "does not fit a metadata slot"):
            L.serialize_table(L.build_layout([(f"p{i:03d}", 4096) for i in range(30)], metadata_max_size=1024))

    def test_v10_0_header_and_updated_attribute(self):
        md = L.build_layout([("system_a", MIB)], virtual_ab=False)
        self.assertEqual((md.minor_version, md.header_size), (0, 128))
        md = L.build_layout([("system_a", MIB, L.ATTR_READONLY | L.ATTR_UPDATED)], virtual_ab=False)
        self.assertEqual((md.minor_version, md.header_size), (1, 128))
        rep = L.parse_and_validate(L.serialize_head(md))
        self.assertTrue(rep.ok, rep.errors)
        self.assertEqual(rep.slots[0]["table"]["minor"], 1)


class InstallerForm(unittest.TestCase):
    def test_active_slot_full_others_empty(self):
        md = L.build_layout(B431)
        for active in range(3):
            head = L.serialize_head(md, active_slot=active)
            self.assertEqual(len(head), MIB)
            rep = L.parse_and_validate(head, super_size=L.GO7_SUPER_SIZE, require_device_alignment=True,
                                       expected={active: dict((n, -(-s // 4096) * 4096) for n, s in B431)})
            self.assertTrue(rep.ok, rep.errors)
            for s in range(3):
                t = rep.slots[s]["table"]
                self.assertTrue(rep.slots[s]["copies_equal"])
                self.assertEqual([g["name"] for g in t["groups"]], ["default", "qti_dynamic_partitions"])
                self.assertEqual(t["flags"], 1)
                if s == active:
                    self.assertEqual(rep.slots[s]["content"], "_b+none")   # system_x has no suffix
                    for name, _ in B431:
                        self.assertEqual(L.extents_of(rep, s, name), md.byte_ranges(name))
                else:
                    self.assertEqual(t["partitions"], [])
                    self.assertEqual(rep.slots[s]["content"], "empty")

    def test_write_ranges_cover_the_head(self):
        md = L.build_layout(A42)
        ranges = L.write_ranges(md, active_slot=1)
        self.assertEqual([o for o, _ in ranges],
                         [4096, 8192] + [12288 + i * 65536 for i in range(6)])
        self.assertEqual({len(d) for _, d in ranges[2:]}, {65536})
        head = L.serialize_head(md, active_slot=1)
        for off, data in ranges:
            self.assertEqual(head[off:off + len(data)], data)
        self.assertFalse(any(head[:4096]))
        self.assertFalse(any(head[12288 + 6 * 65536:]))
        self.assertEqual(ranges[3][1], ranges[6][1])   # slot 1 primary == backup

    def test_empty_table_bytes(self):
        t = L.serialize_table(L.empty_table(L.build_layout(B431)))
        self.assertEqual(len(t), 256 + 2 * 48 + 64)
        self.assertEqual(struct.unpack_from("<III", t, 80), (0, 0, 52))     # partitions: none
        self.assertEqual(struct.unpack_from("<III", t, 104), (0, 2, 48))    # groups at offset 0, two
        self.assertEqual(struct.unpack_from("<III", t, 116), (96, 1, 64))   # one block device after them


def corrupt(head, off, value=None):
    b = bytearray(head)
    b[off] = (b[off] ^ 0xFF) if value is None else value
    return bytes(b)


def reseal(head, off):
    """Recompute the checksums of the table at [off] (so a content fault is seen by content rules, not hashes)."""
    b = bytearray(head)
    hsize, tsize = struct.unpack_from("<I", b, off + 8)[0], struct.unpack_from("<I", b, off + 44)[0]
    b[off + 48:off + 80] = hashlib.sha256(bytes(b[off + hsize:off + hsize + tsize])).digest()
    b[off + 12:off + 44] = bytes(32)
    b[off + 12:off + 44] = hashlib.sha256(bytes(b[off:off + hsize])).digest()
    return bytes(b)


class Checker(unittest.TestCase):
    """The checker reads raw bytes on its own; every fault below must be caught."""

    def setUp(self):
        self.md = L.build_layout(B431)
        self.head = L.serialize_head(self.md, active_slot=1)

    def errors(self, head, **kw):
        rep = L.parse_and_validate(head, **kw)
        self.assertFalse(rep.ok)
        return " | ".join(rep.errors)

    def test_geometry_faults(self):
        self.assertIn("primary geometry: geometry checksum", self.errors(corrupt(self.head, 4096 + 41)))
        self.assertIn("backup geometry: bad geometry magic", self.errors(corrupt(self.head, 8192)))
        self.assertIn("shorter than the geometry", self.errors(self.head[:100]))
        self.assertIn("the metadata runs to", self.errors(self.head[:20000]))

    def test_slot_copy_faults(self):
        p1, b2 = 12288 + 65536, 12288 + 5 * 65536
        self.assertIn("slot 1 primary", self.errors(corrupt(self.head, p1 + 300)))       # tables checksum
        self.assertIn("header checksum", self.errors(corrupt(self.head, p1 + 200)))      # reserved header byte
        self.assertIn("slot 2 backup", self.errors(corrupt(self.head, b2)))              # magic
        e = self.errors(reseal(corrupt(self.head, p1 + 256, ord("S")), p1))              # sealed but different
        self.assertIn("primary and backup differ", e)

    def test_content_faults(self):
        P = 12288 + 65536 + 256          # slot 1 primary tables: partitions (6 x 52), extents (6 x 24), ...
        E = P + 6 * 52

        def ext_field(i, off, fmt, value):
            b = bytearray(self.head)
            struct.pack_into(fmt, b, E + 24 * i + off, value)
            return reseal(bytes(b), 12288 + 65536)

        # the same fault in the backup too, so only the content rule speaks
        def both(fault_head):
            b = bytearray(fault_head)
            b[12288 + 4 * 65536:12288 + 5 * 65536] = b[12288 + 65536:12288 + 2 * 65536]
            return bytes(b)

        overlap = both(ext_field(1, 12, "<Q", 2048 + 100))          # system_x onto system_b
        self.assertIn("share sectors", self.errors(overlap))
        early = both(ext_field(0, 12, "<Q", 8))                     # inside the metadata
        self.assertIn("before the first logical sector", self.errors(early))
        late = both(ext_field(5, 12, "<Q", L.GO7_SUPER_SIZE // 512 - 8))
        self.assertIn("past the end", self.errors(late))
        odd = both(ext_field(4, 12, "<Q", 12300000 + 3))            # not on a 4 KiB boundary
        self.assertIn("logical block boundary", self.errors(odd))
        mib = both(ext_field(4, 12, "<Q", 12300000 + 8))            # 4 KiB but not 1 MiB aligned
        self.assertTrue(L.parse_and_validate(mib).ok)
        self.assertIn("device alignment", self.errors(mib, require_device_alignment=True))
        big = both(ext_field(0, 0, "<Q", 12_000_000))               # system_b now 6.1 GB: group over its cap
        self.assertIn("over its cap", self.errors(big))
        b = bytearray(self.head)
        b[12288 + 65536 + 256 + 52:12288 + 65536 + 256 + 52 + 8] = b"system_b"   # two partitions named system_b
        self.assertIn("listed twice", self.errors(both(reseal(bytes(b), 12288 + 65536))))
        self.assertIn("super size", self.errors(self.head, super_size=L.GO7_SUPER_SIZE + 512))
        self.assertIn("not the expected", self.errors(self.head, expected={1: {"system_b": SYS}}))

    def test_extents_of(self):
        rep = L.parse_and_validate(self.head)
        self.assertEqual(L.extents_of(rep, 1, "vendor_b"), [(MIB + 2 * 2831155200, 594747392)])
        with self.assertRaises(L.LpError):
            L.extents_of(rep, 0, "vendor_b")       # slot 0 is empty
        with self.assertRaises(L.LpError):
            L.extents_of(rep, 1, "vendor_a")
        with self.assertRaises(L.LpError):
            L.extents_of(L.parse_and_validate(corrupt(self.head, 4096)), 1, "vendor_b")

    def test_describe(self):
        text = "\n".join(L.describe(L.parse_and_validate(self.head)))
        self.assertIn("vendor_b", text)
        self.assertTrue(text.endswith("valid"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
