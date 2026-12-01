#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
The provenance sweep for BookedClock (apps/clock), the clock app baked into our Android 17 image. It looks for anything
in the app that came from the clocks and pickers we read, or from Google Clock, rather than from us.

A thin wrapper, written 2026-09-26, around the system layer's sweep (docs/provenance-system/sweep.py): that script's
ten passes, its known.tsv rules and its exit code, pointed at the clock's sources and at the clock references. What the
wrapper sets or adds:

  - our side (OURS): all of apps/clock/app/src, main and test, code and resources, the three system XML files the
    image recipe bakes beside the APK, and the Gradle files; pass 5 also reads the notes and the push scripts;
  - the references (REFERENCES below, folders under --refs);
  - pass 1 also takes the text of <string> and <item> elements in XML as literals, so a label another clock keeps in
    its strings.xml is compared with the labels ours writes in Kotlin;
  - pass 7 hashes our binary files against the Google Clock backup (backups/google-clock-2026-09-23);
  - pass 8 lists what the image recipe takes from apps/clock that is not a source file (the built APK);
  - pass 9 compares our vector drawables with Material Icons, Feather, Lucide and Tabler;
  - pass 9b, new here: the icons Design.kt draws with Path calls, and the vector drawables again, point by point
    (every end point and control point, every circle as its centre and radius) against every icon of those sets.
    Pass 9's runs of numbers see a copied path string; they miss a drawing that follows an icon made of <circle>
    and <line> elements, or one retyped as moveTo and lineTo calls. Two measures: "points", the share of our icon's
    points one icon has exactly (listed from 10 %), and "near", the smaller of the two icons' shares of points within
    NEAR grid units of the other's (icons of NEAR_MIN points or more, listed from NEAR_LIST), which sees an icon drawn
    again over another with its numbers nudged. A near row of 75 % or more is a drawing to read side by side with
    that icon; P-1 of reports/sweep-2026-09-26/prov-clock.md was found so.

Google Clock is compared twice: its strings (google-clock, one quoted string a line, made from its dex and resource
dumps) and its code decompiled with jadx (google-clock-jadx), whose obfuscated names only the shape pass can see past.
Nothing is written anywhere but known.tsv (--write-known) and the --list file.

    python3 apps/clock/docs/provenance/sweep.py --refs /path/to/clock-refs
        [--details] [--write-known] [--list FILE] [--vendor DIR ...]

