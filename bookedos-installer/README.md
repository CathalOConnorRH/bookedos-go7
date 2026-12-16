# BookedOS 1.0.1 installer for the Boox Go 7

One folder that backs up your whole Go 7, puts a backup back, heals the stock firmware's privacy,
or installs BookedOS 1.0.1 (Android 17). It runs on macOS, Windows and Linux, from wherever this
folder is.

## Go Color 7 Gen 1 on Android 17

See the [Android 17 handoff](../docs/GO-COLOR-7-ANDROID17-HANDOFF.md) for hardware
test results and remaining work. If you have the share ZIP, start with the
[Color 7 quick start](COLOR7-QUICKSTART.md). The source checkout commands below
expect the extracted share image at the default path.

The Color 7 upgrade defaults to the Android 17 build verified on hardware. It includes
the display bridge, Android brightness control, warmth in the **Front Light**
app, and book-and-moon artwork on both manual and automatic sleep after the
first unlock. It also includes Gesture navigation support, BookedKeyboard,
the Wi-Fi and Network Stack fixes, Google Play Services and the Play Store.

From the source checkout, enter fresh EDL and run:

```sh
python3 bookedos-installer/bookedos.py --color7-upgrade \
  downloads/goc7/stock-backup downloads/loader/sm6225.bin
```

The default package is `downloads/goc7/bringup/a17-idle-art-bpf-gapps-share-slot-a`.
For a package stored elsewhere, pass its directory between the backup and loader paths.
The package includes the verified system image and is supplied separately from the
installer. The upgrade requires the pinned diagnostic boot image and an admitted
Android 17 test installation. It verifies the backup, live partition layout and
existing image before writing. With a matching layout it writes only changed
blocks of `system_a`. For an admitted smaller layout it verifies the relocated
logical partitions before writing the new `super` metadata. Confirm with
`UPGRADE COLOR7`. Userdata is preserved in both cases.

### Fresh install from BOOX stock

Start with BOOX build 9661, an unlocked bootloader, and a successful slot A.
Connect in fresh EDL with the qualified Color 7 loader. If you need a stock recovery
backup, the installer can capture and verify two reads without writing the tablet.
Allow about 9 GiB for the backup and use a new directory.

```sh
python3 bookedos-installer/bookedos.py --color7-backup \
  downloads/goc7/stock-backup downloads/loader/sm6225.bin

python3 bookedos-installer/bookedos.py --color7-install \
  downloads/goc7/stock-backup downloads/loader/sm6225.bin \
  bookedos-installer/installer-files/payload/bookedos-image
```

With a compatible existing stock backup, start at the install command. To supply
a different package directory, insert it between the backup and loader paths.
The Android 17 package must contain the pinned companion `boot_a.img`. The
installer saves the live clean boot image to the backup before writing, verifies
the installation, and restores the saved boot image if you later run
`--color7-restore` with that backup.

**Fresh install and stock restore erase all userdata.** Confirm a fresh install
with `INSTALL COLOR7`. Keep the stock backup until you have verified first boot.
The stock-first Android 17 path was verified end to end on the previous build.
The GApps development image was tested as an in-place upgrade, and the share
variant passed offline validation.
The qualified loader can refuse its erase command. The installer then zero-writes
the entire userdata partition and verifies the wipe. On the tested 64 GB unit,
the zero-write alone took about 37 minutes.

The stock display bridge and earlier test packages are described below.

## Go Color 7 Gen 1 stock display bridge and earlier test packages

From a source checkout on macOS or Linux, the installer can stage the display bridge as a
Magisk module on a Go Color 7 Gen 1 running stock firmware. Enable USB debugging, authorize
the computer and grant Magisk root to the ADB shell. Install `adb` and `shasum`, then build
`tools/epdbridge/cleanbuild/epdbridge.new` using the recipe in [BUILD.md](../docs/BUILD.md).

Run these commands from the repository root.

```sh
python3 bookedos-installer/bookedos.py --go-color-7
python3 bookedos-installer/bookedos.py --go-color-7 start
python3 bookedos-installer/bookedos.py --go-color-7 status
```

The first command stages the module for the next boot. `start` starts the bridge immediately.
Use `stop` to stop it, `logs` to inspect its log, or `remove` to uninstall the module.
Keep the Color 7 in Android with USB debugging enabled. The Go 7 EDL menu is for the monochrome
model. A full BookedOS system install for the Color 7 still requires a qualified loader and image.

