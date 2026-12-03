# BookedOS 1.1.5 for the Boox Go 7

Build 2026120302, LineageOS 24 base (Android 17), no Google. Installer 3.6. Released 2026-12-03.

Kit: `go7-bookedos-1.1.5-installer.zip`, 1,188,688,461 bytes,
sha256 `a7c45e41f1f145583a4b4e1ff9867aa12e5e13b8509d2e0c2519dfe22a068ff5` (ota.bookedos.dev/installer/go7/1.1.5/3.6/).

## Which devices

The installer installs over **Boox firmware 4.3.1** and over BookedOS. Devices on **Boox firmware 4.2** use the 1.0.1
kit (installer 3.3).

## Fixed

- E-Ink Settings no longer stops at every restart (E-Ink Settings 0.1.14). In 1.1.4 the home wallpaper read its
  settings before Android had unlocked them, which crashed E-Ink Settings at each start and took the side pull-downs
  and the per-app display settings with it.
- Fewer full refreshes when switching apps: an ordinary switch from the system's own screens (Settings, the browser,
  home) gets one full refresh instead of a deep clean followed by a second one. On a test device, six switches went
  from 13 flashes to 9. The two passes stay for changes of about half the screen or more, and right after waking while
  the robot turns. Reader and Notes keep their cleans as they were.
- Installer 3.6:
  - Windows on ARM (Snapdragon laptops, Windows on a Mac) starts the x64 Python in the folder: the USB library is x64
    only, so the ARM one could never load it.
  - When the USB library does not load, the installer says why and asks for a fresh download only when a file is
    really missing.
  - A failed USB setup inside the installer stops at the start with its reason, instead of a vaguer error later.
  - A USB check that hangs is a message, not a crash.
  - When another program holds the device's flashing connection, the error says so.
  - A device that refuses its serial number no longer stops the connection.
  - Windows: when Device Manager lists the device but the USB library does not, the driver steps (Zadig, in the
    folder) appear instead of the cable steps.
  - Linux: declining the USB rule no longer stops a computer that already has access, a commented-out rule no longer
    counts, the rule is offered again when the device is refused, and a folder name with an apostrophe works.

## If you are on 1.1.4

Install 1.1.5 over it with this kit. Until then, choosing any picture as the wallpaper (not the BookedOS robot) stops
the crash after the next restart; then turn E-Ink Settings off and on again in Settings > Accessibility to bring back
the side pull-downs.

Everything else is as in [BookedOS 1.1.4](BookedOS-1.1.4.md).
