#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Add an SPDX-License-Identifier line to our own source files, in each language's comment syntax.

    python3 -I tools/public/spdx_headers.py                    every exported source file (class "code" in
                                                               tools/public/files.toml when it is there)
    python3 -I tools/public/spdx_headers.py --check            list the files that lack the line, change nothing
    python3 -I tools/public/spdx_headers.py --exclude 'apps/updater/**' --exclude 'tools/release/**'
    python3 -I tools/public/spdx_headers.py path/to/File.kt ...  only these files

The line goes first, or right after what must stay first: a #! line, a Python coding line, Dockerfile parser
directives, a batch file's @echo off. A file that already names a licence in its first 4 KB is left alone. Third-party
files are never touched: they keep their own licence (REUSE.toml, THIRD_PARTY_NOTICES.md).
"""
from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
from pathlib import Path

LICENSE = "AGPL-3.0-only"
TAG = "SPDX-License-Identifier"
REPO = Path(__file__).resolve().parent.parent.parent

SLASH = {".kt", ".kts", ".java", ".c", ".h", ".cc", ".cpp", ".js", ".mjs", ".swift", ".gradle"}
HASH = {".py", ".sh", ".rc", ".command", ".toml", ".yml", ".yaml", ".mk"}
REM = {".bat", ".cmd"}

# Upstream files that may look like ours by their extension (research-licensing.md): never given our header.
THIRD_PARTY = [
    "**/gradlew", "**/gradlew.bat", "**/gradle/wrapper/**",
    "apps/updater/core/src/main/java/io/airlift/**", "apps/updater/third_party/**",
    "apps/inknotes/app/src/main/assets/hwr/**", "apps/keyboard/app/src/main/assets/dict/**",
    "apps/reader/testdocs/**", "apps/appsetup/core/src/test/resources/**",
    "overlays/config/*.xml", "LICENSES/**", "LICENSE",
]


def glob_re(pattern: str) -> re.Pattern:
    out, i = [], 0
    while i < len(pattern):
        if pattern.startswith("**/", i):
            out.append("(?:.*/)?"); i += 3
        elif pattern.startswith("**", i):
            out.append(".*"); i += 2
        elif pattern[i] == "*":
            out.append("[^/]*"); i += 1
        elif pattern[i] == "?":
            out.append("[^/]"); i += 1
        else:
            out.append(re.escape(pattern[i])); i += 1
    return re.compile("".join(out) + r"\Z")


def matches(path: str, globs: list[str]) -> bool:
    return any(glob_re(g).match(path) for g in globs)


def style(path: str, head: bytes) -> str | None:
    name = os.path.basename(path)
    ext = os.path.splitext(name)[1].lower()
    if ext in SLASH:
        return "//"
    if ext in HASH or name in ("Dockerfile",) or name.endswith(".Dockerfile"):
        return "#"
    if ext in REM:
        return "REM"
    if not ext and head.startswith(b"#!"):
        return "#"
    return None


def add_header(text: str, path: str, mark: str) -> str:
    line = f"{mark} {TAG}: {LICENSE}" if mark != "REM" else f"REM {TAG}: {LICENSE}"
    nl = "\r\n" if "\r\n" in text[:2000] else "\n"
    lines = text.split(nl)
    at = 0
    if lines and lines[0].startswith("#!"):
        at = 1
    if path.endswith(".py") and len(lines) > at and re.match(r"#.*coding[:=]", lines[at]):
        at += 1
    if path.endswith("Dockerfile"):
        while at < len(lines) and re.match(r"#\s*(syntax|escape|check)\s*=", lines[at], re.I):
            at += 1
    if mark == "REM" and lines and lines[0].strip().lower() == "@echo off":
        at = 1
    lines.insert(at, line)
    return nl.join(lines)


def candidates(args) -> list[str]:
    if args.paths:
        return [os.path.relpath(os.path.abspath(p), REPO) for p in args.paths]
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    try:
        import export  # the private export tool: its allowlist decides what is ours and exported
    except ImportError:
        export = None
    if export is not None and (REPO / "tools" / "public" / "files.toml").exists():
        cfg = export.load_config(REPO / "tools" / "public" / "files.toml")
        out = []
        for e in export.entries_from_worktree():
            rule = cfg.classify(e.path)
            if rule and cfg.exported(rule) and cfg.classes[rule.cls].get("header") and not rule.dest:
                out.append(e.path)
        return out
    raw = subprocess.run(["git", "-C", str(REPO), "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
                         check=True, stdout=subprocess.PIPE).stdout.decode()
    return [p for p in raw.split("\0") if p]


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("paths", nargs="*")
    ap.add_argument("--check", action="store_true", help="report files without the line, change nothing")
    ap.add_argument("--exclude", action="append", default=[], help="glob of paths to leave alone (repeatable)")
    args = ap.parse_args()

    added, missing, skipped = [], [], 0
    for rel in sorted(set(candidates(args))):
        full = REPO / rel
        if not full.is_file() or full.is_symlink() or matches(rel, THIRD_PARTY) or matches(rel, args.exclude):
            skipped += 1
            continue
        data = full.read_bytes()
        if re.search(rb"SPDX-License-Identifier:\s*\S", data[:4096]):
            continue
        mark = style(rel, data[:2])
        if mark is None:
            skipped += 1
            continue
        try:
            text = data.decode("utf-8")
        except UnicodeDecodeError:
            print(f"not UTF-8, left alone: {rel}", file=sys.stderr)
            continue
        if args.check:
            missing.append(rel)
            continue
        mode = full.stat().st_mode
        full.write_text(add_header(text, rel, mark), encoding="utf-8", newline="")
        os.chmod(full, mode)
        added.append(rel)
    if args.check:
        print("\n".join(missing))
        print(f"{len(missing)} file(s) without {TAG}", file=sys.stderr)
        return 1 if missing else 0
    print(f"added {TAG}: {LICENSE} to {len(added)} file(s); {skipped} skipped (third-party, excluded or not code)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
