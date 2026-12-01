#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
Read the first-boot diagnostics off a reader that did not come up: one EDL read of the
16 MB metadata partition, then the /bootdump files bootdump.sh wrote during the first 180 s
of the boot (kmsg, logcat, props, mounts, ticks). Nothing is written to the device.

    python3 scripts/gsi/read-bootdump.py [out dir]      default reports/a17-boot1

What the result means:
  no /bootdump at all   init never reached late-fs: policy compile, first-stage mount, or a
                        very early crash. Only the kernel log (not readable this way) has more.
  ticks.txt = N         init ran for at least N seconds after late-fs; read kmsg.txt and
                        logcat.txt for the first service that died.
"""
import os, subprocess, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gsikit as k

DEBUGFS = "/usr/local/opt/e2fsprogs/sbin/debugfs"
META_SIZE = 16777216
FILES = ["ticks.txt", "props.txt", "mounts.txt", "ls.txt", "kmsg.txt", "logcat.txt", "cmdline.txt"]


def main():
    out = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else os.path.join(k.BASE, "reports", "a17-boot1"))
    os.makedirs(out, exist_ok=True)
    img = os.path.join(out, "metadata.img")
    if not k.check_tools():
        return 1
    # Keep waiting and re-reading until one full read lands: a reader that drops out of 9008
    # mid-read (button released early, or EDL timing out) just needs the cable sequence again.
    attempt = 0
    while True:
        attempt += 1
        if not k.wait_for_edl():
            print(k.BAD + "no 9008 in 30 minutes; run this again when ready"); return 1
        print(f"\nREADING metadata (16 MB), attempt {attempt}")
        try:
            sha = k.edl_read("metadata", img, META_SIZE)
        except k.TransportDead:
            sha = None
        if sha:
            break
        print(k.INFO + "the reader left 9008 before the read finished. Keep holding the cable button until\n"
                       "        this terminal prints '9008 detected', then release it. Waiting again now.")
        time.sleep(3)
    print(k.OK + f"metadata.img sha {sha[:16]}")
    ls = subprocess.run([DEBUGFS, "-R", "ls -l /bootdump", img], capture_output=True, text=True)
    listing = ls.stdout + ls.stderr
    if "ticks.txt" not in listing:
        print(k.BAD + "no /bootdump/ticks.txt in metadata: init never reached late-fs on this boot")
        print(listing[-600:])
        return 2
    for f in FILES:
        subprocess.run([DEBUGFS, "-R", f"dump /bootdump/{f} {os.path.join(out, f)}", img], capture_output=True, text=True)
    ticks = open(os.path.join(out, "ticks.txt")).read().strip() if os.path.exists(os.path.join(out, "ticks.txt")) else "?"
    print(k.OK + f"bootdump present: init ran at least {ticks} s past late-fs. Files in {out}")
    props = open(os.path.join(out, "props.txt")).read() if os.path.exists(os.path.join(out, "props.txt")) else ""
    for key in ("ro.booxos.build", "sys.boot_completed", "init.svc.zygote", "init.svc.epdbridge", "init.svc.adbd", "init.svc.netd",
                "bpf.progs_loaded", "ro.build.fingerprint", "ro.debuggable", "ro.bootmode", "sys.usb.config", "sys.usb.state", "sys.usb.configfs",
                "sys.usb.controller", "persist.vendor.usb.config", "persist.sys.usb.config", "init.svc.bootdump", "init.svc.surfaceflinger", "init.svc.system_server",
                "vold.decrypt", "ro.crypto.state", "apexd.status"):
        for line in props.splitlines():
            if line.startswith(f"[{key}]"):
                print("      " + line)
    kmsg = os.path.join(out, "kmsg.txt")
    if os.path.exists(kmsg):
        lines = open(kmsg, errors="replace").read().splitlines()
        bad = [l for l in lines if any(s in l for s in ("init: ", "avc:  denied", "Fatal", "fatal", "panic", "apexd", "linker", "CANNOT LINK", "reboot"))]
        print(f"\n  kmsg: {len(lines)} lines; the {min(40, len(bad))} most telling of {len(bad)} matches:")
        for l in bad[-40:]:
            print("      " + l[:160])
    log = os.path.join(out, "logcat.txt")
    if os.path.exists(log):
        lines = open(log, errors="replace").read().splitlines()
        died = [l for l in lines if any(s in l for s in ("FATAL", "has died", "Service crashed", "*** ***", "linker  : CANNOT", "SELinux : avc:"))]
        print(f"\n  logcat: {len(lines)} lines; {len(died)} crash/denial lines, last 30:")
        for l in died[-30:]:
            print("      " + l[:160])
    return 0


if __name__ == "__main__":
    sys.exit(main())
