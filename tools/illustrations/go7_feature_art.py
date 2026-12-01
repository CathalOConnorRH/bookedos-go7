# SPDX-License-Identifier: AGPL-3.0-only
"""Settings' feature pictures redrawn as the Go 7 in ink lines (menu walk 2026-11-15: "remember we will need our
go 7 graphic to replace phone graphic"). Stock pictures were a phone with tonal greys and colour (Bubbles, Notification
cooldown, Aspect ratio, Flash notifications) or colour art (Modes: Sleeping's vase and the rest).

The device is go7_nav_lottie.py's: body 0.92 as wide as tall, a 3:4 screen with a thin bezel left, top and bottom, the
wide grip on the right with the two page buttons, a page of text lines on the screen. A small mark per feature.

Two outputs, same drawing:
  - static Lottie files (raw/ and raw-night/: black on white by day, white on black at night) for the Lottie pictures;
    layer names avoid Settings' recolour keypaths (.grey600, .blue600 ...);
  - vector drawables (drawable/) whose ink is ?android:attr/textColorPrimary and paper ?android:attr/colorBackground,
    so they follow the theme by themselves.

    python3 -I tools/illustrations/go7_feature_art.py <res dir>
"""
import json, math, os, sys

# ------------------------------------------------------------------ geometry (canvas units, scaled per picture)


PALMA = os.environ.get("BOOKEDOS_DEVICE") == "palma"   # the Boox Palma (2026-11-20): its own body, buttons and screen


def palma_parts(W, H, scale=1.0, cx=None, cy=None):
    """The Palma as the Quick Panel's rotation icons draw it (tools/make-palma-rot-icons.py, approved by the owner): a tall
    narrow body (0.49 as wide as tall), a 1:2 screen with an even bezel, the power key and the volume rocker on the right
    edge, the customisable key on the left edge, a page of text lines on the screen."""
    bh = 270 * scale; u = bh / 114; bw = 56 * u
    cx = W / 2 if cx is None else cx; cy = H / 2 if cy is None else cy
    bx, by = cx - bw / 2, cy - bh / 2
    sx, sy, sw, sh = bx + 6 * u, by + 9 * u, 44 * u, 96 * u
    p = [("rect", (bx + bw / 2, by + bh / 2, bw, bh, 9 * u, "paper", "ink")),
         ("rect", (sx + sw / 2, sy + sh / 2, sw, sh, 2 * u, "paper", "ink")),
         ("rect", (bx + bw + 1.5 * u, by + 19.5 * u, 3 * u, 9 * u, 1.2 * u, "paper", "ink")),    # power
         ("rect", (bx + bw + 1.5 * u, by + 39.5 * u, 3 * u, 19 * u, 1.2 * u, "paper", "ink")),   # volume rocker
         ("rect", (bx - 1.5 * u, by + 42 * u, 3 * u, 10 * u, 1.2 * u, "paper", "ink"))]          # the left key
    lx = sx + 7 * u; lw = sw - 14 * u
    p.append(("rect", (sx + sw / 2, sy + 9 * u, lw, 3.6 * u, 1.8 * u, "ink", None)))
    for i, f in enumerate((1, 1, 0.8, 1, 0.9, 0.6, 1, 0.85, 1, 0.7)):
        w = lw * f; p.append(("rect", (lx + w / 2, sy + (19 + i * 7) * u, w, 2.2 * u, 1.1 * u, "ink", None)))
    return p, dict(bx=bx, by=by, bw=bw, bh=bh, sx=sx, sy=sy, sw=sw, sh=sh, s=scale)


def device_parts(W, H, scale=1.0, cx=None, cy=None):
    """[(kind, args)] in canvas units: body, screen, buttons, page lines. kind: rect(cx,cy,w,h,r,fill,stroke)"""
    if PALMA:
        return palma_parts(W, H, scale, cx, cy)
    bh = 270 * scale; bw = round(bh * 0.92)
    cx = W / 2 if cx is None else cx; cy = H / 2 if cy is None else cy
    bx, by = cx - bw / 2, cy - bh / 2
    bez = 7 * scale; sh = bh - 2 * bez; sw = sh * 3 / 4; sx, sy = bx + bez, by + bez
    gx0 = sx + sw; gcx = (gx0 + bx + bw) / 2
    p = [("rect", (bx + bw / 2, by + bh / 2, bw, bh, 14 * scale, "paper", "ink")),
         ("rect", (sx + sw / 2, sy + sh / 2, sw, sh, 3 * scale, "paper", "ink"))]
    for f in (0.44, 0.58):
        p.append(("rect", (gcx, by + bh * f, 12 * scale, 32 * scale, 4 * scale, "paper", "ink")))
    lx = sx + 18 * scale; lw = sw - 36 * scale
    p.append(("rect", (sx + sw / 2, sy + 30 * scale, lw, 10 * scale, 5 * scale, "ink", None)))
    for i, f in enumerate((1, 1, 0.8, 1, 0.9, 0.6, 1, 0.85)):
        w = lw * f; p.append(("rect", (lx + w / 2, sy + (58 + i * 18) * scale, w, 6 * scale, 3 * scale, "ink", None)))
    return p, dict(bx=bx, by=by, bw=bw, bh=bh, sx=sx, sy=sy, sw=sw, sh=sh, s=scale)


