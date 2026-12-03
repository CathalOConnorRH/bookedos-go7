# SPDX-License-Identifier: AGPL-3.0-only
"""bookedos-installer/ext4ro.py on the real Onyx images, compared with the pinned debugfs (boox-tools:1)
(maintainer tests, not shipped; skipped when the images or docker are missing).

    From the repository root: PATH=/opt/homebrew/bin:$PATH python3 -m unittest discover -s tools/installer-fw-tests -p "test_ext4_real.py" -v

Scratch output (debugfs rdump trees) goes to downloads/installer-fw-tests/, which the container can see.
"""
import hashlib
import os
import shutil
import stat
import subprocess
import sys
import time
import unittest

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
sys.path.insert(0, os.path.join(REPO, "bookedos-installer"))
import ext4ro as E   # noqa: E402

TOOLS = os.path.join(REPO, "downloads", "tools", "boox-tools")
OUT_REL = "downloads/installer-fw-tests"
ENV = dict(os.environ, PATH="/opt/homebrew/bin:" + os.environ.get("PATH", ""))
IMAGES = {
    "4.2 vendor": "downloads/fw-extract/vendor.img",
    "4.3.1 vendor": "downloads/fw-4.3.1/images/vendor.img",
    "4.2 system": "downloads/fw-extract/system.img",
    "4.3.1 system": "downloads/fw-4.3.1/images/system.img",
    "4.2 odm": "downloads/fw-extract/odm.img",
    "4.3.1 odm": "downloads/fw-4.3.1/images/odm.img",
    "4.2 product": "downloads/fw-extract/product.img",
    "4.3.1 product": "downloads/fw-4.3.1/images/product.img",
    "4.2 system_ext": "downloads/fw-extract/system_ext.img",
    "4.3.1 system_ext": "downloads/fw-4.3.1/images/system_ext.img",
}
WAVEFORM = "/waveform/eink_waveform.wbf"
WAVEFORM_SHA = "d98557e8"
TIMES = {}


def have(key):
    return os.path.exists(os.path.join(REPO, IMAGES[key]))


def docker_ok():
    if not os.path.exists(TOOLS) or not shutil.which("docker", path=ENV["PATH"]):
        return False
    return subprocess.run(["docker", "info"], capture_output=True, env=ENV).returncode == 0


DOCKER = docker_ok()


def debugfs_cat(img_rel, path):
    r = subprocess.run([TOOLS, "debugfs", "-R", f"cat {path}", img_rel], capture_output=True, env=ENV)
    if r.returncode:
        raise RuntimeError(r.stderr.decode(errors="replace"))
    return r.stdout


def opened(key):
    return E.open_image(os.path.join(REPO, IMAGES[key]))


def data_line(fstab):
    lines = [l for l in fstab.decode().splitlines() if not l.startswith("#") and " /data " in f" {l} "]
    assert len(lines) == 1, lines
    return lines[0]


class Superblocks(unittest.TestCase):
    def test_state_and_features(self):
        print()
        seen = 0
        for key in IMAGES:
            if not have(key):
                continue
            seen += 1
            fs, src = opened(key)
            try:
                s = fs.summary()
                print(f"  {key:17s} clean={s['clean']} state={s['state']:#x} needs_recovery={s['needs_recovery']} "
                      f"journal={s['has_journal']} metadata_csum={s['metadata_csum']} "
                      f"shared_blocks={s['shared_blocks']} desc={s['desc_size']} block={s['block_size']}\n"
                      f"  {'':17s} {' '.join(s['features'])}")
                self.assertTrue(s["clean"])
                self.assertFalse(s["needs_recovery"])
            finally:
                src.close()
        if not seen:
            self.skipTest("no images")


