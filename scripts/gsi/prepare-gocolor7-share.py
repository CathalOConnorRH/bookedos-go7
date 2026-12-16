#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Remove test-host ADB authorization from a pinned Color 7 package."""

import argparse
import json
import mmap
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "bookedos-installer"))
import color7  # noqa: E402
import lpmeta  # noqa: E402


def clone(source, target):
    option = "-c" if sys.platform == "darwin" else "--reflink=auto"
    subprocess.run(["cp", option, source, target], check=True)


def prepare(original, source, target, debugfs, e2fsck):
    if target.exists():
        raise FileExistsError(target)
    target.parent.mkdir(parents=True, exist_ok=True)
    manifest, system_sha, _, _ = color7.package_pin(source)
    if color7.file_hash(original) != system_sha:
        raise ValueError("the raw system image does not match the pinned package")
    color7.verify_package(source, manifest["logical"]["vendor_a"]["sha256"])
    color7.read_android17_boot(source)
    with tempfile.TemporaryDirectory(dir=target.parent) as work:
        work = Path(work)
        sanitized = work / "system.img"
        clone(original, sanitized)

        def read(path):
            return subprocess.check_output([debugfs, "-R", f"cat {path}", sanitized], stderr=subprocess.DEVNULL)

        key_path = "/system/product/etc/security/adb_keys"
        key_record = read(key_path)
        fields = key_record.split()
        if not fields or not 700 <= len(fields[0]) <= 750:
            raise ValueError("the package is missing its test ADB key")
        key = fields[0]
        # Scrub the allocated content first so the deleted file cannot be recovered from free blocks.
        with sanitized.open("r+b") as handle, mmap.mmap(handle.fileno(), 0) as data:
            offset = data.find(key_record)
            if offset < 0 or data.find(key, offset + len(key)) != -1:
                raise ValueError("the test ADB key has an unexpected layout")
            data[offset:offset + len(key_record)] = bytes(len(key_record))

        commands = [f"rm {key_path}"]
        for index, (area, prop, mode) in enumerate((
            ("/system/build.prop", b"persist.sys.usb.config", "0100600"),
            ("/system/product/etc/build.prop", b"persist.vendor.usb.config", "0100644"),
        )):
            props = read(area)
            line = prop + b"=adb\n"
            if props.count(line) != 1:
                raise ValueError(f"{area} has an unexpected USB debugging setting")
            (work / f"props-{index}").write_bytes(props.replace(line, b""))
            commands += [
                f"rm {area}", f"write props-{index} {area}", f"set_inode_field {area} mode {mode}",
                f"ea_set -f label {area} security.selinux",
            ]
        (work / "label").write_bytes(b"u:object_r:system_file:s0\0")
        (work / "commands").write_text("\n".join(commands) + "\n")
        subprocess.run([debugfs, "-w", "-f", "commands", sanitized.name], cwd=work, check=True)
        subprocess.run([e2fsck, "-fn", sanitized], check=True)
        system_props = read("/system/build.prop")
        product_props = read("/system/product/etc/build.prop")
        if (read(key_path) or b"ro.adb.secure=1\n" not in system_props
                or b"persist.sys.usb.config=adb\n" in system_props
                or b"persist.vendor.usb.config=adb\n" in product_props):
            raise ValueError("the share image still contains test ADB configuration")

        package = work / "package"
        package.mkdir()
        super_path = package / "super.img"
        clone(source / "super.img", super_path)
        with super_path.open("r+b") as dst, original.open("rb") as old, sanitized.open("rb") as new:
            meta = lpmeta.parse_and_validate(dst.read(color7.HEAD_SIZE), super_size=color7.SUPER_SIZE)
            if not meta.ok:
                raise ValueError("the pinned Color 7 super metadata could not be read")
            [(start, size)] = lpmeta.extents_of(meta, 0, "system_a")
            offset = 0
            while offset < size:
                before, after = old.read(color7.CHUNK), new.read(color7.CHUNK)
                if len(before) != len(after) or not before:
                    raise ValueError("the share system image ended unexpectedly")
                if before != after:
                    for pos in range(0, len(before), 4096):
                        if before[pos:pos + 4096] != after[pos:pos + 4096]:
                            dst.seek(start + offset + pos)
                            dst.write(after[pos:pos + 4096])
                offset += len(before)
        with super_path.open("rb") as stream, mmap.mmap(stream.fileno(), 0, access=mmap.ACCESS_READ) as data:
            if data.find(key) != -1:
                raise ValueError("the developer ADB key is still present in super")
        manifest["logical"]["system_a"]["sha256"] = color7.file_hash(sanitized)
        manifest["super"]["sha256"] = color7.file_hash(super_path)
        shutil.copyfile(source / "boot_a.img", package / "boot_a.img")
        (package / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
        if target.exists():
            raise FileExistsError(target)
        package.rename(target)
        print(manifest["logical"]["system_a"]["sha256"])
        print(manifest["super"]["sha256"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("original", "source", "target"):
        parser.add_argument(name, type=Path)
    parser.add_argument("--debugfs", default="debugfs")
    parser.add_argument("--e2fsck", default="e2fsck")
    args = parser.parse_args()
    prepare(**vars(args))


if __name__ == "__main__":
    main()
