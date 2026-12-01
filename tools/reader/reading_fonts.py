#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Reader's bundled Merriweather and Source Serif 4: the upstream releases, unmodified, pinned by SHA-256.

    python3 -I tools/reader/reading_fonts.py --check    # the files in the app are the pinned upstream bytes
    python3 -I tools/reader/reading_fonts.py --fetch    # download them again (each checked against its pin)

Merriweather (Sorkin Type, SIL OFL 1.1 with Reserved Font Name "Merriweather"): the static TTFs and OFL.txt of the
upstream repository Google Fonts builds from, github.com/SorkinType/Merriweather, commit 6e3263d6 (2023-06-22,
"bump version and regenerate fonts", version 2.100).
Source Serif 4 (Adobe, SIL OFL 1.1 with Reserved Font Name "Source"): the 4.005R release's desktop TTFs and its
LICENSE.md, github.com/adobe-fonts/source-serif/releases/tag/4.005R. Adobe names its italics -It and -BoldIt; the
app reads -Italic and -BoldItalic, so only the file names change, never a byte (an unmodified font keeps its name).
Each licence text ships beside the fonts as OFL-merriweather.txt and OFL-sourceserif4.txt.
"""
import hashlib, io, os, sys, urllib.request, zipfile

BASE = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
DEST = os.path.join(BASE, "apps", "reader", "app", "src", "main", "assets", "fonts", "reading")
MW = "https://raw.githubusercontent.com/SorkinType/Merriweather/6e3263d6241aeb747ebfcdd4af3ff8bd1013bb49"
SS_ZIP = "https://github.com/adobe-fonts/source-serif/releases/download/4.005R/source-serif-4.005_Desktop.zip"
SS_ZIP_SHA = "549fdb8f9a682bd06944298621404969f6de77c2e422ff3b8244a1dcd6a0c425"
SS = "source-serif-4.005_Desktop"
# file in the app: (where it comes from, member of the zip or None, sha256)
PINS = {
    "Merriweather-Regular.ttf": (f"{MW}/fonts/ttf/Merriweather-Regular.ttf", None, "10ec10d1f7a9b5f0eb1a964e06348ce20587d478c661ea36728cce7b57f3de1c"),
    "Merriweather-Bold.ttf": (f"{MW}/fonts/ttf/Merriweather-Bold.ttf", None, "a2fa4f57946c62036f79d9e8b4b642515001d65af1e6a98afc0b94bf669e3f11"),
    "Merriweather-Italic.ttf": (f"{MW}/fonts/ttf/Merriweather-Italic.ttf", None, "1f73096441117e56bd867a437188e98bcf8ae7dcc7f676980da2ed2b6b51554d"),
    "Merriweather-BoldItalic.ttf": (f"{MW}/fonts/ttf/Merriweather-BoldItalic.ttf", None, "f9bf9c32fc1297711b7d309cee9c9ba10ebb00148f4ceda21760f4b1b7e3e8ef"),
    "OFL-merriweather.txt": (f"{MW}/OFL.txt", None, "a7ba785ad99b6eae0444ab89910e512d4af9865937fddbcb5c72c4f59f55d6ad"),
    "SourceSerif4-Regular.ttf": (SS_ZIP, f"{SS}/TTF/SourceSerif4-Regular.ttf", "e5a4ee6a3d87bb9024796be390c6771e2a0eb1883dae25effaf57ca01668e24b"),
    "SourceSerif4-Bold.ttf": (SS_ZIP, f"{SS}/TTF/SourceSerif4-Bold.ttf", "7cf4f4e1ad74f45058d5bc61716b82560442fbdcd9d3654d2dea96bf6c683d86"),
    "SourceSerif4-Italic.ttf": (SS_ZIP, f"{SS}/TTF/SourceSerif4-It.ttf", "9d2950a8f1da66e21502c35d646a1d2148e79f9ea43fd2158cf02f5232e7f430"),
    "SourceSerif4-BoldItalic.ttf": (SS_ZIP, f"{SS}/TTF/SourceSerif4-BoldIt.ttf", "7b215b37f8873f5579f3f8d2ded3ca7c588e2f435cd996605ebfc5befe2cd5eb"),
    "OFL-sourceserif4.txt": (SS_ZIP, f"{SS}/LICENSE.md", "75784a295293a8992f5a8d99210566e0064a012e6dab6731305e3787f15896c7"),
}


def sha(b):
    return hashlib.sha256(b).hexdigest()


def get(url):
    with urllib.request.urlopen(url, timeout=120) as r:
        return r.read()


def check():
    bad = 0
    for name, (_url, _member, want) in PINS.items():
        p = os.path.join(DEST, name)
        have = sha(open(p, "rb").read()) if os.path.exists(p) else "missing"
        if have != want:
            print(f"!! {name}: {have[:16]}, the pin is {want[:16]}"); bad += 1
    print(f"{len(PINS) - bad} of {len(PINS)} files are the pinned upstream bytes")
    return bad == 0


def fetch():
    zipdata = get(SS_ZIP)
    if sha(zipdata) != SS_ZIP_SHA:
        sys.exit(f"!! {SS_ZIP} is not the pinned release ({sha(zipdata)[:16]})")
    z = zipfile.ZipFile(io.BytesIO(zipdata))
    for name, (url, member, want) in PINS.items():
        data = z.read(member) if member else get(url)
        if sha(data) != want:
            sys.exit(f"!! {name} from {url} is not the pinned file ({sha(data)[:16]}); nothing more written")
        with open(os.path.join(DEST, name), "wb") as f:
            f.write(data)
        print(f"{name}: {len(data):,} bytes, pin ok")


if __name__ == "__main__":
    if sys.argv[1:] == ["--fetch"]:
        fetch()
    elif sys.argv[1:] == ["--check"]:
        sys.exit(0 if check() else 1)
    else:
        sys.exit(__doc__)
