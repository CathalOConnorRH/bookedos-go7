#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Release file names come from the identity (tools/release/release_names.py), the same in every tool that makes one.

    python3 -I tools/release/tests/test_release_names.py
"""
import importlib.util, json, os, sys, tempfile, unittest

HERE = os.path.dirname(os.path.abspath(__file__))
BASE = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
sys.path.insert(0, os.path.join(HERE, ".."))
import release_names as rn   # noqa: E402
import bookedos_release as br   # noqa: E402


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m)
    return m


class Names(unittest.TestCase):
    def test_the_owners_examples(self):
        go7 = rn.GO7_LINEAGE
        self.assertEqual(rn.release_name(go7, "1.0.1"), "go7-bookedos-1.0.1")
        self.assertEqual(rn.release_file(go7, "1.0.1", "installer"), "go7-bookedos-1.0.1-installer.zip")
        self.assertEqual(rn.release_file(go7, "1.0.1", "installer-dir"), "go7-bookedos-1.0.1-installer")
        self.assertEqual(rn.release_file(go7, "1.0.1", "system"), "go7-bookedos-1.0.1-system.img.zst")
        self.assertEqual(rn.release_file(go7, "1.0.2", "patch"), "go7-bookedos-1.0.2-patch.zip")
        self.assertEqual(rn.release_file(go7, "1.0.1", "image"), "go7-bookedos-1.0.1-system.img")

    def test_device_name_is_the_identitys(self):
        self.assertEqual(rn.release_name({"device_id": "palma"}, "1.0.0"), "palma-bookedos-1.0.0")
        self.assertEqual(rn.release_name("go7", "1.0.1"), "go7-bookedos-1.0.1")

    def test_refused(self):
        for ident, ver in (({"device_id": "Go7"}, "1.0.1"), ({"device_id": "go 7"}, "1.0.1"), ({}, "1.0.1"),
                           (rn.GO7_LINEAGE, "1.0.1-beta"), (rn.GO7_LINEAGE, "../1"), (rn.GO7_LINEAGE, "")):
            with self.assertRaises((ValueError, KeyError)):
                rn.release_name(ident, ver)
        with self.assertRaises(ValueError):
            rn.release_file(rn.GO7_LINEAGE, "1.0.1", "kit")

    def test_parse_round_trip(self):
        for kind in rn.SUFFIX:
            name = rn.release_file(rn.GO7_LINEAGE, "1.0.10", kind)
            self.assertEqual(rn.parse(name), ("go7", "1.0.10", kind))
        self.assertIsNone(rn.parse("BookedOS-1.0.0-installer.zip"))


class EveryToolUsesIt(unittest.TestCase):
    """the release tool, the recipe, the kit and the stage tool name their files through release_names"""

    def test_release_tool_payloads(self):
        ident = {**rn.GO7_LINEAGE, "schema": 2, "name": "1.0.2", "build": 2026112001, "base": "a17-x"}
        self.assertEqual(br.file_name(ident, "1.0.2", "patch"), "go7-bookedos-1.0.2-patch.zip")
        with self.assertRaises(br.Refused):
            br.file_name(ident, "1.0.2-rc1", "patch")

    def test_recipe_image(self):
        R = load("recipe", os.path.join(BASE, "scripts", "gsi", "patch-aosp17.py"))
        self.assertTrue(R.release_image_path("1.0.1").endswith("/release/go7-bookedos-1.0.1/go7-bookedos-1.0.1-system.img"))

    def test_kit_and_stage(self):
        K = load("release_kit", os.path.join(BASE, "tools", "release_kit.py"))
        out_dir, kit, zpath = K.kit_paths("1.0.1")
        self.assertEqual((out_dir.name, kit.name, zpath.name),
                         ("go7-bookedos-1.0.1", "go7-bookedos-1.0.1-installer", "go7-bookedos-1.0.1-installer.zip"))
        S = load("installer_stage", os.path.join(BASE, "tools", "installer-stage.py"))
        self.assertEqual(S.release_of("1.0.1"), "go7-bookedos-1.0.1")

    def test_no_name_typed_by_hand(self):
        """no tool spells a release file name out; each goes through release_names"""
        for rel in ("tools/release/bookedos_release.py", "tools/release_kit.py", "tools/installer-stage.py", "scripts/gsi/patch-aosp17.py"):
            text = open(os.path.join(BASE, rel), encoding="utf-8").read()
            for typed in ('"bundle.zip"', '"system.img.zst"', 'BookedOS-{version}', '-bookedos-{'):
                self.assertNotIn(typed, text.replace('rec.get("payload_file", "bundle.zip")', ""), f"{rel} types {typed}")


if __name__ == "__main__":
    unittest.main(verbosity=2)
