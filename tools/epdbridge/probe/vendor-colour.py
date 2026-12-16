#!/usr/bin/env python3
"""Unprivileged probe for the Onyx vendor colour/refresh path on Boox devices.

Everything here goes through the vendor's own system service `oec_service`
(android.onyx.optimization.IOECService), which is reachable from the `shell`
uid with no root, no flashing and no AVB changes.  State is read before it is
written and `restore` puts it back, so the probe is reversible by construction.

MEASURED LIMIT (GoColor7 9661, docs/GO-COLOR-7.md s10.4): reads are open, **writes are
not**.  setColorMode / setCFAColorSaturation / setColorConfig / setBwMode all answer as
if they succeeded and then change nothing -- some reply `Parcel(NULL)`, and every getter
afterwards still reports the old value.  So `get` and `codes` are fully useful, while
`mode`, `sat` and `sweep` currently prove only that the call shape is right.  Do not
read an unchanged screenshot as a colour finding: the write never happened.  A real
sweep needs the stock Settings UI (trusted caller) or root, and `restore` is there as a
belt in case a future build honours the writes.

Method numbers are the AIDL transaction codes, recovered from framework.jar of
stock GoColor7 9661 (see docs/GO-COLOR-7.md s9.3).  They are stable for the
vendor generation (Android 11 / VNDK 30), not across a generation change.

  ./vendor-colour.py get                    dump live colour + refresh state
  ./vendor-colour.py sweep                  apply each colour set, capture, restore
  ./vendor-colour.py mode <name>            set colour set (optimal|vivid|custom)
  ./vendor-colour.py sat <0-100>            CFA colour saturation
  ./vendor-colour.py restore               put back the state captured in state.json

Add --dry-run to print what would be called without touching the device.
"""
import argparse
import json
import shlex
import os
import statistics
import struct
import subprocess
import sys
import tempfile
import time

# IOECService transaction codes (framework.jar, android.onyx.optimization.IOECService)
GET = {
    "color_mode": 62,        # String: optimal | vivid | custom
    "color_config": 60,      # String: JSON {brightness,enable,gamma,monoLevel,saturation}
    "mono_level": 38,        # int
    "cfa_saturation": 36,    # int 0..100
    "cfa_brightness": 34,    # int 0..5
    "dither_threshold": 52,  # int
    "bw_mode": 50,           # int 0 = colour (CFA_GRAY_SCALE_MODE_COLOR), 1 = BW only
    "turbo": 43,
    "anti_flicker": 49,
    "global_contrast": 32,   # int 0..100
    "user_mode": 57,
    "scrolling_refresh_mode": 24,
    "app_scope_refresh_mode": 26,
    "gc_interval": 47,
    "animation_duration": 45,
    "enhance": 55,
}
SET = {
    "color_mode": 61,        # String
    "color_config": 59,      # String mode, String json
    "mono_level": 37,        # int, bool(persist)
    "cfa_saturation": 35,    # int, bool
    "cfa_brightness": 33,    # int, bool
    "dither_threshold": 53,  # int
    "bw_mode": 51,           # int
    "turbo": 42,             # int, bool
    "anti_flicker": 48,      # int
    "global_contrast": 31,   # int, bool
    "user_mode": 56,         # int
}
# Constant.UPDATE_MODE_* on the same vendor generation
UPDATE_MODES = {"normal": 0, "du": 1, "a2": 2, "regal": 3, "x": 4, "regal_plus": 5}
COLOUR_SETS = ["optimal", "vivid", "custom"]

# Captured device state lives in the temp dir, not beside the script: it is per-unit
# data and must never be committed.
STATE = os.path.join(tempfile.gettempdir(), "goc7-vendor-colour-state.json")
SH = os.environ.get("BOOKEDOS_SERIAL")


def adb(*args, binary=False):
    cmd = ["adb"] + (["-s", SH] if SH else []) + list(args)
    r = subprocess.run(cmd, capture_output=True)
    if r.returncode != 0:
        sys.exit(f"adb {' '.join(args)} failed: {r.stderr.decode(errors='replace')}")
    return r.stdout if binary else r.stdout.decode(errors="replace")


def call(service, code, *args, expect=None):
    # This build's `service` takes space-separated typed args -- `s16 STR`, `i32 N`
    # -- so translate the compact `s16:...` / `i32:N` tokens used at the call sites.
    # adb joins argv with spaces and the *device* shell re-parses the result, so each
    # token is quoted here (the colour-config JSON carries braces and quotes).
    argv = ["shell", "service", "call", service, str(code)]
    for a in args:
        kind, _, val = a.partition(":")
        if kind not in ("s16", "i32", "i64", "f", "d", "null"):
            sys.exit(f"bad service arg {a!r}")
        argv += [kind] if kind == "null" else [kind, shlex.quote(val)]
    out = adb(*argv)
    if "Exception" in out or "unknown option" in out:
        raise RuntimeError(out.strip())
    return parse(out) if expect else None


