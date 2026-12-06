#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Tests for the release tool. Run: python3 -m unittest discover -s tools/release/tests"""
import base64, copy, datetime, hashlib, io, json, os, shutil, subprocess, sys, tempfile, threading, unittest, urllib.error, urllib.request, zipfile
from unittest import mock

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import bookedos_release as br

IDENTITY = {"schema": 2, "name": "1.0.1", "build": 2026111901, "base": "lineage-1.0.1", "device": "Go7",
            "device_id": "go7", "variant": "lineage", "channel_family": "go7-lineage"}
BASE = IDENTITY["base"]
STABLE, BETA = "go7-lineage-stable", "go7-lineage-beta"
T0 = datetime.datetime(2026, 11, 20, 12, 0, 0, tzinfo=datetime.timezone.utc)


def envelope_doc(data):
    return json.loads(base64.b64decode(json.loads(data)["signed"]))


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = self.tmp.name
        self.saved_ledger = br.LEDGER
        br.LEDGER = os.path.join(self.dir, "ledger.json")            # never the real one
        self.chan = os.path.join(self.dir, "channel")
        self.tree = os.path.join(self.dir, "tree")
        self.put("system/bin/epdbridge", "daemon v2")
        self.put("system/priv-app/EpdSettings/EpdSettings.apk", "settings v2")
        self.put("system/etc/bookedos/version.json", json.dumps(IDENTITY))
        self.spec = os.path.join(self.dir, "spec.json")
        self.write_spec({"files": {"/system/bin/epdbridge": {"mode": "0755", "gid": 2000}}, "delete": ["/system/app/Old/Old.apk"],
                         "compile": ["com.bookedos.reader"]})
        keys = os.path.join(self.dir, "keys")
        # production-named keys (made as test keys, then renamed: this tool never makes a real key)
        self.root, self.rel1, self.rel2 = (self.key(keys, n) for n in ("root", "release-1", "release-2"))
        self.test_key = br.keygen_test(keys, "test-release")

    def tearDown(self):
        br.LEDGER = self.saved_ledger
        self.tmp.cleanup()

    @staticmethod
    def key(folder, name):
        k = br.keygen_test(folder, "test-tmp")
        os.rename(k, os.path.join(folder, f"{name}.key.pem"))
        os.rename(os.path.join(folder, "test-tmp.pub.pem"), os.path.join(folder, f"{name}.pub.pem"))
        return os.path.join(folder, f"{name}.key.pem")

    @staticmethod
    def pub(key):
        return key.replace(".key.pem", ".pub.pem")

    def put(self, rel, text):
        p = os.path.join(self.tree, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, "w") as f:
            f.write(text)

    def write_spec(self, spec):
        with open(self.spec, "w") as f:
            json.dump(spec, f)

    def notes(self, build, text="Brightness is now kept for each app.\n"):
        with open(os.path.join(br.release_dir(self.chan, build), "notes.md"), "w", encoding="utf-8") as f:
            f.write(text)

    def build(self, build=2026112001, name="1.0.2"):
        return br.build_patch(self.chan, build, name, self.tree, self.spec)

    def ready(self, build=2026112001, name="1.0.2", notes=None):
        """Built, notes written and approved, device test passed."""
        self.build(build, name)
        self.notes(build, *(notes,) if notes else ())
        br.approve(self.chan, build, "yes, ship it", by="owner")
        br.record_test(self.chan, build, "dev-unit", "pass", "installed, restarted, version shows")

    def bundle(self, build=2026112001):
        return os.path.join(br.release_dir(self.chan, build), br.payload_name(br.load_record(self.chan, build)))

    def site(self, feeds=(STABLE,)):
        br.keys_init(self.chan, self.root, self.pub(self.rel1), now_t=T0)
        for f in feeds:
            br.init_feed(self.chan, f, self.rel1, now_t=T0)

    def feed(self, name=STABLE, chan=None):
        return envelope_doc(br.read_obj(chan or self.chan, br.feed_obj("go7", "lineage", name)))


# ---------------------------------------------------------------- building

