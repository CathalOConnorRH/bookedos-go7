#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""The launcher icons of the apps made here: each app's logo inside one rounded box, both in the logo's colour, on no
background (2026-10-11: "no background for them. they have rounded box border the same color as the logo").

The colours (2026-10-12: "in light mode it would just be the icon and the border in black, and in [dark] mode the
icon and border would be in white. [neither] would have a background color"): @color/ic_launcher_ink, black by day and white
in Dark theme, and a background of @color/ic_launcher_bg, white by day and black at night, the drawer's own colour. A
transparent background is not possible here: the launcher keeps every icon as an opaque full square (its cache holds RGB
PNGs) and cuts its shape when it draws, so "transparent" came out as a black tile by day. The launcher also keeps that
square across a theme change; the display service has it drawn again then (icon_refresh, the IconRefresh alias).

The box (2026-10-12: "the surrounding box needs to be the same size as the borders of the rest of the icons") is the
launcher's own icon outline: the whole visible square, 18..90 of 108, with the corner the launcher cuts (measured from
Chrome's tile in the drawer: 8 px of 109, 5.3 of 72), drawn just inside it so the cut never takes a piece of it. The
<monochrome> layer, which the launcher's themed icons draw on the home screen, is the same drawing.
  python3 tools/icons/make_icons.py [preview.html]
Writes the resources of clock, epdsettings, inknotes, keyboard, reader, calculator, files, adblock, weather, camera and feeds, and with an argument a
preview page; app names after the preview path write only those apps (`make_icons.py preview.html weather`)."""
import os, struct, subprocess, sys, tempfile, zlib, base64

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
RES = lambda app: os.path.join(ROOT, 'apps', app, 'app', 'src', 'main', 'res')

# the box: the launcher's outline (18..90, corner 5.3), its outer edge 0.5 inside it: centre line 20..88, corner 3.3
BOX_LO, BOX_HI, BOX_R = 20.0, 88.0, 3.3
BOX = 'M%g,%g H%g A%g,%g 0 0,1 %g,%g V%g A%g,%g 0 0,1 %g,%g H%g A%g,%g 0 0,1 %g,%g V%g A%g,%g 0 0,1 %g,%g Z' % (
    BOX_LO + BOX_R, BOX_LO, BOX_HI - BOX_R, BOX_R, BOX_R, BOX_HI, BOX_LO + BOX_R, BOX_HI - BOX_R, BOX_R, BOX_R, BOX_HI - BOX_R, BOX_HI,
    BOX_LO + BOX_R, BOX_R, BOX_R, BOX_LO, BOX_HI - BOX_R, BOX_LO + BOX_R, BOX_R, BOX_R, BOX_LO + BOX_R, BOX_LO)
BOX_STROKE = 3.0
GROW = 1.45   # the logos grow with the box (50 -> 72 of 108)
MONO_GROW = 1.15   # the box-free glyph of the themed (dock) icon: about 41 of 108, as Play's and Chrome's themed glyphs (40..45)
GLYPH_STROKE = 3.0   # every logo line after scaling, the box's weight

def P(d, fill=False, stroke=None, cap=None, join=None):
    return dict(d=d, fill=fill, stroke=stroke, cap=cap, join=join)

# Each logo as drawn before (its own paths on the 108 canvas), the centre of its drawing, and the scale that fits it
# in the box with the same margin. Strokes are given in the logo's own units: GLYPH_STROKE / scale after scaling.
LOGOS = {
    'epdsettings': dict(what='a water drop', centre=(54, 51.75), scale=GROW * 0.62, paths=[
        P('M54,27C54,27 36,46.5 36,58.5A18,18 0 0,0 72,58.5C72,46.5 54,27 54,27z', fill=True)]),
    'clock': dict(what='an alarm clock: a round face, two bells, two feet, hands at ten past eight', centre=(54, 54.25), scale=GROW * 0.54, paths=[
        P('M54,33 A23,23 0 1,1 53.99,33 Z', stroke=True),
        P('M28,40 A13,13 0 0,1 45,27 L28,40 Z M80,40 A13,13 0 0,0 63,27 L80,40 Z', fill=True),
        P('M54,43 L54,56 L63,62 M40,75 L35,81 M68,75 L73,81', stroke=True, cap='round')]),
    'inknotes': dict(what='a nib and a written line', centre=(55, 59), scale=GROW * 0.53, paths=[
        P('M64,30 L78,44 L52,70 L38,70 L38,56 Z', fill=True),
        P('M30,84 C40,78 48,88 58,82 C66,77 72,84 80,80', stroke=True, cap='round')]),
    # the box is the keyboard's case: its rows of keys and the space bar inside it
    'keyboard': dict(what='rows of keys and a space bar, the box its case', centre=(56, 56), scale=GROW * 0.74, paths=[
        P('M33,45 h6 v6 h-6 Z M43,45 h6 v6 h-6 Z M53,45 h6 v6 h-6 Z M63,45 h6 v6 h-6 Z M73,45 h6 v6 h-6 Z '
          'M36,54 h6 v6 h-6 Z M46,54 h6 v6 h-6 Z M56,54 h6 v6 h-6 Z M66,54 h6 v6 h-6 Z M40,63 h28 v4 h-28 Z', fill=True)]),
    # BookedCalculator (plan section 7 step 5): the body, its display filled, a plus and an equals on the keys
    'calculator': dict(what='a calculator: its body, the display and a plus and an equals', centre=(54, 56), scale=GROW * 0.56, paths=[
        P('M38,30 L70,30 Q74,30 74,34 L74,78 Q74,82 70,82 L38,82 Q34,82 34,78 L34,34 Q34,30 38,30 Z', stroke=True),
        P('M40,36 L68,36 L68,48 L40,48 Z', fill=True),
        P('M46,57 L46,69 M40,63 L52,63 M58,60 L68,60 M58,67 L68,67', stroke=True, cap='round')]),
    # BookedOS Camera (2026-12-02, the Palma): the body with its top hump, the lens, the flash
    'camera': dict(what='a camera: its body with the hump, the lens and the flash', centre=(54, 57.5), scale=GROW * 0.5, paths=[
        P('M32,44 L44,44 L48,37 L60,37 L64,44 L76,44 Q80,44 80,48 L80,74 Q80,78 76,78 L32,78 Q28,78 28,74 L28,48 Q28,44 32,44 Z', stroke=True, join='round'),
        P('M44,60 A10,10 0 1,0 64,60 A10,10 0 1,0 44,60 Z', stroke=True),
        P('M69,51 A2.2,2.2 0 1,0 73.4,51 A2.2,2.2 0 1,0 69,51 Z', fill=True)]),
    # BookedFiles: a folder, its tab and the fold line
    'files': dict(what='a folder with its tab', centre=(54, 56.5), scale=GROW * 0.62, paths=[
        P('M33,41 L33,72 L75,72 L75,46 L54,46 L49,41 Z M33,52 L75,52', stroke=True, join='round')]),
    # Ad blocker (2026-11-17): a shield with a stroke through it
    'adblock': dict(what='a shield with a stroke through it', centre=(54, 55), scale=GROW * 0.6, paths=[
        P('M54,30 L74,37 L74,54 C74,67 65,76 54,80 C43,76 34,67 34,54 L34,37 Z', stroke=True, join='round'),
        P('M45,64 L63,46', stroke=True, cap='round')]),
    # Feeds (2026-12-02): the web feed sign, a dot and two arcs, as lines
    'feeds': dict(what='the web feed sign: a dot and two arcs', centre=(54, 54), scale=GROW * 0.6, paths=[
        P('M40.5,67.5 A3.5,3.5 0 1,1 40.49,67.5 Z', fill=True),
        P('M37,51 A20,20 0 0,1 57,71', stroke=True, cap='round'),
        P('M37,37 A34,34 0 0,1 71,71', stroke=True, cap='round')]),
    # BookedWeather (2026-11-18): a sun behind a cloud, line drawings
    'weather': dict(what='a sun behind a cloud', centre=(56, 50), scale=GROW * 0.55, paths=[
        P('M44,34 A8,8 0 1,1 43.99,34 Z', stroke=True),
        P('M33,42 L29.5,42 M36.2,34.2 L33.7,31.7 M44,31 L44,27.5 M51.8,34.2 L54.3,31.7 M36.2,49.8 L33.7,52.3', stroke=True, cap='round'),
        P('M50,72 L76,72 A7,7 0 0,0 76,58 A10,10 0 0,0 57,55 A9.2,9.2 0 0,0 50,72 Z', stroke=True, join='round')]),
}

def vector_xml(app, spec, box=True):
    cx, cy = spec['centre']; s = spec['scale'] if box else spec['scale'] / GROW * MONO_GROW
    out = ['<?xml version="1.0" encoding="utf-8"?>',
           ('<!-- Generated by tools/icons/make_icons.py: the launcher icon, %s inside the rounded box, both in\n'
            '     @color/ic_launcher_ink (black, white at night) on no background. -->' if box else
            '<!-- Generated by tools/icons/make_icons.py: the <monochrome> layer the home screen\'s themed icons draw: %s alone,\n'
            '     no box, at the size of the other apps\' themed glyphs (2026-11-14: no border in the dock). -->') % spec['what'],
           '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
           '    android:width="108dp" android:height="108dp"',
           '    android:viewportWidth="108" android:viewportHeight="108">',
           ] + (['    <path android:strokeColor="@color/ic_launcher_ink" android:strokeWidth="%g" android:fillColor="#00000000"' % BOX_STROKE,
           '        android:pathData="%s" />' % BOX] if box else []) + [
           '    <group android:pivotX="%g" android:pivotY="%g" android:scaleX="%g" android:scaleY="%g"' % (cx, cy, s, s),
           '        android:translateX="%g" android:translateY="%g">' % (round(54 - cx, 3), round(54 - cy, 3))]
    for p in spec['paths']:
        a = ['android:pathData="%s"' % p['d']]
        if p['fill']: a.insert(0, 'android:fillColor="@color/ic_launcher_ink"')
        if p['stroke']:
            a.insert(0, 'android:strokeColor="@color/ic_launcher_ink" android:strokeWidth="%g" android:fillColor="#00000000"' % round(GLYPH_STROKE / s, 3))
            if p['cap']: a.insert(1, 'android:strokeLineCap="%s"' % p['cap'])
            if p['join']: a.insert(1, 'android:strokeLineJoin="%s"' % p['join'])
        out.append('        <path %s />' % ' '.join(a))
    out += ['    </group>', '</vector>', '']
    return '\n'.join(out)

def svg_for(spec, colour):
    cx, cy = spec['centre']; s = spec['scale']
    g = []
    for p in spec['paths']:
        if p['fill']: g.append('<path d="%s" fill="%s"/>' % (p['d'], colour))
        if p['stroke']: g.append('<path d="%s" fill="none" stroke="%s" stroke-width="%g" stroke-linecap="%s" stroke-linejoin="%s"/>' % (p['d'], colour, GLYPH_STROKE / s, p['cap'] or 'butt', p['join'] or 'miter'))
    return ('<path d="%s" fill="none" stroke="%s" stroke-width="%g"/>' % (BOX, colour, BOX_STROKE) +
            '<g transform="translate(%g %g) scale(%g) translate(%g %g)">%s</g>' % (54, 54, s, -cx, -cy, ''.join(g)))

# ---------------------------------------------------------------------------------------------------- the reader's
# logo is a picture (res/drawable-nodpi/ic_launcher_fg.png, black on white, no alpha): cut out to its ink as alpha,
# fitted in the box, the box drawn round it, at 432 px (4 px a unit): one grey+alpha PNG, tinted by its <bitmap>.
N = 432; U = N / 108.0

def read_gray(png):
    with tempfile.TemporaryDirectory() as t:
        bmp = os.path.join(t, 'a.bmp')
        subprocess.run(['sips', '-s', 'format', 'bmp', png, '--out', bmp], check=True, capture_output=True)
        d = open(bmp, 'rb').read()
    off = struct.unpack('<I', d[10:14])[0]; w, h = struct.unpack('<ii', d[18:26]); bpp = struct.unpack('<H', d[28:30])[0]
    rs = ((w * bpp + 31) // 32) * 4; flip = h > 0; h = abs(h); B = bpp // 8
    g = []
    for y in range(h):
        r = d[off + (h - 1 - y if flip else y) * rs:][:rs]
        g.append([(r[x * B] + r[x * B + 1] + r[x * B + 2]) // 3 for x in range(w)])
    return w, h, g

def reader_png(scale_units=36.0 * GROW, box=True):
    w, h, g = read_gray(os.path.join(RES('reader'), 'drawable-nodpi', 'ic_launcher_fg.png'))
    ink = [[255 - v for v in row] for row in g]                     # ink coverage 0..255
    ys = [y for y in range(h) if max(ink[y]) > 40]; xs = [x for x in range(w) if max(ink[y][x] for y in ys) > 40]
    x0, x1, y0, y1 = xs[0], xs[-1] + 1, ys[0], ys[-1] + 1
    side = max(x1 - x0, y1 - y0)
    k = scale_units * U / side                                      # source px -> output px
    ox = 54 * U - (x0 + x1) / 2 * k; oy = 54 * U - (y0 + y1) / 2 * k
    alpha = [[0] * N for _ in range(N)]
    for Y in range(N):                                              # area sampling: each output px averages its source box
        sy0 = (Y - oy) / k; sy1 = (Y + 1 - oy) / k
        if sy1 <= y0 or sy0 >= y1: continue
        for X in range(N):
            sx0 = (X - ox) / k; sx1 = (X + 1 - ox) / k
            if sx1 <= x0 or sx0 >= x1: continue
            acc = 0.0; area = 0.0
            for sy in range(int(sy0), int(sy1) + 1):
                if sy < 0 or sy >= h: continue
                fy = min(sy1, sy + 1) - max(sy0, sy)
                if fy <= 0: continue
                row = ink[sy]
                for sx in range(int(sx0), int(sx1) + 1):
                    if sx < 0 or sx >= w: continue
                    fx = min(sx1, sx + 1) - max(sx0, sx)
                    if fx <= 0: continue
                    acc += row[sx] * fx * fy; area += fx * fy
            alpha[Y][X] = int(round(acc / area)) if area else 0
    # the box, 4x4 supersampled: inside the outer rounded square and outside the inner one
    def inside(px, py, half, r):
        dx = max(abs(px - 54 * U) - (half - r), 0); dy = max(abs(py - 54 * U) - (half - r), 0)
        return dx * dx + dy * dy <= r * r
    half = (BOX_HI - BOX_LO) / 2 * U; r = BOX_R * U; hw = BOX_STROKE / 2 * U
    for Y in (range(N) if box else ()):
        for X in range(N):
            c = 0
            for sy in range(4):
                for sx in range(4):
                    px = X + (sx + 0.5) / 4; py = Y + (sy + 0.5) / 4
                    if inside(px, py, half + hw, r + hw) and not inside(px, py, half - hw, r - hw): c += 1
            if c: alpha[Y][X] = max(alpha[Y][X], c * 255 // 16)
    raw = b''.join(b'\x00' + bytes(v for a in row for v in (0, a)) for row in alpha)
    def chunk(t, b): return struct.pack('>I', len(b)) + t + b + struct.pack('>I', zlib.crc32(t + b) & 0xffffffff)
    png = b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', N, N, 8, 4, 0, 0, 0)) + chunk(b'IDAT', zlib.compress(raw, 9)) + chunk(b'IEND', b'')
    return png

ADAPTIVE = '''<?xml version="1.0" encoding="utf-8"?>
<!-- The logo in the launcher's own outline, on the drawer's colour (white by day, black at night), so no tile shows
     (tools/icons/make_icons.py). The launcher's themed icons (the home screen's dock) draw the monochrome layer: the
     logo alone, no box, like every other app's themed glyph (2026-11-14); the keyboard keeps its box, its case. -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_bg" />
    <foreground android:drawable="@drawable/ic_launcher_mark" />
    <monochrome android:drawable="@drawable/%s" />
</adaptive-icon>
'''
INK = '''<?xml version="1.0" encoding="utf-8"?>
<!-- The launcher icon's colours (tools/icons/make_icons.py): the logo and its box, and the background under them. %s -->
<resources>
    <color name="ic_launcher_ink">%s</color>
    <color name="ic_launcher_bg">%s</color>
</resources>
'''
READER_MARK = '''<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by tools/icons/make_icons.py: the open-book logo inside the rounded box, cut out to its ink (alpha) and
     tinted @color/ic_launcher_ink (black, white at night) on no background. Also the <monochrome> layer. -->
<bitmap xmlns:android="http://schemas.android.com/apk/res/android"
    android:src="@drawable/ic_launcher_mark_px" android:tint="@color/ic_launcher_ink" android:tintMode="src_in" />
'''

READER_MONO = '''<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by tools/icons/make_icons.py: the <monochrome> layer the home screen's themed icons draw: the open-book logo
     alone, no box, at the size of the other apps' themed glyphs (2026-11-14: no border in the dock). -->
<bitmap xmlns:android="http://schemas.android.com/apk/res/android"
    android:src="@drawable/ic_launcher_mono_px" android:tint="@color/ic_launcher_ink" android:tintMode="src_in" />
'''

def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    data = text.encode() if isinstance(text, str) else text
    if os.path.exists(path) and open(path, 'rb').read() == data: return
    open(path, 'wb').write(data); print('wrote', os.path.relpath(path, ROOT))

def main():
    for app in (sys.argv[2:] if len(sys.argv) > 2 else ['clock', 'epdsettings', 'inknotes', 'keyboard', 'reader', 'calculator', 'files', 'adblock', 'weather', 'camera', 'feeds']):
        r = RES(app)
        write(os.path.join(r, 'values', 'ic_launcher_ink.xml'), INK % ('Black on white by day.', '#FF000000', '#FFFFFFFF'))
        write(os.path.join(r, 'values-night', 'ic_launcher_ink.xml'), INK % ('White on black in Dark theme.', '#FFFFFFFF', '#FF000000'))
        mono = 'ic_launcher_mark' if app == 'keyboard' else 'ic_launcher_mono'   # the keyboard's box is its case
        write(os.path.join(r, 'mipmap-anydpi-v26', 'ic_launcher.xml'), ADAPTIVE % mono)
        if os.path.exists(os.path.join(r, 'mipmap-anydpi-v26', 'ic_launcher_round.xml')):
            write(os.path.join(r, 'mipmap-anydpi-v26', 'ic_launcher_round.xml'), ADAPTIVE % mono)
        if app == 'reader':
            png = reader_png()
            write(os.path.join(r, 'drawable-nodpi', 'ic_launcher_mark_px.png'), png)
            write(os.path.join(r, 'drawable', 'ic_launcher_mark.xml'), READER_MARK)
            write(os.path.join(r, 'drawable-nodpi', 'ic_launcher_mono_px.png'), reader_png(36.0 * MONO_GROW, box=False))
            write(os.path.join(r, 'drawable', 'ic_launcher_mono.xml'), READER_MONO)
        else:
            write(os.path.join(r, 'drawable', 'ic_launcher_mark.xml'), vector_xml(app, LOGOS[app]))
            if app != 'keyboard': write(os.path.join(r, 'drawable', 'ic_launcher_mono.xml'), vector_xml(app, LOGOS[app], box=False))
    if len(sys.argv) > 1:   # a preview page: each icon at the drawer's size on black and on white, and large
        png = base64.b64encode(open(os.path.join(RES('reader'), 'drawable-nodpi', 'ic_launcher_mark_px.png'), 'rb').read()).decode()
        def icon(app, colour, px):
            # the launcher's cut: the visible 72 of 108, corner 5.3 (what Chrome's tile shows)
            clip = '<clipPath id="c"><rect x="18" y="18" width="72" height="72" rx="5.3"/></clipPath>'
            bg = '#000' if colour == '#fff' else '#fff'
            if app == 'reader':
                inv = 'filter:invert(1);' if colour == '#fff' else ''
                inner = '<image href="data:image/png;base64,%s" x="0" y="0" width="108" height="108" style="%s"/>' % (png, inv)
            else:
                inner = svg_for(LOGOS[app], colour)
            return ('<svg width="%d" height="%d" viewBox="18 18 72 72">%s<g clip-path="url(#c)"><rect x="0" y="0" width="108" height="108" fill="%s"/>%s</g></svg>'
                    % (px, px, clip, bg, inner))
        names = {'weather': 'Weather', 'adblock': 'Blocker', 'reader': 'BookedReader', 'inknotes': 'BookedNotes', 'keyboard': 'BookedKeyboard', 'epdsettings': 'E-Ink Settings', 'clock': 'Clock', 'calculator': 'Calculator', 'files': 'Files', 'camera': 'Camera', 'feeds': 'Feeds'}
        rows = []
        for bg, fg in [('#000', '#e0e0e0'), ('#fff', '#000')]:
            for px in [56, 140]:
                cells = ''.join('<div style="text-align:center;margin:0 6px;color:%s;font:13px sans-serif">%s<br>%s</div>' % (fg, icon(a, '#fff' if bg == '#000' else '#000', px), names[a]) for a in names)
                rows.append('<div style="display:flex;background:%s;padding:12px 6px">%s</div>' % (bg, cells))
        open(sys.argv[1], 'w').write('<!doctype html><meta charset="utf-8"><body style="margin:0;background:#888">%s</body>' % ''.join(rows))
        print('preview', sys.argv[1])

if __name__ == '__main__':
    main()
