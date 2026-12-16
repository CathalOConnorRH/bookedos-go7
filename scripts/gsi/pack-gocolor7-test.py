#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Assemble and verify a slot-A Color 7 test super image offline."""

import argparse
import gzip
import hashlib
import json
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "bookedos-installer"))
import color7
import lpmeta

SUPER_SIZE = 4 * (1 << 30)
GROUP = "qti_dynamic_partitions_a"
# Group size and membership from the Color 7 build 9661 OTA payload manifest.
GROUP_CAP = 4290772992
VENDOR_SHA = "36ade25e70c7273e54c62cfabdd1102ba0bad74687c79ac85d2639b17c96e7fd"
PLACEHOLDERS = {
    "product": "9dd3fd43621d69980a7f93b92e1035aab9da4101841937f4598861460e60b1bc",
    "system_ext": "bccbe1acc337553c0c32caee20d0e8c0cb8bda0af11444aaff81c418a59b25c5",
}
CHUNK = 4 << 20


def digest(stream, length=None):
    sha = hashlib.sha256()
    while length is None or length > 0:
        data = stream.read(CHUNK if length is None else min(CHUNK, length))
        if not data:
            if length:
                raise ValueError("short read while verifying image")
            break
        sha.update(data)
        if length is not None:
            length -= len(data)
    return sha.hexdigest()


def file_digest(path):
    with path.open("rb") as stream:
        return digest(stream)


def assemble(system, vendor, placeholders, destination, android17_boot=None):
    if file_digest(vendor) != VENDOR_SHA:
        raise ValueError("vendor image does not match the Go Color 7 build 9661 OTA")
    debugfs = shutil.which("debugfs") or "/opt/homebrew/opt/e2fsprogs/sbin/debugfs"
    profile = subprocess.check_output(
        [debugfs, "-R", "cat /system/etc/epdbridge.device", system],
        text=True, stderr=subprocess.DEVNULL,
    )
    if profile.strip() != "gocolor7":
        raise ValueError("system image does not select the Go Color 7 profile")

    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=destination.parent) as temp:
        work = Path(temp)
        sources = {"system_a": system, "vendor_a": vendor}
        for name, expected in PLACEHOLDERS.items():
            path = work / f"{name}.img"
            with gzip.open(placeholders / f"{name}.img.gz", "rb") as stream, path.open("wb") as out:
                data = stream.read(CHUNK + 1)
                if len(data) != CHUNK or hashlib.sha256(data).hexdigest() != expected:
                    raise ValueError(f"{name} placeholder does not match the BookedOS 1.1.7 kit")
                out.write(data)
            sources[f"{name}_a"] = path
        sizes = {name: path.stat().st_size for name, path in sources.items()}
        if any(size % 4096 for size in sizes.values()):
            raise ValueError("logical images must be whole 4096-byte blocks")
        # Slot A only. The geometry and slot-A group were confirmed with stock Color 7 lpdump.
        layout = lpmeta.build_layout(
            sizes.items(), group=GROUP, group_cap=GROUP_CAP, super_size=SUPER_SIZE,
            metadata_max_size=65536, metadata_slots=3, alignment=1 << 20,
        )
        head = lpmeta.serialize_head(layout)
        image = work / "super.img"
        with image.open("wb") as out:
            out.truncate(SUPER_SIZE)
            for name, path in sources.items():
                [(offset, length)] = layout.byte_ranges(name)
                if length != sizes[name]:
                    raise ValueError(f"unexpected extent size for {name}")
                out.seek(offset)
                with path.open("rb") as stream:
                    shutil.copyfileobj(stream, out, CHUNK)
            out.seek(0)
            out.write(head)
        hashes = {}
        with image.open("rb") as stream:
            report = lpmeta.parse_and_validate(
                stream.read(len(head)), super_size=SUPER_SIZE, require_device_alignment=True,
                expected={slot: sizes if slot == 0 else {} for slot in range(layout.geometry.slot_count)},
            )
            if not report.ok:
                raise ValueError("; ".join(report.errors))
            for name, path in sources.items():
                [(offset, length)] = lpmeta.extents_of(report, 0, name)
                stream.seek(offset)
                actual = digest(stream, length)
                if actual != file_digest(path):
                    raise ValueError(f"{name} differs from its source")
                hashes[name] = {"size": length, "sha256": actual}

        manifest = {
            "device": "GoColor7", "slot": "a", "flash_ready": False,
            "flash_blockers": [
                "Qualify the programmer against the live device and capture a verified stock backup.",
                "Confirm the virtual A/B snapshot state and account for both metadata slots before writing super.",
            ],
            "super": {"file": "super.img", "size": SUPER_SIZE, "sha256": file_digest(image)},
            "logical": hashes, "group": GROUP, "group_cap": GROUP_CAP,
        }
        package = work / "package"
        package.mkdir()
        image.rename(package / image.name)
        (package / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
        if android17_boot is not None:
            shutil.copyfile(android17_boot, package / color7.ANDROID17_BOOT_FILE)
            color7.read_android17_boot(package)
        package.rename(destination)
        print(destination / "manifest.json")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android17-boot", type=Path, help="include the pinned Android 17 boot_a for stock-first install")
    for name in ("system", "vendor", "placeholders", "destination"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    if args.destination.exists():
        parser.error(f"{args.destination} already exists")
    assemble(args.system, args.vendor, args.placeholders, args.destination, args.android17_boot)


if __name__ == "__main__":
    main()
