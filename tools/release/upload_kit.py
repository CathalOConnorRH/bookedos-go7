#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Upload a device's installer kit next to the update feeds, where the website's download button points:
https://ota.bookedos.dev/installer/<device_id>/<version>/<installer version>/<device_id>-bookedos-<version>-installer.zip
(and its .sha256). The installer version (bookedos.py VERSION inside the zip) is in the path because objects there are
immutable and cached for a year: a fixed installer for the same image goes up beside the old one, never over it.
(Kits before installer 3.3 sit one level up, without it.)

    python3 -I tools/release/upload_kit.py r2:<account id>/bookedos-ota downloads/gsi/release/go7-bookedos-1.0.1/go7-bookedos-1.0.1-installer.zip

With --unlisted the kit goes one folder deeper, under 32 random characters: no page links there (the website hands the
address to a person who presses its download button, bookedos-website functions/api/kit.ts), so programs that collect
links do not find the file. The address is printed once here; it is the secret KIT_GO7 of the website.

The access keys come from the macOS keychain (service bookedos-r2), as for `bookedos_release.py publish`. The zip must
match the SHA-256 in the .sha256 file beside it. An object already there is never overwritten: it is only checked.
The upload streams the file (one PUT, under R2's 5 GiB limit) and is read back by hash before it counts as done."""
import hashlib, os, re, sys, time, zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import bookedos_release as R  # noqa: E402

# the kit, or a small update zip of only the files changed since the previous installer version (unzipped over an
# existing kit folder; it carries installer-files/bookedos.py, so its version is read the same way)
NAME = re.compile(r"^(?P<dev>[a-z0-9]+)-bookedos-(?P<ver>\d+\.\d+\.\d+)-installer(?:-update)?\.zip$")


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def kit_version(zpath):
    """The installer version the kit carries: VERSION in its installer-files/bookedos.py."""
    with zipfile.ZipFile(zpath) as z:
        names = [n for n in z.namelist() if ("/" + n).endswith("/installer-files/bookedos.py")]
        if len(names) != 1:
            sys.exit("the zip has no single installer-files/bookedos.py: refused")
        m = re.search(r'^VERSION = "(\d+\.\d+)"$', z.read(names[0]).decode(), re.M)
    if not m:
        sys.exit("no VERSION in the kit's bookedos.py: refused")
    return m[1]


def main():
    unlisted = "--unlisted" in sys.argv
    args = [a for a in sys.argv[1:] if a != "--unlisted"]
    if len(args) != 2:
        sys.exit(__doc__)
    store, zpath = R.make_store(args[0]), os.path.abspath(args[1])
    m = NAME.match(os.path.basename(zpath))
    if not m:
        sys.exit(f"not a kit name: {os.path.basename(zpath)}")
    want = open(zpath + ".sha256").read().split()[0]
    got = sha256(zpath)
    if got != want:
        sys.exit(f"the zip is {got}, its .sha256 says {want}: refused")
    base = f"installer/{m['dev']}/{m['ver']}/{kit_version(zpath)}/"
    if unlisted:
        base += os.urandom(16).hex() + "/"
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
