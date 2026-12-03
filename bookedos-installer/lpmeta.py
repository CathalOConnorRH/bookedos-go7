#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""The logical-partition (LP) table at the start of Android's super partition: build it, write it, check it.

The installer assembles super on the user's computer for the slot the tablet runs from, so the table lpmake used to
write on the developer's computer is written here, in plain Python, byte for byte as lpmake writes it. Format: AOSP
liblp metadata_format.h; allocation: liblp MetadataBuilder (builder.cpp); serialization: liblp writer.cpp and
images.cpp. Everything is little-endian; a sector is 512 bytes.

    super:   4096 reserved (zero) | geometry | geometry copy | primary slots 0..n-1 | backup slots 0..n-1 | padding
             up to the first logical sector | logical partitions
    a slot:  header (128 bytes, or 256 from version 10.2) + four tables (partitions, extents, groups, block devices),
             the header and the tables each protected by SHA-256, zero padded to the metadata maximum size.

Two halves that share nothing but the format's constants as written in the public definition:

  * the writer: build_layout() allocates extents as lpmake does, serialize_*() and write_ranges() produce the bytes;
  * the checker: parse_and_validate() reads raw bytes with its own struct layouts and checks every rule a reader
    (liblp's reader.cpp) and the installer care about, so a fault in the writer cannot hide itself.

    python3 lpmeta.py show <super-head.img>      every slot, every partition, every extent (bytes into super)
"""
import hashlib
import re
import struct
import sys
from dataclasses import dataclass, field

SECTOR = 512
MIB = 1 << 20

# The Go 7 geometry, measured with lpdump on 2026-09-05 and used by scripts/gsi/build-super.py.
GO7_SUPER_SIZE = 6442450944
GO7_GROUP_CAP = 6438256640
GO7_GROUP = "qti_dynamic_partitions"
GO7_METADATA_MAX_SIZE = 65536
GO7_METADATA_SLOTS = 3

# Partition attributes (metadata_format.h).
ATTR_NONE = 0x0
ATTR_READONLY = 0x1
ATTR_SLOT_SUFFIXED = 0x2
ATTR_UPDATED = 0x4
ATTR_DISABLED = 0x8
HEADER_FLAG_VIRTUAL_AB_DEVICE = 0x1
TARGET_LINEAR = 0
TARGET_ZERO = 1


class LpError(Exception):
    """A layout that cannot be built or bytes that cannot be read as an LP table."""


# ---------------------------------------------------------------------------------------------------------------------
# Writer
# ---------------------------------------------------------------------------------------------------------------------

_W_RESERVED = 4096                 # LP_PARTITION_RESERVED_BYTES
_W_GEOMETRY_SIZE = 4096            # LP_METADATA_GEOMETRY_SIZE
_W_GEOMETRY_MAGIC = 0x616C4467
_W_HEADER_MAGIC = 0x414C5030
_W_MAJOR = 10
_W_MINOR_UPDATED_ATTR = 1          # LP_METADATA_VERSION_FOR_UPDATED_ATTR
_W_MINOR_EXPANDED = 2              # LP_METADATA_VERSION_FOR_EXPANDED_HEADER
_W_GEOMETRY = struct.Struct("<II32sIII")                       # 52 bytes
_W_HEADER_V1_0 = struct.Struct("<IHHI32sI32sIIIIIIIIIIII")     # 128 bytes
_W_PARTITION = struct.Struct("<36sIIII")                       # 52 bytes
_W_EXTENT = struct.Struct("<QIQI")                             # 24 bytes
_W_GROUP = struct.Struct("<36sIQ")                             # 48 bytes
_W_DEVICE = struct.Struct("<QIIQ36sI")                         # 64 bytes
_W_HEADER_V1_2_SIZE = 256          # v1.0 + flags (4) + reserved (124)
_W_MASK_V1 = ATTR_UPDATED | ATTR_DISABLED
_W_NAME = re.compile(r"[A-Za-z0-9_.-]{1,35}\Z")


@dataclass(frozen=True)
class Geometry:
    metadata_max_size: int
    slot_count: int
    logical_block_size: int


@dataclass(frozen=True)
class BlockDevice:
    first_logical_sector: int
    alignment: int
    alignment_offset: int
    size: int
    name: str = "super"
    flags: int = 0


@dataclass(frozen=True)
class Group:
    name: str
    max_size: int = 0
    flags: int = 0


@dataclass(frozen=True)
class Extent:
    num_sectors: int
    target_data: int               # linear: first sector on the block device
    target_type: int = TARGET_LINEAR
    target_source: int = 0         # linear: block device index

    @property
    def end(self):
        return self.target_data + self.num_sectors


@dataclass
class Partition:
    name: str
    attributes: int
    group_index: int
    extents: list = field(default_factory=list)

    @property
    def size(self):
        return sum(e.num_sectors for e in self.extents) * SECTOR


@dataclass
class Metadata:
    """One table, plus the geometry it lives in. header_flags holds the virtual A/B flag."""
    geometry: Geometry
    block_devices: list
    groups: list
    partitions: list
    header_flags: int = 0
    expanded_header: bool = False   # a v1.2 (256-byte) header, required by header flags

    @property
    def minor_version(self):
        minor = _W_MINOR_EXPANDED if self.expanded_header else 0
        if any(p.attributes & _W_MASK_V1 for p in self.partitions):
            minor = max(minor, _W_MINOR_UPDATED_ATTR)   # MetadataBuilder::Export
        return minor

    @property
    def header_size(self):
        return _W_HEADER_V1_2_SIZE if self.minor_version >= _W_MINOR_EXPANDED else _W_HEADER_V1_0.size

    def partition(self, name):
        for p in self.partitions:
            if p.name == name:
                return p
        return None

    def byte_ranges(self, name):
        """[(offset into super, length)] of a logical partition, in logical order."""
        p = self.partition(name)
        if p is None:
            raise LpError(f"no partition {name}")
        return [(e.target_data * SECTOR, e.num_sectors * SECTOR) for e in p.extents]


def total_metadata_size(metadata_max_size, slots):
    """Bytes from the start of super to the end of the last backup slot (liblp GetTotalMetadataSize)."""
    return _W_RESERVED + (_W_GEOMETRY_SIZE + metadata_max_size * slots) * 2


def primary_offset(geometry, slot):
    return _W_RESERVED + 2 * _W_GEOMETRY_SIZE + slot * geometry.metadata_max_size


def backup_offset(geometry, slot):
    return _W_RESERVED + 2 * _W_GEOMETRY_SIZE + (geometry.slot_count + slot) * geometry.metadata_max_size


def _align_up(value, alignment):
    if not alignment:
        return value
    return (value + alignment - 1) // alignment * alignment


def _align_sector(dev, sector):
    """MetadataBuilder::AlignSector: the next sector on the device's alignment (in bytes, then whole sectors)."""
    return _align_up(_align_up(sector * SECTOR, dev.alignment), SECTOR) // SECTOR


def _free_regions(devices, partitions):
    """MetadataBuilder::GetFreeRegions: the gaps between allocated extents, each start aligned, per device."""
    out = []
    for i, dev in enumerate(devices):
        used = [(e.target_data, e.end) for p in partitions for e in p.extents
                if e.target_type == TARGET_LINEAR and e.target_source == i]
        used.append((dev.first_logical_sector, dev.first_logical_sector))
        last = dev.size // SECTOR
        used.append((last, last))
        used.sort()
        for prev, cur in zip(used, used[1:]):
            aligned = _align_sector(dev, prev[1])
            if aligned >= cur[0]:
                continue
            out.append((i, aligned, cur[0]))
    return out


def build_layout(partitions, *, group=GO7_GROUP, group_cap=GO7_GROUP_CAP, super_size=GO7_SUPER_SIZE,
                 metadata_max_size=GO7_METADATA_MAX_SIZE, metadata_slots=GO7_METADATA_SLOTS, block_size=4096,
                 alignment=MIB, alignment_offset=0, super_name="super", virtual_ab=True, attributes=ATTR_READONLY):
    """The table lpmake builds for

        lpmake --metadata-size M --metadata-slots S --super-name super [--virtual-ab]
               --device super:SIZE[:ALIGN:OFFSET] --group GROUP:CAP
               --partition NAME:readonly:SIZE:GROUP ...   (in the order given)

    [partitions]: (name, size in bytes) or (name, size, attributes), in table order. Each is added and grown in turn
    by liblp's allocator: the first free aligned region first, so on an empty super they follow each other, each one
    extent starting on the next alignment boundary. Raises LpError when lpmake would refuse (group cap, no space,
    bad names or sizes)."""
    if metadata_max_size < _W_HEADER_V1_2_SIZE or metadata_slots < 1:
        raise LpError("invalid metadata size or slot count")
    metadata_max_size = _align_up(metadata_max_size, SECTOR)
    if block_size < SECTOR or block_size % SECTOR:
        raise LpError(f"block size {block_size} is not a whole number of sectors")
    if alignment % SECTOR or alignment_offset % SECTOR:
        raise LpError("alignment and its offset must be whole sectors")
    if alignment_offset:
        raise LpError("an alignment offset is not supported (the Go 7's super has none)")
    if alignment and block_size and alignment % block_size and block_size % alignment:
        raise LpError("alignment and block size do not divide each other")
    if not _W_NAME.match(super_name):
        raise LpError(f"bad block device name {super_name!r}")
    reserved = total_metadata_size(metadata_max_size, metadata_slots)
    if super_size < reserved:
        raise LpError("super is smaller than its metadata")
    first = _align_up(reserved, alignment if alignment else block_size)
    if super_size < first + block_size:
        raise LpError(f"super must be at least {first + block_size} bytes")
    dev = BlockDevice(first_logical_sector=first // SECTOR, alignment=alignment, alignment_offset=alignment_offset,
                      size=super_size, name=super_name)
    groups = [Group("default", 0)]
    if group != "default":
        if not _W_NAME.match(group):
            raise LpError(f"bad group name {group!r}")
        groups.append(Group(group, group_cap))
    gi = len(groups) - 1
    md = Metadata(geometry=Geometry(metadata_max_size, metadata_slots, block_size), block_devices=[dev],
                  groups=groups, partitions=[], header_flags=HEADER_FLAG_VIRTUAL_AB_DEVICE if virtual_ab else 0,
                  expanded_header=bool(virtual_ab))
    for item in partitions:
        name, size = item[0], item[1]
        attrs = item[2] if len(item) > 2 else attributes
        if not _W_NAME.match(name):
            raise LpError(f"bad partition name {name!r}")
        if md.partition(name) is not None:
            raise LpError(f"partition {name} is listed twice")
        if attrs & ~(ATTR_READONLY | ATTR_SLOT_SUFFIXED | _W_MASK_V1):
            raise LpError(f"{name}: unsupported attributes {attrs:#x}")
        if size < 0:
            raise LpError(f"{name}: negative size")
        part = Partition(name, attrs, gi)
        md.partitions.append(part)
        _grow(md, part, _align_up(size, block_size))
    return md


def _grow(md, part, aligned_size):
    """MetadataBuilder::ResizePartition for a new (empty) partition: the group check, then GrowPartition."""
    need_bytes = aligned_size - part.size
    if need_bytes <= 0:
        return
    grp = md.groups[part.group_index]
    if grp.max_size > 0:
        used = sum(p.size for p in md.partitions if p.group_index == part.group_index)
        if used >= grp.max_size or grp.max_size - used < need_bytes:
            raise LpError(f"partition {part.name} does not fit group {grp.name}: {need_bytes} requested, "
                          f"{used} used of {grp.max_size}")
    per_block = md.geometry.logical_block_size // SECTOR
    need = need_bytes // SECTOR
    new = []
    # liblp also tries to extend a partition's last extent up to the alignment boundary first (ExtendFinalExtent);
    # a new partition has no extents, so that step never applies here.
    for dev_index, start, end in _free_regions(md.block_devices, md.partitions):
        if not need:
            break
        length = end - start
        if length % per_block:
            length = length // per_block * per_block
            if not length:
                continue
        take = min(need, length)
        new.append(Extent(take, start, TARGET_LINEAR, dev_index))
        need -= take
    if need:
        raise LpError(f"not enough free space in super for {part.name} ({need * SECTOR} bytes short)")
    part.extents.extend(new)


def empty_table(md):
    """The same table with no partitions: same geometry, block devices, groups and header flags. Written to the
    metadata slots the device does not boot from, so a fallback finds a valid, empty table."""
    return Metadata(geometry=md.geometry, block_devices=list(md.block_devices), groups=list(md.groups),
                    partitions=[], header_flags=md.header_flags, expanded_header=md.expanded_header)


def _w_name(s):
    raw = s.encode("ascii")
    if len(raw) > 36:
        raise LpError(f"name too long: {s}")
    return raw   # struct pads with zeros, as strncpy does


def serialize_geometry(g):
    """The 4096-byte geometry block (liblp SerializeGeometry)."""
    body = _W_GEOMETRY.pack(_W_GEOMETRY_MAGIC, _W_GEOMETRY.size, b"\0" * 32, g.metadata_max_size, g.slot_count,
                            g.logical_block_size)
    body = _W_GEOMETRY.pack(_W_GEOMETRY_MAGIC, _W_GEOMETRY.size, hashlib.sha256(body).digest(),
                            g.metadata_max_size, g.slot_count, g.logical_block_size)
    return body + b"\0" * (_W_GEOMETRY_SIZE - len(body))


def serialize_table(md):
    """Header and tables of one slot, unpadded (liblp SerializeMetadata)."""
    parts, exts = [], []
    for p in md.partitions:
        parts.append(_W_PARTITION.pack(_w_name(p.name), p.attributes, len(exts), len(p.extents), p.group_index))
        for e in p.extents:
            exts.append(_W_EXTENT.pack(e.num_sectors, e.target_type, e.target_data, e.target_source))
    groups = [_W_GROUP.pack(_w_name(g.name), g.flags, g.max_size) for g in md.groups]
    devs = [_W_DEVICE.pack(d.first_logical_sector, d.alignment, d.alignment_offset, d.size, _w_name(d.name), d.flags)
            for d in md.block_devices]
    blobs = [b"".join(parts), b"".join(exts), b"".join(groups), b"".join(devs)]
    counts = [(len(parts), _W_PARTITION.size), (len(exts), _W_EXTENT.size), (len(groups), _W_GROUP.size),
              (len(devs), _W_DEVICE.size)]
    tables = b"".join(blobs)
    desc, off = [], 0
    for blob, (n, size) in zip(blobs, counts):
        desc += [off, n, size]
        off += len(blob)
    minor, hsize = md.minor_version, md.header_size

    def header(checksum):
        h = _W_HEADER_V1_0.pack(_W_HEADER_MAGIC, _W_MAJOR, minor, hsize, checksum, len(tables),
                                hashlib.sha256(tables).digest(), *desc)
        if hsize > len(h):
            h += struct.pack("<I", md.header_flags) + b"\0" * (hsize - len(h) - 4)
        elif md.header_flags:
            raise LpError("header flags need the expanded (v1.2) header")
        return h

    h = header(b"\0" * 32)
    h = header(hashlib.sha256(h).digest())
    out = h + tables
    if len(out) > md.geometry.metadata_max_size:
        raise LpError(f"the table ({len(out)} bytes) does not fit a metadata slot ({md.geometry.metadata_max_size})")
    return out


def write_ranges(md, *, active_slot=0, others="empty"):
    """What to write to super for this table, in order: [(offset, bytes)]. Geometry, its copy, then every metadata
    slot's primary copy, then every backup copy, each slot padded to the metadata maximum size.

    [active_slot] gets md. [others]: "empty" (a valid table with no partitions, the installer's choice) or "same"
    (md in every slot, what lpmake writes)."""
    g = md.geometry
    if not 0 <= active_slot < g.slot_count:
        raise LpError(f"no metadata slot {active_slot}")
    if others not in ("empty", "same"):
        raise LpError("others must be 'empty' or 'same'")
    dev = md.block_devices[0]
    if dev.first_logical_sector * SECTOR < total_metadata_size(g.metadata_max_size, g.slot_count):
        raise LpError("the first logical sector lies inside the metadata")
    full = serialize_table(md).ljust(g.metadata_max_size, b"\0")
    rest = full if others == "same" else serialize_table(empty_table(md)).ljust(g.metadata_max_size, b"\0")
    geo = serialize_geometry(g)
    out = [(_W_RESERVED, geo), (_W_RESERVED + _W_GEOMETRY_SIZE, geo)]
    for where in (primary_offset, backup_offset):
        for s in range(g.slot_count):
            out.append((where(g, s), full if s == active_slot else rest))
    return out


def serialize_head(md, *, active_slot=0, others="empty"):
    """The start of super up to the first logical sector, as an image of it: the reserved 4096 zero bytes, both
    geometry copies, all slots, and zero padding (for this geometry, exactly the first 1 MiB of lpmake's image)."""
    dev = md.block_devices[0]
    buf = bytearray(dev.first_logical_sector * SECTOR)
    for off, data in write_ranges(md, active_slot=active_slot, others=others):
        buf[off:off + len(data)] = data
    return bytes(buf)


# ---------------------------------------------------------------------------------------------------------------------
# Checker (independent of the writer above: own layouts, own reading)
# ---------------------------------------------------------------------------------------------------------------------

_R_NAME_OK = re.compile(rb"[A-Za-z0-9_.-]+\Z")


def _u32(b, o):
    return int.from_bytes(b[o:o + 4], "little")


def _u64(b, o):
    return int.from_bytes(b[o:o + 8], "little")


def _cstr(raw):
    n = raw.find(b"\0")
    return raw if n < 0 else raw[:n], (n < 0 or not any(raw[n:]))


@dataclass
class SlotCopy:
    """One copy (primary or backup) of one metadata slot, as read."""
    offset: int
    ok: bool = False
    error: str = ""
    used: int = 0                  # header + tables bytes
    sha256: str = ""               # of the used bytes
    table: dict = None


@dataclass
class Report:
    ok: bool = True
    errors: list = field(default_factory=list)
    notes: list = field(default_factory=list)
    geometry: dict = None
    slots: list = field(default_factory=list)   # [{"slot", "primary", "backup", "copies_equal", "table", ...}]

    def error(self, msg):
        self.ok = False
        self.errors.append(msg)


def _read_geometry(block):
    """(geometry dict, error)"""
    if len(block) < 4096:
        return None, "geometry block is short"
    if _u32(block, 0) != 0x616C4467:
        return None, "bad geometry magic"
    size = _u32(block, 4)
    if size != 52:
        return None, f"geometry struct size {size}, expected 52"
    tmp = bytearray(block[:size])
    tmp[8:40] = bytes(32)
    if hashlib.sha256(tmp).digest() != bytes(block[8:40]):
        return None, "geometry checksum does not match"
    g = {"metadata_max_size": _u32(block, 40), "slot_count": _u32(block, 44), "logical_block_size": _u32(block, 48)}
    if g["slot_count"] == 0:
        return None, "geometry slot count is 0"
    if g["metadata_max_size"] == 0 or g["metadata_max_size"] % 512:
        return None, "geometry metadata max size is not whole sectors"
    if g["logical_block_size"] == 0 or g["logical_block_size"] % 512:
        return None, "geometry logical block size is not whole sectors"
    if any(block[52:4096]):
        return None, "geometry block has bytes after the structure"
    return g, ""


def _read_table(raw, max_size):
    """Parse one slot copy. Returns (table dict, used bytes, error)."""
    if len(raw) < 128:
        return None, 0, "too short for a header"
    if _u32(raw, 0) != 0x414C5030:
        return None, 0, "bad header magic" if any(raw[:128]) else "blank (all zero)"
    major, minor = int.from_bytes(raw[4:6], "little"), int.from_bytes(raw[6:8], "little")
    if major != 10 or minor > 2:
        return None, 0, f"unsupported version {major}.{minor}"
    hsize = _u32(raw, 8)
    if hsize != (256 if minor >= 2 else 128):
        return None, 0, f"header size {hsize} does not match version {major}.{minor}"
    tmp = bytearray(raw[:hsize])
    tmp[12:44] = bytes(32)
    if hashlib.sha256(tmp).digest() != bytes(raw[12:44]):
        return None, 0, "header checksum does not match"
    tsize = _u32(raw, 44)
    if tsize > max_size or hsize + tsize > max_size or hsize + tsize > len(raw):
        return None, 0, f"tables size {tsize} does not fit the slot"
    tables = bytes(raw[hsize:hsize + tsize])
    if hashlib.sha256(tables).digest() != bytes(raw[48:80]):
        return None, 0, "tables checksum does not match"
    descs = [(_u32(raw, 80 + 12 * i), _u32(raw, 84 + 12 * i), _u32(raw, 88 + 12 * i)) for i in range(4)]
    want = (52, 24, 48, 64)
    for i, ((off, n, esz), w) in enumerate(zip(descs, want)):
        if esz != w:
            return None, 0, f"table {i} entry size {esz}, expected {w}"
        if off > tsize or tsize - off < n * esz:
            return None, 0, f"table {i} lies outside the tables"
    flags = _u32(raw, 128) if hsize >= 132 else 0
    if hsize == 256 and any(raw[132:256]):
        return None, 0, "reserved header bytes are not zero"
    if minor < 2 and flags:
        return None, 0, "header flags on a pre-10.2 table"
    spans = sorted((off, off + n * esz) for off, n, esz in descs if n)
    for a, b in zip(spans, spans[1:]):
        if b[0] < a[1]:
            return None, 0, "tables overlap"
    t = {"major": major, "minor": minor, "header_size": hsize, "tables_size": tsize, "flags": flags,
         "partitions": [], "extents": [], "groups": [], "block_devices": [], "problems": []}
    off, n, _ = descs[3]
    for i in range(n):
        e = tables[off + 64 * i:off + 64 * (i + 1)]
        name, clean = _cstr(e[24:60])
        t["block_devices"].append({"first_logical_sector": _u64(e, 0), "alignment": _u32(e, 8),
                                   "alignment_offset": _u32(e, 12), "size": _u64(e, 16),
                                   "name": name.decode("latin-1"), "name_ok": clean and bool(_R_NAME_OK.match(name)),
                                   "flags": _u32(e, 60)})
    off, n, _ = descs[2]
    for i in range(n):
        e = tables[off + 48 * i:off + 48 * (i + 1)]
        name, clean = _cstr(e[0:36])
        t["groups"].append({"name": name.decode("latin-1"), "name_ok": clean and bool(_R_NAME_OK.match(name)),
                            "flags": _u32(e, 36), "max_size": _u64(e, 40)})
    off, n, _ = descs[1]
    for i in range(n):
        e = tables[off + 24 * i:off + 24 * (i + 1)]
        t["extents"].append({"num_sectors": _u64(e, 0), "type": _u32(e, 8), "data": _u64(e, 12),
                             "source": _u32(e, 20)})
    off, n, _ = descs[0]
    valid_attrs = 0x3 | (0xC if minor >= 1 else 0)
    for i in range(n):
        e = tables[off + 52 * i:off + 52 * (i + 1)]
        name, clean = _cstr(e[0:36])
        attrs, first, num, group = _u32(e, 36), _u32(e, 40), _u32(e, 44), _u32(e, 48)
        if attrs & ~valid_attrs:
            return None, 0, f"partition {i} has attributes {attrs:#x} not valid for version 10.{minor}"
        if first + num > len(t["extents"]):
            return None, 0, f"partition {i} extent list is out of range"
        if group >= len(t["groups"]):
            return None, 0, f"partition {i} group index is out of range"
        t["partitions"].append({"name": name.decode("latin-1"), "name_ok": clean and bool(_R_NAME_OK.match(name)),
                                "attributes": attrs, "first_extent": first, "num_extents": num, "group": group})
    for i, x in enumerate(t["extents"]):
        if x["type"] == 0 and x["source"] >= len(t["block_devices"]):
            return None, 0, f"extent {i} names block device {x['source']}, which does not exist"
        if x["type"] not in (0, 1):
            return None, 0, f"extent {i} has unknown type {x['type']}"
    return t, hsize + tsize, ""


def _check_table(t, g, super_size, require_device_alignment, where):
    """Content rules on one parsed table: [problem strings]."""
    out = []
    blk = g["logical_block_size"] // 512
    reserved_end = 4096 + (4096 + g["metadata_max_size"] * g["slot_count"]) * 2
    if not t["block_devices"]:
        out.append("no block device")
        return out
    for i, d in enumerate(t["block_devices"]):
        if not d["name_ok"]:
            out.append(f"block device {i} has a malformed name {d['name']!r}")
        if d["size"] % 512:
            out.append(f"block device {d['name']} size is not whole sectors")
        if d["alignment"] % 512 or d["alignment_offset"] % 512:
            out.append(f"block device {d['name']} alignment is not whole sectors")
    sup = t["block_devices"][0]
    if sup["first_logical_sector"] * 512 < reserved_end:
        out.append(f"first logical sector {sup['first_logical_sector']} lies inside the metadata (ends at byte "
                   f"{reserved_end})")
    if super_size is not None and sup["size"] != super_size:
        out.append(f"super size in the table is {sup['size']}, expected {super_size}")
    names = [gr["name"] for gr in t["groups"]]
    for gr in t["groups"]:
        if not gr["name_ok"]:
            out.append(f"group {gr['name']!r} has a malformed name")
    if len(set(names)) != len(names):
        out.append("group names are not unique")
    seen, runs, refs = set(), [], [0] * len(t["extents"])
    group_bytes = [0] * len(t["groups"])
    for p in t["partitions"]:
        nm = p["name"]
        if not p["name_ok"]:
            out.append(f"partition {nm!r} has a malformed name")
        if nm in seen:
            out.append(f"partition {nm} is listed twice")
        seen.add(nm)
        size = 0
        for k in range(p["first_extent"], p["first_extent"] + p["num_extents"]):
            refs[k] += 1
            x = t["extents"][k]
            size += x["num_sectors"] * 512
            if x["num_sectors"] == 0:
                out.append(f"{nm}: an empty extent")
            if x["num_sectors"] % blk:
                out.append(f"{nm}: extent of {x['num_sectors']} sectors is not whole logical blocks")
            if x["type"] != 0:
                continue
            dev = t["block_devices"][x["source"]]
            start, end = x["data"], x["data"] + x["num_sectors"]
            if start < dev["first_logical_sector"]:
                out.append(f"{nm}: extent at sector {start} lies before the first logical sector "
                           f"{dev['first_logical_sector']}")
            if end > dev["size"] // 512:
                out.append(f"{nm}: extent {start}..{end} runs past the end of {dev['name']}")
            if start % blk:
                out.append(f"{nm}: extent at sector {start} is not on a logical block boundary")
            if require_device_alignment and dev["alignment"] and (start * 512) % dev["alignment"]:
                out.append(f"{nm}: extent at sector {start} is not on the device alignment {dev['alignment']}")
            runs.append((x["source"], start, end, nm))
        p["size"] = size
        group_bytes[p["group"]] += size
    for k, n in enumerate(refs):
        if n > 1:
            out.append(f"extent {k} belongs to {n} partitions")
        elif n == 0:
            out.append(f"extent {k} belongs to no partition")
    runs.sort()
    for a, b in zip(runs, runs[1:]):
        if a[0] == b[0] and b[1] < a[2]:
            out.append(f"{a[3]} and {b[3]} share sectors {b[1]}..{min(a[2], b[2])}")
    for gi, gr in enumerate(t["groups"]):
        t["groups"][gi]["used"] = group_bytes[gi]
        if gr["max_size"] and group_bytes[gi] > gr["max_size"]:
            out.append(f"group {gr['name']} holds {group_bytes[gi]} bytes, over its cap {gr['max_size']}")
    return [f"{where}: {m}" for m in out]


def _suffix_note(t):
    names = [p["name"] for p in t["partitions"]]
    if not names:
        return "empty"
    sfx = set()
    for n in names:
        base = n[:-4] if n.endswith("-cow") else n
        sfx.add(base[-2:] if base[-2:] in ("_a", "_b") else "none")
    return "+".join(sorted(sfx))


def parse_and_validate(head, *, super_size=None, require_device_alignment=False, expected=None):
    """Check the start of a super partition (at least through the last backup slot; the first 1 MiB is enough for
    the Go 7). Returns a Report: ok is True only when both geometry copies are valid and equal, every slot's primary
    and backup copy is a valid table (magic, version, sizes, SHA-256s), primary equals backup, and every table's
    content holds (names unique and well formed, groups within caps, extents inside super and after the metadata,
    on logical block boundaries, disjoint, sizes whole blocks).

    [expected]: optional {slot: {name: size in bytes}}: the slot must hold exactly these partitions at these sizes.
    [require_device_alignment]: every extent must also start on its block device's alignment (true of a table built
    fresh by lpmake or build_layout; not of one an OTA has grown on the device)."""
    head = bytes(head)
    r = Report()
    if len(head) < 4096 * 3:
        r.error("shorter than the geometry")
        return r
    if any(head[:4096]):
        r.notes.append("the 4096 reserved bytes at the start are not zero")
    g1, e1 = _read_geometry(head[4096:8192])
    g2, e2 = _read_geometry(head[8192:12288])
    if e1:
        r.error(f"primary geometry: {e1}")
    if e2:
        r.error(f"backup geometry: {e2}")
    if not e1 and not e2 and head[4096:8192] != head[8192:12288]:
        r.error("the two geometry copies differ")
    g = g1 or g2
    r.geometry = g
    if g is None:
        return r
    m, n = g["metadata_max_size"], g["slot_count"]
    end = 12288 + 2 * n * m
    if len(head) < end:
        r.error(f"{len(head)} bytes given, the metadata runs to {end}")
        return r
    for s in range(n):
        slot = {"slot": s}
        copies = {}
        for kind, off in (("primary", 12288 + s * m), ("backup", 12288 + (n + s) * m)):
            raw = head[off:off + m]
            c = SlotCopy(offset=off)
            t, used, err = _read_table(raw, m)
            if err:
                c.error = err
                r.error(f"slot {s} {kind} @{off}: {err}")
            else:
                c.ok, c.used, c.table = True, used, t
                c.sha256 = hashlib.sha256(raw[:used]).hexdigest()
                if any(raw[used:]):
                    r.notes.append(f"slot {s} {kind}: bytes after the table are not zero")
            copies[kind] = c
            slot[kind] = c
        p, b = copies["primary"], copies["backup"]
        slot["copies_equal"] = p.ok and b.ok and head[p.offset:p.offset + p.used] == head[b.offset:b.offset + b.used]
        if p.ok and b.ok and not slot["copies_equal"]:
            r.error(f"slot {s}: primary and backup differ")
        t = p.table if p.ok else (b.table if b.ok else None)
        slot["table"] = t
        if t is not None:
            for prob in _check_table(t, g, super_size, require_device_alignment, f"slot {s}"):
                r.error(prob)
            slot["content"] = _suffix_note(t)
            if expected and s in expected:
                got = {q["name"]: q["size"] for q in t["partitions"]}
                if got != dict(expected[s]):
                    r.error(f"slot {s}: partitions {got} are not the expected {dict(expected[s])}")
        r.slots.append(slot)
    for s in r.slots:
        if s.get("content") and "_a" in s["content"] and "_b" in s["content"]:
            r.notes.append(f"slot {s['slot']} holds a mixed table ({s['content']}): stale content, not in force for "
                           "either boot slot")
    return r


def extents_of(report, slot, name):
    """[(offset into super in bytes, length in bytes)] of a logical partition in a checked slot, in logical order.
    Raises LpError when the slot did not validate or holds no such partition, or a zero extent (no backing bytes)."""
    if not report.ok:
        raise LpError("the table did not validate: " + "; ".join(report.errors[:3]))
    if not 0 <= slot < len(report.slots) or report.slots[slot]["table"] is None:
        raise LpError(f"no valid metadata slot {slot}")
    t = report.slots[slot]["table"]
    for p in t["partitions"]:
        if p["name"] == name:
            out = []
            for k in range(p["first_extent"], p["first_extent"] + p["num_extents"]):
                x = t["extents"][k]
                if x["type"] != 0:
                    raise LpError(f"{name}: extent {k} is a zero extent with no bytes in super")
                if x["source"] != 0:
                    raise LpError(f"{name}: extent {k} lies on another block device")
                out.append((x["data"] * 512, x["num_sectors"] * 512))
            return out
    raise LpError(f"slot {slot} has no partition {name}")


def describe(report):
    """Readable lines for a report."""
    lines = []
    g = report.geometry
    if g:
        lines.append(f"geometry: metadata max {g['metadata_max_size']}, slots {g['slot_count']}, "
                     f"logical block {g['logical_block_size']}")
    for s in report.slots:
        t = s["table"]
        if t is None:
            lines.append(f"slot {s['slot']}: no valid copy")
            continue
        grp = ", ".join(f"{x['name']} {x.get('used', 0):,}/{x['max_size']:,}" for x in t["groups"])
        lines.append(f"slot {s['slot']}: v{t['major']}.{t['minor']} flags {t['flags']:#x}, {s['content']}, "
                     f"primary/backup {'equal' if s['copies_equal'] else 'DIFFER'}; groups {grp}")
        for d in t["block_devices"]:
            lines.append(f"  device {d['name']}: {d['size']:,} bytes, first sector {d['first_logical_sector']}, "
                         f"alignment {d['alignment']}+{d['alignment_offset']}, flags {d['flags']:#x}")
        for p in t["partitions"]:
            ex = t["extents"][p["first_extent"]:p["first_extent"] + p["num_extents"]]
            where = ", ".join(f"{x['data'] * 512}+{x['num_sectors'] * 512}" for x in ex)
            lines.append(f"  {p['name']:<18} attrs {p['attributes']:#x} group {t['groups'][p['group']]['name']} "
                         f"size {p['size']:,} [{where}]")
    lines += [f"note: {x}" for x in report.notes]
    lines += [f"ERROR: {x}" for x in report.errors]
    lines.append("valid" if report.ok else "NOT VALID")
    return lines


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "show":
        with open(sys.argv[2], "rb") as f:
            rep = parse_and_validate(f.read(MIB))
        print("\n".join(describe(rep)))
        sys.exit(0 if rep.ok else 1)
    sys.exit(__doc__)
