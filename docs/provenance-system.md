# Provenance: where our Android 17 system layer comes from

The owner, 2026-09-26: "Do a sweep of the BookedNotes and BookedReader app to ensure no code is copied directly we've
utilized from githubs, and it's our own. ... After you are done, do the same for Android 17, the ink settings app, and
quick panel."

"Android 17" here is what we wrote or changed on top of Google's official Android 17 GSI: the panel daemon and its
tools, the boot and init scripts, the image recipe and its kit, the overlays, and the E-Ink Settings priv-app with its
quick panel (QuickPanelActivity.kt). The GSI itself is Google's and upstream open source; the recipe carries a few more
upstream files (listed below with their licences), and those are recorded, not claimed.

In short: the system layer is ours. Every part was compared by script with 52,199 files in 62 reference folders
(GitHub projects the notes name, AOSP, the Linux headers, the decompiled Onyx SDK and stock firmware, Bigme's
decompiled framework and apps, two icon sets), and the parts most likely to follow a reference were read side by side
with it. Nothing in the daemon, the boot scripts, the recipe or the flashing scripts is anyone else's code. Three small
things in the E-Ink Settings app and one Mac-side tool followed a reference closely enough to change (P-1 to P-3, below
and in reports/sweep-2026-09-26/prov-system.md). All three were rewritten on 2026-09-26 (see "Findings"):

- **P-1** the three action tiles (Sleep, Screenshot, Power menu) hand their action to the accessibility service the way
  Ratul Hasan's QuickSettings (MIT) does, and say so: the same pattern, written in Kotlin.
- **P-2** three of the app's 26 vector icons are Google's Material Icons (Apache 2.0) or drawn over them: Restart
  (Material "sync"), Airplane (Material "flight") and an unused Mode icon (Material "sync" re-proportioned).
- **P-3** tools/boox-key-extract.py, an analysis tool that runs on the Mac and never goes into the image, opens with the
  same four-line import fallback as Hagb's DeBooxUpx.py (WTFPL).

One vendor file is carried and is not ours: the Go 7's own panel waveform (tools/waveform/eink_waveform.wbf), byte for
byte the file on the stock Onyx image, which the kernel's panel driver needs. No Bigme waveform, mode number table or
firmware file is in our tree or on the recipe's list.

The sweep (docs/provenance-system/sweep.py) exits 0 since the rewrites: nothing new, nothing to review, nothing to
rewrite; every overlap it finds has its reason in docs/provenance-system/known.tsv.

## Each part, and where it came from

The verdicts say what the comparison found. "Ours" means written here, for this device, and matching no reference beyond
the platform's own names and generic code (each of those overlaps is in known.tsv with its reason).

### The panel daemon and its tools

| Part | Files | Where it came from | Compared with, and how | Verdict |
|---|---|---|---|---|
| The panel daemon, as deployed | tools/epdbridge/cleanbuild/epdbridge.c (5,778 lines; built as cleanbuild/epdbridge.new, sha cf6756f7, the binary on the device) | Ours, written from 2026-09-06 on by measuring this device: the DRM plane watch, the change detector, the update scheduler, the pen ink path, buttons, sleep, charger and power off. The driver's interface (the /dev/ebc ioctl numbers, the update request's layout, the mode numbers) was read from Onyx's stock firmware and framework (below) | Sweep, all ten passes, against every reference. Side by side: the DRM plane and dumb-buffer code (fb_open, own_fb, own_planes, own_commit, frame_main) against AOSP minui's graphics_drm.cpp; the evdev reading (keys_open, pen_tick, touch_tick) and uinput (uinput_open) against the Linux headers, KOReader's input code and rm2fb; the struct ebc_update against NXP's mxcfb.h and KOReader's mxcfb headers; the frontlight map, Bayer tile and hashes against Onyx's and Bigme's framework | Ours. The DRM code talks to the kernel through the uapi structs by raw ioctl in its own order; minui uses libdrm wrappers. The only shared lines are the kernel's names, a switch listing waveform numbers 1 to 12, the textbook 8x8 Bayer matrix and the FNV-1a constants |
| The rolled-back variant | tools/epdbridge/epdbridge.c (6,810 lines, 2026-09-25 experiments: dark turns, stale-glass heal, motion_fast, cut_live; not deployed, kept as reference) | Ours, the same lineage. Two switches credit ideas from the Bigme study (motion_fast from Bigme's cadence rule, cut_live from its "Hyper" idea) | Sweep as above; the two Bigme-inspired blocks read against reports/bigme-handwrite and Bigme's framework | Ours: the ideas are credited, the code (a four-frame history ring, a cut value) is ours; no Bigme number or table is used |
| Helper probes and injectors | tools/epdbridge/{a2probe, altprobe, drmplanes, ebcsend, epdprobe, epsettle, fbdump, fbpeek, fbread, fbtest, peninject, penlat, proptest, touchinject, vbtest, wfprobe}.c | Ours, lab tools pushed by hand; none is in the image | Sweep; peninject and touchinject read against KOReader and the evdev headers | Ours. vbtest.c and altprobe.c restate the kernel's vblank and ION structs in a few lines of their own (the ABI, not header text) |
| epdctl | tools/epdctl/epdctl.c | Ours; its header records the /dev/ebc ioctl table recovered from the stock kernel and SurfaceFlinger on 2026-09-05 | Sweep; KOReader's mxcfb headers | Ours |
| eringtest | tools/eringtest/eringtest.c | Ours: a client of our own update ring | Sweep | Ours |
| bpfmapmk | tools/bpfmapmk/bpfmapmk.c (baked as /system/bin/bpfmapmk) | Ours. The nine map attributes are Google's (netd.o's .android_maps table), copied as data because the framework opens exactly those maps | Sweep; side by side with AOSP's NetBpfLoad.cpp createMaps | Ours. Both create, pin in a labelled directory and rename, which is how bpffs labels a pin (the file says so); the code differs (ours pins, chowns, chmods, renames; AOSP pins, renames, chmods, chowns, with BTF and reuse) |
| The network shim | tools/fakeuname/fakeuname.c (baked as libfakeuname.so) | Ours: an LD_PRELOAD without libc that answers two property reads | Sweep; side by side with PlayIntegrityFork's property hook (main.cpp) and Magisk's resetprop | Ours. PlayIntegrityFork wraps the same bionic callback with shadowhook and a map of callbacks; ours interposes with one trampoline and learns the name through __system_property_read |
| Touch generator | tools/touch/gen.py, tools/touch/swipe.sh | Ours, lab only | Sweep | Ours |
| Lab pages | tools/lab/eink-anim.html, eink-stop.html, eink-test.mp4 | Ours: two hand-written test pages served from the Mac, and a clip encoded with ffmpeg on the Mac | Read; the pages load nothing from anywhere | Ours. Not swept (HTML and video, not in the image) |

