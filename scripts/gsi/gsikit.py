#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
Shared plumbing for the Boox Go 7 GSI backup/restore kit.

Everything that both backup.py and restore.py need lives here so the two can
never drift apart on the partition list, the sha256 rules, or the EDL wait
sequence. The behaviour follows scripts/FIX.py: preflight first, verify the
programmer, refuse to run next to a stray edl process, wait for a real 9008
session, and never trust a write that has not been read back.
"""
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time

BASE    = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))   # the repository root
VENV    = f"{BASE}/downloads/edl/.venv/bin"
EDLBIN  = f"{VENV}/edl"
PYBIN   = f"{VENV}/python"
LOADER  = f"{BASE}/downloads/go7_loader.bin"
BACKUP  = f"{BASE}/backups/gsi"
MANIFEST_NAME = "manifest.json"

LOADER_SHA = "1eadbcd4c5e64d7f7ae6b13f51f548148d53c7163fe960e50840e03daa742e73"

OK, BAD, INFO, WARN = "  [ok]  ", "  [!!]  ", "  ..    ", "  [--]  "

# The exact set this kit covers. Sizes are bytes and come from the live device:
# /sys/block/mmcblk0/<node>/size (512-byte sectors) x 512, cross-checked against
# /dev/block/by-name. A read or a write whose length differs from this is
# treated as a failure, not as something to paper over.
PARTITIONS = [
    ("super",           "mmcblk0p15", 6442450944),
    ("vbmeta_a",        "mmcblk0p68",      65536),
    ("vbmeta_b",        "mmcblk0p69",      65536),
    ("vbmeta_system_a", "mmcblk0p18",      65536),
    ("vbmeta_system_b", "mmcblk0p19",      65536),
    ("boot_a",          "mmcblk0p13",  100663296),
    ("boot_b",          "mmcblk0p14",  100663296),
    ("dtbo_a",          "mmcblk0p39",   25165824),
    ("dtbo_b",          "mmcblk0p40",   25165824),
    ("misc",            "mmcblk0p46",    1048576),
    ("metadata",        "mmcblk0p20",   16777216),
]

# userdata (mmcblk0p80, 52,848,082,432 bytes) is deliberately NOT in the list.
# Three reasons, in order of weight:
#   1. It is 50,400 MB. Reading it over EDL would take hours and there is only
#      about 49 GB free on this Mac, so the copy would not even fit.
#   2. It is encrypted with a key sealed in hardware (fstab.emmc uses
#      fileencryption=aes-256-xts + metadata_encryption with keydirectory=
#      /metadata/vold/metadata_encryption). A raw image restored after any
#      keystore change is unreadable, so the copy would be worthless anyway.
#   3. Nothing in a GSI flash writes userdata. The GSI plan touches super and
#      vbmeta only; userdata is wiped by the user from recovery if at all.
USERDATA_EXCLUSION = (
    "userdata is excluded: 50,400 MB will not fit in the 49 GB free here, it is "
    "hardware-key encrypted so a raw copy is not restorable, and no step of the "
    "GSI plan writes it."
)

TOTAL_BYTES = sum(size for _, _, size in PARTITIONS)


def sha(path, chunk=1 << 20):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for blk in iter(lambda: f.read(chunk), b""):
            h.update(blk)
    return h.hexdigest()


def human(n):
    return f"{n:,} bytes ({n / 1048576:,.1f} MB)"


# --------------------------------------------------------------------------
# preflight
# --------------------------------------------------------------------------

def check_tools():
    """EDL binary, venv python, programmer sha256, pyusb, no stray edl."""
    ok = True

    for b in (EDLBIN, PYBIN):
        if os.access(b, os.X_OK):
            print(OK + f"{os.path.basename(b)} present at {b}")
        else:
            print(BAD + f"{b} missing or not executable")
            ok = False

    if not os.path.exists(LOADER):
        print(BAD + f"EDL programmer MISSING at {LOADER}")
        ok = False
    else:
        got = sha(LOADER)
        if got != LOADER_SHA:
            print(BAD + f"EDL programmer sha {got[:16]} != {LOADER_SHA[:16]}")
            ok = False
        else:
            print(OK + f"EDL programmer verified, sha {got[:16]}")

    if os.access(PYBIN, os.X_OK):
        try:
            subprocess.run([PYBIN, "-c", "import usb.core; usb.core.find()"],
                           capture_output=True, check=True, timeout=30)
            print(OK + "pyusb + libusb backend working")
        except Exception as e:
            print(BAD + f"pyusb/libusb broken: {e}")
            ok = False
    else:
        print(BAD + "cannot test pyusb, venv python is missing")
        ok = False

    ps = subprocess.run(["/bin/ps", "ax"], capture_output=True, text=True).stdout
    mypid = str(os.getpid())
    stray = [l for l in ps.splitlines()
             if "edl/.venv" in l and l.split()[0] != mypid and "python -c" not in l]
    if stray:
        print(BAD + f"{len(stray)} stray edl process(es) still running. Kill them "
                    "first, they hold the USB device.")
        ok = False
    else:
        print(OK + "no stray edl processes holding USB")

    return ok


def check_partition_table():
    """The list itself has to be sane before it is used to read or write."""
    ok = True
    names = [n for n, _, _ in PARTITIONS]
    if len(names) != len(set(names)):
        print(BAD + "duplicate partition name in the table")
        ok = False
    for name, node, size in PARTITIONS:
        if size <= 0 or size % 512:
            print(BAD + f"{name}: size {size} is not a positive multiple of 512")
            ok = False
    if "userdata" in names:
        print(BAD + "userdata is in the partition table and must not be")
        ok = False
    if ok:
        print(OK + f"partition table sane: {len(PARTITIONS)} partitions, "
                   f"{human(TOTAL_BYTES)} total")
        print(OK + USERDATA_EXCLUSION)
    return ok


def check_free_space(path, need_bytes):
    parent = path if os.path.isdir(path) else os.path.dirname(path) or "."
    while not os.path.isdir(parent):
        parent = os.path.dirname(parent) or "/"
    free = shutil.disk_usage(parent).free
    if free < need_bytes:
        print(BAD + f"only {human(free)} free at {parent}, need {human(need_bytes)}")
        return False
    print(OK + f"{human(free)} free at {parent}, need {human(need_bytes)}")
    return True


# --------------------------------------------------------------------------
# backup set verification (used by restore, and self-tested by --dry-run)
# --------------------------------------------------------------------------

def read_manifest(directory):
    """Return (manifest_dict, error_string). Never raises."""
    path = os.path.join(directory, MANIFEST_NAME)
    if not os.path.exists(path):
        return None, f"no {MANIFEST_NAME} in {directory}"
    try:
        with open(path) as f:
            m = json.load(f)
    except Exception as e:
        return None, f"{MANIFEST_NAME} is not readable JSON: {e}"
    if not isinstance(m, dict) or not isinstance(m.get("partitions"), dict):
        return None, f"{MANIFEST_NAME} has no 'partitions' object"
    return m, None


def verify_backup_set(directory, spec, verbose=True):
    """
    Check a directory against `spec` = [(name, size_bytes), ...].

    Refuses on: no manifest, manifest missing an entry, image file missing,
    wrong length, or sha256 that does not match the manifest. Returns True only
    when every single partition in the spec passes.
    """
    manifest, err = read_manifest(directory)
    if err:
        if verbose:
            print(BAD + err)
        return False

    parts = manifest["partitions"]
    ok = True
    for name, size in spec:
        entry = parts.get(name)
        if entry is None:
            if verbose:
                print(BAD + f"{name}: not in the manifest")
            ok = False
            continue

        img = os.path.join(directory, f"{name}.img")
        if not os.path.exists(img):
            if verbose:
                print(BAD + f"{name}: image file MISSING at {img}")
            ok = False
            continue

        actual = os.path.getsize(img)
        if actual != size:
            if verbose:
                print(BAD + f"{name}: {actual:,} bytes on disk, partition is {size:,}")
            ok = False
            continue
        if entry.get("size") != size:
            if verbose:
                print(BAD + f"{name}: manifest says {entry.get('size')} bytes, "
                            f"partition is {size:,}")
            ok = False
            continue

        want = entry.get("sha256")
        got = sha(img)
        if want != got:
            if verbose:
                print(BAD + f"{name}: sha256 {got[:16]} does not match the "
                            f"manifest's {str(want)[:16]}")
            ok = False
            continue

        if verbose:
            print(OK + f"{name}: {human(size)}, sha {got[:16]}")

    extra = sorted(set(parts) - {n for n, _ in spec})
    if extra and verbose:
        print(WARN + f"manifest also lists {', '.join(extra)}; not restoring those")

    return ok


# --------------------------------------------------------------------------
# EDL session
# --------------------------------------------------------------------------

CABLE_INSTRUCTIONS = """
  HOW TO GET 9008 (the cable alone does nothing while the chip is already
  running, and in 900e it IS running):
     1. EDL cable straight into the Mac, no hub. Device on the cable.
     2. Press and HOLD the cable's EDL button. Keep holding it.
     3. Hold the device POWER button ~20 s until the LED blinks twice
        (forced off). Ignore the screen, e-ink never goes blank. Let go
        of POWER but keep holding the cable button.
     4. If the device does not come back on within 5 s, tap POWER once.
     5. Count 3 s, then release the cable button. 9008 appears here.
  If the cable has a switch instead of a button: switch ON for 2-4,
  OFF at step 5.
