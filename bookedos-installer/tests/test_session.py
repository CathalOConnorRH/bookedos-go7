# SPDX-License-Identifier: AGPL-3.0-only
"""session.parse_storage_info: the shapes edlclient's cmd_getstorageinfo returns (fast, shipped)."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import session as S  # noqa: E402

LINE = 'INFO: {"storage_info": {"total_blocks":122142720, "manufacturer_id":214, "serial_num":135792468}}'


class StorageInfo(unittest.TestCase):
    def test_tuple_from_the_tool(self):
        si = S.parse_storage_info((LINE, object()))
        self.assertEqual((si["manufacturer_id"], si["serial_num"]), (214, 135792468))

    def test_nothing_usable(self):
        for ret in (None, (None, object()), "INFO: no", 'INFO: {"storage_info": ', ()):
            self.assertEqual(S.parse_storage_info(ret), {})


class SectorReader(unittest.TestCase):
    def test_unaligned_ranges_through_whole_sectors(self):
        import admit
        disk = bytes(range(256)) * 64
        calls = []

        def read(off, n):
            calls.append((off, n))
            self.assertEqual((off % 512, n % 512), (0, 0))
            return disk[off:off + n]
        r = admit.sector_reader(read)
        for off, n in ((0, 1), (511, 2), (1000, 3000), (4096, 512), (5, 0)):
            self.assertEqual(r(off, n), disk[off:off + n])

    def test_cache_turns_small_reads_into_few_blocks_and_stops_at_the_end(self):
        import admit
        disk = bytes((i * 7) & 255 for i in range(3 * 8192 + 1024))
        calls = []

        def read(off, n):
            calls.append((off, n))
            self.assertEqual((off % 512, n % 512), (0, 0))
            self.assertLessEqual(off + n, len(disk))
            return disk[off:off + n]
        r = admit.sector_reader(read, block=8192, keep=2, limit=len(disk))
        for off in range(0, len(disk) - 100, 100):
            self.assertEqual(r(off, 100), disk[off:off + 100])
        self.assertEqual(len(calls), 4)                    # every block once, the last one short
        self.assertEqual(r(len(disk) - 10, 10), disk[-10:])
        self.assertEqual(r(0, 20000), disk[:20000])        # large reads go straight through


if __name__ == "__main__":
    unittest.main()
