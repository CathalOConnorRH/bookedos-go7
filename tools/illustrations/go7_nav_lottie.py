# SPDX-License-Identifier: AGPL-3.0-only
"""Settings > System > Navigation mode pictures drawn as the Go 7 (2026-11-13: "Navigation mode needs our Go 7
picture"). Writes static Lottie files over Settings' lottie_system_nav_fully_gestural and lottie_system_nav_3_button
(412 x 300, the stock canvas), day and night. The device is the one the lock screen illustration draws
(overlays/booxos-settings/res/drawable/lock_screen_notification_*.xml): body 0.92 as wide as tall, a 3:4 screen with a thin
bezel on the left, top and bottom, the wide grip on the right holding the two page buttons. Plain black on white by day,
inverted at night. Layer names avoid Settings' recolour keypaths (.grey600, .blue600 ...), so the colours stay as drawn.

    python3 -I tools/illustrations/go7_nav_lottie.py overlays/booxos-settings-cp4a/res
"""
import json, os, sys

W, H = 412, 300
BODY_H = 270; BODY_W = round(BODY_H * 0.92)            # 248
BX = (W - BODY_W) / 2; BY = (H - BODY_H) / 2            # 82, 15
BEZ = 7
SCR_H = BODY_H - 2 * BEZ; SCR_W = SCR_H * 3 / 4         # 256 x 192
SX = BX + BEZ; SY = BY + BEZ
GRIP_X0 = SX + SCR_W; GRIP_CX = (GRIP_X0 + BX + BODY_W) / 2

def rect(cx, cy, w, h, r, fill, edge=None, sw=3):
    it = [{"ty": "rc", "nm": "box", "d": 1, "p": {"a": 0, "k": [cx, cy]}, "s": {"a": 0, "k": [w, h]}, "r": {"a": 0, "k": r}}]
    if fill is not None: it.append({"ty": "fl", "nm": "fill", "c": {"a": 0, "k": fill + [1]}, "o": {"a": 0, "k": 100}, "r": 1})
    if edge is not None: it.append({"ty": "st", "nm": "edge", "c": {"a": 0, "k": edge + [1]}, "o": {"a": 0, "k": 100}, "w": {"a": 0, "k": sw}, "lc": 2, "lj": 2})
    it.append({"ty": "tr", "p": {"a": 0, "k": [0, 0]}, "a": {"a": 0, "k": [0, 0]}, "s": {"a": 0, "k": [100, 100]}, "r": {"a": 0, "k": 0}, "o": {"a": 0, "k": 100}})
    return {"ty": "gr", "nm": "part", "it": it}

def path(points, closed, fill, edge, sw=3):
    v = [list(p) for p in points]; z = [[0, 0]] * len(v)
    it = [{"ty": "sh", "nm": "line", "ks": {"a": 0, "k": {"i": z, "o": z, "v": v, "c": closed}}}]
    if fill is not None: it.append({"ty": "fl", "nm": "fill", "c": {"a": 0, "k": fill + [1]}, "o": {"a": 0, "k": 100}, "r": 1})
    if edge is not None: it.append({"ty": "st", "nm": "edge", "c": {"a": 0, "k": edge + [1]}, "o": {"a": 0, "k": 100}, "w": {"a": 0, "k": sw}, "lc": 2, "lj": 2})
    it.append({"ty": "tr", "p": {"a": 0, "k": [0, 0]}, "a": {"a": 0, "k": [0, 0]}, "s": {"a": 0, "k": [100, 100]}, "r": {"a": 0, "k": 0}, "o": {"a": 0, "k": 100}})
    return {"ty": "gr", "nm": "part", "it": it}

def ellipse(cx, cy, d, fill, edge, sw=3):
    it = [{"ty": "el", "nm": "dot", "d": 1, "p": {"a": 0, "k": [cx, cy]}, "s": {"a": 0, "k": [d, d]}}]
    if fill is not None: it.append({"ty": "fl", "nm": "fill", "c": {"a": 0, "k": fill + [1]}, "o": {"a": 0, "k": 100}, "r": 1})
    if edge is not None: it.append({"ty": "st", "nm": "edge", "c": {"a": 0, "k": edge + [1]}, "o": {"a": 0, "k": 100}, "w": {"a": 0, "k": sw}, "lc": 2, "lj": 2})
    it.append({"ty": "tr", "p": {"a": 0, "k": [0, 0]}, "a": {"a": 0, "k": [0, 0]}, "s": {"a": 0, "k": [100, 100]}, "r": {"a": 0, "k": 0}, "o": {"a": 0, "k": 100}})
    return {"ty": "gr", "nm": "part", "it": it}

PALMA = os.environ.get("BOOKEDOS_DEVICE") == "palma"


