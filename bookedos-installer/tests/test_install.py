# SPDX-License-Identifier: AGPL-3.0-only
"""install.Writer on a pretend device: write order, read-back, logged intents, erase verification, misc
composition, and the final verification catching a changed protected partition (fast, shipped)."""
import hashlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import MagicMock, patch

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))
import devstate as D  # noqa: E402
import color7 as C  # noqa: E402
import gptcheck as G  # noqa: E402
import install as I  # noqa: E402
import txlog as T  # noqa: E402
from test_gpt_state import PARTS, make_disk, DISK_SECTORS, SEC, reader  # noqa: E402


class Dev:
    def __init__(self, disk, bad_write_at=None):
        self.disk, self.bad, self.ops, self.lost = disk, bad_write_at, 0, False

    def read(self, off, n):
        return bytes(self.disk[off:off + n])

    def program(self, off, data):
        self.disk[off:off + len(data)] = data
        if self.bad is not None and off <= self.bad < off + len(data):
            self.disk[self.bad] ^= 1

    def erase(self, off, n, progress=lambda *_: None):
        self.disk[off:off + n] = b"\0" * n


class FakePlan:
    active_slot = 0

    def __init__(self):
        self.sources = {}

    def writes(self):
        return [(4096, 8192, "x"), (0, 512, "lp-head")]

    def extents(self, name):
        return [(4096, 8192)]

    def bytes_at(self, name, off, n):
        return bytes([7]) * n if name == "x" else bytes([9]) * n


class Color7Boot(unittest.TestCase):
    def test_android17_upgrade_requires_the_diagnostic_boot(self):
        diagnostic = b"d" * 512
        diagnostic_sha = hashlib.sha256(diagnostic).hexdigest()
        partition = {"offset": 512, "size": 512}
        with patch.object(C, "ANDROID17_BOOT_SHA", diagnostic_sha):
            self.assertEqual(
                C.check_live_boot(Dev(bytearray(512) + diagnostic), partition, "", False,
                                  android17_upgrade=True),
                diagnostic_sha,
            )
            with self.assertRaisesRegex(ValueError, "requires the verified Color 7 diagnostic boot_a"):
                C.check_live_boot(Dev(bytearray(1024)), partition, "", False, android17_upgrade=True)

    def test_trial_requires_clean_boot_and_restore_preserves_either_known_image(self):
        clean, captured = b"a" * 512, b"b" * 512
        clean_sha = hashlib.sha256(clean).hexdigest()
        captured_sha = hashlib.sha256(captured).hexdigest()
        partition = {"offset": 512, "size": 512}
        clean_device = Dev(bytearray(512) + clean)
        captured_device = Dev(bytearray(512) + captured)
        unknown_device = Dev(bytearray(1024))
        with patch.object(C, "STOCK_BOOT_SHA", clean_sha):
            self.assertEqual(C.check_live_boot(clean_device, partition, captured_sha, False), clean_sha)
            self.assertEqual(C.check_live_boot(clean_device, partition, captured_sha, True), clean_sha)
            self.assertEqual(C.check_live_boot(captured_device, partition, captured_sha, True), captured_sha)
            with self.assertRaisesRegex(ValueError, "requires the unmodified BOOX"):
                C.check_live_boot(captured_device, partition, captured_sha, False)
            for restoring in (False, True):
                with self.assertRaises(ValueError):
                    C.check_live_boot(unknown_device, partition, captured_sha, restoring)