def mark(name, g):
    """the feature's own mark, in canvas units"""
    s, sx, sy, sw, sh = g["s"], g["sx"], g["sy"], g["sw"], g["sh"]
    out = []
    if name == "bubbles":            # a round chat bubble floating at the screen's right edge, with a tail
        cx, cy, d = sx + sw - 6 * s, sy + sh * 0.55, 54 * s
        out.append(("ellipse", (cx, cy, d, "paper", "ink")))
        out.append(("poly", ([(cx - d * 0.35, cy + d * 0.3), (cx - d * 0.55, cy + d * 0.6), (cx - d * 0.05, cy + d * 0.48)], True, "paper", "ink")))
        for k in (-1, 0, 1):
            out.append(("ellipse", (cx + k * 13 * s, cy, 7 * s, "ink", None)))
    elif name == "cooldown":         # a notification card on the screen with a lowered-volume speaker
        cx, cy, w, h = sx + sw / 2, sy + sh * 0.42, sw - 24 * s, 64 * s
        out.append(("rect", (cx, cy, w, h, 10 * s, "paper", "ink")))
        out.append(("ellipse", (cx - w / 2 + 22 * s, cy, 22 * s, None, "ink")))
        out.append(("rect", (cx + 14 * s, cy - 10 * s, w * 0.5, 6 * s, 3 * s, "ink", None)))
        out.append(("rect", (cx + 4 * s, cy + 10 * s, w * 0.35, 6 * s, 3 * s, "ink", None)))
        ox, oy = sx + sw / 2 - 14 * s, sy + sh * 0.72      # speaker with one short wave
        out.append(("poly", ([(ox - 10 * s, oy - 7 * s), (ox - 2 * s, oy - 7 * s), (ox + 8 * s, oy - 16 * s), (ox + 8 * s, oy + 16 * s),
                              (ox - 2 * s, oy + 7 * s), (ox - 10 * s, oy + 7 * s)], True, "ink", None)))
        out.append(("poly", ([(ox + 18 * s, oy - 8 * s), (ox + 23 * s, oy), (ox + 18 * s, oy + 8 * s)], False, None, "ink")))
    elif name == "aspect":           # a frame around the screen with two diagonal resize arrows
        m = 10 * s
        out.append(("rect", (sx + sw / 2, sy + sh / 2, sw - 2 * m, sh - 2 * m, 4 * s, None, "ink")))
        for (ax, ay, dx, dy) in ((sx + m + 6 * s, sy + m + 6 * s, 1, 1), (sx + sw - m - 6 * s, sy + sh - m - 6 * s, -1, -1)):
            L = 34 * s
            out.append(("poly", ([(ax, ay), (ax + dx * L, ay + dy * L)], False, None, "ink")))
            out.append(("poly", ([(ax + dx * 16 * s, ay), (ax, ay), (ax, ay + dy * 16 * s)], False, None, "ink")))
    elif name == "flash":            # rays around the device: the screen flashes
        cx, cy = g["bx"] + g["bw"] / 2, g["by"] + g["bh"] / 2
        r0, r1 = g["bh"] / 2 + 12 * s, g["bh"] / 2 + 44 * s
        for a in range(0, 360, 30):
            t = math.radians(a)
            if abs(math.cos(t)) > 0.95:
                continue
            out.append(("poly", ([(cx + r0 * math.cos(t) * 0.95, cy + r0 * math.sin(t)), (cx + r1 * math.cos(t) * 0.95, cy + r1 * math.sin(t))], False, None, "ink")))
    else:                            # Modes: an emblem in a circle at the lower right of the device
        cx, cy, d = g["bx"] + g["bw"] - 10 * s, g["by"] + g["bh"] - 18 * s, 96 * s
        out.append(("ellipse", (cx, cy, d, "paper", "ink")))
        r = d * 0.28
        if name == "bedtime":        # a crescent moon
            out.append(("crescent", (cx, cy, r)))
        elif name == "driving":      # a steering wheel
            out.append(("ellipse", (cx, cy, 2 * r, None, "ink")))
            out.append(("ellipse", (cx, cy, 0.6 * r, "ink", None)))
            out.append(("poly", ([(cx - r, cy), (cx + r, cy)], False, None, "ink")))
            out.append(("poly", ([(cx, cy), (cx, cy + r)], False, None, "ink")))
        elif name == "theater":      # a film frame
            out.append(("rect", (cx, cy, 2 * r, 1.5 * r, 3 * s, None, "ink")))
            out.append(("poly", ([(cx - r * 0.25, cy - r * 0.4), (cx + r * 0.4, cy), (cx - r * 0.25, cy + r * 0.4)], True, "ink", None)))
        elif name == "transit":      # a bus front
            out.append(("rect", (cx, cy - r * 0.1, 1.6 * r, 1.7 * r, 6 * s, None, "ink")))
            out.append(("poly", ([(cx - 0.8 * r, cy), (cx + 0.8 * r, cy)], False, None, "ink")))
            for k in (-1, 1):
                out.append(("ellipse", (cx + k * 0.45 * r, cy + 0.45 * r, 0.25 * r, "ink", None)))
        elif name == "immersive":    # an eye
            out.append(("poly", ([(cx - r, cy), (cx, cy - 0.6 * r), (cx + r, cy), (cx, cy + 0.6 * r)], True, None, "ink")))
            out.append(("ellipse", (cx, cy, 0.6 * r, "ink", None)))
        elif name == "managed":      # a briefcase
            out.append(("rect", (cx, cy + 0.15 * r, 2 * r, 1.4 * r, 4 * s, None, "ink")))
            out.append(("rect", (cx, cy - 0.75 * r, 0.8 * r, 0.5 * r, 2 * s, None, "ink")))
        else:                        # other, unknown: the do-not-disturb bar
            out.append(("rect", (cx, cy, 1.6 * r, 0.35 * r, 0.17 * r, "ink", None)))
    return out