"""


def find_pid(pid):
    r = subprocess.run(
        [PYBIN, "-c",
         f"import usb.core,sys; sys.exit(0 if usb.core.find(idVendor=0x05c6,"
         f"idProduct={pid}) else 1)"],
        capture_output=True, timeout=25)
    return r.returncode == 0


def wait_for_edl(timeout=1800):
    print("\nWAITING for EDL (05c6:9008).")
    print("  (900e = crash-dump mode, which cannot flash. 9008 is what we need.)")
    print(CABLE_INSTRUCTIONS)
    t0, last = time.time(), None
    while time.time() - t0 < timeout:
        if find_pid("0x9008"):
            print(OK + f"9008 detected after {int(time.time() - t0)}s")
            return True
        if find_pid("0x900e"):
            if last != "900e":
                print(INFO + "900e (dump mode) present -- not flashable. Do the "
                             "hold-button + 20s-power-hold sequence above.")
                last = "900e"
        elif last != "none":
            print(INFO + "nothing on the bus yet")
            last = "none"
        time.sleep(1)
    print(BAD + "timed out waiting for EDL")
    return False


def edl(*args, timeout=3600):
    os.makedirs(os.path.join(BASE, "logs"), exist_ok=True)
    return subprocess.run([EDLBIN, f"--loader={LOADER}", "--memory=emmc", *args],
                          capture_output=True, text=True, timeout=timeout, cwd=BASE)


def edl_reset():
    """Reboot the device out of EDL. The tool's `reset` verb does NOT take --memory
    (it printed usage and did nothing for every flash before 2026-09-06). Returns True
    only when the tool reports the reset was sent."""
    r = subprocess.run([EDLBIN, f"--loader={LOADER}", "reset"], capture_output=True, text=True, timeout=300, cwd=BASE)
    out = r.stdout + r.stderr
    ok = r.returncode == 0 and "Usage:" not in out and "edl.py reset" not in out
    print((OK if ok else BAD) + ("reset sent; the reader is rebooting" if ok else "reset NOT confirmed; hold power ~20 s until the LED blinks twice, then tap power"))
    if not ok:
        for line in out.splitlines()[-5:]:
            if line.strip() and "edl.py" not in line:
                print("      " + line.strip()[:110])
    return ok


# --------------------------------------------------------------------------
# device identity: the live GPT must match the table before anything is written
# --------------------------------------------------------------------------

def parse_printgpt(text):
    """
    Parse `edl printgpt` output into {name: size_bytes}. The tool prints one
    line per partition of the form
        <name>: Offset 0x..., Length 0x..., Flags ..., UUID ..., Type ...
    Anything that does not match that shape is ignored.
    """
    out = {}
    for line in text.splitlines():
        m = re.match(r"\s*([A-Za-z0-9_\-]+):\s*Offset\s+0x([0-9a-fA-F]+),\s*Length\s+0x([0-9a-fA-F]+)", line)
        if m:
            out[m.group(1)] = int(m.group(3), 16)
    return out


def check_device_gpt(live=None):
    """
    Read the partition table off the device (9008 session already up) and
    require every partition in PARTITIONS to exist with exactly the expected
    size. Refuses on any name missing or any size mismatch, so a different
    device, a different layout, or a wrong loader is caught before a write.
    `live` lets the tests inject a table instead of talking to the device.
    """
    if live is None:
        r = edl("printgpt")
        live = parse_printgpt(r.stdout)
    if not live:
        print(BAD + "could not read the partition table off the device")
        return False
    ok = True
    for name, node, size in PARTITIONS:
        got = live.get(name)
        if got is None:
            print(BAD + f"device has no partition named {name}")
            ok = False
        elif got != size:
            print(BAD + f"{name}: device says {got:,} bytes, table expects {size:,}")
            ok = False
    if ok:
        print(OK + f"device partition table matches all {len(PARTITIONS)} expected entries")
    return ok


def usb_reset():
    """Software unplug/replug of the 9008/900e device; clears a stalled pipe."""
    r = subprocess.run([PYBIN, f"{BASE}/scripts/16-usbreset.py"], capture_output=True, text=True, timeout=90)
    ok = "ready for edl" in r.stdout
    print((OK if ok else WARN) + "USB reset " + ("restored a clean Sahara HELLO" if ok else "did not restore Sahara; the cable sequence must be redone"))
    return ok


class TransportDead(Exception):
    """Raised when a read failed twice; the caller must stop, not continue."""


def edl_read(name, dest, expect_size, retry=True):
    """Read one partition off the device. Returns sha256, or None on failure.
    On a transport failure it resets USB and retries once; if that fails too it
    raises TransportDead so the caller stops instead of failing every partition."""
    if os.path.exists(dest):
        os.remove(dest)
    r = edl("r", name, dest)
    if not os.path.exists(dest):
        print(BAD + f"{name}: edl produced no file (rc={r.returncode})")
        for line in r.stdout.splitlines()[-6:]:
            if line.strip():
                print("      " + line.strip()[:100])
        if retry and ("USBError" in r.stdout or "Sahara error" in r.stdout or "Pipe error" in r.stdout):
            print(INFO + "transport error; resetting USB and retrying this partition once")
            if usb_reset():
                return edl_read(name, dest, expect_size, retry=False)
        if not retry or "USBError" in r.stdout or "Sahara error" in r.stdout:
            raise TransportDead(name)
        return None
    got_size = os.path.getsize(dest)
    if got_size != expect_size:
        print(BAD + f"{name}: read {got_size:,} bytes, partition is {expect_size:,} (edl rc={r.returncode})")
        for line in [l for l in r.stdout.splitlines() if l.strip()][-8:]:
            print("      " + line.strip()[:110])
        return None
    return sha(dest)
