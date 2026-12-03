#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""The no-Google build's own system apps in the Booked icon look (2026-11-15, menu walk: Settings' app lists showed them
in colour). Each gets a resource overlay that replaces its launcher icon with the same drawing make_icons.py gives our
apps: its own monochrome glyph (or, where it ships none, its foreground shape; Trebuchet, the home screen, gets the
Go 7 itself) inside the rounded box, in the theme's ink, on the drawer's colour. The themed (monochrome) layer is the
glyph alone. Resource names are bookedos_* so they never meet the target's own.
  python3 tools/icons/make_system_icons.py
Writes overlays/<dir>/res for each entry of SYSTEM; build each with tools/a17-overlay-build.sh <dir>."""
import os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(os.path.dirname(HERE), 'illustrations'))
import make_icons as mi       # BOX, BOX_STROKE, INK, write
import go7_glyphs

ROOT = mi.ROOT
# Each glyph: its paths (filled, even-odd; copied from the app's own icon), the centre of its drawing and the scale
# that makes it about 41 of 108 across (the themed glyph size). The boxed one is BOXED times larger.

def _ellipse(cx, cy, rx, ry, cw):
    s = 1 if cw else 0   # sweep 1 = clockwise on screen
    return 'M%g,%g A%g,%g 0 1,%d %g,%g A%g,%g 0 1,%d %g,%gZ' % (cx - rx, cy, rx, ry, s, cx + rx, cy, rx, ry, s, cx - rx, cy)


def _bar(x0, y0, x1, y1):
    return 'M%g,%g H%g V%g H%g Z' % (x0, y0, x1, y1, x0)


def globe(c=54, r=18.5, w=3):
    """The web's usual sign: a ring, a meridian, the equator and two parallels; each line w wide, filled non-zero."""
    h = w / 2
    d = _ellipse(c, c, r + h, r + h, True) + _ellipse(c, c, r - h, r - h, False)            # rim
    d += _ellipse(c, c, 8 + h, r + h, True) + _ellipse(c, c, 8 - h, r - h, False)           # meridian
    d += _bar(c - r, c - h, c + r, c + h)                                                    # equator
    for dy in (-10, 10):                                                                     # parallels, ends under the rim
        x = (r * r - dy * dy) ** 0.5
        d += _bar(c - x, c + dy - h, c + x, c + dy + h)
    return d


