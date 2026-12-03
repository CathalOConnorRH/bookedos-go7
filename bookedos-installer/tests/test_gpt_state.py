# SPDX-License-Identifier: AGPL-3.0-only
"""gptcheck and devstate on synthetic tables and states (fast, no device, shipped with the kit)."""
import struct
import sys
import unittest
import uuid
import zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import devstate as S  # noqa: E402
import gptcheck as G  # noqa: E402

SEC = 512
DISK_SECTORS = 4096


def _entry(name, first, last, attrs=0):
    t = uuid.UUID(int=0x1234 + len(name)).bytes_le
    u = uuid.uuid5(uuid.NAMESPACE_DNS, name).bytes_le
    return t + u + struct.pack("<QQQ", first, last, attrs) + name.encode("utf-16-le").ljust(72, b"\0")


def make_disk(parts, entries=128, esize=128, corrupt=None):
    """parts: [(name, first_lba, last_lba, attrs)] -> bytearray disk with protective MBR and both GPT copies."""
    disk = bytearray(DISK_SECTORS * SEC)
    disk[446 + 4] = 0xEE
    disk[510:512] = b"\x55\xaa"
    array = b"".join(_entry(*p) for p in parts).ljust(entries * esize, b"\0")
    acrc = zlib.crc32(array) & 0xFFFFFFFF
    last = DISK_SECTORS - 1
    arr_secs = entries * esize // SEC

    def header(my, alt, ent_lba):
        h = bytearray(92)
        struct.pack_into("<8sIIIIQQQQ16sQIII", h, 0, G.SIGNATURE, 0x10000, 92, 0, 0, my, alt, 34,
                         last - arr_secs - 1, uuid.UUID(int=7).bytes_le, ent_lba, entries, esize, acrc)
        struct.pack_into("<I", h, 16, zlib.crc32(bytes(h)) & 0xFFFFFFFF)
        return bytes(h).ljust(SEC, b"\0")

    disk[SEC:2 * SEC] = header(1, last, 2)
    disk[2 * SEC:2 * SEC + len(array)] = array
    b_ent = last - arr_secs
    disk[b_ent * SEC:b_ent * SEC + len(array)] = array if corrupt != "backup_array" else array[:-1] + b"\1"
    disk[last * SEC:] = header(last, 1, b_ent)
    return disk


def reader(disk):
    return lambda off, n: bytes(disk[off:off + n])


A_ACTIVE = (3 << 48) | (1 << 50) | (7 << 51) | (1 << 54)
A_IDLE = (3 << 48) | (7 << 51) | (1 << 54)
PARTS = [("boot_a", 100, 199, A_IDLE), ("boot_b", 200, 299, A_ACTIVE), ("super", 300, 999, 0),
         ("misc", 1000, 1009, 0), ("userdata", 1010, 3900, 0)]


class Gpt(unittest.TestCase):
    def test_reads_both_copies_and_active_slot(self):
        g = G.read_gpt(reader(make_disk(PARTS)), DISK_SECTORS * SEC)
        self.assertEqual(len(g["entries"]), 5)
        bc = G.boot_control(g)
        self.assertEqual(bc["suffix"], "_b")
        self.assertTrue(bc["active"]["successful"])

    def test_backup_copy_damaged_refuses(self):
        with self.assertRaises(G.GptError):
            G.read_gpt(reader(make_disk(PARTS, corrupt="backup_array")), DISK_SECTORS * SEC)

    def test_overlap_refuses_even_with_valid_crcs(self):
        bad = PARTS[:2] + [("super", 290, 999, 0)] + PARTS[3:]
        with self.assertRaises(G.GptError):
            G.read_gpt(reader(make_disk(bad)), DISK_SECTORS * SEC)

    def test_two_active_slots_refuse(self):
        bad = [("boot_a", 100, 199, A_ACTIVE)] + PARTS[1:]
        g = G.read_gpt(reader(make_disk(bad)), DISK_SECTORS * SEC)
        with self.assertRaises(G.GptError):
            G.boot_control(g)

    def test_layout_must_be_exact(self):
        g = G.read_gpt(reader(make_disk(PARTS)), DISK_SECTORS * SEC)
        lay = {"disk_bytes": DISK_SECTORS * SEC,
               "partitions": {n: [f * SEC, (l - f + 1) * SEC] for n, f, l, _ in PARTS}}
        G.check_layout(g, lay)
        lay["partitions"]["super"][0] += SEC
        with self.assertRaises(G.GptError):
            G.check_layout(g, lay)
        del lay["partitions"]["super"]
        with self.assertRaises(G.GptError):
            G.check_layout(g, lay)

    def test_classify_every_entry_exactly_once(self):
        g = G.read_gpt(reader(make_disk(PARTS)), DISK_SECTORS * SEC)
        cls = {"written": ["super", "misc", "userdata"], "retained_identity": ["boot<s>"],
               "preserved_inactive": ["boot<o>"]}
        out = G.classify(g, "_b", cls)
        self.assertEqual(out["boot_a"], "preserved_inactive")
        with self.assertRaises(G.GptError):
            G.classify(g, "_b", {"written": ["super", "misc"], "retained_identity": ["boot<s>"],
                                 "preserved_inactive": ["boot<o>"]})
        with self.assertRaises(G.GptError):
            G.classify(g, "_b", dict(cls, unit_unique=["misc"]))


