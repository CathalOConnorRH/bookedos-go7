# SPDX-License-Identifier: AGPL-3.0-only
"""avbverify (bookedos-installer/avbverify.py) against real Onyx Go 7 firmware on this computer. Not shipped with
the kit: it reads about 10 GB of images and runs downloads/tools/avbtool for a second opinion on every parse. A test
whose image is missing is skipped. Run from anywhere:

    python3 -m unittest -v tools/installer-fw-tests/test_avb_real.py      (from the project root)

Timings of the hashtree checks are printed at the end.
"""
import hashlib
import os
import random
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "bookedos-installer"))
import avbverify as A   # noqa: E402

DL = ROOT / "downloads"
AVBTOOL = DL / "tools" / "avbtool"
DEV = DL / "fw-4.3.1" / "from-device"       # read off the device: slot B runs 4.3.1, slot A still holds 4.2
IMG431 = DL / "fw-4.3.1" / "images"         # the 4.3.1 update package, unpacked
IMG42 = DL / "fw-extract"                   # the 4.2 firmware package, unpacked

TAG_431 = "2026-11-13_16-26_4.3.1-rel_1113_12291938f"
TAG_42 = "2026-04-21_13-50_4.2-rel_0421_19324b3ea"
# Onyx's AVB keys, as key blob digests (sha1 is what avbtool info_image prints; sha256 is what the kit pins).
VBMETA_KEY_SHA1 = "2597c218aae470a130f61162feaae70afd97f011"  # gitleaks:allow (digest of a public AVB key)
VBMETA_SYSTEM_KEY_SHA1 = "cdbb77177f731920bbe0a0f94f84d9038ae0617d"  # gitleaks:allow (digest of a public AVB key)
VBMETA_KEY_SHA256 = "7728e30f50bfa5cea165f473175a08803f6a8346642b5aa10913e9d9e6defef6"  # gitleaks:allow (digest of a public AVB key)
VBMETA_SYSTEM_KEY_SHA256 = "22de3994532196f61c039e90260d78a93a4c57362c7e789be928036e80b77c8c"  # gitleaks:allow (digest of a public AVB key)

PARTS = ("boot", "dtbo", "recovery", "vendor", "odm", "system", "system_ext", "product")


def release(vbmeta, vbmeta_system, tag, **override):
    images = {p: (IMG431 if tag == TAG_431 else IMG42) / f"{p}.img" for p in PARTS}
    images.update(override)
    return dict(vbmeta=vbmeta, vbmeta_system=vbmeta_system, tag=tag, images=images)


RELEASES = {
    "4.3.1 device slot B": release(DEV / "vbmeta_b.img", DEV / "vbmeta_system_b.img", TAG_431,
                                   boot=DEV / "boot_b.img", dtbo=DEV / "dtbo_b.img"),
    "4.3.1 package": release(IMG431 / "vbmeta.img", IMG431 / "vbmeta_system.img", TAG_431),
    "4.2 package": release(IMG42 / "vbmeta.img", IMG42 / "vbmeta_system.img", TAG_42),
    "4.2 device slot A": release(DEV / "vbmeta_a.img", DEV / "vbmeta_system_a.img", TAG_42,
                                 boot=DEV / "boot_a.img", dtbo=DEV / "dtbo_a.img"),
}

TIMINGS = []


def need(*paths):
    missing = [str(p.relative_to(ROOT)) for p in paths if not p.is_file()]
    if missing:
        raise unittest.SkipTest("missing fixture: " + ", ".join(missing))


def timed(label, size, fn):
    t = time.perf_counter()
    ok = fn()
    TIMINGS.append((label, size, time.perf_counter() - t, ok))
    return ok


def tearDownModule():
    if TIMINGS:
        print("\nverification timings:", file=sys.stderr)
        for label, size, secs, ok in TIMINGS:
            print(f"  {label:44} {size / 1e6:9.1f} MB {secs:7.2f} s {size / 1e6 / max(secs, 1e-9):7.0f} MB/s "
                  f"{'verified' if ok else 'rejected'}", file=sys.stderr)


