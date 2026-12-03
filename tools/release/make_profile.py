#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Make the installer's signed firmware profile (the any-firmware design, Admission 7).

Each qualified firmware is one identity: the components the installer's admission recorded on a tablet running it
(logs/firmware-identity-*.json, or the "components" of a dev run's plan.json), the payload this kit carries, and the
vendor transform qualified for it. The profile is signed with a P-256 key (openssl); the installer trusts the key ids
it pins.

    python3 -I tools/release/make_profile.py --payload bookedos-installer/payload/bookedos-image/manifest.json \
        --layout backups/<a whole-device capture>/manifest.json \
        --identity "Onyx 4.3.1 (2026-11-13), slot B=downloads/fw-4.3.1/identity-components-431b.json" \
        --identity "Onyx 4.2 (2026-04-21), slot A=<components>.json@<blockpatch>.json" \
        --key <private key PEM> [--bound-unit 214:<storage serial>] --out bookedos-installer/payload/bookedos-image/go7-profile.json

--bound-unit makes a maintainer profile: accepted only by an installer started with maintainer keys, and only on that
unit (the candidate profile for qualifying a new firmware on the maintainer's own tablet).
"""
import argparse
import base64
import json
import subprocess
import sys
import tempfile
from pathlib import Path

BASE = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(BASE / "bookedos-installer"))
import admit  # noqa: E402
import devprofile  # noqa: E402

AVB_KEYS = {"vbmeta": ["7728e30f50bfa5cea165f473175a08803f6a8346642b5aa10913e9d9e6defef6"],          # gitleaks:allow (digest of a public AVB key)
            "vbmeta_system": ["22de3994532196f61c039e90260d78a93a4c57362c7e789be928036e80b77c8c"]}   # gitleaks:allow (digest of a public AVB key)


def openssl(*args, data=None):
    r = subprocess.run(["openssl", *args], input=data, capture_output=True)
    if r.returncode:
        sys.exit("!! openssl " + " ".join(args) + ": " + r.stderr.decode(errors="replace"))
    return r.stdout


def public_der(key_pem: Path) -> bytes:
    return openssl("pkey", "-in", str(key_pem), "-pubout", "-outform", "DER")


def sign(text: str, key_pem: Path) -> dict:
    pub = public_der(key_pem)
    sig = openssl("dgst", "-sha256", "-sign", str(key_pem), data=text.encode())
    kid = devprofile.key_id(pub)
    env = {"profile": text, "key": kid, "signature": base64.b64encode(sig).decode()}
    # the installer's own verifier must accept it
    bound = json.loads(text).get("bound_unit")
    if bound:
        devprofile.load(json.dumps(env).encode(), {}, {kid: pub}, unit=bound)
    else:
        devprofile.load(json.dumps(env).encode(), {kid: pub})
    return env


def identity(spec: str, payload_id: str) -> dict:
    name, _, files = spec.partition("=")
    comp_file, _, patch_file = files.partition("@")
    c = json.loads(Path(comp_file).read_text())
    c = c.get("components", c)
    transform = json.loads(Path(patch_file).read_text()) if patch_file else "none"
    digest = devprofile.identity_digest(c["retained"], c["vendor"], c["odm"], c["keys"], c["suffix"], c["panel"],
                                        payload_id, transform)
    return {"name": name.strip(), "suffix": c["suffix"], "identity": digest, "transform": transform}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--payload", required=True)
    ap.add_argument("--layout", required=True, help="a whole-device capture's manifest.json (its gpt and disk_bytes)")
    ap.add_argument("--identity", action="append", required=True, help='"name=components.json[@blockpatch.json]"')
    ap.add_argument("--key", required=True, help="the profile signing key (PEM, P-256)")
    ap.add_argument("--bound-unit", help="a maintainer profile for this unit only (emmc id, as manufacturer:serial)")
    ap.add_argument("--revision", type=int, default=1)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    pay = json.loads(Path(a.payload).read_text())
    if pay.get("layout") != "any":
        sys.exit("!! the payload is not the any-firmware layout")
    cap = json.loads(Path(a.layout).read_text())
    prof = {"schema": devprofile.PROFILE_SCHEMA, "device": "go7", "revision": a.revision, "payload": pay["payload_id"],
            "layout": {"disk_bytes": cap["disk_bytes"],
                       "partitions": {n: [e["offset"], e["size"]] for n, e in sorted(cap["gpt"].items())}},
            "classes": admit.GO7_CLASSES, "avb_keys": AVB_KEYS, "misc_harmless": ["bootonce-bootloader"],
            "vab_idle": [[2, "none"]], "panel_class": "waveform:d98557e8",
            "identities": [identity(s, pay["payload_id"]) for s in a.identity]}
    if a.bound_unit:
        prof["bound_unit"] = {"emmc": a.bound_unit}
    text = json.dumps(prof, sort_keys=True, indent=1)
    env = sign(text, Path(a.key))
    Path(a.out).write_text(json.dumps(env, indent=1) + "\n")
    print(f"profile: {len(prof['identities'])} identities for {pay['payload_id']}, key {env['key'][:16]}"
          + (f", bound to {a.bound_unit}" if a.bound_unit else "") + f" -> {a.out}")


if __name__ == "__main__":
    main()