class BuildTest(Base):
    def test_bundle_holds_the_list_and_the_files_and_carries_the_identity(self):
        rec = self.build()
        with zipfile.ZipFile(self.bundle()) as z:
            listing = json.loads(z.read("bundle.json"))
            self.assertEqual((br.BUNDLE_SCHEMA, "patch", 2026112001, BASE), (listing["schema"], listing["kind"], listing["build"], listing["base"]))
            self.assertEqual(["com.bookedos.reader"], listing["compile"])
            by_path = {f["path"]: (n, f) for n, f in enumerate(listing["files"])}
            self.assertEqual(["/system/app/Old/Old.apk", "/system/bin/epdbridge", "/system/etc/bookedos/version.json",
                              "/system/priv-app/EpdSettings/EpdSettings.apk"], [f["path"] for f in listing["files"]])
            n, d = by_path["/system/bin/epdbridge"]
            self.assertEqual(("replace", "0755", 0, 2000, "u:object_r:system_file:s0", 9), (d["op"], d["mode"], d["uid"], d["gid"], d["label"], d["size"]))
            self.assertEqual(b"daemon v2", z.read(f"files/{n}"))
            n, _ = by_path["/system/etc/bookedos/version.json"]
            # the installed identity carried forward: only name and build change, base stays the image's
            self.assertEqual({**IDENTITY, "name": "1.0.2", "build": 2026112001}, json.loads(z.read(f"files/{n}")))
        self.assertEqual(br.sha256_file(self.bundle()), rec["bundle"]["sha256"])
        self.assertEqual({"device_id": "go7", "variant": "lineage", "channel_family": "go7-lineage"}, rec["identity"])

    def test_two_patches_keep_the_base_and_take_the_identity_from_a_file(self):
        p1 = self.build(2026112001, "1.0.2")
        os.remove(os.path.join(self.tree, "system/etc/bookedos/version.json"))      # the tree has none: --identity
        ident = os.path.join(self.dir, "base-version.json")
        with open(ident, "w") as f:
            json.dump(IDENTITY, f)
        self.put("system/bin/epdbridge", "daemon v3")
        p2 = br.build_patch(self.chan, 2026112101, "1.0.3", self.tree, self.spec, identity=ident)
        self.assertEqual((BASE, BASE), (p1["base"], p2["base"]))
        with zipfile.ZipFile(self.bundle(2026112101)) as z:
            listing = json.loads(z.read("bundle.json"))
            n = [f["path"] for f in listing["files"]].index("/system/etc/bookedos/version.json")
            self.assertEqual({**IDENTITY, "name": "1.0.3", "build": 2026112101}, json.loads(z.read(f"files/{n}")))
        with self.assertRaises(br.Refused):
            br.build_patch(self.chan, 2026112102, "1.0.4", self.tree, self.spec)                  # no identity at all

    def test_refuses_a_tree_without_the_v2_identity(self):
        for bad in ({k: v for k, v in IDENTITY.items() if k != "variant"}, {**IDENTITY, "schema": 1},
                    {"name": "1.0.0", "build": 2026111802, "base": "x", "device": "Go7"}, {**IDENTITY, "device_id": "Go 7"}):
            self.put("system/etc/bookedos/version.json", json.dumps(bad))
            with self.assertRaises(br.Refused, msg=str(bad)) as e:
                self.build()
        self.put("system/etc/bookedos/version.json", json.dumps(IDENTITY))
        with self.assertRaises(br.Refused):
            br.build_patch(self.chan, 2026112001, "1.0.2", self.tree, self.spec, base="another-base")
        with self.assertRaises(br.Refused):
            br.build_patch(self.chan, 2026111900, "1.0.0", self.tree, self.spec)                  # not above the base build

    def test_same_input_gives_the_same_bytes(self):
        a = self.build()["bundle"]["sha256"]
        os.utime(os.path.join(self.tree, "system/bin/epdbridge"), (1, 1))
        self.assertEqual(a, self.build()["bundle"]["sha256"])
        self.put("system/bin/epdbridge", "daemon v3")
        self.assertNotEqual(a, self.build()["bundle"]["sha256"])

    def test_refuses_what_the_device_would_refuse(self):
        for bad in ("system/bin/has space", "system/.bookedos/x", "system/bin/x.bookedos-new"):
            self.put(bad, "x")
            with self.assertRaises(br.Refused, msg=bad):
                self.build()
            os.remove(os.path.join(self.tree, bad))
        os.symlink("epdbridge", os.path.join(self.tree, "system/bin/link"))
        with self.assertRaises(br.Refused):
            self.build()
        os.remove(os.path.join(self.tree, "system/bin/link"))
        for spec in ({"files": {"/system/bin/epdbridge": {"mode": "4755"}}}, {"files": {"/system/bin/missing": {"mode": "0755"}}},
                     {"files": {"/system/bin/epdbridge": {"label": "bad label"}}}, {"files": {"/system/bin/epdbridge": {"owner": "root"}}},
                     {"delete": ["/system/bin/epdbridge"]}, {"delete": ["/data/x"]}, {"compile": ["not a package"]}, {"surprise": 1}):
            self.write_spec(spec)
            with self.assertRaises(br.Refused, msg=str(spec)):
                self.build()
        with self.assertRaises(br.Refused):
            br.build_patch(self.chan, 2026112001, "1.0.2", self.dir, None)                        # no system/ in the tree

    @staticmethod
    def fake_apex(name, key, compressed=False):
        mf = b"\x0a" + bytes([len(name)]) + name.encode() + b"\x10\x01"
        inner = io.BytesIO()
        with zipfile.ZipFile(inner, "w") as z:
            z.writestr("apex_manifest.pb", mf); z.writestr("apex_pubkey", key); z.writestr("apex_payload.img", b"\0" * 64)
        if not compressed:
            return inner.getvalue()
        outer = io.BytesIO()
        with zipfile.ZipFile(outer, "w") as z:
            z.writestr("original_apex", inner.getvalue())
        return outer.getvalue()

    def put_bytes(self, rel, data):
        p = os.path.join(self.tree, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, "wb") as f:
            f.write(data)

    def test_a_foreign_tethering_module_is_refused_by_identity(self):
        ours = b"project key bytes"
        old = br.PROJECT_TETHER_KEY_SHA1
        br.PROJECT_TETHER_KEY_SHA1 = hashlib.sha1(ours).hexdigest()
        try:
            for fn in ("com.google.android.tethering.apex", "innocent-name.capex"):
                self.put_bytes(f"system/apex/{fn}", self.fake_apex("com.android.tethering", b"google key", compressed=fn.endswith("capex")))
                with self.assertRaises(br.Refused):
                    self.build()
                os.remove(os.path.join(self.tree, "system/apex", fn))
            self.put_bytes("system/apex/com.google.android.tethering.capex", self.fake_apex("com.android.tethering", ours, compressed=True))
            self.put_bytes("system/apex/com.google.android.tzdata6.apex", self.fake_apex("com.android.tzdata", b"google key"))
            self.build()
            self.put_bytes("system/apex/broken.apex", b"not a zip")
            with self.assertRaises(br.Refused):
                self.build()
        finally:
            br.PROJECT_TETHER_KEY_SHA1 = old

    def test_a_system_image_is_compressed_with_a_small_window_and_unpacks_to_the_same_bytes(self):
        img = os.path.join(self.dir, "system.img")
        with open(img, "wb") as f:
            for i in range(3000):
                f.write((b"block %d " % (i % 37)) * 50)
            f.write(b"\0" * (512 - f.tell() % 512))
        zsize, zsha, usize, usha = br.compress_system(img, os.path.join(self.dir, "system.img.zst"))
        self.assertEqual((usize, usha), (os.path.getsize(img), br.sha256_file(img)))
        self.assertLess(zsize, usize)
        with open(os.path.join(self.dir, "system.img.zst"), "rb") as f:
            head = f.read(32)
        self.assertLessEqual(br.zstd_window(head), br.ZSTD_WINDOW_MAX)
        self.assertIsNone(br.zstd_window(b"not zstd"))
        # a frame asking for 32 MiB is what the device refuses: the parser sees it
        self.assertEqual(32 << 20, br.zstd_window(b"\x28\xb5\x2f\xfd\x04" + bytes([(25 - 10) << 3])))

    def test_the_field_decoder_reads_every_payload_before_it_is_recorded(self):
        # 2026-12-05: the decoder devices carry cannot read a frame whose block header falls on the last three bytes
        # of its full input buffer. Raw blocks of 29 bytes put one there; 30 does not.
        def frame(k, blocks=400):
            out = bytearray(b"\x28\xb5\x2f\xfd\x00\x50")
            for i in range(blocks):
                h = (k << 3) | (1 if i == blocks - 1 else 0)
                out += h.to_bytes(3, "little") + bytes((i * 31 + j) & 0xff for j in range(k))
            return bytes(out)
        bad, good = os.path.join(self.dir, "bad.zst"), os.path.join(self.dir, "good.zst")
        open(bad, "wb").write(frame(29)); open(good, "wb").write(frame(30))
        with self.assertRaises(br.Refused) as e:
            br.field_unpack(bad)
        self.assertIn("cannot unpack", str(e.exception))
        self.assertEqual(30 * 400, br.field_unpack(good)[0])
        # compress_system moves to the next level when the field decoder refuses one
        img = os.path.join(self.dir, "s.img")
        open(img, "wb").write(os.urandom(4096) * 64)
        real, seen = br.field_unpack, []
        def picky(z):
            seen.append(z)
            if len(seen) == 1:
                raise br.Refused("the decoder in the field cannot unpack this payload: test")
            return real(z)
        br.field_unpack = picky
        try:
            got = br.compress_system(img, os.path.join(self.dir, "s.img.zst"))
        finally:
            br.field_unpack = real
        self.assertEqual(2, len(seen))
        self.assertEqual((got[2], got[3]), real(os.path.join(self.dir, "s.img.zst")))

    def test_check_identity(self):
        self.assertEqual(IDENTITY, br.check_identity(dict(IDENTITY)))
        for k in ("device_id", "variant", "channel_family", "build", "base"):
            with self.assertRaises(br.Refused, msg=k):
                br.check_identity({x: v for x, v in IDENTITY.items() if x != k})


