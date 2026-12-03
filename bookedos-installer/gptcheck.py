# SPDX-License-Identifier: AGPL-3.0-only
"""The partition table (GPT) read from raw sectors: both copies, their CRCs, the exact layout a device profile
allows, the Qualcomm A/B boot-control bits and the five install classes (AGREED.md, Admission 2).

Everything here reads bytes handed to it; nothing touches a device. `read(offset, length) -> bytes` is any reader:
a capture on disk, or the live device through the installer's session.
"""
import struct
import uuid
import zlib

SECTOR = 512
SIGNATURE = b"EFI PART"

# Qualcomm's A/B attribute bits live in byte 6 of the 64-bit GPT attributes (bits 48-55).
PRIORITY_SHIFT, PRIORITY_MASK = 48, 0x3
ACTIVE_BIT = 1 << 50
RETRY_SHIFT, RETRY_MASK = 51, 0x7
SUCCESSFUL_BIT = 1 << 54
UNBOOTABLE_BIT = 1 << 55

CLASSES = ("written", "retained_identity", "retained_unused", "preserved_inactive", "unit_unique")


class GptError(Exception):
    """The table is unreadable, inconsistent or not the layout the profile allows."""


def _crc(data: bytes) -> int:
    return zlib.crc32(data) & 0xFFFFFFFF


def parse_header(sector: bytes, where: str) -> dict:
    if len(sector) < 92 or sector[:8] != SIGNATURE:
        raise GptError(f"{where}: no GPT signature")
    (rev, hsize, hcrc, _r, my_lba, alt_lba, first, last, guid, ent_lba, n, esize, ecrc) = struct.unpack(
        "<IIIIQQQQ16sQIII", sector[8:92])
    if hsize < 92 or hsize > len(sector):
        raise GptError(f"{where}: header size {hsize} out of range")
    raw = bytearray(sector[:hsize])
    raw[16:20] = b"\0\0\0\0"
    if _crc(bytes(raw)) != hcrc:
        raise GptError(f"{where}: header CRC does not match")
    if esize < 128 or esize % 8 or n == 0 or n > 4096:
        raise GptError(f"{where}: entry array shape {n} x {esize} not supported")
    return {"revision": rev, "header_size": hsize, "my_lba": my_lba, "alternate_lba": alt_lba,
            "first_usable": first, "last_usable": last, "disk_guid": str(uuid.UUID(bytes_le=guid)),
            "entries_lba": ent_lba, "entries": n, "entry_size": esize, "entries_crc": ecrc}


def parse_entries(array: bytes, h: dict, where: str) -> list:
    if _crc(array) != h["entries_crc"]:
        raise GptError(f"{where}: entry array CRC does not match")
    out = []
    for i in range(h["entries"]):
        e = array[i * h["entry_size"]:(i + 1) * h["entry_size"]]
        type_guid, uniq, first, last, attrs = struct.unpack("<16s16sQQQ", e[:56])
        if type_guid == b"\0" * 16:
            continue
        name = e[56:128].decode("utf-16-le", "replace").split("\0", 1)[0]
        if last < first:
            raise GptError(f"{where}: entry {i} ({name}) ends before it starts")
        out.append({"index": i, "name": name, "type": str(uuid.UUID(bytes_le=type_guid)),
                    "guid": str(uuid.UUID(bytes_le=uniq)), "first_lba": first, "last_lba": last,
                    "offset": first * SECTOR, "size": (last - first + 1) * SECTOR, "attrs": attrs})
    return out


def read_gpt(read, disk_bytes: int) -> dict:
    """Both copies, each checked on its own (header CRC, array CRC, self-references), then against each other.
    Raises GptError on any disagreement; returns the primary's view."""
    if disk_bytes % SECTOR:
        raise GptError("disk size is not a whole number of 512-byte sectors")
    last_lba = disk_bytes // SECTOR - 1
    mbr = read(0, SECTOR)
    if mbr[510:512] != b"\x55\xaa" or mbr[450] != 0xEE:
        raise GptError("sector 0 is not a protective MBR")
    ph = parse_header(read(SECTOR, SECTOR), "primary GPT")
    if ph["my_lba"] != 1 or ph["alternate_lba"] != last_lba:
        raise GptError("primary GPT header does not point at itself and the last sector")
    asize = ph["entries"] * ph["entry_size"]
    pe = parse_entries(read(ph["entries_lba"] * SECTOR, asize), ph, "primary GPT")
    bh = parse_header(read(last_lba * SECTOR, SECTOR), "backup GPT")
    if bh["my_lba"] != last_lba or bh["alternate_lba"] != 1:
        raise GptError("backup GPT header does not point at itself and sector 1")
    be = parse_entries(read(bh["entries_lba"] * SECTOR, bh["entries"] * bh["entry_size"]), bh, "backup GPT")
    same = ("first_usable", "last_usable", "disk_guid", "entries", "entry_size", "entries_crc")
    if any(ph[k] != bh[k] for k in same) or pe != be:
        raise GptError("the primary and backup GPT disagree")
    if ph["entries_lba"] * SECTOR + asize > ph["first_usable"] * SECTOR:
        raise GptError("primary entry array overlaps the usable area")
    if bh["entries_lba"] * SECTOR + asize > last_lba * SECTOR or bh["entries_lba"] <= ph["last_usable"]:
        raise GptError("backup entry array is not between the usable area and the backup header")
    _sane(pe, ph)
    return {"header": ph, "backup_header": bh, "entries": pe, "by_name": {e["name"]: e for e in pe},
            "disk_bytes": disk_bytes}


