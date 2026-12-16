#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
Stage the BookedOS installer's payload from this repo, so the bookedos-installer folder holds everything
it needs and can be zipped and handed out as it is (nothing is downloaded or installed on the end user's
computer, except Google's adb for Heal, which Google does not allow to be bundled).

    python3 tools/installer-stage.py                 # runtime + manifest
    python3 tools/installer-stage.py --image "BookedOS a17-... (Android 17)"

What goes into bookedos-installer/payload:
  51-edl.rules                      the Linux USB rule (the loader is fetched by the installer)
  runtime/site/                     the EDL tool (bkerler/edl at the pinned commit, unmodified) and the four pure
                                    Python packages it uses on this path: pyusb, pyserial, docopt, colorama
  runtime/macos/libusb-1.0.dylib    libusb for Intel and Apple silicon Macs (one universal file)
  runtime/licenses/                 the licences of all of the above
  python/macos-arm64, macos-x86_64  a standalone CPython 3.12 for each kind of Mac (trimmed: no tests, IDLE, Tk, pip)
  bookedos-image/                   the BookedOS image set, gzip-compressed, with its manifest: the images' hashes,
                                    their per-GiB hashes (for the device's own checksum) and what the image needs:
                                    the Onyx firmware it was built over (boot_a, dtbo_a of the reference device's
                                    stock backup) and the first system slot
  payload.sha256                    every file above except the image set, with its sha256; the installer checks it
                                    at every start

--image compresses downloads/gsi/flash (the set build-super.py made) into bookedos-image; without it the
already staged archives are kept and only their manifest is rewritten (each archive is checked to decompress
to its recorded image first).
"""
import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

BASE = Path(__file__).resolve().parents[1]   # the repository root
INST = BASE / "bookedos-installer"
PAY = INST / "payload"
EDL_CHECKOUT = BASE / "downloads/edl"
EDL_COMMIT = "2f8e89a848afaaef68997fcbcb5b178d958d497b"
EDL_VENV_SITE = EDL_CHECKOUT / ".venv/lib/python3.14/site-packages"
PURE = {   # package: (path in site-packages, version, licence file in its dist-info)
    "pyusb": (["usb"], "1.3.1", "pyusb-1.3.1.dist-info/LICENSE"),
    "pyserial": (["serial"], "3.5", None),
    "docopt": (["docopt.py"], "0.6.2", "docopt-0.6.2.dist-info/licenses"),
    "colorama": (["colorama"], "0.4.6", "colorama-0.4.6.dist-info/licenses"),
}
# The two Homebrew prefixes a machine has when it stages the kit for both kinds of Mac. Either path may
# be pointed elsewhere with BOOKEDOS_LIBUSB_ARM64 / BOOKEDOS_LIBUSB_X86_64 (and the licence file with
# BOOKEDOS_LIBUSB_COPYING), which is how an Apple-silicon-only box stages the pair: /usr/local does not
# exist there and cannot be created without sudo. **This moves a location, not a guarantee** -- the file
# found at whatever path is still put through every check that was there before: `lipo -archs` over both
# must come back exactly [arm64, x86_64], the install name rewritten, the fat output re-signed, and any
# dependency outside /usr/lib, /System/Library and @rpath rejects the stage. On 2026-12-05 the x86_64
# side came from Homebrew's own bottle for libusb 1.0.30 (tag `sonoma`, the last x86_64 macOS build of
# it), downloaded from ghcr.io and verified against the sha256 that formulae.brew.sh publishes for that
# file -- the same artefact an Intel Homebrew would have installed, just not installed into /usr/local.
def _libusb_path(which, fallback):
    return Path(os.environ.get(f"BOOKEDOS_LIBUSB_{which}", fallback))


LIBUSB = [_libusb_path("ARM64", "/opt/homebrew/Cellar/libusb/1.0.30/lib/libusb-1.0.0.dylib"),   # arm64
          _libusb_path("X86_64", "/usr/local/Cellar/libusb/1.0.30/lib/libusb-1.0.0.dylib")]    # x86_64
LIBUSB_COPYING = Path(os.environ.get("BOOKEDOS_LIBUSB_COPYING",
                                     "/opt/homebrew/Cellar/libusb/1.0.30/COPYING"))
PYTHONS = {"macos-arm64": Path.home() / ".local/share/uv/python/cpython-3.12.13-macos-aarch64-none",
           "macos-x86_64": Path.home() / ".local/share/uv/python/cpython-3.12.13-macos-x86_64-none"}
# Windows: python.org's embeddable CPython (no install, no PATH change) and Zadig (libwdi, GPL-3.0) for the one-time
# USB driver; each file pinned by SHA-256, kept in downloads/windows
WIN = BASE / "downloads/windows"
WIN_PYTHONS = {"windows-amd64": ("python-3.12.10-embed-amd64.zip", "4acbed6dd1c744b0376e3b1cf57ce906f9dc9e95e68824584c8099a63025a3c3"),
               "windows-arm64": ("python-3.12.10-embed-arm64.zip", "3065efc3d382d1cda66757ac71ade11904fa6e350f5a97eb74811acd71ba5532")}
ZADIG = ("zadig-2.9.exe", "4ecaa95df3da3621486a043aef8b3050b8bafe7c901402871e816229ef82039b")
# Zadig reads zadig.ini beside it: WinUSB preselected, every device listed (Windows Update often binds its own
# Qualcomm driver to 05C6:9008 first, and Zadig hides devices that have one), closes itself once the driver is in
ZADIG_INI = """[general]
advanced_mode = false
exit_on_success = true
log_level = 0

[device]
list_all = true
include_hubs = false
trim_whitespaces = true

[driver]
default_driver = 0
extract_only = false

[security]
disable_cert_install_alert = false
"""
PY_TRIM = ["lib/python3.12/idlelib", "lib/python3.12/tkinter", "lib/python3.12/turtledemo", "lib/python3.12/ensurepip",
           "lib/python3.12/site-packages", "lib/python3.12/lib2to3", "lib/python3.12/pydoc_data", "lib/python3.12/test",
           "lib/python3.12/idle_test", "lib/python3.12/config-3.12-darwin", "lib/tcl9", "lib/tcl9.0", "lib/tk9.0",
           "lib/itcl4.3.2", "lib/thread3.0.1", "include", "share", "lib/pkgconfig", "lib/libpython3.12.dylib",
           "lib/libpython3.dylib", "lib/libpython3.12.a"]
PY_TRIM_BIN = ["2to3", "2to3-3.12", "idle3", "idle3.12", "pip", "pip3", "pip3.12", "pydoc3", "pydoc3.12",
               "python3-config", "python3.12-config"]
FLASH = BASE / "downloads/gsi/flash"
REFERENCE_STOCK = BASE / "backups/gsi/manifest.json"     # the reference device's stock backup (2026-09-06)
LOADER_SHA = "1eadbcd4c5e64d7f7ae6b13f51f548148d53c7163fe960e50840e03daa742e73"

sys.path.insert(0, str(INST))
import bookedos as B   # noqa: E402  the installer's own gzip and hash helpers, so both sides agree
sys.path.insert(0, str(BASE / "tools" / "release"))
import release_names   # noqa: E402  release names from the identity (go7-bookedos-1.0.1), never typed by hand


def release_of(version, identity=release_names.GO7_LINEAGE):
    """the release name the staged image records (tools/release_kit.py checks the kit against it)"""
    return release_names.release_name(identity, version)


def version_of(display):
    """the version in a display name such as 'BookedOS 1.0.1 (Android 17)', or None (a development build)"""
    import re
    m = re.match(r"BookedOS ([0-9][0-9A-Za-z.]*) \(", display or "")
    return m.group(1) if m else None


def say(s):
    print("== " + s, flush=True)


def sha(p: Path) -> str:
    return B.sha256_file(p)


def fresh(d: Path):
    if d.exists():
        shutil.rmtree(d)
    d.mkdir(parents=True)


def stage_runtime():
    rev = subprocess.run(["git", "-C", str(EDL_CHECKOUT), "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()
    if rev != EDL_COMMIT:
        sys.exit(f"!! the edl checkout is at {rev}, not the pinned {EDL_COMMIT}")
    dirty = subprocess.run(["git", "-C", str(EDL_CHECKOUT), "status", "--porcelain", "edlclient"], capture_output=True, text=True).stdout.strip()
    if dirty:
        sys.exit("!! the edl checkout's edlclient has local changes; the installer ships it unmodified")
    rt = PAY / "runtime"
    fresh(rt)
    site, lic = rt / "site", rt / "licenses"
    site.mkdir()
    lic.mkdir()
    shutil.copytree(EDL_CHECKOUT / "edlclient", site / "edlclient",
                    ignore=shutil.ignore_patterns("__pycache__", "*.pyc", "TestFiles"))
    shutil.copy2(EDL_CHECKOUT / "LICENSE", lic / "edl-GPL-3.0.txt")
    (lic / "edl-SOURCE.txt").write_text(f"github.com/bkerler/edl, commit {EDL_COMMIT}, unmodified (edlclient/ is its source).\n")
    for name, (paths, version, licence) in PURE.items():
        dist = next(EDL_VENV_SITE.glob(f"{name}-*.dist-info"), None)
        if not dist or not dist.name.startswith(f"{name}-{version}."):
            sys.exit(f"!! {name} {version} is not in the edl environment")
        for rel in paths:
            src = EDL_VENV_SITE / rel
            if src.is_dir():
                shutil.copytree(src, site / rel, ignore=shutil.ignore_patterns("__pycache__", "*.pyc"))
            else:
                shutil.copy2(src, site / rel)
        if licence:
            src = EDL_VENV_SITE / licence
            if src.is_dir():
                for f in src.iterdir():
                    shutil.copy2(f, lic / f"{name}-{f.name}")
            else:
                shutil.copy2(src, lic / f"{name}-LICENSE.txt")
    (lic / "pyserial-LICENSE.txt").write_text(
        "pySerial (https://github.com/pyserial/pyserial), BSD-3-Clause licence.\n"
        "Copyright (c) 2001-2020 Chris Liechti <cliechti@gmx.net>. All rights reserved.\n"
        "Redistribution and use in source and binary forms, with or without modification, are permitted provided that\n"
        "the conditions of the BSD 3-Clause licence are met: https://opensource.org/license/bsd-3-clause\n")
    say(f"EDL tool {EDL_COMMIT[:12]} and pyusb, pyserial, docopt, colorama staged")
    # libusb, one file for both kinds of Mac
    mac = rt / "macos"
    mac.mkdir()
    out = mac / "libusb-1.0.dylib"
    archs = []
    for lib in LIBUSB:
        a = subprocess.run(["lipo", "-archs", str(lib)], capture_output=True, text=True).stdout.split()
        archs += a
    if sorted(archs) != ["arm64", "x86_64"]:
        sys.exit(f"!! need one arm64 and one x86_64 libusb, found {archs}")
    subprocess.run(["lipo", "-create", *map(str, LIBUSB), "-output", str(out)], check=True)
    subprocess.run(["install_name_tool", "-id", "@rpath/libusb-1.0.dylib", str(out)], check=True, capture_output=True)
    subprocess.run(["codesign", "--force", "--sign", "-", str(out)], check=True, capture_output=True)
    for line in subprocess.run(["otool", "-L", str(out)], capture_output=True, text=True).stdout.splitlines()[1:]:
        dep = line.strip().split(" ")[0]
        if line.rstrip().endswith(":"):
            continue   # a fat file's per-architecture header line
        if dep and not dep.startswith(("/usr/lib/", "/System/Library/", "@rpath/libusb")):
            sys.exit(f"!! libusb links {dep}, which a Mac does not have")
    shutil.copy2(LIBUSB_COPYING, lic / "libusb-LGPL-2.1.txt")
    say("libusb staged for macOS (" + " + ".join(sorted(archs)) + ")")
    # Python for macOS
    py = PAY / "python"
    fresh(py)
    for name, src in PYTHONS.items():
        dst = py / name
        shutil.copytree(src, dst, symlinks=True, ignore=shutil.ignore_patterns("__pycache__", "*.pyc"))
        for rel in PY_TRIM:
            p = dst / rel
            if p.is_symlink() or p.is_file():
                p.unlink()
            elif p.is_dir():
                shutil.rmtree(p)
        for b in PY_TRIM_BIN:
            p = dst / "bin" / b
            if p.exists() or p.is_symlink():
                p.unlink()
        for f in ("EXTERNALLY-MANAGED", "BUILD"):
            p = dst / f
            if p.is_dir():
                shutil.rmtree(p)
            elif p.exists():
                p.unlink()
        shutil.copy2(dst / "lib/python3.12/LICENSE.txt", lic / f"python-{name}-LICENSE.txt")
        r = subprocess.run([str(dst / "bin/python3"), "-I", "-c", "import ssl, zlib, ctypes, hashlib, json, sqlite3; print('ok')"],
                           capture_output=True, text=True)
        if r.stdout.strip() != "ok":
            sys.exit(f"!! the trimmed Python {name} does not start: {r.stderr[-300:]}")
        say(f"Python 3.12 for {name} staged ({du(dst)})")
    # Python for Windows: the embeddable package as python.org ships it (it cannot be started here, only checked)
    import zipfile
    for name, (zname, want) in WIN_PYTHONS.items():
        z = WIN / zname
        if not z.exists() or sha(z) != want:
            sys.exit(f"!! {z} is missing or not the pinned file")
        dst = py / name
        with zipfile.ZipFile(z) as zf:
            zf.extractall(dst)
        for need in ("python.exe", "python312.zip", "_ctypes.pyd", "_ssl.pyd", "python312._pth"):
            if not (dst / need).exists():
                sys.exit(f"!! {name}: {need} missing")
        shutil.copy2(dst / "LICENSE.txt", lic / f"python-{name}-LICENSE.txt")
        say(f"Python 3.12 for {name} staged ({du(dst)})")
    win = rt / "windows"
    fresh(win)
    z = WIN / ZADIG[0]
    if not z.exists() or sha(z) != ZADIG[1]:
        sys.exit(f"!! {z} is missing or not the pinned file")
    shutil.copy2(z, win / "zadig.exe")
    (win / "zadig.ini").write_text(ZADIG_INI)
    (lic / "zadig-NOTICE.txt").write_text("Zadig 2.9 by Pete Batard (Akeo Consulting), GPL-3.0-or-later.\n"
                                          "Source: https://github.com/pbatard/libwdi (tag v1.5.1). Unmodified.\n")
    say("Zadig staged for the Windows USB driver")


def du(p: Path) -> str:
    n = sum(f.stat().st_size for f in p.rglob("*") if f.is_file() and not f.is_symlink())
    return B.human(n)


def chunk_shas(path: Path, length: int) -> list:
    return B.chunk_hashes_of(path, length)


def requires() -> dict:
    ref = json.loads(REFERENCE_STOCK.read_text())["partitions"]
    return {"active_slot": "a", "boot_a": ref["boot_a"]["sha256"], "dtbo_a": ref["dtbo_a"]["sha256"],
            "firmware": "Onyx 4.2, 2026-04-21 (Android 13)",   # the stock Go 7's ro.build.display.id 2026-04-21_13-50_4.2-rel_0421_19324b3ea
            "source": "the Onyx firmware BookedOS was built over (a stock Go 7's boot_a and dtbo_a)"}


def flash_set(flash: Path) -> dict:
    """The images Upgrade writes, from a flash set folder. A two-slot (M3) set holds only super; the verification-off
    vbmeta_a and the fresh metadata are the legacy set's (downloads/gsi/flash), each checked against its record."""
    m = json.loads((flash / "manifest.json").read_text())
    images = dict(m["images"])
    system_sha = m.get("gsi_sha256") or m.get("logical", {}).get("system_a", {}).get("sha256")
    if m.get("layout") == "m3":
        legacy = json.loads((FLASH / "manifest.json").read_text())["images"]
        for name in ("vbmeta_a", "metadata"):
            # by name beside that manifest: its recorded absolute paths predate the 2026-11-23 folder rename
            e = dict(legacy[name], file=str(FLASH / Path(legacy[name]["file"]).name))
            if sha(Path(e["file"])) != e["sha256"]:
                sys.exit(f"!! {e['file']} does not match its record")
            images[name] = e
    for name in ("super", "vbmeta_a", "metadata"):
        if name not in images:
            sys.exit(f"!! the flash set has no {name}")
    return {"built": m.get("built"), "layout": m.get("layout", "gsi"), "system_sha256": system_sha, "images": images}


def stage_image(display: str, flash: Path):
    out = PAY / "bookedos-image"
    m = flash_set(flash)
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    new = {"built": m["built"], "display": display, "layout": m["layout"], "system_sha256": m["system_sha256"],
           "requires": requires(), "images": {}}
    if version_of(display):
        new["release"] = release_of(version_of(display))
    for name, e in m["images"].items():
        src = Path(e["file"])
        gzname = src.name + ".gz"
        dst = out / gzname
        if dst.exists():
            dst.unlink()
        raw_sha = B.gzip_file(src, dst, B.GZ_LEVEL_IMAGE)
        assert raw_sha == e["sha256"], f"{name}: the source image differs from the manifest"
        assert B.gz_content_sha(dst) == raw_sha, f"{name}: the archive does not decompress to the image"
        new["images"][name] = {"gz_file": gzname, "size": e["size"], "sha256": e["sha256"],
                               "chunk_sha256": chunk_shas(src, e["size"]),
                               "gz_size": dst.stat().st_size, "gz_sha256": sha(dst)}
        say(f"{name}: {e['size']:,} bytes -> {dst.stat().st_size:,}")
    (out / "manifest.json").write_text(json.dumps(new, indent=2))
    say(f"image staged: {display}")


def stage_any(display: str, build: str, system: Path, placeholders: Path):
    """Kit 3.4 and later (the any-firmware design): the payload carries only BookedOS's own
    parts; super is assembled on the computer with the tablet's own vendor and odm. Layout "any": system (the
    2700 MiB slot image), the 4 MiB product and system_ext placeholders, vbmeta with verification off, and a fresh
    metadata, each gzipped with its SHA-256. payload_id names the release and the system image: the signed profile
    lists identities for exactly this payload."""
    out = PAY / "bookedos-image"
    legacy = json.loads((FLASH / "manifest.json").read_text())["images"]
    srcs = {"system": system, "product": placeholders / "product_a.img", "system_ext": placeholders / "system_ext_a.img",
            "vbmeta": FLASH / Path(legacy["vbmeta_a"]["file"]).name, "metadata": FLASH / Path(legacy["metadata"]["file"]).name}
    for name in ("vbmeta", "metadata"):
        want = legacy["vbmeta_a" if name == "vbmeta" else "metadata"]["sha256"]
        if sha(srcs[name]) != want:
            sys.exit(f"!! {srcs[name]} does not match its record")
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    sys_sha = sha(system)
    rel = release_of(version_of(display))
    new = {"built": __import__("time").strftime("%Y-%m-%d %H:%M"), "display": display, "layout": "any", "build": build,
           "release": rel, "system_sha256": sys_sha, "payload_id": f"{rel}:{sys_sha[:16]}", "images": {}}
    for name, src in srcs.items():
        dst = out / (name + ".img.gz")
        raw_sha = B.gzip_file(src, dst, B.GZ_LEVEL_IMAGE)
        assert B.gz_content_sha(dst) == raw_sha, f"{name}: the archive does not decompress to the image"
        new["images"][name] = {"gz_file": dst.name, "size": src.stat().st_size, "sha256": raw_sha,
                               "gz_size": dst.stat().st_size, "gz_sha256": sha(dst)}
        say(f"{name}: {src.stat().st_size:,} bytes -> {dst.stat().st_size:,}")
    (out / "manifest.json").write_text(json.dumps(new, indent=2))
    say(f"image staged (layout any): {display}, payload {new['payload_id']}")


def restate_image():
    """Rewrite the staged image's manifest (requirements, per-GiB hashes), each archive checked against its record."""
    out = PAY / "bookedos-image"
    m = json.loads((out / "manifest.json").read_text())
    m["requires"] = requires()
    for name, e in m["images"].items():
        gz = out / e["gz_file"]
        if gz.stat().st_size != e["gz_size"] or sha(gz) != e["gz_sha256"]:
            sys.exit(f"!! {gz.name} does not match its recorded size and hash")
        tmp = PAY / ".restate.tmp"
        try:
            got = B.expand(gz, tmp, e["size"])
            if got != e["sha256"]:
                sys.exit(f"!! {gz.name} does not decompress to its recorded image")
            e["chunk_sha256"] = chunk_shas(tmp, e["size"])
        finally:
            if tmp.exists():
                tmp.unlink()
        say(f"{name}: archive checked, {len(e['chunk_sha256'])} per-GiB hashes")
    (out / "manifest.json").write_text(json.dumps(m, indent=2))
    say(f"image manifest rewritten: {m.get('display')}")


def stage_basics():
    PAY.mkdir(parents=True, exist_ok=True)
    # the loader is not shipped (the chip maker's file): the installer fetches it from a pinned commit on first start
    old = PAY / "go7_loader.bin"
    if old.exists():
        old.unlink()
    shutil.copy2(EDL_CHECKOUT / "Drivers/51-edl.rules", PAY / "51-edl.rules")
    say("Linux USB rule staged (no loader in the kit)")


def check_runtime():
    """The runtime and Python already staged, each file as payload.sha256 recorded it."""
    sums = PAY / "payload.sha256"
    if not sums.exists():
        sys.exit("!! no payload.sha256: stage the runtime first (without --keep-runtime)")
    n = 0
    for line in sums.read_text().splitlines():
        h, rel = line.split("  ", 1)
        if not rel.startswith(("runtime/", "python/")) or "__pycache__/" in rel or any(x.startswith(".") for x in rel.split("/")):
            continue
        f = PAY / rel
        if not f.is_file() or sha(f) != h:
            sys.exit(f"!! {rel} is missing or changed since it was staged")
        n += 1
    say(f"runtime kept: {n} files match payload.sha256")


def write_sums():
    lines = []
    for f in sorted(PAY.rglob("*")):
        rel = f.relative_to(PAY).as_posix()
        if not f.is_file() or f.is_symlink() or rel.startswith("bookedos-image/") or rel == "payload.sha256" \
                or any(part.startswith(".") for part in rel.split("/")) or "__pycache__/" in rel or rel.endswith(".pyc"):
            continue   # Python's caches are made on each computer, never shipped
        lines.append(f"{sha(f)}  {rel}")
    (PAY / "payload.sha256").write_text("\n".join(lines) + "\n")
    say(f"payload.sha256: {len(lines)} files")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--image", metavar="BUILD_NUMBER", help="compress a flash set into the payload; the build number it carries")
    ap.add_argument("--sums-only", action="store_true", help="only rewrite payload.sha256 (nothing restaged or re-expanded)")
    ap.add_argument("--keep-runtime", action="store_true", help="keep the staged EDL tool, libusb and Python (checked against payload.sha256) instead of restaging them")
    ap.add_argument("--flash", metavar="DIR", default=str(FLASH), help="the flash set folder (default downloads/gsi/flash)")
    ap.add_argument("--any-system", metavar="IMG", help="stage the any-firmware payload (layout any) from this 2700 MiB system image; --image gives the display name")
    ap.add_argument("--build", metavar="N", help="with --any-system: the image's build number")
    ap.add_argument("--placeholders", metavar="DIR", default=str(BASE / "downloads/gsi/release/go7-bookedos-1.0.1/flash"),
                    help="with --any-system: the folder with product_a.img and system_ext_a.img")
    a = ap.parse_args()
    if a.sums_only:
        write_sums(); return
    for d in ("backups", "logs"):
        (INST / d).mkdir(exist_ok=True)
    stage_basics()
    if a.keep_runtime:
        check_runtime()
    else:
        stage_runtime()
    if a.any_system:
        if not (a.image and a.build):
            sys.exit("!! --any-system needs --image (display name) and --build")
        stage_any(a.image, a.build, Path(a.any_system), Path(a.placeholders))
    elif a.image:
        stage_image(a.image, Path(a.flash))
    elif (PAY / "bookedos-image" / "manifest.json").exists() and \
            json.loads((PAY / "bookedos-image" / "manifest.json").read_text()).get("layout") != "any":
        restate_image()
    else:
        say("no image staged yet: run again with --image")
    write_sums()
    say(f"installer folder: {du(INST)}")


if __name__ == "__main__":
    main()
