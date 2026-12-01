#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""
Patch a LineageOS (TrebleDroid-based) GSI system image, in place, with everything
this reader needs that the image cannot know about. Nothing here touches the device.

    python3 scripts/gsi/patch-los.py <system.img>

What goes in (all verified on the flashed vanilla build, 2026-09-06):
  1. /system/product/etc/security/adb_keys  (label adb_keys_file)  the Mac's adb public
     key, so adb is authorized on first boot without a screen prompt.
  2. plat_sepolicy.cil gets "(typepermissive su)" so root services can do what they must.
  3. /system/bin/epdbridge + /system/etc/init/epdbridge.rc: the e-paper refresh bridge,
     touch enable and frontlight mirror (tools/epdbridge/). Starts on boot.
  4. /system/bin/bootdump.sh + /system/etc/init/bootdump.rc: boot-time log dump into
     /metadata/bootdump (the diagnostic that found the dirsync bug). Kept.
  5. /system/app/EpdSettings/EpdSettings.apk: the E-Ink Settings app (apps/epdsettings).
  6. BOOX.os branding: lineage_version label overlay, BOOX OS boot animation, and the two
     GSI telephony feature files removed (Phone number / IMEI / SIM rows disappear).
Requires e2fsprogs debugfs (Homebrew, /usr/local/opt/e2fsprogs/sbin/debugfs).
"""
import os
import tempfile
import shutil, subprocess, sys, tempfile

BASE = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))   # the repository root
DEBUGFS = "/usr/local/opt/e2fsprogs/sbin/debugfs"
WAVEFORM = f"{BASE}/tools/waveform/eink_waveform.wbf"   # the panel's own waveform, extracted from the stock system image
BRIDGE_BIN = f"{BASE}/tools/epdbridge/epdbridge"
BRIDGE_RC = f"{BASE}/tools/epdbridge/epdbridge.rc"
THEME_SH = f"{BASE}/tools/epdbridge/booxtheme.sh"     # shade palette, run by the bridge each boot
SETTINGS_APK = f"{BASE}/apps/epdsettings/app/build/outputs/apk/debug/app-debug.apk"   # E-Ink Settings, installed as a system app
LINEAGE_OVERLAY = f"{BASE}/overlays/booxos-lineage/build/BooxOsLineageOverlay.apk"   # "BOOX.os Version" label
FRAMEWORK_OVERLAY = f"{BASE}/overlays/booxos-framework/build/BooxOsFrameworkOverlay.apk"  # no fling
SETTINGS_OVERLAY = f"{BASE}/overlays/booxos-settings/build/BooxOsSettingsOverlay.apk"  # About page without phone rows
SYSTEMUI_OVERLAY = f"{BASE}/overlays/booxos-systemui/build/BooxOsSystemUiOverlay.apk"  # black bar icons
LAUNCHER_OVERLAY = f"{BASE}/overlays/booxos-launcher/build/BooxOsLauncherOverlay.apk"  # no ticking clock icon
OVERLAY_CONFIG = f"{BASE}/overlays/config/config.xml"   # partition overlay config: overlays must be listed here to be enabled
SLEEP_IMAGE = f"{BASE}/downloads/screen_off.gray"                                       # 1264x1680 8-bit gray sleep screen (bridge paints it on screen-off)
KINDLE_ICON = f"{BASE}/tools/epdbridge/icons/kindle.png"                                  # launcher icon-cache blobs (booxtheme.sh rewrites Kindle's rows each boot)
KINDLE_MONO = f"{BASE}/tools/epdbridge/icons/kindle.mono"
SPOOF_SH = f"{BASE}/tools/play-cert-spoof.sh"   # Pixel 6 (Android 16) identity applied at boot after phh's securize; profile in tools/pixel-profile.env
RW_SYSTEM_BASE = f"{BASE}/backups/rw-system.sh.before-pixel"   # the reader's own pristine phh boot script (pulled live); the spoof call is appended to it
BOOTANIM = f"{BASE}/downloads/bootanim/booxos-bootanimation.zip"                        # BOOX OS wordmark boot screen
REMOVE_DIRS = ["/system/product/priv-app/Contacts", "/system/product/app/Recorder", "/system/product/app/Glimpse",
               "/system/product/priv-app/Dialer", "/system/system_ext/priv-app/AudioFX",   # not wanted on a reader
               "/system/product/app/Jelly", "/system/product/app/Etar", "/system/product/app/Aperture",   # browser, calendar, camera
               "/system/product/app/ApertureLensLauncher", "/system/product/app/messaging", "/system/product/app/Twelve"]   # messaging, music
TELEPHONY_XMLS = ["/system/etc/permissions/android.hardware.telephony.gsm.xml",
                  "/system/etc/permissions/android.hardware.telephony.ims.xml"]        # not a phone (live_wallpaper feature is KEPT: our own BooxWallpaper needs it)
OK, BAD, INFO = "  [ok]  ", "  [!!]  ", "  ..    "

BOOTDUMP_RC = """service bootdump /system/bin/bootdump.sh
    user root
    group root
    seclabel u:r:su:s0
    disabled
    oneshot