def misc(cmd=b"", recovery=b"", vab=None, challenge=b""):
    m = bytearray(1 << 20)
    m[0:len(cmd)] = cmd
    m[64:64 + len(recovery)] = recovery
    if vab:
        m[S.VAB_OFFSET:S.VAB_OFFSET + len(vab)] = vab
    m[S.CHALLENGE_OFFSET:S.CHALLENGE_OFFSET + len(challenge)] = challenge
    return bytes(m)


VAB_IDLE_431 = bytes.fromhex("02b00a74560001")   # read from the 4.3.1 device on 2026-12-01


class Fs:
    def __init__(self, tree, clean=True):
        self.tree, self.clean = tree, clean

    def listdir(self, p):
        if p not in self.tree or not isinstance(self.tree[p], list):
            raise FileNotFoundError(p)
        return self.tree[p]

    def read(self, p):
        return self.tree[p]

    def exists(self, p):
        return p in self.tree


class State(unittest.TestCase):
    def test_real_431_misc_is_idle_with_harmless_bcb(self):
        st = S.decode_misc(misc(b"bootonce-bootloader", vab=VAB_IDLE_431))
        self.assertEqual(st["vab"]["merge_status"], "none")
        self.assertIsNone(S.bcb_verdict(st, ["bootonce-bootloader"]))
        self.assertIsNone(S.vab_verdict(st, [[2, "none"]]))
        self.assertTrue(st["challenge_range_zero"])

    def test_recovery_command_refuses(self):
        st = S.decode_misc(misc(b"boot-recovery", b"recovery\n--wipe_data\n"))
        self.assertIsNotNone(S.bcb_verdict(st, ["bootonce-bootloader"]))

    def test_harmless_value_with_recovery_args_refuses(self):
        st = S.decode_misc(misc(b"bootonce-bootloader", b"--wipe_data"))
        self.assertIsNotNone(S.bcb_verdict(st, ["bootonce-bootloader"]))

    def test_merging_refuses(self):
        st = S.decode_misc(misc(vab=bytes.fromhex("02b00a74560300")))
        self.assertIn("not finished", S.vab_verdict(st, [[2, "none"]]))

    def test_ota_idle_shape_and_refusals(self):
        idle = Fs({"/ota": ["state", "snapshots"], "/ota/state": b"", "/ota/snapshots": []})
        self.assertIsNone(S.ota_verdict(idle))
        self.assertIsNotNone(S.ota_verdict(Fs(idle.tree, clean=False)))
        self.assertIsNotNone(S.ota_verdict(Fs({"/ota": ["state", "snapshots"], "/ota/state": b"",
                                               "/ota/snapshots": ["system_b"]})))
        self.assertIsNotNone(S.ota_verdict(Fs({"/ota": ["state", "snapshots", "snapshot-boot"],
                                               "/ota/state": b"", "/ota/snapshots": []})))
        self.assertIsNotNone(S.ota_verdict(Fs({"/ota": ["state", "mystery"], "/ota/state": b""})))
        self.assertIsNotNone(S.ota_verdict(Fs({"/ota": ["state"], "/ota/state": b"\x08\x03"})))

    def test_guard_states(self):
        self.assertIsNone(S.guard_verdict(Fs({})))
        self.assertIsNone(S.guard_verdict(Fs({"/bookedos": ["log", "last-check"]})))
        pending = Fs({"/bookedos": ["pending", "starts", "rollback-lp.bin", "rollback-lp.env"]})
        self.assertIn("not finished", S.guard_verdict(pending))
        orphan = Fs({"/bookedos": ["rollback-lp.bin"]})
        self.assertIn("earlier backup", S.guard_verdict(orphan))
        good = Fs({"/bookedos": ["rolled-back"], "/bookedos/rolled-back": b"kind=system\nbuild=7\nstarts=3\nreason=health\n"})
        self.assertIsNone(S.guard_verdict(good))
        bad = Fs({"/bookedos": ["rolled-back"], "/bookedos/rolled-back": b"kind=system\n"})
        self.assertIsNotNone(S.guard_verdict(bad))
        self.assertIsNotNone(S.guard_verdict(Fs({"/bookedos": ["capture"]})))



class Dsu(unittest.TestCase):
    def test_leftover_active_marker_is_harmless(self):
        self.assertIsNone(S.dsu_verdict(Fs({"/gsi/dsu": ["active", "lp_names", "avb"], "/gsi/dsu/active": b"dsu"})))

    def test_install_status_set_refuses(self):
        fs = Fs({"/gsi/dsu": ["active", "install_status"], "/gsi/dsu/install_status": b"ok"})
        self.assertIsNotNone(S.dsu_verdict(fs))
        fs.tree["/gsi/dsu/install_status"] = b"disabled"
        self.assertIsNone(S.dsu_verdict(fs))


if __name__ == "__main__":
    unittest.main()