# ---- avbtool's opinion ---------------------------------------------------------------------------------------

def avbtool_info(path):
    """avbtool info_image, parsed: (footer dict, header dict, [descriptor dicts])."""
    out = subprocess.run([sys.executable, "-I", str(AVBTOOL), "info_image", "--image", str(path)],
                         capture_output=True, text=True, check=True).stdout
    lines = out.splitlines()
    footer, header, descs = {}, {}, []
    if "--" in lines:
        cut = lines.index("--")
        footer = dict(_kv(line) for line in lines[:cut])
        lines = lines[cut + 1:]
    it = iter(lines)
    for line in it:
        if line == "Descriptors:":
            break
        k, v = _kv(line)
        header[k] = v
    for line in it:
        s = line.strip()
        if line.startswith("      "):
            k, v = _kv(s)
            descs[-1][k] = v
        elif s.startswith("Prop: "):
            k, _, v = s[len("Prop: "):].partition(" -> ")
            descs.append({"type": "Prop", "key": k, "value": v})
        elif s != "(none)":
            descs.append({"type": s.rstrip(":")})
    return footer, header, descs


def _kv(line):
    k, _, v = line.partition(":")
    return k.strip(), v.strip()


def as_avbtool(vb):
    """What avbtool info_image would print for a parsed vbmeta, in the same shape avbtool_info returns."""
    header = {
        "Minimum libavb version": f"{vb.required_libavb_version_major}.{vb.required_libavb_version_minor}",
        "Header Block": "256 bytes",
        "Authentication Block": f"{vb.authentication_data_block_size} bytes",
        "Auxiliary Block": f"{vb.auxiliary_data_block_size} bytes",
        "Algorithm": vb.algorithm_name,
        "Rollback Index": str(vb.rollback_index),
        "Flags": str(vb.flags),
        "Rollback Index Location": str(vb.rollback_index_location),
        "Release String": f"'{vb.release_string}'",
    }
    if vb.public_key:
        header["Public key (sha1)"] = vb.public_key_sha1
    descs = []
    for d in vb.descriptors:
        if isinstance(d, A.PropertyDescriptor):
            r = repr(d.value)
            r = r[1:] if r.startswith("b'") else r
            descs.append({"type": "Prop", "key": d.key, "value": r if len(d.value) < 256 else
                          f"({len(d.value)} bytes)"})
        elif isinstance(d, A.ChainPartitionDescriptor):
            descs.append({"type": "Chain Partition descriptor", "Partition Name": d.partition_name,
                          "Rollback Index Location": str(d.rollback_index_location),
                          "Public key (sha1)": hashlib.sha1(d.public_key).hexdigest(), "Flags": str(d.flags)})
        elif isinstance(d, A.HashDescriptor):
            descs.append({"type": "Hash descriptor", "Image Size": f"{d.image_size} bytes",
                          "Hash Algorithm": d.hash_algorithm, "Partition Name": d.partition_name,
                          "Salt": d.salt.hex(), "Digest": d.digest.hex(), "Flags": str(d.flags)})
        elif isinstance(d, A.HashtreeDescriptor):
            descs.append({"type": "Hashtree descriptor", "Version of dm-verity": str(d.dm_verity_version),
                          "Image Size": f"{d.image_size} bytes", "Tree Offset": str(d.tree_offset),
                          "Tree Size": f"{d.tree_size} bytes", "Data Block Size": f"{d.data_block_size} bytes",
                          "Hash Block Size": f"{d.hash_block_size} bytes", "FEC num roots": str(d.fec_num_roots),
                          "FEC offset": str(d.fec_offset), "FEC size": f"{d.fec_size} bytes",
                          "Hash Algorithm": d.hash_algorithm, "Partition Name": d.partition_name,
                          "Salt": d.salt.hex(), "Root Digest": d.root_digest.hex(), "Flags": str(d.flags)})
        elif isinstance(d, A.KernelCmdlineDescriptor):
            descs.append({"type": "Kernel Cmdline descriptor", "Flags": str(d.flags),
                          "Kernel Cmdline": f"'{d.kernel_cmdline}'"})
    return header, descs


