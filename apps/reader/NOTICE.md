# Notices and licenses

## This app

BookedReader (com.bookedos.reader) renders documents with its own engine (the app's engine/ packages: our own
parsers for EPUB, MOBI/AZW3, FB2 and HTML, and a paginator on Android's text layout; PDF pages through Android's own
PdfRenderer). No third-party document engine is included. The notices below are for the fonts, the artwork and the
libraries the app ships.

## Montserrat (the wordmark)

Copyright 2024 The Montserrat Project Authors (https://github.com/JulietaUla/Montserrat). SIL Open Font
License 1.1; the full license text ships in the APK at `assets/fonts/Montserrat-OFL.txt`. Used only for the
"BookedReader" wordmark, which follows the lettering of the device's boot logo.

## Apache Commons

Commons Compress, and the Commons IO, Commons Lang and Commons Codec libraries it brings with it (The Apache Software
Foundation): Apache License 2.0. Used to unpack downloaded dictionaries (bzip2 + tar). Their NOTICE files and the licence text ship
in the APK at `assets/licenses/` (NOTICE-apache-commons.txt, LICENSE-Apache-2.0.txt), with a plain list of every
licence in the app at `assets/licenses/licences.txt`.

## Dictionaries the app offers

Downloaded on request from download.huzheng.org (the StarDict project's mirror). Each set keeps its own
license: GCIDE (GNU GPL), Webster's 1913, Moby Thesaurus, Easton's and the Devil's Dictionary (public domain),
WordNet 3.0 (Princeton WordNet license), FOLDOC (GFDL), the Jargon File (public domain). Nothing is bundled
in the APK.

## Fonts

A book that names no font is drawn in the device's own serif face, and the Serif, Sans and Mono choices are the
device's own faces as well. They are part of Android on the device and are not shipped in the APK.

Bundled reading fonts (app/src/main/assets/fonts/reading, offered under Settings > Default font and the Text panel;
each under the SIL Open Font License 1.1, the licence text beside the files as OFL-<family>.txt): Literata (Google,
TypeTogether), Source Serif 4 (Adobe), Merriweather (Sorkin Type), Atkinson Hyperlegible (Braille Institute).
Merriweather and Source Serif 4 are the upstream static releases, unmodified (since 2026-11-19; pinned by SHA-256 in
tools/reader/reading_fonts.py): Merriweather 2.100 from github.com/SorkinType/Merriweather (commit 6e3263d6) with its
OFL.txt, Source Serif 4.005 from Adobe's 4.005R release (github.com/adobe-fonts/source-serif) with its LICENSE.md;
Adobe's -It and -BoldIt files carry the app's -Italic and -BoldItalic names, their bytes unchanged. Literata and
Atkinson Hyperlegible are the upstream variable fonts instanced to Regular, Bold, Italic and Bold Italic and subset
to the Latin ranges (fontTools, 2026-09-26), nothing else altered. The Montserrat wordmark fonts above are the
app's other fonts.

## AndroidX

androidx.core, androidx.appcompat, androidx.documentfile, and the AndroidX libraries those bring with them (activity,
fragment, lifecycle, collection, emoji2, startup, profileinstaller and the rest): Apache License 2.0 (The Android Open
Source Project). With them comes Guava's ListenableFuture interface (Google) and the JSpecify annotations: Apache
License 2.0.

## Kotlin

The Kotlin standard library, the JetBrains annotations, and kotlinx-coroutines, which the app does not use itself but
AndroidX's lifecycle library brings with it: Apache License 2.0 (JetBrains).

## Reference projects

The projects below were read for ideas and for how Libby's services behave, and nothing of them is included in this
app. docs/provenance.md says which were compared with the app's code and how (none of their code was found in it),
which have not been compared yet, and where each protocol fact the app keeps (an address, a header, a field name, a
value Libby's servers check) was learned.

- KOReader (AGPL v3), Readest (AGPL v3) and Librera Reader (GPL v3): ideas only, from reading how they paginate, lay
  out settings and handle e-ink panels.
- libby-archiver (JavaGT, MIT): how Libby's catalog, holds, loans and lending periods are called, how a link is
  finished and how a loan is opened.
- libby-dashboard.koplugin (jadehawk, no licence): how a reader links to Libby and shows loans and holds. The Libby
  plugin is inspired by it; none of its code is used.
- odmpy (ping, GPL v3) and libby-calibre-plugin (ping, GPL v3): the older request and answer shapes of Libby's
  services, the catalog search and the open call. Compared with the app's code on 2026-09-26 (docs/provenance.md).
- libbydl (notmarek) and libbydl_fixed (Stryfe-Delivery): an issue on Libby's reversed setup-code direction.
  kLibby (cyberchicken1231, MIT): the older account host. libbydl and libbydl_fixed carry no licence. All three were
  compared with the app's code on 2026-09-26 (docs/provenance.md).
- GreatReads (bmbell23), issues #202 and #296 only: how long a Libby identity lasts, and Libby's "whoa".
- acsm.koplugin (MIT): its README, read to be sure the app needs none of what it does. The app has no ACSM or Adobe
  DRM code.
- Libby's own web reader (OverDrive): loaded from Libby's servers at run time in the Libby window, where the app's own
  script (assets/libby_skin.js) calls its page objects. It is called, never copied: none of its code is in the app.
