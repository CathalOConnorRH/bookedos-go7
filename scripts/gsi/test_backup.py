#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
Guard tests for scripts/gsi/backup.py. Touches no device and no real backup.

    python3 scripts/gsi/test_backup.py

Every test works on throwaway directories under a temp dir, except the one that
points backup.py at the real backups/ directory, which is the exact run the
guard exists to stop. That test asserts the run is refused AND that
backups/boot_a.img is byte-identical afterwards.
"""
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import backup as b
import gsikit as k


def write_kit_backup(d, names=("misc",)):
    """Make d look like a directory this kit itself produced."""
    parts = {}
    for n in names:
        size = dict((nm, sz) for nm, _, sz in k.PARTITIONS)[n]
        path = os.path.join(d, f"{n}.img")
        with open(path, "wb") as f:
            f.write(b"\0" * min(size, 4096))
        parts[n] = {"size": size, "sha256": k.sha(path), "block_device": "test"}
    with open(os.path.join(d, k.MANIFEST_NAME), "w") as f:
        json.dump({"partitions": parts}, f)
    return parts


class DestinationGuard(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="gsi-backup-test-")
        self.addCleanup(shutil.rmtree, self.tmp, True)

    def test_refuses_the_stock_backups_directory(self):
        self.assertTrue(os.path.exists(b.STOCK_BOOT),
                        "this test needs the real backups/boot_a.img")
        self.assertFalse(b.check_destination(b.STOCK_DIR))

    def test_refuses_a_parent_of_the_stock_backups_directory(self):
        self.assertFalse(b.check_destination(k.BASE))

    def test_refuses_a_trailing_slash_spelling_of_the_stock_directory(self):
        self.assertFalse(b.check_destination(b.STOCK_DIR + "/"))

    def test_refuses_a_relative_spelling_of_the_stock_directory(self):
        rel = os.path.join(k.BASE, "scripts", "..", "backups")
        self.assertFalse(b.check_destination(rel))

    def test_refuses_a_directory_holding_foreign_files(self):
        d = os.path.join(self.tmp, "foreign")
        os.makedirs(d)
        open(os.path.join(d, "someone_elses.img"), "wb").close()
        self.assertFalse(b.check_destination(d))

    def test_refuses_a_path_that_is_a_file(self):
        p = os.path.join(self.tmp, "afile")
        open(p, "wb").close()
        self.assertFalse(b.check_destination(p))

    def test_accepts_a_directory_that_does_not_exist_yet(self):
        self.assertTrue(b.check_destination(os.path.join(self.tmp, "new")))

    def test_accepts_an_empty_directory(self):
        d = os.path.join(self.tmp, "empty")
        os.makedirs(d)
        self.assertTrue(b.check_destination(d))

    def test_accepts_an_earlier_backup_from_this_kit(self):
        d = os.path.join(self.tmp, "prior")
        os.makedirs(d)
        write_kit_backup(d, names=("misc", "vbmeta_a"))
        open(os.path.join(d, ".verify.tmp"), "wb").close()
        self.assertTrue(b.check_destination(d))

    def test_accepts_a_partial_run_of_this_kit_with_no_manifest_yet(self):
        d = os.path.join(self.tmp, "partial")
        os.makedirs(d)
        open(os.path.join(d, "boot_a.img"), "wb").close()
        self.assertTrue(b.check_destination(d))

    def test_manifest_from_this_kit_widens_the_allowed_names(self):
        d = os.path.join(self.tmp, "widened")
        os.makedirs(d)
        open(os.path.join(d, "someday_partition.img"), "wb").close()
        self.assertFalse(b.check_destination(d))
        with open(os.path.join(d, k.MANIFEST_NAME), "w") as f:
            json.dump({"partitions": {"someday_partition": {"size": 1}}}, f)
        self.assertTrue(b.check_destination(d))


class ReassuranceMessage(unittest.TestCase):
    """The 'not touched by this script' line must depend on the destination."""

    def run_preflight(self, dest):
        out = subprocess.run(
            [sys.executable, os.path.join(HERE, "backup.py"),
             "--dry-run", "--backup-dir", dest],
            capture_output=True, text=True, timeout=300)
        return out.returncode, out.stdout + out.stderr

    def test_stock_directory_is_refused_and_not_called_safe(self):
        before = k.sha(b.STOCK_BOOT)
        rc, text = self.run_preflight(b.STOCK_DIR)
        self.assertEqual(rc, 1, text)
        self.assertIn("refusing to use", text)
        self.assertNotIn("is not touched by this script", text)
        self.assertIn("PREFLIGHT FAILED", text)
        self.assertEqual(k.sha(b.STOCK_BOOT), before,
                         "backups/boot_a.img changed during a refused dry run")

    def test_default_destination_still_passes_and_says_stock_is_safe(self):
        rc, text = self.run_preflight(k.BACKUP)
        self.assertEqual(rc, 0, text)
        self.assertIn("is not touched by this script", text)
        self.assertIn("PREFLIGHT PASSED", text)
        self.assertFalse(os.path.exists(k.BACKUP),
                         "a dry run must not create the backup directory")


if __name__ == "__main__":
    unittest.main(verbosity=2)
