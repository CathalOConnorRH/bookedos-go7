#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Offline Android Verified Boot (AVB 1.x) checks for firmware read off a device (BookedOS installer).

The installer proves that firmware captured from a Go 7 is genuine Onyx stock before it uses any of it. This module
does that proof with the Python standard library only, on any computer:

    parse_vbmeta(data)              a vbmeta image (header, key blob, descriptors), every bound checked
    verify_signature(vb)            the RSA signature over header + auxiliary block, as libavb checks it
    verify_hash(desc, image)        a hash descriptor (boot, dtbo, recovery) over its signed size
    verify_hashtree(desc, reader)   a hashtree descriptor (vendor, odm, system...): the dm-verity tree is rebuilt
    verify_chain(parent, child, pinned)   a chained vbmeta (vbmeta_system): signature, key equal to the
                                    parent's chain descriptor, key pinned
    release_tags(vbs), tags_agree(...)    the signed build fingerprints and whether they name one release

The formats follow AOSP's libavb (avb_vbmeta_image.h, avb_*_descriptor.h, avb_rsa.c) and avbtool. Parsing is
stricter than libavb where avbtool always writes the stricter form (exact descriptor sizes), so anything avbtool
signs parses, and anything odd is refused with AvbError rather than guessed at.

Images read off a partition are usually longer than what was signed (a partition is padded); only the signed size
is ever hashed. A reader is a callable read(offset, length) -> bytes, so a 3 GB image streams without being held
in memory; FileReader opens a file as one.

FEC data (forward error correction stored after a hashtree) is not checked: it repairs reads, it proves nothing the
root digest does not already prove.

Self-check on files (prints what verifies):

    python3 avbverify.py vbmeta.img [image folder]
