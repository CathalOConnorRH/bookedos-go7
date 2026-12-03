# SPDX-License-Identifier: AGPL-3.0-only
"""avbverify against vbmeta images built here, signed with fixed test keys (no fixtures, under a second). The
encoders below are written from the AVB format independently of the module, so a format mistake on either side
shows up as a failure. Run from the installer folder:

    python3 -m unittest discover -s tests -v
"""
import hashlib
import math
import struct
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE))
import avbverify as A   # noqa: E402


def _h(s):
    return int("".join(s.split()), 16)


# Fixed primes (generated once with a seeded Miller-Rabin search), so the keys and signatures never change.
PRIMES = {
    "a": (
        _h("""f6523705c52da9f61d4240f0c0a08de98dff5044b9be6030b173e3a1c13dea13c660787fdb9ed1f29e983609f3f13b84
              5584e87e7c0d34216b4d1b7a781b5d1a61f4ab52fda49d2cae045e2d07ef221539ee9243e32af94241d7c68c0d8b2591
              9ec4ddd91abb76a6111b93bb428ccba3447f1148ca790d8096927f2be033591d"""),
        _h("""c3c54934b1e660c43006ecef38b16adfa79fe6dfe46094aac6b55d08b56cafc1872699ae4cbfb8436c88d5e5b25900a3
              83d8ce3158c56640b91606e42dd941d532327655f4dad490b459f07589f626c4148ada0caecedf824ceaa1828c888af2
              68670baae6120fbbc16c0ab2dfdc6fb644f03a9a77f7e5b34f5b32a65d759435"""),
    ),
    "b": (
        _h("""c2e07440515f72aa7fdb78b7cf731eaa43229faefbc8bee9a95da71b49d8ea77ee1ea4b12049b5b219b2ea2d6fcc335c
              f9785a92e7f049b84d01409960430ad6dcbe504794e0b81aa2a461341a89ac8292d8c03fc9ebf4686463e8837ea79f97
              895cc44b8dc2a6e799bf542dd82f9ca7a47ffeda5f722d4bf595313c1ce9dfd9"""),
        _h("""ce1afa78331589f74781911267dfd276d7477ce0374fe63db15c63ce3eebb5366d928c152717b479da4edaf75f55f2ee
              cb4218077f567d3f106235a42f72b226a24e9369a3d22076092ac3a3a5b6a95074758ba618f132e2e00cf470e43c74c1
              e6f04d111058a28e7b590d304a8b81db94524fe6c94fb3ccb5786b1da9ba98b3"""),
    ),
    "c": (
        _h("""ed7b30c7642daccadd9491ab911ae03ef4d43e9b48e1f9891f37b328446b4f4d8d84e6186fcaff6384fbb2cf97010e78
              4bae13dbd2d5bd9c9705e79d87c7b5c04b9cf02dd5e6640b4e1bd1dc72bedd3392b44af7312ea13f6a7b2d808e0a18d4
              ee1b5a96b30d31e515ac193ef3354a2b39f2f0d947a293064d2a75b454b2b07103fff8456069d0585e1e33f84cb947b4
              bbdf2e3387357b7bb6b5d7426c72c74b63bd997c54fa23bf9430b9ed786ddc09cbfb99f7ad9b2df5c4be2cc8d3c31d93
              51892cc06c1e43f9ee40d0b394d7652ed5e27bcf3b7e5e7b46d5817c2476af131f51830f2af1a3bcca9b6e38c8c1c66c
              213e89deb55125f50ef2c15b49fcd8cb"""),
        _h("""d2718f6cc20815563336e27c407c11e40414f7e20a195cf1fd4197c9d38e4c5de2b97a0d9b0ed1385938918d5b16db44
              5acb77c28949bf663892a116f6754830ad3972fad36616f9bd5ff268095be82e13a0114997285ed6c0353bcc3a80e716
              4835504cbe0c4df26097ba09eac644c5f4d1a976195b37147ceb8421c51d60dab4ac873f94efbc9daa842e1cec2f29ac
              d6a717e925171ea2dc493c187b0076c2ed9a6dfc722e1c642544ff62aa741f28060963a9015499452e11d1f5c184507d
              148f71235f45b86fcebba15677b3b8d59b20a5dfbd0eb86b6c991137b03db93ed518611cde8cbdda3a423ca394faa9d2
              7f1fbbcd7a560fbce1eb9d1f0b94ac3f"""),
    ),
}

