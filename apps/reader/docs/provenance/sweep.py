#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
The provenance sweep: looks for anything in BookedReader that came from the reference projects rather than from us.

    python3 docs/provenance/sweep.py --refs /path/to/refs [--app app/src] [--details] [--write-known]

--refs holds the reference projects, which are not kept in this repo (one of them has no licence at all). Each folder
is read with the file kinds REFERENCES gives it; a folder that is not there is skipped, so an older, smaller refs folder
still works:
    la/        libby-archiver (JavaGT, MIT): the whole repository's *.mjs, *.js and *.md
    ko/        libby-dashboard.koplugin v0.2.8.1 (jadehawk, no licence): the seven *.lua read on 2026-09-24
    ko26/      libby-dashboard.koplugin v0.2.6, every file (jadehawk's, from the blackTieV2 mirror): *.lua, *.md
    acsm/      acsm.koplugin (MIT): README.md only
    bif/       theme.js, Libby's own web reader bundle (Bifocal 9.1.0), as the reader page loads it
    py/        Python Libby clients in any layout: libby-calibre-plugin and odmpy (ping, GPL-3.0), libbydl (notmarek),
               libbydl_fixed (Stryfe-Delivery), kLibby (MIT): *.py, *.md
    koreader/  KOReader (AGPL-3.0): the OPDS plugin, the reader and file manager, dictionary lookup, the document
               wrappers: *.lua
    launcher/  KOReader's Android launcher (MIT), its e-ink controllers among them: *.kt, *.java
    readest/   Readest (AGPL-3.0): the app's src (tests left out) and its Android Kotlin: *.ts, *.tsx, *.kt
    librera/   Librera Reader (GPL-3.0): its own Java (com.foobnix, org.ebookdroid, com.artifex, org.librera, ...)
    mupdf/     mupdf-android-viewer (Artifex, AGPL-3.0): *.java
    sdcv/      sdcv (GPL-2.0), the StarDict console reader KOReader's dictionary lookup runs: *.c, *.h, *.cpp, *.hpp

Five passes (docs/provenance.md says why each):
    1 literals     every quoted string of 4 or more characters in a reference file that is also a whole string in ours
    2 shingles     runs of 5 and of 6 words (code and comments alike) that a reference file and one of ours share
    3 identifiers  names of two words or more and 6 characters or more (snake_case and camelCase folded together,
                   strings and comments left out) that a reference defines and our main code defines too; for a
                   function defined in both, the share of our body's 4-token runs that its body also has
    4 skin         runs of 12 and of 8 tokens that app/src/main/assets/libby_skin.js shares with bif/theme.js
    5 markers      licence headers, copyright lines, "copied from" and the like, and outside links, anywhere in ours,
                   the text inside our fonts (their name tables) and pictures (their text chunks) included

Every overlap found is looked up in known.tsv (next to this script), where each one that was reviewed is kept with the
reason it is not copied code (a protocol fact, Libby's own wording, a word any program would use). The summary counts
what is known and what is new; anything new is for a person to read. --write-known adds the new ones to known.tsv
marked "REVIEW", for that person to judge and reword. A REVIEW row is not a reviewed one: until a person gives it one of
the kinds (KINDS) and a reason, it is listed as REVIEW, counted as new, and the run exits 1.
"""
import argparse, collections, os, re, struct, sys, zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
KNOWN = os.path.join(HERE, "known.tsv")


def read(p):
    with open(p, encoding="utf8", errors="replace") as f:
        return f.read()


def files(base, exts, skip=("/build/",)):
    out = []
    for d, _, names in os.walk(base):
        for n in names:
            p = os.path.join(d, n)
            if n.endswith(exts) and not any(s in p for s in skip):
                out.append(p)
    return sorted(out)


# The reference folders and the file kinds read in each (bif/ is read by pass 4 only). Added 2026-09-26, when the
# comparison grew from the Libby clients to the e-readers whose ideas the rest of the app follows (NOTICE.md).
REFERENCES = [
    ("la", (".mjs", ".js", ".md")),
    ("ko", (".lua",)),
    ("ko26", (".lua", ".md")),
    ("acsm", (".md",)),
    ("py", (".py", ".md")),
    ("koreader", (".lua",)),
    ("launcher", (".kt", ".java")),
    ("readest", (".ts", ".tsx", ".kt")),
    ("librera", (".java",)),
    ("mupdf", (".java",)),
    ("sdcv", (".c", ".h", ".cpp", ".hpp")),
]


def references(refs):
    third = []
    for folder, exts in REFERENCES:
        third += files(os.path.join(refs, folder), exts)
    if not third:
        sys.exit("no reference files under " + refs + " (expected some of " +
                 ", ".join(f + "/" for f, _ in REFERENCES) + ")")
    return third


# ------------------------------------------------------------------ 1: string literals

STRING = re.compile(r'"((?:[^"\\\n]|\\.)*)"|\'((?:[^\'\\\n]|\\.)*)\'|`((?:[^`\\]|\\.)*)`')
TRIPLE = re.compile(r'"""(.*?)"""|\'\'\'(.*?)\'\'\'', re.S)     # Kotlin raw strings, Python docstrings


def literals(text):
    out = set()
    for m in TRIPLE.finditer(text):
        out.add(next(g for g in m.groups() if g is not None))
    for m in STRING.finditer(TRIPLE.sub('""', text)):
        v = next(g for g in m.groups() if g is not None)
        out.add(v)
    return out


def pass_literals(refs, ours):
    mine = {}
    for p in ours:
        for v in literals(read(p)):
            mine.setdefault(v, set()).add(p)
    hits = []
    for r in refs:
        for v in sorted(literals(read(r))):
            if len(v.strip()) < 4 or v not in mine:
                continue
            hits.append((v, r, sorted(mine[v])))
    return hits


# ------------------------------------------------------------------ 2: shingles

# Import and package lines are left out of the shingles (2026-09-26): they only name the platform's classes a file uses
# ("import android.graphics.Rect"), so every Android app shares them, and once the e-readers were compared they were
# thousands of the overlaps and hid the rest.
IMPORTS = re.compile(r"(?m)^[ \t]*(?:import\b|package\b|from\s+[\w.]+\s+import\b|#\s*include\b|using\s+namespace\b"
                     r"|(?:local\s+)?\w+\s*=\s*require\s*\(?\s*[\"'][\w./-]+[\"']\s*\)?\s*$)[^\n]*")


def words(text):
    return re.findall(r"[a-z0-9_]+", IMPORTS.sub(" ", text).lower())


def shingles(ws, n):
    return {" ".join(ws[i:i + n]) for i in range(len(ws) - n + 1)}


def pass_shingles(refs, ours, n):
    # Ours are indexed once and each reference is read once against the index (2026-09-26, when the references grew to
    # some two thousand files), rather than every pair of files compared; it finds the same pairs in the same order.
    mine = {p: shingles(words(read(p)), n) for p in ours}
    where = collections.defaultdict(set)
    for p, grams in mine.items():
        for s in grams:
            where[s].add(p)
    found = collections.defaultdict(set)
    for r in refs:
        for s in shingles(words(read(r)), n):
            for p in where.get(s, ()):
                found[(p, r)].add(s)
    hits = []
    for p in ours:
        for r in refs:
            for s in sorted(found.get((p, r), ())):
                hits.append((s, r, p))
    return hits


def shared_runs(refs, ours, least, n=6):
    """
    The longest runs of words (imports left out, as in pass 2) that one of our files shares with one reference file,
    [least] words or more, longest first. Added 2026-09-26 for --runs: pass 2 says which 5 and 6 word runs are shared,
    this says how far each goes, which is what tells a stock phrase from a pasted passage.
    """
    mine = {p: words(read(p)) for p in ours}
    where = collections.defaultdict(list)
    for p, ws in mine.items():
        for i in range(len(ws) - n + 1):
            where[" ".join(ws[i:i + n])].append((p, i))
    out = []
    for r in refs:
        ws = words(read(r))
        hit = collections.defaultdict(set)
        for j in range(len(ws) - n + 1):
            for p, i in where.get(" ".join(ws[j:j + n]), ()):
                hit[p].add(i)
        for p, at in hit.items():
            at = sorted(at); start = prev = at[0]
            for i in at[1:] + [None]:
                if i is not None and i == prev + 1:
                    prev = i
                    continue
                if prev - start + n >= least:
                    out.append((prev - start + n, p, r, " ".join(mine[p][start:prev + n])))
                if i is not None:
                    start = prev = i
    return sorted(out, key=lambda t: (-t[0], t[1], t[2]))


# ------------------------------------------------------------------ 3: identifiers

def code_only(text, comments):
    text = STRING.sub('""', TRIPLE.sub('""', text))
    return re.sub(comments, "", text, flags=re.S)


def fold(name):
    return name.replace("_", "").lower()


DEFINES = [
    re.compile(r"\b(?:fun|val|var|class|object|interface)\s+(?:[A-Za-z_][\w.]*\.)?([A-Za-z_]\w{5,})"),   # Kotlin
    re.compile(r"\bfunction\s+(?:[\w.:]*[.:])?([A-Za-z_]\w{5,})"),                                        # JS, Lua
    re.compile(r"\b(?:const|let|var|local)\s+([A-Za-z_]\w{5,})\s*="),                                     # JS, Lua
    re.compile(r"\b([A-Za-z_]\w{5,})\s*=\s*function\b"),                                                   # Lua, JS
    re.compile(r"^\s*(?:async\s+)?([A-Za-z_]\w{5,})\s*\([^)]*\)\s*\{", re.M),                               # JS methods
    re.compile(r"\b(?:async\s+)?def\s+([A-Za-z_]\w{5,})\s*\("),                                               # Python
    re.compile(r"\b(?:class|interface|enum|struct)\s+([A-Za-z_]\w{5,})"),                                    # Java, TS, C++
    # a method or function with a return type before it (Java, TypeScript members, C, C++), 2026-09-26
    re.compile(r"^[ \t]*(?:(?:public|private|protected|static|final|synchronized|abstract|native|readonly|async"
               r"|override|export|default|inline|virtual|const)\s+)*(?!return\b|new\b|else\b|throw\b|await\b|case\b)"
               r"[\w<>\[\],.?*&:]+[ \t*&]+(?:\w+::)?([A-Za-z_]\w{5,})\s*\([^;{)]*\)\s*(?:const\s*)?"
               r"(?:throws\s+[\w.,\s]+)?(?::\s*[\w<>\[\]|., ]+)?\{", re.M),
]

# Comments are left out of pass 3, each language's own way (a Lua comment starts with "--", which in C or JS is i--).
COMMENTS = {
    ".py": r"#[^\n]*",
    ".lua": r"--\[\[.*?\]\]|--[^\n]*",
}
C_COMMENTS = r"//[^\n]*|/\*.*?\*/"
CODE = (".mjs", ".js", ".lua", ".py", ".kt", ".java", ".ts", ".tsx", ".c", ".h", ".cpp", ".hpp")


def defined(text):
    return {m.group(1) for d in DEFINES for m in d.finditer(text)}


def compound(name):
    """Two words or more: fooBar, foo_bar, FOO_BAR. A single word names nothing distinctive."""
    return bool(re.search(r"[a-z0-9][A-Z]|[A-Za-z0-9]_[A-Za-z0-9]", name))


def body(text, name, n=60):
    """The first [n] tokens after a function's name where it is defined, identifiers folded: its shape, not its spelling."""
    e = re.escape(name)
    m = re.search(r"\b(?:fun|function|def)\s+(?:[\w.:]*[.:])?" + e + r"\b|\b" + e + r"\s*=\s*function\b"
                  r"|^\s*(?:export\s+)?(?:async\s+)?(?:function\s+)?" + e + r"\s*\("
                  # added 2026-09-26: a const arrow function (TS), and a method with a return type (Java, TS, C++)
                  r"|\b(?:const|let|var)\s+" + e + r"\s*=\s*(?:async\s*)?\("
                  r"|^[ \t]*(?:[\w<>\[\],.?*&:]+[ \t]+)*?(?!return\b|new\b|else\b|throw\b|await\b|case\b)"
                  r"[\w<>\[\],.?*&:]+[ \t*&]+(?:\w+::)?" + e + r"\s*\([^;{)]*\)[^;{]*\{", text, re.M)
    if not m:
        return []
    out = []
    for t in TOKEN.findall(text[m.end():m.end() + 1500]):
        out.append("S" if t[0] in "\"'" else "N" if t[0].isdigit() else fold(t) if t[0].isalpha() or t[0] in "_$" else t)
        if len(out) == n:
            break
    return out


def likeness(ours, theirs):
    a = {tuple(ours[i:i + 4]) for i in range(len(ours) - 3)}
    b = {tuple(theirs[i:i + 4]) for i in range(len(theirs) - 3)}
    return len(a & b) / len(a) if a and b else 0.0


def pass_identifiers(refs, main):
    theirs = collections.defaultdict(set)
    for r in refs:
        if not r.endswith(CODE):
            continue
        text = code_only(read(r), COMMENTS.get(os.path.splitext(r)[1], C_COMMENTS))
        for name in defined(text):
            if compound(name):
                theirs[fold(name)].add((r, name, tuple(body(text, name))))
    hits = []
    for p in main:
        text = code_only(read(p), r"//[^\n]*|/\*.*?\*/")
        for name in defined(text):
            if not compound(name):
                continue
            mine = body(text, name)
            for r, their, their_body in sorted(theirs.get(fold(name), ())):
                hits.append((fold(name), r, p, name, their, likeness(mine, list(their_body))))
    return hits


# ------------------------------------------------------------------ 4: the skin against Libby's reader

TOKEN = re.compile(r'"(?:[^"\\\n]|\\.)*"|\'(?:[^\'\\\n]|\\.)*\'|[A-Za-z_$][\w$]*|\d+(?:\.\d+)?|[^\s\w]')


def js_tokens(text):
    text = re.sub(r"/\*.*?\*/", " ", text, flags=re.S)
    text = re.sub(r"(?m)(^|[^:\\])//[^\n]*", r"\1", text)
    return TOKEN.findall(text)


def pass_skin(skin, theme, n):
    theirs = js_tokens(read(theme))
    grams = {tuple(theirs[i:i + n]) for i in range(len(theirs) - n + 1)}
    mine = js_tokens(read(skin))
    found = []
    for i in range(len(mine) - n + 1):
        g = tuple(mine[i:i + n])
        if g in grams:
            found.append(" ".join(g))
    return sorted(set(found))


# ------------------------------------------------------------------ 5: markers of someone else's code

# Links are listed unless they are the services the app talks to, standard namespaces, or made-up test hosts.
MARKERS = re.compile(
    r"copyright|\(c\)\s*\d{4}|spdx-license|licensed under|permission is hereby granted|gnu (affero )?general public"
    r"|@author|copied from|adapted from|ported from|translated from|based on (the )?code|stackoverflow|github\.com|gitlab\.com"
    r"|https?://(?!(?:[\w-]+\.)*(?:libbyapp\.com|overdrive\.com|od-cdn\.com)\b|(?:[\w-]+\.)*example(?:\.com)?\b"
    r"|www\.w3\.org|www\.idpf\.org|purl\.org|schemas\.android\.com|ns\.adobe\.com|localhost|127\.0\.0\.1|192\.168\."
    r"|download\.huzheng\.org|opds-spec\.org|specs\.opds\.io|www\.gutenberg\.org|[\w.-]*wiktionary\.org"
    r"|[\w.-]*wikipedia\.org|a9\.com|www\.gnu\.org|\$)[\w-]+\.[\w.-]+",
    re.I)


def font_names(data):
    """The strings in a TrueType or OpenType font's name table (family, copyright, licence, vendor links), one a line."""
    out = []
    count = struct.unpack(">H", data[4:6])[0]
    for i in range(count):
        tag, _, offset, _ = struct.unpack(">4sIII", data[12 + 16 * i:28 + 16 * i])
        if tag != b"name":
            continue
        _, n, strings = struct.unpack(">HHH", data[offset:offset + 6])
        for j in range(n):
            platform, _, _, name_id, length, at = struct.unpack(">HHHHHH", data[offset + 6 + 12 * j:offset + 18 + 12 * j])
            raw = data[offset + strings + at:offset + strings + at + length]
            text = raw.decode("utf-16-be", "replace") if platform in (0, 3) else raw.decode("latin-1")
            out.append("name %d: %s" % (name_id, text.replace("\n", " ")))
    return "\n".join(dict.fromkeys(out))


def png_text(data):
    """A PNG's text chunks (tEXt, zTXt, iTXt): where an editor or a stock site leaves its name and terms."""
    out, at = [], 8
    while at + 8 <= len(data):
        length, kind = struct.unpack(">I4s", data[at:at + 8])
        body = data[at + 8:at + 8 + length]
        if kind == b"tEXt":
            out.append(body.decode("latin-1").replace("\0", ": "))
        elif kind == b"zTXt":
            key, _, rest = body.partition(b"\0")
            out.append(key.decode("latin-1") + ": " + zlib.decompress(rest[1:]).decode("latin-1", "replace"))
        elif kind == b"iTXt":
            key, _, rest = body.partition(b"\0")
            flag, rest = rest[0], rest[2:]
            _, _, rest = rest.partition(b"\0")
            _, _, rest = rest.partition(b"\0")
            out.append(key.decode("latin-1") + ": " + (zlib.decompress(rest) if flag else rest).decode("utf8", "replace"))
        at += 12 + length
    return "\n".join(out)


def text_of(p):
    """What pass 5 reads of a file: source as it is; a font's name table; a picture's text chunks (2026-09-26)."""
    if p.endswith((".ttf", ".otf")):
        with open(p, "rb") as f:
            return font_names(f.read())
    if p.endswith(".png"):
        with open(p, "rb") as f:
            return png_text(f.read())
    return read(p)


def pass_markers(ours):
    hits = []
    for p in ours:
        for i, line in enumerate(text_of(p).splitlines(), 1):
            for m in MARKERS.finditer(line):
                hits.append((m.group(0).lower(), p, i, line.strip()[:160]))
    return hits


# ------------------------------------------------------------------ known overlaps, and the report

def esc(key):
    """A key as known.tsv holds it: one line, no tabs."""
    return key.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")


# The kinds a reviewed row gives (known.tsv's header says what each means). A row with anything else, such as the REVIEW
# that --write-known leaves, has not been judged yet.
# platform and licensed were added on 2026-09-26, when the comparison took in the Android e-readers and the markers pass
# began reading the fonts and pictures the app ships.
KINDS = {"protocol", "libby-ui", "standard", "word", "name", "test-data", "idiom", "interface", "platform", "licensed"}


def reviewed(reason):
    """A reason a person gave: one of KINDS, a colon, and why. None (no row) and REVIEW are not."""
    kind, colon, why = (reason or "").partition(":")
    return kind.strip() in KINDS and bool(colon) and bool(why.strip())


def load_known():
    known = {}
    if os.path.exists(KNOWN):
        for line in read(KNOWN).splitlines():
            if not line.strip() or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) >= 3:
                known[(parts[0], parts[1])] = parts[2]
    return known


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--refs", required=True, help="folder holding the reference folders (REFERENCES) and bif/theme.js")
    ap.add_argument("--app", default=os.path.join(ROOT, "app", "src"), help="the app's sources (default: app/src)")
    ap.add_argument("--details", action="store_true", help="print every overlap, not only the new ones")
    ap.add_argument("--write-known", action="store_true", help="add new overlaps to known.tsv as REVIEW")
    ap.add_argument("--runs", type=int, metavar="N", help="also list every run of N words or more shared with a reference "
                    "(read for what each is; it does not change the exit code)")
    a = ap.parse_args()

    refs = references(a.refs)
    a.refs, a.app = os.path.abspath(a.refs), os.path.abspath(a.app)
    rel = lambda p: os.path.relpath(p, a.app) if p.startswith(a.app + os.sep) else os.path.relpath(p, a.refs)
    ours = files(a.app, (".kt", ".java", ".js", ".xml"))
    # pass 5 also reads what ships beside the code: the font files, their licence text, the pictures (2026-09-26)
    shipped = ours + files(a.app, (".ttf", ".otf", ".txt", ".png"))
    main_code = files(os.path.join(a.app, "main"), (".kt", ".java", ".js"))
    skin = os.path.join(a.app, "main", "assets", "libby_skin.js")
    theme = os.path.join(a.refs, "bif", "theme.js")
    known = load_known()
    new = []
    summary = []

    def report(method, key, line):
        key = esc(key)
        reason = known.get((method, key))
        # a row nobody has judged (REVIEW, or a kind that is not one of KINDS) is as new as no row at all
        state = "known" if reviewed(reason) else "NEW" if reason is None else "REVIEW"
        if state != "known":
            new.append((method, key))
        if a.details or state != "known":
            print("  %-6s %s%s" % (state, line, "" if reason is None else "   [" + reason + "]"))
        return reason

    def tally(method, keys):
        seen = sorted({esc(k) for k in keys})
        kinds = collections.Counter(kind(known.get((method, k))) for k in seen)
        summary.append((method, len(seen), dict(kinds)))

    def kind(reason):
        return reason.split(":")[0] if reviewed(reason) else "NEW" if reason is None else "REVIEW"

    print("== 1 literals: %d reference files against %d of ours" % (len(refs), len(ours)))
    keys = []
    for v, r, where in pass_literals(refs, ours):
        keys.append(v)
        report("literal", v, "%r  %s -> %s" % (v[:80], rel(r), ", ".join(rel(w) for w in where[:3])))
    tally("literal", keys)

    for n in (6, 5):
        print("== 2 shingles of %d words" % n)
        keys = []
        for s, r, p in pass_shingles(refs, [f for f in ours if f.endswith((".kt", ".js"))], n):
            key = "%s|%s" % (os.path.basename(p), s)
            keys.append(key)
            report("shingle%d" % n, key, "%s <-> %s: %s" % (rel(p), rel(r), s))
        tally("shingle%d" % n, keys)

    print("== 3 identifiers our main code defines that a reference defines too (body likeness in brackets)")
    keys = []
    for f, r, p, name, their, like in pass_identifiers(refs, main_code):
        keys.append(f)
        report("ident", f, "%s (%s) <-> %s (%s) [%d%%]" % (name, rel(p), their, rel(r), round(like * 100)))
        if like >= 0.3 and not reviewed(known.get(("ident-body", f))):
            new.append(("ident-body", f))
            print("  BODY   %s: %d%% of our body's 4-token runs are in theirs, to read side by side" % (name, round(like * 100)))
    tally("ident", keys)

    if os.path.exists(skin) and os.path.exists(theme):
        for n in (12, 8):
            print("== 4 libby_skin.js against theme.js, runs of %d tokens" % n)
            keys = pass_skin(skin, theme, n)
            for g in keys:
                report("skin%d" % n, g, g)
            tally("skin%d" % n, keys)
    else:
        print("== 4 skipped: no libby_skin.js or no bif/theme.js")

    print("== 5 markers of someone else's code")
    keys = []
    for m, p, i, line in pass_markers(sorted(shipped)):
        key = "%s|%s" % (rel(p), m)
        keys.append(key)
        report("marker", key, "%s:%d  %s" % (rel(p), i, line))
    tally("marker", keys)

    if a.runs:
        print("\n== shared runs of %d words or more, longest first (for reading; not counted)" % a.runs)
        for n, p, r, text in shared_runs(refs, [f for f in ours if f.endswith((".kt", ".js"))], a.runs):
            print("  %3d  %s <-> %s: %s" % (n, rel(p), rel(r), text[:200]))

    print("\n== summary (distinct overlaps per pass, by the reason known.tsv gives; NEW and REVIEW are unreviewed)")
    for method, count, kinds in summary:
        print("  %-9s %4d  %s" % (method, count, ", ".join("%s %d" % kv for kv in sorted(kinds.items())) or "none"))
    print("  new, to review: %d" % len(set(new)))
    # only rows known.tsv does not have yet: a REVIEW row already there waits for its person, once
    fresh = sorted({k for k in new if k not in known})
    if a.write_known and fresh:
        with open(KNOWN, "a", encoding="utf8") as f:
            for method, key in fresh:
                f.write("%s\t%s\tREVIEW\n" % (method, key))
    return 1 if new else 0


if __name__ == "__main__":
    sys.exit(main())