### Init and boot

| Part | Files | Where it came from | Compared with, and how | Verdict |
|---|---|---|---|---|
| Daemon service | tools/epdbridge/epdbridge.rc | Ours, in init's language | Sweep; AOSP init.rc and init's README, phh and TrebleDroid .rc files, the stock Onyx .rc files | Ours: service options and triggers as init defines them |
| Boot hooks | tools/epdbridge/booxboot.rc | Ours | As above | Ours |
| Boot identity | tools/epdbridge/booxboot.sh | Ours. The locked, verified boot state is the set of properties phh's securize gave the LineageOS build, as the file says | Sweep; side by side with phh's rw-system.sh (TrebleDroid's, lines 840 to 847; the device's own copy, lines 824 to 831), PlayIntegrityFork's service.sh and common_func.sh, safetynet-fix's scripts | Ours. The property names and values are the platform's (what a locked device reports); phh and PlayIntegrityFork set the same ones through their own helpers. Our script reads a profile file and calls resetprop line by line |
| Palette and launcher housekeeping | tools/epdbridge/booxtheme.sh | Ours | Sweep; the Hibreak e-ink daemon (which writes the same theme setting key), phh's scripts | Ours. The theme_customization_overlay_packages key and its JSON names are AOSP's |
| Off-mode charging | tools/epdbridge/booxcharger.sh | Ours. The idea (paint the powered-off picture in charger mode) is what Onyx's own charger did, read from the stock image | Sweep; AOSP's charger and minui, the stock Onyx .rc files | Ours |
| Daemon build | tools/epdbridge/build.sh | Ours | Sweep | Ours |
| The old spoof script | tools/play-cert-spoof.sh (LineageOS recipe only) | Ours | Sweep; phh's scripts, PlayIntegrityFork | Ours: property names and a public Pixel 6 build's values |

### The image recipe and its kit

| Part | Files | Where it came from | Compared with, and how | Verdict |
|---|---|---|---|---|
| The Android 17 recipe | scripts/gsi/patch-aosp17.py | Ours: edits a copy of Google's image with debugfs; every change carries the record that proved it | Sweep; phh's and TrebleDroid's device trees, ponces' and MisterZtr's patch sets, AndyYan's build scripts, AOSP's netbpfload.rc and su.te | Ours. Shared: AOSP paths, property names, the bpfloader service's groups (AOSP's own stanza, restated so Google's loader keeps its rights), SELinux rules in CIL (the grants TrebleDroid gives its su domain, named as such in the comments) |
| The LineageOS recipe | scripts/gsi/patch-los.py | Ours (the fallback build) | As above; phh's rw-system.sh | Ours. It carries phh's rw-system.sh from the device with one line of ours appended (below) |
| DSU test recipe | scripts/gsi/patch-gsi.py | Ours | Sweep | Ours |
| Dex byte patch | scripts/gsi/dex-patch.py | Ours, from the dex and zip formats (its docstring gives the offsets) | Sweep; androguard, smali, dexRepair | Ours: the checksums are the formats' (adler32 from byte 12, SHA-1 from byte 32, CRC-32 in both zip headers) |
| Super image builder | scripts/gsi/build-super.py | Ours; runs AOSP's lpmake and avbtool as tools | Sweep; lpunpack, the payload dumpers | Ours |
| Flash, backup and restore kit | scripts/gsi/flash.py, gsikit.py, backup.py, restore.py | Ours; they run bkerler's edl as a tool (GPL v3, installed in downloads/edl/.venv, not copied) | Sweep; bkerler/edl, openpst | Ours |

### Byte patchers, waveform, splash and OTA keys