def footer_vbmeta(path):
    """(Footer, parsed vbmeta) from the end of an image file, or (None, None) when it has no footer there."""
    with open(path, "rb") as f:
        f.seek(-A.FOOTER_SIZE, os.SEEK_END)
        try:
            ft = A.parse_footer(f.read(A.FOOTER_SIZE))
        except A.AvbError:
            return None, None
        f.seek(ft.vbmeta_offset)
        return ft, A.parse_vbmeta(f.read(ft.vbmeta_size))


class FlippedReader:
    """A file reader that reports one byte flipped, so tampering needs no 600 MB copy."""

    def __init__(self, reader, at):
        self.reader, self.at = reader, at

    def __call__(self, off, n):
        data = self.reader(off, n)
        if off <= self.at < off + len(data):
            b = bytearray(data)
            b[self.at - off] ^= 0x01
            return bytes(b)
        return data


# ---- tests -----------------------------------------------------------------------------------------------------

class Releases(unittest.TestCase):
    """Each release: signatures with pinned keys, the chain, every descriptor against its image, one tag."""

    def check(self, name):
        rel = RELEASES[name]
        need(rel["vbmeta"], rel["vbmeta_system"])
        vb = A.parse_vbmeta(rel["vbmeta"].read_bytes())
        self.assertTrue(A.verify_signature(vb))
        self.assertEqual(vb.public_key_sha256, VBMETA_KEY_SHA256)
        self.assertEqual(vb.public_key_sha1, VBMETA_KEY_SHA1)
        print(f"\n{name}: vbmeta key sha256 {vb.public_key_sha256}", file=sys.stderr)

        chain = A.verify_chain(vb, rel["vbmeta_system"].read_bytes(), {VBMETA_SYSTEM_KEY_SHA256})
        self.assertTrue(chain.ok, chain)
        self.assertEqual(chain.partition_name, "vbmeta_system")
        self.assertEqual(hashlib.sha1(chain.child.public_key).hexdigest(), VBMETA_SYSTEM_KEY_SHA1)
        print(f"{name}: vbmeta_system key sha256 {chain.key_sha256}", file=sys.stderr)

        seen = set()
        for parent in (vb, chain.child):
            for d in parent.hash_descriptors + parent.hashtree_descriptors:
                seen.add(d.partition_name)
                path = rel["images"][d.partition_name]
                with self.subTest(partition=d.partition_name):
                    need(path)
                    with A.FileReader(path) as r:
                        self.assertGreaterEqual(r.size, d.image_size)
                        if isinstance(d, A.HashDescriptor):
                            ok = timed(f"{name} {d.partition_name} hash", d.image_size, lambda: A.verify_hash(d, r))
                        else:
                            ok = timed(f"{name} {d.partition_name} hashtree", d.image_size,
                                       lambda: A.verify_hashtree(d, r))
                    self.assertTrue(ok, f"{d.partition_name} from {path}")
        self.assertEqual(seen, set(PARTS))

        fps = A.release_tags([vb, chain.child])
        self.assertEqual(set(fps), set(PARTS))
        agreement = A.tags_agree(fps)
        self.assertTrue(agreement.agree, agreement.tags)
        self.assertEqual(agreement.tag, rel["tag"])
        print(f"{name}: release tag {agreement.tag}", file=sys.stderr)
        return vb, chain

    def test_431_device_slot_b(self):
        vb, _ = self.check("4.3.1 device slot B")
        # the package's vbmeta is the device's, byte for byte, up to the partition padding
        need(IMG431 / "vbmeta.img")
        self.assertEqual(A.parse_vbmeta((IMG431 / "vbmeta.img").read_bytes()).signed_bytes, vb.signed_bytes)

    def test_431_package(self):
        self.check("4.3.1 package")

    def test_42_package(self):
        self.check("4.2 package")

    def test_42_device_slot_a(self):
        self.check("4.2 device slot A")