For the full-system Color 7 test package, run the offline installer preflight from the checkout.
It checks the two stock backup reads, GPT, snapshot state, Firehose loader, and slot-A image.

```sh
python3 bookedos-installer/bookedos.py --color7-preflight \
  downloads/goc7/stock-backup \
  downloads/goc7/bringup/a16-display-r5-slot-a \
  downloads/loader/sm6225.bin
```

The result applies to the captured stock state. To install, start the Color 7 in a fresh
EDL session and run the test installer with the same three paths and the BookedOS 1.1.7
payload folder that contains `vbmeta.img.gz` and `metadata.img.gz`.

```sh
python3 bookedos-installer/bookedos.py --color7-install \
  downloads/goc7/stock-backup \
  downloads/goc7/bringup/a16-display-r5-slot-a \
  downloads/loader/sm6225.bin \
  bookedos-installer/installer-files/payload/bookedos-image
```

The test installer checks the live Color 7 and requires the unmodified BOOX build 9661
`boot_a` image before prompting for `INSTALL COLOR7`. This replaces the shared
`super` partition with the slot-A Android 16 display test
and erases all user data. The stock backup excludes user data. Keep the backup through
the first boot test.

For the Android 17 Armv8-A boot test, use
`downloads/goc7/bringup/a17-armv8a-boot-slot-a` as the package path in both commands.
This candidate uses the stock-first install path and erases userdata.
For the local MindTheGapps variant, use
`downloads/goc7/bringup/a17-armv8a-gapps-boot-slot-a` instead.

The Android 16 test uses the tested TrebleDroid vanilla image. The builder's
`--android16 BASE WAVEFORM ADB_PUBLIC_KEY OUTPUT` mode preserves the stock waveform,
adds authenticated ADB access for the supplied public key, and disables the TrebleDroid
OTA and remote-control services. Add `--display-bridge downloads/goc7/bringup/epdbridge-a16-display-r5`
to build the display test. This sets the Qualcomm composer property at boot and restarts
the display composer once after boot to recover from the initial source-split errors.
The Color 7 bridge starts after the composer returns. Android handles the power button
and cover sensor on this test image, which lacks BookedOS's sleep and power-menu activities.
The installer pins this local display test build. The device must be in the verified stock
state before running the installer.

To upgrade an existing Android 16 r4 test install to r5, enter fresh EDL and run:

```sh
python3 bookedos-installer/bookedos.py --color7-upgrade \
  downloads/goc7/stock-backup \
  downloads/goc7/bringup/a16-display-r5-slot-a \
  downloads/loader/sm6225.bin
```

Confirm with `UPGRADE COLOR7`. The command verifies the live slot-A extent and source
image, writes only changed blocks within `system_a`, and verifies the entire resulting
image before rebooting. It preserves userdata. If a write is interrupted, keep the unit
in EDL and inspect the `color7-write-incomplete` marker and upgrade log in the backup
directory before attempting recovery.

For the r5-to-r7 sleep artwork upgrade, use the same command with
`downloads/goc7/bringup/a16-display-r7-slot-a` as the package. r7 bundles the
[sleep activity](../tools/epdbridge/gocolor7/sleep-ui/) and displays the artwork
before a short power-button press puts the tablet to sleep. The Android cover
and idle-timeout paths use their usual sleep behavior.

For the r7-to-r8 front-light upgrade, use
`downloads/goc7/bringup/a16-display-r8-slot-a` as the package. r8 maps Android's
brightness slider to the Color 7's cool front light. It turns both light channels
off in doze and restores their requested levels on wake. The bridge reads warmth
from the existing `/data/local/onyx/warm` configuration file (0–32).

For the r8-to-r9 warmth slider upgrade, use
`downloads/goc7/bringup/a16-display-r9-slot-a` as the package. Open **Front Light**
from the app drawer and adjust **Warmth**. Android's **Settings → Display →
Brightness level** controls the cool channel. The warmth setting is saved
and restored after wake.

To restore the stock system after an interrupted or failed test, start a fresh EDL
session and use the same verified backup. Restore verifies and preserves the live
`boot_a` when it matches the clean BOOX image or the pre-test capture. Restore also
erases user data.

```sh
python3 bookedos-installer/bookedos.py --color7-restore \
  downloads/goc7/stock-backup downloads/loader/sm6225.bin
```

## What BookedOS 1.0.1 is

