# BookedOS 1.0.0 (2026-11-18)

The first official release of the no-Google BookedOS for the Boox Go 7 (2026-11-18: "call everything worked on
the official builds"). Android 17 on LineageOS 24.0 (Pixel Tablet nightly 20261111, build CP2A.260605.016, security
patch 2026-11-01), with every BookedOS fix and app the Go 7 ran that day. The Google build (17.2.0) stays as it is and
is not handed out.

## What is in it

| App | Version |
|---|---|
| Notes (handwriting, convert to text on the device) | 0.1.0 |
| Reader | 0.1.0 |
| Keyboard (key click) | 0.1.1 |
| Clock (world clock over 34,246 cities) | 1.2.0 |
| Calculator (currency with chart, units) | 1.1.2 |
| Files | 0.1.0 |
| Weather (ink map, widgets) | 1.0.2 |
| Blocker | 1.0.3 |
| App stores & microG | 1.0.3 |
| System updates | 1.3.0 |
| E-Ink Settings | 0.1.0 |
| Browser (Jelly, Booked look) | LineageOS's, restyled |

Plus the display engine (epdbridge 2cda039e95ce: kb_live), the Booked look overlays (15) and the setup screens.

## The release switch (`patch-aosp17.py --release`)

An image for other people's devices: no computer is trusted for USB debugging (no adb key in the image, and
ro.adb.secure=1 so each one is approved on the device's screen), the USB gadget is adb without Qualcomm's diag port, and the seeded display settings
leave rooted debugging off (adb_root=0; E-Ink Settings can turn it on). The build number reads "BookedOS 1.0.0
(Android 17)"; version.json 1.0.0, build 2026111802.

ro.adb.secure=1 was added after the first device start (build 2026111801): the assembled image had no ro.adb.secure,
adbd reads a missing value as 0, and the Go 7 gave any computer a shell without asking. The recipe now sets it for every
build (development builds had the same gap, hidden by their trusted key) and checks it.

## Proof

- Recipe: PATCH COMPLETE, 205 checks (ro.adb.secure=1 among them), including the three release checks (downloads/gsi/release/BookedOS-1.0.0/build.log).
- Gate: the same three flags as the 0.0.2 image the Go 7 runs (neverallow 529/163, permissive backuptool, matrix 7),
  and two "orphan" overlays whose targets the gate does not index (lineageos.platform in /system/framework, cell
  broadcast in its APEX): both installed and enabled on the device ([x] in `cmd overlay list`).
- Image against the device (tools/release_vs_device.py): all 27 BookedOS packages byte-identical to what the Go 7 runs
  (system copies and installed updates alike), all 65 other placed files identical; the 4 expected differences are the
  release switch's (build.prop, product build.prop, epd.conf.default) and version.json.
- Slot fit (tools/gsi/clone_ext4.py, 2700 MiB): 7,682 entries identical, e2fsck clean, 2,041 MiB used.
- Super (scripts/gsi/build-super.py --m3): system_a and system_x both 1.0.0, vendor_a and odm_a the reference unit's
  bytes, the same extents as the M3 layout the Go 7 runs; every partition cut back out equals its source.

## Files (downloads/gsi/release/BookedOS-1.0.0/)

| File | sha256 |
|---|---|
| system-2700.img (the system slot) | 71e5e57a473bff1cdde3bb54533947a89ecfe523351f3e8011aeaa6ff1add6c4 |
| system-4400.img (as built) | f9f13bd01c5bb65d191b89fef5948a68d416655573aae9abd9df0a6fae69c473 |
| flash/super-m3.img | b57f9db41014a5f830b8741396d01bb6b664cff0a2c7bb66948afe6180177019 |
| BookedOS-1.0.0-installer.zip (the end-user kit) | c00045eb13e8e8516eda1b3f206ce089531c0128eb28e8c64c8dccb376e91b8c |

## The end-user kit (installer 3.0)

