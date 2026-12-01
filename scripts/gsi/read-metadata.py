#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
Read-only: pull the 16 MB `metadata` partition off the Go 7 over EDL and list
the DSU state files in it, which the stock shell cannot see.

    python3 scripts/gsi/read-metadata.py            # wait for 9008, read, analyze
    python3 scripts/gsi/read-metadata.py --analyze backups/metadata-<stamp>.img

Nothing is written to the device. Same 9008 entry as FIX.py: hold the cable
button, hold power ~20 s until the LED blinks twice, release power, tap power
if it does not restart, count 3, release the cable button.
"""
import argparse, datetime, os, subprocess, sys, time

BASE   = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))   # the repository root
VENV   = f"{BASE}/downloads/edl/.venv/bin"
EDLBIN = f"{VENV}/edl"
PYBIN  = f"{VENV}/python"
LOADER = f"{BASE}/downloads/go7_loader.bin"
DEBUGFS = "/usr/local/opt/e2fsprogs/sbin/debugfs"
OK, BAD, INFO = "  [ok]  ", "  [!!]  ", "  ..    "


def find_pid(pid):
    r = subprocess.run([PYBIN, "-c",
        f"import usb.core,sys; sys.exit(0 if usb.core.find(idVendor=0x05c6,idProduct={pid}) else 1)"],
        capture_output=True, timeout=25)
    return r.returncode == 0


def wait_for_edl(timeout=1800):
    print("WAITING for EDL (05c6:9008). Cable button + 20 s power hold, release power, count 3, release button.")
    t0, last = time.time(), None
    while time.time() - t0 < timeout:
        if find_pid("0x9008"):
            print(OK + f"9008 after {int(time.time()-t0)}s"); return True
        st = "900e" if find_pid("0x900e") else "none"
        if st != last:
            print(INFO + ("900e (dump mode), not EDL, keep going" if st == "900e" else "nothing on the bus yet")); last = st
        time.sleep(1)
    return False


def analyze(img):
    def dfs(cmd):
        r = subprocess.run([DEBUGFS, "-R", cmd, img], capture_output=True, text=True)
        return (r.stdout + r.stderr).strip()
    print(f"\nANALYSIS of {img} ({os.path.getsize(img):,} bytes)")
    print("--- / :"); print(dfs("ls -l /"))
    print("--- /gsi :"); print(dfs("ls -l /gsi"))
    print("--- /gsi/dsu :"); print(dfs("ls -l /gsi/dsu"))
    for f in ("active", "install_status", "one_shot_boot", "booted", "lp_names", "avb_enforce"):
        out = dfs(f"cat /gsi/dsu/{f}")
        print(f"--- /gsi/dsu/{f}: {out[:200]!r}")
    slots = dfs("ls -p /gsi/dsu")
    for line in slots.splitlines():
        parts = line.split("/")
        if len(parts) > 5 and parts[2].startswith("4") and parts[5] not in (".", "..", ""):
            name = parts[5]
            print(f"--- slot dir /gsi/dsu/{name} :"); print(dfs(f"ls -l /gsi/dsu/{name}"))
    print("--- /gsi (booted indicator etc):"); print(dfs("ls -l /gsi/ota"))
    if "bootdump" in dfs("ls /"):
        d = img + ".bootdump"; os.makedirs(d, exist_ok=True)
        for f in ("kmsg.txt", "logcat.txt", "props.txt", "mounts.txt", "ls.txt", "ticks.txt"):
            dfs(f"dump /bootdump/{f} {d}/{f}")
        print(OK + f"boot dump files copied to {d}/")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--analyze", metavar="IMG")
    a = ap.parse_args()
    if a.analyze:
        analyze(a.analyze); return 0
    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M")
    out = f"{BASE}/backups/metadata-{stamp}.img"
    os.makedirs(f"{BASE}/logs", exist_ok=True)
    if not wait_for_edl():
        print(BAD + "timed out"); return 1
    r = subprocess.run([EDLBIN, f"--loader={LOADER}", "--memory=emmc", "r", "metadata", out],
                       capture_output=True, text=True, cwd=BASE, timeout=600)
    if not os.path.exists(out) or os.path.getsize(out) == 0:
        print(BAD + "read failed"); print(r.stdout[-800:]); return 1
    print(OK + f"read {os.path.getsize(out):,} bytes -> {out}")
    rr = subprocess.run([EDLBIN, f"--loader={LOADER}", "reset"], capture_output=True, text=True, cwd=BASE)
    print((OK if rr.returncode == 0 else BAD) + "reset " + ("sent, the reader is rebooting" if rr.returncode == 0 else "NOT confirmed: hold power ~20 s until the LED blinks twice, then tap power"))
    analyze(out)
    return 0


if __name__ == "__main__":
    sys.exit(main())