Every overlap is looked up in known.tsv next to this file (the kinds are in its header). The run prints anything new and
a summary per pass, and exits 1 while anything is new, marked REVIEW or marked rewrite; 0 when every overlap has its
reason. --details prints every overlap with its reason; --list FILE writes every overlap with its context (TSV);
--write-known adds the new ones to known.tsv as REVIEW, for a person to judge. apps/clock/docs/provenance.md says what
each reference folder is, where it comes from and how to fetch it again.
"""
import argparse, collections, importlib.util, math, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(HERE))))
KNOWN = os.path.join(HERE, "known.tsv")

# The system sweep, loaded as a module; no bytecode cache is written next to it.
sys.dont_write_bytecode = True
_spec = importlib.util.spec_from_file_location("provenance_system_sweep",
                                               os.path.join(ROOT, "docs/provenance-system/sweep.py"))
s = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(s)
assert os.path.samefile(s.ROOT, ROOT), "the system sweep and this one disagree about the repository root"

# ------------------------------------------------------------------ our side

CLOCK = "apps/clock/"
s.KNOWN = KNOWN
s.OURS = [
    CLOCK + "app/src/**/*.kt", CLOCK + "app/src/**/*.xml",          # the app, main and test, code and resources
    CLOCK + "system/*.xml",                                         # privapp permissions, sysconfig, default permissions
    CLOCK + "app/build.gradle.kts", CLOCK + "build.gradle.kts", CLOCK + "settings.gradle.kts",
    CLOCK + "gradle/libs.versions.toml", CLOCK + "gradle.properties",
]
s.TESTS = CLOCK + "app/src/test/"
# Pass 5 only: the notes, the push and check scripts, and Gradle's own wrapper files kept in the project.
s.MARKERS_ONLY = [CLOCK + "BUILD-STATE.md", "tools/a17-clock-push.sh", "tools/a17-clock-check.sh", CLOCK + "gradlew",
                  CLOCK + "gradle/wrapper/gradle-wrapper.properties"]
# Pass 7: binary files kept in the project, hashed against Google Clock's backup (the APKs it had on the device).
s.BLOBS = [CLOCK + "system/*.apk", CLOCK + "gradle/wrapper/*.jar"]
s.VENDOR = [os.path.join(ROOT, "backups/google-clock-2026-09-23")]
# Pass 9 and 9b: our vector drawables, and the icon sets they are compared with (folders under --refs).
s.VECTORS = [CLOCK + "app/src/main/res/drawable/*.xml"]
s.ICONS = [("material-icons-v3", (".xml",)), ("material-icons", (".svg",)), ("feather", (".svg",)),
           ("lucide", (".svg",)), ("tabler", (".svg",))]
DESIGN = CLOCK + "app/src/main/java/com/bookedos/clock/ui/Design.kt"

JVM = (".kt", ".java")
XML = (".xml",)
# folder: file kinds read (test folders left out, as in the other sweeps). docs/provenance.md gives commits and licences.
s.REFERENCES = [
    ("deskclock", JVM + XML),             # AOSP DeskClock, main (Kotlin since 2024)
    ("deskclock-read", JVM + XML),        # the DeskClock files read while BookedClock was designed (2026-09-23)
    ("lineage-deskclock", JVM + XML),     # LineageOS DeskClock, lineage-23.2 (the Java DeskClock)
    ("deskclock-kitkat", JVM + XML),      # DeskClock android-4.4_r1: the keypad time picker and the H:M:S timer setup
    ("fossify-clock", JVM + XML),         # Fossify Clock
    ("fossify-read", JVM + XML),          # the Fossify Clock files read on 2026-09-23
    ("fossify-commons", JVM + XML),       # Fossify Commons (Fossify Clock's base: BaseConfig, dialogs, pickers)
    ("simple-clock", JVM + XML),          # Simple Clock (SimpleMobileTools), Fossify Clock's origin
    ("simple-commons", JVM + XML),        # Simple Commons
    ("yuriy-alarmclock", JVM + XML),      # Simple Alarm Clock (yuriykulikov): keypad time picker, alarm engine
    ("alarmio", JVM + XML),               # Alarmio (fennifith): alarms, timers, stopwatch
    ("betterpickers", JVM + XML),         # android-betterpickers: keypad time and H:M:S pickers
    ("material-timepicker", JVM + XML),   # Material Components' time picker (its keyboard mode)
    ("aosp-widgets", JVM),                # framework: TimePicker delegates, TextInputTimePickerView, Chronometer,
                                          # DateUtils, AtomicFile
    ("aosp-framework-read", JVM),         # framework sources read for the platform while building the clock
                                          # (AlarmClock, AlarmManager, NotificationManager, their services)
    ("systemui-read", JVM),               # the two SystemUI chip files decompiled from the device on 2026-09-23
    ("google-clock", (".java",)),         # Google Clock 9.1: its string constants and default strings
    ("google-clock-jadx", (".java",)),    # Google Clock 9.1 decompiled with jadx (names obfuscated; passes 4b and 1 see it)
]
s.GROUPED = set()

# ------------------------------------------------------------------ pass 1: XML text as literals

XML_TEXT = re.compile(r"<(string|item)\b[^>]*>([^<]{4,})</\1>")
_literals = s.literals


def literals(text):
    out = _literals(text)
    for m in XML_TEXT.finditer(text):
        v = m.group(2).strip().replace("\\'", "'").replace('\\"', '"')
        if len(v) >= 4:
            out.add(v)
    return out


s.literals = literals

# ------------------------------------------------------------------ pass 8: what the recipe takes from apps/clock


def bake_list():
    recipe = s.read(os.path.join(ROOT, "scripts/gsi/patch-aosp17.py"))
    found = set()
    for kind, rel in s.BAKE_REF.findall(recipe):
        p = os.path.join(ROOT, rel)
        if kind == "BASE" and rel.startswith(CLOCK) and os.path.isfile(p):
            found.add(os.path.normpath(p))
    ours = set(s.expand(s.OURS))
    return sorted(p for p in found if p not in ours)


s.bake_list = bake_list

# ------------------------------------------------------------------ pass 9b: icons point by point

NUM = re.compile(r"[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?")
ATTR = re.compile(r'([\w:-]+)\s*=\s*"([^"]*)"')


def pt(x, y):
    return ("p", round(x * 20) / 20, round(y * 20) / 20)


def circle(cx, cy, r):
    return ("c", round(cx, 1), round(cy, 1), round(abs(r), 1))


def arc_center(x1, y1, rx, ry, phi, fa, fs, x2, y2):
    """The centre of an SVG arc from (x1, y1) to (x2, y2), by the SVG spec's endpoint to centre conversion, or None."""
    if rx == 0 or ry == 0 or (x1, y1) == (x2, y2):
        return None
    c, s_ = math.cos(math.radians(phi)), math.sin(math.radians(phi))
    dx, dy = (x1 - x2) / 2, (y1 - y2) / 2
    xp, yp = c * dx + s_ * dy, -s_ * dx + c * dy
    rx, ry = abs(rx), abs(ry)
    lam = (xp * xp) / (rx * rx) + (yp * yp) / (ry * ry)
    if lam > 1:
        rx, ry = rx * math.sqrt(lam), ry * math.sqrt(lam)
    num = rx * rx * ry * ry - rx * rx * yp * yp - ry * ry * xp * xp
    den = rx * rx * yp * yp + ry * ry * xp * xp
    k = math.sqrt(max(0.0, num / den)) if den else 0.0
    if fa == fs:
        k = -k
    cxp, cyp = k * rx * yp / ry, -k * ry * xp / rx
    return c * cxp - s_ * cyp + (x1 + x2) / 2, s_ * cxp + c * cyp + (y1 + y2) / 2, rx, ry


