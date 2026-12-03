# SPDX-License-Identifier: AGPL-3.0-only
"""Signed device profiles (AGREED.md): data only, no code. A profile lists the exact partition layout, the five
install classes, the pinned AVB keys and the qualified identities (the firmware sets BookedOS has been proven on).

Envelope (JSON): {"profile": "<the profile JSON as a string>", "key": "<sha256 of the signer's DER public key>",
                  "signature": "<base64 DER ECDSA P-256 / SHA-256 signature over the UTF-8 profile string>"}
The signature is verified in pure Python (no openssl on Windows). Public kits pin only the public profile keys; the
maintainer key verifies only in a maintainer run bound to the maintainer's unit.
"""
import base64
import hashlib
import json

# P-256 (secp256r1)
_P = 0xFFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF
_A = _P - 3
_B = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B
_N = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
_G = (0x6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296,
      0x4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5)

PROFILE_SCHEMA = 1


class ProfileError(Exception):
    pass


def _add(p, q):
    if p is None:
        return q
    if q is None:
        return p
    if p[0] == q[0]:
        if (p[1] + q[1]) % _P == 0:
            return None
        lam = (3 * p[0] * p[0] + _A) * pow(2 * p[1], -1, _P) % _P
    else:
        lam = (q[1] - p[1]) * pow(q[0] - p[0], -1, _P) % _P
    x = (lam * lam - p[0] - q[0]) % _P
    return x, (lam * (p[0] - x) - p[1]) % _P


def _mul(k, p):
    r = None
    while k:
        if k & 1:
            r = _add(r, p)
        p = _add(p, p)
        k >>= 1
    return r


def _on_curve(pt):
    x, y = pt
    return 0 <= x < _P and 0 <= y < _P and (y * y - (x * x * x + _A * x + _B)) % _P == 0


def _der_len(b, i):
    n = b[i]
    i += 1
    if n & 0x80:
        k = n & 0x7F
        if k == 0 or k > 2:
            raise ProfileError("bad DER length")
        n = int.from_bytes(b[i:i + k], "big")
        i += k
    return n, i


def _der_int(b, i):
    if b[i] != 0x02:
        raise ProfileError("bad DER integer")
    n, i = _der_len(b, i + 1)
    return int.from_bytes(b[i:i + n], "big"), i + n


def parse_sig(der: bytes):
    if not der or der[0] != 0x30:
        raise ProfileError("signature is not a DER sequence")
    n, i = _der_len(der, 1)
    if i + n != len(der):
        raise ProfileError("signature has trailing bytes")
    r, i = _der_int(der, i)
    s, i = _der_int(der, i)
    if i != len(der):
        raise ProfileError("signature has extra fields")
    return r, s


def parse_pubkey(der: bytes):
    """SubjectPublicKeyInfo for id-ecPublicKey / prime256v1 with an uncompressed point."""
    ec_oid = bytes.fromhex("06072a8648ce3d0201")
    p256_oid = bytes.fromhex("06082a8648ce3d030107")
    if ec_oid not in der or p256_oid not in der:
        raise ProfileError("public key is not P-256")
    k = der.rfind(b"\x03\x42\x00\x04")
    if k < 0 or k + 4 + 64 != len(der):
        raise ProfileError("public key is not an uncompressed P-256 point")
    pt = (int.from_bytes(der[k + 4:k + 36], "big"), int.from_bytes(der[k + 36:k + 68], "big"))
    if not _on_curve(pt):
        raise ProfileError("public key point is not on the curve")
    return pt


def verify(data: bytes, sig_der: bytes, pub_der: bytes) -> bool:
    try:
        r, s = parse_sig(sig_der)
        q = parse_pubkey(pub_der)
    except (ProfileError, IndexError):
        return False
    if not (1 <= r < _N and 1 <= s < _N):
        return False
    e = int.from_bytes(hashlib.sha256(data).digest(), "big")
    w = pow(s, -1, _N)
    pt = _add(_mul(e * w % _N, _G), _mul(r * w % _N, q))
    return pt is not None and pt[0] % _N == r


def key_id(pub_der: bytes) -> str:
    return hashlib.sha256(pub_der).hexdigest()


def load(envelope_bytes: bytes, public_keys: dict, maintainer_keys: dict = None, unit: dict = None) -> dict:
    """public_keys / maintainer_keys: {key id: DER public key}. A maintainer-signed profile is accepted only when
    maintainer_keys is given (never in a public run) and the profile's "bound_unit" equals `unit`."""
    try:
        env = json.loads(envelope_bytes)
        text, kid, sig = env["profile"], env["key"], base64.b64decode(env["signature"], validate=True)
    except (ValueError, KeyError, TypeError) as e:
        raise ProfileError(f"profile envelope unreadable: {e}")
    maintainer = False
    if kid in public_keys:
        pub = public_keys[kid]
    elif maintainer_keys and kid in maintainer_keys:
        pub, maintainer = maintainer_keys[kid], True
    else:
        raise ProfileError("profile signed by a key this installer does not trust")
    if key_id(pub) != kid:
        raise ProfileError("pinned key does not match its id")
    if not verify(text.encode("utf-8"), sig, pub):
        raise ProfileError("profile signature does not verify")
    prof = json.loads(text)
    if prof.get("schema") != PROFILE_SCHEMA:
        raise ProfileError(f"profile schema {prof.get('schema')} not supported by this installer")
    if maintainer:
        bound = prof.get("bound_unit")
        if not bound or not unit or any(unit.get(k) != v for k, v in bound.items()):
            raise ProfileError("maintainer profile is not bound to this unit")
    elif prof.get("bound_unit"):
        raise ProfileError("a unit-bound profile is signed with a public key")
    prof["_maintainer"] = maintainer
    for need in ("device", "revision", "layout", "classes", "avb_keys", "identities"):
        if need not in prof:
            raise ProfileError(f"profile lacks {need}")
    return prof


def identity_digest(retained: dict, vendor_sha: str, odm_sha: str, key_shas: list, suffix: str, panel: str,
                    payload: str, transform: str) -> str:
    """The qualified identity (AGREED.md, Admission 7) as one SHA-256 over a canonical encoding."""
    canon = json.dumps({"retained": dict(sorted(retained.items())), "vendor": vendor_sha, "odm": odm_sha,
                        "keys": sorted(key_shas), "suffix": suffix, "panel": panel, "payload": payload,
                        "transform": transform}, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(canon.encode()).hexdigest()


def find_identity(prof: dict, digest: str):
    for ident in prof["identities"]:
        if ident.get("identity") == digest:
            return ident
    return None
