# SPDX-License-Identifier: AGPL-3.0-only
"""ext4ro against small images in tests/fixtures/, whose expected values come from debugfs and dumpe2fs (see
fixtures/manifest.json; the images are made by tools/installer-fw-tests/make_ext4_fixtures.py in the pinned
boox-tools:1 container, e2fsprogs 1.47.0):

  modern   1 KiB blocks, 4 groups, 64bit, metadata_csum (+ csum seed), inline_data, extents, flex_bg, journal; an
           htree directory, inline directories, fast/inline/relative/absolute symlinks, holes, unwritten extents,
           a depth-1 extent tree
  dirty    modern with an unreplayed journal transaction (needs_recovery)
  ext2     block maps: direct, single, double and triple indirect, with holes
  shared   Android-style (e2fsdroid -s): shared_blocks, two files on the same blocks

Run from the installer folder:

    python3 -m unittest discover -s tests -v
"""
import gzip
import hashlib
import json
import stat
import struct
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE))
import ext4ro as E   # noqa: E402

FIX = Path(__file__).resolve().parent / "fixtures"
MANIFEST = json.loads((FIX / "manifest.json").read_text())["images"]
_cache = {}


def image(name):
    if name not in _cache:
        data = gzip.decompress((FIX / f"{name}.img.gz").read_bytes())
        assert hashlib.sha256(data).hexdigest() == MANIFEST[name]["image_sha256"]
        _cache[name] = data
    return _cache[name]


def fs(name, **kw):
    return E.Ext4(E.bytes_source(image(name)), **kw)


def sha(b):
    return hashlib.sha256(b).hexdigest()


class Superblocks(unittest.TestCase):
    def test_against_dumpe2fs(self):
        for name, m in MANIFEST.items():
            with self.subTest(image=name):
                f = fs(name)
                sb = m["superblock"]
                self.assertEqual(set(f.features), set(sb["features"]))
                self.assertEqual((f.block_size, f.blocks_count, f.inodes_count, f.inode_size, f.desc_size),
                                 (sb["block_size"], sb["blocks"], sb["inodes"], sb["inode_size"], sb["desc_size"]))
                self.assertEqual(f.clean, sb["state"] == "clean")
                self.assertEqual(f.needs_recovery, "needs_recovery" in sb["features"])
                self.assertEqual(f.shared_blocks, "shared_blocks" in sb["features"])
                self.assertEqual(f.metadata_csum, "metadata_csum" in sb["features"])

    def test_states(self):
        m = fs("modern")
        self.assertTrue(m.clean and m.has_journal and m.metadata_csum and m.sb_checksum_ok)
        self.assertFalse(m.needs_recovery)
        self.assertEqual(m.desc_size, 64)
        self.assertEqual(m.group_count, 4)
        self.assertFalse(m.journal_info()["needs_replay"])
        d = fs("dirty")
        # a journaled filesystem keeps s_state "clean" while mounted or crashed: needs_recovery is what tells
        self.assertTrue(d.clean)
        self.assertTrue(d.needs_recovery)
        self.assertTrue(d.journal_info()["needs_replay"])
        e2 = fs("ext2")
        self.assertEqual((e2.desc_size, e2.has_journal, e2.metadata_csum), (32, False, False))
        self.assertTrue(fs("shared").shared_blocks)
        self.assertFalse(fs("modern").shared_blocks)