def _sane(entries: list, h: dict):
    names, guids = set(), set()
    for e in entries:
        if not e["name"] or e["name"] in names:
            raise GptError(f"partition name {e['name']!r} empty or repeated")
        if e["guid"] in guids:
            raise GptError(f"partition {e['name']} repeats another partition's unique GUID")
        names.add(e["name"])
        guids.add(e["guid"])
        if e["first_lba"] < h["first_usable"] or e["last_lba"] > h["last_usable"]:
            raise GptError(f"partition {e['name']} lies outside the usable area")
    span = sorted((e["first_lba"], e["last_lba"], e["name"]) for e in entries)
    for (a0, a1, an), (b0, b1, bn) in zip(span, span[1:]):
        if b0 <= a1:
            raise GptError(f"partitions {an} and {bn} overlap")


DISK_SLACK = 1 << 30      # how far a unit's storage may differ from the profile's in size


def check_layout(gpt: dict, layout: dict):
    """The exact physical layout from the profile: {name: [offset, size]} plus disk_bytes and the sector size.
    Any entry added, missing, moved or resized refuses, with one allowance: 64 GB eMMC parts differ in exact size
    between suppliers (2026-12-03, a user's SCA64G is 8 MiB smaller than the unit the profile was made on; all 80
    partitions matched except userdata). The last partition (userdata) may then differ in size only, keeping its
    offset and the same distance to the end of the disk (the backup GPT); every other partition stays exact."""
    want, have = layout["partitions"], gpt["by_name"]
    last = max(want, key=lambda n: want[n][0])
    if gpt["disk_bytes"] != layout["disk_bytes"]:
        gap = layout["disk_bytes"] - sum(want[last])
        e = have.get(last)
        if (abs(gpt["disk_bytes"] - layout["disk_bytes"]) > DISK_SLACK or e is None or e["offset"] != want[last][0]
                or gpt["disk_bytes"] - (e["offset"] + e["size"]) != gap):
            raise GptError(f"disk is {gpt['disk_bytes']} bytes; the profile expects {layout['disk_bytes']}")
        want = dict(want, **{last: [e["offset"], e["size"]]})
    extra = sorted(set(have) - set(want))
    missing = sorted(set(want) - set(have))
    if extra or missing:
        raise GptError(f"partition table differs from the profile (extra {extra}, missing {missing})")
    for n, (off, size) in want.items():
        e = have[n]
        if (e["offset"], e["size"]) != (off, size):
            raise GptError(f"partition {n} is at {e['offset']}+{e['size']}; the profile expects {off}+{size}")


def ab_bits(attrs: int) -> dict:
    return {"priority": (attrs >> PRIORITY_SHIFT) & PRIORITY_MASK, "active": bool(attrs & ACTIVE_BIT),
            "retry": (attrs >> RETRY_SHIFT) & RETRY_MASK, "successful": bool(attrs & SUCCESSFUL_BIT),
            "unbootable": bool(attrs & UNBOOTABLE_BIT)}


def boot_control(gpt: dict) -> dict:
    """The active suffix from boot_a/boot_b: exactly one active, bootable and marked successful, with the other
    slot's state reported. Raises GptError when it cannot be established positively."""
    by = gpt["by_name"]
    if "boot_a" not in by or "boot_b" not in by:
        raise GptError("no boot_a/boot_b pair")
    a, b = ab_bits(by["boot_a"]["attrs"]), ab_bits(by["boot_b"]["attrs"])
    if a["active"] == b["active"]:
        raise GptError("not exactly one slot is marked active")
    suffix, cur, other = ("_a", a, b) if a["active"] else ("_b", b, a)
    if cur["unbootable"] or not cur["successful"]:
        raise GptError(f"the active slot {suffix} is not marked bootable and successful")
    return {"suffix": suffix, "active": cur, "inactive": other, "inactive_suffix": "_b" if suffix == "_a" else "_a"}


def classify(gpt: dict, suffix: str, classes: dict) -> dict:
    """Map every partition to one of CLASSES from the profile's per-suffix table:
    classes = {"written": [...], "retained_identity": [...], "retained_unused": [...], "unit_unique": [...]}
    using "<s>" for the active suffix and "<o>" for the other one; every A/B base not named for <s> falls to
    preserved_inactive only when the profile lists it as "<o>". A name in no class, or in two, refuses."""
    other = "_b" if suffix == "_a" else "_a"
    seen = {}
    for cls in CLASSES:
        for pat in classes.get(cls, []):
            name = pat.replace("<s>", suffix).replace("<o>", other)
            if name in seen:
                raise GptError(f"profile names {name} in both {seen[name]} and {cls}")
            seen[name] = cls
    names = set(gpt["by_name"])
    unknown = sorted(names - set(seen))
    absent = sorted(set(seen) - names)
    if unknown or absent:
        raise GptError(f"partitions not classified by the profile: {unknown}; classified but absent: {absent}")
    return seen
