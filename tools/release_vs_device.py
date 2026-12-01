#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Does a built no-Google image carry what the Go 7 runs? (BookedOS 1.0.0, docs/RELEASE-1.0.0.md)

Two comparisons, by sha256:
  apps   every BookedOS package (com.bookedos.*, Jelly, our overlays): the APK the device RUNS
         (an update installed over the system copy counts, `pm path`) against the image's system copy (the path the
         device's own dumpsys gives for the system package).
  files  every file the recipe placed and checked (the "mode ok, label ok" lines of its log) against the device's
         /system copy.

    python3 -I tools/release_vs_device.py <image.img> <build.log> [serial]

A difference is listed with both hashes. Expected differences (the release switch: build.prop, product build.prop,
epd.conf.default, version.json; the adb key) are named as such and do not fail the run.
"""
import hashlib, re, subprocess, sys, tempfile, os

DEBUGFS = "/usr/local/opt/e2fsprogs/sbin/debugfs"
EXPECTED = {"/system/build.prop": "release build number and USB line", "/system/product/etc/build.prop": "release version",
            "/system/etc/booxos/epd.conf.default": "release: adb_root=0",
            "/system/etc/bookedos/version.json": "the new version 1.0.0"}
OURS = re.compile(r"^(com\.bookedos\.|org\.lineageos\.jelly$)")


def adb(serial, cmd):
    return subprocess.run(["adb", *(["-s", serial] if serial else []), "shell", cmd], capture_output=True, text=True).stdout


def img_sha(img, path):
    with tempfile.NamedTemporaryFile(delete=False) as t:
        name = t.name
    try:
        r = subprocess.run([DEBUGFS, "-R", f"dump {path} {name}", img], capture_output=True, text=True)
        if os.path.getsize(name) == 0 and "not found" in (r.stderr + r.stdout).lower():
            return None
        return hashlib.sha256(open(name, "rb").read()).hexdigest()
    finally:
        os.unlink(name)


def dev_sha(serial, path):
    out = adb(serial, f"sha256sum {path} 2>/dev/null").split()
    return out[0] if out else None


def main():
    img, log = sys.argv[1], sys.argv[2]
    serial = sys.argv[3] if len(sys.argv) > 3 else os.environ.get("BOOKEDOS_SERIAL", "")
    bad = 0
    # ---- apps
    pkgs = sorted(l.split(":", 1)[1] for l in adb(serial, "pm list packages").split() if l.startswith("package:") and OURS.match(l.split(":", 1)[1]))
    print(f"APPS ({len(pkgs)})")
    for p in pkgs:
        run = adb(serial, f"pm path {p}").split()
        base = next((l.split(":", 1)[1] for l in run if l.endswith("/base.apk") or l.endswith(".apk")), None)
        dump = adb(serial, f"dumpsys package {p}")
        sys_paths = re.findall(r"codePath=(/system[^\s]*|/product[^\s]*|/system_ext[^\s]*)", dump)
        if sys_paths:
            d = sys_paths[0]
            d = d if d.startswith("/system") else "/system" + d
            apk = d if d.endswith(".apk") else (adb(serial, f"ls {d}/*.apk 2>/dev/null").split() or [None])[0]
        else:
            # installed on the device in /data only (never baked into its system): the image's copy is found by name,
            # com.bookedos.weather -> /system/product/app/Booked*Weather*/*.apk
            word = p.rsplit(".", 1)[1].lower()
            apk = None
            for root in ("/system/product/app", "/system/priv-app", "/system/app"):
                ls = subprocess.run([DEBUGFS, "-R", f"ls -p {root}", img], capture_output=True, text=True).stdout
                for name in [f.split("/")[5] for f in ls.splitlines() if f.count("/") >= 6]:
                    if word in name.lower():
                        inner = subprocess.run([DEBUGFS, "-R", f"ls -p {root}/{name}", img], capture_output=True, text=True).stdout
                        apks = [f.split("/")[5] for f in inner.splitlines() if f.count("/") >= 6 and f.split("/")[5].endswith(".apk")]
                        if apks: apk = f"{root}/{name}/{apks[0]}"
            if apk: print(f"  ..    {p}: no system copy on the device; the image's is {apk}")
        if not apk:
            print(f"  [!!]  {p}: no APK in {d}"); bad += 1; continue
        want = dev_sha(serial, base) if base else None
        have = img_sha(img, apk)
        if have is None:
            print(f"  [!!]  {p}: {apk} missing from the image"); bad += 1
        elif want == have:
            print(f"  [ok]  {p}: {apk} = what the device runs ({have[:12]})")
        else:
            print(f"  [!!]  {p}: device runs {base} {str(want)[:12]}, image has {have[:12]}"); bad += 1
    # ---- files the recipe placed
    paths = [m.group(1) for m in re.finditer(r"\[ok\]\s+(/\S+): [\d?]+ bytes, mode ok, label ok", open(log).read())]
    print(f"FILES ({len(paths)})")
    for path in paths:
        if path.endswith(".apk"):
            continue   # covered above, by package
        want, have = dev_sha(serial, path), img_sha(img, path)
        if want == have:
            print(f"  [ok]  {path}")
        elif path in EXPECTED:
            print(f"  [--]  {path}: differs, expected ({EXPECTED[path]})")
        else:
            print(f"  [!!]  {path}: device {str(want)[:12]}, image {str(have)[:12]}"); bad += 1
    print(f"\n{'ALL MATCH' if not bad else f'{bad} DIFFERENCE(S)'}")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