# ------------------------------------------------------------------ Lottie output


def _tr():
    return {"ty": "tr", "p": {"a": 0, "k": [0, 0]}, "a": {"a": 0, "k": [0, 0]}, "s": {"a": 0, "k": [100, 100]}, "r": {"a": 0, "k": 0}, "o": {"a": 0, "k": 100}}


def _paint(fill, edge, col, sw):
    it = []
    if fill is not None:
        it.append({"ty": "fl", "nm": "fill", "c": {"a": 0, "k": col[fill] + [1]}, "o": {"a": 0, "k": 100}, "r": 1})
    if edge is not None:
        it.append({"ty": "st", "nm": "edge", "c": {"a": 0, "k": col[edge] + [1]}, "o": {"a": 0, "k": 100}, "w": {"a": 0, "k": sw}, "lc": 2, "lj": 2})
    return it


def lottie_group(kind, a, col, sw):
    if kind == "rect":
        cx, cy, w, h, r, fill, edge = a
        it = [{"ty": "rc", "nm": "box", "d": 1, "p": {"a": 0, "k": [cx, cy]}, "s": {"a": 0, "k": [w, h]}, "r": {"a": 0, "k": r}}]
        it += _paint(fill, edge, col, sw)
    elif kind == "ellipse":
        cx, cy, d, fill, edge = a
        it = [{"ty": "el", "nm": "dot", "d": 1, "p": {"a": 0, "k": [cx, cy]}, "s": {"a": 0, "k": [d, d]}}] + _paint(fill, edge, col, sw)
    elif kind == "poly":
        pts, closed, fill, edge = a
        z = [[0, 0]] * len(pts)
        it = [{"ty": "sh", "nm": "line", "ks": {"a": 0, "k": {"i": z, "o": z, "v": [list(p) for p in pts], "c": closed}}}] + _paint(fill, edge, col, sw)
    elif kind == "crescent":
        cx, cy, r = a
        it = [{"ty": "el", "nm": "dot", "d": 1, "p": {"a": 0, "k": [cx, cy]}, "s": {"a": 0, "k": [2 * r, 2 * r]}}] + _paint("ink", None, col, sw)
        g1 = {"ty": "gr", "nm": "part", "it": it + [_tr()]}
        it2 = [{"ty": "el", "nm": "dot", "d": 1, "p": {"a": 0, "k": [cx + 0.45 * r, cy - 0.3 * r]}, "s": {"a": 0, "k": [1.7 * r, 1.7 * r]}}] + _paint("paper", None, col, sw)
        return [{"ty": "gr", "nm": "part", "it": it2 + [_tr()]}, g1]
    return [{"ty": "gr", "nm": "part", "it": it + [_tr()]}]


