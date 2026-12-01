#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Assemble one GSI-style system image from the Pixel Tablet CP4A partitions (milestone 5a,
docs/A17-QPR2-PROGRESS.md; decisions in reports/a17-qpr2/inventory/ALLOWLIST.md).

The CP4A system image keeps /system/product and /system/system_ext as links to separate partitions. A GSI carries
them as real directories inside system, and that is how this device's Onyx first-stage init and our recipe expect
it (skip_mount.cfg tells init not to mount product/system_ext). This tool:

  1. copies the CP4A system image and grows it to the size the recipe works in;
  2. replaces the two links with real directories (metadata as in today's June GSI);
  3. copies every KEEP item of the allowlists from the Pixel product and system_ext images: package directories
     whole, config files one by one, the font and sound directories; each file, directory and link with its own
     mode, owner and SELinux label as the source image stores them;
  4. puts the REPLACE items from today's June GSI (the empty product/system_ext SELinux files) and its
     skip_mount.cfg; the product and system_ext build.prop are written neutral, as the GSI's, but with CP4A's own
     build values (neutral_buildprop below), so the props loaded last do not claim the June build;
  5. lifts Play services (PrebuiltGmsCoreVic.apk) out of the gmssystem APEX, whose EROFS payload kernel 4.19
     cannot mount, as a plain priv-app.

Everything is read inside the images by exact path (debugfs), never through a Mac folder: the Mac's disk is
case-insensitive and merges files such as Arcturus.ogg and arcturus.ogg. Temporary copies get numbered names.
Nothing in the source images changes.

  python3 -I tools/gsi/assemble_cp4a.py <out.img>
"""
import csv
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

BASE = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))   # the repository root
E2 = '/usr/local/opt/e2fsprogs/sbin'
DEBUGFS = f'{E2}/debugfs'
SRC = f'{BASE}/downloads/gsi/cp4a-261105-040-a1/source'
JUNE = f'{BASE}/downloads/gsi/a17/system.img'
INV = f'{BASE}/reports/a17-qpr2/inventory'
SIZE = '4400M'   # the recipe's working size; the M3 slot image is built separately (milestone 6)
GMS_APEX = '/apex/com.google.android.gmssystem.prodvic.apex'   # inside the product image
GMS_DEST = '/system/product/priv-app/PrebuiltGmsCore/PrebuiltGmsCoreVic.apk'
EXTRA_DIRS = [('product', 'fonts'), ('product', 'media/audio')]   # ALLOWLIST.md section 4.3


# Product props the kept apps want, carried from CP4A's product build.prop (ALLOWLIST.md section 3); the sound
# names are files in the kept product/media/audio (June's Ring_Synth_04 and pixiedust are not in CP4A).
CARRY = re.compile(r'^(persist\.wm\.extensions\.enabled|ro\.com\.google\.clientidbase|ro\.error\.receiver\.system\.apps|'
                   r'ro\.atrace\.core\.services|ro\.config\.(alarm_alert|notification_sound|ringtone)|setupwizard\.theme|'
                   r'setupwizard\.feature\.[A-Za-z0-9_.]+)$')
# The only keys whose value comes from CP4A: the build's own date, uuid, id, tags, type and version lines. Every other
# line keeps June's value (identity, and platform knobs as the device runs them: page size, A/B list, roaming ...),
# with June's build id and incremental swapped for CP4A's inside it (fingerprint, description).
BUILD_VALUE = re.compile(r'^ro\.([a-z_]+\.)?build\.(date(\.utc)?|uuid|id|display\.id|tags|type|version\.[a-z_.]+)$')


def neutral_buildprop(june, cp4a, part):
    """June's neutral build.prop for this partition with CP4A's build values (BUILD_VALUE keys); every other line
    keeps June's value with the build id and incremental swapped; for product, the CARRY lines come from CP4A."""
    kv = lambda text: dict(l.split('=', 1) for l in text.splitlines() if '=' in l and not l.startswith('#'))
    jv, cv = kv(june), kv(cp4a)
    swaps = []
    for k in ('ro.build.id', 'ro.build.version.incremental', 'ro.%s.build.id' % part, 'ro.%s.build.version.incremental' % part):
        if k in jv and k in cv:
            swaps.append((jv[k], cv[k]))
    out, seen = [], set()
    for line in june.splitlines():
        if '=' not in line or line.startswith('#'):
            out.append(line); continue
        k, v = line.split('=', 1)
        seen.add(k)
        if part == 'product' and CARRY.match(k):
            if k in cv:
                out.append('%s=%s' % (k, cv[k]))
            continue                          # a June-only carry key (none today) is dropped with June's sounds
        if not BUILD_VALUE.match(k) or k not in cv:
            for a, b in swaps:
                v = v.replace(a, b)
            out.append('%s=%s' % (k, v))
        else:
            out.append('%s=%s' % (k, cv[k]))
    if part == 'product':
        extra = [k for k in cv if CARRY.match(k) and k not in seen]
        if extra:
            out.append('# carried from CP4A (Android 17 QPR2) product build.prop, generic lines only')
            out += ['%s=%s' % (k, cv[k]) for k in extra]
    return '\n'.join(out) + '\n'


def run_debugfs(img, cmds, write=False):
    with tempfile.NamedTemporaryFile('w', suffix='.cmds', delete=False) as f:
        f.write('\n'.join(cmds) + '\n')
        name = f.name
    try:
        args = [DEBUGFS] + (['-w'] if write else []) + ['-f', name, img]
        return subprocess.run(args, capture_output=True, text=True, errors='replace').stdout
    finally:
        os.unlink(name)


def walk(img, root):
    """{path: (kind, mode, uid, gid)} for everything under root inside img; kind d, f or l."""
    out, todo = {}, [root]
    while todo:
        batch, todo = todo[:200], todo[200:]
        text = run_debugfs(img, ['ls -p "%s"' % d for d in batch])
        cur = None
        for line in text.splitlines():
            m = re.match(r'debugfs: ls -p "(.*)"$', line)
            if m:
                cur = m.group(1); continue
            parts = line.strip('/').split('/')
            if cur is None or len(parts) < 5 or parts[4] in ('.', '..', ''):
                continue
            mode, uid, gid, name = parts[1], parts[2], parts[3], parts[4]
            full = (cur.rstrip('/') + '/' + name) if cur != '/' else '/' + name
            kind = {'04': 'd', '10': 'f', '12': 'l'}.get(mode[:2])
            if not kind:
                continue
            out[full] = (kind, mode, uid, gid)
            if kind == 'd':
                todo.append(full)
    return out


def meta(img, paths):
    """{path: (label, link_target)} read inside img."""
    res = {}
    for i in range(0, len(paths), 250):
        chunk = paths[i:i + 250]
        text = run_debugfs(img, sum([['stat "%s"' % p, 'ea_get "%s" security.selinux' % p] for p in chunk], []))
        cur = None
        for line in text.splitlines():
            m = re.match(r'debugfs: (?:stat|ea_get) "([^"]*)"', line)
            if m:
                cur = m.group(1); res.setdefault(cur, [None, None]); continue
            if cur is None:
                continue
            m = re.search(r'security\.selinux \(\d+\) = "([^"\\]+)', line)
            if m:
                res[cur][0] = m.group(1)
            m = re.search(r'Fast link dest: "(.*)"', line)
            if m:
                res[cur][1] = m.group(1)
    return res


def load_allowlist():
    keep = []   # (partition, relpath, whole_dir)
    replace = []
    for name, whole in (('allowlist-apks.tsv', True), ('allowlist-cfg.tsv', False)):
        for r in csv.DictReader(open(f'{INV}/{name}'), delimiter='\t'):
            if r['decision'] == 'KEEP':
                keep.append((r['partition'], r['path'], whole))
            elif r['decision'] == 'REPLACE':
                replace.append((r['partition'], r['path']))
    for part, rel in EXTRA_DIRS:
        keep.append((part, rel, True))
    return keep, replace


def main(out):
    keep, replace = load_allowlist()
    print('allowlist: %d KEEP items, %d REPLACE files' % (len(keep), len(replace)))
    shutil.copyfile(f'{SRC}/system.img', out)
    subprocess.run([f'{E2}/e2fsck', '-f', '-y', out], capture_output=True)
    r = subprocess.run([f'{E2}/resize2fs', out, SIZE], capture_output=True, text=True)
    if r.returncode != 0:
        sys.exit('resize2fs: ' + (r.stderr or r.stdout))
    cmds = []
    made = set()

    def mkdir(dest, mode, uid, gid, label):
        if dest in made:
            return
        cmds.extend(['mkdir "%s"' % dest, 'set_inode_field "%s" mode 0%s' % (dest, mode),
                     'set_inode_field "%s" uid %s' % (dest, uid), 'set_inode_field "%s" gid %s' % (dest, gid),
                     'ea_set "%s" security.selinux %s' % (dest, label)])
        made.add(dest)

    # 2. the two links become directories, with the metadata today's June GSI gives them
    jm = meta(JUNE, ['/system/product', '/system/system_ext'])
    jw = walk(JUNE, '/system')
    for d in ('/system/product', '/system/system_ext'):
        k, mode, uid, gid = jw[d]
        cmds.append('rm "%s"' % d)
        mkdir(d, mode, uid, gid, jm[d][0])

    work = tempfile.mkdtemp(prefix='assemble-cp4a-')
    seq = [0]

    def copy_from(src_img, src_path, dest, kind, mode, uid, gid, label, link):
        if kind == 'd':
            mkdir(dest, mode, uid, gid, label)
        elif kind == 'l':
            cmds.extend(['symlink "%s" "%s"' % (dest, link), 'ea_set "%s" security.selinux %s' % (dest, label)])
        else:
            seq[0] += 1
            local = os.path.join(work, '%07d' % seq[0])
            pending_dumps.append((src_img, src_path, local))
            cmds.extend(['write "%s" "%s"' % (local, dest), 'set_inode_field "%s" mode 0%s' % (dest, mode),
                         'set_inode_field "%s" uid %s' % (dest, uid), 'set_inode_field "%s" gid %s' % (dest, gid),
                         'ea_set "%s" security.selinux %s' % (dest, label)])

    pending_dumps = []
    copied = {}
    for part in ('product', 'system_ext'):
        img = f'{SRC}/{part}.img'
        tree = walk(img, '/')
        items = [(rel, whole) for p, rel, whole in keep if p == part]
        wanted = set()
        for rel, whole in items:
            path = '/' + rel.strip('/')
            if path not in tree:
                sys.exit('KEEP item not in the %s image: %s' % (part, path))
            if whole and tree[path][0] == 'd':
                wanted.update(p for p in tree if p == path or p.startswith(path + '/'))
            else:
                wanted.add(path)
        # every parent directory of a kept item, with its own metadata from the source image
        for p in list(wanted):
            q = os.path.dirname(p)
            while q not in ('/', ''):
                wanted.add(q)
                q = os.path.dirname(q)
        md = meta(img, sorted(wanted))
        for p in sorted(wanted, key=lambda x: (x.count('/'), x)):
            kind, mode, uid, gid = tree[p]
            label, link = md.get(p, [None, None])
            if not label:
                sys.exit('no SELinux label for %s in %s' % (p, part))
            copy_from(img, p, '/system/%s%s' % (part, p), kind, mode, uid, gid, label, link)
        copied[part] = sum(1 for p in wanted if tree[p][0] == 'f')

    # 4. REPLACE items and skip_mount.cfg from today's June GSI
    # skip_mount.cfg: in the June GSI /system/etc/init/config is a link to /system/system_ext/etc/init/config, which
    # holds the file; CP4A system has neither
    rep_paths = ['/system/%s/%s' % (p, rel) for p, rel in replace] + ['/system/system_ext/etc/init/config/skip_mount.cfg']
    jall = walk(JUNE, '/system/etc/init') ; jall.update(walk(JUNE, '/system/product/etc')); jall.update(walk(JUNE, '/system/system_ext/etc'))
    jmeta = meta(JUNE, [p for p in rep_paths if p in jall])
    missing = [p for p in rep_paths if p not in jall]
    for p in rep_paths:
        if p not in jall:
            continue
        kind, mode, uid, gid = jall[p]
        q = os.path.dirname(p)
        chain = []
        while q not in ('/system', '/system/product', '/system/system_ext') and q not in made:
            chain.append(q); q = os.path.dirname(q)
        for d in reversed(chain):
            if d in jall:
                dk, dm, du, dg = jall[d]
                mkdir(d, dm, du, dg, meta(JUNE, [d])[d][0])
        cmds.append('rm "%s"' % p)
        if p.endswith('/etc/build.prop'):
            part = p.split('/')[2]
            local = os.path.join(work, 'buildprop-%s' % part)
            cat = lambda img, path: '\n'.join(l for l in run_debugfs(img, ['cat "%s"' % path]).splitlines()
                                               if not l.startswith('debugfs'))
            open(local, 'w').write(neutral_buildprop(cat(JUNE, p), cat(f'{SRC}/{part}.img', '/etc/build.prop'), part))
            cmds.extend(['write "%s" "%s"' % (local, p), 'set_inode_field "%s" mode 0%s' % (p, mode),
                         'set_inode_field "%s" uid %s' % (p, uid), 'set_inode_field "%s" gid %s' % (p, gid),
                         'ea_set "%s" security.selinux %s' % (p, jmeta[p][0])])
            continue
        copy_from(JUNE, p, p, kind, mode, uid, gid, jmeta[p][0], jmeta[p][1])
    lk = meta(JUNE, ['/system/etc/init/config'])['/system/etc/init/config']
    cmds.extend(['symlink "/system/etc/init/config" "%s"' % lk[1], 'ea_set "/system/etc/init/config" security.selinux %s' % lk[0]])
    print('replaced from the June GSI: %d files; not present there (left out): %s; link /system/etc/init/config -> %s'
          % (len(rep_paths) - len(missing), missing, lk[1]))

    # 5. Play services out of its EROFS APEX
    apex_local = os.path.join(work, 'gms.apex')
    run_debugfs(f'{SRC}/product.img', ['dump "%s" "%s"' % (GMS_APEX, apex_local)])
    with zipfile.ZipFile(apex_local) as z:
        z.extract('apex_payload.img', work)
    ext = os.path.join(work, 'gms-extract')
    r = subprocess.run(['fsck.erofs', '--extract=' + ext, os.path.join(work, 'apex_payload.img')], capture_output=True, text=True)
    gms = [os.path.join(dp, f) for dp, _, fs in os.walk(ext) for f in fs if f == 'PrebuiltGmsCoreVic.apk']
    if len(gms) != 1:
        sys.exit('Play services APK not found in the APEX payload: %s %s' % (gms, r.stderr[-300:]))
    mkdir('/system/product/priv-app/PrebuiltGmsCore', '40755', '0', '0', 'u:object_r:system_file:s0')
    cmds.extend(['write "%s" "%s"' % (gms[0], GMS_DEST), 'set_inode_field "%s" mode 0100644' % GMS_DEST,
                 'set_inode_field "%s" uid 0' % GMS_DEST, 'set_inode_field "%s" gid 0' % GMS_DEST,
                 'ea_set "%s" security.selinux u:object_r:system_file:s0' % GMS_DEST])
    print('Play services: %s (%d bytes, sha %s)' % (GMS_DEST, os.path.getsize(gms[0]),
                                                    hashlib.sha256(open(gms[0], 'rb').read()).hexdigest()[:12]))

    # the file contents, dumped from the source images under numbered names
    by_img = {}
    for src_img, src_path, local in pending_dumps:
        by_img.setdefault(src_img, []).append('dump "%s" "%s"' % (src_path, local))
    for src_img, dumps in by_img.items():
        for i in range(0, len(dumps), 400):
            run_debugfs(src_img, dumps[i:i + 400])
    lost = [l for _, _, l in pending_dumps if not os.path.exists(l)]
    if lost:
        sys.exit('%d files could not be read from the source images' % len(lost))
    log = run_debugfs(out, cmds, write=True)
    open(out + '.assemble.log', 'w').write(log)
    bad = [l for l in log.splitlines() if re.search(r'rror|No such|ailed|not found|exists', l)
           and 'rm: File not found' not in l]
    shutil.rmtree(work, ignore_errors=True)
    r = subprocess.run([f'{E2}/e2fsck', '-f', '-n', out], capture_output=True, text=True)
    print('copied files: product %d, system_ext %d; debugfs complaints: %d; e2fsck: %s' % (
        copied['product'], copied['system_ext'], len(bad), 'clean' if r.returncode == 0 else 'ERRORS'))
    for l in bad[:20]:
        print('  ' + l)
    return 0 if not bad and r.returncode == 0 else 1


if __name__ == '__main__':
    sys.exit(main(sys.argv[1]))