class Negative(unittest.TestCase):
    def test_431_parent_with_42_child(self):
        need(DEV / "vbmeta_b.img", IMG42 / "vbmeta_system.img")
        parent = A.parse_vbmeta((DEV / "vbmeta_b.img").read_bytes())
        chain = A.verify_chain(parent, (IMG42 / "vbmeta_system.img").read_bytes(), {VBMETA_SYSTEM_KEY_SHA256})
        self.assertTrue(chain.ok, "Onyx signs both releases' vbmeta_system with one key")
        agreement = A.tags_agree(A.release_tags([parent, chain.child]))
        self.assertFalse(agreement.agree)
        self.assertEqual(agreement.tags["vendor"], TAG_431)
        self.assertEqual(agreement.tags["system"], TAG_42)

    def test_42_vendor_against_431_vbmeta(self):
        need(DEV / "vbmeta_b.img", IMG42 / "odm.img")
        d = A.parse_vbmeta((DEV / "vbmeta_b.img").read_bytes()).partition("odm")
        with A.FileReader(IMG42 / "odm.img") as r:
            self.assertFalse(A.verify_hashtree(d, r))

    def test_one_flipped_byte_in_vendor(self):
        need(DEV / "vbmeta_b.img", IMG431 / "vendor.img")
        d = A.parse_vbmeta((DEV / "vbmeta_b.img").read_bytes()).partition("vendor")
        at = random.Random(7).randrange(d.image_size)
        with A.FileReader(IMG431 / "vendor.img") as r:
            ok = timed(f"vendor 4.3.1 hashtree, byte {at} flipped", d.image_size,
                       lambda: A.verify_hashtree(d, FlippedReader(r, at)))
            self.assertFalse(ok)
            # a flipped byte in the stored tree: the root still matches, the stored copy does not
            tree_at = d.tree_offset + d.tree_size - 1
            self.assertFalse(A.verify_hashtree(d, FlippedReader(r, d.tree_offset + 100)))
            self.assertTrue(A.verify_hashtree(d, FlippedReader(r, tree_at), check_stored_tree=False))
            # bytes after the tree (FEC, footer) are not what the descriptor signs
            self.assertTrue(A.verify_hashtree(d, FlippedReader(r, d.fec_offset + 10)))

    def test_one_flipped_byte_in_boot(self):
        need(DEV / "vbmeta_b.img", DEV / "boot_b.img")
        d = A.parse_vbmeta((DEV / "vbmeta_b.img").read_bytes()).partition("boot")
        with A.FileReader(DEV / "boot_b.img") as r:
            self.assertFalse(A.verify_hash(d, FlippedReader(r, d.image_size - 1)))
            self.assertTrue(A.verify_hash(d, FlippedReader(r, d.image_size)))   # past the signed size

    def test_tampered_vbmeta(self):
        need(DEV / "vbmeta_b.img")
        raw = bytearray((DEV / "vbmeta_b.img").read_bytes())
        vb = A.parse_vbmeta(bytes(raw))
        aux = 256 + vb.authentication_data_block_size
        for at in (115, aux + 50, 256 + 40):            # rollback index, a descriptor, the signature
            with self.subTest(at=at):
                b = bytearray(raw)
                b[at] ^= 1
                self.assertFalse(A.verify_signature(A.parse_vbmeta(bytes(b))))


