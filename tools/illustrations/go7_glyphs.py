# SPDX-License-Identifier: AGPL-3.0-only
"""Small Go 7 glyphs (24 dp vectors) for the row icons that drew a phone (menu walk 2026-11-15: "remember we
will need our go 7 graphic to replace phone graphic"). The device is the one go7_nav_lottie.py and the lock screen
illustration draw: body about 0.94 as wide as tall, a 3:4 screen with a thin bezel left, top and bottom, the wide grip
on the right holding the two page buttons. Filled with even-odd holes and tinted ?android:attr/colorControlNormal like
the stock icons, so they follow the theme.

    python3 -I tools/illustrations/go7_glyphs.py <res dir> name=kind ...
    kinds: device, update, gestures
"""
import os, sys

PALMA = os.environ.get("BOOKEDOS_DEVICE") == "palma"   # the Boox Palma (2026-11-20): tall, narrow, keys on both edges
BODY = (3.5, 3.0, 20.5, 21.0)       # l t r b
SCREEN = (5.0, 4.5, 16.25, 19.5)    # 3:4
BUTTONS = [(17.7, 8.6, 19.2, 11.4), (17.7, 12.6, 19.2, 15.4)]


def rrect(l, t, r, b, rad):
    return (f"M{l + rad},{t} H{r - rad} A{rad},{rad} 0 0 1 {r},{t + rad} V{b - rad} A{rad},{rad} 0 0 1 {r - rad},{b} "
            f"H{l + rad} A{rad},{rad} 0 0 1 {l},{b - rad} V{t + rad} A{rad},{rad} 0 0 1 {l + rad},{t} Z")


def device_palma():
    """the Palma: body 9 x 20 (0.45), a 1:2 screen, power and rocker as tabs on the right edge, the left key on the left"""
    p = rrect(7.4, 2.0, 16.6, 22.0, 1.8) + " " + rrect(8.7, 3.6, 15.3, 20.4, 0.5)
    for (l, t, r, b) in ((16.6, 5.0, 17.6, 7.2), (16.6, 8.4, 17.6, 12.6), (6.4, 9.0, 7.4, 11.4)):
        p += " M%s,%s H%s V%s H%s Z" % (l, t, r, b, l)
    return p


def device():
    p = rrect(*BODY, 2.0) + " " + rrect(*SCREEN, 0.6)
    for btn in BUTTONS:
        p += " " + rrect(*btn, 0.5)
    return p


EXTRA = {
    "device": "",
    # a download arrow on the screen (System updates)
    "update": " M10.0,7.0 H11.25 V12.6 L13.1,10.75 L14.0,11.65 L10.625,15.0 L7.25,11.65 L8.15,10.75 L10.0,12.6 Z"
              " M7.25,16.2 H14.0 V17.4 H7.25 Z",
    # a swipe: a dot and a stroke along the screen (Gestures)
    "gestures": " M8.6,8.2 A1.6,1.6 0 1 1 8.6,11.4 A1.6,1.6 0 1 1 8.6,8.2 Z M8.0,12.6 H9.2 V17.4 H8.0 Z"
                " M10.4,15.6 L13.6,12.4 L14.45,13.25 L11.25,16.45 Z",
}


def extra(kind):
    if not EXTRA[kind]:
        return ""
    d = '<path android:fillColor="#ffffffff" android:pathData="' + EXTRA[kind].strip() + '" />'
    if not PALMA:
        return d
    # the Go 7 screen (5..16.25, 4.5..19.5) mapped onto the Palma's narrower one (8.7..15.3, 3.6..20.4)
    return ('<group android:translateX="12" android:translateY="12" android:scaleX="0.62" android:scaleY="0.62">'
            '<group android:translateX="-10.625" android:translateY="-12">' + d + '</group></group>')


def vector(kind):
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- {"Palma" if PALMA else "Go 7"} glyph ({kind}), tools/illustrations/go7_glyphs.py -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24"
    android:tint="?android:attr/colorControlNormal">
    <path android:fillType="evenOdd" android:fillColor="#ffffffff"
        android:pathData="{device_palma() if PALMA else device()}" />
    {extra(kind)}
</vector>
'''


if __name__ == "__main__":
    res = sys.argv[1]
    os.makedirs(os.path.join(res, "drawable"), exist_ok=True)
    for arg in sys.argv[2:]:
        name, kind = arg.split("=")
        open(os.path.join(res, "drawable", name + ".xml"), "w").write(vector(kind))
        print("wrote", name, kind)
