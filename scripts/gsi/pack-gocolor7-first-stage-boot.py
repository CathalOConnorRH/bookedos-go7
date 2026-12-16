#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Build a Go Color 7 boot diagnostic from the pinned BOOX 9661 boot image."""

import argparse
import gzip
import hashlib
from pathlib import Path
import struct
import subprocess
import tempfile

STOCK_SHA = "8eabd804e9a893bdecb9617c79ac181827b6c5818756d6ef3f070b3c50cbc8e8"


def padded(data, alignment):
    return data + bytes(-len(data) % alignment)


def cpio_entries(archive):
    pos = 0
    while archive[pos:pos + 6] == b"070701":
        header = archive[pos:pos + 110]
        size = int(header[54:62], 16)
        name_size = int(header[94:102], 16)
        name = archive[pos + 110:pos + 109 + name_size]
        start = (pos + 110 + name_size + 3) & ~3
        yield header, name, archive[start:start + size]
        if name == b"TRAILER!!!":
            return
        pos = (start + size + 3) & ~3
    raise ValueError("stock ramdisk has no valid newc trailer")


def cpio_entry(header, name, data):
    header = header[:54] + f"{len(data):08x}".encode() + header[62:94] + f"{len(name)+1:08x}".encode() + header[102:]
    return padded(header + name + b"\0", 4) + padded(data, 4)


def build(stock, wrapper, avbtool, output, *, unrestricted_kmsg=False):
    image = stock.read_bytes()
    if hashlib.sha256(image).hexdigest() != STOCK_SHA:
        raise ValueError("boot image must match BOOX build 9661")
    kernel_size, _, ramdisk_size, _, second_size, _, _, page, version = struct.unpack_from("<9I", image, 8)
    recovery_size, _, _, dtb_size, _ = struct.unpack_from("<IQIIQ", image, 1632)
    if version != 2 or second_size or recovery_size:
        raise ValueError("unexpected stock boot image layout")
    ramdisk_at = page + ((kernel_size + page - 1) // page) * page
    dtb_at = ramdisk_at + ((ramdisk_size + page - 1) // page) * page
    kernel = image[page:page + kernel_size]
    dtb = image[dtb_at:dtb_at + dtb_size]
    entries = list(cpio_entries(gzip.decompress(image[ramdisk_at:ramdisk_at + ramdisk_size])))
    init_header, _, init = next(entry for entry in entries if entry[1] == b"init")
    new_inode = max(int(header[6:14], 16) for header, _, _ in entries) + 1
    wrapper_header = init_header[:6] + f"{new_inode:08x}".encode() + init_header[14:]
    files = []
    for header, name, data in entries:
        if name == b"init":
            files.append(cpio_entry(wrapper_header, b"init", wrapper.read_bytes()))
            files.append(cpio_entry(init_header, b"init.gocolor7-stock", init))
        else:
            files.append(cpio_entry(header, name, data))
    ramdisk = gzip.compress(b"".join(files), mtime=0)
    header = bytearray(image[:page])
    if unrestricted_kmsg:
        cmdline = bytes(header[64:576]).split(b"\0", 1)[0] + bytes(header[608:1632]).split(b"\0", 1)[0]
        if b"printk.devkmsg=" in cmdline:
            raise ValueError("stock command line already sets printk.devkmsg")
        cmdline += b" printk.devkmsg=on"
        if len(cmdline) >= 1536:
            raise ValueError("diagnostic command line exceeds boot header capacity")
        header[64:576] = cmdline[:512].ljust(512, b"\0")
        header[608:1632] = cmdline[512:].ljust(1024, b"\0")
    struct.pack_into("<I", header, 16, len(ramdisk))
    digest = hashlib.sha1()
    for part in (kernel, ramdisk, b"", b"", dtb):
        digest.update(part)
        digest.update(struct.pack("<I", len(part)))
    header[576:608] = digest.digest() + bytes(12)
    if output.exists():
        raise FileExistsError(output)
    with tempfile.TemporaryDirectory(dir=output.parent) as work:
        candidate = Path(work) / "boot.img"
        candidate.write_bytes(header + padded(kernel, page) + padded(ramdisk, page) + padded(dtb, page))
        subprocess.run(["python3", avbtool, "add_hash_footer", "--image", candidate,
                        "--partition_size", str(len(image)), "--partition_name", "boot",
                        "--algorithm", "NONE"], check=True)
        subprocess.run(["python3", avbtool, "verify_image", "--image", candidate], check=True)
        candidate.rename(output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("stock", "wrapper", "avbtool", "output"):
        parser.add_argument(name, type=Path)
    parser.add_argument("--unrestricted-kmsg", action="store_true", help="disable kernel log rate limiting from boot")
    build(**vars(parser.parse_args()))
