#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""The reader's large EPUB 3 test book, made here so that no third-party book is needed in the tests.

    python3 -I tools/reader/make_test_epub.py            # writes apps/reader/testdocs/harbour.epub
    python3 -I tools/reader/make_test_epub.py --check    # the file in the tree is what this script makes

"The Quiet Harbour" is text made up by this script from a fixed word list and a fixed seed, so the same bytes come
out every time; it is dedicated to the public domain (CC0 1.0), as is the file. It has what the tests used the 24 MB
Gutenberg book for: EPUB 3 package and nav contents (61 entries: the title, then Chapter I. to Chapter LX.), a cover
image and its SVG wrapper page, nine spine items (cover, title and chapters in six parts, colophon), an illustration
on every chapter heading (60 small PNGs), a text drop capital ("I" + "T is a rule of the harbour ...", chapter I)
and a picture drop capital with alt text ("W" + "HEN the boats came home ...", chapter XI), the publisher's styles
in three stylesheets, and about 110,000 words, so it lays out to several hundred pages.
"""
import hashlib, os, random, struct, sys, zipfile, zlib

BASE = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT = os.path.join(BASE, "apps", "reader", "testdocs", "harbour.epub")
TITLE, AUTHOR = "The Quiet Harbour", "BookedOS Sample Text"
CHAPTERS, PER_PART = 60, 10
WORDS = ("the harbour keeper lantern boat tide shore evening morning harbour wall stone rope sail mast oar net "
         "fisher village road hill cottage window door kettle bread letter friend sister brother mother father "
         "quiet slow bright grey green small old long early late warm cold wind rain fog salt light dark gull "
         "walked waited counted carried watched listened answered remembered mended painted opened closed "
         "said asked thought knew hoped found kept left brought sent wrote read laughed smiled sighed").split()
ROMAN = [(50, "L"), (40, "XL"), (10, "X"), (9, "IX"), (5, "V"), (4, "IV"), (1, "I")]
FIXED = (1980, 1, 1, 0, 0, 0)


def roman(n):
    out = ""
    for v, s in ROMAN:
        while n >= v:
            out += s; n -= v
    return out


def png(w, h, seed):
    """a small greyscale picture (stripes and a frame), a real PNG of a few hundred bytes"""
    rows = b""
    for y in range(h):
        row = bytes((0 if x in (0, w - 1) or y in (0, h - 1) else (((x + seed) // 4 + y // 3) % 4) * 60 + 40) for x in range(w))
        rows += b"\0" + row
    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 0, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b""))


def paragraphs(rng, n):
    out = []
    for _ in range(n):
        sents = []
        for _ in range(rng.randint(3, 7)):
            words = [rng.choice(WORDS) for _ in range(rng.randint(8, 18))]
            sents.append(" ".join(words).capitalize() + ".")
        out.append(" ".join(sents))
    return out


def xhtml(title, body, css=("0.css", "1.css")):
    links = "".join(f'<link href="{c}" rel="stylesheet" type="text/css"/>' for c in css)
    return ('<?xml version="1.0" encoding="utf-8"?>\n<html xmlns="http://www.w3.org/1999/xhtml" '
            f'xmlns:epub="http://www.idpf.org/2007/ops" lang="en"><head><title>{title}</title>{links}</head>\n'
            f'<body>\n{body}\n</body></html>\n').encode()


def build():
    rng = random.Random(20261119)
    files = {"OEBPS/0.css": b"body { margin: 0 2%; } p { text-indent: 1.2em; margin: 0; } .nind { text-indent: 0; }\n",
             "OEBPS/1.css": b".letra { font-size: 250%; float: left; margin-top: -1% }\n.figcenter { text-align: center; }\n",
             "OEBPS/2.css": b"h1, h2 { text-align: center; font-weight: normal; } .colophon { font-size: 80%; }\n"}
    files["OEBPS/images/cover.png"] = png(120, 160, 7)
    files["OEBPS/images/dropcap_w.png"] = png(40, 40, 3)
    files["OEBPS/wrap0000.xhtml"] = ('<?xml version="1.0" encoding="utf-8"?>\n<html xmlns="http://www.w3.org/1999/xhtml" '
                                    'xmlns:xlink="http://www.w3.org/1999/xlink" lang="en"><head><title>Cover</title></head><body>'
                                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 120 160" width="100%" height="100%">'
                                    '<image xlink:href="images/cover.png" width="120" height="160"/></svg></body></html>\n').encode()
    nav = [("part-0.xhtml#title", TITLE)]
    parts = []
    for part in range(CHAPTERS // PER_PART):
        body = ""
        if part == 0:
            body += f'<h1 id="title">{TITLE}</h1>\n<p class="nind">{AUTHOR}</p>\n'
        for c in range(part * PER_PART + 1, (part + 1) * PER_PART + 1):
            name = f"Chapter {roman(c)}."
            files[f"OEBPS/images/ch{c:02d}.png"] = png(64, 40, c)
            body += (f'<h2 id="ch{c:02d}"><img alt="" src="images/ch{c:02d}.png"/><br/>{name}</h2>\n')
            paras = paragraphs(rng, 30)
            if c == 1:
                paras[0] = '<span class="letra">I</span>T is a rule of the harbour that every lantern is lit before the tide turns. ' + paras[0]
            elif c == 11:
                paras[0] = ('<span class="letra"><img alt="W" src="images/dropcap_w.png"/></span>HEN the boats came home after '
                            'dark the keeper counted them twice. ' + paras[0])
            for i, p in enumerate(paras):
                body += f'<p class="nind">{p}</p>\n' if i == 0 else f"<p>{p}</p>\n"
            nav.append((f"part-{part}.xhtml#ch{c:02d}", name))
        files[f"OEBPS/part-{part}.xhtml"] = xhtml(TITLE, body, ("0.css", "1.css", "2.css"))
        parts.append(f"part-{part}.xhtml")
    files["OEBPS/colophon.xhtml"] = xhtml("Colophon", '<p class="colophon nind">Made by tools/reader/make_test_epub.py. '
                                          'Dedicated to the public domain (CC0 1.0).</p>', ("2.css",))
    navx = "".join(f'<li><a href="{h}">{t}</a></li>\n' for h, t in nav)
    files["OEBPS/toc.xhtml"] = xhtml("Contents", f'<nav epub:type="toc" id="toc"><h1>Contents</h1><ol>\n{navx}</ol></nav>', ())
    items = ['<item id="nav" href="toc.xhtml" media-type="application/xhtml+xml" properties="nav"/>',
             '<item id="coverpage" href="wrap0000.xhtml" media-type="application/xhtml+xml" properties="svg"/>',
             '<item id="cover" href="images/cover.png" media-type="image/png" properties="cover-image"/>',
             '<item id="dropw" href="images/dropcap_w.png" media-type="image/png"/>',
             '<item id="colophon" href="colophon.xhtml" media-type="application/xhtml+xml"/>']
    items += [f'<item id="css{i}" href="{i}.css" media-type="text/css"/>' for i in range(3)]
    items += [f'<item id="img{c:02d}" href="images/ch{c:02d}.png" media-type="image/png"/>' for c in range(1, CHAPTERS + 1)]
    items += [f'<item id="p{i}" href="{p}" media-type="application/xhtml+xml"/>' for i, p in enumerate(parts)]
    spine = ['<itemref idref="coverpage"/>'] + [f'<itemref idref="p{i}"/>' for i in range(len(parts))] \
        + ['<itemref idref="colophon"/>', '<itemref idref="nav" linear="no"/>']
    files["OEBPS/content.opf"] = ('<?xml version="1.0" encoding="utf-8"?>\n<package xmlns="http://www.idpf.org/2007/opf" '
                                  'version="3.0" unique-identifier="id" xml:lang="en"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">'
                                  f'<dc:identifier id="id">urn:bookedos:test:harbour</dc:identifier><dc:title>{TITLE}</dc:title>'
                                  f'<dc:creator>{AUTHOR}</dc:creator><dc:language>en</dc:language>'
                                  '<dc:rights>Public domain (CC0 1.0)</dc:rights><meta property="dcterms:modified">2026-11-19T00:00:00Z</meta>'
                                  '<meta name="cover" content="cover"/></metadata>\n<manifest>\n' + "\n".join(items)
                                  + '\n</manifest>\n<spine>' + "".join(spine) + "</spine></package>\n").encode()
    files["META-INF/container.xml"] = (b'<?xml version="1.0"?>\n<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
                                       b'<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>'
                                       b'</rootfiles></container>\n')
    tmp = OUT + ".tmp"
    with zipfile.ZipFile(tmp, "w") as z:
        info = zipfile.ZipInfo("mimetype", FIXED); info.compress_type = zipfile.ZIP_STORED
        z.writestr(info, b"application/epub+zip")
        for name in sorted(files):
            info = zipfile.ZipInfo(name, FIXED); info.compress_type = zipfile.ZIP_DEFLATED; info.external_attr = 0o644 << 16
            z.writestr(info, files[name], compresslevel=9)
    return tmp


if __name__ == "__main__":
    tmp = build()
    if sys.argv[1:] == ["--check"]:
        same = os.path.exists(OUT) and open(OUT, "rb").read() == open(tmp, "rb").read()
        os.remove(tmp)
        print("harbour.epub is what this script makes" if same else "!! harbour.epub differs from what this script makes")
        sys.exit(0 if same else 1)
    os.replace(tmp, OUT)
    print(f"{OUT}: {os.path.getsize(OUT):,} bytes, sha256 {hashlib.sha256(open(OUT, 'rb').read()).hexdigest()}")