class Color7FreshInstall(unittest.TestCase):
    def test_android17_install_saves_stock_boot_and_restore_replaces_diagnostic_boot(self):
        clean = b"c" * 512
        diagnostic = b"d" * 512
        stock_super = b"s" * 512
        android_super = b"a" * 512
        vbmeta = b"v" * 512
        metadata = b"m" * 512
        misc = b"q" * 512
        digest = lambda data: hashlib.sha256(data).hexdigest()
        with tempfile.TemporaryDirectory() as work:
            backup = Path(work) / "backup"
            stock = backup / "first"
            package = Path(work) / "package"
            stock.mkdir(parents=True)
            package.mkdir()
            (package / "super.img").write_bytes(android_super)
            originals = {"super": stock_super, "vbmeta_a": vbmeta, "metadata": metadata, "misc": misc}
            for name, data in originals.items():
                (stock / f"{name}.img").write_bytes(data)
            (backup / "verified-manifest.json").write_text(json.dumps({
                "images": {f"{name}.img": {"sha256": digest(data)} for name, data in originals.items()},
            }))
            gpt = {"by_name": {name: {"size": 512, "offset": 512}
                               for name in (*originals, "boot_a", "userdata")}}
            support = {"vbmeta": vbmeta, "metadata": metadata, "boot_a": diagnostic}
            connection = Dev(bytearray(512) + clean)
            writer = MagicMock()
            with patch.multiple(C, SUPER_SIZE=512, HEAD_SIZE=512, BOOT_SIZE=512, STOCK_BOOT_SHA=digest(clean),
                                ANDROID17_BOOT_SHA=digest(diagnostic),
                                SUPPORT={"vbmeta": (512, digest(vbmeta)), "metadata": (512, digest(metadata))}), \
                    patch.object(C, "package_pin", return_value=(None, C.ANDROID17_SYSTEM_SHA, digest(android_super), None)), \
                    patch.object(C.install, "Writer", return_value=writer):
                C.write_trial(connection, gpt, backup, package, support, {"boot_a": digest(clean)},
                              False, lambda _: None)
                self.assertEqual((backup / C.STOCK_BOOT_RECOVERY_FILE).read_bytes(), clean)
                writer.write_partition.assert_any_call("boot_a", diagnostic)
                writer.verify_protected.assert_called_once_with({
                    "boot_a": digest(diagnostic), "super": digest(android_super),
                    "vbmeta_a": digest(vbmeta), "metadata": digest(metadata),
                })
                self.assertFalse((backup / "color7-write-incomplete").exists())

                writer.reset_mock()
                def interrupt_boot(name, _data):
                    if name == "boot_a":
                        raise OSError("interrupted boot write")

                writer.write_partition.side_effect = interrupt_boot
                with self.assertRaisesRegex(OSError, "interrupted"):
                    C.write_trial(connection, gpt, backup, package, support, {},
                                  False, lambda _: None)
                self.assertEqual((backup / "color7-write-incomplete").read_bytes(), b"install-android17\n")
                with self.assertRaises(ValueError):
                    C.check_live_boot(Dev(bytearray(1024)), gpt["by_name"]["boot_a"], "", True,
                                      android17_recovery=True)
                C.check_live_boot(Dev(bytearray(1024)), gpt["by_name"]["boot_a"], "", True,
                                  android17_recovery=True, interrupted_boot_write=True)

                writer.reset_mock(side_effect=True)
                C.write_trial(connection, gpt, backup, None, {}, {"boot_a": digest(diagnostic)},
                              True, lambda _: None)
                writer.write_partition.assert_any_call("boot_a", clean)
                self.assertEqual(writer.verify_protected.call_args.args[0]["boot_a"], digest(clean))
                self.assertFalse((backup / "color7-write-incomplete").exists())


class Color7LayoutUpgrade(unittest.TestCase):
    def test_expanded_system_keeps_userdata_and_publishes_header_last(self):
        size = 512
        base = size
        old_head, new_head = b"h" * size, b"H" * size
        system, expanded, vendor = b"s" * size, b"S" * (2 * size), b"v" * size
        userdata = b"u" * size
        live = {"system_a": [(size, size)], "vendor_a": [(2 * size, size)]}
        candidate = {"system_a": [(size, len(expanded))], "vendor_a": [(3 * size, size)]}
        digest = lambda data: hashlib.sha256(data).hexdigest()
        logical = {"system_a": {"sha256": digest(expanded)}, "vendor_a": {"sha256": digest(vendor)}}
        gpt = {"by_name": {"super": {"offset": base, "size": 4 * size}}}

        with tempfile.TemporaryDirectory() as work, \
                patch.multiple(C, HEAD_SIZE=size, LOGICAL=set(live)), \
                patch.object(C.lpmeta, "extents_of", side_effect=lambda layout, slot, name: layout[name]), \
                patch.object(I.Writer, "verify_gpt"):
            backup = Path(work)
            dev = Dev(bytearray(bytes(base) + old_head + system + vendor + bytes(size) + userdata))
            with self.assertRaisesRegex(ValueError, "installed system_a"):
                C.upgrade_super_layout(dev, gpt, backup, io.BytesIO(new_head + expanded + vendor),
                                       live, old_head, candidate, new_head, logical, {"unknown"}, lambda _: None)
            self.assertEqual(dev.read(base, size), old_head)
            self.assertFalse((backup / "color7-write-incomplete").exists())

            C.upgrade_super_layout(dev, gpt, backup, io.BytesIO(new_head + expanded + vendor),
                                   live, old_head, candidate, new_head, logical, {digest(system)}, lambda _: None)
            self.assertEqual(dev.read(base, 4 * size), new_head + expanded + vendor)
            self.assertEqual(dev.read(base + 4 * size, size), userdata)
            self.assertFalse((backup / "color7-write-incomplete").exists())
            entries = [json.loads(line) for line in next(backup.glob("*.log")).read_text().splitlines()]
            self.assertEqual([entry["what"] for entry in entries if entry["phase"] == "intent"],
                             ["system_a@0", "vendor_a@0", "super metadata"])