# ---------------------------------------------------------------- the gates

class GateTest(Base):
    def test_finalize_needs_approval_and_a_passing_test(self):
        self.site()
        self.build()
        with self.assertRaises(br.Refused) as e:
            br.finalize(self.chan, 2026112001, self.rel1, STABLE)
        self.assertIn("no notes", str(e.exception))
        self.notes(2026112001)
        with self.assertRaises(br.Refused) as e:
            br.finalize(self.chan, 2026112001, self.rel1, STABLE)
        self.assertIn("not approved", str(e.exception))
        br.approve(self.chan, 2026112001, "approved")
        with self.assertRaises(br.Refused) as e:
            br.finalize(self.chan, 2026112001, self.rel1, STABLE)
        self.assertIn("no device test", str(e.exception))
        br.record_test(self.chan, 2026112001, "dev-unit", "fail", "did not restart")
        with self.assertRaises(br.Refused) as e:
            br.finalize(self.chan, 2026112001, self.rel1, STABLE)
        self.assertIn("did not pass", str(e.exception))
        self.assertEqual([], self.feed()["releases"])
        br.record_test(self.chan, 2026112001, "dev-unit", "pass")
        f = br.finalize(self.chan, 2026112001, self.rel1, STABLE, date="2026-11-20", now_t=T0)
        self.assertEqual(2, f["serial"])
        r = f["releases"][0]
        self.assertEqual(("patch", "1.0.2", 2026112001, BASE, "releases/2026112001/go7-bookedos-1.0.2-patch.zip", "releases/2026112001/notes.md", "2026-11-20"),
                         (r["kind"], r["name"], r["build"], r["base"], r["payload"], r["notes_path"], r["date"]))
        self.assertEqual((os.path.getsize(self.bundle()), br.sha256_file(self.bundle())), (r["size"], r["sha256"]))
        self.assertEqual(("2026-11-20T12:00:00Z", "2027-01-04T12:00:00Z"), (f["issued"], f["expires"]))          # 45 days
        self.assertEqual(f, self.feed())
        site_payload = br.site_path(self.chan, "v2/go7/lineage/releases/2026112001/go7-bookedos-1.0.2-patch.zip")
        self.assertEqual(br.sha256_file(site_payload), r["sha256"])
        self.assertEqual("Brightness is now kept for each app.\n", open(br.site_path(self.chan, "v2/go7/lineage/releases/2026112001/notes.md")).read())

    def test_notes_and_bundle_changes_after_approval_or_test(self):
        self.site()
        self.ready()
        self.notes(2026112001, "Brightness is now kept for each app. Also something nobody approved.\n")
        with self.assertRaises(br.Refused) as e:
            br.finalize(self.chan, 2026112001, self.rel1, STABLE)
        self.assertIn("changed after they were approved", str(e.exception))
        self.ready()
        self.put("system/bin/epdbridge", "daemon v3, untested")
        self.build()
        with self.assertRaises(br.Refused) as e:
            br.finalize(self.chan, 2026112001, self.rel1, STABLE)
        self.assertIn("changed after the device test", str(e.exception))

    def test_approval_rules(self):
        self.build()
        with self.assertRaises(br.Refused):
            br.approve(self.chan, 2026112001, "ok")
        self.notes(2026112001, "Faster sliders \u2014 much faster.\n")
        with self.assertRaises(br.Refused) as e:
            br.approve(self.chan, 2026112001, "ok")
        self.assertIn("em dash", str(e.exception))
        self.notes(2026112001)
        with self.assertRaises(br.Refused):
            br.approve(self.chan, 2026112001, "   ")

    def test_a_test_key_never_signs_in_a_real_site(self):
        self.site()
        self.ready()
        with self.assertRaises(br.Refused) as e:
            br.finalize(self.chan, 2026112001, self.test_key, STABLE)
        self.assertIn("test key", str(e.exception))

    def test_a_release_for_another_variant_is_refused(self):
        br.keys_init(self.chan, self.root, self.pub(self.rel1), now_t=T0)
        br.init_feed(self.chan, "go7-google-stable", self.rel1, variant="google", now_t=T0)
        self.ready()
        with self.assertRaises(br.Refused) as e:
            br.finalize(self.chan, 2026112001, self.rel1, "go7-google-stable")
        self.assertIn("not this feed's", str(e.exception))
        with self.assertRaises(br.Refused):
            br.init_feed(self.chan, "stable", self.rel1)                                           # not of the family

    def test_stage_test_is_a_test_site_and_never_a_release(self):
        self.build()
        with self.assertRaises(br.Refused):
            br.stage_test(self.chan, 2026112001, self.test_key)                                   # no notes yet
        self.notes(2026112001)
        with self.assertRaises(br.Refused):
            br.stage_test(self.chan, 2026112001, self.rel1)                                       # only a test key
        f = br.stage_test(self.chan, 2026112001, self.test_key, date="2026-11-20")
        self.assertEqual(("go7-lineage-test", 2, [2026112001]), (f["feed"], f["serial"], [r["build"] for r in f["releases"]]))
        test = os.path.join(self.chan, "test-site")
        d, feeds, checked = br.verify(test, require_payloads=True)
        self.assertEqual((1, 1), (d["serial"], checked))
        self.assertTrue(br.site_info(test)["test"])
        self.assertNotIn("finalized", br.load_record(self.chan, 2026112001))
        self.assertFalse(os.path.exists(os.path.join(self.chan, "site")))
        self.put("system/bin/epdbridge", "daemon v3")
        br.build_patch(self.chan, 2026112002, "1.0.3", self.tree, self.spec)
        self.notes(2026112002, "A second fix.\n")
        f2 = br.stage_test(self.chan, 2026112002, self.test_key)
        self.assertEqual((3, [2026112002]), (f2["serial"], [r["build"] for r in f2["releases"]]))
        # a test site is never published to the production store
        prod = br.LocalStore(os.path.join(self.dir, "bucket")); prod.production = True
        with self.assertRaises(br.Refused) as e:
            br.publish(test, prod, os.path.join(self.dir, "none.json"))
        self.assertIn("test site", str(e.exception))

    def test_keygen_test_stays_out_of_real_places(self):
        with self.assertRaises(br.Refused):
            br.keygen_test(os.path.join(os.path.expanduser("~"), ".bookedos-release-key-should-not-exist"))
        self.assertFalse(os.path.exists(os.path.join(os.path.expanduser("~"), ".bookedos-release-key-should-not-exist")))


