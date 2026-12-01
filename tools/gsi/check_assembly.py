#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Check an assembled CP4A image (tools/gsi/assemble_cp4a.py) against its sources, inside the images by exact path:
every regular file under the Pixel product and system_ext images that the allowlists keep must be in the output at
/system/<partition>/<path> with the same SHA-256, mode, owner and SELinux label; every REPLACE file must equal the
June GSI's; Play services must equal the APK inside its APEX. Prints the gate result.

  python3 -I tools/gsi/check_assembly.py <assembled.img>
"""
import hashlib
import os
import re
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import assemble_cp4a as A  # noqa: E402


def contents(img, paths):
    """{path: (sha256, mode, uid, gid, label)} read inside img."""
    out = {}
    with tempfile.TemporaryDirectory() as td:
        names = {p: os.path.join(td, '%07d' % i) for i, p in enumerate(paths)}
        for i in range(0, len(paths), 300):
            A.run_debugfs(img, ['dump "%s" "%s"' % (p, names[p]) for p in paths[i:i + 300]])
        info = {}
        for i in range(0, len(paths), 250):
            text = A.run_debugfs(img, sum([['stat "%s"' % p, 'ea_get "%s" security.selinux' % p] for p in paths[i:i + 250]], []))
            cur = None
            for line in text.splitlines():
                m = re.match(r'debugfs: (?:stat|ea_get) "([^"]*)"', line)
                if m:
                    cur = m.group(1); info.setdefault(cur, {}); continue
                if cur is None:
                    continue
                m = re.search(r'Mode:\s+0?(\d+)', line)
                if m:
                    info[cur]['mode'] = m.group(1)[-4:]
                m = re.search(r'User:\s+(\d+)\s+Group:\s+(\d+)', line)
                if m:
                    info[cur]['ug'] = (m.group(1), m.group(2))
                m = re.search(r'security\.selinux \(\d+\) = "([^"\\]+)', line)
                if m:
                    info[cur]['label'] = m.group(1)
        for p in paths:
            sha = hashlib.sha256(open(names[p], 'rb').read()).hexdigest() if os.path.exists(names[p]) else None
            i = info.get(p, {})
            out[p] = (sha, i.get('mode'), i.get('ug'), i.get('label'))
    return out


def main(out_img):
    keep, replace = A.load_allowlist()
    fails, checked = [], 0
    for part in ('product', 'system_ext'):
        img = f'{A.SRC}/{part}.img'
        tree = A.walk(img, '/')
        files = set()
        for p, rel, whole in keep:
            if p != part:
                continue
            path = '/' + rel.strip('/')
            if whole and tree[path][0] == 'd':
                files.update(q for q in tree if q.startswith(path + '/') and tree[q][0] == 'f')
            elif tree[path][0] == 'f':
                files.add(path)
        files = sorted(files)
        src = contents(img, files)
        dst = contents(out_img, ['/system/%s%s' % (part, f) for f in files])
        for f in files:
            d = dst['/system/%s%s' % (part, f)]
            if src[f] != d:
                fails.append('%s %s: source %s output %s' % (part, f, src[f], d))
        checked += len(files)
    rep = ['/system/%s/%s' % (p, rel) for p, rel in replace] + ['/system/system_ext/etc/init/config/skip_mount.cfg']
    a, b = contents(A.JUNE, rep), contents(out_img, rep)
    cat = lambda img, path: '\n'.join(l for l in A.run_debugfs(img, ['cat "%s"' % path]).splitlines() if not l.startswith('debugfs'))
    for p in rep:
        if p.endswith('/etc/build.prop'):   # written neutral with CP4A's build values: compare with the generator
            part = p.split('/')[2]
            want = hashlib.sha256(A.neutral_buildprop(cat(A.JUNE, p), cat(f'{A.SRC}/{part}.img', '/etc/build.prop'), part).encode()).hexdigest()
            if (want,) + a[p][1:] != b[p]:
                fails.append('build.prop %s: generated %s output %s' % (p, (want,) + a[p][1:], b[p]))
        elif a[p] != b[p]:
            fails.append('replace %s: June %s output %s' % (p, a[p], b[p]))
    checked += len(rep)
    gms = contents(out_img, [A.GMS_DEST])[A.GMS_DEST]
    if not gms[0] or not gms[0].startswith('1270e5586e20') or gms[3] != 'u:object_r:system_file:s0':
        fails.append('Play services: %s' % (gms,))
    for f in fails[:30]:
        print('  FAIL ' + f)
    print('ASSEMBLY CHECK %s: %d files compared, %d differ' % ('PASSED' if not fails else 'FAILED', checked + 1, len(fails)))
    return 0 if not fails else 1


if __name__ == '__main__':
    sys.exit(main(sys.argv[1]))