class Files(unittest.TestCase):
    def test_fstab_emmc(self):
        for key, dirsync in (("4.2 vendor", True), ("4.3.1 vendor", False)):
            if not have(key):
                continue
            with self.subTest(image=key):
                fs, src = opened(key)
                try:
                    t = time.time()
                    mine = fs.read_file("/etc/fstab.emmc")
                    TIMES[f"fstab.emmc {key}"] = time.time() - t
                finally:
                    src.close()
                self.assertEqual("dirsync" in data_line(mine).split()[3].split(","), dirsync)
                if DOCKER:
                    self.assertEqual(mine, debugfs_cat(IMAGES[key], "/etc/fstab.emmc"))

    def test_build_prop(self):
        for key in ("4.2 vendor", "4.3.1 vendor"):
            if not have(key):
                continue
            with self.subTest(image=key):
                fs, src = opened(key)
                try:
                    mine = fs.read_file("/build.prop")
                finally:
                    src.close()
                self.assertIn(b"ro.vendor.build.fingerprint=", mine)
                if DOCKER:
                    self.assertEqual(mine, debugfs_cat(IMAGES[key], "/build.prop"))
                fp = [l for l in mine.decode().splitlines() if l.startswith("ro.vendor.build.fingerprint=")]
                print(f"\n  {key}: {fp[0]}", end="")

    def test_waveform(self):
        for key in ("4.2 system", "4.3.1 system"):
            if not have(key):
                continue
            with self.subTest(image=key):
                fs, src = opened(key)
                try:
                    t = time.time()
                    mine = fs.read_file(WAVEFORM)
                    TIMES[f"waveform {key}"] = time.time() - t
                    owners = fs.block_owners(fs.lookup(WAVEFORM))
                    TIMES[f"block_owners waveform {key}"] = time.time() - t - TIMES[f"waveform {key}"]
                finally:
                    src.close()
                digest = hashlib.sha256(mine).hexdigest()
                print(f"\n  {key}: waveform {len(mine):,} bytes sha256 {digest}; owners: blocks {owners.blocks}, "
                      f"shared with {owners.shared_with or 'no other inode'}, exclusive {owners.exclusive} "
                      f"({owners.reason})", end="")
                self.assertTrue(digest.startswith(WAVEFORM_SHA))
                self.assertFalse(owners.exclusive)   # shared_blocks images: never claimed
                if DOCKER:
                    self.assertEqual(digest, hashlib.sha256(debugfs_cat(IMAGES[key], WAVEFORM)).hexdigest())

    def test_shared_blocks_really_occur(self):
        key = "4.3.1 system"
        if not have(key):
            self.skipTest("no image")
        fs, src = opened(key)
        try:
            t = time.time()
            owner = {}
            shared = 0
            for node in fs.iter_inodes():
                for s, n in fs.file_map(node).physical():
                    for b in range(s, s + n):
                        if b in owner:
                            shared += 1
                        else:
                            owner[b] = node.ino
            TIMES["shared-block census 4.3.1 system"] = time.time() - t
        finally:
            src.close()
        print(f"\n  {key}: {len(owner):,} data blocks, {shared:,} extra references to blocks already used", end="")
        self.assertGreater(shared, 0)


@unittest.skipUnless(DOCKER, "docker (colima) with boox-tools:1 is not available")
class WholeTree(unittest.TestCase):
    def test_vendor_431_every_file_matches_rdump(self):
        """Every regular file and symlink in the 4.3.1 vendor image, read by ext4ro, equals debugfs's rdump."""
        key = "4.3.1 vendor"
        if not have(key):
            self.skipTest("no image")
        dest_rel = f"{OUT_REL}/rdump-vendor-4.3.1"
        dest = os.path.join(REPO, dest_rel)
        if os.path.exists(dest):
            for d, dirs, _ in os.walk(dest):
                for n in dirs:
                    os.chmod(os.path.join(d, n), 0o755)
            shutil.rmtree(dest)
        os.makedirs(dest)
        t = time.time()
        r = subprocess.run([TOOLS, "debugfs", "-R", f"rdump / {dest_rel}", IMAGES[key]], capture_output=True,
                           env=ENV)
        TIMES["debugfs rdump vendor"] = time.time() - t
        self.assertEqual(r.returncode, 0, r.stderr[-500:])
        for d, dirs, files in os.walk(dest):   # rdump keeps the image's modes; make everything readable here
            for n in dirs + files:
                p = os.path.join(d, n)
                if not os.path.islink(p):
                    os.chmod(p, (os.stat(p).st_mode & 0o7777) | 0o600 | (0o100 if os.path.isdir(p) else 0))
        fs, src = opened(key)
        checked = {"file": 0, "symlink": 0, "dir": 0}
        t = time.time()
        try:
            for path, ino, ft in fs.walk("/"):
                theirs = os.path.join(dest, path.lstrip("/"))
                node = fs.inode(ino)
                if stat.S_ISREG(node.mode):
                    with open(theirs, "rb") as f:
                        self.assertEqual(hashlib.sha256(fs.read_inode(node)).digest(),
                                         hashlib.sha256(f.read()).digest(), path)
                    checked["file"] += 1
                elif stat.S_ISLNK(node.mode):
                    self.assertEqual(fs.read_inode(node).decode(), os.readlink(theirs), path)
                    checked["symlink"] += 1
                elif stat.S_ISDIR(node.mode):
                    self.assertTrue(os.path.isdir(theirs), path)
                    self.assertEqual(sorted(fs.list_dir(path)), sorted(os.listdir(theirs)), path)
                    checked["dir"] += 1
        finally:
            src.close()
            shutil.rmtree(dest, ignore_errors=True)   # about 600 MB; made again on every run
        TIMES["ext4ro read every vendor file"] = time.time() - t
        print(f"\n  {key}: {checked['file']} files, {checked['symlink']} symlinks, {checked['dir']} directories equal "
              f"to debugfs rdump", end="")
        self.assertGreater(checked["file"], 100)


def tearDownModule():
    if TIMES:
        print("\n  timings: " + ", ".join(f"{k} {v * 1000:.0f} ms" for k, v in TIMES.items()))


if __name__ == "__main__":
    unittest.main(verbosity=2)