# ---------------------------------------------------------------- feeds, ledger

class FeedTest(Base):
    def test_promotion_withdrawal_ledger_and_prune(self):
        self.site((STABLE, BETA))
        self.ready()
        br.finalize(self.chan, 2026112001, self.rel1, BETA, now_t=T0)
        br.finalize(self.chan, 2026112001, self.rel1, STABLE, now_t=T0)                           # same bytes, promoted
        with self.assertRaises(br.Refused):
            br.finalize(self.chan, 2026112001, self.rel1, STABLE)                                 # already there
        with self.assertRaises(br.Refused):
            self.build()                                                                           # released: no rebuild
        # a bad build withdrawn: the offer goes, serial + 1, the payload stays while referenced
        self.put("system/bin/epdbridge", "daemon v3, bad")
        self.ready(2026112101, "1.0.3")
        br.finalize(self.chan, 2026112101, self.rel1, STABLE, now_t=T0)
        before = self.feed()["serial"]
        f = br.withdraw(self.chan, STABLE, 2026112101, self.rel1, now_t=T0)
        self.assertEqual((before + 1, [2026112001]), (f["serial"], [r["build"] for r in f["releases"]]))
        led = br.load_ledger()
        self.assertIn(STABLE, led["builds"]["2026112101"]["withdrawn"])
        # the number is never used again, also after prune, and other bytes never go out under it
        self.assertEqual(["v2/go7/lineage/releases/2026112101/"], br.prune(self.chan))
        self.assertFalse(os.path.exists(br.site_path(self.chan, "v2/go7/lineage/releases/2026112101")))
        self.assertTrue(os.path.exists(br.site_path(self.chan, "v2/go7/lineage/releases/2026112001/go7-bookedos-1.0.2-patch.zip")))
        self.assertEqual([], br.prune(self.chan))
        with self.assertRaises(br.Refused):
            br.build_patch(self.chan, 2026112101, "1.0.3", self.tree, self.spec, ledger=br.LEDGER)
        rec = br.load_record(self.chan, 2026112101)
        rec.pop("finalized")
        br.save_record(self.chan, 2026112101, rec)
        self.put("system/bin/epdbridge", "daemon v3, other bytes")
        self.ready(2026112101, "1.0.3")
        with self.assertRaises(br.Refused) as e:
            br.finalize(self.chan, 2026112101, self.rel1, STABLE)
        self.assertIn("never used again", str(e.exception))
        # the fix gets a higher build
        self.ready(2026112102, "1.0.4")
        self.assertEqual([2026112001, 2026112102], [r["build"] for r in br.finalize(self.chan, 2026112102, self.rel1, STABLE, now_t=T0)["releases"]])
        # and a build below the newest ever in the feed is refused
        self.put("system/bin/epdbridge", "daemon v4")
        self.ready(2026112099, "1.0.9")
        with self.assertRaises(br.Refused) as e:
            br.finalize(self.chan, 2026112099, self.rel1, STABLE)
        self.assertIn("not above", str(e.exception))

    def test_renewal_with_no_new_build(self):
        self.site()
        self.ready()
        f1 = br.finalize(self.chan, 2026112001, self.rel1, STABLE, now_t=T0)
        later = T0 + datetime.timedelta(days=30)
        f2 = br.renew(self.chan, STABLE, self.rel1, now_t=later)
        self.assertEqual(f1["releases"], f2["releases"])
        self.assertEqual(f1["serial"] + 1, f2["serial"])
        self.assertEqual((br.stamp(later), br.stamp(later + datetime.timedelta(days=45))), (f2["issued"], f2["expires"]))
        # every serial is kept by name, and never rewritten
        self.assertIsNotNone(br.read_obj(self.chan, br.feed_serial_obj("go7", "lineage", STABLE, f1["serial"])))
        with self.assertRaises(br.Refused):
            br.write_immutable(self.chan, br.feed_serial_obj("go7", "lineage", STABLE, f1["serial"]), b"other")

    def test_feed_size_warns_and_refuses(self):
        self.site()
        err = io.StringIO()
        doc = self.feed()
        big = {**doc, "serial": 2, "releases": [{"kind": "patch", "name": "x", "build": 2, "base": "b", "payload": "p", "size": 1,
                                                  "sha256": "0" * 64, "date": "2026-11-20", "notes": "n" * (440 << 10)}]}
        br.write_feed(self.chan, big, self.rel1, T0, out=err)
        self.assertIn("warning", err.getvalue())
        size = len(br.read_obj(self.chan, br.feed_obj("go7", "lineage", STABLE)))
        self.assertTrue(br.FEED_WARN < size <= br.FEED_MAX, size)
        bigger = {**big, "serial": 3}
        bigger["releases"][0]["notes"] = "n" * (700 << 10)
        with self.assertRaises(br.Refused):
            br.write_feed(self.chan, bigger, self.rel1, T0)
        self.assertEqual(2, self.feed()["serial"])                                                 # nothing written


