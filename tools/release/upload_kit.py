#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Upload a device's installer kit next to the update feeds, where the website's download button points:
https://ota.bookedos.dev/installer/<device_id>/<version>/<device_id>-bookedos-<version>-installer.zip (and its .sha256).

    python3 -I tools/release/upload_kit.py r2:<account id>/bookedos-ota downloads/gsi/release/go7-bookedos-1.0.1/go7-bookedos-1.0.1-installer.zip

The access keys come from the macOS keychain (service bookedos-r2), as for `bookedos_release.py publish`. The zip must
match the SHA-256 in the .sha256 file beside it. An object already there is never overwritten: it is only checked.
The upload streams the file (one PUT, under R2's 5 GiB limit) and is read back by hash before it counts as done."""
import hashlib, os, re, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import bookedos_release as R  # noqa: E402

NAME = re.compile(r"^(?P<dev>[a-z0-9]+)-bookedos-(?P<ver>\d+\.\d+\.\d+)-installer\.zip$")


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    store, zpath = R.make_store(sys.argv[1]), os.path.abspath(sys.argv[2])
    m = NAME.match(os.path.basename(zpath))
    if not m:
        sys.exit(f"not a kit name: {os.path.basename(zpath)}")
    want = open(zpath + ".sha256").read().split()[0]
    got = sha256(zpath)
    if got != want:
        sys.exit(f"the zip is {got}, its .sha256 says {want}: refused")
    base = f"installer/{m['dev']}/{m['ver']}/"
    key = base + os.path.basename(zpath)
    if store.head(key) is None:
        t = time.time()
        store.put(key, zpath, "application/zip", "public, max-age=31536000, immutable", if_none_match=True)
        print(f"put {key} ({os.path.getsize(zpath):,} bytes) in {time.time() - t:.0f} s", flush=True)
    else:
        print(f"{key} already there: checking it", flush=True)
    sums = key + ".sha256"
    if store.head(sums) is None:
        store.put(sums, open(zpath + ".sha256", "rb").read(), "text/plain; charset=utf-8", "public, max-age=31536000, immutable",
                  if_none_match=True)
    held = store.digest(key)
    if held != want:
        sys.exit(f"the bucket holds {held}, expected {want}")
    print(f"OK: https://ota.bookedos.dev/{key} = {want}")


if __name__ == "__main__":
    main()
