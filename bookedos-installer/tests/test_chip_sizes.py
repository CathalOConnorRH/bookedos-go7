# SPDX-License-Identifier: AGPL-3.0-only
"""Installer 3.7: a Go 7 whose storage chip is a little smaller or larger than the unit the profile was made on is
installed (2026-12-03, a user's SCA64G: 122,126,336 sectors against the profile's 122,142,720; all 80 partitions the
same except userdata, 8 MiB shorter, ending the same 33 sectors before the disk's end), while any other difference
still refuses. Backups accept btrfs and XFS, and the backup drive is checked before the tablet is asked for."""
import base64
import inspect
import json
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE))
import anyfw  # noqa: E402
import gptcheck  # noqa: E402
import txlog  # noqa: E402

PROFILE = HERE / "payload" / "bookedos-image" / "go7-profile.json"
THEIRS = 122_126_336 * 512
THEIR_USERDATA = 52_839_693_824


def gpt_of(layout_parts: dict, disk: int) -> dict:
    return {"disk_bytes": disk, "by_name": {n: {"offset": o, "size": s} for n, (o, s) in layout_parts.items()}}


class Layout(unittest.TestCase):
    LAYOUT = {"disk_bytes": 1 << 32, "partitions": {"boot": [1 << 20, 1 << 24], "super": [1 << 25, 1 << 30],
                                                     "userdata": [(1 << 30) + (1 << 25), (1 << 32) - (1 << 30) - (1 << 25) - 16896]}}

    def resized(self, delta, userdata_delta=None, **moved):
        parts = {n: list(v) for n, v in self.LAYOUT["partitions"].items()}
        parts["userdata"][1] += delta if userdata_delta is None else userdata_delta
        for n, off in moved.items():
            parts[n][0] = off
        return gpt_of(parts, self.LAYOUT["disk_bytes"] + delta)

    def test_the_same_disk_passes(self):
        gptcheck.check_layout(gpt_of(self.LAYOUT["partitions"], self.LAYOUT["disk_bytes"]), self.LAYOUT)

    def test_a_smaller_chip_with_userdata_to_match_passes(self):
        gptcheck.check_layout(self.resized(-(8 << 20)), self.LAYOUT)
        gptcheck.check_layout(self.resized(+(8 << 20)), self.LAYOUT)

    def test_userdata_that_does_not_end_where_the_disk_does_refuses(self):
        with self.assertRaises(gptcheck.GptError):
            gptcheck.check_layout(self.resized(-(8 << 20), userdata_delta=-(16 << 20)), self.LAYOUT)

    def test_another_partition_moved_still_refuses(self):
        with self.assertRaises(gptcheck.GptError):
            gptcheck.check_layout(self.resized(-(8 << 20), boot=2 << 20), self.LAYOUT)

    def test_a_much_different_disk_refuses(self):
        with self.assertRaises(gptcheck.GptError):
            gptcheck.check_layout(self.resized(-(2 << 30)), self.LAYOUT)

    @unittest.skipUnless(PROFILE.exists(), "no staged profile")
    def test_the_reporters_real_table_passes_the_real_profile(self):
        raw = json.loads(PROFILE.read_text())["profile"]
        prof = json.loads(raw) if raw.lstrip().startswith("{") else json.loads(base64.b64decode(raw))
        layout = prof["layout"]
        parts = {n: list(v) for n, v in layout["partitions"].items()}
        parts["userdata"][1] = THEIR_USERDATA
        gptcheck.check_layout(gpt_of(parts, THEIRS), layout)


class InstallPath(unittest.TestCase):
    def test_install_asks_the_device_for_its_size(self):
        src = inspect.getsource(anyfw.Install._run)
        self.assertIn("disk = self.s.disk", src)
        self.assertNotIn('prof["layout"]["disk_bytes"]', src)

    def test_a_table_error_is_a_message_not_a_traceback(self):
        self.assertIn("gptcheck.GptError", inspect.getsource(anyfw.Install.run))
        self.assertIn("gptcheck.GptError", inspect.getsource(anyfw.BackupJob.run))

    def test_storage_is_checked_before_the_tablet_is_asked_for(self):
        for fn in (anyfw.Install._run, anyfw.BackupJob.run):
            src = inspect.getsource(fn)
            self.assertLess(src.index("storage_ready("), src.index("self.edl.wait()"), fn.__qualname__)


class Storage(unittest.TestCase):
    def test_btrfs_and_xfs_are_accepted(self):
        self.assertTrue({"btrfs", "xfs", "ext4", "apfs", "ntfs"} <= txlog.QUALIFIED)
        self.assertNotIn("vfat", txlog.QUALIFIED)

    def test_too_little_room_stops_before_connecting(self):
        saved = (anyfw.free_space, txlog.volume_kind)
        anyfw.free_space = lambda p: 30 << 30
        txlog.volume_kind = lambda p: "btrfs"
        try:
            with tempfile.TemporaryDirectory() as td, self.assertRaises(anyfw.Stop) as c:
                anyfw.storage_ready(Path(td) / "backups")
            self.assertIn("GB free", str(c.exception))
        finally:
            anyfw.free_space, txlog.volume_kind = saved

    def test_a_fat_drive_stops_before_connecting(self):
        saved = (anyfw.free_space, txlog.volume_kind)
        anyfw.free_space = lambda p: 500 << 30
        txlog.volume_kind = lambda p: "vfat"
        try:
            with tempfile.TemporaryDirectory() as td, self.assertRaises(txlog.DurabilityError):
                anyfw.storage_ready(Path(td))
        finally:
            anyfw.free_space, txlog.volume_kind = saved


if __name__ == "__main__":
    unittest.main()
