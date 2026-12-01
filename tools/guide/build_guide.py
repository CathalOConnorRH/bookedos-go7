#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Build the BookedOS owner's guide (EPUB 3, with an NCX for older readers) from tools/guide/chapters/*.xhtml.

    python3 -I tools/guide/build_guide.py

Each chapter file is an XHTML body fragment whose first line is `<!-- title: Chapter title -->`; its <h2 id="..."> headings
become the sections in the table of contents. Images go in tools/guide/images (PNG) and are referenced as images/NAME.png.
The cover is tools/guide/cover.png. Writes docs/guide/BookedOS-Guide.epub and checks it: the mimetype stored first, every
manifest file present, every XHTML file well-formed, every internal link and image resolvable.
"""
import datetime, html, os, re, sys, uuid, zipfile
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = os.path.join(ROOT, "tools", "guide")
OUT = os.path.join(ROOT, "docs", "guide", "BookedOS-Guide.epub")
TITLE = "BookedOS"
SUBTITLE = "A guide to your Boox Go 7"
AUTHOR = "BookedOS"
BOOK_ID = "urn:uuid:" + str(uuid.uuid5(uuid.NAMESPACE_URL, "bookedos-guide-17.2.0"))

CSS = """
@namespace epub "http://www.idpf.org/2007/ops";
html { }
body { margin: 0 4%; line-height: 1.5; text-align: left; hyphens: auto; -webkit-hyphens: auto; }
h1 { font-size: 1.9em; line-height: 1.15; margin: 0.3em 0 0.2em 0; font-weight: bold; }
section[epub|type~="chapter"] { padding-top: 1.6em; }
p.kicker { font-size: 0.8em; letter-spacing: 0.12em; text-transform: uppercase; margin: 0; }
p.lede { font-size: 1.1em; margin: 0.6em 0 1.6em 0; font-style: italic; }
h2 { font-size: 1.3em; line-height: 1.25; margin: 1.8em 0 0.4em 0; font-weight: bold; page-break-after: avoid; break-after: avoid; }
h3 { font-size: 1.05em; margin: 1.3em 0 0.3em 0; font-weight: bold; page-break-after: avoid; break-after: avoid; }
p { margin: 0 0 0.75em 0; }
ol, ul { margin: 0 0 0.9em 0; padding-left: 1.4em; }
li { margin: 0 0 0.35em 0; }
dl { margin: 0 0 1em 0; }
dt { font-weight: bold; margin-top: 0.6em; }
dd { margin: 0.1em 0 0.4em 1.2em; }
.tip { border: 2px solid currentColor; border-radius: 6px; padding: 0.6em 0.9em; margin: 1.2em 0; page-break-inside: avoid; break-inside: avoid; }
.tip p { margin: 0 0 0.4em 0; }
.tip p.label { font-weight: bold; font-size: 0.85em; letter-spacing: 0.08em; text-transform: uppercase; margin-bottom: 0.3em; }
.ui { font-weight: bold; }
figure { margin: 1.2em 0; text-align: center; page-break-inside: avoid; break-inside: avoid; }
figure img { max-width: 80%; max-height: 60vh; border: 1px solid currentColor; }
figcaption { font-size: 0.85em; font-style: italic; margin-top: 0.4em; }
table { border-collapse: collapse; width: 100%; margin: 0.6em 0 1.2em 0; font-size: 0.92em; }
th, td { border-bottom: 1px solid currentColor; padding: 0.35em 0.4em; text-align: left; vertical-align: top; }
th { font-weight: bold; }
.title-page { text-align: center; margin-top: 30%; }
.title-page h1 { page-break-before: auto; break-before: auto; font-size: 2.6em; margin: 0; }
.title-page p { margin: 0.6em 0; }
nav ol { list-style: none; padding-left: 0; }
nav ol ol { padding-left: 1.2em; }
nav li { margin: 0.3em 0; }
table.toc td { border: none; padding: 0.3em 0.4em; font-size: 1.05em; }
table.toc td.num { width: 2em; text-align: right; font-weight: bold; }
p.toc-note { font-size: 0.85em; font-style: italic; margin-top: 1.2em; }
"""

XHTML = """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">
<head><meta charset="utf-8"/><title>{title}</title><link rel="stylesheet" type="text/css" href="style.css"/></head>
<body{bodyattr}>
{body}
</body>
</html>
"""


def chapters():
    out = []
    for name in sorted(os.listdir(os.path.join(SRC, "chapters"))):
        if not name.endswith(".xhtml"):
            continue
        text = open(os.path.join(SRC, "chapters", name), encoding="utf-8").read()
        m = re.match(r"\s*<!--\s*title:\s*(.*?)\s*-->", text)
        if not m:
            sys.exit(f"{name}: first line must be <!-- title: ... -->")
        title = m.group(1)
        body = text[m.end():].strip()
        secs = re.findall(r'<h2 id="([^"]+)">(.*?)</h2>', body)
        out.append(dict(file=name, title=title, body=body, sections=secs))
    return out


def plain(s):
    return html.unescape(re.sub(r"<[^>]+>", "", s))


def build():
    chs = chapters()
    images = sorted(f for f in os.listdir(os.path.join(SRC, "images")) if f.endswith(".png")) if os.path.isdir(os.path.join(SRC, "images")) else []
    now = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    files = {}
    files["OEBPS/style.css"] = CSS
    files["OEBPS/title.xhtml"] = XHTML.format(title=TITLE, bodyattr=' epub:type="titlepage"', body=(
        f'<section class="title-page"><h1>{TITLE}</h1><p>{SUBTITLE}</p><p>Version 17.2.0</p></section>'))
    # nav
    nav = ['<nav epub:type="toc" id="toc"><h1>Contents</h1><ol>']
    for c in chs:
        nav.append(f'<li><a href="{c["file"]}">{c["title"]}</a>')
        if c["sections"]:
            nav.append("<ol>" + "".join(f'<li><a href="{c["file"]}#{i}">{t}</a></li>' for i, t in c["sections"]) + "</ol>")
        nav.append("</li>")
    nav.append("</ol></nav>")
    nav.append('<nav epub:type="landmarks" hidden="hidden"><ol>'
               '<li><a epub:type="cover" href="cover.xhtml">Cover</a></li>'
               '<li><a epub:type="toc" href="nav.xhtml">Contents</a></li>'
               f'<li><a epub:type="bodymatter" href="{chs[0]["file"]}">Start</a></li></ol></nav>')
    files["OEBPS/nav.xhtml"] = XHTML.format(title="Contents", bodyattr="", body="\n".join(nav))
    short = ['<section><h1>Contents</h1><table class="toc">']
    for k, c in enumerate(chs):
        short.append(f'<tr><td class="num">{k + 1}</td><td><a href="{c["file"]}">{c["title"]}</a></td></tr>')
    short.append('</table><p class="toc-note">The full list of sections is in the reader\'s Contents menu.</p></section>')
    files["OEBPS/contents.xhtml"] = XHTML.format(title="Contents", bodyattr="", body="\n".join(short))
    files["OEBPS/cover.xhtml"] = XHTML.format(title="Cover", bodyattr=' epub:type="cover"', body=(
        '<div style="text-align:center;margin:0;padding:0"><img src="images/cover.png" alt="BookedOS, a guide to your Boox Go 7" style="max-width:100%;max-height:100vh"/></div>'))
    for c in chs:
        files["OEBPS/" + c["file"]] = XHTML.format(title=html.escape(c["title"]), bodyattr="", body=c["body"])
    # ncx
    np = ['<?xml version="1.0" encoding="utf-8"?>',
          '<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><head>',
          f'<meta name="dtb:uid" content="{BOOK_ID}"/><meta name="dtb:depth" content="2"/>',
          '<meta name="dtb:totalPageCount" content="0"/><meta name="dtb:maxPageNumber" content="0"/></head>',
          f'<docTitle><text>{TITLE}: {SUBTITLE}</text></docTitle><navMap>']
    n = 1
    for c in chs:
        np.append(f'<navPoint id="np{n}" playOrder="{n}"><navLabel><text>{html.escape(plain(c["title"]))}</text></navLabel><content src="{c["file"]}"/>')
        n += 1
        for i, t in c["sections"]:
            np.append(f'<navPoint id="np{n}" playOrder="{n}"><navLabel><text>{html.escape(plain(t))}</text></navLabel><content src="{c["file"]}#{i}"/></navPoint>')
            n += 1
        np.append("</navPoint>")
    np.append("</navMap></ncx>")
    files["OEBPS/toc.ncx"] = "\n".join(np)
    # opf
    man = ['<item id="css" href="style.css" media-type="text/css"/>',
           '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>',
           '<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>',
           '<item id="cover" href="cover.xhtml" media-type="application/xhtml+xml"/>',
           '<item id="title" href="title.xhtml" media-type="application/xhtml+xml"/>',
           '<item id="contents" href="contents.xhtml" media-type="application/xhtml+xml"/>',
           '<item id="cover-image" href="images/cover.png" media-type="image/png" properties="cover-image"/>']
    spine = ['<itemref idref="cover" linear="yes"/>', '<itemref idref="title"/>', '<itemref idref="contents"/>']
    for k, c in enumerate(chs):
        man.append(f'<item id="c{k}" href="{c["file"]}" media-type="application/xhtml+xml"/>')
        spine.append(f'<itemref idref="c{k}"/>')
    for k, im in enumerate(images):
        man.append(f'<item id="img{k}" href="images/{im}" media-type="image/png"/>')
    opf = f"""<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid" xml:lang="en">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="bookid">{BOOK_ID}</dc:identifier>
