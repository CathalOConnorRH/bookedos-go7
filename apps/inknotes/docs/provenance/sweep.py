#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
The provenance sweep for BookedNotes: looks for anything in the notes app that came from the projects its authors read
rather than from us. Ported on 2026-09-26 from BookedReader's sweep (apps/reader/docs/provenance/sweep.py), which is
where the method and the known.tsv format come from.

    cd apps/inknotes && python3 docs/provenance/sweep.py --refs /path/to/refs [--app app/src] [--details] [--write-known]
    (or from the repo root: python3 apps/inknotes/docs/provenance/sweep.py --refs /path/to/refs)

--refs holds the reference projects, which are not kept in this repo (two have no licence, and two are decompiled vendor
code). Each folder is read with the file kinds REFERENCES gives it, symlinks followed; a folder that is not there is
skipped, so a smaller refs folder still works:
    notable/          Notable (olup, GPL-3.0): Onyx note app whose non-Onyx path showed the portable low-latency stack
    Boox-EinkDraw/    Boox-EinkDraw (steffest, no licence): Onyx drawing app, read for its two-phase ink rules
    notate/           Notate (alexdremov, MIT): Onyx note app, its renderers, refresh policy and onyx.md
    PngNote/          PngNote (karino2, MIT): pen lifecycle, undo and storage
    InkSample/        InkSample (hearsilent, MIT): AndroidX Ink sample
    OnyxAndroidDemo/  OnyxAndroidDemo (onyx-intl, Apache-2.0): TouchHelper, regions, erasing, refresh calls
    ink/              google/ink (Apache-2.0): stroke geometry, brushes, smoothing
    xournalpp/        Xournal++ (GPL-2.0), src/ only: selection, erasers, layers (desktop C++)
    saber/            Saber (GPL-3.0), lib/ only: notebooks, folders, highlighter (Flutter)
    mlkit/            googlesamples/mlkit (Apache-2.0), android/digitalink only: Google's digital ink sample
    koreader/         KOReader (AGPL-3.0), frontend/ and plugins/: shared e-ink UI ideas
    onyx-sdk/         onyxsdk-pen 1.5.4.4 decompiled (Onyx, no licence): downloads/onyx-sdk/decompiled/pen
    onyx-device/      onyxsdk-device 1.3.5.3 and onyxsdk-base 1.8.5.5, decompiled with jadx from the AARs in
    onyx-base/        downloads/onyx-sdk into the scratchpad (the AARs themselves untouched)
    bigme/            Bigme B751C firmware decompiled (Bigme, all rights reserved): xNote's own packages (com.xrz,
                      ebook.xrz, com.sunia), handwritten.jar, the framework's HandwrittenView and xrz.framework
    ocr-streamlit/    ErikElcsics' online handwriting to text app (MIT), the one the architecture notes rejected

Six passes (docs/provenance.md says why each):
    1 literals     every quoted string of 4 or more characters in a reference file that is also a whole string in ours
    2 shingles     runs of 5 and of 6 words (code and comments alike) that a reference file and one of ours share
    3 identifiers  names of two words or more and 6 characters or more (snake_case and camelCase folded together,
                   strings and comments left out) that a reference defines and our main code defines too, except what
                   ours overrides (a platform name, not a choice); for a function defined in both, the share of our
                   body's 4-token runs that its body also has
    4 code runs    runs of 16 code tokens (RUN) that our code shares with a reference's code, after the spelling that differs
                   between Kotlin and Java (val, float, semicolons, 0.5f) is taken out: this is the pass that sees a
                   line carried from Java into Kotlin with its names kept
    5 markers      licence headers, copyright lines, "copied from" and the like, and outside links, anywhere in ours,
                   the text inside our fonts (their name tables) and pictures (their text chunks) included
    6 constants    numbers with three significant digits or more (0.7071, 2654435761, 0.35 is two and is left out)
                   that our main code and a reference's code both use: a magic number carried over is a sign

Every overlap found is looked up in known.tsv (next to this script), where each one that was reviewed is kept with the
reason it is not copied code. The summary counts what is known and what is new; anything new is for a person to read.
--write-known adds the new ones to known.tsv marked "REVIEW", for that person to judge and reword. A REVIEW row is not a
reviewed one: until a person gives it one of the kinds (KINDS) and a reason, it is listed as REVIEW, counted as new, and
the run exits 1.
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
    # followlinks: the decompiled vendor trees are linked into the refs folder, never copied or moved (2026-09-26)
    for d, _, names in os.walk(base, followlinks=True):
        for n in names:
            p = os.path.join(d, n)
            if n.endswith(exts) and not any(s in p for s in skip):
                out.append(p)
    return sorted(out)


