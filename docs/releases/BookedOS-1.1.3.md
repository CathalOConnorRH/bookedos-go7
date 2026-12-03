# BookedOS 1.1.3 for the Boox Go 7

Build 2026120204, LineageOS 24 base (Android 17), no Google. Installer 3.4. Released 2026-12-02.

Kit: `go7-bookedos-1.1.3-installer.zip`, 1,188,677,130 bytes,
sha256 `27a0adfebfadc757d9fbf710f3c79308b9cec3427c41ebbb5451b3830d408ef9`.

## Which tablets

The same as 1.1.2: the 3.4 installer installs over **Boox firmware 4.3.1** and over BookedOS. Tablets on **Boox
firmware 4.2** use the 1.0.1 kit (installer 3.3).

## Fixed

- The first side-button press after touching the screen now turns the page in Clock (1.2.3), Files (0.1.3) and Weather
  (1.1.6), as it already did in Feeds. Before, Android spent that press moving focus to a button and the page stayed.
- In Clock, the first side-button press on a ringing alarm or timer now snoozes or stops it even right after a touch.

Everything else is as in [BookedOS 1.1.2](BookedOS-1.1.2.md).

## Known issue

Its installer (3.4) stops at "the flashing connection could not be opened (NoBackendError: No backend available)" on a
computer with no USB library of its own; nothing is written to the tablet. Fixed in BookedOS 1.1.4 (installer 3.5).