# EMSA-PKCS1-v1_5 DigestInfo prefixes (RFC 8017 section 9.2, note 1).
DIGEST_INFO = {"sha256": bytes.fromhex("3031300d060960864801650304020105000420"),
               "sha512": bytes.fromhex("3051300d060960864801650304020305000440")}
# type -> (hash, key bits)
ALGS = {1: ("sha256", 2048), 2: ("sha256", 4096), 3: ("sha256", 8192),
        4: ("sha512", 2048), 5: ("sha512", 4096), 6: ("sha512", 8192)}
ONYX_FP = "Onyx/Go7/Go7:11/2026-11-13_16-26_4.3.1-rel_1113_12291938f/9235:user/release-keys"
ONYX_FP_SYS = "qti/qssi/qssi:13/2026-11-13_16-26_4.3.1-rel_1113_12291938f/683:user/release-keys"
OLD_FP = "Onyx/Go7/Go7:11/2026-04-21_13-50_4.2-rel_0421_19324b3ea/8525:user/release-keys"


class Key:
    def __init__(self, p, q):
        self.n = p * q
        self.bits = self.n.bit_length()
        lam = (p - 1) * (q - 1) // math.gcd(p - 1, q - 1)
        d = pow(65537, -1, lam)
        self.p, self.q, self.dp, self.dq, self.qinv = p, q, d % (p - 1), d % (q - 1), pow(q, -1, p)

    def blob(self, n0inv=None, rr=None):
        size = self.bits // 8
        if n0inv is None:
            n0inv = (1 << 32) - pow(self.n, -1, 1 << 32)
        if rr is None:
            rr = pow(1 << self.bits, 2, self.n)
        return struct.pack(">II", self.bits, n0inv) + self.n.to_bytes(size, "big") + rr.to_bytes(size, "big")

    def sign(self, hash_name, digest):
        size = self.bits // 8
        info = DIGEST_INFO[hash_name]
        em = b"\x00\x01" + b"\xff" * (size - 3 - len(info) - len(digest)) + b"\x00" + info + digest
        m = int.from_bytes(em, "big")
        m1, m2 = pow(m, self.dp, self.p), pow(m, self.dq, self.q)      # CRT: four times faster than m^d mod n
        return (m2 + self.q * ((m1 - m2) * self.qinv % self.p)).to_bytes(size, "big")


KEY_A = Key(*PRIMES["a"])     # 2048
KEY_B = Key(*PRIMES["b"])     # 2048
KEY_C = Key(*PRIMES["c"])     # 4096


# ---- encoders, written from the AVB headers -------------------------------------------------------------------

def pad_to(b, m):
    return b + b"\0" * (-len(b) % m)


def desc(tag, payload):
    payload = pad_to(payload, 8)
    return struct.pack(">QQ", tag, len(payload)) + payload


def d_prop(key, value):
    k = key.encode()
    v = value.encode() if isinstance(value, str) else value
    return desc(0, struct.pack(">QQ", len(k), len(v)) + k + b"\0" + v + b"\0")


def d_hash(name, image_size, digest, salt=b"", alg="sha256", flags=0):
    n = name.encode()
    return desc(2, struct.pack(">Q32sIIII60x", image_size, alg.encode(), len(n), len(salt), len(digest), flags)
                + n + salt + digest)


def d_hashtree(name, image_size, root, salt=b"", alg="sha256", block=4096, tree_offset=None, tree_size=0,
               fec=(0, 0, 0), flags=0, hash_block=None):
    n = name.encode()
    tree_offset = image_size if tree_offset is None else tree_offset
    hb = block if hash_block is None else hash_block
    return desc(1, struct.pack(">IQQQIIIQQ32sIIII60x", 1, image_size, tree_offset, tree_size, block, hb,
                               fec[0], fec[1], fec[2], alg.encode(), len(n), len(salt), len(root), flags)
                + n + salt + root)


def d_cmdline(text, flags=0):
    c = text.encode()
    return desc(3, struct.pack(">II", flags, len(c)) + c)


def d_chain(name, location, key_blob, flags=0):
    n = name.encode()
    return desc(4, struct.pack(">IIII60x", location, len(n), len(key_blob), flags) + n + key_blob)


HEADER_FMT = ">4sII QQ I QQ QQ QQ QQ QQ Q I I 47sx 80x"
OFF = dict(vmaj=4, vmin=8, auth=12, aux=20, alg=28, hash_off=32, hash_size=40, sig_off=48, sig_size=56,
           key_off=64, key_size=72, meta_off=80, meta_size=88, desc_off=96, desc_size=104, rollback=112,
           flags=120, location=124, release=128)


