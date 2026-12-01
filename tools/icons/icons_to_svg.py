# SPDX-License-Identifier: AGPL-3.0-only
"""Render BookedNotes' icon set (Design.kt strokePath/fillPath) as SVG, for review sheets.

Usage: python3 -I tools/icons/icons_to_svg.py <Design.kt> <out.html> [stroke_units]
Parses the Kotlin Path calls of each `Icon.X -> { ... }` branch: moveTo, lineTo, cubicTo, quadTo, close,
addCircle, addOval(RectF), addRoundRect(RectF, rx, ry), and the SETTINGS gear loop.
"""
import math, re, sys

def num(s): return float(s.strip().rstrip('f'))

def branch_bodies(src, fn):
    start = src.index(f'private fun {fn}(')
    body = src[start:]
    out = {}
    for m in re.finditer(r'Icon\.([A-Z_]+)\s*->\s*', body):
        name = m.group(1); i = m.end()
        if name in out: continue
        line_end = body.index('\n', i)
        if body[i] != '{' and '{' in body[i:line_end] and not body[i:line_end].rstrip().endswith('}'):
            i = body.index('{', i)
        if body[i] == '{':
            depth = 0; j = i
            while True:
                c = body[j]
                if c == '{': depth += 1
                elif c == '}':
                    depth -= 1
                    if depth == 0: break
                j += 1
            out[name] = body[i + 1:j]
        else:
            out[name] = body[i:body.index('\n', i)]
        if 'else ->' in body[i:i + 40]: break
    return out

def gear():
    d = []; teeth = 6; outer = 9.4; inner = 7.3
    for k in range(teeth * 2):
        a0 = math.pi * 2 * k / (teeth * 2) - math.pi / 2; a1 = math.pi * 2 * (k + 1) / (teeth * 2) - math.pi / 2
        r = outer if k % 2 == 0 else inner
        ax, ay = 12 + r * math.cos(a0), 12 + r * math.sin(a0); bx, by = 12 + r * math.cos(a1), 12 + r * math.sin(a1)
        d.append(('M' if k == 0 else 'L') + f'{ax:.2f} {ay:.2f}'); d.append(f'L{bx:.2f} {by:.2f}')
    d.append('Z'); d.append(circle(12, 12, 3)); return ' '.join(d)

def circle(cx, cy, r): return f'M{cx - r} {cy} a{r} {r} 0 1 0 {2 * r} 0 a{r} {r} 0 1 0 {-2 * r} 0 Z'

def to_d(code):
    if 'teeth' in code: return gear()
    d = []
    for m in re.finditer(r'(moveTo|lineTo|cubicTo|quadTo|close|addCircle|addOval|addRoundRect|arcTo)\(([^;]*?)\)(?=\s*(;|\n|\}|p\.|$))', code):
        op, args = m.group(1), m.group(2)
        nums = [num(x) for x in re.findall(r'-?\d+(?:\.\d+)?f?', args.replace('Path.Direction.CW', ''))]
        if op == 'moveTo': d.append(f'M{nums[0]} {nums[1]}')
        elif op == 'lineTo': d.append(f'L{nums[0]} {nums[1]}')
        elif op == 'cubicTo': d.append('C' + ' '.join(map(str, nums[:6])))
        elif op == 'quadTo': d.append('Q' + ' '.join(map(str, nums[:4])))
        elif op == 'close': d.append('Z')
        elif op == 'addCircle': d.append(circle(*nums[:3]))
        elif op == 'addOval':
            l, t, r, b = nums[:4]; cx, cy, rx, ry = (l + r) / 2, (t + b) / 2, (r - l) / 2, (b - t) / 2
            d.append(f'M{l} {cy} a{rx} {ry} 0 1 0 {2 * rx} 0 a{rx} {ry} 0 1 0 {-2 * rx} 0 Z')
        elif op == 'arcTo':
            l, t, r, b, start, sweep = nums[:6]; force = 'true' in args
            cx, cy, rx, ry = (l + r) / 2, (t + b) / 2, (r - l) / 2, (b - t) / 2
            a0, a1 = math.radians(start), math.radians(start + sweep)
            x0, y0 = cx + rx * math.cos(a0), cy + ry * math.sin(a0); x1, y1 = cx + rx * math.cos(a1), cy + ry * math.sin(a1)
            d.append(('M' if force or not d else 'L') + f'{x0:.3f} {y0:.3f}')
            d.append(f'A{rx} {ry} 0 {1 if abs(sweep) > 180 else 0} {1 if sweep > 0 else 0} {x1:.3f} {y1:.3f}')
        elif op == 'addRoundRect':
            l, t, r, b, rx, ry = nums[:6]
            d.append(f'M{l + rx} {t} H{r - rx} A{rx} {ry} 0 0 1 {r} {t + ry} V{b - ry} A{rx} {ry} 0 0 1 {r - rx} {b} H{l + rx} A{rx} {ry} 0 0 1 {l} {b - ry} V{t + ry} A{rx} {ry} 0 0 1 {l + rx} {t} Z')
    return ' '.join(d)

def main():
    src = open(sys.argv[1]).read(); out = sys.argv[2]; sw = float(sys.argv[3]) if len(sys.argv) > 3 else 1.15
    names = re.search(r'enum class Icon \{([^}]*)\}', src).group(1).replace('\n', ' ').split(',')
    names = [n.strip() for n in names if n.strip()]
    strokes = branch_bodies(src, 'strokePath'); fills = branch_bodies(src, 'fillPath')
    def svg(n, fg, size):
        s = f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="0 0 24 24">'
        if n in strokes and 'return null' not in strokes[n]:
            s += f'<path d="{to_d(strokes[n])}" fill="none" stroke="{fg}" stroke-width="{sw}" stroke-linecap="round" stroke-linejoin="round"/>'
        if n in fills: s += f'<path d="{to_d(fills[n])}" fill="{fg}"/>'
        return s + '</svg>'
    cells = []
    for bg, fg in (('#fff', '#0a0a09'), ('#000', '#fff')):
        row = ''.join(f'<div class="c" style="background:{bg};color:{fg}">{svg(n, fg, 56)}<div>{svg(n, fg, 28)}</div><span>{n.lower()}</span></div>' for n in names)
        cells.append(f'<div class="g" style="background:{bg}">{row}</div>')
    html = ('<!doctype html><meta charset="utf-8"><style>body{margin:0;font:11px Inter,system-ui,sans-serif}'
            '.g{display:grid;grid-template-columns:repeat(8,1fr);gap:0;padding:8px}.c{display:flex;flex-direction:column;align-items:center;padding:10px 4px;gap:4px}'
            'span{opacity:.7}</style>' + ''.join(cells))
    open(out, 'w').write(html)
    print(len(names), 'icons')

main()