class Files(unittest.TestCase):
    def test_every_manifest_entry(self):
        for name in ("modern", "dirty", "ext2", "shared"):
            f = fs(name)
            for path, want in MANIFEST[name]["files"].items():
                with self.subTest(image=name, path=path):
                    ino = f.lookup(path, follow=False)
                    self.assertEqual(ino, want["ino"])
                    node = f.inode(ino)
                    self.assertEqual(node.size, want["size"])
                    self.assertEqual(node.flags, want["flags"])
                    if want["type"] == "regular":
                        self.assertTrue(stat.S_ISREG(node.mode))
                        self.assertEqual(sha(f.read_file(path)), want["sha256"])
                    elif want["type"] == "symlink":
                        self.assertTrue(stat.S_ISLNK(node.mode))
                        if want.get("target"):
                            self.assertEqual(f.read_inode(node).decode(), want["target"])
                    elif want["type"] == "directory":
                        self.assertTrue(stat.S_ISDIR(node.mode))

    def test_inline_and_extent_forms(self):
        f = fs("modern")
        hello = f.stat("/hello.txt")
        self.assertTrue(hello.flags & E.FL_INLINE_DATA)
        self.assertEqual(f.read_file("/hello.txt"), b"hello, ext4\n")
        med = f.stat("/medium-inline.txt")   # 100 bytes: 60 in i_block, 40 in the system.data attribute
        self.assertTrue(med.flags & E.FL_INLINE_DATA)
        self.assertEqual(len(f.read_inode(med)), 100)
        frag = f.file_map(f.stat("/fragmented.bin"))
        self.assertEqual(len(frag.runs), 40)
        self.assertEqual(len(frag.meta_blocks), 1)   # depth-1 tree: one leaf block, checksum verified
        self.assertEqual([r[0] for r in frag.runs], list(range(0, 80, 2)))
        pre = f.file_map(f.stat("/prealloc.bin"))
        self.assertEqual([(r[0], r[2], r[3]) for r in pre.runs], [(0, 2, False), (2, 14, True)])
        data = f.read_file("/prealloc.bin")
        self.assertEqual(len(data), 16384)
        self.assertFalse(any(data[2048:]))
        sp = f.read_file("/sparse.bin")
        self.assertFalse(any(sp[4096:68 * 1024]))
        self.assertTrue(sp[:4] and sp[-4096:].startswith(b"sparse-tail"))

    def test_block_maps(self):
        f = fs("ext2")
        fm = f.file_map(f.stat("/holes.bin"))
        self.assertEqual([r[0] for r in fm.runs], [0, 100, 5000, 70 * 1024])   # direct, single, double, triple
        self.assertEqual(len(fm.meta_blocks), 6)                                 # 1 + 2 + 3 indirect blocks
        self.assertEqual(sorted(b for b, _ in fm.physical() + fm.meta_blocks), MANIFEST["ext2"]["holes_blocks"])
        h = hashlib.sha256()
        for piece in f.iter_data(f.stat("/holes.bin"), chunk=4 << 20):
            h.update(piece)
        self.assertEqual(h.hexdigest(), MANIFEST["ext2"]["files"]["/holes.bin"]["sha256"])
        self.assertEqual(f.read_file("/small.txt"), b"small file in ext2\n")

    def test_symlinks(self):
        f = fs("modern")
        note = f.read_file("/tiny/note.txt")
        self.assertEqual(f.read_file("/link"), note)                                  # fast, relative
        self.assertEqual(f.read_file("/abs-link"), f.read_file("/tiny/deeper/leaf.bin"))   # fast, absolute
        self.assertEqual(f.read_file("/long-link"), b"reached through a long symlink\n")    # inline-data symlink
        self.assertEqual(f.read_file("/tiny/up-link"), b"hello, ext4\n")              # "..": back to the root
        self.assertEqual(f.lookup("/link"), f.lookup("/tiny/note.txt"))
        self.assertNotEqual(f.lookup("/link", follow=False), f.lookup("/tiny/note.txt"))
        with self.assertRaises(FileNotFoundError):
            f.lookup("/tiny/nothing")
        with self.assertRaises(NotADirectoryError):
            f.lookup("/hello.txt/x")
        with self.assertRaises(IsADirectoryError):
            f.read_file("/tiny")


