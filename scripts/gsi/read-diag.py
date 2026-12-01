#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
Read-only EDL diagnostic: current metadata partition + first 1 MB of userdata.
Waits for 9008, reads, analyzes, prints, and leaves the reader IN EDL (no
reset) so flash.py can run straight after in the same session.
"""
import os, re, subprocess, sys, time, datetime
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gsikit as k

DEBUGFS = "/usr/local/opt/e2fsprogs/sbin/debugfs"

def main():
    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M")
    out = f"{k.BASE}/reports/diag-{stamp}"; os.makedirs(out, exist_ok=True)
    if not k.wait_for_edl(): return 1
    gpt = k.edl("printgpt").stdout
    m = re.search(r"userdata:\s*Offset\s+0x([0-9a-fA-F]+),\s*Length\s+0x([0-9a-fA-F]+)", gpt)
    if not m:
        print(k.BAD + "userdata not found in GPT"); print(gpt[-600:]); return 1
    off, ln = int(m.group(1), 16), int(m.group(2), 16)
    print(k.OK + f"userdata at offset {off:,} ({off//512} sectors), length {ln:,}")
    meta = f"{out}/metadata.img"; head = f"{out}/userdata-head.bin"
    r = k.edl("r", "metadata", meta); print((k.OK if os.path.exists(meta) else k.BAD) + "metadata read")
    r = k.edl("rs", str(off // 512), "2048", head); print((k.OK if os.path.exists(head) else k.BAD) + "userdata first 1 MB read")
    print("\nANALYSIS")
    if os.path.exists(head):
        b = open(head, "rb").read()
        zeros = b.count(0); ffs = b.count(0xff)
        print(k.INFO + f"userdata head: {len(b):,} bytes, {zeros*100//len(b)}% zero bytes, {ffs*100//len(b)}% 0xFF bytes")
        f2fs = b[1024:1028] == b"\x10\x20\xf5\xf2"; ext4 = b[1080:1082] == b"\x53\xef"
        print(k.INFO + f"f2fs superblock at 1024: {f2fs}; ext4 superblock: {ext4}")
        print(k.INFO + f"first 64 bytes: {b[:64].hex()}")
        print(k.INFO + f"bytes 1024..1088: {b[1024:1088].hex()}")
    if os.path.exists(meta):
        def dfs(c):
            r = subprocess.run([DEBUGFS, "-R", c, meta], capture_output=True, text=True); return (r.stdout + r.stderr).strip()
        mb = open(meta, "rb").read(4096)
        print(k.INFO + f"metadata ext4 magic: {open(meta,'rb').read(1082)[1080:1082]==b'\x53\xef'}")
        print("--- /"); print(dfs("ls -l /"))
        for d in ("/vold", "/vold/metadata_encryption", "/bootdump", "/gsi", "/bootstat"):
            print(f"--- {d}"); print(dfs(f"ls -l {d}"))
        if "bootdump" in dfs("ls /"):
            os.makedirs(f"{out}/bootdump", exist_ok=True)
            for f in ("kmsg.txt", "logcat.txt", "props.txt", "mounts.txt", "ls.txt", "ticks.txt"):
                dfs(f"dump /bootdump/{f} {out}/bootdump/{f}")
            print(k.OK + f"boot dump files copied to {out}/bootdump/")
    print(k.INFO + "reader left in EDL; run flash.py now if that is the plan")
    return 0

if __name__ == "__main__":
    sys.exit(main())