def device_palma(ink, paper, nav):
    """The Boox Palma (2026-11-20) as the Quick Panel's rotation icons draw it (tools/make-palma-rot-icons.py): a tall narrow
    body, a 1:2 screen, power and volume on the right edge, the customisable key on the left; same canvas and layers."""
    u = BODY_H / 114; bw = 56 * u; bx = (W - bw) / 2; by = BY
    sx, sy, sw, sh = bx + 6 * u, by + 9 * u, 44 * u, 96 * u
    parts = [rect(bx + bw / 2, by + BODY_H / 2, bw, BODY_H, 9 * u, paper, ink),
             rect(sx + sw / 2, sy + sh / 2, sw, sh, 2 * u, paper, ink),
             rect(bx + bw + 1.5 * u, by + 19.5 * u, 3 * u, 9 * u, 1.2 * u, paper, ink),
             rect(bx + bw + 1.5 * u, by + 39.5 * u, 3 * u, 19 * u, 1.2 * u, paper, ink),
             rect(bx - 1.5 * u, by + 42 * u, 3 * u, 10 * u, 1.2 * u, paper, ink)]
    lx = sx + 7 * u; lw = sw - 14 * u
    parts.append(rect(sx + sw / 2, sy + 9 * u, lw, 3.6 * u, 1.8 * u, ink, None))
    for i, f in enumerate((1, 1, 0.8, 1, 0.9, 0.6, 1, 0.85, 1)):
        w = lw * f; parts.append(rect(lx + w / 2, sy + (19 + i * 7) * u, w, 2.2 * u, 1.1 * u, ink, None))
    base = sy + sh - 7 * u
    if nav == "gesture":
        parts.append(rect(sx + sw / 2, base, sw * 0.42, 2.4 * u, 1.2 * u, ink, None))
    else:
        cx = sx + sw / 2; gap = sw * 0.3
        parts.append(path([(cx - gap + 5, base - 6), (cx - gap - 5, base), (cx - gap + 5, base + 6)], True, None, ink, 2.5))
        parts.append(ellipse(cx, base, 12, None, ink, 2.5))
        parts.append(rect(cx + gap, base, 11, 11, 2, None, ink, 2.5))
    layer = {"ddd": 0, "ind": 1, "ty": 4, "nm": "palma", "sr": 1, "ip": 0, "op": 60, "st": 0, "bm": 0,
             "ks": {"o": {"a": 0, "k": 100}, "r": {"a": 0, "k": 0}, "p": {"a": 0, "k": [0, 0, 0]}, "a": {"a": 0, "k": [0, 0, 0]}, "s": {"a": 0, "k": [100, 100, 100]}},
             "shapes": list(reversed(parts))}
    return {"v": "5.7.4", "fr": 60, "ip": 0, "op": 60, "w": W, "h": H, "nm": "palma_" + nav, "ddd": 0, "assets": [], "layers": [layer]}


def device(ink, paper, nav):
    parts = []
    # the body (grip included) and the screen
    parts.append(rect(BX + BODY_W / 2, BY + BODY_H / 2, BODY_W, BODY_H, 14, paper, ink))
    parts.append(rect(SX + SCR_W / 2, SY + SCR_H / 2, SCR_W, SCR_H, 3, paper, ink))
    # the two page buttons on the grip
    for cy in (BY + BODY_H * 0.44, BY + BODY_H * 0.58):
        parts.append(rect(GRIP_CX, cy, 12, 32, 4, paper, ink))
    # a page of text on the screen: a title bar and lines
    lx = SX + 18; lw = SCR_W - 36
    parts.append(rect(SX + SCR_W / 2, SY + 30, lw, 10, 5, ink, None))
    for i, f in enumerate((1, 1, 0.8, 1, 0.9, 0.6, 1, 0.85)):
        w = lw * f; parts.append(rect(lx + w / 2, SY + 58 + i * 18, w, 6, 3, ink, None))
    base = SY + SCR_H - 16
    if nav == "gesture":   # the home handle
        parts.append(rect(SX + SCR_W / 2, base, 56, 6, 3, ink, None))
    else:                  # back, home, recents
        cx = SX + SCR_W / 2; gap = 52
        parts.append(path([(cx - gap + 7, base - 8), (cx - gap - 7, base), (cx - gap + 7, base + 8)], True, None, ink, 2.5))
        parts.append(ellipse(cx, base, 16, None, ink, 2.5))
        parts.append(rect(cx + gap, base, 15, 15, 2, None, ink, 2.5))
    # Lottie draws a layer's groups last-to-first: reverse so the body sits under the screen and the screen under its page
    layer = {"ddd": 0, "ind": 1, "ty": 4, "nm": "go7", "sr": 1, "ip": 0, "op": 60, "st": 0, "bm": 0,
             "ks": {"o": {"a": 0, "k": 100}, "r": {"a": 0, "k": 0}, "p": {"a": 0, "k": [0, 0, 0]}, "a": {"a": 0, "k": [0, 0, 0]}, "s": {"a": 0, "k": [100, 100, 100]}},
             "shapes": list(reversed(parts))}
    return {"v": "5.7.4", "fr": 60, "ip": 0, "op": 60, "w": W, "h": H, "nm": "go7_" + nav, "ddd": 0, "assets": [], "layers": [layer]}

out = sys.argv[1]
for night, d in ((False, "raw"), (True, "raw-night")):
    ink, paper = ([1, 1, 1], [0, 0, 0]) if night else ([0, 0, 0], [1, 1, 1])
    os.makedirs(os.path.join(out, d), exist_ok=True)
    for nav, name in (("gesture", "lottie_system_nav_fully_gestural"), ("buttons", "lottie_system_nav_3_button")):
        json.dump((device_palma if PALMA else device)(ink, paper, nav), open(os.path.join(out, d, name + ".json"), "w"), separators=(",", ":"))
print("written to", out)