BOXED = 1.05
SYSTEM = {
    # Browser: a globe (2026-12-02, the owner: "change the web browser icon to look like a web browser icon"; was Jelly's
    # sparkle). Drawn here: rim, a meridian, the equator and two parallels, 3 wide like the box; non-zero fill so the
    # crossings stay solid (outlines clockwise, their holes anticlockwise).
    'booxos-lineage-jelly': dict(icon=('mipmap', 'ic_launcher'), what="Browser's globe", centre=(54, 54), scale=1.0, fill='nonZero',
        d=globe()),
    'booxos-lineage-documentsui': dict(icon=('mipmap', 'ic_launcher'), what="the system file picker's folder", centre=(54, 53), scale=0.88, d=
        'M34,38C31.791,38 30,39.791 30,42V68C30,70.209 31.791,72 34,72H74C76.209,72 78,70.209 78,68V42C78,39.791 76.209,38 74,38H58L54.586,34.586C54.211,34.211 53.702,34 53.172,34H38.828C38.298,34 37.789,34.211 37.414,34.586L34,38ZM75,68V51.264C70.891,47.97 65.676,46 60,46C47.08,46 36.545,56.209 36.02,69H74C74.552,69 75,68.552 75,68Z'),
    'booxos-settings-lineage': dict(icon=('drawable', 'ic_launcher_settings'), what="Settings' gear", centre=(54, 54), scale=0.93, d=
        'M59.23,33.567C59.162,32.683 58.424,32 57.538,32H50.527C49.64,32 48.903,32.683 48.835,33.567L48.74,34.795C48.59,36.744 47.247,38.369 45.556,39.349C43.865,40.33 41.812,40.661 40.049,39.816L38.936,39.283C38.136,38.899 37.175,39.196 36.732,39.965L33.228,46.034C32.784,46.803 33.007,47.784 33.739,48.286L34.755,48.981C36.368,50.086 37.109,52.045 37.109,54C37.109,55.955 36.368,57.914 34.755,59.019L33.739,59.714C33.007,60.216 32.784,61.197 33.228,61.966L36.732,68.035C37.175,68.803 38.136,69.101 38.936,68.717L40.049,68.184C41.812,67.339 43.865,67.67 45.556,68.651C47.247,69.631 48.59,71.257 48.74,73.205L48.835,74.433C48.903,75.317 49.64,76 50.527,76H57.538C58.424,76 59.162,75.317 59.23,74.433L59.324,73.205C59.474,71.257 60.817,69.631 62.508,68.651C64.199,67.67 66.252,67.339 68.015,68.184L69.128,68.717C69.928,69.101 70.889,68.803 71.332,68.035L74.837,61.966C75.28,61.197 75.058,60.216 74.325,59.714L73.31,59.019C71.696,57.915 70.955,55.955 70.955,54C70.955,52.045 71.696,50.085 73.31,48.981L74.325,48.285C75.058,47.784 75.28,46.803 74.837,46.034L71.332,39.965C70.889,39.196 69.928,38.899 69.128,39.283L68.015,39.816C66.252,40.661 64.199,40.33 62.508,39.349C60.817,38.369 59.474,36.744 59.324,34.795L59.23,33.567ZM68,54C68,61.732 61.732,68 54,68C46.268,68 40,61.732 40,54C40,46.268 46.268,40 54,40C61.732,40 68,46.268 68,54ZM47.799,54.826L51.543,56.489L53.207,60.233C53.525,60.948 54.54,60.948 54.858,60.233L56.522,56.489L60.265,54.826C60.98,54.508 60.98,53.492 60.265,53.174L56.522,51.511L54.858,47.767C54.54,47.052 53.525,47.052 53.207,47.767L51.543,51.511L47.799,53.174C47.084,53.492 47.084,54.508 47.799,54.826Z'),
    'booxos-lineage-cellbroadcast': dict(icon=('mipmap', 'ic_launcher_cell_broadcast'), what="Wireless alerts' loudspeaker", centre=(54, 54), scale=1.1, d=
        'M65,52.167V55.833H72.333V52.167H65ZM61.333,64.285C63.093,65.587 65.385,67.31 67.2,68.667C67.933,67.695 68.667,66.705 69.4,65.733C67.585,64.377 65.293,62.653 63.533,61.333C62.8,62.323 62.067,63.313 61.333,64.285ZM69.4,42.267C68.667,41.295 67.933,40.305 67.2,39.333C65.385,40.69 63.093,42.413 61.333,43.733C62.067,44.705 62.8,45.695 63.533,46.667C65.293,45.347 67.585,43.642 69.4,42.267ZM39.333,48.5C37.317,48.5 35.667,50.15 35.667,52.167V55.833C35.667,57.85 37.317,59.5 39.333,59.5H41.167V66.833H44.833V59.5H46.667L55.833,65V43L46.667,48.5H39.333ZM60.417,54C60.417,51.562 59.353,49.362 57.667,47.858V60.123C59.353,58.638 60.417,56.438 60.417,54Z'),
    # its accessibility service icon (Settings > Accessibility), the green tile before; three dots on a 24 viewport
    'booxos-lineage-a11ymenu': dict(icon=('drawable', 'ic_logo_app'), what="Accessibility Menu's three dots", centre=(12, 12), scale=3.0, d=
        'M7.875,10.625C7.1188,10.625 6.5,11.2437 6.5,12C6.5,12.7562 7.1188,13.375 7.875,13.375C8.6313,13.375 9.25,12.7562 9.25,12C9.25,11.2437 8.6313,10.625 7.875,10.625ZM16.125,10.625C15.3687,10.625 14.75,11.2437 14.75,12C14.75,12.7562 15.3687,13.375 16.125,13.375C16.8813,13.375 17.5,12.7562 17.5,12C17.5,11.2437 16.8813,10.625 16.125,10.625ZM10.625,12C10.625,11.2437 11.2438,10.625 12,10.625C12.7563,10.625 13.375,11.2437 13.375,12C13.375,12.7562 12.7563,13.375 12,13.375C11.2438,13.375 10.625,12.7562 10.625,12Z'),
    'booxos-lineage-launcher': dict(icon=('mipmap', 'ic_launcher'), what='the Go 7 (Trebuchet, the home screen)', centre=(12, 12), scale=2.28,
        d=go7_glyphs.device()),
}