def path_features(d):
    """Every end point and control point of an SVG or Android path, absolute; each circular arc also as its circle."""
    out, i, n = set(), 0, len(d)
    cmd, cur, start = None, (0.0, 0.0), (0.0, 0.0)

    def skip():
        nonlocal i
        while i < n and d[i] in " ,\t\r\n":
            i += 1

    def num():
        nonlocal i
        skip()
        m = NUM.match(d, i)
        if not m:
            raise ValueError
        i = m.end()
        return float(m.group(0))

    def flag():
        nonlocal i
        skip()
        if i >= n or d[i] not in "01":
            raise ValueError
        i += 1
        return int(d[i - 1])

    while True:
        skip()
        if i >= n:
            break
        if d[i].isalpha():
            cmd = d[i]
            i += 1
            if cmd in "Zz":
                cur = start
                continue
        elif cmd is None or cmd in "Zz":
            break
        rel, C = cmd.islower(), cmd.upper()
        ox, oy = cur if rel else (0.0, 0.0)
        try:
            if C in "ML":
                x, y = num() + ox, num() + oy
                cur = (x, y)
                out.add(pt(x, y))
                if C == "M":
                    start = cur
                    cmd = "l" if rel else "L"
            elif C == "H":
                cur = (num() + ox, cur[1])
                out.add(pt(*cur))
            elif C == "V":
                cur = (cur[0], num() + oy)
                out.add(pt(*cur))
            elif C in "CSQT":
                k = {"C": 3, "S": 2, "Q": 2, "T": 1}[C]
                pts = [(num() + ox, num() + oy) for _ in range(k)]
                for p in pts:
                    out.add(pt(*p))
                cur = pts[-1]
            elif C == "A":
                rx, ry, phi = num(), num(), num()
                fa, fs = flag(), flag()
                x, y = num() + ox, num() + oy
                ctr = arc_center(cur[0], cur[1], rx, ry, phi, fa, fs, x, y)
                if ctr and abs(ctr[2] - ctr[3]) < 0.05:
                    out.add(circle(ctr[0], ctr[1], ctr[2]))
                cur = (x, y)
                out.add(pt(x, y))
            else:
                break
        except (ValueError, IndexError):
            break
    return out


def svg_features(text):
    """The features of every shape in an SVG or an Android vector drawable (transforms are not applied)."""
    out = set()
    for d in re.findall(r'(?:pathData|\sd)\s*=\s*"([^"]*)"', text):
        out |= path_features(d)
    for tag, attrs in re.findall(r"<(circle|ellipse|line|polyline|polygon|rect)\b([^>]*)>", text):
        a = {k: v for k, v in ATTR.findall(attrs)}
        f = lambda k: float(NUM.match(a.get(k, "0") or "0").group(0)) if NUM.match(a.get(k, "0") or "0") else 0.0
        if tag == "circle":
            out.add(circle(f("cx"), f("cy"), f("r")))
        elif tag == "ellipse" and abs(f("rx") - f("ry")) < 0.05:
            out.add(circle(f("cx"), f("cy"), f("rx")))
        elif tag == "line":
            out |= {pt(f("x1"), f("y1")), pt(f("x2"), f("y2"))}
        elif tag in ("polyline", "polygon"):
            v = [float(x) for x in NUM.findall(a.get("points", ""))]
            out |= {pt(v[j], v[j + 1]) for j in range(0, len(v) - 1, 2)}
        elif tag == "rect":
            x, y, w, h = f("x"), f("y"), f("width"), f("height")
            out |= {pt(x, y), pt(x + w, y), pt(x, y + h), pt(x + w, y + h)}
    return out


