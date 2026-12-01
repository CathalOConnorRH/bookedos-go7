# Provenance: where BookedReader's code comes from

The owner, 2026-09-24: "do a sweep to ensure nothing is a code copied from anyone's GitHub and is rewritten so we are in
fact the source of everything worked on." And on 2026-09-26: "Do a sweep of the BookedNotes and BookedReader app to
ensure no code is copied directly we've utilized from githubs, and it's our own."

In short: the code is ours. Every source the research notes name as read is now compared with the whole app, not only
the Libby plugin: the Libby clients (libby-archiver, the koplugin, the calibre plugin, odmpy, libbydl, libbydl_fixed,
kLibby) and the e-readers whose ideas the rest of the app follows (KOReader, its Android launcher, Readest, Librera
Reader, the previous document engine's own Android viewer, and sdcv, the StarDict reader KOReader runs). What those projects taught about
Libby's services (addresses, header names and values, JSON field names, fixed values the service checks) is kept,
because Libby's servers expect exactly those, and the table near the end says where each was learned.

The first sweep, 2026-09-24, found five places in the Libby plugin that followed a reference too closely (P-1 to P-5)
and all five were rewritten that night. The second, 2026-09-26, compared 2,247 reference files with all of app/src and
found no code of anyone else's. It found two comments whose wording matches another project's comment closely
enough to reword (P-6, P-7, below); the code under both is ours. Both comments were reworded the same day, and the
sweep now lists nothing new: it exits 0.
The full report is reports/sweep-2026-09-26/prov-reader.md.

Since this record was written: on 2026-09-27 the document engine was replaced with our own code (the first row of the
table below), and the sweep was run again at each build to 2026-09-28 with nothing open (PROGRESS.md). It has not been
run on the code written from 2026-09-29 to 2026-10-01 (the status line settings, the automatic clean, the contents
completed from the text): the reference checkouts it reads were kept in a temporary folder that the system has since
emptied, and they have to be fetched again first. The tables and counts below are the 2026-09-26 run's.

## Each part of the app, and where it came from

| Part | Files | Where it came from | Compared with |
|---|---|---|---|
| The document engine | engine/Book.kt (the interface the app uses), engine/model, html, css, epub, mobi, fb2, fixed, layout | Ours since 2026-09-27, written from the public format descriptions (IDPF EPUB 2 and 3, W3C HTML and CSS, the MOBI and KF8 format as documented publicly, FB2's schema) on Android's own components: its text layout, its PdfRenderer and its picture decoder. No document engine library is linked. Until that day engine/Book.kt was a wrapper of ours on a third-party engine's public Java API, linked as a library under the AGPL; that library and the wrapper are gone (../../docs/specs/reader-engine-own-2026-09-27.md) | Swept with the rest of app/src against every reference on 2026-09-27 and at each build to 2026-09-28: nothing open, the overlaps being format vocabulary, platform calls, English phrases and test data, each in known.tsv. The wrapper it replaced was read side by side with mupdf-android-viewer's MuPDFCore.java on 2026-09-26, and shared only the API calls any app on that engine makes |
| Web catalogs | data/Opds.kt, ui/CatalogActivity.kt | Ours, from the OPDS 1.x and OpenSearch specs, on Android's XML pull parser | KOReader's OPDS plugin (opdsparser.lua, opdsbrowser.lua), side by side: KOReader flattens the feed with its own lexer and tables; ours reads it as it streams. Shared: the spec's words (acquisition rels, {searchTerms}, MIME types) |
| Importing books | data/Importer.kt, data/Chapters.kt, data/CoverTrim.kt, ui/AddBooksActivity.kt | Ours. The UTF-8 check follows the Unicode standard's table 3-7 | Readest, Librera, KOReader's file manager: shared only file suffixes and MIME types (one comment phrase, P-6, was reworded on 2026-09-26) |
| Covers | ui/CoverCache.kt | Ours. The sampling is the shape Android's inSampleSize forces (a power of two), with our own two-by-three rule | Readest's ReadingWidgetStore.kt shares the two platform lines every Android app writes to read a picture's size |
| Dictionaries | dict/DictZip.kt, dict/Dictionary.kt, dict/Format.kt, ui/DefinitionView.kt, ui/DictionariesActivity.kt | Ours, from the formats: RFC 1952 gzip and the dictzip header, StarDict's .ifo and .idx. The order StarDict sorts its index in (stardict_strcmp: ASCII letters folded, then the bytes) is a format fact, named in the comment; our byte loop is our own | sdcv (stardict_lib.cpp, dictziplib), KOReader's dictionary lookup, Readest's dictZip.ts and stardictReader.ts, side by side: the dictzip header is read field by field in every reader because the format fixes the order; the code around it (a positional file, one Inflater, the checks) is ours. The dictionaries offered are downloaded from the StarDict mirror, not bundled |
| The shelf, the reader, settings | ui/*.kt, data/Db.kt, data/Prefs.kt, data/StatusLayout.kt, data/ReadingTime.kt, data/Pages.kt | Ours. Design.kt draws its own icons on a 24-unit grid | KOReader's reader and file manager, Readest, Librera, mupdf-android-viewer: shared only Android's override signatures, layout parameters and everyday labels. The icons, against Feather, Lucide and Tabler (7,564 icons): only single strokes and the four-way arrow share their points with any of them (below) |
| E-ink | epd/*.kt, ui/PanelClean.kt, ui/InkScroll.kt, ui/ScreenCleans.kt, ui/Eink.kt | Ours. They speak our own daemon's protocol (tools/epdbridge) | KOReader's launcher's e-ink controllers (Onyx, Rockchip, Qualcomm) and Readest's EinkRefreshController.kt: those call the vendors' hidden View methods by reflection; ours sends to our daemon. Also the decompiled Onyx pen SDK and Bigme's framework (below): nothing shared but Android signatures |
| The Libby plugin | plugin/libby/*.kt, plugin/*.kt | Ours, inspired by libby-dashboard.koplugin (its header says so). The protocol facts are kept as Libby expects them (the table near the end) | All seven Libby references, side by side where the notes said to look (below) |
| Libby's reader skin | assets/libby_skin.js | Ours. It calls Libby's reader objects in Libby's own page at run time | theme.js, token by token (pass 4); Readest's and Librera's page scripts (only DOM calls every script makes) |
| Wordmark fonts | assets/fonts/Montserrat-*.ttf, Montserrat-OFL.txt | Montserrat, by the Montserrat Project Authors, SIL Open Font License 1.1, shipped with its licence text (NOTICE.md) | Their own name tables, read by pass 5: copyright, licence and designer lines, nothing else |
| Launcher icon | res/drawable-nodpi/ic_launcher_fg.png | The open-book mark from downloads/eink-logo.png, made by the owner on 2026-09-06 (its content credentials name the tool); the shipped PNG carries no text of anyone's | Pass 5 reads its text chunks: none |

## What was compared

| Reference | What it is | Licence | Compared |
|---|---|---|---|
| libby-archiver (JavaGT), commit 6c80297 | Node client for Libby's account and catalog | MIT | The whole repository (109 files: src, bin, test, perf, docs). Side by side on 2026-09-26: src/auth.mjs against LibbyApi's link and sign-in (ours links by Libby's setup code as a pointer; theirs bootstraps a primary chip and clones it; the one shared fact is that the identity is made again after a card is linked, which the facts table records), src/read.mjs (its page decoding; the app has none), src/openbook.mjs openKindFor against LibbyApi.openKind (the gateway's three words, book, audiobook, magazine) |
| libby-dashboard.koplugin (jadehawk) | KOReader plugin that shows Libby loans and holds | none (all rights reserved) | v0.2.8.1's seven files as before, and on 2026-09-26 every file of v0.2.6 (65: loan_model.lua, protected_epub.lua, adobe/, path_template.lua, account_backup.lua, refresh_watchdog.lua, network_action.lua, epub_metadata.lua, the updater, spec/), from the blackTieV2 mirror (commit 8b8b973), since github.com/jadehawk/libby-dashboard.koplugin no longer resolves. Side by side: loan_model.lua against LibbyJson.info, card and cover. They read the same Libby fields; the series (detailedSeries.seriesName, else series; readingOrder) is the same two-field fallback, which is the data's shape; the title, author and cover choices differ in order and code |
| libby-calibre-plugin (ping), commit 1d11577 | calibre plugin for Libby | GPL v3 | Every Python file and doc (41). Side by side: overdrive/client.py's LibraryMediaSearchParams.to_dict and library_medias against LibbyApi.search (the same query names, which are the catalog's; ours builds the query its own way, asks ebooks only and leaves the facets out); get_best_cover_url and extract_isbn against LibbyJson.cover and isbn (theirs sorts every cover by width and walks format lists; ours takes the 300-wide cover and prefers a DRM-free format's ISBN); libby/client.py open_loan and prepare_loan against LibbyApi.openLoan (the same call and the same web address with the pass after it, a protocol fact; ours adds the host check and the expiry); verify_card against signIn (ils, username, password: Libby's names); create_hold against placeHold (theirs sends an empty email address; ours sends what Libby's web app sends) |
| odmpy (ping), commit 40f9be2 | command-line Libby client | GPL v3 | Every Python file and doc (29). odmpy/libby.py's open_loan and prepare_loan are the calibre plugin's (same author); the borrow and return bodies are Libby's names |
| libbydl (notmarek), commit e67face; libbydl_fixed (Stryfe-Delivery), commit 9c7421d | Libby downloaders | none in the repositories | Every Python file and doc (17). Both carry DeDRM code (ineptepub and the rest); the app has no DRM code, and they share nothing with it but EPUB's XML namespaces |
| kLibby (cyberchicken1231), commit 10d382a | Python Libby client | MIT | Every Python file and doc (32): nothing shared but Libby's words and everyday labels |
| KOReader, commit 1c8724e | e-reader | AGPL v3 | The OPDS plugin, the reader's modules (paging, rolling, footer, highlight, dictionary, toc and the rest), the file manager, the dictionary lookup widget and lists, the document wrappers (71 files) |
| KOReader's Android launcher, commit e0c3c86 | the Android shell KOReader runs in, with its e-ink controllers | MIT | Every Kotlin and Java file (52) |
| Readest, commit 8d76d3f | e-reader | AGPL v3 | The app's src, tests left out (1,253 files), and its Android Kotlin (17) |
| Librera Reader, commit 8df8507 | e-reader | GPL v3 | Its own Java (525 files: com.foobnix, org.ebookdroid, com.artifex, org.librera, mobi.librera, org.emdev) |
| mupdf-android-viewer (Artifex), commit f2f7563 | the previous document engine's own Android viewer | AGPL v3 | Every Java file (15), and MuPDFCore.java side by side with engine/Book.kt as it was on 2026-09-26 (the wrapper, since replaced) |
| sdcv (Dushistov), commit f1cb017 | the StarDict console reader KOReader's lookup runs | GPL v2 | Its src (14 files), and stardict_lib.cpp's order and index search side by side with dict/Dictionary.kt |
| acsm.koplugin | KOReader plugin for Adobe loan files | MIT | README.md only (the app has no ACSM or Adobe DRM code to compare) |
| Libby's reader (Bifocal 9.1.0, OverDrive) | theme.js, the bundle Libby's reader page loads | OverDrive's | against app/src/main/assets/libby_skin.js |
| Feather (commit 3dc050d), Lucide (lucide-static 1.48.0), Tabler (@tabler/icons 3.48.0) | icon sets | MIT | Design.kt's 36 drawn icons, vertex by vertex, against 7,564 icons with outlines (a one-off check, 2026-09-26) |
| Decompiled vendor code: the Onyx pen SDK (downloads/onyx-sdk/decompiled/pen) and Bigme's Framework, XrzFrameworkServer and XrzSettings (~/Desktop/bigme_discovery/firmware/jadx) | 11,604 Java files | the vendors' | All of app/src, read only, by shared word runs of 7 or more and shared strings of 8 characters or more (a one-off check, 2026-09-26) |

Our side: all of app/src as it stands on 2026-09-26: 51 Kotlin files in main and libby_skin.js (about 18,600 lines),
43 test files, 104 source files counting the XML, plus the three font files, the font licence and the launcher picture.

### What the side-by-side reading found beyond the sweep

- The Libby plugin: nothing new. The calibre plugin and odmpy taught the catalog's query names, the open call and the
  sign-in's field names; ours is written differently in each place (listed in the table above). The koplugin's loan
  model reads the same Libby fields ours does, as any reader of that JSON must; where the choices overlap (the series
  fallback) it is two fields of Libby's data, not an expression.
- The rest of the app: nothing new. The closest code is the dictzip header, which Readest's reader and ours both read
  field by field because the format fixes the order; ours was checked line by line against Readest's dictZip.ts and is
  built differently (a positional file, one Inflater, bounds checks, a streaming search for the header's end).
- Icons: the four-way arrow (MOVE) has the same twelve points as Tabler's arrows-move, the natural way to draw one on a
  24-unit grid with 3-unit heads (Tabler's has a gap in the middle, ours does not); the close cross, the plus and the
  chevrons share their three or four points with some icon each, as any such stroke would. Every other icon shares at
  most 4 of its 5 points (80%) with any icon of the three sets, and then with an unrelated one (the bookmark with
  Tabler's brand-bumble): chance on a shared grid. Half of them share under half.
- The decompiled vendor code: the longest runs shared are Android signatures (onLayout's l, t, r, b; onKeyDown;
  Bitmap.createBitmap) and the strings are HTTP headers, MIME types and labels. None of Onyx's pen SDK is shared at all.

### Read, no code to compare

| Source | What it is | What was read, and for what |
|---|---|---|
| calibre plugin issue #25, odmpy issue #69 | issues, no code | the April 2024 missing_chip break |
| libbydl issue #8 | an issue, no code | Libby reversed which device shows the setup code |
| GreatReads (bmbell23), issues #202 and #296 | issues, no code | how long an identity lasts, a client version, a "whoa" on the clone |
| libcat (freeeve) | its overdrive ingest package's documentation (pkg.go.dev) | listed among the sources; no fact in the notes is credited to it |
| Libby's help (articles 6070, 6059, 6041), OverDrive's terms and developer pages | documentation, no code | Libby's menu path and linking steps; what the terms allow |

## Method

Text matching finds shared text; it cannot find a translation. So the sweep has two halves.

The scripted half, `docs/provenance/sweep.py`, five passes over all of app/src (code, tests, resources and assets):

1. **Literals.** Every quoted string of 4 or more characters in a reference file that is also a whole string in ours.
   This is what caught the check value's seed word, found only in the koplugin.
2. **Shingles.** Runs of 5 and of 6 words (code and comments alike, lowercased) that a reference file and one of ours
   share. Catches copied comments and copied lines, whatever the language. Import and package lines are left out
   (2026-09-26): they only name the platform's classes, and with the e-readers in they were thousands of overlaps.
3. **Identifiers.** Names of two words or more (fooBar, foo_bar), strings and comments left out, that a reference
   defines and our main code defines too. For a function defined in both, it also measures how much of our body's
   shape (4-token runs, names folded) its body shares. Since 2026-09-26 it reads Kotlin, Java, TypeScript, C and C++
   definitions as well as JavaScript, Lua and Python, each with its own comment syntax.
4. **The skin against Libby's reader.** Runs of 12 and of 8 tokens that libby_skin.js shares with theme.js, so no
   minified expression of Libby's reader is carried over.
5. **Markers.** Licence headers, copyright lines, "copied from" and the like, and links to anywhere but the services
   the app talks to and standard namespaces, anywhere in ours. Since 2026-09-26 also inside what ships beside the code:
   the fonts' name tables, the font licence and the pictures' text chunks.

`--runs N` also lists every run of N words or more that one of our files shares with a reference file, longest first.
It tells a stock phrase from a pasted passage: on 2026-09-26 the longest were 27 words of EPUB container XML in a test
fixture and 15 words of Android's onActivityResult signature; no English run in our comments longer than 7 words is
shared with anything.

Every overlap found is kept in `docs/provenance/known.tsv` with the reason it is not copied code, by kind: protocol,
libby-ui, standard, word, name, test-data, idiom, interface, and since 2026-09-26 platform (Android, Java or Kotlin
names, and until 2026-09-27 the previous engine's API names; an override's signature) and licensed (a third-party
asset's own notice, shipped under its licence).
A later run lists anything new for a person to read.

The reading half: the code most likely to follow a reference was read side by side with it, function by function (the
table above says what against what). That is how P-1 to P-5 were found on 2026-09-24, and on 2026-09-26 it confirmed
the sweep: nothing in the code follows a reference. There is no DRM decoding anywhere (no ADEPT, no eData, no
descrambling, no cfc1), and a search confirms it.

### Running it again

The references are not kept in this repo (the koplugin has no licence). Clone them (git clone --depth 1) into one
folder laid out as sweep.py's docstring says: `la/`, `ko/` and `ko26/`, `acsm/`, `bif/theme.js`, `py/`, `koreader/`,
`launcher/`, `readest/`, `librera/`, `mupdf/`, `sdcv/`. A folder that is not there is skipped. Then:

    cd apps/reader && python3 docs/provenance/sweep.py --refs /path/to/that/folder

It prints anything new and a summary, and exits 1 when something is new or still marked REVIEW. `--details` prints
every overlap with its reason; `--runs 9` lists the longest shared runs; `--write-known` adds the new ones to known.tsv
marked REVIEW, for a person to judge (and reword the code when it is copied). A REVIEW row is not a reviewed one: it is
listed as REVIEW, counted as new, and the sweep keeps exiting 1 until a person replaces REVIEW with one of the kinds and
a reason, or the rewrite takes the overlap away.

## Results

Run of 2026-09-26, all of app/src against 2,247 reference files (distinct overlaps per pass, by kind), after P-6 and
P-7 were reworded and the battery fixes of the same day were in (reports/sweep-2026-09-26/perf-reader.md; the new
code, engine/PageSlots.kt, plugin/libby/WebTimers.kt and BatteryTest.kt, was swept with the rest):

| Pass | Overlaps | Kinds |
|---|---|---|
| 1 literals | 569 | word 244, protocol 157, standard 149, test-data 15, idiom 3, platform 1 |
| 2 shingles of 6 words | 469 | platform 291, standard 75, idiom 56, word 27, protocol 14, libby-ui 4, test-data 2 |
| 2 shingles of 5 words | 976 | platform 469, word 170, idiom 171, standard 125, protocol 30, libby-ui 6, test-data 5 |
| 3 identifiers | 158 | name 99, platform 45, protocol 14 (body likeness 0% to 56%, the highest being empty lifecycle callbacks; onStart, onStop and onTrimMemory joined platform with the battery fixes of the same day) |
| 4 skin, 12 tokens | 2 | interface 2 (`BIF.objects.compass.place.toHash()`) |
| 4 skin, 8 tokens | 65 | interface 43, idiom 22 |
| 5 markers | 27 | licensed 20 (the Montserrat fonts and their licence), test-data 7 |
| **Still to review** | **0** | **(before the rewording: 8, the words of P-6 and P-7; their REVIEW rows are gone from known.tsv)** |

What the kinds mean: protocol, what Libby's services expect (field names, paths, values), and a public API's address
(Wiktionary's); standard, HTTP, MIME types, keywords and what a published format fixes (EPUB, OPDS, XHTML and CSS,
StarDict and dictzip, SQL, entity names); word, everyday words, labels and English phrases ("Borrow", "Try again",
"for the life of the process"); libby-ui, Libby's own words for its screens ("Menu, Copy To Another Device, Enter Setup
Code"); test-data, a test fixture shaped like Libby's answers, or a made-up value; name, a natural name whose code
differs (placeHold, toggleBookmark, coverFile); idiom, generic code any program has (a binary search's halving, HTML
escaping, an index loop); interface, a call on Libby's reader objects, made at run time in Libby's page; platform,
Android, Java or Kotlin names, and the previous engine's while the app wrapped it (onActivityResult's signature,
LayoutParams, Rect's x0..y1); licensed, a third-party asset's own notice.

The run of 2026-09-24, on the Libby references only, after the rewrites: literals 155, shingles of 6 words 13, of 5
words 25, identifiers 13, skin 2 and 65, markers 0, nothing new. Before the rewrites it found the 5 overlaps P-1 to P-5
took away.

## Found on 2026-09-26, and reworded the same day

The code is ours in both places; the comments' wording was close enough to another project's to change it, by the
standard P-1 to P-5 set. Both were reworded on 2026-09-26 (comment only, no code changed), and the sweep then exits 0.

- **P-6** data/Importer.kt:202, the comment on sweep(): "Temp copies left behind by a process that died mid-import"
  shares 7 words with Librera's DjvuRenderService.java:116 ("Copies left behind by a process that did not get to
  close its documents"). The code differs (ours keeps copies an import is writing). Now reads: "Temp files of an
  import that never finished (the app died partway, say a native engine crash) are removed; not one an import is
  writing now".
- **P-7** ui/ReaderActivity.kt:840: "a zoomed or fit-width page pans under the finger" shares 9 of 10 words with
  Readest's bookmarkPullGesture.ts:75 ("a zoomed or fit-width page scrolls under the finger instead"). The code under
  it is our pan. Now reads: "a page larger than the glass moves with the finger; it is drawn again once, when the
  finger lifts".
- Not code: NOTICE.md:38 says the app "ships no fonts of its own", but it ships Montserrat for the wordmark (NOTICE.md's
  own Montserrat section says so), and NOTICE.md:62 and :64 still said the calibre plugin, odmpy and kLibby were "not
  compared yet". Both corrected on 2026-09-26: the Fonts section names the Montserrat wordmark fonts, and the
  reference list says those projects were compared that day.

## Protocol facts kept, and where each was learned

These are kept exactly, since the service checks them. "Seen live" means this reader or our own research saw it
from Libby's servers. The last four rows are the formats and the public service the rest of the app keeps to, as their
specifications set them.

| Fact | Value | Learned from | Confirmed |
|---|---|---|---|
| Account host | https://sentry.libbyapp.com | the koplugin; GreatReads (2026) | every call since the 2026-09-23 link |
| Catalog host and client id | https://thunder.api.overdrive.com/v2, x-client-id=dewey | libby-calibre-plugin, libby-archiver | seen live 2026-09-23 (anonymous reads) |
| Identity call | POST /chip?c=d:22.0.3&s=0[&v=short chip] | the koplugin | the device linked 2026-09-23 |
| Client version | d:22.0.3 | the koplugin's value (libby-archiver saw 22.1.1 on Libby's page in 2026-09) | linked with it 2026-09-23 |
| Short chip id (v) | the token's chip.id before its first hyphen | the koplugin | renewals on the device |
| Check value | Accept-Language: going back from the token's end (or from the seed "cudlkahllcnsjxhbmddl" before there is one), the 5th and 6th lowercase letters | the koplugin (its chip_accept_language) | 2026-09-23: without it or with a wrong one a renewal stayed marked on probation (prbn), with it the mark cleared and the link went through (the seed itself rests on the koplugin and on that link working) |
| Linking steps | GET /chip/clone/code?code=&role=pointer, poll the same with the code, POST /chip/clone {blessing}, POST /chip again, GET /chip/sync | the koplugin | the device trace of 2026-09-23 |
| Lost identity | 403 "missing_chip": renew, try once more | the koplugin | the clone's 403 then 200 on 2026-09-23 |
| Setup code life | 60 s | Libby's own answer ("expiry", 60 s out) | seen live |
| Browser headers | Accept application/json; Origin https://libbyapp.com; Referer https://libbyapp.com/; Sec-Fetch-Dest empty; Sec-Fetch-Mode cors; Sec-Fetch-Site same-site; Cache-Control and Pragma no-cache (sent in this order) | the koplugin's list; each is a standard browser header with the value a libbyapp.com tab gives it | every call since 2026-09-23 (not yet checked against a capture of Libby's own page) |
| Service words | whoa, missing_chip, client_upgrade_required, synchronized, fulfilled | libby-archiver, the koplugin, GreatReads | missing_chip, synchronized and fulfilled seen live; whoa and client_upgrade_required as reported |
| Shelf fields | cards, loans, holds, summary; cardId, advantageKey, limits, counts, lendingPeriods, holdListPosition, estimatedWaitDays, renewableOn and the rest | libby-calibre-plugin and odmpy models, libby-archiver's key list | seen live 2026-09-23 (limits and counts from the owner's two cards) |
| Hold | POST /card/{c}/hold/{t} {days_to_suspend: 0}; DELETE to cancel | libby-archiver (as Libby's web app sends it) | not yet seen live |
| Borrow, renew, return | POST, PUT, DELETE /card/{c}/loan/{t}; body period, units, title_format (the kind), lucky_day 1 or 0 | odmpy, libby-archiver | not yet made live by this reader (the device checks stopped at the question) |
| lucky_day always sent | 1 or 0 | libby-archiver reports a 500 without it | not tried by us |
| reporting_context | {clientName: "Dewey", clientVersion: the client version without "d:", environment: "charlie"} | libby-archiver's capture of Libby's web app | not yet sent live; to cite our own capture after the first borrow |
| Lending periods | GET /card/{c}/loan/{t}/periods, {options: [[n, unit]], preference: [n, unit]}; the card's lendingPeriods per kind in the same shape | libby-archiver (a title's); the koplugin and libby-calibre-plugin (a card's) | a title's seen live 2026-09-23 (21 days) |
| Download | GET /card/{c}/loan/{t}/fulfill/{format}, fulfill.href (https) | the koplugin, odmpy | not yet used live |
| Open in Libby's reader | GET /open/{book, audiobook, magazine}/card/{c}/title/{t}, then urls.web with message | odmpy, libby-calibre-plugin | Life of Pi opened on the device 2026-09-23 |
| DRM-free format ids | ebook-epub-open, ebook-pdf-open; the web reader's ebook-overdrive | the koplugin, libby-archiver | seen live |
| Catalog search | /libraries/{key}/media with query, mediaTypes, format, showOnlyAvailable, sortBy, page, perPage, subject; links.next; includeFacets=false | libby-calibre-plugin; includeFacets=false and the list with no query found by us | seen live 2026-09-23 |
| Live availability | POST /libraries/{key}/media/availability {ids} answers {items}, one per id, the id as text, a null entry for a title not owned | libby-archiver | seen live 2026-09-23, and again 2026-09-24 (no reserveId, the order as asked) |
| Availability batch | 100 ids a call | libby-archiver reports 100 as the catalog's cap | 2026-09-24: 101 and 120 ids answered in one call at LAPL, so 100 is our batch size, not the catalog's limit |
| Libby's menu path | Menu, Copy To Another Device, Enter Setup Code | Libby's help (article 6070) and its app | the owner linked by it 2026-09-23 |
| Libby's reader objects | BIF.objects (compass, marksManager, searchManager, pincer, stencil, possession, commands), BIF.context, BIF.events | reading theme.js (our notes: bif api-notes) | called at run time in Libby's own page; nothing of theme.js is copied |
| Library search | GET locate.libbyapp.com/autocomplete/{words}: branches with systems (websiteId, name, fulfillmentId) | Libby's web app | seen live 2026-09-24 ("poudre", "front range") |
| Sign-in forms | GET /auth/forms/{websiteId}: forms (type, ilsName, displayName, local.username and local.password with enabled, key, label, pinHelpUrl), captcha.key | Libby's web app; odmpy and calibre name the call | seen live 2026-09-24 for 443, 114 and 110621 with a new anonymous session |
| Card sign-in | POST /auth/link/{websiteId} {ils, username, password, captcha}; captcha_required, communication_failure, upstream.userExplanation; mergedCardIds removed after | Libby's web app; odmpy and calibre (ils, username, password); libby-archiver (captcha_required, the identity made again) | not yet made live: the owner signs his own card in |
| Libby's check and library pages | /auth/captcha?key=&continuation=, /auth/link/{websiteId}?ils=&continuation=, back to libbyapp.com/interview/authenticate/card with captcha or continuation | Libby's web app | not yet seen live |
| Rename and remove a card | PUT /card/{c}?card_name=; DELETE /card/{c} | Libby's web app | not yet made live |
| Field names | card-number, pin, phone-last-4-digits and the rest, as Libby keys them | Libby's web app's string table (its labels are not used: the reader words them itself) | Front Range's forms, live |
| Wiktionary's definitions | GET https://en.wiktionary.org/api/rest_v1/page/definition/{word} | Wikimedia's published REST API | used by the online Define |
| OPDS | acquisition rels (http://opds-spec.org/acquisition...), atom+xml;profile=opds-catalog, OpenSearch's {searchTerms} | the OPDS 1.2 and OpenSearch 1.1 specs | Project Gutenberg's and Standard Ebooks' catalogs |
| StarDict's files | .ifo keys, .idx entries (a word, a zero byte, a 32-bit offset and size, big-endian), the index sorted by stardict_strcmp (ASCII letters folded, then the bytes) | StarDict's format documentation and sdcv's stardict_lib.cpp:59 (the order) | every lookup in the offered dictionaries |
| dictzip | gzip's FEXTRA "RA" field: version, chunk length, chunk count, each chunk's compressed size; chunks inflated on their own | the dictzip format (dictd's dictzip manual), RFC 1952 | GCIDE's header on the device: 2,747 chunks of 58,315 bytes |

## What was rewritten on 2026-09-24

All in app/src/main/java/com/bookedos/reader/plugin/libby/, with the tests updated or added in LibbyTest.kt and
LibbyTabTest.kt.

- **P-1, the wait and the hold line** (LibbyPlugin.kt, LibbyText.wait, holdStatus, holdPlaced, place, ordinal). The
  old wait rule gave the koplugin's answer for every number of days (cut at 14 and 60, rounded to the nearest week
  and month). Ours now: days under three weeks, weeks under three months, months after, each rounded up, so the
  wait said is never shorter than Libby's estimate and less than a third longer (a test checks both for every wait
  from 1 to 400 days). 63 days now reads "about 9 weeks", 90 "about 13 weeks", 92 "about 4 months". The hold line is
  built in our own way and worded in our own terms: "Your copy is ready" (was "Ready to borrow"), "3rd in line" and
  "Next in line" (was "#3 in line"), "Hold placed, 3rd in line". Only a line's first word takes a capital: a search
  result already on hold reads "On hold  ·  next in line  ·  about 3 weeks", "On hold" said once. Pictures:
  app/build/shots/libby-holds-*.png (the shelf) and libby-results-on-hold-*.png (search results), light and dark.
- **P-2, the check value** (LibbyApi.checkValue). Written from the rule: it walks back from the token's end,
  counting lowercase letters, keeps the 5th and 6th and stops. Same answers ("bh" for the seed, "dc", "" for a short
  token: theCheckValue passes unchanged). The comment says where the rule and the word were learned and how Libby
  confirmed them.
- **P-3, the card's lending period** (LibbyModels.kt). The second parser, which followed the koplugin's step by step
  and dropped the unit, is gone: the card's per-kind preference is read with our own LibbyJson.periods, unit and all
  (Card.period(kind)). A card that prefers 2 weeks now borrows for 2 weeks, where it would have sent 2 days.
- **P-4, reporting_context** (LibbyApi.loanBody). libby-archiver's helper is gone; the object is built where the
  borrow's body is made. The borrow body test passes unchanged.
- **The requests are the same, byte for byte.** Every rewrite kept what goes over the wire: the browser headers go in
  the order they always did (HttpURLConnection sends them as they are put), and reporting_context's keys too
  (clientName, clientVersion, environment). A first draft of the rewrites had changed both orders (names and values the
  same); that was put back, and theBorrowBodyCarriesLibbysReportingContext now checks the body's exact text and the
  headers' order.
- **P-5, availability** (LibbyModels.availability). Reads only the shape seen live ({items}), files each entry under
  its own id, and no longer accepts a bare list or falls back to reserveId (neither ever seen; checked again live on
  2026-09-24). The 100-id batch is now described from our own live check. The comment is in our words.
- Also: the plugin's header says "inspired by libby-dashboard.koplugin; none of its code is used"; the browser
  headers are one named map with the reason for each; the open call's comment and the periods comment are reworded;
  the lucky_day comment names who reported the 500.

## Keeping it so

Run the sweep after any change to the app, and whenever a new reference is read. A NEW line is either a protocol,
format or platform fact (add it to known.tsv with where it was learned and why it is not copied) or wording and code to
rewrite. P-6 and P-7 were reworded on 2026-09-26, their REVIEW rows were taken out of known.tsv, and the run exits 0.
