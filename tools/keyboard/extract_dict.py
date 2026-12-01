#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
Builds the keyboard's word list, apps/keyboard/app/src/main/assets/dict/en.wl, from the English main dictionary of
AOSP's LatinIME (res/raw/main_en.dict inside /product/app/LatinIME/LatinIME.apk on the device; Apache License 2.0,
see the NOTICE next to the word list). Standard library only. From the repository root:

    adb pull /product/app/LatinIME/LatinIME.apk /tmp/LatinIME.apk
    unzip -p /tmp/LatinIME.apk res/raw/main_en.dict > /tmp/main_en.dict
    python3 tools/keyboard/extract_dict.py /tmp/main_en.dict             # checks, prints, writes en.wl
    python3 tools/keyboard/extract_dict.py /tmp/main_en.dict --check     # checks and prints only

It prints what it read (counts, the most frequent words, a sample) and stops without writing anything when the
parse does not look right.

The source: LatinIME binary dictionary, format 202, as found in that file (numbers big-endian)
  header    magic 9B C1 3A FE, u16 format (202), u16 options (0), u32 header size, then the attributes as key and
            value strings, each ended by 0x1F, up to the header size
  body      from the header size on: the node arrays of a patricia trie, the top one first
  array     node count: 1 byte, or 2 bytes (15 bits) when the first byte's high bit is set; then the nodes
  node      flags: 0xC0 size of the children address (0 = no children, 1, 2 or 3 bytes), 0x20 several characters,
                   0x10 ends a word, 0x08 shortcut list, 0x04 bigram list, 0x02 not a word, 0x01 possibly offensive
            characters: a byte from 0x20 up is that code point, a byte below 0x20 starts a 3-byte code point; with
                   0x20 set they run until a 0x1F byte
            frequency: 1 byte (0 to 255, a log scale), only when the node ends a word
            children address: counted from the first byte of the address field itself
            shortcut list: u16 size that counts its own 2 bytes, then entries of [flags: 0x80 another follows,
                   0x0F frequency] [target characters ended by 0x1F]
            bigram list: entries of [flags: 0x80 another follows, 0x30 address size, 0x40 backwards, 0x0F
                   frequency] [address]; this file has none
  The address base was found from the data: the top array ends exactly where 'A' points to. Every run checks that
  the arrays reached from the top lie end to end over the whole body, with no gap and no overlap, which a wrong
  base or a wrong list layout would break at once.

The word list, en.wl (read by WordList.kt in the keyboard; numbers big-endian)
  header    "BKWL", format byte 1, u32 word count, u32 characters (UTF-16 units) in all words together
  entries   one per word, sorted by the word lowercased one character at a time (as the app folds typed text),
            then by the word itself:
              byte   low 7 bits: characters shared with the previous word; 0x80: possibly offensive
              byte   frequency, 0 to 255, as in the source
              byte   n: bytes in the rest of the word
              n      the rest of the word, UTF-8
  Kept: every entry of the source that is a word (0x02 clear), with its frequency, its offensive mark and the
  dictionary's own capitalization. Dropped: the not-a-word entries, shortcuts and bigrams.
