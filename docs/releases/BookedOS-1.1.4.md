# BookedOS 1.1.4 for the Boox Go 7

Build 2026120205, LineageOS 24 base (Android 17), no Google. Installer 3.5. Released 2026-12-02.

Kit: `go7-bookedos-1.1.4-installer.zip`, 1,188,679,993 bytes,
sha256 `86999bacb5103e2ad1f4e1cadc28d877f7b12e87fe6d8e83213302fc8c219f5b` (ota.bookedos.dev/installer/go7/1.1.4/3.5/).

## Which tablets

The 3.5 installer installs over **Boox firmware 4.3.1** and over BookedOS. Tablets on **Boox firmware 4.2** use the
1.0.1 kit (installer 3.3).

## Fixed

- Installer 3.5: installing no longer stops at "the flashing connection could not be opened (NoBackendError: No
  backend available)" on a Mac (or Windows PC) with no USB library of its own. The install now uses the libusb in its
  own folder, as the installer's device checks already did. The flashing tool's notices about optional modules it does
  not need (Capstone, Keystone, Cryptodome) are no longer shown.
- The home wallpaper's robot turns once when you wake the tablet and after a restart, not every time you go home
  (E-Ink Settings 0.1.12).

Everything else is as in [BookedOS 1.1.3](BookedOS-1.1.3.md).
