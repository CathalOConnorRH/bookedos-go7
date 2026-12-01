#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""The lock screen notifications pictures (Settings > Display > Lock screen > Notifications on lock screen) drawn as the
Boox Palma (2026-11-20: "update all graphics to the new palma graphics"), in place of the Go 7 drawing in
overlays/booxos-settings/res/drawable/lock_screen_notification_*.xml. The Palma is the body the Quick Panel's rotation
icons and go7_feature_art.py (BOOKEDOS_DEVICE=palma) draw: tall and narrow (0.49), a 1:2 screen with an even bezel, the
power key and the volume rocker on the right edge, the customisable key on the left. No grey card behind it (the walk's
review: a near-white panel is a grey fill on the glass). Same 412x301 viewport; the device runs off the foot as the
stock phone does. Black on white like the Go 7 file (this picture does not follow the theme there either).

    python3 -I tools/illustrations/palma_lock_screen_art.py <res dir>
"""
import os
import sys

U = 2.68                                  # canvas units per rotation-icon unit (body 56 wide -> 150)
BW = 56 * U; BX = (412 - BW) / 2; BY = 30
SX, SY, SW = BX + 6 * U, BY + 9 * U, 44 * U
CX = SX + SW / 2


def rr(l, t, r, b, rad):
    return (f"M{l + rad:.1f},{t:.1f}H{r - rad:.1f}A{rad},{rad} 0,0 1 {r:.1f},{t + rad:.1f}V{b - rad:.1f}A{rad},{rad} 0,0 1 "
            f"{r - rad:.1f},{b:.1f}H{l + rad:.1f}A{rad},{rad} 0,0 1 {l:.1f},{b - rad:.1f}V{t + rad:.1f}A{rad},{rad} 0,0 1 {l + rad:.1f},{t:.1f}Z")


def top_open(l, t, r, b, rad):
    """a rounded top, sides running off the foot of the canvas"""
    return f"M{l:.1f},{t + rad:.1f}A{rad},{rad} 0,0 1 {l + rad:.1f},{t:.1f}H{r - rad:.1f}A{rad},{rad} 0,0 1 {r:.1f},{t + rad:.1f}V{b:.1f}H{l:.1f}Z"


def path(d, fill):
    return f'    <path android:fillColor="{fill}" android:pathData="{d}"/>'


def chip(y, text_w):
    l, r = SX + 8, SX + SW - 8
    return [path(rr(l, y, r, y + 26, 8), "#FF000000"), path(rr(l + 3, y + 3, r - 3, y + 23, 5.5), "#FFFFFFFF"),
            path(f"M{l + 13:.1f},{y + 8:.1f}A5,5 0,1 1,{l + 13:.1f},{y + 18:.1f}A5,5 0,1 1,{l + 13:.1f},{y + 8:.1f}Z "
                 f"M{l + 24:.1f},{y + 10.5:.1f}H{l + 24 + text_w:.1f}V{y + 15.5:.1f}H{l + 24:.1f}Z", "#FF000000")]


def picture(full):
    p = ['    <!-- the body, outline 3 wide, running off the foot of the canvas -->',
         path(top_open(BX, BY, BX + BW, 301, 9 * U), "#FF000000"),
         path(top_open(BX + 3, BY + 3, BX + BW - 3, 301, 9 * U - 3), "#FFFFFFFF"),
         '    <!-- the screen, 1:2, an even bezel -->',
         path(top_open(SX, SY, SX + SW, 301, 2 * U), "#FF000000"),
         path(top_open(SX + 3, SY + 3, SX + SW - 3, 301, 2 * U - 3), "#FFFFFFFF"),
         '    <!-- the power key and the volume rocker on the right edge, the customisable key on the left -->']
    for (l, t, r, b) in ((BX + BW, BY + 15 * U, BX + BW + 3 * U, BY + 24 * U), (BX + BW, BY + 30 * U, BX + BW + 3 * U, BY + 49 * U),
                         (BX - 3 * U, BY + 37 * U, BX, BY + 47 * U)):
        p.append(path(rr(l, t, r, b, 1.2 * U), "#FF000000"))
        p.append(path(rr(l + 2, t + 2, r - 2, b - 2, 1), "#FFFFFFFF"))
    y = SY + 10
    p += ['    <!-- the status line: a clock at the left, battery at the right -->',
          path(f"M{SX + 9:.1f},{y:.1f}H{SX + 29:.1f}V{y + 4:.1f}H{SX + 9:.1f}Z M{SX + SW - 23:.1f},{y:.1f}H{SX + SW - 11:.1f}V{y + 4:.1f}H{SX + SW - 23:.1f}Z", "#FF000000"),
          '    <!-- the lock, the time and the date line -->']
    ly = SY + 26
    p.append(path(f"M{CX:.1f},{ly:.1f}C{CX - 5:.1f},{ly:.1f} {CX - 9:.1f},{ly + 4:.1f} {CX - 9:.1f},{ly + 9:.1f}V{ly + 12:.1f}H{CX - 11:.1f}"
                  f"V{ly + 28:.1f}H{CX + 11:.1f}V{ly + 12:.1f}H{CX + 9:.1f}V{ly + 9:.1f}C{CX + 9:.1f},{ly + 4:.1f} {CX + 5:.1f},{ly:.1f} {CX:.1f},{ly:.1f}Z "
                  f"M{CX:.1f},{ly + 3:.1f}C{CX + 3.3:.1f},{ly + 3:.1f} {CX + 6:.1f},{ly + 5.7:.1f} {CX + 6:.1f},{ly + 9:.1f}V{ly + 12:.1f}H{CX - 6:.1f}"
                  f"V{ly + 9:.1f}C{CX - 6:.1f},{ly + 5.7:.1f} {CX - 3.3:.1f},{ly + 3:.1f} {CX:.1f},{ly + 3:.1f}Z", "#FF000000"))
    ty = ly + 40
    p.append(path(rr(CX - 38, ty, CX + 38, ty + 17, 3) + f" M{CX - 24:.1f},{ty + 26:.1f}H{CX + 24:.1f}V{ty + 31:.1f}H{CX - 24:.1f}Z", "#FF000000"))
    cy = ty + 44
    if full:
        p.append('    <!-- full list: the notifications as chips -->')
        for i, w in enumerate((62, 48, 36)):
            p += chip(cy + i * 34, w)
    else:
        p.append('    <!-- compact: one notification chip and the count pill under it -->')
        p += chip(cy, 62)
        py = cy + 38
        p.append(path(rr(CX - 14, py, CX + 14, py + 10, 5), "#FF000000"))
    head = ('<?xml version="1.0" encoding="utf-8"?>\n'
            f'<!-- The lock screen notifications illustration ({"full list" if full else "compact"} view) drawn as the Boox Palma,\n'
            '     tools/illustrations/palma_lock_screen_art.py. -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="412dp" android:height="301dp" android:viewportWidth="412" android:viewportHeight="301">\n')
    return head + "\n".join(p) + "\n</vector>\n"


if __name__ == "__main__":
    d = os.path.join(sys.argv[1], "drawable"); os.makedirs(d, exist_ok=True)
    open(os.path.join(d, "lock_screen_notification_compact_view.xml"), "w").write(picture(False))
    open(os.path.join(d, "lock_screen_notification_full_list_view.xml"), "w").write(picture(True))
    print("wrote the two lock screen pictures to", d)
