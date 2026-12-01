#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Does a built QPR2 image carry what the Go 7 runs? Every BookedOS file, image copy vs device copy, by sha256.

    python3 -I tools/a17-image-vs-device.py downloads/gsi/m9/cp4a-17.1.10.img

A DIFF means a fix exists on the device but not in the recipe (scripts/gsi/patch-aosp17.py and its pinned inputs):
add it there before calling an image final. config.xml may differ only by overlays the device enabled by hand.
"""
import hashlib, os, subprocess, sys, tempfile

DEBUGFS = "/usr/local/opt/e2fsprogs/sbin/debugfs"
FILES = """/system/system_ext/overlay/BooxOsFrameworkOverlay.apk /system/system_ext/overlay/BooxOsNexusLauncherOverlay.apk
/system/system_ext/overlay/BooxOsPixelOverlay.apk /system/system_ext/overlay/BooxOsRotationOverlay.apk
/system/system_ext/overlay/BooxOsSettingsOverlay.apk /system/system_ext/overlay/BooxOsSetupWizardOverlay.apk
/system/system_ext/overlay/BooxOsSystemUiOverlay.apk /system/system_ext/overlay/config/config.xml
/system/system_ext/priv-app/NexusLauncherRelease/NexusLauncherRelease.apk /system/etc/booxos/icons/com.google.android.youtube.png
/system/etc/booxos/icons/com.google.android.googlequicksearchbox.png /system/etc/booxos/icons/com.google.android.apps.maps.png
/system/etc/booxos/icons/com.google.android.contacts.png
/system/system_ext/priv-app/SystemUITitan/SystemUITitan.apk /system/system_ext/priv-app/SettingsGoogle/SettingsGoogle.apk
/system/bin/booxboot.sh /system/bin/booxtheme.sh /system/bin/booxreading.sh /system/bin/epdbridge /system/priv-app/EpdSettings/EpdSettings.apk
/system/priv-app/BookedClock/BookedClock.apk /system/priv-app/BookedUpdater/BookedUpdater.apk
/system/product/app/BookedReader/BookedReader.apk /system/product/app/BookedNotes/BookedNotes.apk
/system/product/app/BookedKeyboard/BookedKeyboard.apk""".split()


def main():
    img = sys.argv[1]
    dev = {}
    out = subprocess.run(["adb", *(["-s", os.environ["BOOKEDOS_SERIAL"]] if os.environ.get("BOOKEDOS_SERIAL") else []), "shell", "sha256sum " + " ".join(FILES)], capture_output=True, text=True)
    for line in out.stdout.splitlines():
        h, p = line.split()
        dev[p] = h[:12]
    same = 0
    with tempfile.TemporaryDirectory() as t:
        for f in FILES:
            x = os.path.join(t, "x")
            if os.path.exists(x):
                os.unlink(x)
            subprocess.run([DEBUGFS, "-R", f"dump {f} {x}", img], capture_output=True)
            h = hashlib.sha256(open(x, "rb").read()).hexdigest()[:12] if os.path.exists(x) else "missing"
            ok = h == dev.get(f)
            same += ok
            print("SAME" if ok else "DIFF", h, dev.get(f, "missing"), f)
    print(f"{same}/{len(FILES)} identical")
    sys.exit(0 if same == len(FILES) else 1)


if __name__ == "__main__":
    main()