class Directories(unittest.TestCase):
    def test_listings_match_debugfs(self):
        for name in ("modern", "ext2"):
            f = fs(name)
            for path, rows in MANIFEST[name]["dirs"].items():
                with self.subTest(image=name, dir=path):
                    got = [[n, i] for n, i, _ in f.readdir(f.lookup(path))]
                    self.assertEqual(got, rows)
                    self.assertEqual(f.list_dir(path), [n for n, _ in rows if n not in (".", "..")])

    def test_htree_and_inline_dirs(self):
        f = fs("modern")
        many = f.stat("/many")
        self.assertTrue(many.flags & E.FL_INDEX)
        names = f.list_dir("/many")
        self.assertEqual(len(names), 150)
        self.assertEqual(sorted(names)[77], "entry-with-a-fairly-long-name-to-fill-blocks-077.txt")
        self.assertEqual(f.read_file("/many/" + names[5]).strip(), names[5][-7:-4].lstrip("0").encode() or b"0")
        self.assertTrue(f.stat("/empty").flags & E.FL_INLINE_DATA)
        self.assertEqual(f.list_dir("/empty"), [])
        walked = {p for p, _, _ in f.walk("/")}
        self.assertIn("/tiny/deeper/leaf.bin", walked)
        self.assertIn("/many/" + names[0], walked)


class Dirty(unittest.TestCase):
    def test_reads_the_unreplayed_state(self):
        d, m = fs("dirty"), MANIFEST["dirty"]
        self.assertTrue(d.needs_recovery)
        got = sha(d.read_file("/big.bin"))
        self.assertEqual(got, m["files"]["/big.bin"]["sha256"])            # what is in place now
        self.assertNotEqual(got, m["after_replay"]["/big.bin"]["sha256"])  # e2fsck's replay changes it
        first = d.file_map(d.stat("/big.bin")).runs[0][1]
        self.assertEqual(first, m["journaled_block"])


class Ownership(unittest.TestCase):
    def test_shared_blocks_image(self):
        f, m = fs("shared"), MANIFEST["shared"]
        a, b = m["files"]["/dup-a.bin"]["ino"], m["files"]["/dup-b.bin"]["ino"]
        self.assertEqual(m["blocks"]["/dup-a.bin"], m["blocks"]["/dup-b.bin"])   # debugfs: deduplicated
        o = f.block_owners(a)
        self.assertEqual(o.shared_with, {b: 4})
        self.assertFalse(o.exclusive)
        u = f.block_owners(f.lookup("/unique.bin"))
        self.assertEqual(u.shared_with, {})
        self.assertEqual(u.metadata_overlap, 0)
        self.assertFalse(u.exclusive)                       # never claimed under shared_blocks
        self.assertIn("shared_blocks", u.reason)

    def test_exclusive_without_the_feature(self):
        f = fs("modern")
        for path in ("/big.bin", "/fragmented.bin", "/prealloc.bin", "/tiny/deeper/leaf.bin"):
            with self.subTest(path=path):
                o = f.block_owners(f.lookup(path))
                self.assertTrue(o.exclusive, o.reason)
                self.assertGreater(o.blocks, 0)
        self.assertEqual(f.block_owners(f.lookup("/hello.txt")).blocks, 0)   # inline: no blocks at all
        o = fs("ext2").block_owners(fs("ext2").lookup("/holes.bin"))
        self.assertTrue(o.exclusive)
        self.assertEqual(o.blocks, 4)

    def test_detects_a_forged_share(self):
        """Point leaf.bin's extent at big.bin's first block (checksums off): the scan must see the overlap."""
        f = fs("modern")
        leaf = f.stat("/tiny/deeper/leaf.bin")
        big0 = f.file_map(f.stat("/big.bin")).runs[0][1]
        g, idx = divmod(leaf.ino - 1, f.inodes_per_group)
        at = f.groups[g]["inode_table"] * f.block_size + idx * f.inode_size
        img = bytearray(image("modern"))
        struct.pack_into("<HI", img, at + 0x28 + 12 + 6, big0 >> 32, big0 & 0xFFFFFFFF)
        forged = E.Ext4(E.bytes_source(bytes(img)), verify_checksums=False)
        o = forged.block_owners(leaf.ino)
        self.assertFalse(o.exclusive)
        self.assertIn(f.lookup("/big.bin"), o.shared_with)