JVM = (".kt", ".java", ".md")
REFERENCES = [
    ("notable", JVM),
    ("Boox-EinkDraw", JVM),
    ("notate", JVM),
    ("PngNote", JVM),
    ("InkSample", JVM),
    ("OnyxAndroidDemo", JVM),
    ("ink", (".kt", ".java", ".cc", ".h", ".md")),
    ("xournalpp", (".cpp", ".h", ".c")),
    ("saber", (".dart",)),
    ("mlkit", (".kt", ".java", ".md")),
    ("koreader", (".lua",)),
    ("onyx-sdk", (".java",)),
    ("onyx-device", (".java",)),
    ("onyx-base", (".java",)),
    ("bigme", (".java",)),
    ("ocr-streamlit", (".py", ".md")),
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
TRIPLE = re.compile(r'"""(.*?)"""|\'\'\'(.*?)\'\'\'', re.S)     # Kotlin raw strings, Python and Dart docstrings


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

# import, package and include lines name the platform's classes, which every Android file shares with every other
IMPORTS = re.compile(r"(?m)^[ \t]*(?:import|package|#include|using)\b[^\n]*$")


def words(text):
    return re.findall(r"[a-z0-9_]+", IMPORTS.sub("", text).lower())


def shingles(ws, n):
    return {" ".join(ws[i:i + n]) for i in range(len(ws) - n + 1)}


def pass_shingles(refs, ours, n):
    # Ours first, then each reference once against them: several thousand reference files, so no pairwise comparing.
    where = collections.defaultdict(set)
    for p in ours:
        for s in shingles(words(read(p)), n):
            where[s].add(p)
    found = collections.defaultdict(set)
    for r in refs:
        for s in shingles(words(read(r)), n):
            for p in where.get(s, ()):
                found[(p, r)].add(s)
    hits = []
    for (p, r) in sorted(found):
        for s in sorted(found[(p, r)]):
            hits.append((s, r, p))
    return hits


# ------------------------------------------------------------------ 3: identifiers

def code_only(text, comments):
    text = STRING.sub('""', TRIPLE.sub('""', text))
    return re.sub(comments, "", text, flags=re.S)


def fold(name):
    return name.replace("_", "").lower()


DEFINES = [
    re.compile(r"\b(?:fun|val|var|class|object|interface)\s+(?:[A-Za-z_][\w.]*\.)?([A-Za-z_]\w{5,})"),   # Kotlin
    re.compile(r"\bfunction\s+(?:[\w.:]*[.:])?([A-Za-z_]\w{5,})"),                                        # Lua
    re.compile(r"\blocal\s+([A-Za-z_]\w{5,})\s*="),                                                        # Lua
    re.compile(r"\b([A-Za-z_]\w{5,})\s*=\s*function\b"),                                                   # Lua
    re.compile(r"\b(?:class|interface|enum|struct)\s+([A-Za-z_]\w{5,})"),                                    # Java, C++, Dart
    re.compile(r"\b(?:async\s+)?def\s+([A-Za-z_]\w{5,})\s*\("),                                               # Python
    # a method or function with a return type before it (Java, C, C++, Dart)
    re.compile(r"^[ \t]*(?:(?:public|private|protected|static|final|synchronized|abstract|native|inline|virtual"
               r"|const|external|Future<[\w<>?]*>)\s+)*(?!return\b|new\b|else\b|throw\b|await\b|case\b)"
               r"[\w<>\[\],.?*&:]+[ \t*&]+(?:\w+::)?([A-Za-z_]\w{5,})\s*\([^;{)]*\)\s*(?:const\s*)?"
               r"(?:throws\s+[\w.,\s]+)?(?:async\s*)?\{", re.M),
]

# Comments are left out of pass 3 and pass 4, each language's own way (a Lua comment starts with "--", which in C is i--).
COMMENTS = {
    ".lua": r"--\[\[.*?\]\]|--[^\n]*",
    ".py": r"#[^\n]*",
}
C_COMMENTS = r"//[^\n]*|/\*.*?\*/"
CODE = (".lua", ".kt", ".java", ".c", ".h", ".cc", ".cpp", ".dart", ".py")

# What ours overrides was named by the class it extends (onDraw, onTouchEvent, onCreate), not chosen by us or by them.
OVERRIDE = re.compile(r"\boverride\s+(?:fun|val|var)\s+([A-Za-z_]\w*)")


def defined(text):
    return {m.group(1) for d in DEFINES for m in d.finditer(text)}


def compound(name):
    """Two words or more: fooBar, foo_bar, FOO_BAR. A single word names nothing distinctive."""
    return bool(re.search(r"[a-z0-9][A-Z]|[A-Za-z0-9]_[A-Za-z0-9]", name))


def body(text, name, n=60):
    """The first [n] tokens after a function's name where it is defined, identifiers folded: its shape, not its spelling."""
    e = re.escape(name)
    m = re.search(r"\b(?:fun|function|def)\s+(?:[\w.:]*[.:])?" + e + r"\b|\b" + e + r"\s*=\s*function\b"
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


def strip_comments(p, text):
    return code_only(text, COMMENTS.get(os.path.splitext(p)[1], C_COMMENTS))


def pass_identifiers(refs, main):
    theirs = collections.defaultdict(set)
    for r in refs:
        if not r.endswith(CODE):
            continue
        text = strip_comments(r, read(r))
        for name in defined(text):
            if compound(name):
                theirs[fold(name)].add((r, name, tuple(body(text, name))))
    hits = []
    for p in main:
        text = strip_comments(p, read(p))
        platform = set(OVERRIDE.findall(text))
        for name in defined(text) - platform:
            if not compound(name):
                continue
            mine = body(text, name)
            for r, their, their_body in sorted(theirs.get(fold(name), ())):
                hits.append((fold(name), r, p, name, their, likeness(mine, list(their_body))))
    return hits


# ------------------------------------------------------------------ 4: code runs

TOKEN = re.compile(r'"(?:[^"\\\n]|\\.)*"|\'(?:[^\'\\\n]|\\.)*\'|[A-Za-z_$][\w$]*|\d+(?:\.\d+)?[fFdDlL]?|[^\s\w]')

# Spelling that differs between Kotlin and Java (and C++, Dart) for the same line: declarations, primitive types and
# semicolons go, a number loses its f or L, "this." goes. What is left is the expression a transliteration keeps.
DROP = {"val", "var", "final", "float", "int", "double", "long", "boolean", "short", "byte", "char", "const", "auto",
        "static", "private", "public", "protected", "internal", "override", "new", "local", ";"}


def code_tokens(p, text):
    out = []
    toks = TOKEN.findall(IMPORTS.sub("", strip_comments(p, text)))
    i = 0
    while i < len(toks):
        t = toks[i]
        if t == "this" and i + 1 < len(toks) and toks[i + 1] in (".", "->"):
            i += 2
            continue
        if t not in DROP:
            if t[0].isdigit():
                t = t.rstrip("fFdDlL")
            elif t[0] in "\"'":
                t = "S"
            out.append(t)
        i += 1
    return out


# Sixteen tokens is about one line of expression once the spelling is gone. Tried at twelve on 2026-09-26, the pass
# listed 323 runs and all but the lasso's crossing test were the platform's own call chains (Paint.Style.STROKE,
# ViewGroup.LayoutParams, onSizeChanged(w, h, ...)); sixteen still finds that crossing test, which is 20 tokens long.
RUN = 16


def pass_runs(refs, ours, n):
    where = collections.defaultdict(set)
    for p in ours:
        toks = code_tokens(p, read(p))
        for i in range(len(toks) - n + 1):
            where[tuple(toks[i:i + n])].add(p)
    found = collections.defaultdict(set)
    for r in refs:
        if not r.endswith(CODE):
            continue
        toks = code_tokens(r, read(r))
        for i in range(len(toks) - n + 1):
            g = tuple(toks[i:i + n])
            if g in where:
                for p in where[g]:
                    found[" ".join(g)].add((p, r))
    # a run of 17 shows up as two runs of 16: keep each distinct run, with where it was found
    return sorted(found.items())


# ------------------------------------------------------------------ 5: markers of someone else's code

# Links are listed unless they are standard namespaces or made-up test hosts. Ours reaches no web service by URL (ML
# Kit fetches its model itself), so every other link is worth a look.
MARKERS = re.compile(
    r"copyright|\(c\)\s*\d{4}|spdx-license|licensed under|permission is hereby granted|gnu (affero )?general public"
    r"|@author|copied from|adapted from|ported from|translated from|taken from|lifted from|based on (the )?code"
    r"|stackoverflow|github\.com|gitlab\.com"
    r"|https?://(?!(?:[\w-]+\.)*example(?:\.com)?\b|schemas\.android\.com|www\.w3\.org|localhost|127\.0\.0\.1|\$)"
    r"[\w-]+\.[\w.-]+",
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
        chunk = data[at + 8:at + 8 + length]
        if kind == b"tEXt":
            out.append(chunk.decode("latin-1").replace("\0", ": "))
        elif kind == b"zTXt":
            key, _, rest = chunk.partition(b"\0")
            out.append(key.decode("latin-1") + ": " + zlib.decompress(rest[1:]).decode("latin-1", "replace"))
        elif kind == b"iTXt":
            key, _, rest = chunk.partition(b"\0")
            flag, rest = rest[0], rest[2:]
            _, _, rest = rest.partition(b"\0")
            _, _, rest = rest.partition(b"\0")
            out.append(key.decode("latin-1") + ": " + (zlib.decompress(rest) if flag else rest).decode("utf8", "replace"))
        at += 12 + length
    return "\n".join(out)


def text_of(p):
    """What pass 5 reads of a file: source as it is; a font's name table; a picture's text chunks."""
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


# ------------------------------------------------------------------ 6: constants

NUMBER = re.compile(r"(?<![\w.])(\d+\.\d+|\d+)(?:[fFdDlL]|UL|ul)?(?![\w.])")


def significant(v):
    """The number as a key, or None when it says too little to be a sign: under three significant digits."""
    digits = v.replace(".", "").lstrip("0").rstrip("0") if "." in v else v.lstrip("0").rstrip("0")
    if len(digits) < 3:
        return None
    return str(float(v)) if "." in v else str(int(v))


def numbers(p, text):
    return {k for k in (significant(m.group(1)) for m in NUMBER.finditer(strip_comments(p, text))) if k}


def pass_constants(refs, main):
    mine = collections.defaultdict(set)
    for p in main:
        for k in numbers(p, read(p)):
            mine[k].add(p)
    found = collections.defaultdict(set)
    for r in refs:
        if not r.endswith(CODE):
            continue
        for k in numbers(r, read(r)) & mine.keys():
            found[k].add(r)
    return [(k, sorted(found[k]), sorted(mine[k])) for k in sorted(found, key=float)]


# ------------------------------------------------------------------ known overlaps, and the report

def esc(key):
    """A key as known.tsv holds it: one line, no tabs."""
    return key.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")


# The kinds a reviewed row gives (known.tsv's header says what each means). A row with anything else, such as the REVIEW
# that --write-known leaves, has not been judged yet. The reader's kinds that fit a notes app (standard, word, name,
# idiom, platform, licensed) plus textbook, for an algorithm or a constant any textbook gives the same way.
KINDS = {"standard", "word", "name", "idiom", "platform", "licensed", "textbook"}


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
    ap.add_argument("--refs", required=True, help="folder holding the reference folders (REFERENCES)")
    ap.add_argument("--app", default=os.path.join(ROOT, "app", "src"), help="the app's sources (default: app/src)")
    ap.add_argument("--details", action="store_true", help="print every overlap, not only the new ones")
    ap.add_argument("--write-known", action="store_true", help="add new overlaps to known.tsv as REVIEW")
    a = ap.parse_args()

    refs = references(a.refs)
    a.refs, a.app = os.path.abspath(a.refs), os.path.abspath(a.app)
    rel = lambda p: os.path.relpath(p, a.app) if p.startswith(a.app + os.sep) else os.path.relpath(p, a.refs)
    ours = files(a.app, (".kt", ".java", ".xml"))
    # pass 5 also reads what ships beside the code: the font files, their licence text, any pictures
    shipped = ours + files(a.app, (".ttf", ".otf", ".txt", ".png"))
    main_code = files(os.path.join(a.app, "main"), (".kt", ".java"))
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

    def folders(paths):
        """Which reference projects a hit came from: the first folder of each path."""
        return ", ".join(sorted({rel(r).split(os.sep)[0] for r in paths}))

    print("== 1 literals: %d reference files against %d of ours" % (len(refs), len(ours)))
    keys = []
    for v, r, where in pass_literals(refs, ours):
        keys.append(v)
        report("literal", v, "%r  %s -> %s" % (v[:80], rel(r), ", ".join(rel(w) for w in where[:3])))
    tally("literal", keys)

    for n in (6, 5):
        print("== 2 shingles of %d words" % n)
        keys = []
        for s, r, p in pass_shingles(refs, [f for f in ours if f.endswith((".kt", ".xml"))], n):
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

    print("== 4 code runs of %d tokens our code shares with a reference's code" % RUN)
    keys = []
    for run, pairs in pass_runs(refs, [f for f in ours if f.endswith((".kt", ".java"))], RUN):
        keys.append(run)
        report("run%d" % RUN, run, "%s  (%s <-> %s)" % (run, ", ".join(sorted({rel(p) for p, _ in pairs})),
                                                   folders(r for _, r in pairs)))
    tally("run%d" % RUN, keys)

    print("== 5 markers of someone else's code")
    keys = []
    for m, p, i, line in pass_markers(sorted(shipped)):
        key = "%s|%s" % (rel(p), m)
        keys.append(key)
        report("marker", key, "%s:%d  %s" % (rel(p), i, line))
    tally("marker", keys)

    print("== 6 constants of three significant digits or more that our main code and a reference's code both use")
    keys = []
    for k, theirs, mine in pass_constants(refs, main_code):
        keys.append(k)
        report("const", k, "%s  %s <-> %s" % (k, ", ".join(rel(p) for p in mine[:3]), folders(theirs)))
    tally("const", keys)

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
