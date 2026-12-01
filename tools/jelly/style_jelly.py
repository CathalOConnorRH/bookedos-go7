#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Jelly (LineageOS's browser, Apache-2.0) in the Booked look: its address bar and menu (2026-11-17: "give
Jelly's toolbar our styling").

A resource overlay cannot do it: the address field and the menu's two panels have their shapes and colours written in
Jelly's own layouts (url_bar_layout, menu_dialog), and an overlaid layout that names the target's views crashes it (the
launcher, 2026-10-12: the overlay's IDs are not the app's). So this edits those two layouts inside Jelly itself:

- the address field (and find-in-page's field): an outlined box, 1.5 dp ink, 10 dp corners, on the bar's own colour
  (was a filled pill in colorSurfaceVariant, invisible on the black bar);
- a slimmer bar: 52 dp (Material's 64), the box 5 dp from its top and foot and 8 dp from the left (2026-11-18);
- a 2 dp ink rule under the bar, as under the reader's top bar (the progress line draws over it while a page loads);
- the menu's two panels: outlined the same way, on the bar's own colour (black in Dark theme, with no elevation: Material's
  elevation tint drew them dark grey), with its group rules in the outline tone (were a grey pill and a borderless panel
  that melted into dark pages).

Only those two compiled layouts change. apktool rebuilds the app with Jelly's own resource IDs (a round trip of the
untouched layouts gives the same tree, checked 2026-11-17), the two files are taken from that build and put into the
original APK in place of Jelly's, and the APK is aligned and signed with the key our other system apps use. Everything
else (code, resources.arsc, every other file) is Jelly's, byte for byte.

    python3 -I tools/jelly/style_jelly.py <base Jelly.apk> <out.apk>
"""
import hashlib, os, shutil, subprocess, sys, tempfile, zipfile

BASE_PIN = "7bc7b0e14bcf"   # LineageOS 24's Jelly 17 (versionCode 37), as in the base image
LAYOUTS = ("res/layout/url_bar_layout.xml", "res/layout/menu_dialog.xml", "res/layout/activity_main.xml")
SDK = os.path.expanduser("~/Library/Android/sdk")
JBR = "/Applications/Android Studio.app/Contents/jbr/Contents/Home"
KEY = os.path.expanduser("~/.android/debug.keystore")

OUTLINE = 'app:strokeWidth="1.5dp" app:strokeColor="?colorOnSurface"'
# Material's card lightens itself in Dark theme by the elevation of the window it sits in (the menu is a raised popup:
# 27,27,27 where the bar is 0,0,0). This theme overlay, already in Jelly's resources, sets only elevationOverlayEnabled
# false; naming it on the panels keeps them the bar's black without adding a resource.
NO_TINT = 'android:theme="@style/ThemeOverlay.MaterialComponents.TimePicker.Display"'
EDITS = {
    "res/layout/url_bar_layout.xml": [
        # the address field and find-in-page's field: outlined boxes on the bar's colour
        ('android:id="@id/urlCardView"', None),
        # less page round the address box (2026-11-18: "Too much page around address bar"): 5 dp above and below
        # it in a 52 dp bar (was 8 dp in 64), 8 dp to its left (was 16)
        ('android:layout_marginTop="8.0dp" android:layout_marginBottom="8.0dp" android:layout_marginStart="16.0dp" android:layout_marginEnd="4.0dp"',
         'android:layout_marginTop="5.0dp" android:layout_marginBottom="5.0dp" android:layout_marginStart="8.0dp" android:layout_marginEnd="2.0dp"'),
        ('android:layout_marginTop="8.0dp" android:layout_marginBottom="8.0dp" android:layout_marginStart="4.0dp"',
         'android:layout_marginTop="5.0dp" android:layout_marginBottom="5.0dp" android:layout_marginStart="2.0dp"'),
        ('android:backgroundTint="?colorSurfaceVariant" app:cardCornerRadius="32.0dp"',
         'android:backgroundTint="?colorSurface" app:cardCornerRadius="10.0dp"'),
        ('app:strokeWidth="0.0dp"', OUTLINE),
        # the rule under the bar, drawn before the progress line so the line covers it while a page loads
        ('    <com.google.android.material.progressindicator.LinearProgressIndicator',
         '    <View android:background="?colorOnSurface" android:layout_width="0.0dp" android:layout_height="2.0dp" '
         'app:layout_constraintBottom_toBottomOf="parent" app:layout_constraintEnd_toEndOf="parent" '
         'app:layout_constraintStart_toStartOf="parent" />\n'
         '    <com.google.android.material.progressindicator.LinearProgressIndicator'),
    ],
    "res/layout/activity_main.xml": [
        ('<com.google.android.material.appbar.MaterialToolbar android:id="@id/toolbar" android:layout_width="match_parent" android:layout_height="?actionBarSize"',
         '<com.google.android.material.appbar.MaterialToolbar android:id="@id/toolbar" android:layout_width="match_parent" android:layout_height="52.0dp"'),
    ],
    "res/layout/menu_dialog.xml": [
        ('<androidx.cardview.widget.CardView android:id="@id/actionBarCardView" android:layout_width="wrap_content" '
         'android:layout_height="wrap_content" app:cardBackgroundColor="?colorSurfaceVariant" app:cardCornerRadius="28.0dp"',
         '<com.google.android.material.card.MaterialCardView android:id="@id/actionBarCardView" android:layout_width="wrap_content" '
         'android:layout_height="wrap_content" app:cardBackgroundColor="?colorSurface" app:cardCornerRadius="10.0dp" '
         'app:cardElevation="0.0dp" ' + NO_TINT + ' ' + OUTLINE),
        ('<androidx.cardview.widget.CardView android:layout_width="match_parent" android:layout_height="match_parent" '
         'android:layout_marginTop="16.0dp" app:cardBackgroundColor="?colorSurface" app:cardCornerRadius="4.0dp"',
         '<com.google.android.material.card.MaterialCardView android:layout_width="match_parent" android:layout_height="match_parent" '
         'android:layout_marginTop="16.0dp" app:cardBackgroundColor="?colorSurface" app:cardCornerRadius="10.0dp" '
         'app:cardElevation="0.0dp" ' + NO_TINT + ' ' + OUTLINE),
        ('</androidx.cardview.widget.CardView>', '</com.google.android.material.card.MaterialCardView>'),
        # the menu's group rules: Material's surface tone vanished on the window's colour; the outline tone shows
        ('<com.google.android.material.divider.MaterialDivider style="@style/Theme.Jelly.MenuDivider" />',
         '<com.google.android.material.divider.MaterialDivider app:dividerColor="?colorOutline" style="@style/Theme.Jelly.MenuDivider" />'),
    ],
}


def run(*cmd, **kw):
    env = dict(os.environ, JAVA_HOME=JBR, PATH=f"{JBR}/bin:" + os.environ.get("PATH", ""))
    subprocess.run(cmd, check=True, env=env, **kw)


def edit(path, rules):
    s = open(path, encoding="utf-8").read()
    for old, new in rules:
        n = s.count(old)
        if n == 0:
            sys.exit(f"!! {os.path.basename(path)}: '{old[:60]}' not found: Jelly changed, look at the layout again")
        if new is not None:
            s = s.replace(old, new)
    open(path, "w", encoding="utf-8").write(s)


def main(base, out):
    have = hashlib.sha256(open(base, "rb").read()).hexdigest()[:12]
    if have != BASE_PIN:
        sys.exit(f"!! {base} is {have}, not the Jelly these edits were made for ({BASE_PIN}); check the layouts, then re-pin")
    work = tempfile.mkdtemp(prefix="jelly-")
    try:
        dec = f"{work}/dec"
        run("apktool", "d", "-f", "-q", base, "-o", dec)
        for rel, rules in EDITS.items():
            edit(f"{dec}/{rel}", rules)
        run("apktool", "b", "-q", dec, "-o", f"{work}/rebuilt.apk")
        with zipfile.ZipFile(f"{work}/rebuilt.apk") as z:
            new = {n: z.read(n) for n in LAYOUTS}
        # Jelly's own APK with the two layouts swapped; every other entry copied as it is (same compression)
        with zipfile.ZipFile(base) as src, zipfile.ZipFile(f"{work}/swapped.apk", "w") as dst:
            for info in src.infolist():
                n = info.filename
                if n.startswith("META-INF/") and (n == "META-INF/MANIFEST.MF" or n.endswith((".SF", ".RSA", ".DSA", ".EC"))):
                    continue   # Jelly's old signature (the library version files in META-INF stay)
                data = new.get(info.filename, src.read(info.filename))
                dst.writestr(info, data, compress_type=info.compress_type)
        bt = sorted(os.listdir(f"{SDK}/build-tools"))[-1]
        run(f"{SDK}/build-tools/{bt}/zipalign", "-P", "16", "-f", "4", f"{work}/swapped.apk", f"{work}/aligned.apk")
        run(f"{SDK}/build-tools/{bt}/apksigner", "sign", "--ks", KEY, "--ks-pass", "pass:android", "--key-pass",
            "pass:android", "--ks-key-alias", "androiddebugkey", "--out", out, f"{work}/aligned.apk")
        if os.path.exists(out + ".idsig"):
            os.remove(out + ".idsig")
        print(f"{out}: {hashlib.sha256(open(out, 'rb').read()).hexdigest()[:12]}")
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