def viewport(text):
    m = re.search(r'viewportWidth="([\d.]+)"', text) or re.search(r'viewBox="[\d.\s-]+?\s([\d.]+)\s[\d.]+"', text)
    return float(m.group(1)) if m else 24.0


def scaled(features, factor):
    if factor == 1:
        return features
    return {("p", round(f[1] * factor * 20) / 20, round(f[2] * factor * 20) / 20) if f[0] == "p"
            else ("c", round(f[1] * factor, 1), round(f[2] * factor, 1), round(f[3] * factor, 1)) for f in features}


CALL = re.compile(r"\b(moveTo|lineTo|cubicTo|addCircle|addArc)\s*\(((?:[^()]|\([^()]*\))*)\)")


def drawn_icons(design_text):
    """{icon name: features} for every icon Design.kt's path() draws with Path calls on its 24 unit grid."""
    body = design_text[design_text.index("private fun path(icon: Icon)"):]
    body = body[:body.index("return s to f")]
    body = re.sub(r"//[^\n]*", "", body)
    heads = list(re.finditer(r"Icon\.(\w+)\s*->", body))
    out = {}
    for k, h in enumerate(heads):
        chunk = body[h.end():heads[k + 1].start() if k + 1 < len(heads) else len(body)]
        f = set()
        for call, args in CALL.findall(chunk):
            v = [float(x) for x in re.findall(r"-?\d+(?:\.\d+)?(?=f|\b)", args)]
            if call in ("moveTo", "lineTo"):
                f.add(pt(v[0], v[1]))
            elif call == "cubicTo":
                f |= {pt(v[0], v[1]), pt(v[2], v[3]), pt(v[4], v[5])}
            elif call == "addCircle":
                f.add(circle(v[0], v[1], v[2]))
            elif call == "addArc":
                l, t, r, b, a0, sweep = v[:6]
                cx, cy, rr = (l + r) / 2, (t + b) / 2, (r - l) / 2
                f.add(circle(cx, cy, rr))
                for a in (a0, a0 + sweep):
                    f.add(pt(cx + rr * math.cos(math.radians(a)), cy + rr * math.sin(math.radians(a))))
        out[h.group(1)] = f
    return out


# Near: a feature within NEAR grid units of one of the other icon's (a circle: centre that close, radius within 1). An
# icon redrawn over another with its numbers nudged shares few exact points but keeps nearly all of them near. Counted
# both ways (the smaller share), so a busy icon that has a point near everything does not pass for a match, and only
# for icons of NEAR_MIN features or more: a plus, a chevron or a check is near half of every set by construction.
NEAR, NEAR_MIN, NEAR_LIST = 1.5, 6, 0.75


def near_count(f, g):
    pts = [y for y in g if y[0] == "p"]
    cs = [y for y in g if y[0] == "c"]
    n = 0
    for x in f:
        if x[0] == "p":
            n += any(abs(x[1] - y[1]) <= NEAR and abs(x[2] - y[2]) <= NEAR for y in pts)
        else:
            n += any(abs(x[1] - y[1]) <= NEAR and abs(x[2] - y[2]) <= NEAR and abs(x[3] - y[3]) <= 1.0 for y in cs)
    return n


def cells(x):
    cx, cy = math.floor(x[1] / NEAR), math.floor(x[2] / NEAR)
    return [(x[0], cx + i, cy + j) for i in (-1, 0, 1) for j in (-1, 0, 1)]