<dc:title>{TITLE}: {SUBTITLE}</dc:title>
<dc:creator>{AUTHOR}</dc:creator>
<dc:language>en</dc:language>
<dc:description>How to use BookedOS on the Boox Go 7: the Quick Panel, light, refresh, buttons, sleep, BookedReader, BookedNotes and the rest.</dc:description>
<meta property="dcterms:modified">{now}</meta>
<meta name="cover" content="cover-image"/>
</metadata>
<manifest>
{chr(10).join(man)}
</manifest>
<spine toc="ncx">
{chr(10).join(spine)}
</spine>
</package>
"""
    files["OEBPS/content.opf"] = opf
    container = ('<?xml version="1.0" encoding="utf-8"?>\n<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
                 '<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>')
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with zipfile.ZipFile(OUT, "w") as z:
        z.writestr(zipfile.ZipInfo("mimetype"), "application/epub+zip", compress_type=zipfile.ZIP_STORED)
        z.writestr("META-INF/container.xml", container, compress_type=zipfile.ZIP_DEFLATED)
        for p, t in files.items():
            z.writestr(p, t.encode("utf-8"), compress_type=zipfile.ZIP_DEFLATED)
        z.write(os.path.join(SRC, "cover.png"), "OEBPS/images/cover.png", compress_type=zipfile.ZIP_STORED)
        for im in images:
            z.write(os.path.join(SRC, "images", im), "OEBPS/images/" + im, compress_type=zipfile.ZIP_STORED)
    check(OUT)
    words = sum(len(plain(c["body"]).split()) for c in chs)
    print(f"wrote {os.path.relpath(OUT, ROOT)}: {len(chs)} chapters, {sum(len(c['sections']) for c in chs)} sections, "
          f"{len(images)} images, about {words} words, {os.path.getsize(OUT) // 1024} KB")


def check(path):
    z = zipfile.ZipFile(path)
    names = z.namelist()
    assert names[0] == "mimetype" and z.getinfo("mimetype").compress_type == zipfile.ZIP_STORED, "mimetype must be first, stored"
    assert z.read("mimetype") == b"application/epub+zip"
    opf = ET.fromstring(z.read("OEBPS/content.opf"))
    ns = {"o": "http://www.idpf.org/2007/opf"}
    hrefs = {i.get("id"): i.get("href") for i in opf.findall(".//o:manifest/o:item", ns)}
    for h in hrefs.values():
        assert "OEBPS/" + h in names, f"manifest item missing: {h}"
    for s in opf.findall(".//o:spine/o:itemref", ns):
        assert s.get("idref") in hrefs, f"spine idref unknown: {s.get('idref')}"
    ids = {}
    for n in names:
        if n.endswith(".xhtml"):
            try:
                root = ET.fromstring(z.read(n))
            except ET.ParseError as e:
                sys.exit(f"{n}: not well-formed XHTML: {e}")
            ids[n] = {el.get("id") for el in root.iter() if el.get("id")}
    for n in names:
        if not n.endswith(".xhtml"):
            continue
        text = z.read(n).decode()
        if "—" in text or "–" in text:
            sys.exit(f"{n}: contains an em or en dash")
        for ref in re.findall(r'(?:href|src)="([^"]+)"', text):
            if ref.startswith(("http:", "https:", "mailto:")) or ref.endswith(".css"):
                continue
            f, _, frag = ref.partition("#")
            target = "OEBPS/" + f if f else n
            assert target in names, f"{n}: broken link {ref}"
            if frag:
                assert frag in ids.get(target, set()), f"{n}: broken anchor {ref}"
    print("check: structure, manifest, spine, XHTML, links and images all good")


if __name__ == "__main__":
    build()