on late-fs
    start bootdump
"""
BOOTDUMP_SH = """#!/system/bin/sh
# Dump boot state into /metadata/bootdump for 180 s so a failed boot can be read over EDL.
mkdir -p /metadata/bootdump
i=0
while [ $i -lt 180 ]; do
  dmesg > /metadata/bootdump/kmsg.txt 2>/dev/null
  logcat -d > /metadata/bootdump/logcat.txt 2>/dev/null
  getprop > /metadata/bootdump/props.txt 2>/dev/null
  cat /proc/mounts > /metadata/bootdump/mounts.txt 2>/dev/null
  ls -laZ /dev/block/mapper /dev/block/by-name > /metadata/bootdump/ls.txt 2>/dev/null
  echo $i > /metadata/bootdump/ticks.txt
  sleep 1; i=$((i+1))
done
"""


def debugfs(img, script, write=False):
    with tempfile.NamedTemporaryFile("w", suffix=".cmd", delete=False) as f:
        f.write(script + "\n"); path = f.name
    r = subprocess.run([DEBUGFS] + (["-w"] if write else []) + ["-f", path, img], capture_output=True, text=True)
    os.unlink(path)
    # debugfs prints its version banner and echoes each command; drop those lines
    return "\n".join(l for l in (r.stdout + r.stderr).splitlines()
                     if not l.startswith("debugfs 1.") and not l.startswith("debugfs: "))


def rm_tree_cmds(img, path):
    """debugfs commands that delete a directory tree (debugfs has no recursive rm)."""
    out = []
    listing = debugfs(img, f"ls -l {path}")
    if "Inode:" not in debugfs(img, f"stat {path}"):
        return out
    for line in listing.splitlines():
        parts = line.split()
        if len(parts) < 9:
            continue
        name = parts[-1]
        if name in (".", ".."):
            continue
        mode = parts[1]
        child = f"{path}/{name}"
        if mode.startswith("4"):          # directory
            out += rm_tree_cmds(img, child)
        else:
            out.append(f"rm {child}")
    out.append(f"rmdir {path}")
    return out


def put(cmds, local, dest, mode, label):
    """debugfs commands to (re)place a file with mode and SELinux label."""
    cmds += [f"rm {dest}", f"write {local} {dest}",
             f"set_inode_field {dest} mode {mode}", f"set_inode_field {dest} uid 0", f"set_inode_field {dest} gid 0",
             f"ea_set {dest} security.selinux {label}"]


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    img = os.path.abspath(sys.argv[1])
    if not os.path.exists(img):
        sys.exit(BAD + f"{img} missing")
    for p in (DEBUGFS, BRIDGE_BIN, BRIDGE_RC):
        if not os.path.exists(p):
            sys.exit(BAD + f"{p} missing")
    work = tempfile.mkdtemp(prefix="patch-los-")
    print(f"PATCHING {img}")

    # 1. adb key
    key = subprocess.run(["adb", "pubkey", os.path.expanduser("~/.android/adbkey")], capture_output=True, text=True).stdout.strip()
    if not key.startswith("QAAA"):
        sys.exit(BAD + "could not read the Mac adb public key (adb pubkey ~/.android/adbkey)")
    keyfile = f"{work}/adb_keys"; open(keyfile, "w").write(key + "\n")

    # 2. sepolicy
    # read with `dump`, never `cat`: cat's output has no trailing newline, so the stderr version
    # banner used to be glued onto the last line and re-baked into the file on every run
    cilfile = f"{work}/plat_sepolicy.cil"
    debugfs(img, f"dump /system/etc/selinux/plat_sepolicy.cil {cilfile}")
    cil = open(cilfile).read()
    cil = "\n".join(l for l in cil.splitlines() if not l.startswith("debugfs 1.") and "debugfs 1." not in l) + "\n"
    if "(typepermissive su)" not in cil:
        cil = cil.rstrip("\n") + "\n(typepermissive su)\n"
    open(cilfile, "w").write(cil)

    # 3/4. files
    rcfile, shfile = f"{work}/bootdump.rc", f"{work}/bootdump.sh"
    open(rcfile, "w").write(BOOTDUMP_RC); open(shfile, "w").write(BOOTDUMP_SH)

    # debugfs "mkdir" on an existing name still allocates a stray inode, so guard it
    cmds = [] if "Inode:" in debugfs(img, "stat /system/product/etc/security") else ["mkdir /system/product/etc/security"]
    put(cmds, keyfile, "/system/product/etc/security/adb_keys", "0100644", "u:object_r:adb_keys_file:s0")
    put(cmds, cilfile, "/system/etc/selinux/plat_sepolicy.cil", "0100644", "u:object_r:system_file:s0")
    put(cmds, BRIDGE_BIN, "/system/bin/epdbridge", "0100755", "u:object_r:system_file:s0")
    put(cmds, BRIDGE_RC, "/system/etc/init/epdbridge.rc", "0100644", "u:object_r:system_file:s0")
    if "Inode:" not in debugfs(img, "stat /system/etc/booxos"):
        cmds.append("mkdir /system/etc/booxos")
    put(cmds, SLEEP_IMAGE, "/system/etc/booxos/screen_off.gray", "0100644", "u:object_r:system_file:s0")
    # Play Protect certification: the live reader presents a currently-certified Pixel 6
    # (Android 16) identity, applied after phh's securize from the end of rw-system.sh by
    # /system/bin/play-cert-spoof.sh. Mirror the live device exactly: the reader's pristine
    # rw-system.sh + the appended call, the spoof script itself, and build.prop without the
    # earlier (ineffective, never flashed) ro.booxos.fingerprint line.
    if not os.path.exists(RW_SYSTEM_BASE):
        sys.exit(BAD + "backups/rw-system.sh.before-pixel missing (pristine boot script pulled from the reader)")
    rw_text = open(RW_SYSTEM_BASE).read()
    if "play-cert-spoof.sh" not in rw_text:
        rw_text += "\n# BOOX.os: Play Protect certification (Pixel 6 identity), after securize\n[ -f /system/bin/play-cert-spoof.sh ] && sh /system/bin/play-cert-spoof.sh\n"
    rw_keep = os.path.join(BASE, "downloads", "gsi", "rw-system.sh.booxos")
    open(rw_keep, "w").write(rw_text)
    put(cmds, rw_keep, "/system/bin/rw-system.sh", "0100755", "u:object_r:phhsu_exec:s0")
    put(cmds, SPOOF_SH, "/system/bin/play-cert-spoof.sh", "0100755", "u:object_r:system_file:s0")
    print(OK + "rw-system.sh: pristine + Pixel identity call; play-cert-spoof.sh installed")
    with tempfile.TemporaryDirectory() as td:
        bp = os.path.join(td, "build.prop")
        debugfs(img, f"dump /system/build.prop {bp}")
        lines = open(bp).read().split("\n")
        kept = [l for l in lines if "ro.booxos.fingerprint" not in l and "stock system fingerprint, copied over" not in l]
        if kept != lines:
            keep = os.path.join(BASE, "downloads", "gsi", "build.prop.booxos")
            open(keep, "w").write("\n".join(kept))
            put(cmds, keep, "/system/build.prop", "0100644", "u:object_r:system_file:s0")
            print(OK + "build.prop: old ro.booxos.fingerprint line removed")
        else:
            print(OK + "build.prop: clean")
    put(cmds, THEME_SH, "/system/bin/booxtheme.sh", "0100755", "u:object_r:shell_exec:s0")
    if "Inode:" not in debugfs(img, "stat /system/etc/booxos/icons"):
        cmds.append("mkdir /system/etc/booxos/icons")
    put(cmds, KINDLE_ICON, "/system/etc/booxos/icons/kindle.png", "0100644", "u:object_r:system_file:s0")
    put(cmds, KINDLE_MONO, "/system/etc/booxos/icons/kindle.mono", "0100644", "u:object_r:system_file:s0")
    put(cmds, shfile, "/system/bin/bootdump.sh", "0100755", "u:object_r:shell_exec:s0")
    put(cmds, rcfile, "/system/etc/init/bootdump.rc", "0100644", "u:object_r:system_file:s0")
    if os.path.exists(SETTINGS_APK):
        # priv-app: the app sets its own live wallpaper (SET_WALLPAPER_COMPONENT is privileged)
        if "Inode:" in debugfs(img, "stat /system/app/EpdSettings/EpdSettings.apk"):
            cmds.append("rm /system/app/EpdSettings/EpdSettings.apk"); cmds.append("rmdir /system/app/EpdSettings")
        if "Inode:" not in debugfs(img, "stat /system/priv-app/EpdSettings"):
            cmds.append("mkdir /system/priv-app/EpdSettings")
        put(cmds, SETTINGS_APK, "/system/priv-app/EpdSettings/EpdSettings.apk", "0100644", "u:object_r:system_file:s0")
        put(cmds, f"{BASE}/tools/epdbridge/privapp-permissions-epdsettings.xml", "/system/etc/permissions/privapp-permissions-epdsettings.xml", "0100644", "u:object_r:system_file:s0")
        put(cmds, f"{BASE}/tools/epdbridge/android.software.live_wallpaper.xml", "/system/etc/permissions/android.software.live_wallpaper.xml", "0100644", "u:object_r:system_file:s0")
    # The panel's own waveform file. Without it the driver falls back to a generic waveform
    # baked into the boot ramdisk that was built for a 13.3 inch panel (ES133TT3P1) at 75 Hz
    # with 8 modes and nothing shorter than 9 frames. The stock system shipped this file at
    # /waveform/eink_waveform.wbf, which is the second path the driver tries and the one it
    # logs as failing on our build. The correct file is for our panel (ED070KC5C1) at 85 Hz
    # with 11 modes, two of which are a single frame. Extracted from the stock system image;
    # label and mode copied from it exactly.
    if os.path.exists(WAVEFORM):
        if "Inode:" not in debugfs(img, "stat /waveform"):
            cmds.append("mkdir /waveform")
            cmds += ["set_inode_field /waveform mode 040755", "set_inode_field /waveform uid 0",
                     "set_inode_field /waveform gid 0", "ea_set /waveform security.selinux u:object_r:rootfs:s0"]
        put(cmds, WAVEFORM, "/waveform/eink_waveform.wbf", "0100644", "u:object_r:rootfs:s0")
    if os.path.exists(LINEAGE_OVERLAY):
        if "Inode:" not in debugfs(img, "stat /system/system_ext/overlay"):
            cmds.append("mkdir /system/system_ext/overlay")
        put(cmds, LINEAGE_OVERLAY, "/system/system_ext/overlay/BooxOsLineageOverlay.apk", "0100644", "u:object_r:system_file:s0")
    if os.path.exists(FRAMEWORK_OVERLAY):
        put(cmds, FRAMEWORK_OVERLAY, "/system/system_ext/overlay/BooxOsFrameworkOverlay.apk", "0100644", "u:object_r:system_file:s0")
    if os.path.exists(SETTINGS_OVERLAY):
        put(cmds, SETTINGS_OVERLAY, "/system/system_ext/overlay/BooxOsSettingsOverlay.apk", "0100644", "u:object_r:system_file:s0")
    if os.path.exists(SYSTEMUI_OVERLAY):
        put(cmds, SYSTEMUI_OVERLAY, "/system/system_ext/overlay/BooxOsSystemUiOverlay.apk", "0100644", "u:object_r:system_file:s0")
    if os.path.exists(LAUNCHER_OVERLAY):
        put(cmds, LAUNCHER_OVERLAY, "/system/system_ext/overlay/BooxOsLauncherOverlay.apk", "0100644", "u:object_r:system_file:s0")
    if os.path.exists(OVERLAY_CONFIG):
        put(cmds, OVERLAY_CONFIG, "/system/system_ext/overlay/config/config.xml", "0100644", "u:object_r:system_file:s0")
    if os.path.exists(BOOTANIM):
        # bootanimation looks in /product/media BEFORE /system/media; the GSI's product dir
        # lives inside the system image, so that is where the LineageOS one is replaced
        put(cmds, BOOTANIM, "/system/product/media/bootanimation.zip", "0100644", "u:object_r:system_file:s0")
    for t in TELEPHONY_XMLS:
        cmds.append(f"rm {t}")
    for d in REMOVE_DIRS:
        cmds += rm_tree_cmds(img, d)
    log = debugfs(img, "\n".join(cmds), write=True)
    open(f"{work}/debugfs.log", "w").write(log)
    bad = [l for l in log.splitlines() if any(k in l for k in ("rror", "No such", "ailed", "not found"))
           and "rm: File not found" not in l and "mkdir: Ext2 directory already exists" not in l]
    for l in bad[:10]:
        print(BAD + l)

    print("\nVERIFY")
    ok = not bad
    for dest, want_label, want_mode in [
            ("/system/product/etc/security/adb_keys", "adb_keys_file", "0644"),
            ("/system/etc/selinux/plat_sepolicy.cil", "system_file", "0644"),
            ("/system/bin/epdbridge", "system_file", "0755"),
            ("/system/etc/init/epdbridge.rc", "system_file", "0644"),
            ("/system/bin/bootdump.sh", "shell_exec", "0755"),
            ("/system/etc/init/bootdump.rc", "system_file", "0644"),
            ("/system/priv-app/EpdSettings/EpdSettings.apk", "system_file", "0644"),
            ("/system/etc/permissions/privapp-permissions-epdsettings.xml", "system_file", "0644"),
            ("/system/etc/permissions/android.software.live_wallpaper.xml", "system_file", "0644"),
            ("/system/system_ext/overlay/BooxOsLineageOverlay.apk", "system_file", "0644"),
            ("/system/system_ext/overlay/BooxOsFrameworkOverlay.apk", "system_file", "0644"),
            ("/system/system_ext/overlay/BooxOsSettingsOverlay.apk", "system_file", "0644"),
            ("/system/system_ext/overlay/BooxOsSystemUiOverlay.apk", "system_file", "0644"),
            ("/system/system_ext/overlay/BooxOsLauncherOverlay.apk", "system_file", "0644"),
            ("/system/system_ext/overlay/config/config.xml", "system_file", "0644"),
            ("/waveform/eink_waveform.wbf", "rootfs", "0644"),
            ("/system/product/media/bootanimation.zip", "system_file", "0644")]:
        st = debugfs(img, f"stat {dest}"); ea = debugfs(img, f"ea_list {dest}")
        mode_ok = f"Mode:  {want_mode}" in st; label_ok = f"u:object_r:{want_label}:s0" in ea
        size = next((l.split("Size:")[1].split()[0] for l in st.splitlines() if "Size:" in l), "?")
        print((OK if mode_ok and label_ok else BAD) + f"{dest}: {size} bytes, mode {'ok' if mode_ok else 'WRONG'}, label {'ok' if label_ok else 'WRONG'}")
        ok &= mode_ok and label_ok
    cil2 = debugfs(img, "cat /system/etc/selinux/plat_sepolicy.cil")
    print((OK if "(typepermissive su)" in cil2 else BAD) + "typepermissive su in plat_sepolicy.cil")
    ok &= "(typepermissive su)" in cil2
    for t in TELEPHONY_XMLS + REMOVE_DIRS:
        gone = "Inode:" not in debugfs(img, f"stat {t}")
        print((OK if gone else BAD) + f"{t} removed"); ok &= gone
    k2 = debugfs(img, "cat /system/product/etc/security/adb_keys").strip()
    print((OK if k2 == key else BAD) + "adb key matches the Mac's key")
    ok &= k2 == key
    # repair pass (block/inode bitmaps after debugfs writes), then a read-only check must be clean
    subprocess.run(["/usr/local/opt/e2fsprogs/sbin/e2fsck", "-f", "-y", img], capture_output=True, text=True)
    fsck = subprocess.run(["/usr/local/opt/e2fsprogs/sbin/e2fsck", "-f", "-n", img], capture_output=True, text=True)
    last = (fsck.stdout + fsck.stderr).strip().splitlines()[-1]
    print((OK if fsck.returncode == 0 else BAD) + f"e2fsck: {last}")
    ok &= fsck.returncode == 0
    print(OK + "PATCH COMPLETE" if ok else BAD + "PATCH HAD PROBLEMS, see " + work)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
