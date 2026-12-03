# SPDX-License-Identifier: AGPL-3.0-only
"""takecapture on a pretend session over a small synthetic disk (fast, shipped)."""
import os
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))
import takecapture as C  # noqa: E402
from test_gpt_state import PARTS, make_disk, DISK_SECTORS, SEC  # noqa: E402


class FakeSession:
    def __init__(self, disk, flaky_at=None):
        self.disk, self.ops, self.lost, self.first_mode = disk, 0, False, "sahara"
        self.unit, self.loader_sha, self.flaky_at, self.reads = "214:1", "ab", flaky_at, 0

    def read(self, off, n):
        self.ops += 1
        self.reads += 1
        d = bytearray(self.disk[off:off + n])
        if self.flaky_at is not None and off <= self.flaky_at < off + n and self.reads % 2 == 0:
            d[self.flaky_at - off] ^= 0xFF      # the second read of that area differs
        return bytes(d)


class TakeCapture(unittest.TestCase):
    def setUp(self):
        self.d = Path(tempfile.mkdtemp()) / "cap"
        self.disk = make_disk(PARTS)
        self.disk[60000:60010] = b"0123456789"

    def test_capture_reopens_and_matches(self):
        s = FakeSession(self.disk)
        C.take(s, self.d, DISK_SECTORS * SEC, "test", chunk=1 << 19)
        m = C.reopen_check(self.d)
        self.assertEqual(m["capture"]["coherence"], 2)
        self.assertTrue(m["capture"]["sahara_witnessed"])
        self.assertEqual(m["active_slot"], "b")
        self.assertFalse((self.d / C.MARKER).exists())
        sys.path.insert(0, str(HERE.parent))
        import capture
        cap = capture.Capture(self.d)
        self.assertEqual(cap.read(60000, 10), b"0123456789")

    def test_disagreeing_reads_refuse(self):
        with self.assertRaises(C.CaptureError):
            C.take(FakeSession(self.disk, flaky_at=70000), self.d, DISK_SECTORS * SEC, "test", chunk=1 << 19)
        self.assertTrue((self.d / C.MARKER).exists())

    def test_tampered_or_linked_part_refuses(self):
        C.take(FakeSession(self.disk), self.d, DISK_SECTORS * SEC, "test", chunk=1 << 19)
        part = self.d / "disk.001.img.gz"
        data = part.read_bytes()
        part.write_bytes(data[:-5] + b"xxxxx")
        with self.assertRaises(C.CaptureError):
            C.reopen_check(self.d)
        part.write_bytes(data)
        C.reopen_check(self.d)
        if hasattr(os, "symlink"):
            other = Path(tempfile.mkdtemp()) / "p"
            other.write_bytes(data)
            part.unlink()
            os.symlink(other, part)
            with self.assertRaises(Exception):
                C.reopen_check(self.d)

    def test_existing_folder_refuses(self):
        self.d.mkdir(parents=True)
        (self.d / "x").write_text("x")
        with self.assertRaises(C.CaptureError):
            C.take(FakeSession(self.disk), self.d, DISK_SECTORS * SEC, "test", chunk=1 << 19)


if __name__ == "__main__":
    unittest.main()
