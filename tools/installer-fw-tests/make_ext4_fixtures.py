#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Make the small ext4 images bookedos-installer/tests/test_ext4ro.py reads (maintainer tool, not shipped).

    python3 tools/installer-fw-tests/make_ext4_fixtures.py

Rebuilding gives new bytes where e2fsck and debugfs stamp the current time (superblock write/check times, some
inode times and their checksums); the manifest is always written in the same run as the images it describes.

Runs itself inside the pinned boox-tools:1 container (e2fsprogs 1.47.0: mke2fs, debugfs, e2fsck, e2fsdroid), with
the repository at /work. Sources are generated deterministically in the container's own /tmp, the images are built
with fixed UUIDs, hash seeds and times, and every expected value in the manifest comes from debugfs and dumpe2fs (not
from the reader under test). Output, in bookedos-installer/tests/fixtures/:

  modern.img.gz   1 KiB blocks, 4 groups, 64bit, metadata_csum, inline_data, extents, flex_bg, journal, an htree
                  directory (e2fsck -D), fast, slow and inline symlinks, holes, unwritten (fallocated) extents, a
                  depth-1 extent tree
  dirty.img.gz    modern.img with a transaction written to its journal by debugfs (journal_open/write/close) and
                  not replayed: needs_recovery is set, the journal's start is non-zero
  ext2.img.gz     no extents, 32-bit descriptors: direct, indirect, double and triple indirect block maps
  shared.img.gz   4 KiB blocks, built like an Android image (mke2fs then e2fsdroid -s): shared_blocks, with two
                  identical files deduplicated onto the same blocks
  manifest.json   what debugfs and dumpe2fs say about each image