class Integrity(unittest.TestCase):
    def test_checksums_catch_damage(self):
        f = fs("modern")
        base = bytearray(image("modern"))
        leaf = f.stat("/tiny/deeper/leaf.bin")
        g, idx = divmod(leaf.ino - 1, f.inodes_per_group)
        at = f.groups[g]["inode_table"] * f.block_size + idx * f.inode_size
        bad = bytearray(base)
        bad[at + 0x10] ^= 1                                     # i_ctime: only the checksum notices
        with self.assertRaisesRegex(E.Ext4Error, "inode .* checksum"):
            E.Ext4(E.bytes_source(bytes(bad))).stat("/tiny/deeper/leaf.bin")
        self.assertEqual(E.Ext4(E.bytes_source(bytes(bad)), verify_checksums=False).read_file("/tiny/deeper/leaf.bin"),
                         f.read_file("/tiny/deeper/leaf.bin"))
        bad = bytearray(base)
        bad[1024 + 0x30] ^= 1                                   # s_wtime
        with self.assertRaisesRegex(E.Ext4Error, "superblock checksum"):
            E.Ext4(E.bytes_source(bytes(bad)))
        bad = bytearray(base)
        bad[2 * 1024 + 64 + 0xC] ^= 1                           # group 1 free blocks count
        with self.assertRaisesRegex(E.Ext4Error, "group descriptor 1 checksum"):
            E.Ext4(E.bytes_source(bytes(bad)))
        tiny = f.file_map(f.stat("/tiny")).runs[0][1]
        bad = bytearray(base)
        bad[tiny * 1024 + 30] ^= 1                              # a name in /tiny's directory block
        with self.assertRaisesRegex(E.Ext4Error, "directory .* checksum"):
            E.Ext4(E.bytes_source(bytes(bad))).list_dir("/tiny")
        leafblk = f.file_map(f.stat("/fragmented.bin")).meta_blocks[0][0]
        bad = bytearray(base)
        bad[leafblk * 1024 + 20] ^= 1                           # an extent in the tree's leaf block
        with self.assertRaisesRegex(E.Ext4Error, "extent block .* checksum"):
            E.Ext4(E.bytes_source(bytes(bad))).read_file("/fragmented.bin")

    def test_refuses_what_it_cannot_read(self):
        with self.assertRaisesRegex(E.Ext4Error, "magic"):
            E.Ext4(E.bytes_source(bytes(8192)))
        img = bytearray(image("shared"))
        struct.pack_into("<I", img, 1024 + 0x60, struct.unpack_from("<I", img, 1024 + 0x60)[0] | 0x10)   # meta_bg
        with self.assertRaisesRegex(E.Ext4Error, "meta_bg"):
            E.Ext4(E.bytes_source(bytes(img)))
        with self.assertRaises(E.Ext4Error):
            E.bytes_source(b"abc")(2, 5)

    def test_only_reads(self):
        calls = []
        data = image("modern")

        def read(off, n):
            calls.append((off, n))
            return data[off:off + n]
        f = E.Ext4(read)
        f.read_file("/big.bin")
        f.block_owners(f.lookup("/big.bin"))
        self.assertTrue(calls)
        self.assertFalse(any(hasattr(E.Ext4, w) for w in ("write", "write_file", "write_block")))

    def test_file_source(self):
        import tempfile
        import os
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "pad-and-image.bin"
            p.write_bytes(b"\xAA" * 4096 + image("ext2"))
            os.chmod(p, 0o444)
            f, src = E.open_image(str(p), offset=4096)
            try:
                self.assertEqual(f.read_file("/sub/dir/file.txt"), b"nested file in ext2\n")
            finally:
                src.close()


if __name__ == "__main__":
    unittest.main(verbosity=2)