def lottie(W, H, scale, parts, night):
    col = {"ink": [1, 1, 1], "paper": [0, 0, 0]} if night else {"ink": [0, 0, 0], "paper": [1, 1, 1]}
    groups = []
    for kind, a in parts:
        groups += lottie_group(kind, a, col, 3 * scale)
    layer = {"ddd": 0, "ind": 1, "ty": 4, "nm": "go7", "sr": 1, "ip": 0, "op": 60, "st": 0, "bm": 0,
             "ks": {"o": {"a": 0, "k": 100}, "r": {"a": 0, "k": 0}, "p": {"a": 0, "k": [0, 0, 0]}, "a": {"a": 0, "k": [0, 0, 0]}, "s": {"a": 0, "k": [100, 100, 100]}},
             "shapes": list(reversed(groups))}   # Lottie draws a layer's groups last-to-first
    return {"v": "5.7.4", "fr": 60, "ip": 0, "op": 60, "w": W, "h": H, "nm": "go7", "ddd": 0, "assets": [], "layers": [layer]}


# ------------------------------------------------------------------ vector drawable output


def _rr(cx, cy, w, h, r):
    l, t, rr_, b = cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2
    r = min(r, w / 2, h / 2)
    f = lambda v: f"{v:.2f}"
    return (f"M{f(l + r)},{f(t)} H{f(rr_ - r)} A{f(r)},{f(r)} 0 0 1 {f(rr_)},{f(t + r)} V{f(b - r)} A{f(r)},{f(r)} 0 0 1 {f(rr_ - r)},{f(b)} "
            f"H{f(l + r)} A{f(r)},{f(r)} 0 0 1 {f(l)},{f(b - r)} V{f(t + r)} A{f(r)},{f(r)} 0 0 1 {f(l + r)},{f(t)} Z")


def _el(cx, cy, d):
    r = d / 2
    return f"M{cx - r:.2f},{cy:.2f} A{r:.2f},{r:.2f} 0 1 1 {cx + r:.2f},{cy:.2f} A{r:.2f},{r:.2f} 0 1 1 {cx - r:.2f},{cy:.2f} Z"


def vector(W, H, scale, parts):
    INK, PAPER = "?android:attr/textColorPrimary", "?android:attr/colorBackground"
    sw = 3 * scale
    out = []

    def emit(d, fill, edge):
        a = f'<path android:pathData="{d}"'
        if fill:
            a += f' android:fillColor="{INK if fill == "ink" else PAPER}"'
        if edge:
            a += f' android:strokeColor="{INK}" android:strokeWidth="{sw:.2f}" android:strokeLineCap="round" android:strokeLineJoin="round"'
        out.append(a + " />")
    for kind, a in parts:
        if kind == "rect":
            cx, cy, w, h, r, fill, edge = a; emit(_rr(cx, cy, w, h, r), fill, edge)
        elif kind == "ellipse":
            cx, cy, d, fill, edge = a; emit(_el(cx, cy, d), fill, edge)
        elif kind == "poly":
            pts, closed, fill, edge = a
            d = "M" + " L".join(f"{x:.2f},{y:.2f}" for x, y in pts) + (" Z" if closed else "")
            emit(d, fill, edge)
        elif kind == "crescent":
            cx, cy, r = a; emit(_el(cx, cy, 2 * r), "ink", None); emit(_el(cx + 0.45 * r, cy - 0.3 * r, 1.7 * r), "paper", None)
    body = "\n    ".join(out)
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- The {"Palma" if PALMA else "Go 7"}, tools/illustrations/go7_feature_art.py (ink and paper follow the theme) -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="{W}dp" android:height="{H}dp" android:viewportWidth="{W}" android:viewportHeight="{H}">
    {body}
</vector>
'''


LOTTIES = [("lottie_bubbles", 412, 300, "bubbles"), ("lottie_notification_cooldown", 824, 600, "cooldown"),
           ("user_aspect_ratio_education", 412, 300, "aspect")]
VECTORS = [("flash_notifications_illustration", 412, 300, "flash")] + [
    (f"modes_interstitial_{m}{x}", 412, 412, m) for m in ("bedtime", "driving", "theater", "transit", "immersive", "managed", "other", "unknown")
    for x in ("", "_expressive")]

if __name__ == "__main__":
    res = sys.argv[1]
    for d in ("raw", "raw-night", "drawable"):
        os.makedirs(os.path.join(res, d), exist_ok=True)
    for name, W, H, m in LOTTIES:
        scale = H / 300 * (0.85 if m != "cooldown" else 0.85)
        parts, g = device_parts(W, H, scale)
        parts += mark(m, g)
        for night, d in ((False, "raw"), (True, "raw-night")):
            json.dump(lottie(W, H, scale, parts, night), open(os.path.join(res, d, name + ".json"), "w"), separators=(",", ":"))
    for name, W, H, m in VECTORS:
        scale = (H / 300) * (0.55 if H == 412 else 0.8)   # Modes pictures are scaled to the page width: kept small so the button below stays clear
        parts, g = device_parts(W, H, scale)
        parts += mark(m, g)
        open(os.path.join(res, "drawable", name + ".xml"), "w").write(vector(W, H, scale, parts))
    print("written", len(LOTTIES), "Lottie pictures (day and night) and", len(VECTORS), "vector pictures to", res)
