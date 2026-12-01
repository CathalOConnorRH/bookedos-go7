# BookedReader

An e-book and document reader for the Boox Go 7 (monochrome E-Ink, Android 17 GSI). White paper, black ink,
one page per screen, nothing animated. Same visual language as BookedNotes and the E-Ink Settings app; the
wordmark uses the boot logo's lettering (Montserrat, bundled). The network is used for one thing only: OPDS
catalogs you add yourself.

## Install the built APK

`dist/reader-2026-10-02a.apk` (arm64, debug-signed, not debuggable, 13.5 MB):

```bash
cd apps/reader && adb install -r dist/reader-2026-10-02a.apk && adb shell cmd package compile -m speed -f com.bookedos.reader
```

Then open BookedReader and tap Add books (beside the search field). Under Local, File picks one book or several,
and Folder takes every book in a folder and the folders inside it, including a microSD card; a folder can be
checked for new books each time the app opens (its switch, when it is picked; Stop, under Local, lets it be).
Libby and Web Catalog are the other two ways in. Other apps' "open with" also lands here for PDF, EPUB, MOBI,
FB2, CBZ, TXT and HTML. Android does not hand out the Download folder itself, or the top of the storage,
as a folder: pick a folder inside them.

## Catalogs (OPDS)

The globe button on the library (or Settings, Catalogs) lists the catalogs you have added. "Add Project
Gutenberg" is one tap; any other server takes a name, an address and, if it asks, a username and password.
Calibre's content server is `http://<your Mac>:8080/opds` by default. Browse folders, search where the
catalog supports it, and tap the download button on a book: it lands in the library like any other import,
with an Open button when it is done. Only formats the reader opens are offered. Plain HTTP is allowed because
home Calibre servers use it; nothing is fetched until you open a catalog.

## Build

Requirements (the same set as apps/inknotes): Android Studio's JBR 17+, Android SDK with platform 36 and
build-tools 36.1.0, Gradle wrapper 8.14.3 (bundled), network access to Google's Maven repository and Maven
Central. No document engine library is downloaded: the engine is the app's own code.

```bash
cd apps/reader && JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew assembleDebug
```

The APK lands at `app/build/outputs/apk/debug/app-debug.apk` (it has no native library: the engine is Kotlin
code). Install with:

```bash
cd apps/reader && adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Unit tests (on the host; the screens run under Robolectric, the engine's parsers on the plain JVM; PROGRESS.md's last
entry gives the count):

```bash
cd apps/reader && JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew testDebugUnitTest
```

Scripted import for testing (debug builds only): files copied into the app's `files/inbox` are imported on the
next launch of the library, one log line each under the `Reader` tag:

```bash
adb shell "cat /sdcard/Download/book.epub | run-as com.bookedos.reader sh -c 'cat > files/inbox/book.epub'" && adb shell am start -n com.bookedos.reader/.ui.LibraryActivity
```

## Using it

- Tap the right two thirds of the page or press volume down to go forward, the left third or volume up to go
  back, swipe either way, or tap the middle for the menu: Contents, Bookmarks, Search, Text, Notes, More.
- Long-press a word to select it, drag to extend, then Highlight, Note or Define. Notes lists them and exports
  them as Markdown.
- Text: size, family, bold, line spacing, margins, alignment, publisher styles; per book, or "Use for all books".
- PDF: View sheet for whole page, width, zoom (drag to move), crop white margins.
- Settings (gear on the library): defaults, clean-every-N pages, progress line, volume keys, dictionary folder
  (StarDict), export.
- Lists (the shelf, catalogs, Libby, Settings, Add books, the sheets): a flick moves one page, a slow drag stays
  where it is let go, and each scroll ends in one clean of the list's box; nothing glides or bounces.

## Layout

- `engine/`: the reader's own document engine. `engine/Book.kt` is the interface the rest of the app uses (layout,
  render, text, search, outline, links, positions), and its `Book.open` is the one way to open a file. Reflowable
  formats (EPUB, MOBI/AZW3, FB2, HTML, TXT) go through the app's own parsers (`engine/epub`, `engine/mobi`,
  `engine/fb2`, `engine/html`, with the stylesheet rules in `engine/css`) into the model in `engine/model`, and
  are laid out by `engine/layout` (`Paginator`, `ReflowBook`) on Android's text layout. Fixed formats are in
  `engine/fixed`: PDF pages through Android's PdfRenderer, CBZ, and pictures (JPG, PNG).
- `data/`: SQLite store (`Db`), preferences and typography (`Prefs`), import (`Importer`), OPDS client (`Opds`).
- `ui/`: `LibraryActivity` (shelf), `ReaderActivity` (page, menus, selection, search), `CatalogActivity` (OPDS),
  `SettingsActivity`, `PageView`, `Design` (the component set both apps share), `InkScroll` (every list's scroll).
- `epd/`: the bridge daemon channel shared with Ink Notes; falls back to plain Android when absent.
- `dict/`: StarDict lookup.

See FORMATS.md for what opens and what was tested, PROGRESS.md for state, engine workarounds, measurements and
limitations, NOTICE.md for licenses (the bundled fonts and the libraries in the build; no third-party document
engine is included).
