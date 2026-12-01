#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
The provenance sweep for OUR Android 17 system layer on the Boox Go 7: the panel daemon and its helper tools, the boot
scripts and init files, the image recipe and the scripts around it, the overlays, and the E-Ink Settings priv-app with
its quick panel. It looks for anything in them that came from the projects we read, or from decompiled vendor code,
rather than from us. Ported on 2026-09-26 from BookedNotes' sweep (apps/inknotes/docs/provenance/sweep.py), itself
ported from BookedReader's (apps/reader/docs/provenance/sweep.py), which is where the method and known.tsv come from.
What changed for the system layer: our side is C, shell, init files, Python, XML and Kotlin, not one app's sources; every
reference file is read once and all passes run on it (52,199 files read on 2026-09-26, about three minutes); four passes
are new (4b shapes, 7 blobs, 8 bake list, 9 icons).

    python3 docs/provenance-system/sweep.py --refs /path/to/sys-refs [--details] [--write-known] [--list FILE]
                                            [--vendor DIR ...]

--refs holds the reference projects, which are not kept in this repo (several have no licence, and some are decompiled
vendor code). Each folder is read with the file kinds REFERENCES gives it, symlinks followed; a folder that is not there
is skipped, so a smaller refs folder still works. docs/provenance-system.md lists each folder, what it is, its commit
and licence, and how to fetch it again. A reference file larger than MAX_REF bytes is skipped and counted (decompiled
R.java tables, generated code).

Our side is OURS (every pass) and MARKERS_ONLY (pass 5 only: the lab and push scripts beside the recipe). Paths are
globs from the repo root; anything under a build/ or .gradle/ folder is left out. Passes 3 and 6 read our main code: our
code files without the settings app's unit tests (TESTS).

Ten passes (docs/provenance-system.md says why each):
    1 literals     every quoted string of 4 or more characters in a reference file that is also a whole string in ours
    2 shingles     runs of 5 and of 6 words (code and comments alike, import and include lines left out) that a
                   reference file and one of ours share
    3 identifiers  names of two words or more and 6 characters or more (snake_case and camelCase folded together,
                   strings and comments left out) that a reference defines and our main code defines too, except what
                   ours overrides; for a function defined in both, the share of our body's 4-token runs its body has
    4 code runs    runs of 16 code tokens our code shares with a reference's code, after the spelling that differs
                   between Kotlin, Java and C (val, float, unsigned, semicolons, 0.5f) is taken out
    4b shapes      runs of SHAPE code tokens with every name blinded (only keywords, numbers, operators and the
                   positions of strings kept): the pass that sees a transliteration whose names were all changed.
                   Listed only where our run is also free of the everyday shapes (it must carry a number other than
                   0, 1 or 2, or a hexadecimal constant)
    5 markers      licence headers, copyright lines, "copied from", "adapted from" and the like, author tags, and
                   outside links, anywhere in ours (and in the text chunks of our pictures)
    6 constants    numbers with three significant digits or more (decimal, or hexadecimal 0x100 and up read as their
                   value) that our main code and a reference's code both use
    7 blobs        every binary file in our tree (pictures, the waveform, prebuilt helpers, APKs kept beside the
                   overlays): its sha256, and whether the same bytes are in a vendor tree (--vendor, default VENDOR)
    8 bake list    every file the image recipes (scripts/gsi/patch-aosp17.py, patch-los.py) put into the image from
                   outside our sources: its sha256 and, in known.tsv, where it comes from and under what licence
    9 icons        every vector drawable of ours (pathData), its numbers in runs of 6 against every icon of the icon
                   sets in ICONS (Material Icons as Android vectors and as SVG): the best share of our runs one icon
                   has, listed from 10 %. 30 % or more is a drawing that follows that icon, to read side by side