| Part | Files | Where it came from | Compared with, and how | Verdict |
|---|---|---|---|---|
| SystemUI patcher | tools/patch-systemui-battery.py | Ours: a dex reader of its own (string ids, type ids, class defs, class data, code items) that changes operands in Google's SystemUI in place. Google's code is patched, not copied; the recipe no longer applies it (patch-aosp17.py step J2) | Sweep; androguard's and smali's dex readers | Ours: the uleb128 reader and the table offsets are the dex format's |
| Launcher patcher | tools/patch-launcher-rotation.py | Ours; reuses the SystemUI patcher's reader | Sweep | Ours |
| Waveform decoder | tools/waveform/wbfdecode.py, tools/wbfinfo.py | Ours: offsets established against this device's own file and the kernel's boot log, every step checked by validate() | Sweep; side by side with fread's inkwave (main.c parse_waveform and its header struct), aceisace's python-waveform-parser, Samuel Holland's drm_epd_helper.c, NXP's EPDC driver, epdiy and Glider's scripts | Ours. The format facts are shared (3-byte addresses with a checksum byte, 0xFC toggling single bytes, two-bit codes); the reading differs: inkwave and the Python parser skip the stream's end and length, ours stops at 0xFF, checks the stream checksum, decodes 256-byte frames as target by source and proves the layout against the kernel's frame counts |
| Splash image | tools/splash-gen.py | Ours, from the splash layout (named in its docstring as Qualcomm's logo_gen.py layout) | Sweep; side by side with logo_gen.py (Fairphone's and grub4android's copies) and balika011's splash tool | Ours: the header is one struct.pack of the format's fields; the RLE encoder is written our own way (theirs is a state machine over a run list) |
| OTA key tools | tools/boox-key-extract.py, tools/boox-key-scan.py | Ours: a new method (the key XORed in .rodata) for builds that no longer have the getters Hagb's emulator trick used, credited in the docstring | Sweep; side by side with Hagb's DeBooxUpx.py and GetBooxUpxKeysApp | Ours; the four-line import fallback that opened the key test (P-3) is one import since 2026-09-26 |

### EDL, Sahara and recovery clients

| Part | Files | Where it came from | Compared with, and how | Verdict |
|---|---|---|---|---|
| Recovery loops and Sahara kicks | scripts/13-recover.py, 14-sahara-kick.py, 16-usbreset.py, 19-autocycle.py, 20-fastwatch.py, 21-recovery-to-edl.py, 23-sideload.py, 22-inspect-ota.py, FIX.py, tools/edl-watch.py | Ours: pyusb watchers that send two Sahara packets themselves and run bkerler's edl for anything else | Sweep; side by side with bkerler's sahara.py (cmd_hello, cmd_reset_state_machine, cmd_reset) and libopenpst's Sahara serial code | Ours. Shared: the protocol (command numbers 0x1, 0x2, 0x7, 0x8, 0x13, an 8-byte packet of command and length, a 0x30-byte hello response), Qualcomm's USB ids. Our hello response fills its fields differently from bkerler's |

### Overlays

| Part | Files | Where it came from | Compared with, and how | Verdict |
|---|---|---|---|---|
| Framework, launcher, rotation, settings, SystemUI and Lineage overlays | overlays/booxos-*/AndroidManifest.xml and res/values/*.xml (24 files) | Ours: our values for AOSP's resource names (the names are the platform's, the values are ours) | Sweep; TrebleDroid's vendor_hardware_overlay (1,773 files), phh's overlays, the stock Onyx firmware's XML | Ours. Shared: resource names, the resources/overlay grammar |
| Overlay config | overlays/config/config.a17.xml (Android 17) and config.xml (LineageOS) | config.a17.xml is ours; config.xml started from AOSP's partition overlay config and keeps its Apache 2.0 header | Sweep | Ours, with AOSP's header kept in config.xml as its licence asks |
| Default wallpaper | overlays/booxos-framework/res/drawable*/default_wallpaper.png | the owner's wallpaper | Pass 7 (hashes against the vendor trees) | Ours |

### The E-Ink Settings app and the quick panel

Every file of apps/epdsettings/app/src was swept (17 Kotlin files, the test, 32 XML files, 13 pictures). Side by side:
the accessibility service and the tiles against QuickSettings, vbbot's HibreakProPatchingService and damianmqr's
A9PatchingService (both accessibility services that steer e-ink refresh per app), and Onyx's stock SystemUI, Settings,
kcb and floatingbutton (decompiled for this sweep); the pen pad against Boox-EinkDraw and the Onyx pen SDK; the quick
panel against Onyx's E-Ink Center (its SystemUI) and EinkBro; the icons against Material Icons. The app's earlier audit
(apps/epdsettings/AUDIT-0918.md) checked behaviour against the daemon and says nothing about where code came from.

| Part | Files | Where it came from | Verdict |
|---|---|---|---|
| The quick panel | QuickPanelActivity.kt | Ours: a white page of tiles that asks the daemon for radios through the events file | Ours. Shared: Android API calls only (the Settings class name, battery and Wi-Fi managers) |
| Event service | EinkEventService.kt | Ours: window, screen and rotation events for the daemon, the edge strip, the scroll gesture, tap zones (an idea from EinkBro, credited), scroll buttons | Ours; the global-action hand-off of P-1 is gone since 2026-09-26 (running() and screenshotSoon() for the Screenshot tile instead) |
| Action tiles | ActionTiles.kt | Ours since 2026-09-26: each tile acts itself, as the quick panel's buttons do (P-1 rewritten) | Ours |
| Other tiles | Tiles.kt | Ours | Ours |
| Settings screen | MainActivity.kt, Config.kt, Store.kt, CmdReceiver.kt | Ours (Compose) | Ours. Shared with EinkBro and Magisk: Compose rows and modifiers as the API spells them |
| Pen pad | PenPad.kt | Ours: a measuring pad that tells the daemon where it is | Ours. Shared with Boox-EinkDraw: Paint setup and onSizeChanged's signature |
| Shade panel, quick adjust, volume | Panel.kt, QuickAdjustActivity.kt, VolumeActivity.kt | Ours | Ours: key handling and view calls as the API spells them |
| Lock, sleep, power menu | LockActivity.kt, SleepActivity.kt, PowerMenuActivity.kt | Ours | Ours; the Restart icon was redrawn on 2026-09-26 (P-2) |
| Wallpaper | BooxWallpaper.kt, WallpaperReceiver.kt | Ours | Ours |
| Manifest and XML | AndroidManifest.xml, res/xml/*.xml, res/values/strings_eink.xml, mipmap | Ours | Platform vocabulary only |
| Vector icons | res/drawable/*.xml (25) | Ours, drawn on the 24-unit grid | 25 ours (pass 9: under 25 % of their number runs in any icon, and those only the circle any round glyph starts with); zz_ic_restart.xml and ic_qp_plane.xml were redrawn and the unused ic_tile_mode.xml deleted on 2026-09-26 (P-2) |
| Pictures | res/drawable-nodpi/*.png, res/raw/*.png | the owner's artwork: the open-book mark (downloads/eink-logo.png, made by the owner on 2026-09-06; its content credentials name the tool), the rotation glyphs, the power, sleep and wallpaper pictures (made in Photoshop) | Ours; no vendor file has these bytes (pass 7) |
| Unit test | app/src/test/.../ConfigTest.kt | Ours | Ours |

## What the recipe carries that is not ours

patch-aosp17.py and patch-los.py put these into the image from outside our sources (pass 8 lists them with their
sha256; known.tsv gives each one's origin). They are upstream or vendor components, carried, not our code.

| File | What it is | Origin | Licence |
|---|---|---|---|
| downloads/gsi/a17/system.img | the base image | Google's official Android 17 GSI (gsi_gms_arm64, user build) | AOSP's licences (Apache 2.0 and those in its NOTICE); Google's own apps under Google's terms |
| downloads/gsi/a17/transplant/com.android.vndk.v30.apex | Android 11 vendor libraries (VNDK 30) | AOSP, as built by LineageOS 23.2, taken from its GSI | AOSP's (Apache 2.0 and the libraries' own) |
| downloads/gsi/a17/transplant/30.0.cil, 30.0.compat.cil | SELinux mappings for vendor API 30 | AOSP system/sepolicy, from the LineageOS 23.2 GSI | Apache 2.0 (AOSP) |
| downloads/gsi/a17/transplant/compatibility_matrix.5.xml | framework compatibility matrix level 5 | AOSP, from the LineageOS 23.2 GSI; the recipe changes one value on the way in | Apache 2.0 (AOSP) |
| downloads/gsi/a17/transplant/resetprop_phh | the property tool booxboot.sh calls | Magisk's resetprop (topjohnwu) as phh ships it in TrebleDroid images, from the LineageOS image | GPL v3: its source must be offered if the image is ever given to anyone |
| downloads/gsi/apexbuild-api35c/boox-tethering-api35c.capex | the tethering module | Google's, from the Android 17 GSI, with our byte patches and re-signed with our test key | Apache 2.0 (AOSP Connectivity) |
| backups/rw-system.sh.before-pixel | phh's boot script (LineageOS recipe only) | phh's rw-system.sh as the LineageOS build ran it; patch-los.py appends one line of ours | TrebleDroid's device_phh_treble (no licence file in the repository) |
| tools/waveform/eink_waveform.wbf | the panel's waveform, which the kernel driver loads from /waveform | The Go 7's own file (E Ink panel ED070KC5C1, "VD1400-G_ONYX"), byte for byte /waveform/eink_waveform.wbf of the stock Onyx system image (checked 2026-09-26 against downloads/fw-extract/system.img) | Onyx's and E Ink's; none published. It belongs with this device: keep it off anything shared |

Everything else the recipes bake is ours: the daemon, bpfmapmk and the shim (built from the sources above), the E-Ink
Settings and BookedClock APKs, the overlays, the permission and sysconfig XML, the hosts file, the identity profiles,
the sleep, power-off and Kindle icon pictures, the boot animations (the owner's loading.gif) and the adb key.

Google's own files that the recipe edits in place and leaves in the image (not copied into our tree): netbpfload.rc,
netd.rc, ueventd.rc, plat_file_contexts, plat_sepolicy.cil (rules appended), build.prop and the product build.prop,
compatibility_matrix.device.xml, the system_ext manifest, libmemevents.so (its aborting constructor made a return) and
services.jar (one method returns false). tools/fakeuname also keeps three of Google's libraries with lab patches
(libandroid, libmemevents, libnetworkstats .patched.so); they are working copies, not baked.

BookedClock (apps/clock) is baked too; it is our own app and was not on this sweep's list. A sweep like the reader's
is still to do for it.

A finding beside provenance: the recipe bakes tools/epdbridge/epdbridge (built 2026-09-20 from an earlier
epdbridge.c, sha 8380975b), not the daemon on the device (cf6756f7, tools/epdbridge/cleanbuild). A reflash from the
recipe as it stands would put the older daemon on the reader.

## Ideas and facts kept from vendor studies and other projects

These are kept because the hardware or the platform demands them, and each is recorded where it is used.

| What | Where we use it | Learned from |
|---|---|---|
| /dev/ebc's ioctls (0x7002 driver SN, 0x7006 scheme, 0x700c send update, the rest in 0x7008 to 0x7029) and the update request's layout (NXP's mxcfb_update_data: rect, waveform, mode, marker, temp, flags, dither, quant_bit, alt buffer) | epdbridge.c, epdctl.c, the probes | the stock 4.19 kernel's ioctl table and SurfaceFlinger's onyx_epdc_screenRefresh (2026-09-05); NXP's layout confirmed by the flag values (0x1000 temp, 0x8000 REGAL) |
| The panel's waveform numbers 1 to 12 (DU 1, GC16 2, GC4 3, A2 4, REGAL 5, REAGL 6, DU4 8, REAGL_PLUS 9, GCC16 11, DEEP_GC 12) | epdbridge.c wave_ok and the WAVE_ names | android.onyx.ViewUpdateHelper in the Go 7's own framework (downloads/go7-framework), then measured with wave-probe.sh. None of Bigme's numbers (its DU is 2, GC16 4, A2 16, NORMAL 178) is used |
| The EPDC_UPDATE_CNT and EPDC_UPDATE_PARMS_ADDR plane properties, one update descriptor in a commit | epdbridge.c own_commit (off-mode charging) | Onyx's charger and libminui on the stock image (MinuiBackendDrm::UpdatePlaneFB) |
| The front light nodes (onyx_bl_br, onyx_bl_ct), the hall sensor and power key names | epdbridge.c | the device's sysfs and evdev, the stock image |
| The waveform file's layout | wbfdecode.py, wbfinfo.py | this device's file and its kernel's boot log; the format as inkwave and the PVI helpers describe it |
| Onyx's OTA key obfuscation (key and IV XORed with a 16-byte mask in .rodata) | boox-key-extract.py, boox-key-scan.py | our own reading of libota_jni.so from two Onyx models; Hagb's project for the older getters (credited) |
| A shorter pulse while things move, and frames faster than the quality waveform counting as a fast update | epdbridge.c (rolled-back variant only), cut_live and motion_fast | the Bigme study (reports/bigme-handwrite); ideas only, no code, table or number |
| The locked-boot property set, fdsan warn_once, the FUSE BPF override, the su grants | booxboot.sh, patch-aosp17.py | phh's rw-system.sh and TrebleDroid's policy, named in the comments; property names and values, not code |
| Tap zones for paging | EinkEventService.kt | EinkBro (credited); our zones are accessibility overlays, EinkBro's live in its own view |

## Kernel interfaces: declared, not copied

The daemon includes the kernel's own headers (drm.h, drm_mode.h, linux/input.h, linux/uinput.h, linux/dma-buf.h) from
the Alpine build image, and bpfmapmk includes linux/bpf.h, so their structs are the kernel's by inclusion. Where a tool had no header, it
restates the interface in a line or two of its own: struct ebc_update (epdbridge.c, epdctl.c, the probes: NXP's
mxcfb_update_data flattened, with our own names for the alt-buffer fields; the header is GPL v2 and not in our tree),
the ION allocation and heap-query structs in altprobe.c, and the vblank request and reply in vbtest.c (drm.h, MIT).
Using an interface's names and numbers is what the kernel's uapi is for; no header text is in our tree.

## What was compared

The reference folders are not kept in this repo (several have no licence, and some are decompiled vendor code). For
2026-09-26 they were gathered in the session scratchpad as sys-refs/, public projects cloned with git clone --depth 1,
local trees linked (never moved or changed).

| Folder | Source, commit | Licence | Files read | Why |
|---|---|---|---|---|
| koreader, koreader-base, koreader-launcher | KOReader 1c8724e (frontend and plugins), koreader-base e94ccf1, android-luajit-launcher e0c3c86 | AGPL v3, AGPL v3, MIT | 492, 240, 52 | e-ink device code, mxcfb headers, Android e-ink controllers |
| rm2fb | ddvk/remarkable2-framebuffer 3ce4f81 | MIT | 20 | a framebuffer server for an e-ink panel |
| einkbro | plateaukao/einkbro 3794877 | GPL v3 | 337 | e-ink browser; tap zones |
| inkwave, py-waveform-parser, epd-helper, nxp-imx, glider, epdiy, k3libre | fread-ink/inkwave ebc27ae; aceisace/python-waveform-parser 283ca5e; smaeul's drm_epd_helper.c (rk35/ebc-drm-v5); NXP linux-imx lf-6.6.y mxcfb.h and mxc_epdc_v2_fb.c; Modos-Labs/Glider ed94ef7; vroland/epdiy 42c1612; dpavlin/k3libre 22fc9ec | GPL v2; its own terms (publish back); GPL v2; GPL v2; CERN OHL v2; LGPL; none | 2, 3, 1, 2, 304, 124, 15 | waveform file decoders and EPDC drivers |
| linux-uapi | torvalds/linux master: drm.h, drm_mode.h, input.h, input-event-codes.h, uinput.h, bpf.h, dma-buf.h, fb.h, utsname.h, usbdevice_fs.h | MIT (DRM), GPL v2 with the syscall note | 10 | the interfaces our C uses |
| aosp-connectivity, aosp-bpf, aosp-recovery, aosp-core, aosp-sepolicy | AOSP packages/modules/Connectivity 2519a78, system/bpf c52a98d, bootable/recovery 9565b5e; system/core main (init README, init.rc, ueventd.rc); system/sepolicy main (su.te) | Apache 2.0 | 835, 6, 110, 3, 2 | the BPF loader, minui's DRM backend and charger, init's language, su's policy |
| phh-device, td-device, td-overlay, phh-experimentations, td-experimentations, phh-live | phhusson/device_phh_treble a4f61cf, TrebleDroid/device_phh_treble 9103196, TrebleDroid/vendor_hardware_overlay bb0bbb9, phhusson/treble_experimentations b061bfc, TrebleDroid/treble_experimentations b366a50; the device's own rw-system.sh (backups/) and our patched copy | none; none; none; none; Apache 2.0; as phh's | 189, 312, 1773, 19, 19, 2 | phh's securize and boot scripts, overlays |
| ponces, misterztr, andyyan | ponces/treble_aosp a908967, MisterZtr/LineageOS_gsi 7bf212f, AndyCGYan/lineage_build_unified 301f406 | Apache 2.0, none, none | 232, 314, 4 | GSI build patches and scripts |
| magisk, pif-fork, safetynet-fix | topjohnwu/Magisk 5b06d81, osm0sis/PlayIntegrityFork cf40eb4, kdrag0n/safetynet-fix 89a4cf4 (chiteroman/PlayIntegrityFix is gone from GitHub) | GPL v3, GPL v3, MIT | 331, 19, 13 | resetprop, property hooks, boot-state scripts |
| go7-device, boox-ams-fix, palma2-root, air4c-root, hisense-a9 | idovitz/android_device_Onyx_Go7 d169f2c, dynamicfire/boox-ams-fix cff3aa1, jdkruzr/BooxPalma2RootGuide cb1e885, luisliz/BooxNoteAir4CRootGuide 81bfb8b, aimindseye/hisense-a9 3166124 | none, MIT, CC0, CC0, none | 9, 3, 1, 1, 19 | Boox and e-ink phone device notes and scripts |
| hibreak-patching, a9-patching, quicksettings | vbbot/HibreakProPatchingService e9516ff (with its e-ink daemon), damianmqr/A9PatchingService 893da76, Ratul Hasan's QuickSettings f2dec4a (devrpesh/QuickSettings) | MIT and Apache 2.0, MIT and Apache 2.0, MIT | 97, 91, 54 | accessibility services, tiles and an e-ink daemon |
| Boox-EinkDraw, OnyxAndroidDemo | steffest/Boox-EinkDraw d71d619, onyx-intl/OnyxAndroidDemo ec512c7 | none, Apache 2.0 | 9, 115 | Onyx pen and refresh use |
| edl, openpst, libopenpst | bkerler/edl 1cda1a6, openpst/openpst 2384fc3, openpst/libopenpst 8e80358 | GPL v3 | 92, 0 (a shell over libopenpst), 57 | Sahara and Firehose clients |
| decryptBooxUpdateUpx, GetBooxUpxKeysApp | Hagb 2808316, ad33188 | WTFPL | 4, 2 | Boox OTA decryption |
| ota-extract, payload-dumper, payload-dumper-go, lpunpack | cyxx 6952cd8, vm03 2f0a964, ssut c3a50ba, unix3dgforce c59b8f3 | MIT, none, Apache 2.0, LGPL | 2, 2, 29, 1 | OTA payload and super image tools |
| fp-splash, grub4android-build, qcom-splashtool | WeAreFairphone/splash-imgs 9935c65, grub4android/build 08f64ed, balika011/android_device_qcom_splashtool 89a176a | GPL v3, none, none | 1, 1, 4 | Qualcomm's logo_gen.py and splash tools |
| androguard, smali, dexrepair | androguard a06d033, JesusFreke/smali 2771eae, anestisb/dexRepair 1cac602 | Apache 2.0, BSD and Apache 2.0, none | 32, 669, 9 | dex readers and checksum fixers |
| onyx-sdk, onyx-device, onyx-base, go7-framework | downloads/onyx-sdk/decompiled/pen (onyxsdk-pen 1.5.4.4); onyxsdk-device 1.3.5.3 and onyxsdk-base 1.8.5.5 decompiled with jadx; downloads/go7-framework (android.onyx from the Go 7's framework) | Onyx's | 48, 73, 606, 3 | Onyx's e-ink APIs |
| onyx-stock | downloads/fw-extract/mined: the stock Go 7 firmware's init scripts, XML, props, conf and cil (GV2.027) | Onyx's and AOSP's | 553 | Onyx's own boot and charger setup |
| onyx-stock-jadx | the stock SystemUI, Settings, kcb, floatingbutton and framework.jar, decompiled with jadx 1.5.6 into the scratchpad (the APKs untouched); SystemUI and Settings whole, the rest their com.onyx and android.onyx packages | Onyx's | 24,105 | Onyx's E-Ink Center, quick panel and refresh policy |
| bigme | Bigme B751C firmware decompiled: Framework 6,297, XrzSettings 5,247, XrzFrameworkServer 11, xNote 1,203, kernel headers 6,954 (~/Desktop/bigme_discovery), and our own study (reports/bigme-handwrite) | Bigme's; the kernel headers GPL v2 | 19,721 | the standing rule: nothing of Bigme's in ours |
| material-icons, material-icons-v3 | @material-design-icons/svg 0.14.15 (10,610 icons) and material-design-icons 3.0.1's Android vectors (960) | Apache 2.0 | 11,600 (pass 9) | the icons Android Studio offers |

Our side: the files OURS in sweep.py lists, 152 in all (75 of them main code): the daemon's two sources and 16 probes,
epdctl, eringtest, bpfmapmk, the shim, the touch tools, the five init and boot files and the build script, the recipe
and its kit (9 scripts), the byte patchers, the waveform, splash and key tools, the ten EDL and recovery scripts, the
overlays' 26 XML files (manifests, values and the two configs), the baked profiles and small files, and every file of apps/epdsettings/app/src.
Pass 5 also reads the lab, probe and push scripts beside the recipe (tools/*.sh, scripts/*.sh, scripts/gsi/*.sh and the
other Python there).

### Not compared, and why

| What | Why |
|---|---|
| BookedClock (apps/clock) | baked by the recipe but not on this sweep's list; our own app, to sweep like the reader |
| The Android 17 GSI, the transplanted AOSP files, the tethering capex, resetprop | upstream binaries, carried and recorded above, not ours to compare |
| Google's files the recipe edits in place | Google's, edited by byte patches recorded in the recipe; nothing of them is in our tree |
| The waveform file | the device's own vendor file, recorded above; its bytes were checked against the stock image |
| Bigme's native binaries and disassembly (hwcomposer, SurfaceFlinger, libgui, kernel dumps under ~/Desktop/bigme_discovery/firmware) | 335 MB of disassembly text; our C was compared with Bigme's kernel headers, framework, settings, server and xNote instead, and the mode-number check was done against Bigme's framework constants |
| Onyx's native binaries (the stock kernel, SurfaceFlinger, libminui, libota_jni) | read as binaries to learn interfaces (recorded in the table of facts above); our code talks to those interfaces and copies no code of theirs |
| lore.kernel.org patches | the site refuses scripted access; Samuel Holland's EPD helper was read from his GitHub branch instead |
| chiteroman/PlayIntegrityFix | removed from GitHub; its successor PlayIntegrityFork was compared |
| TrebleDroid's GSI images, SourceForge builds (AndyYan) and XDA threads | images and forum posts, no source to compare; the build scripts that are public were compared |
| Material Symbols (the newer set) | the 2014 to 2020 sets Android Studio offers were used; the three icons that match are already found |
| The .gradle, build and dist folders | build outputs |

## Method

Text matching finds shared text; it cannot find a translation. So the sweep has two halves.

The scripted half, docs/provenance-system/sweep.py, reads every reference file once and runs ten passes (its docstring
says what each does): literals, shingles of 5 and 6 words, identifiers with a body likeness, code runs of 16 tokens
after Kotlin, Java and C spelling is taken out, **shapes** (runs of 32 tokens with every name blinded, new here: it sees
a transliteration whose names were all changed, which pass 4 cannot), markers (licence lines, "adapted from" and the
like, outside links, and the text chunks of our pictures), constants (hexadecimal too, so 0x8000 in C and 32768 in Java
meet), **blobs** (every binary file of ours hashed against the vendor trees: the stock Onyx firmware, the Onyx SDK and
Bigme's extracted firmware), the **bake list** (every file the recipes carry from outside our sources, with its sha256)
and **icons** (our vector drawables' numbers in runs of 6 against Material Icons).

Checked on 2026-09-26 by planting two transliterations in a scratch copy: a Kotlin rendering of QuickSettings'
isAccessibilityServiceEnabled with its names kept (found by passes 2, 3 and 4: 37 rows, body likeness 40 %), and
inkwave's run-length loop in C with every name changed (found only by the new shape pass, 64 rows). The scratch copy was
never inside the repo.

Every overlap found is kept in docs/provenance-system/known.tsv with its kind and reason (the kinds are in its header).
The first review, 2026-09-26: 4,844 overlaps, settled by rules checked by eye (platform and generic vocabularies, a match
in three or more unrelated projects), with every row the rules did not settle read, samples of those they did, and every
shared run of words merged from overlapping shingles (874 runs; the longest, 25 words, is a switch of case labels).

The reading half: the parts most likely to follow a reference were read side by side with it (the tables above say what
against what). That is how P-1 to P-3 were found, and how three things the sweep cannot see were checked: the tiles'
hand-off (a pattern, not shared text), the Mode icon (Material's sync drawn smaller, so its numbers differ), and the
import fallback (the sweep leaves import lines out, since they only name the platform's classes).

## Results

Run of 2026-09-26 (about three minutes), 52,199 reference files against our 152:

| Pass | Overlaps | Kinds |
|---|---|---|
| 1 literals | 399 | word 282, platform 58, idiom 39, format 10, standard 9, licensed 1 |
| 2 shingles of 6 words | 1,589 | platform 1,155, idiom 286, licensed 78, abi 22, ours 16, data 9, textbook 9, name 5, standard 4, format 3, word 2 |
| 2 shingles of 5 words | 2,329 | platform 1,500, idiom 599, licensed 81, abi 41, ours 39, word 28, textbook 14, data 12, format 5, name 5, standard 5 |
| 3 identifiers | 82 | name 42, abi 39, standard 1 (body likeness 6 % at most) |
| 4 code runs of 16 tokens | 254 | platform 247, ours 5, abi 2 |
| 4b shapes of 32 tokens | 36 | idiom 36 (case lists, a numbered table, numbered arguments) |
| 5 markers | 17 | licensed 4, ours 4, standard 4, word 2, data 1, **rewrite 2 (P-1)** |
| 6 constants | 74 | standard 28, data 27, idiom 9, abi 5, textbook 3, format 1, platform 1 |
| 7 blobs | 29 | ours 25, upstream 3, vendor 1 (the waveform); none has the same bytes as a vendor file in the trees hashed |
| 8 bake list | 30 | ours 21, upstream 8, vendor 1 |
| 9 icons | 5 | idiom 3, **rewrite 2 (P-2)** |
| **Open** | **4** | **the REWRITE rows of P-1 and P-2; the sweep exits 1 until they are rewritten** |

Run again after the rewrites (2026-09-26, B3), 52,199 reference files against our 153 (76 main code; BridgeFiles.kt and
its test are new, ic_tile_mode.xml is gone): **exit 0, open 0**. literal 398 (word 282, platform 58, idiom 39, format 10,
standard 8, licensed 1); shingle6 1,553 (platform 1,119, idiom 286, licensed 78, abi 22, ours 16, data 9, textbook 9,
name 5, standard 4, format 3, word 2); shingle5 2,288 (platform 1,459, idiom 599, licensed 81, abi 41, ours 39, word 28,
textbook 14, data 12, format 5, name 5, standard 5); identifiers 82; code runs 252 (platform 245, ours 5, abi 2); shapes
36; markers 15 (the two P-1 credits are gone); constants 74; blobs 29; bake list 30; icons 3 (idiom 3; the two P-2 rows
are gone). The first drafts of the new tile code and Restart icon were caught by the sweep itself (a start-and-collapse
helper that ran the same tokens as QuickSettings' TileServiceUtil, and a stroked path whose attribute order matched
three projects' icons), and were written differently before this run.

What the kinds mean is in known.tsv's header. "ours" rows are matches inside folders that hold our own work (the Bigme
study, our patched copy of phh's script) and our binaries; "platform" is the largest because the settings app, the
overlays and the recipe speak Android's vocabulary.

## Findings (reports/sweep-2026-09-26/prov-system.md has the detail)

- **P-1** ActionTiles.kt:11-27 with EinkEventService.kt:20-21, 29-31 and 293-300 followed QuickSettings'
  AccessibilityTile.java:34-71 and GlobalActionService.java:20-60 (MIT): same structure, Java rendered in Kotlin.
  **Rewritten 2026-09-26:** each tile acts itself (ActionTiles.kt, OneShotTile): Sleep writes SLEEP_REQUEST to the event
  feed as the quick panel does, Power opens PowerMenuActivity and folds the shade, Screenshot asks the connected service
  instance (EinkEventService.running() and screenshotSoon(), the same 600 ms delay). onStartCommand, the three ACTION_
  constants and both credits are gone.
- **P-2** zz_ic_restart.xml:3, ic_qp_plane.xml:3 and ic_tile_mode.xml:6 followed Material Icons' sync, flight and sync
  (Apache 2.0). **Redrawn 2026-09-26** (the redraw was chosen: "it's our own"): Restart is one arrow round a circle (a
  filled 280 degree band, radii 6.5 and 8.5, and a head), the Airplane a top view of our own points, both on the same
  24-unit grid and weight as before; the unused Mode icon is deleted.
- **P-3** tools/boox-key-extract.py:100-103 was DeBooxUpx.py:2-5 (WTFPL) word for word. **Rewritten 2026-09-26:** one
  import, `from Cryptodome.Cipher import AES` (pycryptodomex, which downloads/edl/.venv has). A Mac-side tool.

## Running it again

The references are not kept in this repo. Gather them in one folder laid out as REFERENCES in sweep.py names them:
clone the public projects in the table above with git clone --depth 1, fetch the single files (the Linux headers from
raw.githubusercontent.com/torvalds/linux/master, mxcfb.h and mxc_epdc_v2_fb.c from nxp-imx/linux-imx lf-6.6.y,
drm_epd_helper.c from smaeul/linux rk35/ebc-drm-v5, AOSP's init and sepolicy files with ?format=TEXT from
android.googlesource.com), unpack the two Material Icons packages from registry.npmjs.org, link the local vendor trees
(downloads/onyx-sdk/decompiled/pen, downloads/go7-framework, downloads/fw-extract/mined, the Bigme jadx folders and
kernel headers, reports/bigme-handwrite, backups/rw-system.sh.before-pixel and downloads/gsi/rw-system.sh.booxos), and
decompile the stock Onyx APKs and framework.jar with jadx -r into a scratch folder, linking their com.onyx and
android.onyx packages (SystemUI and Settings whole). A folder that is not there is skipped. Then:

    python3 docs/provenance-system/sweep.py --refs /path/to/sys-refs

It prints anything new and a summary, and exits 1 while anything is new, marked REVIEW or marked rewrite. --details
prints every overlap with its reason; --list FILE writes every overlap with its context for a reviewer; --write-known
adds new ones to known.tsv as REVIEW. P-1 and P-2 are rewritten and their four rows deleted from known.tsv, so the
sweep exits 0. Run it after any change to the system layer and whenever a new reference is read.
