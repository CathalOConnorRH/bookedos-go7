# SPDX-License-Identifier: AGPL-3.0-only
"""Assemble BookedOS's super image on this computer (AGREED.md, Assembly and writing): BookedOS's system twice
(running and spare) and its placeholders from the kit, the device's own vendor and odm from the verified capture,
named for the slot the device runs from. The finished image is checked independently (its table parsed fresh,
every logical partition hashed back through it) before anything is written to a device.

Vendor transforms are per qualified input only:
  "none"            the captured vendor goes in byte for byte (4.3.1);
  {"blockpatch": …}  a short list of 4 KiB blocks, each checked against its original's SHA-256, then replaced; the
                     result must hash to the qualified output (4.2: the /data fstab without dirsync).
"""
import base64
import hashlib
from pathlib import Path

import lpmeta

BLOCK = 4096
LP_HEAD = 1 << 20          # the table area lpmake leaves before the first partition (1 MiB alignment)


class AssembleError(Exception):
    pass


def order(suffix: str) -> list:
    return [f"system{suffix}", "system_x", f"vendor{suffix}", f"odm{suffix}", f"product{suffix}",
            f"system_ext{suffix}"]


def file_reader(path):
    f = open(path, "rb")

    def r(off, n):
        f.seek(off)
        d = f.read(n)
        if len(d) != n:
            raise AssembleError(f"{path}: short read at {off}")
        return d
    r.size = Path(path).stat().st_size
    r.close = f.close
    return r


def apply_transform(reader, size, transform):
    """reader(offset, length) of the transformed image."""
    if transform in (None, "none"):
        return reader
    if not isinstance(transform, dict) or "blockpatch" not in transform:
        raise AssembleError(f"vendor transform {transform!r} is not supported by this installer")
    patch = {}
    for b in transform["blockpatch"]:
        blk = int(b["block"])
        old = reader(blk * BLOCK, BLOCK)
        if hashlib.sha256(old).hexdigest() != b["old_sha256"]:
            raise AssembleError(f"vendor block {blk} is not the qualified input; the transform does not apply")
        new = base64.b64decode(b["new"])
        if len(new) != BLOCK:
            raise AssembleError("a vendor patch block is not 4 KiB")
        patch[blk] = new

    def r(off, n):
        out = bytearray(reader(off, n))
        first, last = off // BLOCK, (off + n - 1) // BLOCK
        for blk in range(first, last + 1):
            if blk in patch:
                a = max(off, blk * BLOCK)
                z = min(off + n, (blk + 1) * BLOCK)
                out[a - off:z - off] = patch[blk][a - blk * BLOCK:z - blk * BLOCK]
        return bytes(out)
    r.size = size
    return r


def sha_reader(reader, size, chunk=16 << 20):
    h = hashlib.sha256()
    for pos in range(0, size, chunk):
        h.update(reader(pos, min(chunk, size - pos)))
    return h.hexdigest()


def make_blockpatch(stock_path, fixed_path):
    """The transform entry that turns the stock image into the fixed one (a maintainer tool)."""
    a, b = file_reader(stock_path), file_reader(fixed_path)
    if a.size != b.size:
        raise AssembleError("the two images differ in size")
    out = []
    for blk in range(a.size // BLOCK):
        x, y = a(blk * BLOCK, BLOCK), b(blk * BLOCK, BLOCK)
        if x != y:
            out.append({"block": blk, "old_sha256": hashlib.sha256(x).hexdigest(),
                        "new": base64.b64encode(y).decode()})
    return {"blockpatch": out, "input_sha256": sha_reader(a, a.size), "output_sha256": sha_reader(b, b.size)}


class Plan:
    """What goes where in super, with the expected SHA-256 of every logical partition."""

    def __init__(self, suffix, active_slot, sources, others="empty"):
        self.suffix, self.active_slot, self.others = suffix, active_slot, others
        names = order(suffix)
        missing = [n for n in names if n not in sources]
        if missing:
            raise AssembleError(f"no source for {missing}")
        self.sources = sources                       # name -> (reader, size, sha256)
        try:
            self.md = lpmeta.build_layout([(n, sources[n][1]) for n in names])
        except lpmeta.LpError as e:
            raise AssembleError(f"the partitions do not fit in super: {e}")
        self.head = lpmeta.serialize_head(self.md, active_slot=active_slot, others=others)
        if len(self.head) > LP_HEAD:
            raise AssembleError("the table area is larger than expected")

    def extents(self, name):
        return self.md.byte_ranges(name)

    def writes(self):
        """(offset in super, length, name) for every payload extent, then the table area last (AGREED.md)."""
        out = [(off, ln, n) for n in order(self.suffix) for off, ln in self.extents(n)]
        return out + [(0, len(self.head), "lp-head")]

    def bytes_at(self, name, logical_off, n):
        if name == "lp-head":
            return self.head[logical_off:logical_off + n]
        reader, size, _ = self.sources[name]
        if logical_off >= size:
            return b"\0" * n
        k = min(n, size - logical_off)
        return reader(logical_off, k) + b"\0" * (n - k)


def build(suffix, active_slot, system, product, system_ext, vendor, odm, others="empty"):
    """Each argument after the slot is (reader, size, expected sha256 or None)."""
    sources = {f"system{suffix}": system, "system_x": system, f"vendor{suffix}": vendor, f"odm{suffix}": odm,
               f"product{suffix}": product, f"system_ext{suffix}": system_ext}
    return Plan(suffix, active_slot, sources, others)


def materialize(plan: Plan, out_path, progress=lambda *_: None):
    """Write the whole super image to a host file (unwritten space stays zero), then check it independently."""
    size = lpmeta.GO7_SUPER_SIZE
    with open(out_path, "wb") as f:
        f.truncate(size)
        for off, ln, name in plan.writes():
            pos = 0
            logical_base = 0
            if name != "lp-head":
                # the logical offset of this extent within its partition
                for o, l in plan.extents(name):
                    if o == off:
                        break
                    logical_base += l
            while pos < ln:
                k = min(16 << 20, ln - pos)
                f.seek(off + pos)
                f.write(plan.bytes_at(name, logical_base + pos, k))
                pos += k
            progress(name)
        f.flush()
    return verify_image(plan, out_path)


def verify_image(plan: Plan, path):
    """Parse the table fresh and hash every logical partition through it; equal to the plan's sources."""
    img = file_reader(path)
    try:
        rep = lpmeta.parse_and_validate(img(0, LP_HEAD), super_size=lpmeta.GO7_SUPER_SIZE,
                                        require_device_alignment=True,
                                        expected={plan.active_slot: {n: -(-plan.sources[n][1] // BLOCK) * BLOCK
                                                                     for n in order(plan.suffix)}})
        if not rep.ok:
            raise AssembleError("the assembled table does not validate: " + "; ".join(rep.errors[:3]))
        for s in rep.slots:
            if plan.others == "empty" and s["slot"] != plan.active_slot and s["table"] and s["table"]["partitions"]:
                raise AssembleError(f"metadata slot {s['slot']} is not empty")
        got = {}
        for name in order(plan.suffix):
            reader, size, want = plan.sources[name]
            ext = lpmeta.extents_of(rep, plan.active_slot, name)
            h = hashlib.sha256()
            left = size
            for off, ln in ext:
                take = min(ln, left)
                for p in range(0, take, 16 << 20):
                    h.update(img(off + p, min(16 << 20, take - p)))
                left -= take
            got[name] = h.hexdigest()
            if want and got[name] != want:
                raise AssembleError(f"{name} in the assembled image does not match its source")
        return got
    finally:
        img.close()