"""
import argparse
import struct
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
OUT = REPO / "apps/keyboard/app/src/main/assets/dict/en.wl"

MAGIC = 0x9BC13AFE
FORMAT = 202
RUN_END = 0x1F

CHILDREN = 0xC0
SEVERAL = 0x20
ENDS_WORD = 0x10
SHORTCUTS = 0x08
BIGRAMS = 0x04
NOT_A_WORD = 0x02
OFFENSIVE = 0x01

WL_MAGIC = b"BKWL"
WL_FORMAT = 1
MUST_HAVE = ("the", "hello", "keyboard", "don't", "I'm", "London")


def fail(msg):
    sys.exit(f"extract_dict: {msg}")


def read_header(data):
    if len(data) < 12:
        fail("file too short for a header")
    magic, version, options, size = struct.unpack(">IHHI", data[:12])
    if magic != MAGIC:
        fail(f"magic {magic:08X}: not a LatinIME binary dictionary")
    if version != FORMAT or options != 0:
        fail(f"format {version}, options {options}: only format {FORMAT} with options 0 is known here")
    fields = data[12:size].split(bytes([RUN_END]))
    if fields and fields[-1] == b"":
        fields.pop()
    texts = [f.decode("utf-8") for f in fields]
    return size, dict(zip(texts[0::2], texts[1::2]))


def read_chars(data, pos, several):
    out = []
    while True:
        b = data[pos]
        if several and b == RUN_END:
            return "".join(out), pos + 1
        if b < 0x20:
            out.append(chr((b << 16) | (data[pos + 1] << 8) | data[pos + 2]))
            pos += 3
        else:
            out.append(chr(b))
            pos += 1
        if not several:
            return "".join(out), pos


def walk(data, root):
    """Every node that ends a word, as (word, frequency, flags), and the byte span of every node array."""
    words, spans = [], []
    shortcuts = bigrams = 0
    stack = [(root, "")]
    while stack:
        pos, prefix = stack.pop()
        start = pos
        count = data[pos]
        pos += 1
        if count & 0x80:
            count = ((count & 0x7F) << 8) | data[pos]
            pos += 1
        for _ in range(count):
            flags = data[pos]
            chars, pos = read_chars(data, pos + 1, flags & SEVERAL)
            word = prefix + chars
            if flags & ENDS_WORD:
                words.append((word, data[pos], flags))
                pos += 1
            size = (flags & CHILDREN) >> 6
            if size:
                stack.append((pos + int.from_bytes(data[pos:pos + size], "big"), word))
                pos += size
            if flags & SHORTCUTS:
                end = pos + ((data[pos] << 8) | data[pos + 1])
                p = pos + 2
                while True:  # the entries must fill the list exactly
                    more = data[p] & 0x80
                    _, p = read_chars(data, p + 1, True)
                    shortcuts += 1
                    if not more:
                        break
                if p != end:
                    fail(f"shortcut list at {pos}: entries end at {p}, its size says {end}")
                pos = end
            if flags & BIGRAMS:
                while True:
                    f = data[pos]
                    pos += 1 + ((f >> 4) & 3)
                    bigrams += 1
                    if not f & 0x80:
                        break
        spans.append((start, pos))
    return words, spans, shortcuts, bigrams


def check_tiling(spans, start, end):
    at = start
    for a, b in sorted(spans):
        if a != at:
            fail(f"node arrays do not lie end to end: one ends at {at}, the next starts at {a}")
        at = b
    if at != end:
        fail(f"node arrays end at {at}, the file at {end}")


def fold(word):
    return "".join(c.lower() for c in word)


def check_chars(words):
    for word, _, _ in words:
        for c in word:
            # One UTF-16 unit per character and a one-character lowercase keep the app's fold the same as fold().
            if ord(c) > 0xFFFF or len(c.lower()) != 1:
                fail(f"character U+{ord(c):04X} in {word!r} needs a different case fold")
            if c == "\u2019":
                fail(f"{word!r}: the app reads U+2019 as an apostrophe")


def encode(entries):
    out = bytearray(WL_MAGIC)
    out.append(WL_FORMAT)
    out += struct.pack(">II", len(entries), sum(len(w) for w, _, _ in entries))
    prev = ""
    for word, freq, offensive in entries:
        shared, most = 0, min(len(prev), len(word), 0x7F)
        while shared < most and prev[shared] == word[shared]:
            shared += 1
        rest = word[shared:].encode("utf-8")
        if len(rest) > 0xFF:
            fail(f"{word!r} is too long for the word list")
        out += bytes([shared | (0x80 if offensive else 0), freq, len(rest)])
        out += rest
        prev = word
    return bytes(out)


def decode(blob):
    if blob[:4] != WL_MAGIC or blob[4] != WL_FORMAT:
        fail("written word list has a bad header")
    count, total = struct.unpack(">II", blob[5:13])
    pos, prev, out = 13, "", []
    for _ in range(count):
        head, freq, n = blob[pos], blob[pos + 1], blob[pos + 2]
        word = prev[:head & 0x7F] + blob[pos + 3:pos + 3 + n].decode("utf-8")
        out.append((word, freq, bool(head & 0x80)))
        pos += 3 + n
        prev = word
    if pos != len(blob) or sum(len(w) for w, _, _ in out) != total:
        fail("written word list does not read back to its own length")
    return out


def main():
    ap = argparse.ArgumentParser(description="LatinIME main_en.dict to the keyboard's en.wl")
    ap.add_argument("source", type=Path, help="main_en.dict (res/raw in LatinIME.apk)")
    ap.add_argument("--out", type=Path, default=OUT, help="where to write en.wl (default: the keyboard's assets)")
    ap.add_argument("--check", action="store_true", help="read, check and print only; write nothing")
    args = ap.parse_args()

    data = args.source.read_bytes()
    header, attrs = read_header(data)
    print(f"source: {len(data)} bytes, format {FORMAT}, header {header} bytes")
    print("  " + ", ".join(f"{k}={v}" for k, v in attrs.items()))

    nodes, spans, shortcuts, bigrams = walk(data, header)
    check_tiling(spans, header, len(data))
    print(f"trie: {len(spans)} node arrays lie end to end over bytes {header}..{len(data)}")

    words = [(w, f, bool(fl & OFFENSIVE)) for w, f, fl in nodes if not fl & NOT_A_WORD]
    print(f"  {len(nodes)} entries end a word: {len(words)} words kept, {len(nodes) - len(words)} not-a-word "
          f"entries dropped; {sum(1 for w in words if w[2])} words marked possibly offensive (kept, marked)")
    print(f"  dropped too: {shortcuts} shortcuts, {bigrams} bigrams")

    if len({w for w, _, _ in words}) != len(words):
        fail("the same word appears twice")
    if len(words) < 100_000:
        fail(f"only {len(words)} words: the parse is wrong")
    known = {w: f for w, f, _ in words}
    missing = [w for w in MUST_HAVE if w not in known]
    if missing:
        fail(f"words missing: {missing}")
    top = sorted(words, key=lambda t: (-t[1], t[0]))
    if "the" not in [w for w, _, _ in top[:10]]:
        fail("'the' is not among the ten most frequent words")
    check_chars(words)

    print("  most frequent: " + ", ".join(f"{w} {f}" for w, f, _ in top[:15]))
    print("  probes: " + ", ".join(f"{w} {known[w]}" for w in MUST_HAVE + ("receive", "I've", "e-mail", "café")
                                   if w in known))
    entries = sorted(words, key=lambda t: (fold(t[0]), t[0]))
    print("  sample: " + ", ".join(f"{w} {f}" for w, f, _ in entries[::len(entries) // 12]))

    if args.check:
        return
    blob = encode(entries)
    if decode(blob) != entries:
        fail("written word list does not read back to the same words")
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_bytes(blob)
    print(f"wrote {args.out}: {len(blob)} bytes, {len(entries)} words, "
          f"{sum(len(w) for w, _, _ in entries)} characters")


if __name__ == "__main__":
    main()
