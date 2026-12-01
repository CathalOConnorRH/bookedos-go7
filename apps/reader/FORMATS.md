# Format and feature matrix

Tested on the Boox Go 7 (Android 17 GSI, 1264 x 1680 panel) with the files in `testdocs/`: first on 2026-09-20, on
the previous engine, again on 2026-09-27 on the reader's own engine for EPUB, MOBI, AZW3, FB2, PDF and CBZ, and on
2026-10-01 every sample format (those six, and DOCX, HTML, TXT and a PNG picture) was opened on the device in a test
copy of the build that is not debuggable. The host tests open each of them too (`engine/EngineOpenTest.kt`,
`engine/fixed/ImageBookTest.kt`). Status words:
**tested** (imported through the picker or the debug inbox, opened, paginated, position restored on this device with
the named file), **pages** (the pages are shown, turned and zoomed; their text is not read yet), **engine** (the
reader's own engine opens it; no representative file tried here), **conversion** (not supported by the engine; convert
first), **unsupported**, **blocked** (would need a second engine this machine cannot build).

| Format | Status | Notes |
|---|---|---|
| EPUB 2 / 3 | tested | `alice.epub` (Gutenberg, NCX contents), `pride.epub` (24 MB, images, NAV contents). Reflowed by the reader's own layout: the book's CSS through our cascade when Publisher's styles is on, the reader's face, size, spacing, margins and alignment always. |
| PDF (text) | pages | `attention.pdf` (15 pages). Pages through Android's own PdfRenderer: fit page, fit width, zoom with drag, crop to the content box. Text search, selection, links and contents are phase 2 (a text layer of our own); until then a PDF reads like a scanned one. |
| PDF (scanned) | engine | Renders as images. No text, so no search or selection. No OCR. |
| TXT | tested | `alice.txt`. Converted at import into HTML paragraphs (blank line = paragraph). |
| HTML / XHTML | tested | `alice.html`. Single files only; images referenced next to the file are not copied. |
| FB2 | tested | `alice.fb2` (.fb2, not .fb2.zip). Sections, titles, epigraphs, poems, images from the file's binaries. |
| MOBI / PRC | tested | `alice.mobi`. Unencrypted only (a DRM file says so). Title and author from the file's own record. Contents from its index. |
| AZW3 / KF8 | tested | `alice.azw3`: the whole book, with its contents (the previous engine opened it as one empty page). Unencrypted only. |
| CBZ | tested | `pages.cbz` (3 pages). Fixed pages in natural order, fit page by default. |
| XPS / OXPS | unsupported | The previous engine's alone; not opened any more. |
| JPG, PNG | engine | One page. |
| SVG | unsupported | The previous engine's alone; not opened any more. |
| CBR | unsupported | The reader's engine reads zip archives (CBZ), not RAR; extract or convert to CBZ. |
| DjVu | blocked | Not in the reader's engine, and Android has no DjVu decoder. Would need djvulibre built with an NDK this machine does not have. |
| DOC / DOCX / RTF | conversion | `alice.docx` is refused at import ("format .docx is not supported"). Convert to EPUB or PDF with Calibre or LibreOffice. |
| Malformed files | tested | `broken.epub` (truncated zip) and `notabook.pdf` (text with a .pdf name) are refused at import with the engine's reason; nothing lands on the shelf and the process stays up. |
| DRM of any kind | unsupported | |

## Features

| Feature | Status |
|---|---|
| Library grid, search by title or author, sort, collections, continue reading, progress | tested |
| Import: document picker (multiple files, tested with 12 at once), a whole folder including microSD through the storage framework, open-with from other apps | picker and open-with tested; folder import built, not tried with a card |
| Position restore (layout-independent token for reflowable books, page for fixed) | tested: restart and rotation both return to the same page |
| Table of contents, bookmarks, in-book search with previous and next | tested; a table that lists numbered chapters and stops short (a converter's half table) is completed from the chapter names in the text |
| Highlights and notes (long-press a word, drag to extend), export as Markdown | tested; a reflowable highlight is re-found by its text plus surrounding context after a font or margin change |
| Dictionary: StarDict folder offline, else hands the word to a dictionary app | code path present; no StarDict folder on the device, so only the hand-off was exercised |
| Typography per book and as the default: size 8 to 20 pt, family (book's own, serif, sans, mono), bold, line spacing, margins, alignment, publisher styles on/off | tested (size step verified: relayout keeps the reading position) |
| PDF: fit page, fit width, zoom in/out with drag, crop white margins | tested |
| Page turns: tap zones, swipe, volume keys, page and d-pad keys | tap, swipe, volume keys tested |
| Rotation | tested: the activity recreates and restores the position |
| E-ink: one quality update per page through the bridge daemon, flash-clean every N pages (setting), plain Android fallback | daemon path tested (log shows the ring acknowledged); fallback path runs when the daemon socket is absent |
| OPDS catalogs: browse, paginate ("More"), search, download into the library, basic auth | tested against Project Gutenberg (two-level feeds, OpenSearch description) and a Calibre 8 content server on the Mac over plain HTTP (root, By Newest, download of an EPUB, open). Standard Ebooks needs a patron login (HTTP 401), which the app reports and supports through the catalog's username and password. |
