# BookedOS Android 17 for BOOX Go Color 7 Gen 1

This installer targets a Go Color 7 Gen 1 on BOOX build 9661, with an unlocked
bootloader and successful slot A. The build includes the Color 7 display bridge,
brightness and warmth controls, and the book-and-moon sleep artwork.

The stock install and recovery path were tested on a physical 64 GB Color 7
with the same Android 17 system components and boot image. This share build
removes the developer's ADB key and forced USB-debugging settings. The share
image was checked offline. It includes the diagnostic boot image and an
SELinux policy with a permissive domain for the display bridge.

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

Keep the stock backup to recover from an interrupted or failed install. In a
fresh EDL session, run:

```sh
python3 installer-files/bookedos.py --color7-restore backups/stock sm6225.bin
```

## Frontlight and sleep artwork

Android's brightness slider adjusts the cool frontlight. Use the **Front Light**
app for warmth. After unlocking once, a short press of the power button
shows the artwork before sleep. The next press wakes the tablet.

Keep `SHA256SUMS` with the extracted files so you can verify the payload.
