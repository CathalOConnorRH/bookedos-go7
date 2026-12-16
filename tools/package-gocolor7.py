#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Package the Color 7 share image and installer as a standalone ZIP."""

import argparse
import hashlib
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
INSTALLER = ROOT / "bookedos-installer"
sys.path.insert(0, str(INSTALLER))

import color7  # noqa: E402

VENDOR_SHA = "36ade25e70c7273e54c62cfabdd1102ba0bad74687c79ac85d2639b17c96e7fd"


def package(image, support, output):
    if output.exists():
        raise FileExistsError(output)
    _, system_sha, _, _ = color7.package_pin(image)
    if system_sha != color7.ANDROID17_SHARE_SYSTEM_SHA:
        raise ValueError("the bundle requires the pinned Color 7 share image")
    color7.verify_package(image, VENDOR_SHA)
    color7.read_android17_boot(image)
    color7.read_support(support)

    files = [
        (INSTALLER / "COLOR7-QUICKSTART.md", "README.md"),
        (ROOT / "LICENSE", "LICENSE"),
    ]
    files.extend((path, f"installer-files/{path.name}") for path in sorted(INSTALLER.glob("*.py")))
    files.extend(
        (image / name, f"installer-files/payload/color7-image/{name}")
        for name in ("manifest.json", "super.img", color7.ANDROID17_BOOT_FILE)
    )
    files.extend(
        (support / f"{name}.img.gz", f"installer-files/payload/bookedos-image/{name}.img.gz")
        for name in sorted(color7.SUPPORT)
    )
    payload = INSTALLER / "payload"
    files.append((payload / "51-edl.rules", "installer-files/payload/51-edl.rules"))
    for path in sorted((payload / "runtime").rglob("*")):
        if path.is_file() and not path.is_symlink() and path.suffix != ".pyc" and path.name != ".DS_Store":
            files.append((path, "installer-files/payload/" + path.relative_to(payload).as_posix()))

    output.parent.mkdir(parents=True, exist_ok=True)
    incomplete = output.with_name(output.name + ".partial")
    with zipfile.ZipFile(incomplete, "x", zipfile.ZIP_DEFLATED, compresslevel=4) as archive:
        sums = []
        for source, name in files:
            digest = hashlib.sha256()
            info = zipfile.ZipInfo.from_file(source, f"{output.stem}/{name}")
            info.compress_type = zipfile.ZIP_DEFLATED
            with source.open("rb") as stream, archive.open(info, "w", force_zip64=True) as member:
                for chunk in iter(lambda: stream.read(4 << 20), b""):
                    digest.update(chunk)
                    member.write(chunk)
            sums.append(f"{digest.hexdigest()}  {name}\n")
        archive.writestr(f"{output.stem}/SHA256SUMS", "".join(sums))
    with zipfile.ZipFile(incomplete) as archive:
        damaged = archive.testzip()
        if damaged is not None:
            raise ValueError(f"ZIP readback failed for {damaged}")
    incomplete.rename(output)
    output.with_name(output.name + ".sha256").write_text(f"{color7.file_hash(output)}  {output.name}\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for argument in ("image", "support", "output"):
        parser.add_argument(argument, type=Path)
    package(**vars(parser.parse_args()))
