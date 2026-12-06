# BookedOS 1.1.7 for the Boox Go 7

Build 2026120402, LineageOS 24 base (Android 17), no Google. Installer 3.15. Built 2026-12-05.

Kit: `go7-bookedos-1.1.7-installer.zip`, 1,188,712,783 bytes,
sha256 `3d9589f48281d12ba2617284f217dd4888ef14ed3f9e40478f0db0e6b157cef4` (ota.bookedos.dev/installer/go7/1.1.7/3.15/).

## Which devices

The installer installs over **Boox firmware 4.3.1**, from either system slot, and over BookedOS, on a Go 7 with an
unlocked bootloader.

## Fixed

- Installer 3.15:
  - When you send a log, you can also leave an email address to hear back about a fix.
- Installer 3.14:
  - If the device drops off USB after BookedOS was written, or during a Restore, the installer now lists what to do, and
    no menu choice restarts a device that is only partly written. Restore can be run again as often as needed.
  - Restore of a backup made by an older installer works again (it stopped with "the device did not say which unit it
    is"), also for a device that ran from its second system slot.
  - Restore no longer restarts a device while a waiting recovery command could still be in place.
  - When you send a log, the installer asks for your GitHub or Reddit username, so you can be reached with a fix.
- Installer 3.11:
  - A Go 7 on Boox firmware 4.3.1 is no longer turned away with "this Boox firmware has not been qualified". The installer
    used to compare every firmware part with one reference device, including parts that differ between factory batches.
    It now checks exactly what Boox's 4.3.1 update contains, against Boox's own signatures.
  - When the installer does turn a device away, it says why: which Boox version the device runs, which file differs, or
    what is waiting to finish.
  - The wipe no longer stops on a storage chip that erases only part of the data or keeps it readable. The installer
    overwrites the data instead.
  - Less free space is needed before the device is connected (3 GB; the real need is measured after that).
- Installer 3.10:
  - The installer no longer asks for 59 GB of free space. It measures what your device's backup needs, usually 5 to 10 GB.
- Installer 3.9:
  - Windows: the backup no longer stops with "Bad file descriptor".
  - Wiping the personal data no longer fails on devices that take longer to answer. If the device refuses the quick wipe,
    the installer overwrites the data instead.
  - If an install stops partway, the device goes back into EDL mode, so Restore can connect and put everything back.
  - The computer stays awake during the whole install.
  - Installing works on a device that already runs BookedOS.
  - The log now includes the details needed to find a problem: the computer, the drive, the USB connection and the
    device's state. Serial numbers and user names are left out.
  - After a problem, the installer asks whether to send its log to BookedOS. It can show the log first, and sends nothing
    unless you type y.
- The check code shows on the first setup screen only. It no longer stays in the notifications.
- Files opens APKs: Android asks once whether Files may install apps.
- Taps at the very top of the screen reach the app, so KOReader's menu opens there too.
- Manual refresh only: no automatic full refreshes, except after waking.
- Fewer full refreshes in KOReader: it starts with the Page by page refresh style.
- Pages turned with the buttons show right away in KOReader and other reading apps.

Everything else is as in [BookedOS 1.1.6](BookedOS-1.1.6.md).
