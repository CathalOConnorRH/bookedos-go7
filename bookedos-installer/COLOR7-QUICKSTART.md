# BookedOS Android 17 for BOOX Go Color 7 Gen 1

This installer targets a Go Color 7 Gen 1 on BOOX build 9661, with an unlocked
bootloader and successful slot A. The Android 17 build includes Google Play Store
and Play Services, the Color 7 display bridge, brightness and warmth controls,
automatic sleep artwork, BookedKeyboard, and the Wi-Fi and Network Stack fixes.

The development image was tested on a physical 64 GB Color 7. The share image
uses the same components and removes the developer's ADB key and forced USB
debugging. It was checked offline. The stock install and recovery path was
tested on the previous Android 17 release. The diagnostic boot image remains
the same, and the display bridge runs in a permissive SELinux domain.

## Install from stock

Extract the entire ZIP. Open a terminal in the extracted folder and use
Python 3.10 or later. These examples use `python3`. On Windows use
`py -3` and an EDL USB driver compatible with libusb. On Linux, install
the system libusb runtime and give your user access to Qualcomm EDL
(USB ID `05c6:9008`). A udev rule is included in `installer-files/payload`.

Obtain the qualified Color 7 Firehose programmer separately and save it as
`sm6225.bin` in the extracted folder. The installer checks its SHA-256
against `f7799eb9e38177ff7c7776e472b11c0e54c46e0a984232e3705000719cf30bba`.
Use a data cable and enter fresh EDL. You may need an EDL cable.

**Copy your personal files off the device first. Install and stock restore
erase userdata.** The recovery backup below contains boot and system
partitions. Allow at least 9 GiB of free space for both backup copies.

```sh
python3 installer-files/bookedos.py --color7-backup backups/stock sm6225.bin
python3 installer-files/bookedos.py --color7-preflight backups/stock installer-files/payload/color7-image sm6225.bin
python3 installer-files/bookedos.py --color7-install backups/stock sm6225.bin installer-files/payload/bookedos-image
```

Backup leaves the tablet in EDL. At the install prompt, enter `INSTALL COLOR7`
after checking the device. If the loader refuses its erase command, the zero-write
fallback can take around 37 minutes on a 64 GB unit, plus verification time.
Keep the tablet connected until the installer verifies the writes and reboots.

## Upgrade an existing BookedOS Android 17 install

Use the original verified BOOX stock backup for this tablet and enter fresh EDL.
The upgrade checks the existing build and expands the Android system layout
inside `super` when needed. It preserves userdata.

```sh
python3 installer-files/bookedos.py --color7-upgrade backups/stock sm6225.bin
```

Confirm with `UPGRADE COLOR7` and leave the device connected through verification.

## Recover stock

Keep the stock backup to recover from an interrupted or failed install. In a
fresh EDL session, run:

```sh
python3 installer-files/bookedos.py --color7-restore backups/stock sm6225.bin
```

## Frontlight and sleep artwork

Android's brightness slider adjusts the cool frontlight. Use the **Front Light**
app for warmth. After unlocking once, the book-and-moon artwork appears when
the power button is pressed or the screen times out. The next press wakes the
tablet. Select Gesture navigation in Android Settings for edge Back and
swipe-up Home. Swipe down from the top edge to open Quick Settings.

Play Store opens to the Google sign-in screen. Google account sign-in and
app downloads were outside the hardware test.

Keep `SHA256SUMS` with the extracted files so you can verify the payload.
