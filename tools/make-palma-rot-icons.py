#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""The Boox Palma's rotation drawings for the Quick Panel's Rotation row (E-Ink Settings), in the line style of
the owner's Go 7 artwork (downloads/rotations, made into res/drawable-nodpi/rot_*.png): the device turned to each
position, the arrow always pointing up; Auto shows the device upright with the turn arrows.

The Palma (gen 1): a tall body about twice as high as wide (159 x 80 mm), even screen borders a little deeper at top and
bottom; right edge: power button at the top, volume rocker below it; left edge: the Function button.

Writes apps/epdsettings/art/palma-rotations/rot_palma_<name>.svg (128 x 128). PNGs: render each SVG at 128 px with a
transparent background (headless Chrome) into res/drawable-nodpi/rot_palma_<name>.png.
"""
import os
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "apps", "epdsettings", "art", "palma-rotations")
SW = 3.4   # stroke: matched by eye to the Go 7 glyphs at 128 px

def device(angle):
    body = '<rect x="36" y="7" width="56" height="114" rx="9"/>'
    screen = '<rect x="42" y="16" width="44" height="96" rx="1.5"/>'
    power = '<rect x="92" y="22" width="3" height="9" rx="1.5"/>'
    rocker = '<rect x="92" y="37" width="3" height="19" rx="1.5"/>'
    fn = '<rect x="33" y="44" width="3" height="10" rx="1.5"/>'
    return '<g transform="rotate(%d 64 64)">%s%s%s%s%s</g>' % (angle, body, screen, power, rocker, fn)

ARROW_D = "M64 80 V48 M54 58 L64 48 L74 58"
# the Go 7 arrow is hollow (an outlined shape): a wide stroke with a narrow one cut out of it (a mask, so the middle
# stays transparent and the app's colour filter tints only the outline)
ARROW = ('<mask id="hollow" maskUnits="userSpaceOnUse" x="0" y="0" width="128" height="128">'
         '<rect width="128" height="128" fill="#fff" stroke="none"/>'
         '<path d="%s" stroke="#000" stroke-width="3.4"/></mask>'
         '<path d="%s" stroke-width="9.8" mask="url(#hollow)"/>' % (ARROW_D, ARROW_D))
AUTO = ('<rect x="59" y="56" width="10" height="16" rx="2"/>'
        '<path d="M52 61 A13 13 0 0 1 73 53"/><path d="M69 51 L73 53 L74 48"/>'
        '<path d="M76 67 A13 13 0 0 1 55 75"/><path d="M59 77 L55 75 L54 80"/>')

def svg(inner):
    return ('<svg xmlns="http://www.w3.org/2000/svg" width="128" height="128" viewBox="0 0 128 128">'
            '<g fill="none" stroke="#000" stroke-width="%s" stroke-linecap="round" stroke-linejoin="round">%s</g></svg>\n' % (SW, inner))

# value in the panel's arrows list: 0 up, 1 left (turned so the right edge is on top), 2 down, 3 right
ICONS = {"up": device(0) + ARROW, "left": device(-90) + ARROW, "down": device(180) + ARROW,
         "right": device(90) + ARROW, "auto": device(0) + AUTO}

if __name__ == "__main__":
    os.makedirs(OUT, exist_ok=True)
    for name, inner in ICONS.items():
        with open(os.path.join(OUT, "rot_palma_%s.svg" % name), "w") as f:
            f.write(svg(inner))
    print("wrote", len(ICONS), "SVGs to", os.path.normpath(OUT))
