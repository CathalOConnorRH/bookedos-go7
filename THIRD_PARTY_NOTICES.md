# Third-party notices

BookedOS includes or builds on the following works. Each keeps its own licence; the licence texts are in
`LICENSES/` and inside the app, kit or image that carries the work.

## Operating system base
- **Android Open Source Project** and **LineageOS**: Apache License 2.0 (and other licences listed in the image's
  Settings > About BookedOS Device > Legal information). The LineageOS browser (Jelly) is included with modified layouts.
- **resetprop** from Magisk: GNU GPL v3. Its source is published with each image release.
- **musl libc** (in the statically built display engine and boot guard): MIT.

## Apps
- **AndroidX, Kotlin, Material Components**: Apache License 2.0.
- **Apache Commons Compress** (Reader, with Commons IO, Lang and Codec): Apache License 2.0. NOTICE included in the
  app.
- **PP-OCRv6** handwriting model (Notes): Apache License 2.0, PaddlePaddle authors. NOTICE included in the app.
- **ONNX Runtime** (Notes): MIT, with its third-party notices included in the app.
- **AOSP LatinIME word list** (Keyboard): Apache License 2.0.
- **Tatoeba** sentences (Keyboard next words): CC BY 2.0 FR.
- **GeoNames** place names (Clock, Weather): CC BY 4.0.
- **OpenStreetMap** data via OpenFreeMap and OpenMapTiles (Weather map, fetched at run time): ODbL; map credit shown
  on the map.
- **Open-Meteo** forecasts (CC BY 4.0) and the **US National Weather Service** (public domain), fetched at run time.
- **European Central Bank** reference rates (Calculator), fetched at run time.
- **aircompressor** zstd decoder (System updates, adapted for Android): Apache License 2.0. NOTICE included in the
  app.

## Updates page (ota.bookedos.dev)
- **Tango** (`@yume-chan/adb` and its companion packages) for adb over WebUSB: MIT.

## Fonts
- **Montserrat, Literata, Source Serif 4, Merriweather, Atkinson Hyperlegible, Inter**: SIL Open Font License 1.1.

## Installer
- **edl** by Bjoern Kerler: GNU GPL v3 (source shipped with the installer).
- **Zadig** and **libwdi** by Pete Batard (Windows driver step): GNU GPL v3 and GNU LGPL v3; Zadig is shipped
  unchanged, its source is at https://github.com/pbatard/libwdi.
- **libusb**: GNU LGPL v2.1. **pyusb**, **pyserial**, **colorama**: BSD 3-Clause. **docopt**: MIT. **CPython** (the embeddable
  Python bundled for Windows): PSF License.
