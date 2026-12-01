# BookedOS 17.2.0 for the Boox Go 7: the official image

The owner, 2026-11-14: "I think were in a good position to call this the official version. please put the full image together,
fully compiled, with ALL of the work we've done. miss nothing."

## The image

| | |
|---|---|
| File | [BookedOS-17.2.0-Go7-system.img](downloads/gsi/release/BookedOS-17.2.0/BookedOS-17.2.0-Go7-system.img), in [downloads/gsi/release/BookedOS-17.2.0](downloads/gsi/release/BookedOS-17.2.0) |
| SHA-256 | `0e87a552da5ce0c3372a943bb88119aabebb4ed96253965e67295c2e14214a96` |
| Size | 4,613,734,400 bytes (4400 MiB ext4 system image) |
| Version | 17.2.0, build 2026111440, base a17-20261114-2005 (Android 17 QPR2, CP4A) |
| Recipe | scripts/gsi/patch-aosp17.py over downloads/gsi/m5/cp4a-assembled.img, inputs pinned in downloads/gsi/cp4a-inputs-20261114 |
| Build log | build.log beside the image |
| Git | tag bookedos-17.2.0 |

It is the system image only. Vendor, kernel, boot and DTBO stay Onyx's stock ones. Installing it is the same route as
every QPR2 image (docs/A17-QPR2-PROGRESS.md); it was built, not flashed.

## Everything on the device is in it

- **Every system file compared, not a sample:** all 3,424 files under /system and /waveform, image against the Go 7, by
  SHA-256: 3,420 identical. The four that differ are expected:
  - build.prop: the build id;
  - version.json: 17.2.0;
  - config.xml: the image enables the setup overlay statically (the device had it enabled by hand);
  - an empty SettingsGoogle.apk.prof leftover the device has and the image does not need.
- **The settings that live on /data, now carried by the image** (new in this release; before, a fresh flash lost them):
  - **The engine override.** /system/etc/booxos/epd.override is now the Go 7's own: 20 engine keys tuned since 10-07 were
    missing from it (dark system pages, dark greys, light clean, the pen-up settle and hover, flings, typing, the
    coordinator off, and more). The diagnostic send log is left out. booxboot.sh seeds it when /data has none.
  - **The display settings.** New /system/etc/booxos/epd.conf.default is the Go 7's tuned E-Ink Settings file: pen tiles
    112 and the worker thread, settle 100 ms, the adaptive engine, sleep after 15 min, the stock lock page, the
    Recommended preset, and more. A fresh flash would otherwise have run the daemon's older defaults (pen tiles 24, no
    worker, settle 180). booxboot.sh seeds the daemon's fallback file from it, and E-Ink Settings starts from it when it
    has no file of its own.
- **Compiled:** booxtheme.sh compiles every app BookedOS ships or patches with the speed filter once per build, after
  the first boot, in its own session:
  - E-Ink Settings, Clock, Reader, Notes, Keyboard and Updater;
  - the patched Pixel launcher, SystemUI and Settings.
  Tested over a restart: one run, all nine at status=speed, marker written, lock cleaned. Before this, apps installed in
  the image stayed unoptimised until Android's idle maintenance reached them.
- **Up to date:** every app was rebuilt from today's source or is unchanged since its pin; the keyboard changed only in
  comments. The daemon is today's 2518ef40b3ca.

## Not in it, on purpose

Nothing from /data:
- the apps you installed yourself (Brave, Kindle, Spotify, Bitwarden, Keep and the rest);
- your Google accounts and sign-ins;
- your notes and books;
- your history.

The default display settings also leave out every per-app rule for those apps, so their rules (buttons, modes, light,
presets) stay yours. A fresh flash starts in Dark theme (once) and you sign in yourself.

## What it carries since the 17.1.13 baseline (2026-11-14)

- **E-Ink Settings:** redesigned (design round 2, "Direct settings"). The Quick Panel has the rotation drawings back, and
  its Close button is gone.
- **Reader:**
  - Libby footnotes open over the page, and the menu's X closes the menu.
  - Dark-page cleans for the menu, shelf, returns and covers, with fewer flashes back to the shelf.
  - EPUB opens show the saved page in about 0.45 s.
  - Reading mode: location off, browsers Restricted and the Battery Saver trial while a book is open.
- **Notes:**
  - First mark about 9 ms, with mask-first ink and a predicted tail.
  - Dark notes, and the pause clean flashes in both palettes.
  - Delete, undo and the lasso lift clean at once with the app's own picture.
  - The refined icon set and the dotted lasso.
- **Home screen:** Booked apps in the dock show their logo without a box.
- **Display daemon:** the dark clean with app pictures, retry on refusal, the lasso fixes (app_live, dc_over_fast) and the
  measured driver facts (CAPABILITIES.md).

Full history: `git log a17-qpr2-baseline-17.1.13..bookedos-17.2.0`.