BookedOS-1.0.0-installer.zip, made by tools/release_kit.py from bookedos-installer: macOS, Windows, Linux. Back up (the
whole tablet byte for byte, new in 3.0 as wholedisk.py; or system and personal data; or system only), Restore (writes
only what differs), Heal the stock firmware, Upgrade to BookedOS 1.0.0 (two-slot layout). The kit carries none of the
build machine's logs, backups or state; its texts were scanned for the owner's names, paths and the development
device's serials (none). 60 tests pass inside the kit; a fresh unzip starts, checks every file and finds USB.

## The device cycle (the reference Go 7, 2026-11-18, the owner's go for each writing step)

1. Whole-tablet backup with the kit (wholedisk.py, the kit's own Python): 58.2 GB in 59 parts, each read twice and
   matched, 8.5 GB stored, 69 min; recorded "modified" with both serials (backups/2026-11-18_194549-go7-whole).
2. Upgrade with the kit's menu (build 2026111801): the 09-05 stock backup (converted by tools/convert_gsi_backup.py,
   SAME typed: it has no serials), bootloader unlocked, firmware and slot matched; super, vbmeta_a, metadata written and
   read back, data wiped, misc reset; "BookedOS is running (73 s)", the setup screen "Welcome to BookedOS". On the
   device: shell without root, no adb key, adb without diag, version 1.0.0; ro.adb.secure missing (fixed above; the
   fixed image was not flashed, the owner chose to restore, the recipe's check proves it).
3. Restore of the whole-tablet backup with the kit: 23 of 59 ranges differed (23 GB), each written and read back; the Go 7
   came back on 0.0.2 with its data (its own lock picture, Weather's saved places, its apps).

## The way back to stock, proved (2026-11-18 to 19: "that's the point of this")

4. Restore of the 09-05 stock backup with the kit (system only, SAME typed): 7 partitions already matched (both boot,
   both dtbo, three vbmeta), 4 written and read back (super, vbmeta_a, misc, metadata), the personal data wiped. The Go 7
   started Onyx's own firmware to its setup screen: Onyx 4.2, 2026-04-21, Android 13
   (ONYX/TabBoox/TabBoox:13/TKQ1.230615.001/GV2.027.SQ83A), Onyx's Library, Store, Notes, Storage, Apps, Settings.
5. Restore of the whole-tablet backup with the kit's own starter (BookedOS.command): 23 ranges written and read back;
   back on 0.0.2. A later compare of system, boot, device tree, verified boot and misc (12 ranges): byte-identical to the
   backup. (A whole compare after two starts showed 6 data ranges changed by Android's own writes, as expected.)

Two installer bugs this found, both fixed with tests (63 pass):
- A system-only restore that changes the encryption metadata left the old personal data in place, which the restored
  system cannot read (stock would stop at "Can't load Android system"): it is now wiped, after a clear warning.
- The starters run Python isolated (-I), which left the installer's folder off the import path: the whole-tablet backup
  and restore stopped with "No module named 'wholedisk'". The installer now puts its own folder on the path; a test runs
  the menu exactly as the starters do.
The image manifest now names the firmware it needs ("Onyx 4.2, 2026-04-21 (Android 13)"), shown when another is refused.

An EDL tool in another session briefly sent two probe packets to the Go 7 during a compare (no loader, no writes). No
read error followed, a disturbed read can only make a range look different (then it is rewritten and read back), and the
system compare above came out identical.

## Known limits

- Upgrade installs only over the Onyx firmware it was built over (boot_a and dtbo_a of the reference stock backup):
  another firmware version is refused before anything is written.
- The updates channel (update.bookedos.dev) is not live: System updates has nothing to offer yet.
- The super image carries the reference Go 7's own vendor and odm partitions (Onyx's), as installer 2.0 did.
- Several of our packages keep their first names (not yet under com.bookedos.*): renaming them is a data migration of its own.