"""
import dataclasses
import hashlib
import hmac
import struct
import sys
from pathlib import Path

__all__ = [
    "AvbError", "VBMeta", "HashDescriptor", "HashtreeDescriptor", "ChainPartitionDescriptor",
    "PropertyDescriptor", "KernelCmdlineDescriptor", "Footer", "ChainResult", "TagAgreement",
    "parse_vbmeta", "parse_footer", "parse_public_key", "verify_signature", "verify_hash", "verify_hashtree",
    "verify_chain", "release_tags", "release_tag", "tags_agree", "FileReader", "bytes_reader",
]

# The libavb version this module understands: images that need a newer minor version are refused, as libavb does.
LIBAVB_MAJOR = 1
LIBAVB_MINOR = 3

MAGIC = b"AVB0"
FOOTER_MAGIC = b"AVBf"
HEADER_SIZE = 256
FOOTER_SIZE = 64
RELEASE_STRING_SIZE = 48
MAX_VBMETA_SIZE = 64 * 1024          # avbtool's limit for one vbmeta struct
RSA_EXPONENT = 65537

# Header: magic, required libavb major/minor, auth block size, aux block size, algorithm, then offset/size pairs
# (hash, signature in auth; public key, key metadata, descriptors in aux), rollback index, flags, rollback index
# location, release string (48 bytes), 80 reserved bytes. All big-endian.
_HEADER = struct.Struct(">4sII QQ I QQ QQ QQ QQ QQ Q I I 48s 80x")
_FOOTER = struct.Struct(">4sII QQQ 28x")
_DESC = struct.Struct(">QQ")                                # tag, num_bytes_following
_PROPERTY = struct.Struct(">QQ QQ")                         # + key size, value size
_HASHTREE = struct.Struct(">QQ I QQQ III QQ 32s IIII 60x")  # + see HashtreeDescriptor
_HASH = struct.Struct(">QQ Q 32s IIII 60x")                 # + image size, algorithm, name/salt/digest lens, flags
_CMDLINE = struct.Struct(">QQ II")                          # + flags, cmdline length
_CHAIN = struct.Struct(">QQ IIII 60x")                      # + rollback location, name len, key len, flags
_KEY_HEADER = struct.Struct(">II")                          # key_num_bits, n0inv

TAG_PROPERTY, TAG_HASHTREE, TAG_HASH, TAG_KERNEL_CMDLINE, TAG_CHAIN_PARTITION = 0, 1, 2, 3, 4


def _pkcs1_prefix(sig_bytes, digest_info):
    """EMSA-PKCS1-v1_5 bytes before the digest: 00 01 FF..FF 00 DigestInfo."""
    hash_len = digest_info[-1]
    ff = sig_bytes - 3 - len(digest_info) - hash_len
    return b"\x00\x01" + b"\xff" * ff + b"\x00" + digest_info


_SHA256_INFO = bytes.fromhex("3031300d060960864801650304020105000420")
_SHA512_INFO = bytes.fromhex("3051300d060960864801650304020305000440")


@dataclasses.dataclass(frozen=True)
class Algorithm:
    type: int
    name: str
    hash_name: str
    hash_len: int
    sig_len: int

    @property
    def padding(self):
        info = _SHA256_INFO if self.hash_name == "sha256" else _SHA512_INFO
        return _pkcs1_prefix(self.sig_len, info)


ALGORITHMS = {a.type: a for a in (
    Algorithm(0, "NONE", "", 0, 0),
    Algorithm(1, "SHA256_RSA2048", "sha256", 32, 256),
    Algorithm(2, "SHA256_RSA4096", "sha256", 32, 512),
    Algorithm(3, "SHA256_RSA8192", "sha256", 32, 1024),
    Algorithm(4, "SHA512_RSA2048", "sha512", 64, 256),
    Algorithm(5, "SHA512_RSA4096", "sha512", 64, 512),
    Algorithm(6, "SHA512_RSA8192", "sha512", 64, 1024),
)}

# Hash descriptors: libavb hashes only with these. Hashtree descriptors: what dm-verity and avbtool take.
HASH_ALGORITHMS = {"sha256": 32, "sha512": 64}
HASHTREE_ALGORITHMS = {"sha1": 20, "sha256": 32, "sha512": 64, "blake2b-256": 32}


class AvbError(ValueError):
    """The input is not a well-formed AVB structure (or asks for something this module does not support)."""


def _need(cond, msg):
    if not cond:
        raise AvbError(msg)


def _round_up(n, m):
    return (n + m - 1) // m * m


def _round_pow2(n):
    return 1 << (n - 1).bit_length()


def _text(raw, what):
    try:
        return bytes(raw).decode("utf-8")
    except UnicodeDecodeError as e:
        raise AvbError(f"{what} is not valid UTF-8") from e


def _algo_name(field, what):
    """A NUL-padded 32-byte algorithm name."""
    name, _, rest = bytes(field).partition(b"\0")
    _need(not rest.strip(b"\0"), f"{what}: bytes after the NUL in the hash algorithm name")
    try:
        return name.decode("ascii")
    except UnicodeDecodeError as e:
        raise AvbError(f"{what}: hash algorithm name is not ASCII") from e


# ---------------------------------------------------------------------------------------------------------------
# Structures


@dataclasses.dataclass(frozen=True)
class HashDescriptor:
    partition_name: str
    image_size: int
    hash_algorithm: str
    salt: bytes
    digest: bytes
    flags: int
    tag = TAG_HASH


@dataclasses.dataclass(frozen=True)
class HashtreeDescriptor:
    partition_name: str
    dm_verity_version: int
    image_size: int
    tree_offset: int
    tree_size: int
    data_block_size: int
    hash_block_size: int
    fec_num_roots: int
    fec_offset: int
    fec_size: int
    hash_algorithm: str
    salt: bytes
    root_digest: bytes
    flags: int
    tag = TAG_HASHTREE


@dataclasses.dataclass(frozen=True)
class ChainPartitionDescriptor:
    partition_name: str
    rollback_index_location: int
    public_key: bytes
    flags: int
    tag = TAG_CHAIN_PARTITION

    @property
    def public_key_sha256(self):
        return hashlib.sha256(self.public_key).hexdigest()


@dataclasses.dataclass(frozen=True)
class PropertyDescriptor:
    key: str
    value: bytes
    tag = TAG_PROPERTY

    @property
    def text(self):
        return self.value.decode("utf-8", "replace")


@dataclasses.dataclass(frozen=True)
class KernelCmdlineDescriptor:
    flags: int
    kernel_cmdline: str
    tag = TAG_KERNEL_CMDLINE


@dataclasses.dataclass(frozen=True)
class RsaPublicKey:
    num_bits: int
    n0inv: int
    modulus: int
    rr: int


@dataclasses.dataclass(frozen=True)
class Footer:
    version_major: int
    version_minor: int
    original_image_size: int
    vbmeta_offset: int
    vbmeta_size: int


@dataclasses.dataclass(frozen=True)
class VBMeta:
    required_libavb_version_major: int
    required_libavb_version_minor: int
    authentication_data_block_size: int
    auxiliary_data_block_size: int
    algorithm_type: int
    rollback_index: int
    flags: int
    rollback_index_location: int
    release_string: str
    public_key: bytes                 # the AvbRSAPublicKeyHeader blob, empty when unsigned
    public_key_metadata: bytes
    descriptors: tuple
    stored_hash: bytes
    signature: bytes
    signed_bytes: bytes               # header + authentication block + auxiliary block, nothing after

    @property
    def algorithm(self):
        return ALGORITHMS[self.algorithm_type]

    @property
    def algorithm_name(self):
        return self.algorithm.name

    @property
    def size(self):
        return len(self.signed_bytes)

    @property
    def public_key_sha256(self):
        return hashlib.sha256(self.public_key).hexdigest()

    @property
    def public_key_sha1(self):
        """The fingerprint avbtool info_image prints."""
        return hashlib.sha1(self.public_key).hexdigest()

    def of_type(self, cls):
        return [d for d in self.descriptors if isinstance(d, cls)]

    @property
    def hash_descriptors(self):
        return self.of_type(HashDescriptor)

    @property
    def hashtree_descriptors(self):
        return self.of_type(HashtreeDescriptor)

    @property
    def chain_descriptors(self):
        return self.of_type(ChainPartitionDescriptor)

    @property
    def properties(self):
        """key -> value bytes (duplicate keys carry equal values, checked at parse)."""
        return {d.key: d.value for d in self.of_type(PropertyDescriptor)}

    def partition(self, name):
        """The hash, hashtree or chain descriptor for a partition, or None."""
        for d in self.descriptors:
            if isinstance(d, (HashDescriptor, HashtreeDescriptor, ChainPartitionDescriptor)) \
                    and d.partition_name == name:
                return d
        return None


# ---------------------------------------------------------------------------------------------------------------
# Parsing


def _within(off, size, limit, what):
    _need(off >= 0 and size >= 0 and off + size <= limit, f"{what} ({off}+{size}) runs past its block ({limit})")


def parse_public_key(blob):
    """An AvbRSAPublicKeyHeader blob: key_num_bits, n0inv, modulus, rr (= R^2 mod n), big-endian."""
    blob = bytes(blob)
    _need(len(blob) >= _KEY_HEADER.size, "public key blob shorter than its header")
    num_bits, n0inv = _KEY_HEADER.unpack_from(blob)
    _need(num_bits in (2048, 4096, 8192), f"public key size {num_bits} bits is not 2048, 4096 or 8192")
    n = num_bits // 8
    _need(len(blob) == _KEY_HEADER.size + 2 * n,
          f"public key blob is {len(blob)} bytes, a {num_bits}-bit key takes {_KEY_HEADER.size + 2 * n}")
    modulus = int.from_bytes(blob[8:8 + n], "big")
    rr = int.from_bytes(blob[8 + n:], "big")
    return RsaPublicKey(num_bits, n0inv, modulus, rr)


def _parse_descriptor(tag, body, at):
    """One descriptor; body is the full descriptor including its 16-byte header."""
    where = f"descriptor at aux+{at}"
    nbf = len(body) - _DESC.size

    def exact(fixed, var):
        expect = _round_up(fixed.size - _DESC.size + var, 8)
        _need(nbf == expect, f"{where}: size {nbf} does not match its fields ({expect})")

    if tag == TAG_PROPERTY:
        _need(len(body) >= _PROPERTY.size, f"{where}: property descriptor too short")
        _, _, klen, vlen = _PROPERTY.unpack_from(body)
        _need(klen < MAX_VBMETA_SIZE and vlen < MAX_VBMETA_SIZE, f"{where}: property sizes out of range")
        exact(_PROPERTY, klen + 1 + vlen + 1)
        o = _PROPERTY.size
        _need(body[o + klen] == 0, f"{where}: property key has no terminating NUL")
        _need(body[o + klen + 1 + vlen] == 0, f"{where}: property value has no terminating NUL")
        return PropertyDescriptor(_text(body[o:o + klen], f"{where}: property key"),
                                  bytes(body[o + klen + 1:o + klen + 1 + vlen]))

    if tag == TAG_HASHTREE:
        _need(len(body) >= _HASHTREE.size, f"{where}: hashtree descriptor too short")
        (_, _, ver, image_size, tree_offset, tree_size, dbs, hbs, fec_roots, fec_offset, fec_size, alg,
         name_len, salt_len, root_len, flags) = _HASHTREE.unpack_from(body)
        _need(max(name_len, salt_len, root_len) < MAX_VBMETA_SIZE, f"{where}: hashtree field sizes out of range")
        exact(_HASHTREE, name_len + salt_len + root_len)
        alg = _algo_name(alg, where)
        _need(alg in HASHTREE_ALGORITHMS, f"{where}: unsupported hashtree algorithm {alg!r}")
        _need(root_len in (0, HASHTREE_ALGORITHMS[alg]), f"{where}: root digest length {root_len} != {alg}")
        for bs, what in ((dbs, "data"), (hbs, "hash")):
            _need(512 <= bs <= 65536 and bs & (bs - 1) == 0, f"{where}: {what} block size {bs} unsupported")
        _need(dbs == hbs, f"{where}: data and hash block sizes differ ({dbs}, {hbs}); not supported")
        _need(image_size % dbs == 0, f"{where}: image size {image_size} is not a multiple of {dbs}")
        o = _HASHTREE.size
        name = _text(body[o:o + name_len], f"{where}: partition name")
        o += name_len
        salt = bytes(body[o:o + salt_len])
        o += salt_len
        return HashtreeDescriptor(name, ver, image_size, tree_offset, tree_size, dbs, hbs, fec_roots, fec_offset,
                                  fec_size, alg, salt, bytes(body[o:o + root_len]), flags)

    if tag == TAG_HASH:
        _need(len(body) >= _HASH.size, f"{where}: hash descriptor too short")
        _, _, image_size, alg, name_len, salt_len, digest_len, flags = _HASH.unpack_from(body)
        _need(max(name_len, salt_len, digest_len) < MAX_VBMETA_SIZE, f"{where}: hash field sizes out of range")
        exact(_HASH, name_len + salt_len + digest_len)
        alg = _algo_name(alg, where)
        _need(alg in HASH_ALGORITHMS, f"{where}: unsupported hash algorithm {alg!r}")
        _need(digest_len in (0, HASH_ALGORITHMS[alg]), f"{where}: digest length {digest_len} != {alg}")
        o = _HASH.size
        name = _text(body[o:o + name_len], f"{where}: partition name")
        o += name_len
        salt = bytes(body[o:o + salt_len])
        o += salt_len
        return HashDescriptor(name, image_size, alg, salt, bytes(body[o:o + digest_len]), flags)

    if tag == TAG_KERNEL_CMDLINE:
        _need(len(body) >= _CMDLINE.size, f"{where}: kernel cmdline descriptor too short")
        _, _, flags, clen = _CMDLINE.unpack_from(body)
        _need(clen < MAX_VBMETA_SIZE, f"{where}: kernel cmdline length out of range")
        exact(_CMDLINE, clen)
        o = _CMDLINE.size
        return KernelCmdlineDescriptor(flags, _text(body[o:o + clen], f"{where}: kernel cmdline"))

    if tag == TAG_CHAIN_PARTITION:
        _need(len(body) >= _CHAIN.size, f"{where}: chain partition descriptor too short")
        _, _, location, name_len, key_len, flags = _CHAIN.unpack_from(body)
        _need(max(name_len, key_len) < MAX_VBMETA_SIZE, f"{where}: chain field sizes out of range")
        exact(_CHAIN, name_len + key_len)
        o = _CHAIN.size
        name = _text(body[o:o + name_len], f"{where}: partition name")
        _need(name != "", f"{where}: chain partition descriptor without a partition name")
        key = bytes(body[o + name_len:o + name_len + key_len])
        parse_public_key(key)
        return ChainPartitionDescriptor(name, location, key, flags)

    raise AvbError(f"{where}: unknown descriptor tag {tag}")


def _parse_descriptors(block, at):
    out = []
    pos, end = 0, len(block)
    while pos < end:
        _need(end - pos >= _DESC.size, f"descriptor at aux+{at + pos}: {end - pos} bytes left, header needs 16")
        tag, nbf = _DESC.unpack_from(block, pos)
        _need(nbf % 8 == 0, f"descriptor at aux+{at + pos}: size {nbf} is not a multiple of 8")
        _need(nbf <= end - pos - _DESC.size, f"descriptor at aux+{at + pos}: size {nbf} runs past the descriptors")
        out.append(_parse_descriptor(tag, block[pos:pos + _DESC.size + nbf], at + pos))
        pos += _DESC.size + nbf

    names, props = {}, {}
    for d in out:
        if isinstance(d, PropertyDescriptor):
            # Onyx signs some properties twice with the same value (security_patch); two values for one key
            # would make "the" value ambiguous, so that is refused.
            _need(props.setdefault(d.key, d.value) == d.value, f"property {d.key!r} appears with two values")
        elif not isinstance(d, KernelCmdlineDescriptor):
            _need(d.partition_name not in names, f"two descriptors for partition {d.partition_name!r}")
            names[d.partition_name] = d
    return tuple(out)


def parse_vbmeta(data):
    """Parse a vbmeta image (a vbmeta partition, or the vbmeta struct a footer points at). Bytes after the signed
    size (partition padding) are ignored. Raises AvbError on anything malformed."""
    mv = memoryview(data)
    _need(len(mv) >= HEADER_SIZE, f"{len(mv)} bytes is shorter than a vbmeta header ({HEADER_SIZE})")
    (magic, vmaj, vmin, auth_size, aux_size, alg_type, hash_off, hash_size, sig_off, sig_size, key_off, key_size,
     meta_off, meta_size, desc_off, desc_size, rollback, flags, location, release) = _HEADER.unpack_from(mv)
    _need(magic == MAGIC, f"not a vbmeta image (magic {bytes(magic)!r})")
    _need(vmaj == LIBAVB_MAJOR and vmin <= LIBAVB_MINOR, f"needs libavb {vmaj}.{vmin}, this reads 1.0 to 1.3")
    _need(release[RELEASE_STRING_SIZE - 1] == 0, "release string is not NUL-terminated")
    _need(auth_size % 64 == 0 and aux_size % 64 == 0, "block sizes are not multiples of 64")
    total = HEADER_SIZE + auth_size + aux_size
    _need(total <= len(mv), f"header claims {total} bytes, only {len(mv)} given")
    _need(alg_type in ALGORITHMS, f"unknown algorithm type {alg_type}")
    _within(hash_off, hash_size, auth_size, "hash")
    _within(sig_off, sig_size, auth_size, "signature")
    _within(key_off, key_size, aux_size, "public key")
    _within(meta_off, meta_size, aux_size, "public key metadata")
    _within(desc_off, desc_size, aux_size, "descriptors")
    signed = bytes(mv[:total])
    auth = signed[HEADER_SIZE:HEADER_SIZE + auth_size]
    aux = signed[HEADER_SIZE + auth_size:]
    alg = ALGORITHMS[alg_type]
    if alg_type:
        _need(hash_size == alg.hash_len, f"stored hash is {hash_size} bytes, {alg.name} makes {alg.hash_len}")
        _need(sig_size == alg.sig_len, f"signature is {sig_size} bytes, {alg.name} makes {alg.sig_len}")
        key = parse_public_key(aux[key_off:key_off + key_size])
        _need(key.num_bits == alg.sig_len * 8, f"{key.num_bits}-bit key for {alg.name}")
    release_string = _text(bytes(release).split(b"\0", 1)[0], "release string")
    return VBMeta(
        required_libavb_version_major=vmaj, required_libavb_version_minor=vmin,
        authentication_data_block_size=auth_size, auxiliary_data_block_size=aux_size, algorithm_type=alg_type,
        rollback_index=rollback, flags=flags, rollback_index_location=location, release_string=release_string,
        public_key=aux[key_off:key_off + key_size], public_key_metadata=aux[meta_off:meta_off + meta_size],
        descriptors=_parse_descriptors(memoryview(aux)[desc_off:desc_off + desc_size], desc_off),
        stored_hash=auth[hash_off:hash_off + hash_size], signature=auth[sig_off:sig_off + sig_size],
        signed_bytes=signed)


def parse_footer(tail):
    """The AVB footer in the last 64 bytes of an image (before any partition padding). Raises AvbError."""
    tail = bytes(tail[-FOOTER_SIZE:])
    _need(len(tail) == FOOTER_SIZE, "a footer is 64 bytes")
    magic, vmaj, vmin, orig, off, size = _FOOTER.unpack(tail)
    _need(magic == FOOTER_MAGIC, "no AVB footer here")
    _need(vmaj == 1, f"footer version {vmaj}.{vmin} not understood")
    _need(0 < size <= MAX_VBMETA_SIZE, f"footer's vbmeta size {size} out of range")
    return Footer(vmaj, vmin, orig, off, size)


# ---------------------------------------------------------------------------------------------------------------
# Signature


def verify_signature(vb):
    """True when vb is signed (not NONE) and its signature verifies with its own embedded key, exactly as libavb's
    avb_vbmeta_image_verify: hash of header (256 bytes) + auxiliary block equals the stored hash, and RSA PKCS#1
    v1.5 (e = 65537) of the signature equals padding + that hash. Who owns the key is the caller's question
    (compare vb.public_key_sha256 with a pinned value)."""
    alg = vb.algorithm
    if not alg.hash_name:
        return False
    signed = vb.signed_bytes
    aux = signed[HEADER_SIZE + vb.authentication_data_block_size:]
    h = hashlib.new(alg.hash_name)
    h.update(signed[:HEADER_SIZE])
    h.update(aux)
    computed = h.digest()
    if not hmac.compare_digest(computed, vb.stored_hash):
        return False
    try:
        key = parse_public_key(vb.public_key)
    except AvbError:
        return False
    n = key.modulus
    # libavb's Montgomery exponentiation trusts n0inv and rr from the blob; a pow() over n only agrees with it
    # when both are right, so a blob whose precomputed values are off is refused (libavb would not verify it).
    if n % 2 == 0 or n.bit_length() != key.num_bits:
        return False
    if (key.n0inv * n) % (1 << 32) != (1 << 32) - 1 or key.rr != pow(2, 2 * key.num_bits, n):
        return False
    if key.num_bits != alg.sig_len * 8 or len(vb.signature) != alg.sig_len:
        return False
    s = int.from_bytes(vb.signature, "big")
    if s >= n:
        return False
    em = pow(s, RSA_EXPONENT, n).to_bytes(alg.sig_len, "big")
    return hmac.compare_digest(em, alg.padding + computed)


# ---------------------------------------------------------------------------------------------------------------
# Images

CHUNK = 1 << 20


def bytes_reader(data):
    """A read(offset, length) over bytes in memory."""
    mv = memoryview(data)
    return lambda off, n: bytes(mv[off:off + n])


class FileReader:
    """A read(offset, length) over a file; use as a context manager (or call close())."""

    def __init__(self, path):
        self.path = Path(path)
        self._f = open(self.path, "rb")
        self.size = self.path.stat().st_size

    def __call__(self, off, n):
        self._f.seek(off)
        return self._f.read(n)

    def close(self):
        self._f.close()

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.close()


def _as_reader(image):
    if callable(image):
        return image
    if isinstance(image, (bytes, bytearray, memoryview)):
        return bytes_reader(image)
    raise TypeError("image must be bytes or a read(offset, length) callable")


def verify_hash(desc, image, progress=None):
    """True when hash(salt + first desc.image_size bytes) equals the signed digest. image: bytes, or a reader.
    An image shorter than the signed size, or a descriptor without a digest, does not verify."""
    if not isinstance(desc, HashDescriptor) or not desc.digest:
        return False
    read = _as_reader(image)
    h = hashlib.new(desc.hash_algorithm)
    h.update(desc.salt)
    pos = 0
    while pos < desc.image_size:
        n = min(CHUNK, desc.image_size - pos)
        data = read(pos, n)
        if len(data) != n:
            return False
        h.update(data)
        pos += n
        if progress:
            progress(pos, desc.image_size)
    return hmac.compare_digest(h.digest(), desc.digest)


def _tree_hasher(alg, salt):
    if alg == "blake2b-256":
        h = hashlib.blake2b(digest_size=32)
    else:
        h = hashlib.new(alg)
    h.update(salt)
    return h


def hashtree_size(image_size, block_size, digest_size):
    """The size of the stored tree avbtool lays out for an image (levels padded to whole blocks)."""
    step = _round_pow2(digest_size)
    total, size = 0, image_size
    while size > block_size:
        size = _round_up(-(-size // block_size) * step, block_size)
        total += size
    return total


def build_hashtree(desc, reader, progress=None):
    """Rebuild the dm-verity tree for a hashtree descriptor as avbtool's generate_hash_tree lays it out: every
    digest padded with zeros to a power of two, every level padded with zeros to whole blocks, the level nearest
    the root stored first. Returns (root_digest, tree_bytes), or None when the reader runs short."""
    bs = desc.data_block_size
    base = _tree_hasher(desc.hash_algorithm, desc.salt)
    pad = b"\0" * (_round_pow2(base.digest_size) - base.digest_size)
    size = desc.image_size
    if size == bs:
        data = reader(0, bs)
        if len(data) != bs:
            return None
        h = base.copy()
        h.update(data)
        return h.digest(), b""

    def hash_blocks(buf, out):
        view = memoryview(buf)
        for i in range(0, len(view), bs):
            h = base.copy()
            h.update(view[i:i + bs])
            out += h.digest()
            out += pad

    def pad_level(out):
        out += b"\0" * (_round_up(len(out), bs) - len(out))
        return out

    level = bytearray()
    step = CHUNK // bs * bs
    pos = 0
    while pos < size:
        n = min(step, size - pos)
        data = reader(pos, n)
        if len(data) != n:
            return None
        hash_blocks(data, level)
        pos += n
        if progress:
            progress(pos, size)
    levels = [pad_level(level)]
    while len(levels[-1]) > bs:
        out = bytearray()
        hash_blocks(levels[-1], out)
        levels.append(pad_level(out))
    h = base.copy()
    h.update(levels[-1])
    return h.digest(), b"".join(reversed(levels))


def verify_hashtree(desc, reader, check_stored_tree=True, progress=None):
    """True when the root of the Merkle tree rebuilt over desc.image_size bytes equals the signed root digest.
    With check_stored_tree (the default) the tree stored in the image at desc.tree_offset must also equal the
    rebuilt one byte for byte, since dm-verity reads that copy on the device. reader: read(offset, length) -> bytes
    (or bytes in memory)."""
    if not isinstance(desc, HashtreeDescriptor) or not desc.root_digest or desc.image_size == 0:
        return False
    reader = _as_reader(reader)
    built = build_hashtree(desc, reader, progress)
    if built is None:
        return False
    root, tree = built
    if not hmac.compare_digest(root, desc.root_digest):
        return False
    if check_stored_tree:
        if len(tree) != desc.tree_size:
            return False
        stored = reader(desc.tree_offset, desc.tree_size)
        if not hmac.compare_digest(bytes(stored), tree):
            return False
    return True


# ---------------------------------------------------------------------------------------------------------------
# Chains and release tags


@dataclasses.dataclass(frozen=True)
class ChainResult:
    partition_name: str
    child: object                 # the parsed child VBMeta, or None when it did not parse
    signature_ok: bool
    key_matches_descriptor: bool
    key_pinned: bool
    key_sha256: str
    error: str = ""

    @property
    def ok(self):
        return self.signature_ok and self.key_matches_descriptor and self.key_pinned and not self.error


def _norm_pins(pins):
    out = set()
    for p in pins:
        out.add(p.hex() if isinstance(p, (bytes, bytearray)) else str(p).strip().lower())
    return out


def verify_chain(parent, child_vbmeta_bytes, pinned_key_sha256s, partition_name=None):
    """A chained vbmeta (vbmeta_system): its own signature verifies, its key blob is byte-equal to the key in the
    parent's chain partition descriptor, and that blob's SHA-256 is one of the pinned values (hex strings or raw
    bytes). The parent's own signature and pin are the caller's to check. partition_name picks the chain
    descriptor when the parent has more than one."""
    chains = parent.chain_descriptors
    if partition_name is not None:
        chains = [c for c in chains if c.partition_name == partition_name]
    if len(chains) != 1:
        which = partition_name or "any partition"
        return ChainResult(partition_name or "", None, False, False, False, "",
                           f"parent has {len(chains)} chain descriptors for {which}")
    chain = chains[0]
    try:
        child = parse_vbmeta(child_vbmeta_bytes)
    except AvbError as e:
        return ChainResult(chain.partition_name, None, False, False, False, "", f"child vbmeta: {e}")
    sha = child.public_key_sha256
    return ChainResult(
        partition_name=chain.partition_name, child=child, signature_ok=verify_signature(child),
        key_matches_descriptor=hmac.compare_digest(child.public_key, chain.public_key),
        key_pinned=sha in _norm_pins(pinned_key_sha256s), key_sha256=sha)


FINGERPRINT_PREFIX = "com.android.build."
FINGERPRINT_SUFFIX = ".fingerprint"


def release_tags(vb_list):
    """partition -> signed build fingerprint, from properties com.android.build.<partition>.fingerprint across the
    given vbmetas. A partition fingerprinted twice with different values raises AvbError."""
    out = {}
    for vb in vb_list:
        for d in vb.of_type(PropertyDescriptor):
            k = d.key
            if k.startswith(FINGERPRINT_PREFIX) and k.endswith(FINGERPRINT_SUFFIX):
                part = k[len(FINGERPRINT_PREFIX):-len(FINGERPRINT_SUFFIX)]
                if not part:
                    continue
                fp = _text(d.value, f"fingerprint of {part}")
                _need(out.setdefault(part, fp) == fp, f"partition {part!r} has two different fingerprints")
    return out


def release_tag(fingerprint):
    """The build id of a fingerprint brand/product/device:release/ID/incremental:type/tags, which on Onyx builds is
    the release tag, e.g. 2026-11-13_16-26_4.3.1-rel_1113_12291938f. Raises AvbError when malformed."""
    parts = fingerprint.split(":")
    _need(len(parts) == 3, f"fingerprint {fingerprint!r} is not brand/product/device:release/id/inc:type/tags")
    mid = parts[1].split("/")
    _need(len(mid) == 3 and mid[1], f"fingerprint {fingerprint!r} has no build id")
    return mid[1]


@dataclasses.dataclass(frozen=True)
class TagAgreement:
    agree: bool
    tag: str              # the one tag when they agree, else ""
    tags: dict            # partition -> tag ("" when the fingerprint is malformed)


def tags_agree(fingerprints):
    """Whether every fingerprint (partition -> fingerprint, as release_tags returns) names one release tag. No
    fingerprints, or a malformed one, never agrees."""
    tags = {}
    for part, fp in fingerprints.items():
        try:
            tags[part] = release_tag(fp)
        except AvbError:
            tags[part] = ""
    distinct = set(tags.values())
    agree = len(distinct) == 1 and "" not in distinct
    return TagAgreement(agree, next(iter(distinct)) if agree else "", tags)


# ---------------------------------------------------------------------------------------------------------------


def _main(argv):
    if not argv or argv[0] in ("-h", "--help"):
        print(__doc__.strip().splitlines()[-1].strip())
        return 2
    vb = parse_vbmeta(Path(argv[0]).read_bytes())
    folder = Path(argv[1]) if len(argv) > 1 else Path(argv[0]).parent
    print(f"{vb.algorithm_name} signature {'OK' if verify_signature(vb) else 'BAD'}; key sha256 "
          f"{vb.public_key_sha256}")
    bad = 0
    for d in vb.descriptors:
        if isinstance(d, (HashDescriptor, HashtreeDescriptor)):
            img = folder / f"{d.partition_name}.img"
            if not img.exists():
                print(f"{d.partition_name}: no {img}")
                continue
            with FileReader(img) as r:
                ok = verify_hash(d, r) if isinstance(d, HashDescriptor) else verify_hashtree(d, r)
            bad += not ok
            print(f"{d.partition_name}: {'OK' if ok else 'BAD'}")
        elif isinstance(d, ChainPartitionDescriptor):
            print(f"chain {d.partition_name}: key sha256 {d.public_key_sha256}")
    agreement = tags_agree(release_tags([vb]))
    print(f"release tag: {agreement.tag or 'disagree ' + str(agreement.tags)}")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(_main(sys.argv[1:]))