Android 17 for the Go 7, built on LineageOS, with no Google apps or services in it, tuned for
the e-paper screen: its own display engine (refresh modes, fast pen, typing), and its own apps:
Notes (handwriting, convert to text on the device), Reader, Keyboard, Clock, Calculator (with
currency and units), Files, Weather (with widgets), Blocker (ads and trackers), the Browser, and
System updates. microG, F-Droid and Aurora Store are optional: the setup screens offer them (or Skip), and
they can be added any time from Settings > Apps > App stores & microG.

The system is stored twice on the device (a spare copy), so a failed update can fall back.

## What you need

- A Boox Go 7 (the 7-inch Go 7, second generation).
- A USB cable that carries data (USB-C at the device, USB-C or USB-A at the computer; a charge-only
  cable does not work), with USB debugging turned on on the device: the installer switches it to EDL
  mode by itself. An EDL cable (a USB-C cable with a small button or switch) is only needed when
  the device does not start or USB debugging cannot be turned on.
- Free space on the computer:
  - whole-tablet backup: 4 GB for a nearly empty device, up to about 55 GB for a full one;
  - system-only backup: about 10 GB;
  - backup with your personal data: 10 GB plus what your data takes, compressed (the installer
    keeps an eye on the space as it goes and stops cleanly if it runs short);
  - Upgrade and Restore: about 14 GB next to this folder while an image is unpacked.
- Keep the folder on the computer's own drive (Desktop or Documents), not on a USB stick:
  sticks formatted FAT cannot hold files over 4 GB.
- Laptops: plugged in, lid open. The installer keeps the computer awake while it works.

Nothing is downloaded and nothing is installed on your computer, with two exceptions it asks
about first: Linux needs a one-line USB rule (your password), and Heal fetches Google's adb tool
once (Google does not allow it to be bundled).

## Start it

Open the start file for your computer. Everything else the installer needs is in the
`installer-files` folder; you never open anything in it.

- **macOS:** double-click `Start on Mac.command`. It brings its own Python. The first time, macOS
  may say it cannot check the file: open System Settings > Privacy & Security, scroll down,
  click "Open Anyway", then double-click it again.