class AvbtoolAgrees(unittest.TestCase):
    """Every parse equals what avbtool info_image prints for the same file."""

    def compare(self, path):
        need(path, AVBTOOL)
        footer, header, descs = avbtool_info(path)
        if footer:
            ft, vb = footer_vbmeta(path)
            self.assertEqual(footer["Original image size"], f"{ft.original_image_size} bytes")
            self.assertEqual(footer["VBMeta offset"], str(ft.vbmeta_offset))
            self.assertEqual(footer["VBMeta size"], f"{ft.vbmeta_size} bytes")
        else:
            vb = A.parse_vbmeta(path.read_bytes())
        mine_header, mine_descs = as_avbtool(vb)
        self.assertEqual(mine_header, header)
        self.assertEqual(mine_descs, descs)
        return vb

    def test_vbmeta_images(self):
        for p in (DEV / "vbmeta_a.img", DEV / "vbmeta_b.img", DEV / "vbmeta_system_a.img",
                  DEV / "vbmeta_system_b.img", IMG431 / "vbmeta.img", IMG431 / "vbmeta_system.img",
                  IMG42 / "vbmeta.img", IMG42 / "vbmeta_system.img"):
            with self.subTest(image=str(p.relative_to(ROOT))):
                self.compare(p)

    def test_footer_vbmetas(self):
        """The unsigned vbmeta each image carries in its footer: same parse as avbtool, and its descriptor equals
        the one Onyx signed in vbmeta / vbmeta_system."""
        for folder, vbm, vbs in ((IMG431, "vbmeta.img", "vbmeta_system.img"),
                                 (IMG42, "vbmeta.img", "vbmeta_system.img")):
            need(folder / vbm, folder / vbs)
            signed = {}
            for f in (vbm, vbs):
                for d in A.parse_vbmeta((folder / f).read_bytes()).descriptors:
                    if hasattr(d, "partition_name"):
                        signed[d.partition_name] = d
            for part in PARTS:
                with self.subTest(image=f"{folder.name}/{part}.img"):
                    vb = self.compare(folder / f"{part}.img")
                    self.assertEqual(vb.algorithm_name, "NONE")
                    self.assertFalse(A.verify_signature(vb))
                    self.assertEqual(vb.partition(part), signed[part])

    def test_device_images_without_footer_at_partition_end(self):
        """dtbo is 8 MiB in the package and 24 MiB on the device: the device copy has no footer at its end, so only
        the hash descriptor in vbmeta can prove it (which it does, see Releases)."""
        need(DEV / "dtbo_b.img", DEV / "boot_b.img")
        self.assertEqual(footer_vbmeta(DEV / "dtbo_b.img"), (None, None))
        ft, _ = footer_vbmeta(DEV / "boot_b.img")
        self.assertEqual(ft.original_image_size, 62304256)

    def test_synthetic_images_made_by_avbtool(self):
        """avbtool builds hashtree and hash footers over odd-sized images; avbverify must accept its trees."""
        need(AVBTOOL)
        rng = random.Random(3)
        cases = [("sha1", 4096, 3 * 4096 + 1000), ("sha256", 4096, 3 * 4096 + 1000), ("sha256", 4096, 4096),
                 ("sha1", 512, 40 * 512 - 7), ("sha256", 512, 300 * 512 + 3), ("sha512", 4096, 200 * 4096)]
        with tempfile.TemporaryDirectory() as td:
            for alg, block, size in cases:
                with self.subTest(alg=alg, block=block, size=size):
                    p = Path(td) / f"ht-{alg}-{block}-{size}.img"
                    p.write_bytes(rng.randbytes(size))
                    subprocess.run([sys.executable, "-I", str(AVBTOOL), "add_hashtree_footer", "--image", str(p),
                                    "--partition_size", str(4 << 20), "--partition_name", "vendor",
                                    "--hash_algorithm", alg, "--block_size", str(block), "--salt",
                                    rng.randbytes(32).hex(), "--do_not_generate_fec"],
                                   check=True, capture_output=True)
                    vb = self.compare(p)
                    d = vb.partition("vendor")
                    with A.FileReader(p) as r:
                        self.assertTrue(A.verify_hashtree(d, r))
                        self.assertFalse(A.verify_hashtree(d, FlippedReader(r, size - 1)))
            p = Path(td) / "hash.img"
            p.write_bytes(rng.randbytes(3 * 4096 + 1000))
            subprocess.run([sys.executable, "-I", str(AVBTOOL), "add_hash_footer", "--image", str(p),
                            "--partition_size", str(1 << 20), "--partition_name", "boot", "--salt",
                            rng.randbytes(32).hex()], check=True, capture_output=True)
            d = self.compare(p).partition("boot")
            with A.FileReader(p) as r:
                self.assertTrue(A.verify_hash(d, r))
                self.assertFalse(A.verify_hash(d, FlippedReader(r, 5)))


if __name__ == "__main__":
    unittest.main()
