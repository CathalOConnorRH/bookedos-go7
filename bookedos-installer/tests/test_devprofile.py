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
sys.path.insert(0, str(Path(__file__).resolve().parent))
import simdev  # noqa: E402

PIN = [4096, "ab" * 32]
REL = {"name": "Onyx test", "tag": "t-1", "suffixes": ["_a", "_b"], "images": {"boot": PIN, "dtbo": PIN},
       "logical": {"vendor": PIN, "odm": PIN}, "transform": "none"}
BASE = {"schema": D.PROFILE_SCHEMA, "device": "go7", "revision": 1, "layout": {}, "classes": {}, "avb_keys": {}, "payload": "p"}
PROF = json.dumps({**BASE, "releases": [REL]})
MPROF = json.dumps({**BASE, "releases": [], "bound_unit": {"chip": "aa"}})
MKEY = int("2233445566778899AABBCCDDEEFF0011" * 2, 16)      # a second test number for a signing key (the maintainer's)
PKEY, MAINT = simdev.profile_key()[1], simdev.profile_key(MKEY)[1]


def env(text, key=None):
    return simdev.sign_profile(text) if key is None else simdev.sign_profile(text, key)


class Verify(unittest.TestCase):
    def test_openssl_vector(self):
        self.assertTrue(D.verify(DATA, SIG, PUB))
        self.assertFalse(D.verify(DATA + b" ", SIG, PUB))
        self.assertFalse(D.verify(DATA, SIG, MPUB))
        self.assertFalse(D.verify(DATA, SIG[:-1] + bytes([SIG[-1] ^ 1]), PUB))

    def test_load_public(self):
        p = D.load(env(PROF), {D.key_id(PKEY): PKEY})
        self.assertFalse(p["_maintainer"])
        self.assertEqual(p["releases"][0]["tag"], "t-1")

    def test_untrusted_and_tampered(self):
        with self.assertRaises(D.ProfileError):
            D.load(env(PROF), {})
        e = json.loads(env(PROF))
        e["profile"] = e["profile"].replace("go7", "go8")
        with self.assertRaises(D.ProfileError):
            D.load(json.dumps(e).encode(), {D.key_id(PKEY): PKEY})

    def test_maintainer_only_in_maintainer_run_and_bound(self):
        e = env(MPROF, MKEY)
        with self.assertRaises(D.ProfileError):
            D.load(e, {D.key_id(PKEY): PKEY})
        with self.assertRaises(D.ProfileError):
            D.load(e, {}, {D.key_id(MAINT): MAINT}, unit={"chip": "bb"})
        p = D.load(e, {}, {D.key_id(MAINT): MAINT}, unit={"chip": "aa"})
        self.assertTrue(p["_maintainer"])

    def test_unit_bound_profile_with_public_key_refuses(self):
        # the maintainer-shaped profile signed by the public key must not load as public
        with self.assertRaises(D.ProfileError):
            D.load(env(MPROF, MKEY), {D.key_id(MAINT): MAINT})

    def test_the_old_profile_format_is_not_loaded(self):
        """Schema 1 listed whole-partition hashes of one unit; an installer must never fall back to it."""
        old = json.dumps({**BASE, "schema": 1, "identities": []})
        with self.assertRaises(D.ProfileError):
            D.load(env(old), {D.key_id(PKEY): PKEY})

    def test_a_release_must_pin_what_it_names(self):
        for bad in ({"images": {"boot": PIN}},                                   # no device tree
                    {"images": {"boot": PIN, "dtbo": [0, "ab" * 32]}},           # an empty image
                    {"images": {"boot": PIN, "dtbo": PIN, "vbmeta": PIN}},       # an image BookedOS replaces
                    {"logical": {"vendor": PIN}},                                # odm not pinned
                    {"suffixes": ["_c"]}, {"suffixes": []}, {"tag": ""},
                    {"images": {"boot": PIN, "dtbo": [4096, "AB" * 32]}},        # not a lower-case SHA-256
                    {"transform": "something"}):
            with self.subTest(bad=bad), self.assertRaises(D.ProfileError):
                D.load(env(json.dumps({**BASE, "releases": [{**REL, **bad}]})), {D.key_id(PKEY): PKEY})

    def test_the_release_digest_is_canonical(self):
        a = D.release_digest(REL, "_b", "p")
        b = D.release_digest(json.loads(json.dumps(REL, sort_keys=True)), "_b", "p")
        self.assertEqual(a, b)
        self.assertNotEqual(a, D.release_digest(REL, "_a", "p"))
        self.assertNotEqual(a, D.release_digest({**REL, "images": {**REL["images"], "boot": [4096, "cd" * 32]}}, "_b", "p"))


if __name__ == "__main__":
    unittest.main()
