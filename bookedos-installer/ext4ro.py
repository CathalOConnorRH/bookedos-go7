#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""A read-only ext4 reader over any read(offset, length) -> bytes (BookedOS installer).

The installer reads files out of partition images and device captures (vendor's fstab, build.prop, the waveform)
and checks a filesystem's state (clean, journal awaiting recovery) without mounting anything, on any computer. It
never writes: the only thing it is ever handed is a read function.

Covered: the superblock (features, state, journal recovery flag, metadata_csum), 32- and 64-bit group descriptors,
inodes with extent trees, inline data, or legacy block maps (direct, indirect, double, triple), directories (linear;
hashed htree directories read as linear, which is how their leaf blocks are laid out), path lookup with symlinks,
reading files (holes and unwritten extents read as zeros), listing directories, and which other inodes share a
file's data blocks. With metadata_csum the superblock, group descriptor, inode, extent block and directory block
checksums are verified (Ext4Error on a mismatch, which is how a torn or wrong read shows).

    python3 ext4ro.py info <image>             superblock summary
    python3 ext4ro.py ls <image> <path>        directory listing
    python3 ext4ro.py cat <image> <path>       file to stdout
"""
import bisect
import os
import stat as _stat
import struct
import sys
from dataclasses import dataclass, field

MAGIC = 0xEF53
ROOT_INO = 2

# s_state
STATE_VALID = 0x1
STATE_ERROR = 0x2
STATE_ORPHANS = 0x4

COMPAT = {0x1: "dir_prealloc", 0x2: "imagic_inodes", 0x4: "has_journal", 0x8: "ext_attr", 0x10: "resize_inode",
          0x20: "dir_index", 0x40: "lazy_bg", 0x80: "exclude_inode", 0x100: "exclude_bitmap", 0x200: "sparse_super2",
          0x400: "fast_commit", 0x800: "stable_inodes", 0x1000: "orphan_file"}
INCOMPAT = {0x1: "compression", 0x2: "filetype", 0x4: "needs_recovery", 0x8: "journal_dev", 0x10: "meta_bg",
            0x40: "extent", 0x80: "64bit", 0x100: "mmp", 0x200: "flex_bg", 0x400: "ea_inode", 0x1000: "dirdata",
            0x2000: "metadata_csum_seed", 0x4000: "large_dir", 0x8000: "inline_data", 0x10000: "encrypt",
            0x20000: "casefold"}
RO_COMPAT = {0x1: "sparse_super", 0x2: "large_file", 0x4: "btree_dir", 0x8: "huge_file", 0x10: "uninit_bg",
             0x20: "dir_nlink", 0x40: "extra_isize", 0x80: "has_snapshot", 0x100: "quota", 0x200: "bigalloc",
             0x400: "metadata_csum", 0x800: "replica", 0x1000: "read-only", 0x2000: "project",
             0x4000: "shared_blocks", 0x8000: "verity", 0x10000: "orphan_present"}
# Incompatible features this reader understands (anything else refuses: the layout could differ).
_INCOMPAT_OK = 0x2 | 0x4 | 0x40 | 0x80 | 0x100 | 0x200 | 0x400 | 0x2000 | 0x4000 | 0x8000 | 0x10000 | 0x20000

# i_flags
FL_INDEX = 0x1000
FL_HUGE_FILE = 0x40000
FL_EXTENTS = 0x80000
FL_EA_INODE = 0x200000
FL_INLINE_DATA = 0x10000000

# bg_flags
BG_INODE_UNINIT = 0x1
BG_BLOCK_UNINIT = 0x2

FT_NAMES = {0: "unknown", 1: "file", 2: "dir", 3: "chr", 4: "blk", 5: "fifo", 6: "sock", 7: "symlink"}


class Ext4Error(Exception):
    """Not ext4, an unsupported layout, or a structure that does not hold together."""


# --- crc32c (Castagnoli), the Linux form: no inversion on entry or exit, the seed is the starting register --------
def _crc_table():
    t = []
    for i in range(256):
        c = i
        for _ in range(8):
            c = (c >> 1) ^ 0x82F63B78 if c & 1 else c >> 1
        t.append(c)
    return t


_CRC = _crc_table()


def crc32c(crc, data):
    t = _CRC
    for b in data:
        crc = t[(crc ^ b) & 0xFF] ^ (crc >> 8)
    return crc


def _u16(b, o):
    return int.from_bytes(b[o:o + 2], "little")


def _u32(b, o):
    return int.from_bytes(b[o:o + 4], "little")


# --- sources ------------------------------------------------------------------------------------------------------
class FileSource:
    """read(offset, length) over a file or a window of it (a partition inside a whole-disk image or super)."""

    def __init__(self, path, offset=0, length=None):
        self._f = open(path, "rb")
        self.offset = offset
        self.length = length if length is not None else os.fstat(self._f.fileno()).st_size - offset

    def read(self, off, n):
        if off < 0 or n < 0 or off + n > self.length:
            raise Ext4Error(f"read {off}+{n} outside the image ({self.length} bytes)")
        self._f.seek(self.offset + off)
        b = self._f.read(n)
        if len(b) != n:
            raise Ext4Error(f"short read at {off}")
        return b

    def close(self):
        self._f.close()

    def __enter__(self):
        return self

    def __exit__(self, *a):
        self.close()


def bytes_source(data):
    """read() over bytes in memory."""
    mv = memoryview(data)

    def read(off, n):
        if off < 0 or n < 0 or off + n > len(mv):
            raise Ext4Error(f"read {off}+{n} outside the image ({len(mv)} bytes)")
        return bytes(mv[off:off + n])
    return read


@dataclass
class Inode:
    ino: int
    raw: bytes
    mode: int
    uid: int
    gid: int
    size: int
    links: int
    flags: int
    generation: int
    file_acl: int
    blocks: int        # i_blocks as stored (512-byte units unless huge_file says otherwise)

    @property
    def kind(self):
        return {_stat.S_IFREG: "file", _stat.S_IFDIR: "dir", _stat.S_IFLNK: "symlink", _stat.S_IFCHR: "chr",
                _stat.S_IFBLK: "blk", _stat.S_IFIFO: "fifo", _stat.S_IFSOCK: "sock"}.get(_stat.S_IFMT(self.mode),
                                                                                      "unknown")

    @property
    def i_block(self):
        return self.raw[0x28:0x28 + 60]


@dataclass
class FileMap:
    """Where an inode's bytes are: runs of (logical block, physical block or None for a hole, count, unwritten),
    and the blocks of its mapping structure (extent tree nodes, indirect blocks)."""
    runs: list = field(default_factory=list)
    meta_blocks: list = field(default_factory=list)   # [(physical start, count)]
    inline: bool = False

    def physical(self, include_unwritten=True):
        return [(p, n) for _, p, n, u in self.runs if p is not None and (include_unwritten or not u)]


@dataclass
class Owners:
    """Which inodes and filesystem structures use the physical blocks of one inode's data."""
    ino: int
    blocks: int                                        # physical data blocks of the inode
    shared_with: dict = field(default_factory=dict)    # {other inode: blocks in common}
    metadata_overlap: int = 0                          # blocks in common with superblocks, descriptors, bitmaps,
    #                                                    inode tables
    shared_blocks_feature: bool = False
    exclusive: bool = False
    reason: str = ""


class Ext4:
    """An ext4 (or ext2/ext3) filesystem read through read(offset, length)."""

    def __init__(self, read, *, verify_checksums=True):
        if hasattr(read, "read") and not callable(read):
            read = read.read
        self._read = read
        self.verify = verify_checksums
        sb = read(1024, 1024)
        if len(sb) != 1024 or _u16(sb, 0x38) != MAGIC:
            raise Ext4Error("no ext4 superblock (magic)")
        self.sb_raw = sb
        self.compat, self.incompat, self.ro_compat = _u32(sb, 0x5C), _u32(sb, 0x60), _u32(sb, 0x64)
        log = _u32(sb, 0x18)
        if log > 6:
            raise Ext4Error(f"block size 1024 << {log} is not supported")
        self.block_size = 1024 << log
        self.rev_level = _u32(sb, 0x4C)
        self.inode_size = _u16(sb, 0x58) if self.rev_level >= 1 else 128
        self.first_ino = _u32(sb, 0x54) if self.rev_level >= 1 else 11
        if self.inode_size < 128 or self.inode_size & (self.inode_size - 1) or self.inode_size > self.block_size:
            raise Ext4Error(f"inode size {self.inode_size} is not valid")
        self.inodes_count = _u32(sb, 0x0)
        self.blocks_count = _u32(sb, 0x4) | ((_u32(sb, 0x150) << 32) if self.incompat & 0x80 else 0)
        self.first_data_block = _u32(sb, 0x14)
        self.blocks_per_group = _u32(sb, 0x20)
        self.inodes_per_group = _u32(sb, 0x28)
        if not self.blocks_per_group or not self.inodes_per_group:
            raise Ext4Error("superblock has no group sizes")
        self.state = _u16(sb, 0x3A)
        self.uuid = sb[0x68:0x78]
        self.volume_name = sb[0x78:0x88].split(b"\0")[0].decode("utf-8", "replace")
        self.journal_inum = _u32(sb, 0xE0)
        self.reserved_gdt_blocks = _u16(sb, 0xCE)
        self.desc_size = (_u16(sb, 0xFE) or 32) if self.incompat & 0x80 else 32
        if self.desc_size < 32 or self.desc_size & (self.desc_size - 1):
            raise Ext4Error(f"group descriptor size {self.desc_size} is not valid")
        self.group_count = -(-(self.blocks_count - self.first_data_block) // self.blocks_per_group)
        unknown = self.incompat & ~_INCOMPAT_OK
        if unknown:
            raise Ext4Error("unsupported incompatible features: " + ", ".join(
                INCOMPAT.get(1 << i, hex(1 << i)) for i in range(32) if unknown >> i & 1))
        if self.metadata_csum:
            if sb[0x175] != 1:
                raise Ext4Error(f"unknown checksum type {sb[0x175]}")
            self.csum_seed = _u32(sb, 0x270) if self.incompat & 0x2000 else crc32c(0xFFFFFFFF, self.uuid)
            want = _u32(sb, 0x3FC)
            self.sb_checksum_ok = crc32c(0xFFFFFFFF, sb[:0x3FC]) == want
            if self.verify and not self.sb_checksum_ok:
                raise Ext4Error("superblock checksum does not match")
        else:
            self.csum_seed = None
            self.sb_checksum_ok = None
        gdt_at = (self.first_data_block + 1) * self.block_size
        raw = read(gdt_at, self.group_count * self.desc_size)
        self.groups = [self._parse_desc(raw[i * self.desc_size:(i + 1) * self.desc_size], i)
                       for i in range(self.group_count)]
        self.itable_blocks = -(-(self.inodes_per_group * self.inode_size) // self.block_size)

    # --- superblock facts ------------------------------------------------------------------------------------------
    @property
    def features(self):
        out = []
        for table, value in ((COMPAT, self.compat), (INCOMPAT, self.incompat), (RO_COMPAT, self.ro_compat)):
            out += [table.get(1 << i, f"unknown_{1 << i:#x}") for i in range(32) if value >> i & 1]
        return out

    @property
    def clean(self):
        """s_state says cleanly unmounted with no errors."""
        return bool(self.state & STATE_VALID) and not self.state & STATE_ERROR

    @property
    def needs_recovery(self):
        """The journal holds transactions not yet written to their places: what files read may be stale."""
        return bool(self.incompat & 0x4)

    @property
    def has_journal(self):
        return bool(self.compat & 0x4)

    @property
    def metadata_csum(self):
        return bool(self.ro_compat & 0x400)

    @property
    def shared_blocks(self):
        """Android's deduplicated images: several files may point at the same blocks."""
        return bool(self.ro_compat & 0x4000)

    def summary(self):
        return {"block_size": self.block_size, "blocks": self.blocks_count, "inodes": self.inodes_count,
                "groups": self.group_count, "desc_size": self.desc_size, "inode_size": self.inode_size,
                "features": self.features, "state": self.state, "clean": self.clean,
                "needs_recovery": self.needs_recovery, "has_journal": self.has_journal,
                "metadata_csum": self.metadata_csum, "shared_blocks": self.shared_blocks,
                "volume_name": self.volume_name, "uuid": self.uuid.hex()}

    def journal_info(self):
        """The journal's own superblock (jbd2): start != 0 means transactions wait to be replayed."""
        if not self.has_journal or not self.journal_inum:
            return None
        m = self.file_map(self.inode(self.journal_inum))
        if not m.runs or m.runs[0][0] != 0 or m.runs[0][1] is None:
            raise Ext4Error("journal inode has no first block")
        b = self.read_block(m.runs[0][1])
        magic, btype, _ = struct.unpack_from(">III", b, 0)
        if magic != 0xC03B3998:
            raise Ext4Error("journal superblock magic")
        bs, maxlen, first, seq, start, errno = struct.unpack_from(">IIIIIi", b, 0xC)
        return {"blocktype": btype, "block_size": bs, "max_len": maxlen, "first": first, "sequence": seq,
                "start": start, "errno": errno, "needs_replay": start != 0}

    # --- low level --------------------------------------------------------------------------------------------------
    def read_block(self, n, count=1):
        if n < 0 or n + count > self.blocks_count:
            raise Ext4Error(f"block {n}+{count} is outside the filesystem ({self.blocks_count} blocks)")
        return self._read(n * self.block_size, count * self.block_size)

    def _parse_desc(self, d, i):
        big = self.desc_size >= 64

        def hi32(o):
            return _u32(d, o) << 32 if big else 0

        g = {"block_bitmap": _u32(d, 0x0) | hi32(0x20), "inode_bitmap": _u32(d, 0x4) | hi32(0x24),
             "inode_table": _u32(d, 0x8) | hi32(0x28), "flags": _u16(d, 0x12),
             "itable_unused": _u16(d, 0x1C) | ((_u16(d, 0x32) << 16) if big else 0), "checksum": _u16(d, 0x1E)}
        if self.metadata_csum:
            c = crc32c(self.csum_seed, i.to_bytes(4, "little"))
            c = crc32c(c, d[:0x1E])
            c = crc32c(c, b"\0\0")
            if self.desc_size > 0x20:
                c = crc32c(c, d[0x20:self.desc_size])
            if self.verify and (c & 0xFFFF) != g["checksum"]:
                raise Ext4Error(f"group descriptor {i} checksum does not match")
        for k in ("block_bitmap", "inode_bitmap", "inode_table"):
            if not 0 < g[k] < self.blocks_count:
                raise Ext4Error(f"group {i} {k} at block {g[k]} is outside the filesystem")
        return g

    def _inode_seed(self, ino, gen):
        c = crc32c(self.csum_seed, ino.to_bytes(4, "little"))
        return crc32c(c, gen.to_bytes(4, "little"))

    def inode(self, ino):
        if not 1 <= ino <= self.inodes_count:
            raise Ext4Error(f"inode {ino} does not exist")
        g, idx = divmod(ino - 1, self.inodes_per_group)
        at = self.groups[g]["inode_table"] * self.block_size + idx * self.inode_size
        return self._make_inode(ino, self._read(at, self.inode_size))

    def _make_inode(self, ino, raw):
        mode = _u16(raw, 0)
        size = _u32(raw, 0x4)
        if not _stat.S_ISDIR(mode) or self.incompat & 0x4000:   # a directory's high size word needs large_dir
            size |= _u32(raw, 0x6C) << 32
        gen = _u32(raw, 0x64)
        node = Inode(ino=ino, raw=raw, mode=mode, uid=_u16(raw, 0x2) | (_u16(raw, 0x78) << 16),
                     gid=_u16(raw, 0x18) | (_u16(raw, 0x7A) << 16), size=size, links=_u16(raw, 0x1A),
                     flags=_u32(raw, 0x20), generation=gen, file_acl=_u32(raw, 0x68) | (_u16(raw, 0x76) << 32),
                     blocks=_u32(raw, 0x1C) | (_u16(raw, 0x74) << 32))
        if self.metadata_csum and self.verify and (mode or node.links):
            self._check_inode_csum(node)
        return node

    def _check_inode_csum(self, node):
        raw = node.raw
        c = crc32c(self._inode_seed(node.ino, node.generation), raw[:0x7C])
        c = crc32c(c, b"\0\0")
        c = crc32c(c, raw[0x7E:128])
        want = _u16(raw, 0x7C)
        has_hi = False
        if self.inode_size > 128:
            extra = _u16(raw, 0x80)
            c = crc32c(c, raw[128:0x82])
            if extra >= 4:
                c = crc32c(c, b"\0\0")
                c = crc32c(c, raw[0x84:self.inode_size])
                want |= _u16(raw, 0x82) << 16
                has_hi = True
            else:
                c = crc32c(c, raw[0x82:self.inode_size])
        if (c if has_hi else c & 0xFFFF) != want:
            raise Ext4Error(f"inode {node.ino} checksum does not match")

    # --- mapping ----------------------------------------------------------------------------------------------------
    def _has_block_map(self, node):
        """Whether i_block holds a block map or extent tree (not a fast symlink, device number or inline data)."""
        if node.flags & FL_INLINE_DATA:
            return False
        if _stat.S_ISLNK(node.mode):
            return not (0 < node.size < 60)
        if _stat.S_ISREG(node.mode) or _stat.S_ISDIR(node.mode):
            return True
        return node.ino < self.first_ino and node.mode == 0 and any(node.i_block)   # bad-blocks inode and kin

    def file_map(self, node):
        """FileMap of an inode (see FileMap)."""
        if isinstance(node, int):
            node = self.inode(node)
        fm = FileMap()
        if node.flags & FL_INLINE_DATA:
            fm.inline = True
            return fm
        if not self._has_block_map(node):
            return fm
        if node.flags & FL_EXTENTS:
            self._walk_extents(node, node.i_block, None, fm, 0)
        else:
            self._walk_blockmap(node, fm)
        fm.runs.sort()
        return fm

    def _walk_extents(self, node, buf, phys, fm, level):
        if level > 8:
            raise Ext4Error(f"inode {node.ino}: extent tree too deep")
        magic, entries, maximum, depth = struct.unpack_from("<HHHH", buf, 0)
        if magic != 0xF30A or entries > maximum or 12 + 12 * maximum > len(buf):
            raise Ext4Error(f"inode {node.ino}: bad extent header")
        if phys is not None and self.metadata_csum and self.verify:
            tail = 12 + 12 * maximum
            if crc32c(self._inode_seed(node.ino, node.generation), buf[:tail]) != _u32(buf, tail):
                raise Ext4Error(f"inode {node.ino}: extent block {phys} checksum does not match")
        for i in range(entries):
            e = 12 + 12 * i
            if depth == 0:
                lblk, ln, hi, lo = struct.unpack_from("<IHHI", buf, e)
                unwritten = ln > 32768
                if unwritten:
                    ln -= 32768
                start = (hi << 32) | lo
                if ln == 0 or start + ln > self.blocks_count:
                    raise Ext4Error(f"inode {node.ino}: extent {start}+{ln} outside the filesystem")
                fm.runs.append((lblk, start, ln, unwritten))
            else:
                _, lo, hi = struct.unpack_from("<IIH", buf, e)
                child = (hi << 32) | lo
                fm.meta_blocks.append((child, 1))
                cb = self.read_block(child)
                if struct.unpack_from("<H", cb, 6)[0] != depth - 1:
                    raise Ext4Error(f"inode {node.ino}: extent tree depth does not hold")
                self._walk_extents(node, cb, child, fm, level + 1)

    def _walk_blockmap(self, node, fm):
        per = self.block_size // 4
        ptrs = struct.unpack_from("<15I", node.i_block)
        total = -(-node.size // self.block_size)
        out = []

        def add(lblk, p):
            if p >= self.blocks_count:
                raise Ext4Error(f"inode {node.ino}: block {p} outside the filesystem")
            if out and out[-1][1] is not None and out[-1][0] + out[-1][2] == lblk and out[-1][1] + out[-1][2] == p:
                out[-1][2] += 1
            else:
                out.append([lblk, p, 1, False])

        def walk(p, level, lblk):
            """indirect block p at depth level (1 = single); returns logical blocks it spans"""
            span = per ** level
            if p == 0:
                return span
            if p >= self.blocks_count:
                raise Ext4Error(f"inode {node.ino}: indirect block {p} outside the filesystem")
            fm.meta_blocks.append((p, 1))
            sub = struct.unpack(f"<{per}I", self.read_block(p))
            for i, q in enumerate(sub):
                at = lblk + i * per ** (level - 1)
                if at >= total:
                    break
                if level == 1:
                    if q:
                        add(at, q)
                else:
                    walk(q, level - 1, at)
            return span

        for i in range(12):
            if i < total and ptrs[i]:
                add(i, ptrs[i])
        lblk = 12
        for level, p in ((1, ptrs[12]), (2, ptrs[13]), (3, ptrs[14])):
            if lblk >= total:
                break
            lblk += walk(p, level, lblk)
        fm.runs.extend(tuple(r) for r in out)

    # --- data ---------------------------------------------------------------------------------------------------------
    def _inline_xattr_data(self, node):
        """The value of the in-inode "system.data" attribute (the rest of an inline file)."""
        if self.inode_size <= 128:
            return b""
        raw = node.raw
        start = 128 + _u16(raw, 0x80)
        if start + 4 > self.inode_size or _u32(raw, start) != 0xEA020000:
            return b""
        base = start + 4
        p = base
        while p + 16 <= self.inode_size and _u32(raw, p) != 0:
            nlen, nidx, voff = raw[p], raw[p + 1], _u16(raw, p + 2)
            vinum, vsize = _u32(raw, p + 4), _u32(raw, p + 8)
            name = raw[p + 16:p + 16 + nlen]
            if nidx == 7 and name == b"data":
                if vinum:
                    raise Ext4Error(f"inode {node.ino}: inline data held in another inode is not supported")
                if base + voff + vsize > self.inode_size:
                    raise Ext4Error(f"inode {node.ino}: inline data runs past the inode")
                return raw[base + voff:base + voff + vsize]
            p += (nlen + 16 + 3) & ~3
        return b""

    def iter_data(self, node, chunk=8 << 20):
        """The inode's bytes, i_size of them, in pieces of at most [chunk]."""
        if isinstance(node, int):
            node = self.inode(node)
        size = node.size
        if node.flags & FL_INLINE_DATA:
            data = (node.i_block + self._inline_xattr_data(node))[:size]
            if len(data) != size:
                raise Ext4Error(f"inode {node.ino}: inline data holds {len(data)} of {size} bytes")
            yield data
            return
        if _stat.S_ISLNK(node.mode) and not self._has_block_map(node):
            yield node.i_block[:size]
            return
        bs = self.block_size
        pos = 0
        for lblk, phys, count, unwritten in self.file_map(node).runs:
            at = lblk * bs
            if at >= size:
                break
            while pos < at:                       # a hole
                n = min(chunk, at - pos)
                yield bytes(n)
                pos += n
            end = min(size, (lblk + count) * bs)
            while pos < end:
                n = min(chunk, end - pos)
                if unwritten or phys is None:
                    yield bytes(n)
                else:
                    yield self._read(phys * bs + (pos - at), n)
                pos += n
        while pos < size:
            n = min(chunk, size - pos)
            yield bytes(n)
            pos += n

    def read_inode(self, node):
        return b"".join(self.iter_data(node))

    # --- directories --------------------------------------------------------------------------------------------------
    def _dirents(self, buf, ino, where, tail_ok):
        out, p, n = [], 0, len(buf)
        filetype = bool(self.incompat & 0x2)
        while p < n:
            if p + 8 > n:
                raise Ext4Error(f"directory {ino}: entry header cut at {where}+{p}")
            d_ino, rec, nlen, ft = struct.unpack_from("<IHBB", buf, p)
            if self.block_size >= 65536 and rec in (0, 65535):
                rec = self.block_size
            if rec < 8 or rec % 4 or p + rec > n:
                raise Ext4Error(f"directory {ino}: bad entry length {rec} at {where}+{p}")
            if not filetype:
                nlen |= ft << 8
                ft = 0
            if d_ino:
                if 8 + nlen > rec:
                    raise Ext4Error(f"directory {ino}: name runs past its entry at {where}+{p}")
                if d_ino > self.inodes_count:
                    raise Ext4Error(f"directory {ino}: entry names inode {d_ino}")
                out.append((buf[p + 8:p + 8 + nlen].decode("utf-8", "surrogateescape"), d_ino, FT_NAMES.get(ft, "unknown")))
            p += rec
        return out

    def readdir(self, node):
        """[(name, inode, type)] including "." and ".." (implicit ones are listed for inline directories)."""
        if isinstance(node, int):
            node = self.inode(node)
        if not _stat.S_ISDIR(node.mode):
            raise Ext4Error(f"inode {node.ino} is not a directory")
        if node.flags & FL_INLINE_DATA:
            parent = _u32(node.i_block, 0)
            out = [(".", node.ino, "dir"), ("..", parent, "dir")]
            out += self._dirents(node.i_block[4:60], node.ino, "inline", False)
            extra = self._inline_xattr_data(node)
            if extra:
                out += self._dirents(extra, node.ino, "inline-xattr", False)
            return out
        out, bs = [], self.block_size
        seed = self._inode_seed(node.ino, node.generation) if self.metadata_csum else None
        for lblk, phys, count, unwritten in self.file_map(node).runs:
            for k in range(count):
                if lblk + k >= -(-node.size // bs):
                    break
                if phys is None or unwritten:
                    continue
                buf = self.read_block(phys + k)
                body = buf
                if seed is not None and _u32(buf, bs - 12) == 0 and _u16(buf, bs - 8) == 12 and buf[bs - 5] == 0xDE:
                    if self.verify and crc32c(seed, buf[:bs - 12]) != _u32(buf, bs - 4):
                        raise Ext4Error(f"directory {node.ino}: block {phys + k} checksum does not match")
                    body = buf[:bs - 12]
                out += self._dirents(body, node.ino, f"block {phys + k}", True)
        return out

    def lookup(self, path, follow=True):
        """Inode number of an absolute path inside the filesystem. Symlinks in the middle are followed; the last
        one too when [follow]. Raises FileNotFoundError when a part is missing."""
        parts = [p for p in path.split("/") if p not in ("", ".")]
        cur, hops = ROOT_INO, 0
        while parts:
            name = parts.pop(0)
            node = self.inode(cur)
            if not _stat.S_ISDIR(node.mode):
                raise NotADirectoryError(path)
            hit = [i for n, i, _ in self.readdir(node) if n == name]
            if not hit:
                raise FileNotFoundError(path)
            child = self.inode(hit[0])
            if _stat.S_ISLNK(child.mode) and (parts or follow):
                hops += 1
                if hops > 40:
                    raise Ext4Error(f"too many symlinks in {path}")
                target = self.read_inode(child).decode("utf-8", "surrogateescape")
                tparts = [p for p in target.split("/") if p not in ("", ".")]
                if target.startswith("/"):
                    cur = ROOT_INO
                parts = tparts + parts
                continue
            cur = hit[0]
        return cur

    def stat(self, path, follow=True):
        return self.inode(self.lookup(path, follow))

    def read_file(self, path):
        node = self.stat(path)
        if _stat.S_ISDIR(node.mode):
            raise IsADirectoryError(path)
        return self.read_inode(node)

    def list_dir(self, path="/"):
        """Names in a directory, without "." and "..", in on-disk order."""
        return [n for n, _, _ in self.readdir(self.stat(path)) if n not in (".", "..")]

    def walk(self, path="/"):
        """(path, inode number, type) of everything below a directory, depth first."""
        todo = [(path.rstrip("/") or "/", self.lookup(path))]
        while todo:
            base, ino = todo.pop()
            for name, child, ft in self.readdir(ino):
                if name in (".", ".."):
                    continue
                p = (base.rstrip("/") + "/" + name)
                yield p, child, ft
                if ft == "dir" or (ft == "unknown" and _stat.S_ISDIR(self.inode(child).mode)):
                    todo.append((p, child))

    # --- ownership --------------------------------------------------------------------------------------------------
    def _sb_in_group(self, g):
        if g == 0:
            return True
        if self.compat & 0x200:   # sparse_super2: only the two listed backups
            return g in (_u32(self.sb_raw, 0x24C), _u32(self.sb_raw, 0x250))
        if not self.ro_compat & 0x1:
            return True
        if g == 1:
            return True
        for base in (3, 5, 7):
            n = base
            while n < g:
                n *= base
            if n == g:
                return True
        return False

    def metadata_blocks(self):
        """[(start, count)] of the filesystem's own structures: superblocks and their backups, group descriptor
        blocks, reserved descriptor blocks, block and inode bitmaps, inode tables."""
        out = []
        gdt_blocks = -(-(self.group_count * self.desc_size) // self.block_size)
        for g in range(self.group_count):
            if self._sb_in_group(g):
                first = self.first_data_block + g * self.blocks_per_group
                if g == 0 and self.block_size > 1024 and self.first_data_block == 0:
                    first = 0
                out.append((first, 1 + gdt_blocks + self.reserved_gdt_blocks))
            gd = self.groups[g]
            out += [(gd["block_bitmap"], 1), (gd["inode_bitmap"], 1), (gd["inode_table"], self.itable_blocks)]
        return out

    def iter_inodes(self):
        """Every inode in use (inode bitmaps, skipping groups whose inode table was never initialised)."""
        bs, ipg = self.block_size, self.inodes_per_group
        lazy = bool(self.ro_compat & (0x10 | 0x400))
        for g, gd in enumerate(self.groups):
            if lazy and gd["flags"] & BG_INODE_UNINIT:
                continue
            bitmap = self.read_block(gd["inode_bitmap"])
            used = ipg - gd["itable_unused"] if lazy else ipg
            if used <= 0:
                continue
            table = self._read(gd["inode_table"] * bs, used * self.inode_size)
            for i in range(used):
                if not bitmap[i >> 3] >> (i & 7) & 1:
                    continue
                ino = g * ipg + i + 1
                if ino > self.inodes_count:
                    return
                raw = table[i * self.inode_size:(i + 1) * self.inode_size]
                yield self._make_inode(ino, raw)

    def block_owners(self, node):
        """Owners of the physical blocks holding an inode's data (unwritten extents included): every other inode
        whose data, mapping blocks or extended attribute block overlaps them, and the filesystem's own structures.

        exclusive is True only when no other inode and no structure shares a block AND the filesystem does not
        carry the shared_blocks feature. With shared_blocks (Android's deduplicated images) exclusivity is never
        claimed, whatever the scan finds: a block may be referenced in ways a reader cannot rule out."""
        if isinstance(node, int):
            node = self.inode(node)
        if self.ro_compat & 0x200:
            raise Ext4Error("bigalloc filesystems are not supported for block ownership")
        mine = sorted(self.file_map(node).physical())
        res = Owners(ino=node.ino, blocks=sum(n for _, n in mine), shared_blocks_feature=self.shared_blocks)
        starts = [s for s, _ in mine]

        def common(start, count):
            total, end = 0, start + count
            i = max(0, bisect.bisect_right(starts, start) - 1)
            while i < len(mine) and mine[i][0] < end:
                s, n = mine[i]
                lo, hi = max(s, start), min(s + n, end)
                if hi > lo:
                    total += hi - lo
                i += 1
            return total

        # overlaps within the inode itself (two of its own extents on one block) count as sharing too
        for (s1, n1), (s2, _) in zip(mine, mine[1:]):
            if s2 < s1 + n1:
                res.shared_with[node.ino] = res.shared_with.get(node.ino, 0) + (s1 + n1 - s2)
        for s, n in self.metadata_blocks():
            res.metadata_overlap += common(s, n)
        for other in self.iter_inodes():
            if other.ino == node.ino:
                continue
            ranges = []
            if self._has_block_map(other):
                try:
                    fm = self.file_map(other)
                except Ext4Error:
                    if other.ino < self.first_ino:
                        continue
                    raise
                ranges = fm.physical() + fm.meta_blocks
            if other.file_acl:
                ranges.append((other.file_acl, 1))
            hit = sum(common(s, n) for s, n in ranges)
            if hit:
                res.shared_with[other.ino] = hit
        if self.shared_blocks:
            res.exclusive = False
            res.reason = "the filesystem has the shared_blocks feature: exclusivity is not claimed"
        elif res.shared_with or res.metadata_overlap:
            res.exclusive = False
            res.reason = (f"blocks shared with inodes {sorted(res.shared_with)}" if res.shared_with else
                          "blocks overlap the filesystem's own structures")
        else:
            res.exclusive = True
            res.reason = "no other inode or structure uses these blocks"
        return res


def open_image(path, offset=0, length=None, **kw):
    """(Ext4, FileSource) for an image file or a window of one; close the source when done."""
    src = FileSource(path, offset, length)
    try:
        return Ext4(src.read, **kw), src
    except Exception:
        src.close()
        raise


if __name__ == "__main__":
    a = sys.argv[1:]
    if len(a) >= 2 and a[0] in ("info", "ls", "cat"):
        fs, src = open_image(a[1])
        try:
            if a[0] == "info":
                for k, v in fs.summary().items():
                    print(f"{k:16s} {v}")
                if fs.has_journal:
                    print(f"{'journal':16s} {fs.journal_info()}")
            elif a[0] == "ls" and len(a) == 3:
                for name, ino, ft in fs.readdir(fs.lookup(a[2])):
                    print(f"{ino:>8} {ft:8s} {name}")
            elif a[0] == "cat" and len(a) == 3:
                for piece in fs.iter_data(fs.stat(a[2])):
                    sys.stdout.buffer.write(piece)
            else:
                sys.exit(__doc__)
        finally:
            src.close()
    else:
        sys.exit(__doc__)