Every overlap found is looked up in known.tsv (next to this script), where each one that was reviewed is kept with the
reason it is not copied code. The summary counts what is known and what is new; anything new is for a person to read.
--write-known adds the new ones to known.tsv marked "REVIEW", for that person to judge. A REVIEW row is not a reviewed
one: until a person gives it one of the kinds (KINDS) and a reason, it is listed as REVIEW, counted as new, and the run
exits 1. A kind of "rewrite" is a reviewed row that says the code follows a reference and must be rewritten (a finding
in reports/sweep-2026-09-26/prov-system.md): it is listed as REWRITE and keeps the exit at 1 until the rewrite takes
the overlap away and the row is deleted.
"""
import argparse, collections, glob, hashlib, os, re, struct, sys, zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
KNOWN = os.path.join(HERE, "known.tsv")
MAX_REF = 2_000_000

# ------------------------------------------------------------------ our side

OURS = [
    # the panel daemon: the deployed source (binary cf6756f7) and the larger rolled-back variant
    "tools/epdbridge/cleanbuild/epdbridge.c", "tools/epdbridge/epdbridge.c",
    # its helper tools and probes, the settings command line, the ring test, the BPF map maker, the network shim
    "tools/epdbridge/*.c", "tools/epdctl/epdctl.c", "tools/eringtest/eringtest.c", "tools/bpfmapmk/bpfmapmk.c",
    "tools/fakeuname/fakeuname.c", "tools/touch/gen.py", "tools/touch/swipe.sh",
    # init and boot
    "tools/epdbridge/epdbridge.rc", "tools/epdbridge/booxboot.rc", "tools/epdbridge/booxboot.sh",
    "tools/epdbridge/booxtheme.sh", "tools/epdbridge/booxcharger.sh", "tools/epdbridge/build.sh",
    "tools/play-cert-spoof.sh",
    # small files the recipe bakes from our tree
    "tools/epdbridge/privapp-permissions-epdsettings.xml", "tools/epdbridge/android.software.live_wallpaper.xml",
    "tools/epdbridge/hosts", "tools/onyx-profile.env", "tools/pixel-profile-a17-beta.env", "tools/pixel-profile.env",
    # the image recipe and its kit
    "scripts/gsi/patch-aosp17.py", "scripts/gsi/patch-los.py", "scripts/gsi/patch-gsi.py", "scripts/gsi/dex-patch.py",
    "scripts/gsi/build-super.py", "scripts/gsi/flash.py", "scripts/gsi/gsikit.py", "scripts/gsi/backup.py",
    "scripts/gsi/restore.py",
    # byte patchers, waveform, splash, OTA keys
    "tools/patch-systemui-battery.py", "tools/patch-launcher-rotation.py", "tools/waveform/wbfdecode.py",
    "tools/wbfinfo.py", "tools/splash-gen.py", "tools/boox-key-extract.py", "tools/boox-key-scan.py",
    # EDL, Sahara and recovery clients
    "scripts/13-recover.py", "scripts/14-sahara-kick.py", "scripts/16-usbreset.py", "scripts/19-autocycle.py",
    "scripts/20-fastwatch.py", "scripts/21-recovery-to-edl.py", "scripts/22-inspect-ota.py", "scripts/23-sideload.py",
    "scripts/FIX.py", "tools/edl-watch.py",
    # overlays: manifests, values, and the partition overlay config
    "overlays/*/AndroidManifest.xml", "overlays/*/res/**/*.xml", "overlays/config/config.a17.xml",
    "overlays/config/config.xml",
    # the E-Ink Settings priv-app (the quick panel is QuickPanelActivity.kt)
    "apps/epdsettings/app/src/**/*.kt", "apps/epdsettings/app/src/**/*.xml", "apps/epdsettings/app/src/**/*.png",
]
# Pass 5 only: the lab, probe and push scripts that sit beside the recipe and never go into the image.
MARKERS_ONLY = ["tools/*.sh", "scripts/*.sh", "scripts/gsi/*.sh", "scripts/gsi/*.py", "tools/*.py", "scripts/*.py"]
TESTS = "apps/epdsettings/app/src/test/"
# Pass 7: binary files kept in our tree.
BLOBS = ["tools/epdbridge/icons/*", "tools/epdbridge/*.pgm", "tools/waveform/*.wbf", "tools/fakeuname/*.so",
         "overlays/*/res/**/*.png", "overlays/*/*.apk", "apps/epdsettings/app/src/**/*.png"]
# Pass 7: vendor trees whose files the blobs are hashed against (same size first, then sha256). Read only.
VENDOR = [os.path.join(ROOT, "downloads/fw-extract/mined"), os.path.join(ROOT, "downloads/onyx-sdk"),
          os.path.join(ROOT, "downloads/go7-framework"),
          os.path.expanduser("~/Desktop/bigme_discovery/firmware/extracted"),
          os.path.expanduser("~/Desktop/bigme_discovery/firmware/boot-unpacked")]
RECIPES = ["scripts/gsi/patch-aosp17.py", "scripts/gsi/patch-los.py"]
# Pass 9: our vector drawables, and the icon sets (folders under --refs) they are compared with.
VECTORS = ["apps/epdsettings/app/src/main/res/drawable/*.xml", "overlays/*/res/drawable*/*.xml"]
ICONS = [("material-icons-v3", (".xml",)), ("material-icons", (".svg",)), ("quicksettings", (".xml",))]
ICON_RUN = 6


def read(p):
    with open(p, encoding="utf8", errors="replace") as f:
        return f.read()


def expand(patterns):
    out = set()
    for pat in patterns:
        for p in glob.glob(os.path.join(ROOT, pat), recursive=True):
            if os.path.isfile(p) and "/build/" not in p and "/.gradle/" not in p and not p.endswith(".DS_Store"):
                out.add(p)
    return sorted(out)


def files(base, exts, skip=("/build/", "/.git/", "/test/", "/tests/", "/androidTest/")):
    out = []
    for d, dirs, names in os.walk(base, followlinks=True):
        if "/.git" in d:
            continue
        for n in names:
            p = os.path.join(d, n)
            named = tuple(e for e in exts if e)
            if ((named and n.endswith(named)) or ("" in exts and "." not in n)) and not any(s in p for s in skip):
                out.append(p)
    return sorted(out)


C = (".c", ".h", ".cc", ".cpp", ".hpp")
JVM = (".kt", ".java")
SH = (".sh", ".rc")
DOC = (".md", ".txt")
# folder: file kinds read. Test folders are left out (skip above), as in the app sweeps.
REFERENCES = [
    # e-ink panel code, framebuffers, waveform files
    ("koreader", (".lua",)),                                   # KOReader frontend (device code in frontend/device)
    ("koreader-base", C + (".lua",)),                          # KOReader's C base: mxcfb headers, framebuffer code
    ("koreader-launcher", JVM + C),                            # KOReader's Android launcher: e-ink controllers, JNI
    ("rm2fb", C + SH + (".py",)),                              # ddvk's reMarkable 2 framebuffer server
    ("einkbro", JVM),                                          # EinkBro browser
    ("inkwave", C + (".py",) + DOC),                           # fread's .wbf decoder
    ("py-waveform-parser", (".py",) + DOC),                    # aceisace's Python .wbf parser
    ("glider", C + (".py",) + SH),                             # Modos Glider (its waveform tools)
    ("epdiy", C + (".py",)),                                   # epdiy (its waveform scripts)
    ("k3libre", (".py", ".pl", ".sh", ".txt", ".c")),          # Kindle 3 notes, waveform text
    ("epd-helper", C),                                         # Samuel Holland's drm_epd_helper.c (PVI .wbf parsing)
    ("nxp-imx", C),                                            # NXP mxcfb.h and the EPDC v2 driver
    ("linux-uapi", C),                                         # Linux uapi headers the daemon and tools include
    # Android system: AOSP, phh / TrebleDroid, root and Play integrity
    ("aosp-connectivity", C + JVM + (".rc",)),                 # NetBpfLoad, BpfMap and the rest
    ("aosp-bpf", C + (".rc",)),                                # the older system/bpf loader
    ("aosp-recovery", C + (".rc", ".py")),                     # minui's DRM backend, the charger
    ("aosp-core", (".rc", ".md")),                             # init's README and init.rc, ueventd.rc
    ("aosp-sepolicy", (".te",)),                               # su.te
    ("phh-device", C + JVM + SH + (".py", ".xml", ".te", ".mk")),
    ("td-device", C + JVM + SH + (".py", ".xml", ".te", ".mk")),
    ("td-overlay", (".xml",)),                                 # TrebleDroid's vendor_hardware_overlay
    ("phh-experimentations", SH + (".py", ".md")),
    ("td-experimentations", SH + (".py", ".md")),
    ("phh-live", ("",) + SH),                                  # phh's rw-system.sh as the LineageOS build ran it, and our patched copy
    ("ponces", SH + (".patch", ".xml", ".mk")),
    ("misterztr", SH + (".patch",)),
    ("andyyan", SH + (".xml",)),
    ("magisk", C + (".rs", ".sh", ".kt", ".java")),
    ("pif-fork", SH + JVM + C + (".prop", ".json")),
    ("safetynet-fix", SH + JVM + C),
    ("go7-device", SH + (".mk", ".py", ".xml", "")),           # idovitz's Go 7 device tree
    ("boox-ams-fix", SH + (".prop",)),
    ("palma2-root", DOC + SH), ("air4c-root", DOC + SH), ("hisense-a9", DOC + SH),
    ("hibreak-patching", JVM + C + (".xml", ".rc", ".te")),    # vbbot's e-ink patching service and daemon (Hibreak Pro)
    ("a9-patching", JVM + (".xml", ".py")),                    # damianmqr's e-ink patching service (Hisense A9)
    ("quicksettings", JVM + (".xml",)),                        # Ratul Hasan's QuickSettings
    ("Boox-EinkDraw", JVM), ("OnyxAndroidDemo", JVM),
    # flashing, EDL, OTA, splash and dex tools
    ("edl", (".py",)), ("openpst", C), ("libopenpst", C),
    ("decryptBooxUpdateUpx", (".py",)), ("GetBooxUpxKeysApp", JVM),
    ("ota-extract", (".py",)), ("payload-dumper", (".py",)), ("payload-dumper-go", (".go",)), ("lpunpack", (".py",)),
    ("fp-splash", (".py",)), ("grub4android-build", (".py",)), ("qcom-splashtool", (".py",)),
    ("androguard", (".py",)), ("smali", (".java",)), ("dexrepair", C),          # dex readers and checksum fixers
    # decompiled vendor code, read only
    ("onyx-sdk", (".java",)), ("onyx-device", (".java",)), ("onyx-base", (".java",)), ("go7-framework", (".java",)),
    ("onyx-stock", SH + (".xml", ".prop", ".conf", ".cil", "")),  # the stock Go 7 firmware's init scripts, XML, props
    ("onyx-stock-jadx", (".java",)),                           # stock SystemUI, Settings, kcb, floatingbutton, framework
    ("bigme", (".java", ".h", ".md", ".py", ".sh", ".awk", ".txt")),   # Bigme framework, XrzSettings, kernel headers, xNote, our study
]


GROUPED = {"bigme", "onyx-stock-jadx", "material-icons-v3"}


def references(refs):
    out = []
    for folder, exts in REFERENCES:
        out += files(os.path.join(refs, folder), exts)
    if not out:
        sys.exit("no reference files under " + refs + " (expected some of " +
                 ", ".join(f + "/" for f, _ in REFERENCES) + ")")
    return out


def ext(p):
    e = os.path.splitext(p)[1]
    return e if e else ""


# ------------------------------------------------------------------ language

HASH_LANGS = (".py", ".sh", ".rc", ".env", ".mk", ".te", ".conf", ".prop", ".pl", ".yml", ".cfg", "")
COMMENTS = {".lua": r"--\[\[.*?\]\]|--[^\n]*", ".cil": r";[^\n]*", ".xml": r"<!--.*?-->"}
for _e in HASH_LANGS:
    COMMENTS[_e] = r"(?<![\w$'\"{])#(?![!{])[^\n]*"
C_COMMENTS = r"//[^\n]*|/\*.*?\*/"
CODE = C + JVM + (".py", ".sh", ".rc", ".lua", ".go", ".rs", ".te", ".cil", ".mk", ".pl", "")

STRING = re.compile(r'"((?:[^"\\\n]|\\.)*)"|\'((?:[^\'\\\n]|\\.)*)\'|`((?:[^`\\]|\\.)*)`')
TRIPLE = re.compile(r'"""(.*?)"""|\'\'\'(.*?)\'\'\'', re.S)
IMPORTS = re.compile(r"(?m)^[ \t]*(?:import|package|#include|#import|using|from\s+[\w.]+\s+import)\b[^\n]*$")
TOKEN = re.compile(r'"(?:[^"\\\n]|\\.)*"|\'(?:[^\'\\\n]|\\.)*\'|[A-Za-z_$][\w$]*|0[xX][0-9a-fA-F]+|\d+(?:\.\d+)?[fFdDlLuU]*|[^\s\w]')


def is_code(p):
    return ext(p) in CODE


def strip_comments(p, text):
    text = STRING.sub('""', TRIPLE.sub('""', text))
    return re.sub(COMMENTS.get(ext(p), C_COMMENTS), "", text, flags=re.S)


def literals(text):
    out = set()
    for m in TRIPLE.finditer(text):
        out.add(next(g for g in m.groups() if g is not None))
    for m in STRING.finditer(TRIPLE.sub('""', text)):
        out.add(next(g for g in m.groups() if g is not None))
    return out


def words(text):
    return re.findall(r"[a-z0-9_]+", IMPORTS.sub("", text).lower())


def shingles(ws, n):
    return {" ".join(ws[i:i + n]) for i in range(len(ws) - n + 1)}


def fold(name):
    return name.replace("_", "").lower()


DEFINES = [
    re.compile(r"\b(?:fun|val|var|class|object|interface)\s+(?:[A-Za-z_][\w.]*\.)?([A-Za-z_]\w{5,})"),   # Kotlin
    re.compile(r"\bfunction\s+(?:[\w.:]*[.:])?([A-Za-z_]\w{5,})"),                                        # Lua, shell
    re.compile(r"\blocal\s+([A-Za-z_]\w{5,})\s*="),                                                        # Lua
    re.compile(r"\b(?:class|interface|enum|struct|union)\s+([A-Za-z_]\w{5,})"),                             # Java, C, C++
    re.compile(r"\b(?:async\s+)?def\s+([A-Za-z_]\w{5,})\s*\("),                                               # Python
    re.compile(r"(?m)^[ \t]*([A-Za-z_]\w{5,})\s*\(\)\s*\{"),                                                  # shell
    re.compile(r"(?m)^service\s+([A-Za-z_][\w.-]{5,})\s"),                                                    # init .rc
    re.compile(r"(?m)^#\s*define\s+([A-Za-z_]\w{5,})"),                                                       # C macro
    # a method or function with a return type before it (Java, C, C++, Go-less)
    re.compile(r"^[ \t]*(?:(?:public|private|protected|static|final|synchronized|abstract|native|inline|virtual"
               r"|const|extern|unsigned)\s+)*(?!return\b|new\b|else\b|throw\b|await\b|case\b)"
               r"[\w<>\[\],.?*&:]+[ \t*&]+(?:\w+::)?([A-Za-z_]\w{5,})\s*\([^;{)]*\)\s*(?:const\s*)?"
               r"(?:throws\s+[\w.,\s]+)?\{", re.M),
]
OVERRIDE = re.compile(r"\boverride\s+(?:fun|val|var)\s+([A-Za-z_]\w*)")


def defined(text):
    return {m.group(1) for d in DEFINES for m in d.finditer(text)}


def compound(name):
    return bool(re.search(r"[a-z0-9][A-Z]|[A-Za-z0-9]_[A-Za-z0-9]", name))


def body(text, name, n=60):
    e = re.escape(name)
    m = re.search(r"\b(?:fun|function|def)\s+(?:[\w.:]*[.:])?" + e + r"\b|^[ \t]*" + e + r"\s*\(\)\s*\{"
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


# Spelling that differs between Kotlin, Java and C for the same line: declarations, primitive types, qualifiers and
# semicolons go, a number loses its f, L or U, "this." goes. What is left is the expression a transliteration keeps.
DROP = {"val", "var", "final", "float", "int", "double", "long", "boolean", "short", "byte", "char", "const", "auto",
        "static", "private", "public", "protected", "internal", "override", "new", "local", ";", "unsigned", "signed",
        "inline", "volatile", "register", "extern"}
RUN = 16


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
                t = t.rstrip("fFdDlLuU") if not t.lower().startswith("0x") else t.lower()
            elif t[0] in "\"'":
                t = "S"
            out.append(t)
        i += 1
    return out


KEYWORDS = {"if", "else", "for", "while", "do", "return", "break", "continue", "case", "switch", "default", "sizeof", "struct",
            "union", "enum", "goto", "fun", "when", "in", "is", "as", "def", "elif", "not", "and", "or", "lambda", "try",
            "catch", "except", "finally", "throw", "raise", "true", "false", "null", "None", "True", "False", "until",
            "then", "fi", "done", "esac", "with", "yield", "import", "class", "object", "void", "char", "this", "self"}
SHAPE = 32


def shape_tokens(p, text):
    """code_tokens with every name that is not a keyword blinded to I."""
    return [t if (t in KEYWORDS or not (t[0].isalpha() or t[0] in "_$")) else "I" for t in code_tokens(p, text)]


def telling(run):
    """A shape worth listing: it carries a number other than 0, 1 and 2, or a hexadecimal constant."""
    return any((t[0].isdigit() and t not in ("0", "1", "2")) for t in run)


NUMBER = re.compile(r"(?<![\w.])(0[xX][0-9a-fA-F]+|\d+\.\d+|\d+)(?:[fFdDlLuU]{0,3})(?![\w.])")


def significant(v):
    """The number as a key, or None when it says too little to be a sign: under three significant digits. A hex
    number counts from 0x100 and is keyed by its value, so 0x8000 in C and 32768 in Java meet."""
    if v[:2].lower() == "0x":
        n = int(v, 16)
        return str(n) if n >= 0x100 else None
    digits = v.replace(".", "").lstrip("0").rstrip("0") if "." in v else v.lstrip("0").rstrip("0")
    if len(digits) < 3:
        return None
    return str(float(v)) if "." in v else str(int(v))


def numbers(p, text):
    return {k for k in (significant(m.group(1)) for m in NUMBER.finditer(strip_comments(p, text))) if k}


# ------------------------------------------------------------------ 5: markers

MARKERS = re.compile(
    r"copyright|\(c\)\s*\d{4}|spdx-license|licensed under|permission is hereby granted|gnu (affero |lesser )?general public"
    r"|@author|copied from|adapted from|ported from|translated from|taken from|lifted from|based on (the )?code"
    r"|stackoverflow|github\.com|gitlab\.com|googlesource\.com"
    r"|https?://(?!(?:[\w-]+\.)*example(?:\.com)?\b|schemas\.android\.com|www\.w3\.org|localhost|127\.0\.0\.1|\$)"
    r"[\w-]+\.[\w.-]+",
    re.I)


def png_text(data):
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
    if p.endswith(".png"):
        with open(p, "rb") as f:
            data = f.read()
        return png_text(data) if data[:8] == b"\x89PNG\r\n\x1a\n" else ""
    return read(p)


# ------------------------------------------------------------------ 7 and 8: blobs and the bake list

def sha256(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for blk in iter(lambda: f.read(1 << 20), b""):
            h.update(blk)
    return h.hexdigest()


def vendor_matches(blobs, roots):
    """{our path: [vendor paths with the same bytes]}: same size first, then sha256 (read only)."""
    by_size = collections.defaultdict(list)
    for p in blobs:
        by_size[os.path.getsize(p)].append(p)
    want = {p: sha256(p) for p in blobs}
    out = collections.defaultdict(list)
    for root in roots:
        for d, _, names in os.walk(root, followlinks=False):
            for n in names:
                v = os.path.join(d, n)
                try:
                    s = os.path.getsize(v)
                except OSError:
                    continue
                if s in by_size and not os.path.islink(v):
                    h = sha256(v)
                    for p in by_size[s]:
                        if want[p] == h:
                            out[p].append(v)
    return want, out


BAKE_REF = re.compile(r'f"\{(BASE|TRANSPLANT)\}/([^"{}]+)"')


def bake_list():
    """Every local file a recipe names as {BASE}/... or {TRANSPLANT}/..., that exists and is not one of our sources."""
    transplant = os.path.join(ROOT, "downloads/gsi/a17/transplant")
    found = set()
    for r in RECIPES:
        for kind, rel in BAKE_REF.findall(read(os.path.join(ROOT, r))):
            p = os.path.join(ROOT if kind == "BASE" else transplant, rel)
            if os.path.isfile(p):
                found.add(os.path.normpath(p))
    found |= set(glob.glob(os.path.join(ROOT, "overlays/*/build/BooxOs*Overlay.apk")))
    ours = set(expand(OURS))
    return sorted(p for p in found if p not in ours)


# ------------------------------------------------------------------ 9: icons

PATH_NUM = re.compile(r"-?\d*\.?\d+(?:e-?\d+)?")


def path_numbers(text):
    """The numbers of every path in a vector drawable (pathData) or an SVG (d), rounded to 0.01, in order."""
    ds = re.findall(r'pathData="([^"]*)"', text) + re.findall(r'\sd="([^"]*)"', text)
    return [round(float(x), 2) for x in PATH_NUM.findall(" ".join(ds))]


def pass_icons(refs):
    index = collections.defaultdict(set)
    for folder, exts in ICONS:
        for r in files(os.path.join(refs, folder), exts, skip=("/.git/",)):
            v = path_numbers(read(r))
            for i in range(len(v) - ICON_RUN + 1):
                index[tuple(v[i:i + ICON_RUN])].add(r)
    out = []
    for p in expand(VECTORS):
        v = path_numbers(read(p))
        runs = {tuple(v[i:i + ICON_RUN]) for i in range(len(v) - ICON_RUN + 1)}
        if not runs:
            continue
        count = collections.Counter(r for g in runs for r in index.get(g, ()))
        best, n = min(count.items(), key=lambda kv: (-kv[1], kv[0])) if count else (None, 0)   # ties: the first path
        out.append((p, len(runs), best, n / len(runs)))
    return out


# ------------------------------------------------------------------ known overlaps

def esc(key):
    return key.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")


# The kinds a reviewed row gives (known.tsv's header says what each means). "rewrite" is reviewed but not accepted.
KINDS = {"standard", "word", "name", "idiom", "platform", "abi", "format", "licensed", "textbook", "ours", "data",
         "upstream", "vendor", "rewrite"}


def reviewed(reason):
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


# ------------------------------------------------------------------ the run

def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--refs", required=True, help="folder holding the reference folders (REFERENCES)")
    ap.add_argument("--details", action="store_true", help="print every overlap, not only the new ones")
    ap.add_argument("--write-known", action="store_true", help="add new overlaps to known.tsv as REVIEW")
    ap.add_argument("--vendor", nargs="*", default=VENDOR, help="vendor trees for pass 7 (default: VENDOR)")
    ap.add_argument("--list", metavar="FILE", help="also write every overlap as method, key, state, context (TSV), "
                                                  "for the person reviewing known.tsv")
    a = ap.parse_args()

    a.refs = os.path.abspath(a.refs)
    refs = references(a.refs)
    rel = lambda p: os.path.relpath(p, ROOT) if p.startswith(ROOT + os.sep) else os.path.relpath(p, a.refs)
    ours = expand(OURS)
    ours_text = [p for p in ours if not p.endswith(".png")]
    main_code = [p for p in ours_text if is_code(p) and TESTS not in p]
    known = load_known()
    new, summary, listing = [], [], []

    # our indexes, built once
    my_lit = collections.defaultdict(set)
    my_sh = {5: collections.defaultdict(set), 6: collections.defaultdict(set)}
    my_def = collections.defaultdict(list)          # folded name -> [(path, name, body)]
    my_run = collections.defaultdict(set)
    my_shape = collections.defaultdict(set)
    my_num = collections.defaultdict(set)
    for p in ours_text:
        t = read(p)
        for v in literals(t):
            if len(v.strip()) >= 4:
                my_lit[v].add(p)
        ws = words(t)
        for n in (5, 6):
            for s in shingles(ws, n):
                my_sh[n][s].add(p)
        if is_code(p):
            toks = code_tokens(p, t)
            for i in range(len(toks) - RUN + 1):
                my_run[tuple(toks[i:i + RUN])].add(p)
            sh = shape_tokens(p, t)
            for i in range(len(sh) - SHAPE + 1):
                g = tuple(sh[i:i + SHAPE])
                if telling(g):
                    my_shape[g].add(p)
        if p in main_code:
            c = strip_comments(p, t)
            for name in defined(c) - set(OVERRIDE.findall(c)):
                if compound(name):
                    my_def[fold(name)].append((p, name, body(c, name)))
            for k in numbers(p, t):
                my_num[k].add(p)

    # every reference file read once, all passes on it
    hit_lit = collections.defaultdict(set)          # value -> reference files
    hit_sh = {5: collections.defaultdict(set), 6: collections.defaultdict(set)}   # (ours, shingle) -> refs
    hit_def = []
    hit_run = collections.defaultdict(set)
    hit_shape = collections.defaultdict(set)
    hit_num = collections.defaultdict(set)
    skipped = 0
    for r in refs:
        try:
            if os.path.getsize(r) > MAX_REF:
                skipped += 1
                continue
        except OSError:
            continue
        t = read(r)
        for v in literals(t):
            if v in my_lit:
                hit_lit[v].add(r)
        ws = words(t)
        for n in (5, 6):
            for s in shingles(ws, n):
                for p in my_sh[n].get(s, ()):
                    hit_sh[n][(p, s)].add(r)
        if is_code(r):
            c = strip_comments(r, t)
            for name in defined(c):
                f = fold(name)
                if compound(name) and f in my_def:
                    their = body(c, name)
                    for p, mine, mb in my_def[f]:
                        hit_def.append((f, r, p, mine, name, likeness(mb, their)))
            toks = code_tokens(r, t)
            for i in range(len(toks) - RUN + 1):
                g = tuple(toks[i:i + RUN])
                if g in my_run:
                    hit_run[g].add(r)
            sh = [x if (x in KEYWORDS or not (x[0].isalpha() or x[0] in "_$")) else "I" for x in toks]
            for i in range(len(sh) - SHAPE + 1):
                g = tuple(sh[i:i + SHAPE])
                if g in my_shape:
                    hit_shape[g].add(r)
            for k in numbers(r, t):
                if k in my_num:
                    hit_num[k].add(r)

    def report(method, key, line):
        key = esc(key)
        reason = known.get((method, key))
        kind = (reason or "").partition(":")[0].strip()
        state = ("REWRITE" if kind == "rewrite" else "known") if reviewed(reason) else "NEW" if reason is None else "REVIEW"
        if state != "known":
            new.append((method, key))
        if a.details or state != "known":
            print("  %-7s %s%s" % (state, line, "" if reason is None else "   [" + reason + "]"))
        listing.append((method, key, state, esc(line)))

    def kind_of(reason):
        return reason.split(":")[0] if reviewed(reason) else "NEW" if reason is None else "REVIEW"

    def tally(method, keys):
        seen = sorted({esc(k) for k in keys})
        summary.append((method, len(seen), dict(collections.Counter(kind_of(known.get((method, k))) for k in seen))))

    def folders(paths):
        """Which reference projects a hit came from: the first folder of each path (two levels for the folders
        that group several sources, such as bigme/study, which is our own study, beside Bigme's code)."""
        def top(r):
            parts = rel(r).split(os.sep)
            return os.sep.join(parts[:2]) if parts[0] in GROUPED and len(parts) > 2 else parts[0]
        return ", ".join(sorted({top(r) for r in paths}))

    print("== reference files read: %d (%d over %d bytes skipped); ours: %d files, %d of them main code"
          % (len(refs) - skipped, skipped, MAX_REF, len(ours), len(main_code)))

    print("== 1 literals")
    keys = []
    for v in sorted(hit_lit):
        keys.append(v)
        report("literal", v, "%r  %s -> %s" % (v[:80], folders(hit_lit[v]), ", ".join(rel(w) for w in sorted(my_lit[v])[:3])))
    tally("literal", keys)

    for n in (6, 5):
        print("== 2 shingles of %d words" % n)
        keys = []
        for (p, s) in sorted(hit_sh[n]):
            key = "%s|%s" % (os.path.basename(p), s)
            keys.append(key)
            report("shingle%d" % n, key, "%s <-> %s: %s" % (rel(p), folders(hit_sh[n][(p, s)]), s))
        tally("shingle%d" % n, keys)

    print("== 3 identifiers our main code defines that a reference defines too (body likeness in brackets)")
    keys = []
    best = {}
    for f, r, p, mine, their, like in hit_def:
        keys.append(f)
        if f not in best or like > best[f][5]:
            best[f] = (f, r, p, mine, their, like)
    for f in sorted(best):
        _, r, p, mine, their, like = best[f]
        report("ident", f, "%s (%s) <-> %s (%s) [%d%%]" % (mine, rel(p), their, rel(r), round(like * 100)))
        if like >= 0.3 and not reviewed(known.get(("ident-body", f))):
            new.append(("ident-body", f))
            print("  BODY    %s: %d%% of our body's 4-token runs are in %s, to read side by side" % (mine, round(like * 100), rel(r)))
    tally("ident", keys)

    print("== 4 code runs of %d tokens our code shares with a reference's code" % RUN)
    keys = []
    for g in sorted(hit_run):
        run = " ".join(g)
        keys.append(run)
        report("run%d" % RUN, run, "%s  (%s <-> %s)" % (run, ", ".join(sorted(rel(p) for p in my_run[g])), folders(hit_run[g])))
    tally("run%d" % RUN, keys)

    print("== 4b shapes: runs of %d code tokens with every name blinded, our code against a reference's" % SHAPE)
    keys = []
    for g in sorted(hit_shape):
        run = " ".join(g)
        keys.append(run)
        report("shape%d" % SHAPE, run, "%s  (%s <-> %s)" % (run, ", ".join(sorted(rel(p) for p in my_shape[g])), folders(hit_shape[g])))
    tally("shape%d" % SHAPE, keys)

    print("== 5 markers of someone else's code")
    keys = []
    for p in sorted(set(ours) | set(expand(MARKERS_ONLY))):
        for i, line in enumerate(text_of(p).splitlines(), 1):
            for m in MARKERS.finditer(line):
                key = "%s|%s" % (rel(p), m.group(0).lower())
                keys.append(key)
                report("marker", key, "%s:%d  %s" % (rel(p), i, line.strip()[:160]))
    tally("marker", keys)

    print("== 6 constants of three significant digits or more that our main code and a reference's code both use")
    keys = []
    for k in sorted(hit_num, key=float):
        keys.append(k)
        report("const", k, "%s  %s <-> %s" % (k, ", ".join(rel(p) for p in sorted(my_num[k])[:3]), folders(hit_num[k])))
    tally("const", keys)

    print("== 7 blobs: binary files in our tree, hashed against the vendor trees")
    blobs = expand(BLOBS)
    want, same = vendor_matches(blobs, [v for v in a.vendor if os.path.isdir(v)])
    keys = []
    for p in blobs:
        key = rel(p)
        keys.append(key)
        where = same.get(p)
        report("blob", key, "%s  %s %d bytes%s" % (key, want[p][:16], os.path.getsize(p),
                                                  "  SAME BYTES AS " + ", ".join(where[:3]) if where else ""))
        if where and not reviewed(known.get(("blob-vendor", key))):
            new.append(("blob-vendor", key))
            print("  VENDOR  %s has the same bytes as a vendor file: a vendor binary in our tree" % key)
    tally("blob", keys)

    print("== 8 bake list: what the recipes put into the image from outside our sources")
    keys = []
    for p in bake_list():
        key = rel(p)
        keys.append(key)
        report("bake", key, "%s  %s %d bytes" % (key, sha256(p)[:16], os.path.getsize(p)))
    tally("bake", keys)

    print("== 9 icons: our vector drawables against the icon sets (share of our %d-number runs one icon has)" % ICON_RUN)
    keys = []
    for p, n, best, share in pass_icons(a.refs):
        if share < 0.1:
            continue
        key = rel(p)
        keys.append(key)
        report("icon", key, "%s  %d%% of %d runs in %s" % (key, round(share * 100), n, rel(best)))
    tally("icon", keys)

    print("\n== summary (distinct overlaps per pass, by the reason known.tsv gives; NEW, REVIEW and rewrite are open)")
    for method, count, kinds in summary:
        print("  %-9s %5d  %s" % (method, count, ", ".join("%s %d" % kv for kv in sorted(kinds.items())) or "none"))
    open_rows = set(new)
    print("  open (new, to review, or to rewrite): %d" % len(open_rows))
    if a.list:
        with open(a.list, "w", encoding="utf8") as f:
            for row in listing:
                f.write("\t".join(row) + "\n")
    fresh = sorted({k for k in new if k not in known})
    if a.write_known and fresh:
        with open(KNOWN, "a", encoding="utf8") as f:
            for method, key in fresh:
                f.write("%s\t%s\tREVIEW\n" % (method, key))
    return 1 if open_rows else 0


if __name__ == "__main__":
    sys.exit(main())