# ---------------------------------------------------------------- keys and rotation

class Client:
    """What a device does with a site (Trust on the device): newest valid key list, active signer, serial floors."""

    def __init__(self, root_pem, baked):
        self.roots = {br.fingerprint(root_pem): root_pem}
        self.baked = baked
        self.keys_floor, self.floors = 0, {}

    def check(self, keys_bytes, feed_bytes):
        docs = []
        for b in (keys_bytes, self.baked):
            try:
                _, _, d = br.open_envelope(b, self.roots)
                if d["serial"] >= self.keys_floor:
                    docs.append(d)
            except br.Refused:
                pass
        if not docs:
            raise br.Refused("no key list")
        doc = max(docs, key=lambda d: d["serial"])
        active = br.check_keys_doc(doc)
        _, _, f = br.open_envelope(feed_bytes, active)
        if f["serial"] < self.floors.get(f["feed"], 0):
            raise br.Refused("older")
        self.keys_floor, self.floors[f["feed"]] = max(self.keys_floor, doc["serial"]), max(self.floors.get(f["feed"], 0), f["serial"])
        return f


class KeysTest(Base):
    def test_lost_release_key_rotation_in_three_steps(self):
        self.site((STABLE, BETA))
        self.ready()
        br.finalize(self.chan, 2026112001, self.rel1, STABLE, now_t=T0)
        root_pem = open(self.pub(self.root), "rb").read()
        baked = br.read_obj(self.chan, br.KEYS_OBJ)                         # the image's own first key list
        offline = Client(root_pem, baked)
        for f in (STABLE, BETA):
            offline.check(br.read_obj(self.chan, br.KEYS_OBJ), br.read_obj(self.chan, br.feed_obj("go7", "lineage", f)))
        old_stable = br.read_obj(self.chan, br.feed_obj("go7", "lineage", STABLE))
        os.remove(self.rel1)                                                   # the private key is lost

        def readable():
            """After any step: an offline tablet and a reset tablet read every feed."""
            keys = br.read_obj(self.chan, br.KEYS_OBJ)
            for client in (offline, Client(root_pem, baked)):
                for f in (STABLE, BETA):
                    client.check(keys, br.read_obj(self.chan, br.feed_obj("go7", "lineage", f)))

        with self.assertRaises(br.Refused):
            br.keys_retire(self.chan, self.root, "release-1")                   # never before a successor
        with self.assertRaises(br.Refused):
            br.keys_add(self.chan, self.rel2, self.pub(self.rel2), "release-2")  # only the root signs a key list
        br.keys_add(self.chan, self.root, self.pub(self.rel2), "release-2", now_t=T0)      # step 1
        readable()
        with self.assertRaises(br.Refused) as e:
            br.keys_retire(self.chan, self.root, "release-1")                   # the feeds still need it
        self.assertIn("still signed", str(e.exception))
        br.resign(self.chan, self.rel2, now_t=T0)                               # step 2
        readable()
        br.keys_retire(self.chan, self.root, "release-1", now_t=T0)             # step 3
        readable()
        doc, active, _ = br.current_keys(self.chan)
        self.assertEqual((3, ["release-2"]), (doc["serial"], [k["id"] for k in doc["release_keys"]]))
        # a feed signed by the retired key is refused now, by a reset tablet too
        for client in (offline, Client(root_pem, baked)):
            with self.assertRaises(br.Refused):
                client.check(br.read_obj(self.chan, br.KEYS_OBJ), old_stable)
        self.assertEqual(self.feed(STABLE)["releases"][0]["build"], 2026112001)

    def test_keys_init_once(self):
        self.site()
        with self.assertRaises(br.Refused):
            br.keys_init(self.chan, self.root, self.pub(self.rel1))
        with self.assertRaises(br.Refused):
            br.init_feed(self.chan, BETA, self.rel2)                             # not an active key


# ---------------------------------------------------------------- publish, serve, verify --remote

class StopAfterGet(br.LocalStore):
    """A second publisher that slips in between this one's read and its write of a fixed name."""

    def __init__(self, root, obj):
        super().__init__(root)
        self.obj, self.done = obj, False

    def get(self, key):
        got = super().get(key)
        if key == self.obj and got is not None and not self.done and sys._getframe(1).f_code.co_name == "fixed":
            self.done = True
            with open(self._p(key), "ab") as f:
                f.write(b" ")
        return got