- **Windows:** double-click `Start on Windows.bat`. It brings its own Python (python.org's embeddable
  3.12, in installer-files/payload/python). The first time the device is in EDL mode,
  Windows also needs the WinUSB driver for it, once: the installer opens the bundled Zadig
  (installer-files/payload/runtime/windows, GPL-3.0) with WinUSB chosen; allow it when Windows asks, pick
  "QHSUSB_BULK" or the "Qualcomm HS-USB QDLoader" entry in the list (the installer's screen shows its USB ID), and click Install Driver or
  Replace Driver. If the driver is already there but the
  device cannot be opened, another program is using it: the installer says so and does not
  open Zadig.
- **Linux:** open a terminal in this folder and run `sh start-on-linux.sh`. It uses your Python
  (3.10 or newer, already there on current distributions) and asks once to add the USB rule.

At every start it checks that every file of this folder is complete and that USB works, then
shows the menu.

## The menu

0. **Install BookedOS.** One choice and one typed word (`INSTALL`): a whole-device backup
   (skipped when a checked backup of this device is already here), the backup checked, then Upgrade below,
   unattended.
1. **Back up the device.** Three kinds, none of which changes anything on the device:
   - **The whole tablet, byte for byte** (the safest): every byte of its storage, the system,
     the firmware, its factory calibration and your personal data. 1 hour 15 minutes to 2 hours
     15 minutes; it takes 4 GB on the computer for a nearly empty device, up to about 55 GB for a
     full one. A dropped
     cable costs one part: run the same backup again and it carries on.
   - **The system and your personal data** (apps, settings, notes, books).
   - **The system only**: about 7 minutes.
   Every part is checked byte for byte: read twice, both reads must agree, and the stored copy
   is checked once more before the backup is called complete.
2. **Restore a backup.** Puts a backup back onto the device it was taken from: a whole-tablet
   backup brings back every byte, the device exactly as it was. It checks every file of the
   backup first, compares the device with the backup, writes only what differs, and checks
   each write. Type `RESTORE` when asked. If any part cannot be read to compare, nothing is
   written. A system-only Restore always wipes the personal data and reads the whole wipe back
   (about an hour), so the system it brings back starts like new. Personal data comes back only
   from a backup this installer (3.1 or newer) recorded as taken in one go; an older backup still
   brings the system back. The device is restarted only when it is safe to start.
3. **Heal the stock firmware.** Over USB debugging, removes the Onyx cloud, store, updater and
   telemetry apps for your user and points time sync, connectivity checks and DNS at neutral
   services, then checks that it all took. Nothing is wiped. Undo is on the same screen.
4. **Upgrade to BookedOS.** Writes BookedOS 1.0.1 over the system, turns verified boot off for it,
   gives it fresh metadata and wipes the personal data, checking every step. Before anything
   is written it checks: the BookedOS image is intact; there is a checked backup of this
   device's stock firmware (it offers to take one); the bootloader is unlocked; and the device
   runs the Onyx firmware, from the system slot, that BookedOS was built for. Type `UPGRADE`
   when asked. Afterwards it watches BookedOS start.

If the connection drops in the middle of a job (cable bumped, computer asleep), the installer
says so; do the cable steps again and it carries on where it stopped, after checking it is
the same device. Ctrl+C stops a job; the installer says what state the device is in.

## The EDL connection

Back up, Restore and Upgrade need the device in EDL mode. With USB debugging on (on Boox's own system:
Apps > menu (three lines) > App Management > USB debug mode; on BookedOS: Settings > About > tap
Build number 7 times, then Developer options > USB debugging), the installer
restarts the device into EDL mode by itself. Without it (the device does not start), use the
EDL cable; the screen walks you through it:

1. Plug the EDL cable straight into the computer. No hub.
2. Press and hold the cable's EDL button (or switch it on).
3. Hold the device's power button about 20 seconds until its light blinks twice.
4. Let go of power, keep holding the cable button. If the device is not back on in 5 seconds,
   tap power once.
5. Count 3 seconds, release the cable button.

The installer says "EDL connection detected" when it worked. If it says "dump mode", do
steps 2 to 5 again.

## After installing

- The first start shows the BookedOS setup screens (Wi-Fi, app stores or Skip, screen lock, Dark theme).
- USB debugging is on, but no computer is trusted until you approve it: the device asks
  "Allow USB debugging?" on its screen the first time a computer connects.
- Rooted debugging is off; it can be turned on in E-Ink Settings for development.

## Going back to stock

Run the installer, choose Restore, pick the backup of the stock firmware. A backup goes back
only onto the device it was taken from: the personal data is encrypted by the device to itself.

## When something goes wrong

- Every session writes a log to `logs/` (the installer names it when it ends), without serial numbers
  or your user name.
- After a problem the installer asks whether to send that log to BookedOS, so it can be fixed. It can show
  you the log first, and sends nothing unless you type y. You get a report number to mention on GitHub.
  Sent logs are deleted after 90 days.
- A job that stops before it finishes never restarts the device; run the same job again.
- Only one device may be in EDL mode on the computer at a time. Every command checks that it
  still reaches the device the job started with; another one gets nothing.
- "this folder cannot be written to": copy the whole folder to your Desktop or Documents.
- "installer files are missing or damaged": download the folder again.

## Files

- `Start on Mac.command`, `Start on Windows.bat`, `start-on-linux.sh`: the starters for macOS, Windows, Linux.
- `backups/`, `logs/`: your backups and the installer's logs.
- `installer-files/`: everything below.
- `bookedos.py`: the installer. `wholedisk.py`: the whole-tablet backup and restore it uses
  (it also runs on its own: `python3 wholedisk.py backup <folder>`, `restore <folder>`).
- The device loader the EDL tool needs is not in the folder: on first start the installer fetches it (asking
  first) from B. Kerler's public loader collection at a fixed commit, keeps it in `.tools/` only if its SHA-256
  matches, or uses a copy with that SHA-256 put in this folder.
- `payload/bookedos-image/`: BookedOS 1.0.1, compressed, with its manifest (hashes, and the
  firmware and slot it needs). LineageOS (lineageos.org) is free software under the Apache 2.0
  licence and others; the notices travel inside the system (Settings > About > Legal).
- `payload/runtime/`: the EDL tool by B. Kerler (github.com/bkerler/edl, GPL-3.0, unmodified),
  pyusb, pyserial, docopt and colorama, libusb for macOS, and their licences in `licenses/`.
- `payload/python/`: Python 3.12 for Apple silicon and Intel Macs (Python Software Foundation
  licence).
- `payload/payload.sha256`: every file above with its checksum.
- `backups/`: one folder per backup, each with a `manifest.json` that records every part's
  size, checksums, how it was checked, and which device it came from.
- `logs/`: one log per session.
- `tests/`: the installer's own tests (`python3 -m unittest discover -s tests`).
