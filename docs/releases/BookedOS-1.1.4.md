# BookedOS 1.1.4 for the Boox Go 7

Build 2026120205, LineageOS 24 base (Android 17), no Google. Installer 3.6 (kit rebuilt 2026-12-03; the first 1.1.4 kit had installer 3.5). Released 2026-12-02.

Kit: `go7-bookedos-1.1.4-installer.zip`, 1,188,685,921 bytes,
sha256 `5ca37ee010091207e336da08d08e59dc12cc7b3ffc2fd7f49ea4b130d4fa81ad` (ota.bookedos.dev/installer/go7/1.1.4/3.6/).
The same image as the first 1.1.4 kit (1,188,679,993 bytes, sha256 `86999bacb5103e2a...`, installer 3.5, at
ota.bookedos.dev/installer/go7/1.1.4/3.5/).

## Which tablets

The installer installs over **Boox firmware 4.3.1** and over BookedOS. Tablets on **Boox firmware 4.2** use the
1.0.1 kit (installer 3.3).

## Fixed

- Installer 3.5: installing no longer stops at "the flashing connection could not be opened (NoBackendError: No
  backend available)" on a Mac (or Windows PC) with no USB library of its own. The install now uses the libusb in its
  own folder, as the installer's device checks already did. The flashing tool's notices about optional modules it does
  not need (Capstone, Keystone, Cryptodome) are no longer shown.
- The home wallpaper's robot turns once when you wake the tablet and after a restart, not every time you go home
  (E-Ink Settings 0.1.12).

- Installer 3.6, from a review of every place the installer opens USB:
  - Windows on ARM (Snapdragon laptops, Windows on a Mac) starts the x64 Python in the folder: the USB library is x64
    only, so the ARM one could never load it.
  - When the USB library does not load, the installer says why (the loader's own words, the computer's architecture)
    and asks for a fresh download only when a file is really missing.
  - A failed USB setup inside the installer stops at the start with its reason, instead of a vaguer error later.
  - A USB check that hangs is a message, not a crash.
  - When another program holds the device's flashing connection, the error says so.
  - A device that refuses its serial number no longer stops the connection.
  - Windows: when Device Manager lists the device but the USB library does not, the driver steps (Zadig, in the
    folder) appear instead of the cable steps.
  - Linux: declining the USB rule no longer stops a computer that already has access, a commented-out rule no longer
    counts, the rule is offered again when the device is refused, and a folder name with an apostrophe works.

Everything else is as in [BookedOS 1.1.3](BookedOS-1.1.3.md).