class PublishTest(Base):
    def setUp(self):
        super().setUp()
        self.comp = os.path.join(self.dir, "components.json")
        self.bucket = os.path.join(self.dir, "bucket")

    def classify(self, build=2026112001, ok=True):
        with zipfile.ZipFile(self.bundle(build)) as z:
            files = [f for f in json.loads(z.read("bundle.json"))["files"] if f["op"] != "delete"]
        comp = {"schema": 1, "files": [{"path": f["path"], "sha256": f["sha256"], "licence": "AGPL-3.0-only", "notices": "", "privacy_clean": True}
                                       for f in files], "artifacts": {}}
        if not ok:
            comp["files"].pop()
        with open(self.comp, "w") as f:
            json.dump(comp, f)

    def domain(self, root_pem):
        """The public side as a client sees it: the key list and every feed must read (old or new, never broken)."""
        store = br.LocalStore(self.bucket)
        keys = store.get(br.KEYS_OBJ)
        if keys is None:
            return None
        _, _, doc = br.open_envelope(keys[0], {br.fingerprint(root_pem): root_pem})
        active = br.check_keys_doc(doc)
        seen = {}
        for f in (STABLE, BETA):
            got = store.get(br.feed_obj("go7", "lineage", f))
            if got is not None:
                _, _, d = br.open_envelope(got[0], active)
                for r in d["releases"]:                               # every offer's payload is there, whole
                    self.assertEqual(r["sha256"], store.digest(f"v2/go7/lineage/{r['payload']}"))
                seen[f] = d["serial"]
        return doc["serial"], seen

    def test_the_example_component_ledger_blocks_everything(self):
        self.site()
        self.ready()
        br.finalize(self.chan, 2026112001, self.rel1, STABLE, now_t=T0)
        example = os.path.join(os.path.dirname(os.path.abspath(br.__file__)), "component-ledger.example.json")
        with self.assertRaises(br.Refused) as e:
            br.publish(self.chan, br.LocalStore(self.bucket), example)
        self.assertIn("not classified", str(e.exception))
        self.classify(ok=False)
        with self.assertRaises(br.Refused):
            br.publish(self.chan, br.LocalStore(self.bucket), self.comp)
        self.assertFalse(os.path.exists(self.bucket))                                # nothing went out
        self.classify()
        self.assertEqual([], br.promotion_gate(self.bundle(), br.sha256_file(self.bundle()), "patch", self.comp)[:0])
        with self.assertRaises(br.Refused):
            br.promotion_gate(self.bundle(), "0" * 64, "patch", self.comp)              # not the promoted bytes
        with self.assertRaises(br.Refused):
            br.promotion_gate(self.bundle(), br.sha256_file(self.bundle()), "system", self.comp)   # an image needs its audit

    def test_publish_order_and_a_stop_after_every_write(self):
        root_pem = open(self.pub(self.root), "rb").read()
        self.site((STABLE, BETA))
        self.ready()
        br.finalize(self.chan, 2026112001, self.rel1, STABLE, now_t=T0)
        self.classify()

        def stepwise(step):
            """Publish with a stop after 0, 1, 2 ... writes; after each stop the domain reads; then it completes."""
            n = 0
            while True:
                before = copy.deepcopy(self.domain(root_pem))
                store = br.LocalStore(self.bucket, fail_after=n)
                try:
                    br.publish(self.chan, store, self.comp)
                    return n
                except InterruptedError:
                    pass
                after = self.domain(root_pem)
                if before is not None:
                    self.assertIsNotNone(after, f"{step}: stop after {n} writes broke the domain")
                n += 1
                self.assertLess(n, 60)

        stepwise("first")
        self.assertEqual((1, {STABLE: 2, BETA: 1}), self.domain(root_pem))
        # a payload already there is never overwritten, and other bytes there are refused
        self.assertEqual(0, len([w for w in br.publish(self.chan, br.LocalStore(self.bucket), self.comp)]) - 3)
        # the rotation, published after each step, with a stop after every write
        os.remove(self.rel1)
        br.keys_add(self.chan, self.root, self.pub(self.rel2), "release-2", now_t=T0)
        stepwise("keys-add")
        br.resign(self.chan, self.rel2, now_t=T0)
        stepwise("resign")
        br.keys_retire(self.chan, self.root, "release-1", now_t=T0)
        order = br.publish(self.chan, br.LocalStore(self.bucket), self.comp)
        self.assertEqual(br.KEYS_OBJ, order[0])
        self.assertEqual((3, {STABLE: 3, BETA: 2}), self.domain(root_pem))

    def test_retire_before_the_feeds_are_public_goes_feeds_first_and_both_at_once_is_refused(self):
        root_pem = open(self.pub(self.root), "rb").read()
        self.site((STABLE,))
        self.ready()
        br.finalize(self.chan, 2026112001, self.rel1, STABLE, now_t=T0)
        self.classify()
        br.publish(self.chan, br.LocalStore(self.bucket), self.comp)
        br.keys_add(self.chan, self.root, self.pub(self.rel2), "release-2", now_t=T0)
        br.publish(self.chan, br.LocalStore(self.bucket), self.comp)
        br.resign(self.chan, self.rel2, now_t=T0)
        br.keys_retire(self.chan, self.root, "release-1", now_t=T0)
        order = br.publish(self.chan, br.LocalStore(self.bucket), self.comp)     # resign and retire unpublished: feeds first
        self.assertEqual(br.KEYS_OBJ, order[-1])
        self.assertEqual((3, {STABLE: 3}), self.domain(root_pem))
        # from the very first key list straight to a retired release-1: no order is safe
        other = os.path.join(self.dir, "other-bucket")
        shutil.copytree(self.bucket, other)
        with open(os.path.join(other, "v2", "keys.json"), "wb") as f:
            f.write(br.read_obj(self.chan, br.keys_serial_obj(1)))
        with open(os.path.join(other, *br.feed_obj("go7", "lineage", STABLE).split("/")), "wb") as f:
            f.write(br.read_obj(self.chan, br.feed_serial_obj("go7", "lineage", STABLE, 2)))
        with self.assertRaises(br.Refused) as e:
            br.publish(self.chan, br.LocalStore(other), self.comp)
        self.assertIn("rotation step", str(e.exception))

    def test_a_second_publisher_fails_cleanly(self):
        self.site()
        self.ready()
        br.finalize(self.chan, 2026112001, self.rel1, STABLE, now_t=T0)
        self.classify()
        # B: a copy of the site made before A's next change
        b_chan = os.path.join(self.dir, "channel-b")
        shutil.copytree(self.chan, b_chan)
        br.publish(self.chan, br.LocalStore(self.bucket), self.comp)
        br.renew(self.chan, STABLE, self.rel1, now_t=T0 + datetime.timedelta(days=1))
        br.publish(self.chan, br.LocalStore(self.bucket), self.comp)
        with self.assertRaises(br.Refused) as e:
            br.publish(b_chan, br.LocalStore(self.bucket), self.comp)                # B is behind: refused, nothing written
        self.assertIn("someone published after", str(e.exception))
        # and one slipping in between the read and the write of the fixed name: the ETag precondition stops it
        br.renew(self.chan, STABLE, self.rel1, now_t=T0 + datetime.timedelta(days=2))
        with self.assertRaises(br.Refused) as e:
            br.publish(self.chan, StopAfterGet(self.bucket, br.feed_obj("go7", "lineage", STABLE)), self.comp)
        self.assertIn("changed on the store", str(e.exception))
        # other bytes under a payload's name are never overwritten
        p = os.path.join(self.bucket, "v2", "go7", "lineage", "releases", "2026112001", "go7-bookedos-1.0.2-patch.zip")
        with open(p, "ab") as f:
            f.write(b"x")
        with self.assertRaises(br.Refused) as e:
            br.publish(self.chan, br.LocalStore(self.bucket), self.comp)
        self.assertIn("never overwritten", str(e.exception))

    def serve(self, site, handler=None):
        srv = br.make_server(site, port=0) if handler is None else br.http.server.ThreadingHTTPServer(("127.0.0.1", 0), lambda *a, **k: handler(*a, directory=site, **k))
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        self.addCleanup(lambda: (srv.shutdown(), srv.server_close()))
        return f"http://127.0.0.1:{srv.server_address[1]}"

    def test_serve_and_verify_remote(self):
        self.site((STABLE, BETA))
        self.ready()
        br.finalize(self.chan, 2026112001, self.rel1, STABLE, now_t=T0)
        site = br.site_dir(self.chan)
        base = self.serve(site)
        root_pem = open(self.pub(self.root), "rb").read()
        lines = br.verify_remote(base, [root_pem], [STABLE, BETA])
        self.assertIn("resume ok", "\n".join(lines))
        # the headers the public host must send
        r = urllib.request.urlopen(f"{base}/v2/go7/lineage/{STABLE}.json")
        self.assertEqual(("no-cache", br.ROBOTS), (r.headers["Cache-Control"], r.headers["X-Robots-Tag"]))
        r = urllib.request.urlopen(f"{base}/v2/go7/lineage/releases/2026112001/go7-bookedos-1.0.2-patch.zip")
        self.assertIn("immutable", r.headers["Cache-Control"])
        with self.assertRaises(urllib.error.HTTPError) as e:
            urllib.request.urlopen(f"{base}/../site.json")
        self.assertEqual(404, e.exception.code)
        # a host without the robots header, or with other bytes, fails the check
        class NoRobots(br.SiteHandler):
            def end_headers(self):
                self.send_header("Cache-Control", br.MUTABLE if br.is_fixed(self.path.lstrip("/")) else br.IMMUTABLE)
                br.http.server.SimpleHTTPRequestHandler.end_headers(self)
        with self.assertRaises(br.Refused):
            br.verify_remote(self.serve(site, NoRobots), [root_pem], [STABLE])
        other = os.path.join(self.dir, "tampered")
        shutil.copytree(site, other)
        with open(os.path.join(other, "v2", "go7", "lineage", "releases", "2026112001", "go7-bookedos-1.0.2-patch.zip"), "r+b") as f:
            f.seek(100); f.write(b"X")
        with self.assertRaises(br.Refused):
            br.verify_remote(self.serve(other), [root_pem], [STABLE])
        stranger = open(self.pub(self.rel2), "rb").read()
        with self.assertRaises(br.Refused):
            br.verify_remote(base, [stranger], [STABLE])
        # the same from the command line: verify --remote
        out = io.StringIO()
        with mock.patch("sys.stdout", out):
            self.assertEqual(0, br.main(["verify", "--remote", base, "--channel-dir", self.chan, "--feed", STABLE]))
        self.assertIn("hash ok", out.getvalue())
        self.assertEqual(1, br.main(["verify", "--remote", base, "--channel-dir", self.chan]))          # which feeds?


