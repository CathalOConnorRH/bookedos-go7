#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Copy an ext4 system image into a fresh ext4 file system of another size (milestone 6, the 2700 MiB slots of the M3
layout, docs/specs/UPDATES.md). resize2fs cannot shrink these images far enough (2026-11-11: its minimum for a 2.1 GiB
tree was 3203 MiB, the blocks are spread over the whole 4400 MiB), so the tree is copied instead.

The new file system gets the source's features, UUID, volume name and directory hash seed. Every entry is read inside
the source by exact path (debugfs; never through a Mac folder, which is case-insensitive) and written with its type,
mode, owner, times and EVERY extended attribute as raw bytes (security.selinux, security.capability, ...). Hard links
stay hard links. Afterwards every entry of both images is compared (content SHA-256, type, mode, owner, link target,
all extended attributes) and e2fsck runs; any difference fails.

    python3 -I tools/gsi/clone_ext4.py <source.img> <out.img> <size-MiB>
"""
import hashlib, os, re, subprocess, sys, tempfile

E2 = "/usr/local/opt/e2fsprogs/sbin"
DFS, MKE2FS, E2FSCK = f"{E2}/debugfs", f"{E2}/mke2fs", f"{E2}/e2fsck"
FEATURES = {"ext_attr", "dir_index", "filetype", "extent", "sparse_super", "large_file", "huge_file", "uninit_bg",
            "dir_nlink", "extra_isize"}


def debugfs(img, cmds, write=False):
    with tempfile.NamedTemporaryFile("w", suffix=".cmds", delete=False) as f:
        f.write("\n".join(cmds) + "\n"); name = f.name
    try:
        r = subprocess.run([DFS] + (["-w"] if write else []) + ["-f", name, img], capture_output=True, text=True, errors="replace")
        return r.stdout, r.stderr
    finally:
        os.unlink(name)


def stats(img):
    out = debugfs(img, ["stats"])[0]
    g = lambda k: re.search(rf"^{k}:\s+(.*)$", out, re.M).group(1).strip()
    return {"features": set(g("Filesystem features").split()), "uuid": g("Filesystem UUID"), "label": g("Filesystem volume name"),
            "seed": g("Directory Hash Seed"), "hash": g("Default directory hash"), "inodes": int(g("Inode count")),
            "free_inodes": int(g("Free inodes")), "blocks": int(g("Block count")), "free_blocks": int(g("Free blocks"))}


def walk(img):
    """[(path, inode, mode_octal_str)] in creation order (parents first), root excluded"""
    out, todo = [], ["/"]
    while todo:
        batch, todo = todo[:200], todo[200:]
        text = debugfs(img, ['ls -p "%s"' % d for d in batch])[0]
        cur = None
        for line in text.splitlines():
            m = re.match(r'debugfs: ls -p "(.*)"$', line)
            if m:
                cur = m.group(1); continue
            p = line.strip("/").split("/")
            if cur is None or len(p) < 5 or p[4] in (".", "..", ""):
                continue
            full = (cur.rstrip("/") + "/" + p[4]) if cur != "/" else "/" + p[4]
            if int(p[0]) == 0:
                # a deleted entry kept as an empty slot (inode 0): debugfs rm leaves one when the name was first in
                # its directory block (the recipe's stale services.odex, 2026-11-15); valid ext4, nothing to copy
                continue
            out.append((full, int(p[0]), p[1]))
            if p[1].startswith("04"):
                todo.append(full)
    return out


def meta(img, paths, work, tag):
    """{path: dict(uid, gid, atime, mtime, ctime, link, xattrs{name: bytes})} for every path (and the root)"""
    res = {p: {"xattrs": {}} for p in paths}
    for i in range(0, len(paths), 300):
        chunk = paths[i:i + 300]
        out = debugfs(img, sum([['stat "%s"' % p, 'ea_list "%s"' % p] for p in chunk], []))[0]
        cur = None
        for line in out.splitlines():
            m = re.match(r'debugfs: (stat|ea_list) "(.*)"$', line)
            if m:
                cur = m.group(2); continue
            if cur is None:
                continue
            r = res[cur]
            m = re.search(r"User:\s+(\d+)\s+Group:\s+(\d+)", line)
            if m:
                r["uid"], r["gid"] = m.group(1), m.group(2)
            for k in ("atime", "mtime", "ctime"):
                m = re.match(rf"\s*{k}:\s+0x([0-9a-f]+)", line)
                if m:
                    r[k] = int(m.group(1), 16)
            m = re.match(r'Fast link dest: "(.*)"$', line)
            if m:
                r["link"] = m.group(1)
            # "  security.selinux (27) = "u:...\000"" for short values, "  security.selinux (42)" alone for long ones
            m = re.match(r"\s+([a-z]+\.[A-Za-z0-9_.]+)(?: \(\d+\))?(?:\s*=.*)?$", line)
            if m:
                r["xattrs"][m.group(1)] = None
    # raw xattr values through files (binary-safe)
    cmds, where = [], []
    for p in paths:
        for n in res[p]["xattrs"]:
            f = os.path.join(work, f"{tag}-x{len(where):07d}")
            cmds.append('ea_get -f "%s" "%s" %s' % (f, p, n)); where.append((p, n, f))
    for i in range(0, len(cmds), 500):
        debugfs(img, cmds[i:i + 500])
    for p, n, f in where:
        res[p]["xattrs"][n] = open(f, "rb").read() if os.path.exists(f) else None
    return res


def slow_link(img, path, work, tag):
    """the target of a symlink too long for a fast link"""
    f = os.path.join(work, f"{tag}-slow"); debugfs(img, ['dump "%s" "%s"' % (path, f)])
    return open(f, "rb").read().decode()


def contents(img, files, work, tag):
    names = {p: os.path.join(work, f"{tag}-f{i:07d}") for i, p in enumerate(files)}
    for i in range(0, len(files), 300):
        debugfs(img, ['dump "%s" "%s"' % (p, names[p]) for p in files[i:i + 300]])
    return names


def sha(f):
    h = hashlib.sha256()
    with open(f, "rb") as fh:
        for c in iter(lambda: fh.read(1 << 20), b""):
            h.update(c)
    return h.hexdigest()


def snapshot(img, work, tag):
    entries = walk(img)
    paths = ["/"] + [p for p, _, _ in entries]
    m = meta(img, paths, work, tag)
    files = [p for p, _, mode in entries if mode.startswith("10")]
    names = contents(img, files, work, tag)
    snap = {}
    for p, ino, mode in [("/", 2, debugfs(img, ['ls -p "/"'])[0].splitlines()[0].strip("/").split("/")[1])] + entries:
        d = dict(mode=mode, uid=m[p].get("uid"), gid=m[p].get("gid"), xattrs=m[p]["xattrs"], mtime=m[p].get("mtime"))
        if mode.startswith("10"):
            d["sha"] = sha(names[p])
        if mode.startswith("12"):
            d["link"] = m[p].get("link") or slow_link(img, p, work, tag)
        snap[p] = d
    return entries, m, names, snap


def main(src, out, size_mib):
    size_mib = int(size_mib)
    work = tempfile.mkdtemp(prefix="clone-")
    s = stats(src)
    if s["features"] != FEATURES:
        sys.exit(f"!! source features {sorted(s['features'])} are not the ones this tool reproduces")
    used = (s["blocks"] - s["free_blocks"]) * 4096 / 2**20
    print(f"SOURCE {src}: {used:.0f} MiB used, {s['inodes'] - s['free_inodes']} inodes used; OUT {out}: {size_mib} MiB")
    entries, m, names, snap = snapshot(src, work, "s")
    inodes = max(16384, 2 * len(entries))
    if os.path.exists(out):
        os.unlink(out)
    r = subprocess.run([MKE2FS, "-q", "-F", "-t", "ext4", "-b", "4096", "-I", "256", "-N", str(inodes), "-m", "0",
                        "-L", s["label"], "-U", s["uuid"], "-E", f"hash_seed={s['seed']},root_owner=0:0",
                        "-O", "^has_journal,^resize_inode,^flex_bg,^64bit,^metadata_csum,^metadata_csum_seed,^orphan_file,uninit_bg",
                        out, f"{size_mib}M"], capture_output=True, text=True)
    if r.returncode:
        sys.exit("!! mke2fs: " + r.stderr)
    t = stats(out)
    if t["features"] != FEATURES:
        sys.exit(f"!! new file system has features {sorted(t['features'])}, wanted {sorted(FEATURES)}")
    cmds, first = [], {}

    def attrs(p, d, ino_is_new=True):
        c = ['set_inode_field "%s" mode 0%s' % (p, d["mode"]), 'set_inode_field "%s" uid %s' % (p, m[p]["uid"]),
             'set_inode_field "%s" gid %s' % (p, m[p]["gid"])]
        for k in ("atime", "mtime", "ctime"):
            if m[p].get(k) is not None:
                c.append('set_inode_field "%s" %s 0x%x' % (p, k, m[p][k]))
        for n, v in m[p]["xattrs"].items():
            if v is None:
                continue
            f = os.path.join(work, "set-%07d" % len(first_x)); first_x.append(f)
            open(f, "wb").write(v)
            c.append('ea_set -f "%s" "%s" %s' % (f, p, n))
        return c

    first_x = []
    links = {}
    for p, ino, mode in entries:
        links[ino] = links.get(ino, 0) + 1
    cmds += attrs("/", snap["/"])
    for p, ino, mode in entries:
        d = snap[p]
        if ino in first:                                   # a hard link to an inode already written
            cmds.append('ln "%s" "%s"' % (first[ino], p)); continue
        first[ino] = p
        if mode.startswith("04"):
            if p == "/lost+found":
                cmds += attrs(p, d); continue
            cmds.append('mkdir "%s"' % p)
        elif mode.startswith("10"):
            cmds.append('write "%s" "%s"' % (names[p], p))
        elif mode.startswith("12"):
            cmds.append('symlink "%s" "%s"' % (p, d["link"]))
        else:
            sys.exit(f"!! {p}: file type {mode} not handled")
        cmds += attrs(p, d)
    for ino, n in links.items():
        if n > 1:
            cmds.append('set_inode_field "%s" links_count %d' % (first[ino], n))
    o, e = debugfs(out, cmds, write=True)
    bad = [l for l in (o + e).splitlines() if not l.startswith("debugfs") and re.search(r"rror|No such|ailed|not found|Could not", l)]
    if bad:
        print("\n".join("  debugfs: " + l for l in bad[:20])); sys.exit("!! debugfs reported problems")
    r = subprocess.run([E2FSCK, "-f", "-n", out], capture_output=True, text=True)
    if r.returncode:
        sys.exit("!! e2fsck on the new image:\n" + (r.stdout + r.stderr)[-2000:])
    # compare every entry
    _, _, _, snap2 = snapshot(out, work, "d")
    diff = []
    for p in sorted(set(snap) | set(snap2)):
        a, b = snap.get(p), snap2.get(p)
        if a is None or b is None:
            diff.append(f"{p}: only in {'source' if b is None else 'copy'}"); continue
        for k in ("mode", "uid", "gid", "sha", "link", "xattrs", "mtime"):
            if a.get(k) != b.get(k):
                diff.append(f"{p}: {k} differs")
    for l in diff[:30]:
        print("  DIFF " + l)
    u = stats(out)
    print(f"COPY {'IDENTICAL' if not diff else 'DIFFERS'}: {len(snap)} entries compared, {len(diff)} differ; "
          f"{(u['blocks'] - u['free_blocks']) * 4096 / 2**20:.0f} MiB used of {size_mib}, {u['free_inodes']} inodes free; e2fsck clean")
    return 0 if not diff else 1


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    sys.exit(main(*sys.argv[1:4]))
