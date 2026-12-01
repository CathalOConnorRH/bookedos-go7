#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Upload the updates page (web/ota, built to web/ota/dist/app) into the update bucket beside the feeds, so it is served
at https://ota.bookedos.dev/app/ (and at / through the zone's "ota front page" rewrite rule, 2026-11-29).

    cd web/ota && npm run build && cd ../.. && python3 -I tools/release/upload_ota_page.py r2:<account id>/bookedos-ota

The access keys come from the macOS keychain (service bookedos-r2), as for `bookedos_release.py publish`. The page's
own files only: app/index.html is never cached (it names the current hashed bundle), the hashed assets are immutable.
Files the new build no longer has stay in the bucket (harmless: nothing names them)."""
import mimetypes, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import bookedos_release as R  # noqa: E402

DIST = os.path.join(HERE, "..", "..", "web", "ota", "dist", "app")
TYPES = {".html": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8",
         ".png": "image/png", ".svg": "image/svg+xml", ".ico": "image/x-icon", ".json": "application/json"}


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    store = R.make_store(sys.argv[1])
    root = os.path.abspath(DIST)
    if not os.path.isfile(os.path.join(root, "index.html")):
        sys.exit(f"{root}/index.html missing: build the page first (cd web/ota && npm run build)")
    files = sorted(os.path.relpath(os.path.join(d, f), root) for d, _, fs in os.walk(root) for f in fs if not f.startswith("."))
    # assets first, the page last: the page never names a file that is not up yet
    files.sort(key=lambda p: p == "index.html")
    for rel in files:
        key = "app/" + rel.replace(os.sep, "/")
        ext = os.path.splitext(rel)[1].lower()
        ctype = TYPES.get(ext) or mimetypes.guess_type(rel)[0] or "application/octet-stream"
        cache = "no-cache" if rel == "index.html" else "public, max-age=31536000, immutable" if rel.startswith("assets/") else "public, max-age=3600"
        data = open(os.path.join(root, rel), "rb").read()
        store.put(key, data, ctype, cache)
        print(f"  put {key} ({len(data):,} bytes, {ctype})")
    print(f"updates page: {len(files)} files in the bucket under app/")


if __name__ == "__main__":
    main()