def pass_points(refs):
    """[(our icon's key, its feature count, best reference file, share of our features in it exactly,
    best reference file near, the smaller of the two near shares)], one row per icon."""
    index = collections.defaultdict(set)
    grid = collections.defaultdict(set)
    feats = {}
    for folder, exts in s.ICONS:
        for r in s.files(os.path.join(refs, folder), exts, skip=("/.git/",)):
            t = s.read(r)
            g = scaled(svg_features(t), 24.0 / viewport(t))
            feats[r] = g
            for x in g:
                index[x].add(r)
                grid[(x[0], math.floor(x[1] / NEAR), math.floor(x[2] / NEAR))].add(r)
    ours = {}
    design = os.path.join(ROOT, DESIGN)
    for name, f in drawn_icons(s.read(design)).items():
        ours[DESIGN + "#" + name] = f
    for p in s.expand(s.VECTORS):
        t = s.read(p)
        ours[os.path.relpath(p, ROOT)] = scaled(svg_features(t), 24.0 / viewport(t))
    out = []
    for key, f in ours.items():
        if not f:
            continue
        count = collections.Counter(r for g in f for r in index.get(g, ()))
        best, n = min(count.items(), key=lambda kv: (-kv[1], kv[0])) if count else (None, 0)
        near_best, near_share = None, 0.0
        if len(f) >= NEAR_MIN:
            reach = collections.Counter(r for x in f for r in set().union(*(grid.get(c, set()) for c in cells(x))))
            for r, upper in reach.items():
                if upper < NEAR_LIST * len(f) * 0.999:
                    continue
                g = feats[r]
                share = min(near_count(f, g) / len(f), near_count(g, f) / len(g))
                if share > near_share or (share == near_share and near_best is not None and r < near_best):
                    near_best, near_share = r, share
        out.append((key, len(f), best, n / len(f), near_best, near_share))
    return out


# ------------------------------------------------------------------ the run


def main():
    ap = argparse.ArgumentParser(add_help=False)
    ap.add_argument("--refs")
    ap.add_argument("--details", action="store_true")
    ap.add_argument("--write-known", action="store_true")
    ap.add_argument("--list")
    a, _ = ap.parse_known_args()
    if any(x in ("-h", "--help") for x in sys.argv[1:]):
        print(__doc__)
        return 0

    rc = s.main()                     # passes 1 to 9, with the settings above; prints its own summary

    refs = os.path.abspath(a.refs)
    known = s.load_known()
    print("\n== 9b icons point by point: Design.kt's drawn icons and our vector drawables against %s"
          % ", ".join(f for f, _ in s.ICONS))
    print("   points: the share of our icon's points one icon has exactly (listed from 10 %%); near: the smaller share "
          "of each icon's points within %.1f units of the other's (icons of %d points or more, listed from %d %%)"
          % (NEAR, NEAR_MIN, round(NEAR_LIST * 100)))
    new, listing, kinds = [], [], {"points": collections.Counter(), "near": collections.Counter()}

    def row(method, key, ref, share, line):
        k = s.esc("%s|%s|%d%%" % (key, os.path.relpath(ref, refs), round(share * 100)))
        reason = known.get((method, k))
        state = ("REWRITE" if reason.partition(":")[0].strip() == "rewrite" else "known") if s.reviewed(reason) \
            else "NEW" if reason is None else "REVIEW"
        kinds[method][reason.split(":")[0] if s.reviewed(reason) else state] += 1
        if state != "known":
            new.append((method, k))
        if a.details or state != "known":
            print("  %-7s %s%s" % (state, line, "" if reason is None else "   [" + reason + "]"))
        listing.append((method, k, state, s.esc(line)))

    for key, n, best, share, near_best, near_share in sorted(pass_points(refs)):
        line = "%s  points %d%% of %d%s" % (key, round(share * 100), n,
                                            " in " + os.path.relpath(best, refs) if best else "")
        if share >= 0.1:
            row("points", key, best, share, line)
        elif a.details:
            print("  under   " + line)
        if near_best and near_share >= NEAR_LIST:
            row("near", key, near_best, near_share, "%s  near %d%% both ways with %s"
                % (key, round(near_share * 100), os.path.relpath(near_best, refs)))
    for method in ("points", "near"):
        c = kinds[method]
        print("  %-9s %5d  %s" % (method, sum(c.values()), ", ".join("%s %d" % kv for kv in sorted(c.items())) or "none"))
    if a.list:
        with open(a.list, "a", encoding="utf8") as f:
            for row in listing:
                f.write("\t".join(row) + "\n")
    fresh = sorted({k for k in new if k not in known})
    if a.write_known and fresh:
        with open(KNOWN, "a", encoding="utf8") as f:
            for method, key in fresh:
                f.write("%s\t%s\tREVIEW\n" % (method, key))
    print("== open in all passes (1 to 9 above, and 9b): %s" % ("none" if rc == 0 and not new else
          "passes 1 to 9 %s, pass 9b %d" % ("open" if rc else "clear", len(new))))
    return 1 if (rc or new) else 0


if __name__ == "__main__":
    sys.exit(main())
