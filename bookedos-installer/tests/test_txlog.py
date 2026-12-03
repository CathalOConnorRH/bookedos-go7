# SPDX-License-Identifier: AGPL-3.0-only
"""txlog: durable publish, folder creation, binding checks, the log's torn-line rule (fast, shipped)."""
import os
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import txlog as T  # noqa: E402


class Txlog(unittest.TestCase):
    def setUp(self):
        self.d = Path(tempfile.mkdtemp())

    def test_publish_and_make_dir(self):
        sub = T.make_dir(self.d / "a" / "b")
        T.publish(sub / "manifest.json", b"{}")
        self.assertEqual((sub / "manifest.json").read_bytes(), b"{}")
        self.assertFalse((sub / "manifest.json.tmp").exists())
        T.publish(sub / "manifest.json", b"{\"v\":2}")
        self.assertEqual((sub / "manifest.json").read_bytes(), b"{\"v\":2}")

    def test_volume_kind_names_something(self):
        self.assertIsInstance(T.volume_kind(self.d), str)

    def test_bound_files(self):
        (self.d / "part.000").write_bytes(b"x")
        T.check_bound(self.d, ["part.000"])
        if hasattr(os, "symlink"):
            other = Path(tempfile.mkdtemp()) / "elsewhere"
            other.write_bytes(b"y")
            try:
                os.symlink(other, self.d / "part.001")
            except OSError:
                self.skipTest("no symlinks here")
            with self.assertRaises(T.DurabilityError):
                T.check_bound(self.d, ["part.000", "part.001"])
        with self.assertRaises(T.DurabilityError):
            T.check_bound(self.d, ["../x"])

    def test_log_and_torn_line(self):
        p = self.d / "tx.log"
        log = T.Log(p)
        log.add(op=1, phase="intent", what="super")
        log.add(op=1, phase="verified")
        log.add(op=2, phase="intent", what="vbmeta")
        log.close()
        with open(p, "ab") as f:
            f.write(b'{"op":2,"phase":"verif')       # cut off mid-line by a power loss
        recs = T.Log.load(p)
        self.assertEqual(len(recs), 3)
        self.assertEqual(T.Log.state(recs), {1: "verified", 2: "intent"})


if __name__ == "__main__":
    unittest.main()
