# SPDX-License-Identifier: AGPL-3.0-only
"""devprofile: P-256 verification against openssl-made vectors, envelope loading, maintainer binding (fast)."""
import base64
import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import devprofile as D  # noqa: E402

# Test keys made with openssl on 2026-12-01 for these tests only; they sign nothing real.
PUB = bytes.fromhex("3059301306072a8648ce3d020106082a8648ce3d03010703420004ef05df28c7ef9434b264cb85ee136345e7fbf1f234b2cfc2bc0c0c3f4802d08de286afc40c74e4e2a20250525f92c02aeb61009d17da342e901326596359853e")
MPUB = bytes.fromhex("3059301306072a8648ce3d020106082a8648ce3d0301070342000455ab425752feb0e21d61b6d12889339096c7eb24c2375574ea4d7566d0e3787f88785fe75dd16f7d0ea41332094dccaf86e833253738ce0d25638932ad2303aa")
DATA = '{"schema":1,"device":"go7"}'.encode()
SIG = bytes.fromhex("304502210098f2e202dc49568159c7b94d0d5bc5bdfae277acfaca8a40e16e5baefd573d980220145cb4ccd4dfe6ff54b7788765f7663babca429196875036aeca95f7aa171369")
PROF = '{"schema":1,"device":"go7","revision":1,"layout":{},"classes":{},"avb_keys":{},"identities":[{"identity":"abc","label":"t"}]}'
PROF_SIG = bytes.fromhex("3045022100f00afc57b9ecb4febd9c0e702e1de5d2c7f2f0fc938a4e39dc5ee87d12a6e8590220395eb1a39fda2bb9ed4c283f6d180a7810c41b149e47d9b09d5316871d3d07f8")
MPROF = '{"schema":1,"device":"go7","revision":1,"layout":{},"classes":{},"avb_keys":{},"identities":[],"bound_unit":{"chip":"aa"}}'
MPROF_SIG = bytes.fromhex("304502206f4fdf08859ba7d9c17970a04309df8d3fe9ef23c9d9054c0d85db5c0b6c2a2d022100c56d5db2e2c52d6822f51eb364b1b1be9ef317efc35f2f2b2330d85b74eac048")


def env(text, sig, pub):
    return json.dumps({"profile": text, "key": D.key_id(pub), "signature": base64.b64encode(sig).decode()}).encode()


class Verify(unittest.TestCase):
    def test_openssl_vector(self):
        self.assertTrue(D.verify(DATA, SIG, PUB))
        self.assertFalse(D.verify(DATA + b" ", SIG, PUB))
        self.assertFalse(D.verify(DATA, SIG, MPUB))
        self.assertFalse(D.verify(DATA, SIG[:-1] + bytes([SIG[-1] ^ 1]), PUB))

    def test_load_public(self):
        p = D.load(env(PROF, PROF_SIG, PUB), {D.key_id(PUB): PUB})
        self.assertFalse(p["_maintainer"])
        self.assertEqual(D.find_identity(p, "abc")["label"], "t")

    def test_untrusted_and_tampered(self):
        with self.assertRaises(D.ProfileError):
            D.load(env(PROF, PROF_SIG, PUB), {})
        with self.assertRaises(D.ProfileError):
            D.load(env(PROF.replace("go7", "go8"), PROF_SIG, PUB), {D.key_id(PUB): PUB})

    def test_maintainer_only_in_maintainer_run_and_bound(self):
        e = env(MPROF, MPROF_SIG, MPUB)
        with self.assertRaises(D.ProfileError):
            D.load(e, {D.key_id(PUB): PUB})
        with self.assertRaises(D.ProfileError):
            D.load(e, {}, {D.key_id(MPUB): MPUB}, unit={"chip": "bb"})
        p = D.load(e, {}, {D.key_id(MPUB): MPUB}, unit={"chip": "aa"})
        self.assertTrue(p["_maintainer"])

    def test_unit_bound_profile_with_public_key_refuses(self):
        # the maintainer-shaped profile signed by the public key must not load as public
        with self.assertRaises(D.ProfileError):
            D.load(env(MPROF, MPROF_SIG, MPUB), {D.key_id(MPUB): MPUB})

    def test_identity_digest_is_canonical(self):
        a = D.identity_digest({"abl_b": "1", "boot_b": "2"}, "v", "o", ["k2", "k1"], "_b", "w", "p", "none")
        b = D.identity_digest({"boot_b": "2", "abl_b": "1"}, "v", "o", ["k1", "k2"], "_b", "w", "p", "none")
        self.assertEqual(a, b)
        self.assertNotEqual(a, D.identity_digest({"abl_b": "1", "boot_b": "2"}, "v", "o", ["k1"], "_a", "w", "p", "none"))


if __name__ == "__main__":
    unittest.main()