class Writer(unittest.TestCase):
    def setUp(self):
        self.disk = make_disk(PARTS)
        self.gpt = G.read_gpt(reader(self.disk), DISK_SECTORS * SEC)
        self.log = T.Log(Path(tempfile.mkdtemp()) / "tx.log")

    def test_super_writes_payload_then_head_and_logs(self):
        w = I.Writer(Dev(self.disk), self.gpt, FakePlan(), self.log, "_b")
        w.write_super()
        base = self.gpt["by_name"]["super"]["offset"]
        self.assertEqual(self.disk[base + 4096:base + 4096 + 8192], bytes([7]) * 8192)
        self.assertEqual(self.disk[base:base + 512], bytes([9]) * 512)
        recs = T.Log.load(self.log.path)
        self.assertEqual([r["what"] for r in recs if r["phase"] == "intent"], ["x@0", "lp-head@0"])
        self.assertEqual(set(T.Log.state(recs).values()), {"verified"})

    def test_full_partition_file_publishes_super_header_last(self):
        w = I.Writer(Dev(self.disk), self.gpt, None, self.log, "_a")
        entry = self.gpt["by_name"]["super"]
        data = b"\x01" * 512 + b"\x02" * (entry["size"] - 512)
        w.write_partition_file("super", io.BytesIO(data), header_bytes=512)
        self.assertEqual(self.disk[entry["offset"]:entry["offset"] + entry["size"]], data)
        records = T.Log.load(self.log.path)
        self.assertEqual([r["what"] for r in records if r["phase"] == "intent"], ["super@512", "super@0"])

    def test_full_partition_file_rejects_wrong_size_without_writing(self):
        w = I.Writer(Dev(self.disk), self.gpt, None, self.log, "_a")
        with self.assertRaises(I.InstallError):
            w.write_partition_file("super", io.BytesIO(b"\x01" * 512), header_bytes=512)
        self.assertEqual(T.Log.load(self.log.path), [])

    def test_bad_readback_stops_with_intent_only(self):
        base = self.gpt["by_name"]["super"]["offset"]
        w = I.Writer(Dev(self.disk, bad_write_at=base + 5000), self.gpt, FakePlan(), self.log, "_b")
        with self.assertRaises(I.InstallError):
            w.write_super()
        self.assertEqual(T.Log.state(T.Log.load(self.log.path)), {1: "intent"})

    def test_erase_verified(self):
        w = I.Writer(Dev(self.disk), self.gpt, FakePlan(), self.log, "_b")
        e = self.gpt["by_name"]["userdata"]
        self.disk[e["offset"]:e["offset"] + 100] = b"x" * 100
        w.erase_verified("userdata")
        self.assertFalse(any(self.disk[e["offset"]:e["offset"] + e["size"]]))

    def test_misc_composition(self):
        cap = bytearray(1 << 20)
        cap[0:19] = b"bootonce-bootloader"
        cap[D.VAB_OFFSET:D.VAB_OFFSET + 7] = bytes.fromhex("02b00a74560301")   # merging, source slot 1
        out = I.compose_misc(bytes(cap), b"N" * 16, "2026120101", "_b")
        st = D.decode_misc(out)
        self.assertEqual(st["vab"]["merge_status"], "none")
        self.assertEqual(st["vab"]["source_slot"], 1)
        self.assertEqual(st["bcb_command"], "bootonce-bootloader")
        self.assertFalse(st["challenge_range_zero"])
        blk = out[D.CHALLENGE_OFFSET:D.CHALLENGE_OFFSET + 8]
        self.assertEqual(blk, I.CHALLENGE_MAGIC)

    def test_verify_protected_and_gpt(self):
        import hashlib
        w = I.Writer(Dev(self.disk), self.gpt, FakePlan(), self.log, "_b")
        e = self.gpt["by_name"]["boot_a"]
        want = hashlib.sha256(bytes(self.disk[e["offset"]:e["offset"] + e["size"]])).hexdigest()
        w.verify_gpt()
        w.verify_protected({"boot_a": want})
        self.disk[e["offset"] + 10] ^= 1
        with self.assertRaises(I.InstallError):
            w.verify_protected({"boot_a": want})

class FirstStart(unittest.TestCase):
    N = bytes(range(16))

    def test_codes_match_the_device(self):
        # the same vector as apps/updater core InstallCheckTest.kt
        self.assertEqual(I.answer_code(self.N, "2026120201", "_b", True), "211409")
        self.assertEqual(I.answer_code(self.N, "2026120201", "_b", False), "497357")
        self.assertEqual(I.check_code("211 409", self.N, "2026120201", "_b"), "healthy")
        self.assertEqual(I.check_code("497357", self.N, "2026120201", "_b"), "started")
        self.assertIsNone(I.check_code("123456", self.N, "2026120201", "_b"))

    def test_answer_read_back(self):
        import hashlib
        region = bytearray(4096)
        region[:len(I.challenge_block(self.N, "2026120201", "_b"))] = I.challenge_block(self.N, "2026120201", "_b")
        self.assertIsNone(I.read_answer(bytes(region), self.N))
        body = (b"BKOSRES1" + self.N + b"2026120201".ljust(64, b"\0") + b"_b\0\0" + b"\x01" + b"211409")
        region[0x800:0x800 + len(body) + 32] = body + hashlib.sha256(body).digest()
        got = I.read_answer(bytes(region), self.N)
        self.assertEqual(got, {"build": "2026120201", "suffix": "_b", "healthy": True, "code": "211409"})
        self.assertIsNone(I.read_answer(bytes(region), b"x" * 16))


if __name__ == "__main__":
    unittest.main()
