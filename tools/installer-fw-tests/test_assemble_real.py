# SPDX-License-Identifier: AGPL-3.0-only
"""Assembly against real images (not shipped; slow; skips without fixtures):
 - 4.2 slot A from Boox's stock vendor plus the 7-block patch reproduces the released 1.0.1 super byte for byte;
 - 4.3.1 slot B from the device capture verifies, with empty tables in the other metadata slots."""
import os
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
D = ROOT + "/downloads"
NEED = [D + "/fw-extract/vendor.img", D + "/gsi/vendor-fixed.img", D + "/gsi/release/go7-bookedos-1.0.1/system-2700.img",
        ROOT + "/backups/2026-12-01-go7-whole-stock-4.3.1/manifest.json"]


@unittest.skipUnless(all(os.path.exists(p) for p in NEED), "real images not present")
class AssembleReal(unittest.TestCase):
    def test_42a_reproduces_release(self):
        import sys, json, hashlib, time
        sys.path.insert(0, ROOT + '/bookedos-installer')
        import assemble as A
        D = ROOT + '/downloads'
        R = D + '/gsi/release/go7-bookedos-1.0.1'
        t = time.time()
        patch = A.make_blockpatch(D + '/fw-extract/vendor.img', D + '/gsi/vendor-fixed.img')
        json.dump(patch, open(D + '/installer-fw-tests/vendor-42-blockpatch.json', 'w'))
        print('blockpatch blocks', len(patch['blockpatch']), 'input', patch['input_sha256'][:12], 'output', patch['output_sha256'][:12], round(time.time()-t), 's')
        def src(p, want=None):
            r = A.file_reader(p); return (r, r.size, want)
        stock = A.file_reader(D + '/fw-extract/vendor.img')
        vendor = A.apply_transform(stock, stock.size, patch)
        plan = A.build('_a', 0, src(R + '/system-2700.img'), src(R + '/flash/product_a.img'), src(R + '/flash/system_ext_a.img'),
                       (vendor, stock.size, patch['output_sha256']), src(D + '/fw-extract/odm.img'), others='same')
        out = D + '/installer-fw-tests/super-42a-assembled.img'
        got = A.materialize(plan, out)
        print('assembled and verified', {k: v[:12] for k, v in got.items()}, round(time.time()-t), 's')
        h = hashlib.sha256(); f = open(out, 'rb')
        for b in iter(lambda: f.read(64 << 20), b''): h.update(b)
        assert h.hexdigest().startswith('0887b65cb9138e21'), h.hexdigest()

    def test_431b_from_capture(self):
        import sys, time
        sys.path.insert(0, ROOT + '/bookedos-installer')
        import assemble as A, capture, lpmeta, admit
        D = ROOT + '/downloads'; R = D + '/gsi/release/go7-bookedos-1.0.1'
        cap = capture.Capture(ROOT + '/backups/2026-12-01-go7-whole-stock-4.3.1')
        so = cap.m['gpt']['super']['offset']
        rep = lpmeta.parse_and_validate(cap.read(so, 1 << 20))
        def logical(name):
            r = admit.logical_reader(cap.read, so, lpmeta.extents_of(rep, 1, name)); return r
        v, o = logical('vendor_b'), logical('odm_b')
        def src(p):
            r = A.file_reader(p); return (r, r.size, None)
        t = time.time()
        plan = A.build('_b', 1, src(R + '/system-2700.img'), src(R + '/flash/product_a.img'), src(R + '/flash/system_ext_a.img'),
                       (v, v.size, '8676c7db3f99505e7126cd8e8f0acd0d6e3bbd3953a77d9d60b292e0627f42a7'),
                       (o, o.size, '3168cc832fc47a8ab052344e97967ba8b699513f05fa531dc091957cd0b5d929'))
        got = A.materialize(plan, D + '/installer-fw-tests/super-431b-assembled.img')
        print('assembled 4.3.1/_b and verified in', round(time.time() - t), 's:', {k: v[:12] for k, v in got.items()})
        print('writes in order:', [(n, off) for off, ln, n in plan.writes()])
        r2 = lpmeta.parse_and_validate(open(D + '/installer-fw-tests/super-431b-assembled.img','rb').read(1 << 20))
        assert [len((s['table'] or {}).get('partitions', [])) for s in r2.slots] == [0, 6, 0]
        print('slots:', [(s['slot'], [p['name'] for p in (s['table'] or {}).get('partitions', [])]) for s in r2.slots])


if __name__ == "__main__":
    unittest.main()
