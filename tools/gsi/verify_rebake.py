#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Milestone 4 gate: does a built system image reproduce the running Go 7? (docs/A17-REBAKE-INVENTORY.md)

Compares every file of the device lists (reports/a17-qpr2/m4/device-system.sha256 and .stat, taken with
`find / -xdev` on the running unit) with the image, read INSIDE the image by exact path through debugfs: never
through an unpacked Mac folder, whose case-insensitive names merge files such as Arcturus.ogg and arcturus.ogg.
Content (SHA-256), mode, owner and SELinux label are compared. Differences that are intended are listed in
EXPECTED with the reason; anything else fails the gate.

  python3 -I tools/gsi/verify_rebake.py <image> [reports/a17-qpr2/m4]
"""
import hashlib
import os
import re
import subprocess
import sys
import tempfile

DEBUGFS = '/usr/local/opt/e2fsprogs/sbin/debugfs'

# path -> why it may differ from the device (content or presence)
EXPECTED = {
    '/system/build.prop': 'build stamp and display id of the new image',
    '/system/etc/bookedos/version.json': 'the new image declares 17.0.5 with its own base id (the device file named the wrong base)',
    '/system/bin/booxboot.sh': 'the repo version is newer than the device copy (adds the 2026-10-07 epd.override seeding)',
    '/system/etc/booxos/pif.env': 'the repo profile; the two lines added live on 09-15 are set by booxboot.sh itself',
    '/system/product/app/BookedReader/BookedReader.apk': 'the device runs a newer /data copy, now baked as the system copy',
    '/system/product/app/BookedNotes/BookedNotes.apk': 'the device runs a newer /data copy, now baked as the system copy',
    '/system/product/app/BookedKeyboard/BookedKeyboard.apk': 'new in the image: the keyboard lived only in /data',
    '/system/product/etc/security/adb_keys': 'the same Mac key; only its comment changed (the Mac is now MacBook-Pro-9.local)',
    '/system/etc/booxos/epd.override': 'the default display settings the recipe adds since 2026-10-07; booxboot.sh copies it only '
                                       'when /data/local/onyx/epd.override is missing, so the device keeps its own',
    '/system/product/app/Chrome/Chrome.apk.gz': 'Chrome kept as a system app (2026-09-27: core apps include Chrome); '
                                                'the device runs Chrome from /data, which stays the update over it',
    '/system/product/app/Chrome-Stub/Chrome-Stub.apk': 'Chrome kept as a system app, its stub (same reason)',
}
# path -> why its label may differ from the device's
EXPECTED_LABEL = {
    '/system/bin/epdbridge': 'the recipe labels it shell_exec, as api35i booted with from a fresh flash; the device copy '
                             'carries system_file, inherited by an earlier push that kept the replaced file\'s label',
}
EXPECTED_PREFIX = {
    '/system/product/app/BookedKeyboard/': 'new in the image: the keyboard and its native libraries',
    '/system/product/app/BookedReader/lib/': 'native libraries of the newer reader',
    '/system/product/app/BookedNotes/lib/': 'native libraries of the newer notes app',
}


def expected(path):
    if path in EXPECTED:
        return EXPECTED[path]
    for pre, why in EXPECTED_PREFIX.items():
        if path.startswith(pre):
            return why
    return None


def debugfs(img, cmds):
    with tempfile.NamedTemporaryFile('w', suffix='.cmds', delete=False) as f:
        f.write('\n'.join(cmds) + '\n')
        name = f.name
    try:
        r = subprocess.run([DEBUGFS, '-f', name, img], capture_output=True, text=True, errors='replace')
        return r.stdout
    finally:
        os.unlink(name)


def image_files(img):
    """Every regular file in the image with its path, by walking directories inside the image."""
    out, todo = [], ['/']
    while todo:
        batch, todo = todo[:200], todo[200:]
        text = debugfs(img, ['ls -p "%s"' % d for d in batch])
        cur = None
        for line in text.splitlines():
            m = re.match(r'debugfs: ls -p "(.*)"$', line)
            if m:
                cur = m.group(1); continue
            parts = line.strip('/').split('/')   # inode, mode, uid, gid, name, size
            if cur is None or len(parts) < 5 or parts[4] in ('.', '..', ''):
                continue
            mode, name = parts[1], parts[4]
            full = (cur.rstrip('/') + '/' + name) if cur != '/' else '/' + name
            if mode.startswith('04'):
                if full not in ('/proc', '/sys', '/dev', '/data', '/mnt', '/metadata', '/storage', '/apex'):
                    todo.append(full)
            elif mode.startswith('10'):
                out.append(full)
    return out


def main(img, folder='reports/a17-qpr2/m4'):
    dev = {}
    for l in open(os.path.join(folder, 'device-system.sha256'), errors='replace'):
        l = l.rstrip('\n')
        if len(l) > 66:
            dev[l[66:]] = l[:64]
    stat = {}
    for l in open(os.path.join(folder, 'device-system.stat'), errors='replace'):
        p = l.rstrip('\n').split('|')
        if len(p) >= 6 and p[1] == 'regular file':
            stat[p[0]] = (p[2], p[3], p[4], p[5])
    files = image_files(img)
    img_set = set(files)
    print('device files %d, image files %d' % (len(dev), len(files)))
    with tempfile.TemporaryDirectory() as td:
        idx = {p: os.path.join(td, '%06d' % i) for i, p in enumerate(files)}
        for i in range(0, len(files), 300):
            debugfs(img, ['dump "%s" "%s"' % (p, idx[p]) for p in files[i:i + 300]])
        sha = {}
        for p in files:
            with open(idx[p], 'rb') as f:
                sha[p] = hashlib.sha256(f.read()).hexdigest()
    meta = {}
    for i in range(0, len(files), 300):
        # stat for mode and owner; ea_get for the label (stat leaves out labels longer than about 40 bytes)
        text = debugfs(img, sum([['stat "%s"' % p, 'ea_get "%s" security.selinux' % p] for p in files[i:i + 300]], []))
        cur = None
        for line in text.splitlines():
            m = re.match(r'debugfs: (?:stat|ea_get) "([^"]*)"', line)
            if m:
                cur = m.group(1); meta.setdefault(cur, {}); continue
            if cur is None:
                continue
            m = re.search(r'Mode:\s+0?(\d+)', line)
            if m:
                meta[cur]['mode'] = m.group(1).lstrip('0') or '0'
            m = re.search(r'User:\s+(\d+)\s+Group:\s+(\d+)', line)
            if m:
                meta[cur]['uid'], meta[cur]['gid'] = m.group(1), m.group(2)
            m = re.search(r'security\.selinux \(\d+\) = "([^"\\]+)', line)   # "u:object_r:system_file:s0\000"
            if m:
                meta[cur]['label'] = m.group(1)
    fail, notes = [], []
    for p, h in sorted(dev.items()):
        why = expected(p)
        if p not in img_set:
            (notes if why else fail).append('missing in the image: %s%s' % (p, ' (%s)' % why if why else ''))
            continue
        if sha[p] != h:
            (notes if why else fail).append('content differs: %s%s' % (p, ' (%s)' % why if why else ''))
        if p in stat:
            mode, uid, gid, label = stat[p]
            m = meta.get(p, {})
            got = (m.get('mode', '?')[-3:], m.get('uid'), m.get('gid'), m.get('label'))
            if got != (mode, uid, gid, label):
                line = 'metadata differs: %s device %s image %s' % (p, (mode, uid, gid, label), got)
                if got[:3] == (mode, uid, gid) and p in EXPECTED_LABEL:
                    notes.append(line + ' (%s)' % EXPECTED_LABEL[p])
                else:
                    fail.append(line)
    for p in sorted(img_set - set(dev)):
        why = expected(p)
        (notes if why else fail).append('only in the image: %s%s' % (p, ' (%s)' % why if why else ''))
    for n in notes:
        print('  expected  ' + n)
    for f in fail:
        print('  FAIL      ' + f)
    print('GATE %s: %d unexpected differences, %d expected' % ('PASSED' if not fail else 'FAILED', len(fail), len(notes)))
    return 0 if not fail else 1


if __name__ == '__main__':
    sys.exit(main(*sys.argv[1:3]))