def vector(spec, box):
    s = spec['scale'] * (BOXED if box else 1.0); cx, cy = spec['centre']
    out = ['<?xml version="1.0" encoding="utf-8"?>',
           '<!-- Generated by tools/icons/make_system_icons.py: %s%s, in @color/bookedos_icon_ink on no background. -->'
           % (spec['what'], ' inside the rounded box' if box else " alone (the themed icon's layer)"),
           '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
           '    android:width="108dp" android:height="108dp"',
           '    android:viewportWidth="108" android:viewportHeight="108">']
    if box:
        out += ['    <path android:strokeColor="@color/bookedos_icon_ink" android:strokeWidth="%g" android:fillColor="#00000000"' % mi.BOX_STROKE,
                '        android:pathData="%s" />' % mi.BOX]
    out += ['    <group android:pivotX="%g" android:pivotY="%g" android:scaleX="%g" android:scaleY="%g"' % (cx, cy, s, s),
            '        android:translateX="%g" android:translateY="%g">' % (round(54 - cx, 3), round(54 - cy, 3)),
            '        <path android:fillType="%s" android:fillColor="@color/bookedos_icon_ink" android:pathData="%s" />' % (spec.get('fill', 'evenOdd'), spec['d']),
            '    </group>', '</vector>', '']
    return '\n'.join(out)


ADAPTIVE = '''<?xml version="1.0" encoding="utf-8"?>
<!-- tools/icons/make_system_icons.py: this system app's icon in the Booked look, the glyph in the launcher's outline on
     the drawer's colour; the themed (monochrome) layer is the glyph alone. -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/bookedos_icon_bg" />
    <foreground android:drawable="@drawable/bookedos_icon_mark" />
    <monochrome android:drawable="@drawable/bookedos_icon_mono" />
</adaptive-icon>
'''
INK = mi.INK.replace('ic_launcher_ink', 'bookedos_icon_ink').replace('ic_launcher_bg', 'bookedos_icon_bg')


def svg(spec, colour, bg):
    s = spec['scale'] * BOXED; cx, cy = spec['centre']
    return ('<svg width="140" height="140" viewBox="18 18 72 72"><rect x="0" y="0" width="108" height="108" fill="%s"/>'
            '<path d="%s" fill="none" stroke="%s" stroke-width="%g"/>'
            '<g transform="translate(54 54) scale(%g) translate(%g %g)"><path fill-rule="%s" d="%s" fill="%s"/></g></svg>'
            % (bg, mi.BOX, colour, mi.BOX_STROKE, s, -cx, -cy, 'nonzero' if spec.get('fill') == 'nonZero' else 'evenodd', spec['d'], colour))


def main():
    for d, spec in SYSTEM.items():
        r = os.path.join(ROOT, 'overlays', d, 'res')
        mi.write(os.path.join(r, 'values', 'bookedos_icon_ink.xml'), INK % ('Black on white by day.', '#FF000000', '#FFFFFFFF'))
        mi.write(os.path.join(r, 'values-night', 'bookedos_icon_ink.xml'), INK % ('White on black in Dark theme.', '#FFFFFFFF', '#FF000000'))
        mi.write(os.path.join(r, 'drawable', 'bookedos_icon_mark.xml'), vector(spec, True))
        mi.write(os.path.join(r, 'drawable', 'bookedos_icon_mono.xml'), vector(spec, False))
        kind, name = spec['icon']
        mi.write(os.path.join(r, kind + ('-anydpi-v26' if kind == 'mipmap' else '-v26'), name + '.xml'), ADAPTIVE)   # adaptive icons need API 26
    if len(sys.argv) > 1:   # a preview page, on black and on white
        rows = ''.join('<div style="display:flex;gap:12px;padding:12px;background:%s">%s</div>' % (bg, ''.join(svg(sp, fg, bg) for sp in SYSTEM.values()))
                       for bg, fg in [('#000', '#fff'), ('#fff', '#000')])
        open(sys.argv[1], 'w').write('<!doctype html><meta charset="utf-8"><body style="margin:0">%s</body>' % rows)
        print('preview', sys.argv[1])


if __name__ == '__main__':
    main()