class S3Test(unittest.TestCase):
    def test_sigv4_matches_the_published_example(self):
        # AWS Signature Version 4 documentation, "Example: GET Object" (examplebucket, test.txt, Range bytes=0-9)
        auth = br.sigv4("GET", "examplebucket.s3.amazonaws.com", "/test.txt", {}, {"Range": "bytes=0-9"},
                        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", "20130524T000000Z",
                        "AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", region="us-east-1")
        self.assertEqual("AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request,"
                         "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date,"
                         "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41", auth)

    def test_credentials_come_from_the_keychain(self):
        calls = []

        def run(cmd, **kw):
            calls.append(cmd)
            return subprocess.CompletedProcess(cmd, 0, stdout="secret-" + cmd[5] + "\n", stderr="")
        with mock.patch.object(br.subprocess, "run", run):
            s = br.S3Store("bucket", "https://acct.r2.cloudflarestorage.com")
        self.assertEqual(("secret-access_key_id", "secret-secret_access_key"), s.creds)
        self.assertEqual(["security", "find-generic-password", "-s", "bookedos-r2", "-a", "access_key_id", "-w"], calls[0])
        with mock.patch.object(br.subprocess, "run", lambda cmd, **kw: subprocess.CompletedProcess(cmd, 44, stdout="", stderr="")):
            with self.assertRaises(br.Refused):
                br.S3Store("bucket", "https://acct.r2.cloudflarestorage.com")

    def test_against_a_fake_bucket(self):
        objects = {}

        class Fake(br.http.server.BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def reply(self, code, body=b"", etag=None):
                self.send_response(code)
                if etag:
                    self.send_header("ETag", etag)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(body)

            def check(self):
                a = self.headers.get("Authorization", "")
                ok = a.startswith("AWS4-HMAC-SHA256 Credential=id/") and "x-amz-content-sha256" in a
                if not ok:
                    self.reply(403)
                return ok

            def do_GET(self):
                if self.check():
                    o = objects.get(self.path)
                    self.reply(404) if o is None else self.reply(200, o, '"%s"' % hashlib.md5(o).hexdigest())

            do_HEAD = do_GET

            def do_PUT(self):
                if not self.check():
                    return
                body = self.rfile.read(int(self.headers["Content-Length"]))
                if hashlib.sha256(body).hexdigest() != self.headers["x-amz-content-sha256"]:
                    return self.reply(400)
                cur = objects.get(self.path)
                im, inm = self.headers.get("If-Match"), self.headers.get("If-None-Match")
                if (inm == "*" and cur is not None) or (im is not None and (cur is None or '"%s"' % hashlib.md5(cur).hexdigest() != im)):
                    return self.reply(412)
                objects[self.path] = body
                self.reply(200)

        srv = br.http.server.ThreadingHTTPServer(("127.0.0.1", 0), Fake)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        try:
            s = br.S3Store("bucket", f"http://127.0.0.1:{srv.server_address[1]}", credentials=("id", "secret"))
            self.assertIsNone(s.get("v2/keys.json"))
            s.put("v2/keys.json", b"one", "application/json", "no-cache", if_none_match=True)
            data, etag = s.get("v2/keys.json")
            self.assertEqual(b"one", data)
            with self.assertRaises(br.PreconditionFailed):
                s.put("v2/keys.json", b"two", "application/json", "no-cache", if_none_match=True)
            s.put("v2/keys.json", b"two", "application/json", "no-cache", if_match=etag)
            with self.assertRaises(br.PreconditionFailed):
                s.put("v2/keys.json", b"three", "application/json", "no-cache", if_match=etag)        # the old ETag
            self.assertEqual(hashlib.sha256(b"two").hexdigest(), s.digest("v2/keys.json"))
            self.assertEqual(3, s.head("v2/keys.json")["size"])
            with tempfile.NamedTemporaryFile() as f:
                f.write(b"payload bytes"); f.flush()
                s.put("v2/go7/lineage/releases/1/bundle.zip", f.name, "application/zip", br.IMMUTABLE, if_none_match=True)
            self.assertEqual(b"payload bytes", objects["/bucket/v2/go7/lineage/releases/1/bundle.zip"])
        finally:
            srv.shutdown(); srv.server_close()


# ---------------------------------------------------------------- the command line and the fixture

class CommandLineTest(Base):
    def test_command_line_runs_a_release(self):
        args = ["--channel-dir", self.chan]
        self.assertEqual(0, br.main(["keys-init", *args, "--root-key", self.root, "--release-pub", self.pub(self.rel1)]))
        self.assertEqual(0, br.main(["init-feed", *args, "--feed", STABLE, "--key", self.rel1]))
        b = ["--build", "2026112007"]
        self.assertEqual(0, br.main(["build-patch", *args, *b, "--name", "1.0.7", "--tree", self.tree, "--spec", self.spec, "--ledger", br.LEDGER]))
        self.assertEqual(0, br.main(["draft-notes", *args, *b]))
        self.assertEqual(1, br.main(["finalize", *args, *b, "--key", self.rel1, "--feed", STABLE, "--ledger", br.LEDGER]))     # nothing approved
        self.notes(2026112007)
        self.assertEqual(0, br.main(["approve", *args, *b, "--text", "good"]))
        self.assertEqual(0, br.main(["record-test", *args, *b, "--device", "dev-unit", "--result", "pass"]))
        out = io.StringIO()
        with mock.patch("sys.stdout", out):
            self.assertEqual(0, br.main(["finalize", *args, *b, "--key", self.rel1, "--feed", STABLE, "--ledger", br.LEDGER]))
        self.assertIn("nothing is public until publish", out.getvalue())
        self.assertEqual(0, br.main(["renew", *args, "--feed", STABLE, "--key", self.rel1]))
        self.assertEqual(0, br.main(["verify", *args, "--require-payloads"]))
        self.assertEqual(0, br.main(["withdraw", *args, *b, "--feed", STABLE, "--key", self.rel1, "--ledger", br.LEDGER]))
        self.assertEqual(0, br.main(["prune", *args]))
        self.assertEqual(1, br.main(["publish", *args, "--store", "nowhere:x", "--component-ledger", "x"]))

    def test_the_stale_push_message_is_gone(self):
        src = open(br.__file__).read()
        self.assertNotIn("the push makes it live", src)
        self.assertNotIn(br.EM_DASH, src)

    def test_fixture_is_a_signed_site_without_the_private_keys(self):
        out = os.path.join(self.dir, "fixture")
        br.make_fixture(out)
        files = sorted(os.path.relpath(os.path.join(d, f), out) for d, _, fs in os.walk(out) for f in fs)
        self.assertIn("v2/go7/lineage/go7-lineage-stable.json", files)
        self.assertIn("v2/go7/lineage/releases/2026112001/go7-bookedos-1.0.2-patch.zip", files)
        for f in files:
            self.assertNotIn(b"PRIVATE KEY", open(os.path.join(out, f), "rb").read())
        self.check_fixture(out)

    def check_fixture(self, out):
        root = open(os.path.join(out, "test-root.pub.pem"), "rb").read()
        _, _, doc = br.open_envelope(open(os.path.join(out, "v2", "keys.json"), "rb").read(), {br.fingerprint(root): root})
        active = br.check_keys_doc(doc)
        _, _, feed = br.open_envelope(open(os.path.join(out, "v2", "go7", "lineage", "go7-lineage-stable.json"), "rb").read(), active)
        r = feed["releases"][0]
        p = os.path.join(out, "v2", "go7", "lineage", *r["payload"].split("/"))
        self.assertEqual((r["size"], r["sha256"]), (os.path.getsize(p), br.sha256_file(p)))

    def test_the_committed_kotlin_fixture_still_verifies(self):
        out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "..", "apps", "updater", "core", "src", "test", "resources", "release-fixture")
        if not os.path.isdir(out):
            self.skipTest("the Kotlin fixture is not here")
        self.check_fixture(out)


if __name__ == "__main__":
    unittest.main()