def vbmeta(descs=(), key=KEY_A, alg=1, signer=None, key_blob=None, rollback=0, flags=0, location=0,
           release=b"avbtool 1.2.0", metadata=b"", vmin=0):
    """A vbmeta image laid out as avbtool lays it out: aux = descriptors, key, metadata; auth = hash, signature."""
    blob_descs = b"".join(descs)
    if alg == 0:
        kb, hash_name, sig_len = b"", None, 0
    else:
        hash_name, bits = ALGS[alg]
        kb = key.blob() if key_blob is None else key_blob
        sig_len = bits // 8
    aux = pad_to(blob_descs + kb + metadata, 64)
    hlen = {"sha256": 32, "sha512": 64}.get(hash_name, 0)
    auth_size = -(-(hlen + sig_len) // 64) * 64
    header = struct.pack(HEADER_FMT, b"AVB0", 1, vmin, auth_size, len(aux), alg, 0, hlen, hlen, sig_len,
                         len(blob_descs), len(kb), len(blob_descs) + len(kb), len(metadata), 0, len(blob_descs),
                         rollback, flags, location, release)
    if alg == 0:
        return header + aux
    digest = hashlib.new(hash_name, header + aux).digest()
    sig = (signer or key).sign(hash_name, digest)
    return header + pad_to(digest + sig, 64) + aux


def put(img, field, value, size=None):
    """Overwrite one header field (big-endian) in a built image."""
    off = OFF[field]
    size = size or (8 if field in ("auth", "aux", "hash_off", "hash_size", "sig_off", "sig_size", "key_off",
                                   "key_size", "meta_off", "meta_size", "desc_off", "desc_size", "rollback")
                    else 4)
    b = bytearray(img)
    b[off:off + size] = value.to_bytes(size, "big")
    return bytes(b)


def flip(data, at):
    b = bytearray(data)
    b[at] ^= 0x01
    return bytes(b)


def aux_at(img):
    """Offset of the auxiliary block in a built image."""
    return 256 + int.from_bytes(img[12:20], "big")


def tree_ref(data, block, alg, salt):
    """The Merkle tree, written plainly: hash each block, pad digests to a power of two, pad each level to whole
    blocks, repeat until one block, root = hash of that block; stored top level first."""
    def H(b):
        return (hashlib.blake2b(salt + b, digest_size=32) if alg == "blake2b-256" else
                hashlib.new(alg, salt + b)).digest()
    dsz = len(H(b""))
    step = 1 << (dsz - 1).bit_length()
    if len(data) == block:
        return H(data), b""
    levels, cur = [], data
    while len(cur) > block:
        nxt = b"".join(H(cur[i:i + block].ljust(block, b"\0")).ljust(step, b"\0")
                       for i in range(0, len(cur), block))
        nxt = pad_to(nxt, block)
        levels.append(nxt)
        cur = nxt
    return H(cur), b"".join(reversed(levels))


def sample(n, seed=1):
    out, x = bytearray(), seed
    while len(out) < n:
        x = (x * 6364136223846793005 + 1442695040888963407) % (1 << 64)
        out += x.to_bytes(8, "big")
    return bytes(out[:n])


# ---- tests -----------------------------------------------------------------------------------------------------

class Signature(unittest.TestCase):
    def test_valid_each_algorithm(self):
        for alg, key in ((1, KEY_A), (4, KEY_A), (2, KEY_C), (5, KEY_C)):
            with self.subTest(alg=alg):
                vb = A.parse_vbmeta(vbmeta([d_prop("k", "v")], key=key, alg=alg))
                self.assertEqual(vb.algorithm_type, alg)
                self.assertTrue(A.verify_signature(vb))
                self.assertEqual(vb.public_key, key.blob())
                self.assertEqual(vb.public_key_sha256, hashlib.sha256(key.blob()).hexdigest())

    def test_padding_matches_libavb_tables(self):
        # avbtool: 0x00 0x01, 0xff * N, 0x00, then the ASN.1 header; N = 202 / 458 / 970 / 170 / 426 / 938
        for t, ff in ((1, 202), (2, 458), (3, 970), (4, 170), (5, 426), (6, 938)):
            p = A.ALGORITHMS[t].padding
            self.assertEqual(p[:2], b"\x00\x01")
            self.assertEqual(p[2:2 + ff], b"\xff" * ff)
            self.assertEqual(p[2 + ff], 0)
            self.assertEqual(len(p) + A.ALGORITHMS[t].hash_len, A.ALGORITHMS[t].sig_len)

    def test_tampered_header(self):
        img = vbmeta([d_prop("k", "v")])
        for field, value in (("rollback", 7), ("flags", 1), ("location", 3)):
            with self.subTest(field=field):
                self.assertFalse(A.verify_signature(A.parse_vbmeta(put(img, field, value))))
        # the release string and reserved bytes are inside the signed header too
        self.assertFalse(A.verify_signature(A.parse_vbmeta(flip(img, 140))))
        self.assertFalse(A.verify_signature(A.parse_vbmeta(flip(img, 200))))

    def test_tampered_aux(self):
        img = vbmeta([d_prop("k", "value")])
        at = aux_at(img) + 32 + 2 + 1       # header 32, key "k" and its NUL, then value[1]
        vb = A.parse_vbmeta(flip(img, at))
        self.assertEqual(vb.properties["k"], flip(b"value", 1))
        self.assertFalse(A.verify_signature(vb))

    def test_tampered_signature_or_stored_hash(self):
        img = vbmeta([d_prop("k", "v")])
        self.assertFalse(A.verify_signature(A.parse_vbmeta(flip(img, 256 + 32 + 100))))  # signature
        self.assertFalse(A.verify_signature(A.parse_vbmeta(flip(img, 256 + 5))))          # stored hash

    def test_wrong_key(self):
        # signed by A, carries B's key blob
        vb = A.parse_vbmeta(vbmeta([d_prop("k", "v")], key=KEY_B, signer=KEY_A))
        self.assertFalse(A.verify_signature(vb))

    def test_inconsistent_key_precomputation(self):
        for kw in ({"n0inv": 12345}, {"rr": 99}):
            with self.subTest(**kw):
                vb = A.parse_vbmeta(vbmeta([d_prop("k", "v")], key_blob=KEY_A.blob(**kw)))
                self.assertFalse(A.verify_signature(vb))

    def test_unsigned_never_verifies(self):
        vb = A.parse_vbmeta(vbmeta([d_prop("k", "v")], alg=0))
        self.assertEqual(vb.algorithm_name, "NONE")
        self.assertFalse(A.verify_signature(vb))

    def test_key_size_must_match_algorithm(self):
        with self.assertRaises(A.AvbError):
            A.parse_vbmeta(vbmeta([], key=KEY_C, alg=1))   # 4096-bit key, RSA2048 algorithm

    def test_padding_after_signed_size_ignored(self):
        img = vbmeta([d_prop("k", "v")])
        vb = A.parse_vbmeta(img + b"\0" * 60000 + b"junk")
        self.assertTrue(A.verify_signature(vb))
        self.assertEqual(vb.signed_bytes, img)


class Descriptors(unittest.TestCase):
    def test_every_type(self):
        salt = bytes(range(32))
        img = vbmeta([
            d_chain("vbmeta_system", 2, KEY_B.blob(), flags=0),
            d_prop("com.android.build.boot.fingerprint", ONYX_FP),
            d_cmdline("root=/dev/dm-0 quiet", flags=1),
            d_hash("boot", 12345, b"\x11" * 32, salt=salt, flags=0),
            d_hashtree("vendor", 8192, b"\x22" * 20, salt=salt, alg="sha1", tree_offset=8192, tree_size=4096,
                       fec=(2, 12288, 8192), flags=1),
        ], rollback=1793491200, flags=0, location=0)
        vb = A.parse_vbmeta(img)
        self.assertTrue(A.verify_signature(vb))
        self.assertEqual((vb.required_libavb_version_major, vb.required_libavb_version_minor), (1, 0))
        self.assertEqual(vb.rollback_index, 1793491200)
        self.assertEqual(vb.release_string, "avbtool 1.2.0")
        self.assertEqual([type(d).__name__ for d in vb.descriptors],
                         ["ChainPartitionDescriptor", "PropertyDescriptor", "KernelCmdlineDescriptor",
                          "HashDescriptor", "HashtreeDescriptor"])
        c, p, k, h, t = vb.descriptors
        self.assertEqual((c.partition_name, c.rollback_index_location, c.public_key, c.flags),
                         ("vbmeta_system", 2, KEY_B.blob(), 0))
        self.assertEqual(c.public_key_sha256, hashlib.sha256(KEY_B.blob()).hexdigest())
        self.assertEqual((p.key, p.value), ("com.android.build.boot.fingerprint", ONYX_FP.encode()))
        self.assertEqual((k.kernel_cmdline, k.flags), ("root=/dev/dm-0 quiet", 1))
        self.assertEqual((h.partition_name, h.image_size, h.hash_algorithm, h.salt, h.digest, h.flags),
                         ("boot", 12345, "sha256", salt, b"\x11" * 32, 0))
        self.assertEqual((t.partition_name, t.image_size, t.tree_offset, t.tree_size, t.data_block_size,
                          t.hash_block_size, t.hash_algorithm, t.salt, t.root_digest, t.fec_num_roots,
                          t.fec_offset, t.fec_size, t.flags, t.dm_verity_version),
                         ("vendor", 8192, 8192, 4096, 4096, 4096, "sha1", salt, b"\x22" * 20, 2, 12288, 8192, 1, 1))
        self.assertIs(vb.partition("vendor"), t)
        self.assertIsNone(vb.partition("system"))

    def test_duplicate_partition_rejected(self):
        for second in (d_hash("boot", 1, b"\0" * 32), d_hashtree("boot", 4096, b"\0" * 32),
                       d_chain("boot", 1, KEY_B.blob())):
            with self.subTest(second=second[:8]):
                with self.assertRaisesRegex(A.AvbError, "two descriptors"):
                    A.parse_vbmeta(vbmeta([d_hash("boot", 1, b"\1" * 32), second]))

    def test_duplicate_property(self):
        same = vbmeta([d_prop("a.security_patch", "2025-10-01"), d_prop("a.security_patch", "2025-10-01")])
        self.assertEqual(A.parse_vbmeta(same).properties, {"a.security_patch": b"2025-10-01"})
        with self.assertRaisesRegex(A.AvbError, "two values"):
            A.parse_vbmeta(vbmeta([d_prop("a.fingerprint", ONYX_FP), d_prop("a.fingerprint", OLD_FP)]))

    def test_unknown_tag_rejected(self):
        with self.assertRaisesRegex(A.AvbError, "unknown descriptor tag 9"):
            A.parse_vbmeta(vbmeta([desc(9, b"12345678")]))

    def test_unsupported_algorithms_and_sizes(self):
        bad = [
            d_hash("boot", 1, b"\0" * 16, alg="md5"),
            d_hash("boot", 1, b"\0" * 31),                                  # digest length wrong for sha256
            d_hashtree("v", 4096, b"\0" * 32, alg="crc32"),
            d_hashtree("v", 4096, b"\0" * 20, alg="sha256"),                # root length wrong
            d_hashtree("v", 4097, b"\0" * 32),                              # not whole blocks
            d_hashtree("v", 4096, b"\0" * 32, block=1000),                  # not a power of two
            d_hashtree("v", 4096, b"\0" * 32, hash_block=1024),             # data != hash block size
            d_chain("", 1, KEY_B.blob()),                                   # chain without a name
            d_chain("x", 1, KEY_B.blob()[:-1]),                             # key blob size
        ]
        for d in bad:
            with self.subTest(d=d[:40]):
                with self.assertRaises(A.AvbError):
                    A.parse_vbmeta(vbmeta([d]))

    def test_names_must_be_utf8(self):
        body = struct.pack(">Q32sIIII60x", 1, b"sha256", 1, 0, 32, 0) + b"\xff" + b"\0" * 32
        with self.assertRaisesRegex(A.AvbError, "UTF-8"):
            A.parse_vbmeta(vbmeta([desc(2, body)]))

    def test_property_needs_terminating_nuls(self):
        body = struct.pack(">QQ", 1, 1) + b"kXv\0"           # key not NUL-terminated
        with self.assertRaisesRegex(A.AvbError, "NUL"):
            A.parse_vbmeta(vbmeta([desc(0, body)]))

    def test_payload_size_must_match_fields(self):
        d = bytearray(d_hash("boot", 1, b"\0" * 32))
        d[8:16] = (len(d) - 16 + 8).to_bytes(8, "big")       # claims 8 more bytes than its fields
        with self.assertRaises(A.AvbError):
            A.parse_vbmeta(vbmeta([bytes(d) + b"\0" * 8]))
        d = bytearray(d_prop("key", "value"))
        d[16:24] = (100).to_bytes(8, "big")                  # key length past the descriptor
        with self.assertRaises(A.AvbError):
            A.parse_vbmeta(vbmeta([bytes(d)]))


class Bounds(unittest.TestCase):
    def setUp(self):
        self.img = vbmeta([d_prop("k", "v"), d_hash("boot", 4, b"\0" * 32)])

    def bad(self, img, pattern=None):
        with self.assertRaisesRegex(A.AvbError, pattern or "."):
            A.parse_vbmeta(img)

    def test_short_and_magic(self):
        self.bad(b"", "shorter")
        self.bad(self.img[:255], "shorter")
        self.bad(b"AVB1" + self.img[4:], "magic")
        self.bad(self.img[:len(self.img) - 1], "claims")

    def test_versions(self):
        self.bad(put(self.img, "vmaj", 2), "libavb")
        self.bad(put(self.img, "vmin", 4), "libavb")
        self.assertTrue(A.verify_signature(A.parse_vbmeta(vbmeta([], vmin=3))))

    def test_block_sizes(self):
        self.bad(put(self.img, "auth", 320 + 8), "multiples of 64")
        self.bad(put(self.img, "aux", 1 << 40), "claims")

    def test_regions(self):
        aux = int.from_bytes(self.img[20:28], "big")
        auth = int.from_bytes(self.img[12:20], "big")
        self.bad(put(self.img, "hash_off", auth - 16), "hash")
        self.bad(put(self.img, "sig_size", auth), "signature")
        self.bad(put(self.img, "key_off", aux - 8), "public key")
        self.bad(put(self.img, "meta_size", aux + 1), "metadata")
        self.bad(put(self.img, "desc_size", aux + 64), "descriptors")
        self.bad(put(self.img, "desc_off", (1 << 64) - 8), "descriptors")
        self.bad(put(self.img, "alg", 7), "algorithm")
        self.bad(put(self.img, "hash_size", 31), ".")
        self.bad(put(self.img, "key_size", 100), "public key")

    def test_descriptor_walk(self):
        n = int.from_bytes(self.img[104:112], "big")
        self.bad(put(self.img, "desc_size", n + 8), "bytes left")          # a ragged tail
        self.bad(put(self.img, "desc_size", n - 8), "runs past")           # last descriptor cut short
        img = bytearray(self.img)
        a = aux_at(self.img)
        img[a + 8:a + 16] = (12).to_bytes(8, "big")                      # size not a multiple of 8
        self.bad(bytes(img), "multiple of 8")
        img[a + 8:a + 16] = ((1 << 64) - 8).to_bytes(8, "big")           # huge
        self.bad(bytes(img), "runs past")

    def test_release_string_terminated(self):
        b = bytearray(self.img)
        b[128:176] = b"x" * 48
        self.bad(bytes(b), "NUL")

    def test_footer(self):
        tail = b"\0" * 100 + struct.pack(">4sIIQQQ28x", b"AVBf", 1, 0, 1000, 4096, 640)
        f = A.parse_footer(tail)
        self.assertEqual((f.original_image_size, f.vbmeta_offset, f.vbmeta_size), (1000, 4096, 640))
        with self.assertRaises(A.AvbError):
            A.parse_footer(b"\0" * 64)
        with self.assertRaises(A.AvbError):
            A.parse_footer(b"\0" * 10)


class Hash(unittest.TestCase):
    def setUp(self):
        self.data = sample(3 * 4096 + 1000)
        self.salt = b"salty" * 4
        self.desc = A.parse_vbmeta(vbmeta([d_hash(
            "boot", len(self.data), hashlib.sha256(self.salt + self.data).digest(), salt=self.salt)])).partition("boot")

    def test_exact_and_padded(self):
        self.assertTrue(A.verify_hash(self.desc, self.data))
        padded = self.data + b"\0" * 5000 + b"partition tail"
        self.assertTrue(A.verify_hash(self.desc, padded))
        self.assertTrue(A.verify_hash(self.desc, A.bytes_reader(padded)))
        self.assertTrue(A.verify_hash(self.desc, flip(padded, len(self.data) + 3)))   # past the signed size

    def test_tampered_or_short(self):
        self.assertFalse(A.verify_hash(self.desc, flip(self.data, 4096 * 3 + 999)))
        self.assertFalse(A.verify_hash(self.desc, flip(self.data, 0)))
        self.assertFalse(A.verify_hash(self.desc, self.data[:-1]))

    def test_sha512_and_no_salt(self):
        d = A.parse_vbmeta(vbmeta([d_hash("dtbo", 5, hashlib.sha512(b"hello").digest(), alg="sha512")]))
        self.assertTrue(A.verify_hash(d.partition("dtbo"), b"hello world"))

    def test_empty_digest_cannot_verify(self):
        d = A.parse_vbmeta(vbmeta([d_hash("boot", 5, b"")])).partition("boot")
        self.assertFalse(A.verify_hash(d, b"hello"))

    def test_progress_and_file_reader(self):
        import tempfile
        seen = []
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "boot.img"
            p.write_bytes(self.data + b"\0" * 4096)
            with A.FileReader(p) as r:
                self.assertTrue(A.verify_hash(self.desc, r, progress=lambda a, b: seen.append((a, b))))
        self.assertEqual(seen[-1], (len(self.data), len(self.data)))


class Hashtree(unittest.TestCase):
    def image(self, data, block, alg, salt):
        """data padded to whole blocks (as avbtool pads before building the tree), then the tree, then junk."""
        data = pad_to(data, block)
        root, tree = tree_ref(data, block, alg, salt)
        d = A.parse_vbmeta(vbmeta([d_hashtree("vendor", len(data), root, salt=salt, alg=alg, block=block,
                                               tree_size=len(tree))])).partition("vendor")
        return d, data + tree + b"FEC and footer would be here"

    def test_three_blocks_and_partial(self):
        for alg in ("sha1", "sha256", "sha512", "blake2b-256"):
            with self.subTest(alg=alg):
                d, img = self.image(sample(3 * 4096 + 1000), 4096, alg, b"\x5e" * 32)
                self.assertEqual(d.image_size, 4 * 4096)
                self.assertTrue(A.verify_hashtree(d, A.bytes_reader(img)))
                self.assertTrue(A.verify_hashtree(d, img))

    def test_multi_level(self):
        # 512-byte blocks: 16 padded sha1 digests per block, so 40 blocks need two levels
        for alg, n in (("sha1", 40), ("sha256", 300)):
            with self.subTest(alg=alg):
                d, img = self.image(sample(n * 512 - 7, seed=n), 512, alg, b"pepper")
                root, tree = A.build_hashtree(d, A.bytes_reader(img))
                self.assertEqual(root, d.root_digest)
                self.assertEqual(tree, img[d.tree_offset:d.tree_offset + d.tree_size])
                self.assertGreater(len(tree), 512)
                self.assertEqual(A.hashtree_size(d.image_size, 512, hashlib.new(alg).digest_size), len(tree))
                self.assertTrue(A.verify_hashtree(d, img))

    def test_single_block(self):
        d, img = self.image(sample(4096), 4096, "sha256", b"s")
        self.assertEqual(d.tree_size, 0)
        self.assertTrue(A.verify_hashtree(d, img))

    def test_tampered_data(self):
        d, img = self.image(sample(3 * 4096 + 1000), 4096, "sha1", b"\x11" * 32)
        for at in (0, 4096 * 2 + 17, 3 * 4096 + 999):
            with self.subTest(at=at):
                self.assertFalse(A.verify_hashtree(d, flip(img, at)))
        # bytes after the signed tree (FEC, footer, partition padding) are not covered
        self.assertTrue(A.verify_hashtree(d, flip(img, len(img) - 1)))

    def test_stored_tree(self):
        d, img = self.image(sample(3 * 4096), 4096, "sha256", b"")
        bad = flip(img, d.tree_offset + 5)
        self.assertFalse(A.verify_hashtree(d, bad))
        self.assertTrue(A.verify_hashtree(d, bad, check_stored_tree=False))
        self.assertFalse(A.verify_hashtree(d, img[:d.tree_offset + 10]))
        self.assertTrue(A.verify_hashtree(d, img[:d.tree_offset], check_stored_tree=False))

    def test_short_image(self):
        d, img = self.image(sample(3 * 4096), 4096, "sha256", b"")
        self.assertFalse(A.verify_hashtree(d, img[:2 * 4096 + 5], check_stored_tree=False))

    def test_wrong_salt_or_root(self):
        data = pad_to(sample(9000), 4096)
        root, tree = tree_ref(data, 4096, "sha256", b"right")
        d = A.parse_vbmeta(vbmeta([d_hashtree("v", len(data), root, salt=b"wrong", tree_size=len(tree))]))
        self.assertFalse(A.verify_hashtree(d.partition("v"), data + tree))
        d = A.parse_vbmeta(vbmeta([d_hashtree("v", len(data), b"", salt=b"right", tree_size=len(tree))]))
        self.assertFalse(A.verify_hashtree(d.partition("v"), data + tree))


class Chain(unittest.TestCase):
    def setUp(self):
        self.child = vbmeta([d_prop("com.android.build.system.fingerprint", ONYX_FP_SYS)], key=KEY_A, alg=1,
                            rollback=1793491200)
        self.parent = A.parse_vbmeta(vbmeta([d_chain("vbmeta_system", 2, KEY_A.blob()),
                                             d_prop("com.android.build.vendor.fingerprint", ONYX_FP)],
                                            key=KEY_C, alg=2))
        self.pin = hashlib.sha256(KEY_A.blob()).hexdigest()

    def test_valid(self):
        self.assertTrue(A.verify_signature(self.parent))
        r = A.verify_chain(self.parent, self.child, {self.pin})
        self.assertTrue(r.ok, r)
        self.assertEqual((r.partition_name, r.key_sha256), ("vbmeta_system", self.pin))
        self.assertEqual(r.child.rollback_index, 1793491200)
        self.assertTrue(A.verify_chain(self.parent, self.child, [bytes.fromhex(self.pin)]).ok)
        self.assertTrue(A.verify_chain(self.parent, self.child, [self.pin.upper()], "vbmeta_system").ok)

    def test_not_pinned(self):
        r = A.verify_chain(self.parent, self.child, {"00" * 32})
        self.assertFalse(r.ok)
        self.assertTrue(r.signature_ok and r.key_matches_descriptor)
        self.assertFalse(r.key_pinned)

    def test_child_key_differs_from_descriptor(self):
        other = vbmeta([d_prop("x", "y")], key=KEY_B)
        r = A.verify_chain(self.parent, other, {self.pin, hashlib.sha256(KEY_B.blob()).hexdigest()})
        self.assertTrue(r.signature_ok)
        self.assertFalse(r.key_matches_descriptor)
        self.assertFalse(r.ok)

    def test_child_tampered_or_garbage(self):
        r = A.verify_chain(self.parent, flip(self.child, aux_at(self.child) + 40), {self.pin})
        self.assertFalse(r.signature_ok)
        self.assertFalse(r.ok)
        r = A.verify_chain(self.parent, b"not a vbmeta", {self.pin})
        self.assertFalse(r.ok)
        self.assertIn("child vbmeta", r.error)

    def test_descriptor_choice(self):
        two = A.parse_vbmeta(vbmeta([d_chain("vbmeta_system", 2, KEY_A.blob()), d_chain("vbmeta_vendor", 3,
                                                                                       KEY_B.blob())], key=KEY_C,
                                    alg=2))
        self.assertFalse(A.verify_chain(two, self.child, {self.pin}).ok)
        self.assertTrue(A.verify_chain(two, self.child, {self.pin}, "vbmeta_system").ok)
        self.assertFalse(A.verify_chain(two, self.child, {self.pin}, "vbmeta_vendor").ok)
        none = A.parse_vbmeta(vbmeta([d_prop("k", "v")]))
        self.assertIn("0 chain", A.verify_chain(none, self.child, {self.pin}).error)


class ReleaseTags(unittest.TestCase):
    def vb(self, **fps):
        return A.parse_vbmeta(vbmeta([d_prop(f"com.android.build.{p}.fingerprint", fp) for p, fp in fps.items()]
                                     + [d_prop("com.android.build.boot.security_patch", "2025-10-01")]))

    def test_agree(self):
        fps = A.release_tags([self.vb(boot=ONYX_FP, vendor=ONYX_FP), self.vb(system=ONYX_FP_SYS)])
        self.assertEqual(set(fps), {"boot", "vendor", "system"})
        self.assertEqual(fps["system"], ONYX_FP_SYS)
        r = A.tags_agree(fps)
        self.assertTrue(r.agree)
        self.assertEqual(r.tag, "2026-11-13_16-26_4.3.1-rel_1113_12291938f")

    def test_disagree(self):
        r = A.tags_agree(A.release_tags([self.vb(boot=ONYX_FP, vendor=OLD_FP)]))
        self.assertFalse(r.agree)
        self.assertEqual(r.tag, "")
        self.assertEqual(r.tags["vendor"], "2026-04-21_13-50_4.2-rel_0421_19324b3ea")

    def test_malformed_and_empty(self):
        self.assertFalse(A.tags_agree({}).agree)
        r = A.tags_agree({"boot": ONYX_FP, "vendor": "garbage"})
        self.assertFalse(r.agree)
        self.assertEqual(r.tags["vendor"], "")
        with self.assertRaises(A.AvbError):
            A.release_tag("a/b/c:11/:user/release-keys")

    def test_conflict_across_vbmetas(self):
        with self.assertRaisesRegex(A.AvbError, "two different fingerprints"):
            A.release_tags([self.vb(boot=ONYX_FP), self.vb(boot=OLD_FP)])
        self.assertEqual(A.release_tags([self.vb(boot=ONYX_FP), self.vb(boot=ONYX_FP)]), {"boot": ONYX_FP})


if __name__ == "__main__":
    unittest.main()
