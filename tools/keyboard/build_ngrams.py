#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
Builds the keyboard's next-word table, apps/keyboard/app/src/main/assets/dict/en.ng, from a corpus of English text and
the word list beside it (en.wl, which it must match: the table holds word list positions). Standard library only. From
the repository root:

    python3 tools/keyboard/build_ngrams.py CORPUS...            # checks, prints a sample, writes en.ng
    python3 tools/keyboard/build_ngrams.py CORPUS... --check    # prints only
    python3 tools/keyboard/build_ngrams.py CORPUS... --out /tmp/en.ng

A corpus file is plain text (one sentence or paragraph a line, or running text; .gz and .bz2 are read as such), a
tab-separated sentence export whose last column is the sentence (--tsv), or an EPUB. Nothing about the person typing
is involved: the table is fixed at build time and the keyboard never learns.

What is counted, per sentence of the corpus, between words of the word list:
  two words and the word right after them (the first may be the start of the sentence), for the commonest pairs,
  a word and the word right after it (no punctuation between; quotes are looked through),
  the first word of a sentence (key START), the word after a comma, semicolon or colon (key COMMA),
  and every word that follows another (key ANY: the keyboard's fallback after a word the table does not know).
A full stop after a short abbreviation (Mr, Dr, St, ...) does not end the sentence. Brackets, dashes and numbers break
the chain. Each word that comes next is written in the case it most often has in the middle of a sentence ("I",
"London", "the"); the keyboard puts a capital on it at a sentence's start itself.

The file (numbers big-endian; read by apps/keyboard/.../suggest/NextWords.kt):
  header   "BKNG", format byte 2, u32 words in en.wl, u32 characters (UTF-16 units) in en.wl, u32 key count
  keys     sorted: u24 key, byte n, then n times u24 the en.wl position of a word that comes next, likeliest first.
           A key is the en.wl position of the first entry of the word before (its forms in any case sit together);
           START 0xFFFFFF, COMMA 0xFFFFFE, ANY 0xFFFFFD.
  pairs    u32 pair count, then sorted by (first, second): u24 first, u24 second, byte n, n times u24 a word that
           comes next. first and second are keys for the two words before; first is START when the second opened its
           sentence. A pair whose next words are those of its second word alone is left out (the keyboard falls back).
"""
import argparse
import bz2
import gzip
import html
import os
import re
import sys
import zipfile
from collections import Counter, defaultdict

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
WL = os.path.join(ROOT, "apps/keyboard/app/src/main/assets/dict/en.wl")
OUT = os.path.join(ROOT, "apps/keyboard/app/src/main/assets/dict/en.ng")

START, COMMA, ANY = 0xFFFFFF, 0xFFFFFE, 0xFFFFFD
ABBREVIATIONS = {"mr", "mrs", "ms", "dr", "st", "jr", "sr", "vs", "prof", "mt", "ft"}
PER_WORD, PER_SPECIAL = 6, 8          # words kept after a word, after START / COMMA / ANY
MIN_PAIR, MIN_KEY = 2, 3              # a pair seen fewer times is noise; so is a word seen as a predecessor fewer times
MAX_KEYS = 60000                      # the commonest predecessors only: bounds the file
MAX_PAIRS, PER_PAIR, MIN_PAIR_SEEN = 60000, 4, 8   # two-word contexts: the commonest, seen at least this often
# Names a sentence corpus uses as its stock characters, never offered as a next word: in Tatoeba's English export of
# 2026-10-03 "Tom" is in 475,673 of 2,038,137 sentences (23%), "Mary" in 163,278, "Sami" in 53,678 and "Layla" in
# 18,785, while an ordinary name such as John is in 11,267 (counted 2026-10-09). Left in, "Tom" came second among the
# words that start a sentence.
STOCK_NAMES = {"tom", "mary", "sami", "layla"}


def fold(c):
    """One character to one, as WordList.kt's fold: ASCII and other letters lowercased, a right quote as an apostrophe."""
    if c == "’":
        return "'"
    lo = c.lower()
    return lo if len(lo) == 1 else c


def read_wl(path):
    b = open(path, "rb").read()
    if b[:4] != b"BKWL" or b[4] != 1:
        sys.exit("not an en.wl of format 1: " + path)
    count = int.from_bytes(b[5:9], "big")
    total = int.from_bytes(b[9:13], "big")
    p, prev = 13, ""
    words, freqs, marked = [], [], []
    for _ in range(count):
        head = b[p]
        shared, off = head & 0x7F, head >= 0x80
        f, n = b[p + 1], b[p + 2]
        p += 3
        w = prev[:shared] + b[p:p + n].decode("utf-8")
        p += n
        words.append(w)
        freqs.append(f)
        marked.append(off)
        prev = w
    if p != len(b) or sum(len(w.encode("utf-16-le")) // 2 for w in words) != total:
        sys.exit("en.wl length does not match its header")
    return words, freqs, marked, total


def index_wl(words, freqs, marked):
    """folded word -> (group start, {exact form: position}, best position, any form marked)"""
    groups = {}
    for i, w in enumerate(words):
        k = "".join(fold(c) for c in w)
        g = groups.get(k)
        if g is None:
            groups[k] = [i, {w: i}, i, marked[i]]
        else:
            g[1][w] = i
            if freqs[i] > freqs[g[2]]:
                g[2] = i
            g[3] = g[3] or marked[i]
    return groups


def open_text(path, tsv):
    if path.endswith(".epub"):
        with zipfile.ZipFile(path) as z:
            for name in sorted(z.namelist()):
                if name.endswith((".xhtml", ".html", ".htm")):
                    t = z.read(name).decode("utf-8", "replace")
                    t = re.sub(r"<(script|style)[^>]*>.*?</\1>", " ", t, flags=re.S)
                    t = re.sub(r"</(p|div|h[1-6]|li|br)\s*>|<br\s*/?>", "\n", t)
                    yield html.unescape(re.sub(r"<[^>]+>", " ", t))
        return
    opener = gzip.open if path.endswith(".gz") else bz2.open if path.endswith(".bz2") else open
    with opener(path, "rt", encoding="utf-8", errors="replace") as f:
        for line in f:
            yield line.rsplit("\t", 1)[-1] if tsv else line


TOKEN = re.compile(r"[^\W\d_]+(?:['’][^\W\d_]+)*|\d+|[.!?]+|[,;:]|[\"“”‘’']|\n\s*\n|\S")


def events(paths, groups, tsv):
    """Every word of the corpus that is in the word list, as (first, before, group, token): before is the key of what
    came right before it (a word's group, START, COMMA, or None when the chain was broken), first the key before that
    (a word's group, or START when [before] opened the sentence; None otherwise)."""
    for path in paths:
        prev2, prev, last_word = None, START, ""
        for chunk in open_text(path, tsv):
            if tsv:
                prev2, prev = None, START   # one sentence a line
            for m in TOKEN.finditer(chunk):
                t = m.group(0)
                if t[0].isalpha():
                    key = "".join(fold(c) for c in t)
                    g = groups.get(key)
                    if g is None:
                        prev2, prev = None, None
                        continue
                    gs = g[0]
                    yield prev2, prev, gs, t
                    prev2 = prev if (prev is not None and prev != COMMA) else None
                    prev = gs
                    last_word = key
                elif t[0] in ".!?":
                    if t == "." and prev not in (None, START, COMMA) and last_word in ABBREVIATIONS:
                        prev2, prev = None, gs_of(groups, last_word)
                    else:
                        prev2, prev = None, START
                elif t in ",;:":
                    prev2, prev = None, (COMMA if prev is not None else None)
                elif t in "\"\u201c\u201d\u2018\u2019'":
                    continue      # quotes are looked through
                elif t.strip() == "" or "\n" in t:
                    prev2, prev = None, START  # a blank line: a new paragraph
                else:
                    prev2, prev = None, None   # brackets, dashes, numbers, symbols break the chain
            if not tsv and chunk.strip() == "":
                prev2, prev = None, START


def count(paths, groups, tsv):
    pairs = defaultdict(Counter)       # key -> Counter(successor group start)
    forms = defaultdict(Counter)       # group start -> Counter(exact form seen mid-sentence)
    words = 0
    for _, prev, gs, t in events(paths, groups, tsv):
        words += 1
        if prev is not None:
            pairs[prev][gs] += 1
            if prev not in (START, COMMA):
                pairs[ANY][gs] += 1
        if prev != START:
            forms[gs][t.replace("\u2019", "'")] += 1
    return pairs, forms, words


def count_pairs(paths, groups, tsv, pairs):
    """Second pass: the words after the commonest two-word contexts (a word after a word, or a sentence's first word)."""
    seen = Counter()
    for first, succ in pairs.items():
        if first in (COMMA, ANY):
            continue
        for second, n in succ.items():
            if n >= MIN_PAIR_SEEN:
                seen[(first, second)] = n
    wanted = {k for k, _ in seen.most_common(MAX_PAIRS * 2)}
    tri = defaultdict(Counter)
    for first, prev, gs, _ in events(paths, groups, tsv):
        if first is not None and prev is not None and (first, prev) in wanted:
            tri[(first, prev)][gs] += 1
    return tri


def gs_of(groups, key):
    g = groups.get(key)
    return g[0] if g else None


def choose(pairs, forms, groups_by_start, words, marked):
    """key -> list of en.wl positions, likeliest first"""
    def form(gs):
        g = groups_by_start[gs]
        if g[3]:
            return None   # some form of it is possibly offensive: never offered
        if "".join(fold(c) for c in words[g[2]]) in STOCK_NAMES:
            return None   # a corpus's stock character
        seen = forms.get(gs)
        if seen:
            for w, _ in seen.most_common():
                if w in g[1]:
                    return g[1][w]
                lw = "".join(fold(c) for c in w)
                if lw in g[1]:
                    return g[1][lw]
        return g[2]
    keyed = []
    for key, succ in pairs.items():
        total = sum(succ.values())
        special = key in (START, COMMA, ANY)
        if not special and total < MIN_KEY:
            continue
        out = []
        for gs, n in succ.most_common():
            if n < MIN_PAIR and not special:
                break
            i = form(gs)
            if i is None or i in out:
                continue
            out.append(i)
            if len(out) == (PER_SPECIAL if special else PER_WORD):
                break
        if out:
            keyed.append((key, total, out))
    words_keys = sorted((k for k in keyed if k[0] < ANY), key=lambda k: -k[1])[:MAX_KEYS]
    specials = [k for k in keyed if k[0] >= ANY]
    return {k: out for k, _, out in words_keys + specials}, form


def choose_pairs(tri, table, form):
    """(first, second) -> list of en.wl positions, likeliest first, for the pairs that say more than their second word"""
    out = []
    for key, succ in tri.items():
        nxt = []
        for gs, n in succ.most_common():
            if n < MIN_PAIR:
                break
            i = form(gs)
            if i is None or i in nxt:
                continue
            nxt.append(i)
            if len(nxt) == PER_PAIR:
                break
        if not nxt or nxt[:3] == table.get(key[1], [])[:3]:
            continue   # the second word alone gives the same
        out.append((sum(succ.values()), key, nxt))
    out.sort(key=lambda x: -x[0])
    return {key: nxt for _, key, nxt in out[:MAX_PAIRS]}


def write(path, table, pairs, count_words, total_chars):
    b = bytearray(b"BKNG")
    b.append(2)
    for v in (count_words, total_chars, len(table)):
        b += v.to_bytes(4, "big")
    for key in sorted(table):
        nxt = table[key]
        b += key.to_bytes(3, "big")
        b.append(len(nxt))
        for i in nxt:
            b += i.to_bytes(3, "big")
    b += len(pairs).to_bytes(4, "big")
    for (first, second) in sorted(pairs):
        nxt = pairs[(first, second)]
        b += first.to_bytes(3, "big") + second.to_bytes(3, "big")
        b.append(len(nxt))
        for i in nxt:
            b += i.to_bytes(3, "big")
    with open(path, "wb") as f:
        f.write(b)
    return len(b)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("corpus", nargs="+")
    ap.add_argument("--tsv", action="store_true", help="one sentence a line, the sentence in the last tab-separated column")
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--out", default=OUT)
    a = ap.parse_args()
    words, freqs, marked, total = read_wl(WL)
    groups = index_wl(words, freqs, marked)
    by_start = {g[0]: g for g in groups.values()}
    pairs, forms, tokens = count(a.corpus, groups, a.tsv)
    table, form = choose(pairs, forms, by_start, words, marked)
    tri = count_pairs(a.corpus, groups, a.tsv, pairs)
    two = choose_pairs(tri, table, form)
    def show(key, label):
        print(f"  {label:<10} {', '.join(words[i] for i in table.get(key, [])[:6])}")
    print(f"corpus: {tokens:,} words in the list; keys kept: {len(table):,}, pairs kept: {len(two):,} (word list {len(words):,} words)")
    show(START, "(start)"); show(COMMA, "(comma)"); show(ANY, "(any)")
    for w in ("the", "i", "good", "thank", "going", "how", "of", "it's"):
        g = groups.get(w)
        if g:
            show(g[0], w)
    for w1, w2 in (("see", "you"), ("do", "you"), ("thank", "you"), ("i", "want"), ("good", "morning"), ("how", "are")):
        g1, g2 = groups.get(w1), groups.get(w2)
        if g1 and g2:
            nxt = two.get((g1[0], g2[0]))
            print(f"  {w1 + ' ' + w2:<10} {', '.join(words[i] for i in nxt) if nxt else '(as ' + w2 + ' alone)'}")
    if len(table) < 50 or START not in table or ANY not in table:
        sys.exit("too little came out of this corpus to write a table")
    if a.check:
        return
    n = write(a.out, table, two, len(words), total)
    print(f"wrote {a.out}: {n:,} bytes")


if __name__ == "__main__":
    main()