"""
import gzip
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT_REL = "bookedos-installer/tests/fixtures"
FAKE_TIME = "1230768000"   # 2009-01-01, the same bytes every build
MTIME = 1230768000


def pattern(n, tag):
    """n bytes, each 1 KiB block labelled with its index and tag (compresses well, every block distinct)."""
    out = bytearray()
    i = 0
    while len(out) < n:
        head = f"{tag} block {i:06d} ".encode()
        out += (head * (1024 // len(head) + 1))[:1024]
        i += 1
    return bytes(out[:n])


def run(cmd, **kw):
    r = subprocess.run(cmd, capture_output=True, text=True, env=dict(os.environ, E2FSPROGS_FAKE_TIME=FAKE_TIME), **kw)
    if r.returncode:
        sys.exit(f"failed: {' '.join(cmd)}\n{r.stdout}\n{r.stderr}")
    return r.stdout + r.stderr


def debugfs(img, *cmds, write=False):
    args = ["debugfs"] + (["-w"] if write else [])
    for c in cmds:
        args += ["-R", c] if len(cmds) == 1 else []
    if len(cmds) == 1:
        return run(args + [img])
    script = "/tmp/debugfs.cmds"
    with open(script, "w") as f:
        f.write("\n".join(cmds) + "\n")
    return run(args + ["-f", script, img])


def put(path, data, mode=0o644):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(data)
    os.chmod(path, mode)


def sparse(path, size, pieces):
    """A file of [size] bytes with data only at [(offset, bytes)]."""
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.truncate(size)
        for off, data in pieces:
            f.seek(off)
            f.write(data)


def fix_times(root):
    for d, dirs, files in os.walk(root):
        for n in dirs + files:
            os.utime(os.path.join(d, n), (MTIME, MTIME), follow_symlinks=False)
    os.utime(root, (MTIME, MTIME))


LONG_NAME = "a-file-whose-name-is-long-enough-to-make-a-slow-symlink-target-xyz.txt"


def tree_modern(root):
    put(f"{root}/hello.txt", b"hello, ext4\n")
    put(f"{root}/medium-inline.txt", pattern(100, "medium"))
    put(f"{root}/tiny/note.txt", b"a note in a subdirectory\n")
    put(f"{root}/tiny/deeper/leaf.bin", pattern(5000, "leaf"))
    put(f"{root}/tiny/{LONG_NAME}", b"reached through a long symlink\n")
    put(f"{root}/big.bin", pattern(300 * 1024, "big"))
    put(f"{root}/etc/fstab.test",
        b"/dev/block/bootdevice/by-name/userdata /data f2fs noatime,nosuid,nodev,dirsync wait,check\n")
    for i in range(150):
        put(f"{root}/many/entry-with-a-fairly-long-name-to-fill-blocks-{i:03d}.txt", f"{i}\n".encode())
    os.makedirs(f"{root}/empty", exist_ok=True)
    sparse(f"{root}/sparse.bin", 72 * 1024, [(0, pattern(4096, "sparse-head")), (68 * 1024, pattern(4096, "sparse-tail"))])
    # 40 one-block pieces with holes between: 40 extents, more than the inode holds, so a depth-1 tree
    sparse(f"{root}/fragmented.bin", 80 * 1024, [(2048 * i, pattern(1024, f"frag{i:02d}")) for i in range(40)])
    os.symlink("tiny/note.txt", f"{root}/link")
    os.symlink("/tiny/deeper/leaf.bin", f"{root}/abs-link")
    os.symlink(f"/tiny/{LONG_NAME}", f"{root}/long-link")
    os.symlink("../hello.txt", f"{root}/tiny/up-link")


def tree_ext2(root):
    put(f"{root}/small.txt", b"small file in ext2\n")
    put(f"{root}/sub/dir/file.txt", b"nested file in ext2\n")
    put(f"{root}/blockmap.bin", pattern(300 * 1024, "bmap"))
    # data in the direct, single, double and triple indirect ranges, holes everywhere else (1 KiB blocks:
    # direct 0-11, single 12-267, double 268-65803, triple from 65804)
    sparse(f"{root}/holes.bin", 70 * 1024 * 1024 + 1024,
           [(0, pattern(1024, "h-direct")), (100 * 1024, pattern(1024, "h-single")),
            (5000 * 1024, pattern(1024, "h-double")), (70 * 1024 * 1024, pattern(1024, "h-triple"))])


def tree_shared(root):
    dup = pattern(16 * 1024, "dup")
    put(f"{root}/dup-a.bin", dup)
    put(f"{root}/dup-b.bin", dup)
    put(f"{root}/unique.bin", pattern(8 * 1024, "unique"))
    put(f"{root}/etc/hello.txt", b"hello from a shared-blocks image\n")


def files_of(img, paths):
    """{path: {sha256, size, ino, type}} from debugfs (dump and stat)."""
    out = {}
    for p in paths:
        st = debugfs(img, f"stat {p}")
        m = re.search(r"Inode: (\d+)\s+Type: (\w+)", st)
        size = int(re.search(r"Size: (\d+)", st).group(1))
        entry = {"ino": int(m.group(1)), "type": m.group(2), "size": size,
                 "flags": int(re.search(r"Flags: (0x[0-9a-f]+)", st).group(1), 16)}
        if entry["type"] == "regular":
            dump = "/tmp/dump.bin"
            if os.path.exists(dump):
                os.unlink(dump)
            debugfs(img, f"dump {p} {dump}")
            data = open(dump, "rb").read()
            # debugfs 1.47.0 dumps a small inline file as its whole 60-byte i_block; the file is i_size of them
            entry["dumped_size"] = len(data)
            entry["sha256"] = hashlib.sha256(data[:size]).hexdigest()
        elif entry["type"] == "symlink":
            m2 = re.search(r'Fast link dest: "(.*)"', st)
            entry["target"] = m2.group(1) if m2 else None
        out[p] = entry
    return out


def listing(img, path):
    """[(name, ino)] from debugfs ls -l (names in on-disk order)."""
    text = debugfs(img, f"ls -p {path}")
    rows = []
    for line in text.splitlines():
        m = re.match(r"/(\d+)/(\d+)/\d+/\d+/(.*)/\d*/$", line.strip())
        if m and int(m.group(1)):   # debugfs also prints an inline directory's empty filler entry (inode 0)
            rows.append([m.group(3), int(m.group(1))])
    return rows


def superblock(img):
    text = run(["dumpe2fs", "-h", img])
    feats = re.search(r"Filesystem features:\s+(.*)", text).group(1).split()
    state = re.search(r"Filesystem state:\s+(.*)", text).group(1).strip()
    get = lambda k: int(re.search(rf"{k}:\s+(\d+)", text).group(1))   # noqa: E731
    return {"features": feats, "state": state, "block_size": get("Block size"), "blocks": get("Block count"),
            "inodes": get("Inode count"), "inode_size": get("Inode size"),
            "desc_size": int(m.group(1)) if (m := re.search(r"Group descriptor size:\s+(\d+)", text)) else 32}


def blocks(img, path):
    return [int(x) for x in debugfs(img, f"blocks {path}").split() if x.isdigit()]


def inside():
    out = f"/work/{OUT_REL}"
    os.makedirs(out, exist_ok=True)
    work = "/tmp/fx"
    shutil.rmtree(work, ignore_errors=True)
    os.makedirs(work)
    manifest = {"made_by": "tools/installer-fw-tests/make_ext4_fixtures.py in boox-tools:1 (e2fsprogs "
                           + run(["mke2fs", "-V"]).split()[1] + ")", "images": {}}

    # modern ------------------------------------------------------------------------------------------------------
    src = f"{work}/modern-src"
    tree_modern(src)
    fix_times(src)
    img = f"{work}/modern.img"
    run(["mke2fs", "-q", "-F", "-t", "ext4", "-b", "1024", "-g", "2048", "-N", "512", "-I", "256", "-m", "0",
         "-O", "64bit,metadata_csum,inline_data,extent,flex_bg,dir_index,has_journal,huge_file,extra_isize,"
               "sparse_super,filetype,dir_nlink,^orphan_file,^resize_inode",
         "-J", "size=1", "-L", "modern", "-U", "11111111-2222-4333-8444-555555555555",
         "-E", "hash_seed=66666666-7777-4888-9999-aaaaaaaaaaaa", "-d", src, img, "8M"])
    # a partly preallocated file: 2 written blocks, then 14 allocated but unwritten (fallocate), size 16 KiB
    put(f"{work}/prealloc-head.bin", pattern(2048, "prealloc"))
    debugfs(img, f"write {work}/prealloc-head.bin prealloc.bin", "fallocate /prealloc.bin 2 15",
            "sif /prealloc.bin size 16384", write=True)
    run(["e2fsck", "-fyD", img]) if False else subprocess.run(["e2fsck", "-fyD", img], capture_output=True,
                                                               env=dict(os.environ, E2FSPROGS_FAKE_TIME=FAKE_TIME))
    run(["e2fsck", "-fn", img])
    paths = ["/hello.txt", "/medium-inline.txt", "/tiny/note.txt", "/tiny/deeper/leaf.bin", f"/tiny/{LONG_NAME}",
             "/big.bin", "/etc/fstab.test", "/sparse.bin", "/fragmented.bin", "/prealloc.bin", "/link",
             "/abs-link", "/long-link", "/tiny/up-link", "/many", "/empty", "/tiny",
             "/many/entry-with-a-fairly-long-name-to-fill-blocks-077.txt"]
    manifest["images"]["modern"] = {"superblock": superblock(img), "files": files_of(img, paths),
                                    "prealloc_extents": debugfs(img, "ex /prealloc.bin"),
                                    "fragmented_extents": debugfs(img, "ex /fragmented.bin"),
                                    "many_htree": debugfs(img, "htree /many")[:400],
                                    "dirs": {d: listing(img, d) for d in ("/", "/tiny", "/many", "/empty")},
                                    "big_blocks": blocks(img, "/big.bin")}

    # dirty: a journal transaction rewriting big.bin's first block, left unreplayed ---------------------------------
    dirty = f"{work}/dirty.img"
    shutil.copyfile(img, dirty)
    first = manifest["images"]["modern"]["big_blocks"][0]
    newblk = f"{work}/journaled.bin"
    put(newblk, pattern(1024, "JOURNALED"))
    debugfs(dirty, "jo", f"jw -b {first} {newblk}", "jc", write=True)
    sb_dirty = superblock(dirty)
    replayed = f"{work}/replayed.img"
    shutil.copyfile(dirty, replayed)
    subprocess.run(["e2fsck", "-fy", replayed], capture_output=True, env=dict(os.environ, E2FSPROGS_FAKE_TIME=FAKE_TIME))
    manifest["images"]["dirty"] = {"superblock": sb_dirty, "files": files_of(dirty, ["/big.bin", "/hello.txt"]),
                                   "journaled_block": first,
                                   "after_replay": files_of(replayed, ["/big.bin"]),
                                   "journaled_sha256": hashlib.sha256(pattern(1024, "JOURNALED")).hexdigest()}

    # ext2 with block maps -----------------------------------------------------------------------------------------
    src = f"{work}/ext2-src"
    tree_ext2(src)
    fix_times(src)
    img2 = f"{work}/ext2.img"
    run(["mke2fs", "-q", "-F", "-t", "ext2", "-b", "1024", "-g", "1024", "-N", "64", "-I", "128", "-m", "0",
         "-O", "^dir_index,^resize_inode", "-L", "legacy", "-U", "22222222-3333-4444-8555-666666666666",
         "-E", "hash_seed=22222222-3333-4444-8555-666666666667",
         "-d", src, img2, "2M"])
    run(["e2fsck", "-fn", img2])
    manifest["images"]["ext2"] = {"superblock": superblock(img2),
                                  "files": files_of(img2, ["/small.txt", "/sub/dir/file.txt", "/blockmap.bin",
                                                           "/holes.bin"]),
                                  "dirs": {d: listing(img2, d) for d in ("/", "/sub")},
                                  "holes_blocks": blocks(img2, "/holes.bin")}

    # Android-style shared blocks ---------------------------------------------------------------------------------
    src = f"{work}/shared-src"
    tree_shared(src)
    fix_times(src)
    img3 = f"{work}/shared.img"
    run(["mke2fs", "-q", "-F", "-t", "ext4", "-b", "4096", "-N", "64", "-I", "256", "-m", "0",
         "-O", "^has_journal,^metadata_csum,^64bit,^orphan_file,^resize_inode,^flex_bg", "-L", "shared",
         "-U", "33333333-4444-4555-8666-777777777777", "-E", "hash_seed=33333333-4444-4555-8666-777777777778",
         img3, "1M"])
    run(["e2fsdroid", "-e", "-s", "-T", FAKE_TIME, "-f", src, "-a", "/", img3])
    run(["e2fsck", "-fn", img3])
    manifest["images"]["shared"] = {"superblock": superblock(img3),
                                    "files": files_of(img3, ["/dup-a.bin", "/dup-b.bin", "/unique.bin",
                                                             "/etc/hello.txt"]),
                                    "blocks": {p: blocks(img3, p) for p in ("/dup-a.bin", "/dup-b.bin",
                                                                            "/unique.bin")}}

    for name, path in (("modern", img), ("dirty", dirty), ("ext2", img2), ("shared", img3)):
        data = open(path, "rb").read()
        manifest["images"][name]["image_sha256"] = hashlib.sha256(data).hexdigest()
        manifest["images"][name]["image_size"] = len(data)
        with open(f"{out}/{name}.img.gz", "wb") as f:
            f.write(gzip.compress(data, 9, mtime=0))
    with open(f"{out}/manifest.json", "w") as f:
        json.dump(manifest, f, indent=1, sort_keys=True)
        f.write("\n")
    for name in ("modern", "dirty", "ext2", "shared"):
        print(f"{name}.img.gz {os.path.getsize(f'{out}/{name}.img.gz'):,} bytes; "
              f"features {' '.join(manifest['images'][name]['superblock']['features'])}; "
              f"state {manifest['images'][name]['superblock']['state']}")


if __name__ == "__main__":
    if sys.argv[1:] == ["--inside"]:
        inside()
    else:
        env = dict(os.environ, PATH="/opt/homebrew/bin:" + os.environ.get("PATH", ""))
        rel = os.path.relpath(os.path.abspath(__file__), REPO)
        sys.exit(subprocess.run([f"{REPO}/downloads/tools/boox-tools", "python3", "-I", rel, "--inside"],
                                env=env).returncode)