def _fail(dump):
    raise RuntimeError(f"unparsable binder reply: {dump.strip()}")


def parse(dump):
    """Decode a `service call` hex dump: status int, then the return value.

    `service call` prints either one compact line or an address-prefixed grid, so
    strip the labels and the ASCII gutter first, then read every 32-bit word.
    """
    import re
    txt = re.sub(r"0x[0-9a-f]{8}:", " ", dump)      # grid address labels
    txt = re.sub(r"'[^']*'", " ", txt)             # ASCII gutter
    txt = txt.replace("(", " ").replace(")", " ")
    words = [int(t, 16) for t in re.findall(r"\b[0-9a-f]{8}\b", txt)]
    if len(words) < 2:
        return None if words and words[0] == 0 else _fail(dump)
    status, first = words[0], words[1]
    if status != 0:
        raise RuntimeError(f"binder status {status}: {dump}")
    body = b"".join(struct.pack("<I", w) for w in words[2:])
    if 0 < first < 4096 and len(body) >= first * 2 and body[1:2] == b"\x00":
        return body[: first * 2].decode("utf-16-le", errors="replace").rstrip("\x00")
    if 0 < first < 4096 and len(body) >= first and body[:first].isascii():
        return body[:first].decode(errors="replace")
    return first


def get_state():
    return {k: call("oec_service", c, expect=True) for k, c in GET.items()}


def screencap(path):
    # `screencap` without -p emits a raw width/height framed RGBA dump, not a PNG.
    raw = adb("exec-out", "screencap", "-p", binary=True)
    if raw[:8] != b"\x89PNG\r\n\x1a\n":
        raise RuntimeError(f"not a PNG ({len(raw)} bytes, starts {raw[:8]!r})")
    with open(path, "wb") as f:
        f.write(raw)
    return path


def decode_png(path):
    """Minimal filter-aware PNG reader (stdlib only): returns (w, h, channels, rgb rows)."""
    import zlib
    data = open(path, "rb").read()
    pos, idat = 8, b""
    w = h = depth = ctype = 0
    while pos + 8 <= len(data):
        ln, typ = struct.unpack(">I4s", data[pos:pos + 8])
        body = data[pos + 8:pos + 8 + ln]
        if typ == b"IHDR":
            w, h, depth, ctype, comp, filt, interlace = struct.unpack(">IIBBBBB", body)
            if interlace or comp or filt or depth != 8:
                raise RuntimeError(f"unsupported PNG (depth {depth} ctype {ctype} "
                                   f"interlace {interlace})")
        elif typ == b"IDAT":
            idat += body
        elif typ == b"IEND":
            break
        pos += 12 + ln
    ch = {0: 1, 2: 3, 4: 2, 6: 4}[ctype]
    raw = zlib.decompress(idat)
    stride = w * ch
    if len(raw) != h * (stride + 1):
        raise RuntimeError(f"zlib stream {len(raw)} != {h * (stride + 1)}")
    prev = bytearray(stride)
    rows = []
    for y in range(h):
        ft = raw[y * (stride + 1)]
        cur = bytearray(raw[y * (stride + 1) + 1:(y + 1) * (stride + 1)])
        if ft == 1:                                            # Sub
            for i in range(ch, stride):
                cur[i] = (cur[i] + cur[i - ch]) & 0xFF
        elif ft == 2:                                          # Up
            for i in range(stride):
                cur[i] = (cur[i] + prev[i]) & 0xFF
        elif ft == 3:                                          # Average
            for i in range(stride):
                a = cur[i - ch] if i >= ch else 0
                cur[i] = (cur[i] + ((a + prev[i]) >> 1)) & 0xFF
        elif ft == 4:                                          # Paeth
            for i in range(stride):
                a = cur[i - ch] if i >= ch else 0
                b = prev[i]
                c = prev[i - ch] if i >= ch else 0
                p, pa, pb, pc = a + b - c, abs(b - c), abs(a - c), abs(a + b - 2 * c)
                cur[i] = (cur[i] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 0xFF
        elif ft != 0:
            raise RuntimeError(f"bad row filter {ft} at y={y}")
        rows.append(bytes(cur))
        prev = cur
    return w, h, ch, rows


def stats(png):
    """Luminance / saturation statistics on a coarse grid, plus a content hash so a
    moving screen cannot masquerade as a colour-mode change."""
    try:
        w, h, ch, rows = decode_png(png)
        step = max(1, w // 64)
        lum, spread, px = [], [], []
        for y in range(0, h, max(1, h // 64)):
            row = rows[y]
            for x in range(0, w, step):
                o = x * ch
                r, g, b = row[o], row[o + 1], row[o + 2]
                px.append((r, g, b))
                lum.append(0.2126 * r + 0.7152 * g + 0.0722 * b)
                spread.append(max(r, g, b) - min(r, g, b))
        return {
            "size": f"{w}x{h}",
            "mean_lum": round(statistics.fmean(lum), 2),
            "mean_sat": round(statistics.fmean(spread), 2),
            "p95_sat": sorted(spread)[int(len(spread) * 0.95)],
            "unique_rgb": len(set(px)),
            "grid_hash": hash(tuple(px)) & 0xFFFFFFFF,
        }
    except Exception as e:                                    # never fail a sweep on stats
        return {"error": repr(e)}


def save_state():
    s = get_state()
    json.dump(s, open(STATE, "w"), indent=1, sort_keys=True)
    return s


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["get", "sweep", "mode", "sat", "restore", "codes"])
    ap.add_argument("value", nargs="?", default=None)
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--out", default="/tmp/goc7-colour")
    a = ap.parse_args()

    if a.cmd == "codes":
        for k, v in sorted(SET.items(), key=lambda kv: kv[1]):
            print(f"set  {v:>3}  {k}")
        for k, v in sorted(GET.items(), key=lambda kv: kv[1]):
            print(f"get  {v:>3}  {k}")
        print("update modes:", UPDATE_MODES)
        return

    if a.cmd == "get":
        print(json.dumps(get_state(), indent=1, sort_keys=True))
        return

    if a.cmd == "restore":
        if not os.path.exists(STATE):
            sys.exit(f"no captured state at {STATE}; run `sweep` or `get` first")
        s = json.load(open(STATE))
        if a.dry_run:
            print("would restore", s)
            return
        call("oec_service", SET["color_mode"], f"s16:{s['color_mode']}")
        call("oec_service", SET["color_config"], f"s16:{s['color_mode']}", f"s16:{s['color_config']}")
        for key in ("cfa_saturation", "cfa_brightness", "mono_level"):
            if isinstance(s.get(key), int):
                call("oec_service", SET[key], f"i32:{s[key]}", "i32:1")
        print("restored:", s["color_mode"])
        return

    if a.cmd == "mode":
        if a.value not in COLOUR_SETS:
            sys.exit(f"mode must be one of {COLOUR_SETS}")
        if a.dry_run:
            print(f"would setColorMode({a.value})")
            return
        save_state()
        call("oec_service", SET["color_mode"], f"s16:{a.value}")
        print("color_mode ->", call("oec_service", GET["color_mode"], expect=True))
        return

    if a.cmd == "sat":
        v = int(a.value)
        if not 0 <= v <= 100:
            sys.exit("saturation is 0..100 (Constant.CFA_SATURATION_*)")
        if a.dry_run:
            print(f"would setCFAColorSaturation({v})")
            return
        save_state()
        call("oec_service", SET["cfa_saturation"], f"i32:{v}", "i32:1")
        print("cfa_saturation ->", call("oec_service", GET["cfa_saturation"], expect=True))
        return

    if a.cmd == "sweep":
        os.makedirs(a.out, exist_ok=True)
        before = save_state()
        print("captured state ->", STATE)
        print(json.dumps(before, indent=1, sort_keys=True))
        rows = []
        for mode in COLOUR_SETS:
            call("oec_service", SET["color_mode"], f"s16:{mode}")
            time.sleep(1.5)
            png = screencap(os.path.join(a.out, f"mode-{mode}.png"))
            rows.append({"color_mode": mode, "screen": stats(png)})
        # setCFAColorSaturation() alone is refused outside the `custom` colour set
        # (returns NULL, getter keeps the stored value).  The custom knobs travel as
        # one JSON document via setColorConfig(mode, json) with enable:true.
        call("oec_service", SET["color_mode"], "s16:custom")
        time.sleep(1.0)
        base = json.loads(before["color_config"])
        for sat in (0, 50, 100):
            cfg = dict(base, enable=True, saturation=sat)
            call("oec_service", SET["color_config"], "s16:custom",
                 "s16:" + json.dumps(cfg, separators=(",", ":")))
            time.sleep(1.5)
            png = screencap(os.path.join(a.out, f"sat-{sat}.png"))
            rows.append({"color_mode": "custom", "cfa_saturation": sat,
                         "readback": call("oec_service", GET["color_config"], expect=True),
                         "screen": stats(png)})
        # put the unit back exactly as found
        call("oec_service", SET["color_mode"], f"s16:{before['color_mode']}")
        call("oec_service", SET["color_config"], f"s16:{before['color_mode']}",
             f"s16:{before['color_config']}")
        if isinstance(before.get("cfa_saturation"), int):
            call("oec_service", SET["cfa_saturation"], f"i32:{before['cfa_saturation']}", "i32:1")
        print("\nrestored ->", call("oec_service", GET["color_mode"], expect=True))
        print(json.dumps(rows, indent=1))
        json.dump({"before": before, "rows": rows}, open(os.path.join(a.out, "sweep.json"), "w"),
                  indent=1)


if __name__ == "__main__":
    main()
