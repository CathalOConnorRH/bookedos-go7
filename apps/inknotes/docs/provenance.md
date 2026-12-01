# Provenance: where BookedNotes' code comes from

The owner, 2026-09-26: "Do a sweep of the BookedNotes and BookedReader app to ensure no code is copied directly we've
utilized from githubs, and it's our own."

In short: the code is ours. The one exception the sweep found (P-1, 14 lines) was rewritten in our own form the same
day, and the sweep now finds nothing unexplained. Every project the notes app's design notes say was
read (Notable, Boox-EinkDraw, Notate, PngNote, InkSample, Onyx's demo and its decompiled SDK, Google's ink library and
its ML Kit sample, Xournal++, Saber, Bigme's decompiled xNote and handwritten.jar, and the rejected OCR app), plus
KOReader, was compared with all of the app's sources on 2026-09-26: 4,401 reference files against 54 of ours, by
script and by reading the likeliest parts side by side. Apart from the 14 lines of P-1 below, since rewritten, no
file, function, comment or string of theirs is in the app.
What the app took from them is ideas (the app stays out of the pen's way while the daemon inks, the highlighter
previewed as dots), and each is listed below with where it was learned.

The exception, P-1: the lasso's inside-the-loop test (ink/Selection.kt, the function contains, then lines 97 to 111)
was the published point-in-polygon routine PNPOLY (W. Randolph Franklin) line for line with the names changed, the
same lines Notate has. It was 14 lines of textbook arithmetic, but its author's licence asks that copies keep his
notice, and the aim here is that everything is ours, so on 2026-09-26 it was rewritten in our own form
(ink/Selection.kt:108-122 now): it walks each side of the loop forward and counts where the sides meet the point's
height to its right. It is not a different method: it is the standard even-odd (crossing count) rule, odd means inside,
the same rule PNPOLY implements, now written in our own form. SelectionTest pins that it gives the old answers on 1,728 points around three shapes (a C, a star
drawn in one line, a kite) and adds a test with a C-shaped loop. After the rewrite the sweep lists nothing new and
exits 0. The full report is reports/sweep-2026-09-26/prov-notes.md.

## Each part of the app, and where it came from

All paths are under app/src/main/java/com/bookedos/inknotes/ unless they start with res/ or assets/.

| Part | Files | Where it came from | Compared with |
|---|---|---|---|
| The writing surface | ui/NoteCanvasView.kt | Ours. While the pen is down the app records samples and draws nothing, because our daemon inks the panel straight from the digitizer; on the lift it renders the stroke once. That split is an idea learned from Boox-EinkDraw (the app is never in the per-sample loop), written for our daemon | Boox-EinkDraw's HardwarePenSurfaceView.kt and Notable's DrawCanvas.kt side by side: both hand the pen to Onyx's TouchHelper, which does not exist on this device. Shared: Android's view constructor and callbacks, and the natural field names panLastX and panLastY (EinkDraw's pan handler is different code) |
| Strokes and their storage | ink/Stroke.kt, data/Page.kt, data/PageLog.kt | Ours. A page is an append-only binary log of operations with its own header; undo appends the inverse operation. Points are packed four floats each in one array, an idea read in Notate (which packs six) | Notable's utils/history.kt (the same inverse-operation idea, a different shape: it swaps operations on two lists; ours logs them to disk), Notate's HistoryManager.kt (by its outline and the sweep); PngNote stores pages as PNG pictures |
| How ink looks | ink/StrokeRenderer.kt | Ours. Each segment curves through the midpoint between samples (the textbook midpoint quadratic), widths follow a pressure band measured on this pen on 2026-09-18 (13,246 samples, 0.30 to 0.72), each brush is its own curve, and the grain is our own seeded noise behind a BitmapShader | Notate's BallpointPenRenderer.kt (also midpoint quadratics, split into width runs; different code), FountainPenRenderer.kt (Catmull-Rom outlines, nothing alike), CharcoalPenRenderer.kt (a vertex mesh over one 256 px noise texture; ours draws the stroke with one of four generated textures); Notable's draw.kt (hands its brushes to Onyx's pen classes); Bigme's pens in xNote by the sweep, and by the Bigme study's notes on them (reports/bigme-handwrite: a 3-tap B-spline, no timestamps) |
| The highlighter's live dots | ink/LiveDither.kt, NoteCanvasView.liveDotShader | Ours. The 8x8 Bayer matrix is built from its textbook recurrence; the idea of previewing a highlighter as Bayer dots came from Bigme's notes app, and the file's comment says so | Bigme's MarkPen.java (decompiled xNote, lines 358 to 414, the table at 431): it types the 64 thresholds out as a table and dithers a 64 px colour tile per colour; ours generates the table and keeps the cells under one darkness |
| Lasso, move, resize, erase | ink/Selection.kt, NoteCanvasView.eraseAt and touches | Ours; Selection.contains was PNPOLY (P-1) and was rewritten in our own form on 2026-09-26. A stroke joins when 60 % of its points are inside; the grips cap their reach at a third of the box; the eraser takes a stroke when any sample is within its radius | Notate's StrokeGeometry.kt (the same PNPOLY lines, P-1; the rest differs), Notable's utils.kt (selects through an Android Region); Xournal++ by the sweep only |
| Typed text on the page | ink/TextBox.kt | Ours, on Android's StaticLayout | Notate's TextRenderer.kt (same class name, different code) |
| Handwriting to text | recognize/Recognizer.kt, recognize/LineSegmenter.kt, ui/ConvertSheet.kt, ui/RecognitionActivity.kt, data/PageIndex.kt, data/Search.kt | Ours, on ML Kit's public API (ML Kit itself is Google's closed library, used as a dependency). ML Kit reads one line at a time, so LineSegmenter's two-pass grouping, the paragraph rule and the per-line pre-context are ours. LineSegmenter's comment quotes one sentence of ML Kit's documentation, credited | Google's ML Kit digital-ink sample (ModelManager, StrokeManager, RecognitionTask, in Java and Kotlin) side by side: shared only the API calls in the order the API needs them (fromLanguageTag, builder, getClient, isModelDownloaded, download); ours has its own states, runs per line and awaits the Task in a coroutine |
| Library, pages, settings, lock, export | ui/LibraryActivity.kt, ui/PagesActivity.kt, ui/SettingsActivity.kt, ui/EngineActivity.kt, ui/AppLock.kt, ui/UnlockActivity.kt, ui/NoteActivity.kt, data/Library.kt, data/Prefs.kt, data/PageExport.kt | Ours. The screens follow the owner's own design project (apps/inknotes/design/). The lock uses Android's KeyguardManager; export uses Android's PdfDocument | Notable's HomeView.kt (Compose), Saber's lib (Flutter), PngNote's book list, Bigme's xNote library screens: shared only labels ("New folder", "Rename") and Android signatures |
| House style and icons | ui/Design.kt, ui/Eink.kt | Ours, shared with BookedReader. The icons are drawn by hand as strokes on a 24-unit grid | BookedReader's sweep compared the icons both apps share vertex by vertex with Feather, Lucide and Tabler (apps/reader/docs/provenance.md). The three only the notes app has (ARROW_UP, ARROW_DOWN, NOTE) were read against those sets' arrow-up and file-text: the same pictograms any set has, at different points |
| The e-ink channel | epd/DeviceBackend.kt, epd/EpdBridgeBackend.kt, epd/Metrics.kt | Ours. They speak our own daemon's protocol: the pad_rect file and the epd_ring shared ring (tools/epdbridge) | The decompiled Onyx pen, device and base SDKs, Onyx's demo, and Bigme's HandwrittenClient (handwritten.jar: it connects to Bigme's service over binder and an input channel pair): those call the vendors' services; ours writes two files our daemon reads. Shared: FileChannel's mapping call and Java type names in a quoted error |
| Wordmark fonts | assets/fonts/Montserrat-*.ttf, Montserrat-OFL.txt | Montserrat, by Julieta Ulanovsky and the Montserrat Project Authors, SIL Open Font License 1.1, shipped unmodified with its licence beside it | Their own name tables, read by pass 5: copyright, licence and designer lines, nothing else |
| Launcher icon | res/drawable/ic_launcher_foreground.xml | Ours: a nib and a written line, two hand-written vector paths (2026-09-22) | Pass 5: no marks of anyone's |
| Tests | app/src/test (17 files) | Ours | Every reference, like the rest |

## What was compared

| Reference | What it is | Licence | Compared |
|---|---|---|---|
| Notable (olup/notable), commit 0df3d52 | Onyx note app; its non-Onyx path showed the portable low-latency stack | GPL v3 | Every Kotlin file and doc (54). Side by side: DrawCanvas.kt, utils/draw.kt, utils/history.kt, the lasso in utils/utils.kt, HomeView.kt |
| Boox-EinkDraw (steffest/Boox-EinkDraw), commit d71d619 | Onyx drawing app, read for its two-phase ink rules | none (all rights reserved) | Every Kotlin and Java file and doc (12). Side by side: HardwarePenSurfaceView.kt against NoteCanvasView.kt |
| Notate (alexdremov/notate), commit 522db15 | Onyx note app: renderers, refresh policy, storage, onyx.md | MIT | Every Kotlin file and doc (202), onyx.md included. Side by side: util/BallpointPenRenderer.kt, FountainPenRenderer.kt, CharcoalPenRenderer.kt, StrokeGeometry.kt |
| PngNote (karino2/PngNote), commit e949ad5 | pen lifecycle, undo and storage | MIT | Every Kotlin file and doc (19) |
| InkSample (hearsilent/InkSample), commit ac10be4 | AndroidX Ink sample | MIT | Every Kotlin file and doc (5). The app does not use AndroidX Ink |
| OnyxAndroidDemo (onyx-intl), commit ec512c7 | Onyx's demo: TouchHelper, regions, erasing, refresh calls; its doc/ folder is Onyx's SDK documentation | Apache 2.0 | Every Java file and doc (139), the EPD update mode and e-ink guide documents among them |
| google/ink, commit 1b220ee | Google's ink library: geometry, brushes, smoothing | Apache 2.0 | Every C++, Kotlin and Java file and doc (506) |
| Xournal++ (xournalpp/xournalpp), commit b8b3a59 | desktop note app (C++, GTK) | GPL v2 | Its src (849 files) |
| Saber (saber-notes/saber), commit 5b396a4 | note app (Flutter, Dart) | GPL v3 | Its lib and its packages' lib (178 Dart files) |
| Google's ML Kit samples (googlesamples/mlkit), commit f104783 | the digital-ink recognition sample | Apache 2.0 | android/digitalink (13 files), side by side with Recognizer.kt |
| KOReader (koreader/koreader), commit 1c8724e | e-reader; not named in the notes docs, compared because BookedReader's research named it | AGPL v3 | Its frontend and plugins (492 Lua files) |
| The online handwriting to text app (ErikElcsics/Build-online-handwriting-to-text-converter-OCR-app), commit 957e7bb | the Streamlit and EasyOCR app the architecture notes rejected | MIT | Its Python and README (2) |
| Onyx pen SDK 1.5.4.4, decompiled | downloads/onyx-sdk/decompiled/pen | none (Onyx's) | All 48 Java files |
| Onyx device SDK 1.3.5.3 and base SDK 1.8.5.5, decompiled | jadx, from the AARs in downloads/onyx-sdk, into a scratch folder (the AARs untouched) | none (Onyx's) | All 679 Java files |
| Bigme B751C firmware, decompiled | xNote's own packages (com.xrz, ebook.xrz, com.sunia), handwritten.jar, the framework's HandwrittenView and xrz.framework | Bigme's, all rights reserved | 1,203 Java files. Side by side: MarkPen.java against LiveDither.kt; HandwrittenClient against our e-ink channel |

Our side: all of app/src as it stands on 2026-09-26: 30 Kotlin files in main (about 8,500 lines), 17 test files, 7
XML files, the three font files and the font licence.

### What the side-by-side reading found beyond the sweep

- The lasso's inside test was PNPOLY, and so is Notate's (P-1 below; ours is rewritten since). Ours was not taken from Notate: the loops around
  it differ (ours walks two lists of floats, Notate's a list of points and builds a Boolean first); both follow the same
  published routine. Its expression x < (xj - xi) * (y - yi) / (yj - yi) + xi, with the trailing index j and the
  flipping inside flag, is Franklin's C line for line.
- Stroke drawing: the midpoint quadratic is in Notate's ballpoint too, as in most ink code, because it is the textbook
  way to draw a smooth line through samples. Our loop, widths and grain are ours; nothing else in the three Notate
  renderers is like ours.
- The highlighter dots: Bigme's and ours make the same standard Bayer pattern (both are the matrix every text gives),
  by different means, for different pixels (Bigme dithers a colour, ours keeps black cells under a darkness).
- Undo: Notable's history and ours both turn an operation into its inverse and report the changed area. That is the
  command pattern every undo stack has; the code, the data and the disk log are ours.
- Recognition: the ML Kit sample and ours call the same API in the same order because the API allows no other; the
  sample has no line segmentation at all.
- Our e-ink files and Onyx's and Bigme's code share nothing but Android and Java names.

### Not compared, and why

| Source | What it is | Why it was not compared |
|---|---|---|
| AndroidX Ink (androidx.ink) | Google's stroke library | Considered and rejected (docs/INKNOTES.md); not a dependency of the app. Its sample, InkSample, and google/ink were compared |
| androidx.graphics.lowlatency (GLFrontBufferedRenderer), androidx.input.motionprediction (MotionEventPredictor) | the portable low-latency stack Notable showed | Named in docs/NOTE-APP-ARCHITECTURE.md as the plan of 2026-09-10; the app as built uses neither (a search of app/src finds none): our daemon inks the panel instead |
| ML Kit Digital Ink itself | Google's closed library, 19.0.0 | Used through its public API as a Gradle dependency; its code is Google's and none of it is in our sources |
| Tesseract and tess-two, MyScript, and the two unnamed open apps that use MyScript through Boox's firmware | recognition engines | Rejected in the notes (offline OCR; proprietary; not on this device). The app has no OCR and no MyScript code |
| The "six repositories" of GitHub's online handwriting recognition topic | unnamed in the notes | Not named, so not at hand; the app's recognition is ML Kit plus our own segmenter |
| Onyx's 2017 wiki and its E Ink UX guide | documentation | Only quoted facts reached the notes (update times, 14 sp type, 36 dp targets); Onyx's documentation that is in OnyxAndroidDemo/doc was compared |
| Bigme's libHandwritten_jni.xrz.so and handwrittenservice | native binaries | They are the daemon side of Bigme's ink; the notes app has no native code. The system sweep (phase B) covers our daemon |
| The rest of Bigme's firmware jadx (the AOSP framework classes, XrzSettings, XrzFrameworkServer) and the third-party libraries inside xNote (androidx, okhttp, OpenCV bindings and the like) | AOSP and other people's libraries | Not Bigme's note-taking code; BookedReader's sweep compared Framework, XrzSettings and XrzFrameworkServer with the reader by 7-word runs and found only Android signatures |
| KOReader's C base (koreader-base) | framebuffer and dithering in C | The notes app has no framebuffer or dithering code in C; its one dither table was compared with Bigme's |
| Work Sans, Spectral, Architects Daughter, JetBrains Mono, Material Symbols | fonts named in the design project | Not shipped: the app draws its own icons and uses Android's fonts and Montserrat |
| The design project (apps/inknotes/design/) | the owner's own design mockup | Ours |

## Method

Text matching finds shared text; it cannot find a translation. So the sweep has two halves.

The scripted half, `docs/provenance/sweep.py`, ported on 2026-09-26 from BookedReader's sweep, reads Kotlin, Java,
C and C++, Dart, Lua, Python and Markdown references, in six passes:

1. **Literals.** Every quoted string of 4 or more characters in a reference that is also a whole string in ours.
2. **Shingles.** Runs of 5 and of 6 words (code and comments alike, lowercased, import lines left out) that a
   reference file and one of ours share. Catches copied comments and copied lines, whatever the language.
3. **Identifiers.** Names of two words or more that a reference defines and our main code defines too, what ours
   overrides left out (onDraw is Android's name, not a choice). For a function defined in both, how much of our body's
   shape (4-token runs, names folded) its body shares.
4. **Code runs.** Runs of 16 code tokens that our code shares with a reference's code, after the spelling that differs
   between Kotlin and Java is taken out (val, float, semicolons, the f on 0.5f). This is the pass that sees a line
   carried from Java into Kotlin with its names kept. A line transliterated by hand from Onyx's decompiled
   TouchPointProcessor, planted in a copy of the app to test it, came out as 61 runs (and 42 shingles).
5. **Markers.** Licence headers, copyright lines, "copied from", "taken from" and the like, and outside links, in
   every file we ship, font name tables included.
6. **Constants.** Numbers of three significant digits or more used by both (a magic number carried over is a sign).

Every overlap is kept in `docs/provenance/known.tsv` with the reason it is not copied code. A later run lists anything
new for a person to read.

The reading half: the code most likely to follow a reference was read side by side with it, file against file
(listed in the table above): stroke drawing, the lasso and eraser, the highlighter dots, the page store and undo,
recognition and line segmentation, the e-ink channel and the library screen. That is how P-1 was traced to its source:
the script saw only that ours and Notate's share the line; reading showed both are PNPOLY.

### Running it again

The references are not kept in this repo (two have no licence, two are decompiled vendor code). Put them in one folder
under the names sweep.py's REFERENCES gives: git clone --depth 1 each GitHub project into its folder (xournalpp's src,
saber's lib, mlkit's android/digitalink and koreader's frontend and plugins are enough); link onyx-sdk to
downloads/onyx-sdk/decompiled/pen; decompile the device and base AARs with jadx into onyx-device and onyx-base; and in
bigme/ link xNote's decompiled com/xrz, ebook and com/sunia, the decompiled handwritten.jar, and from
~/Desktop/bigme_discovery/firmware/jadx/Framework/sources the xrz folder and android/view/HandwrittenView.java. Then:

    cd apps/inknotes && python3 docs/provenance/sweep.py --refs /path/to/that/folder

It prints anything new and a summary, and exits 1 when something is new. `--details` prints every overlap with its
reason; `--write-known` adds the new ones to known.tsv marked REVIEW, for a person to judge (and to rewrite the code
when it is copied). A REVIEW row is not a reviewed one: the sweep keeps exiting 1 until a person gives it a kind and a
reason.

## Results

Run of 2026-09-26, all of app/src against 4,401 reference files (distinct overlaps per pass, by kind), before the
rewrite:

| Pass | Overlaps | Kinds |
|---|---|---|
| 1 literals | 130 | word 108, standard 22 |
| 2 shingles of 6 words | 251 | platform 159, idiom 65, standard 14, name 7, textbook 2, **P-1 4** |
| 2 shingles of 5 words | 461 | platform 262, idiom 141, standard 22, word 18, name 9, textbook 3, **P-1 6** |
| 3 identifiers | 74 | name 74 (body likeness 9 % at most) |
| 4 code runs of 16 tokens | 111 | platform 67, idiom 36, **P-1 8** |
| 5 markers | 22 | licensed 20 (the Montserrat fonts and their licence), word 2 |
| 6 constants | 36 | idiom 23, standard 11, textbook 2 |
| **Still to rewrite** | **18** | **all P-1, the lasso's inside test (rewritten since, see below)** |

Run again on 2026-09-26 after P-1 was rewritten and the day's performance fixes were in (search-index reuse, a
one-at-a-time queue for index reads, the thumbnail check, the library search off the screen's thread): exit 0, none
new. The 18 rows of P-1 are gone. The new code brought 12 overlaps of its own, each read and given a row at the end of
known.tsv: Java's MessageDigest asked for SHA-256 and its hex format, a class handed a coroutine scope, onStop, a test
helper's parameters and one everyday word.

| Pass | Overlaps | Kinds |
|---|---|---|
| 1 literals | 133 | word 109, standard 24 |
| 2 shingles of 6 words | 247 | platform 160, idiom 64, standard 14, name 7, textbook 2 |
| 2 shingles of 5 words | 461 | platform 267, idiom 142, standard 22, word 18, name 9, textbook 3 |
| 3 identifiers | 74 | name 74 |
| 4 code runs of 16 tokens | 103 | platform 67, idiom 36 |
| 5 markers | 22 | licensed 20, word 2 |
| 6 constants | 36 | idiom 23, standard 11, textbook 2 |
| **New, to review** | **0** | |

What the kinds mean: platform, Android's, Kotlin's or Robolectric's API written the way the API spells it (Paint
styles, layout parameters, a view's constructor, onSizeChanged's parameters); idiom, generic code any program has (a
counting loop, a running minimum and maximum, a list of strings); standard, what a standard fixes (MIME types, file
suffixes, manifest constants, the XML declaration, powers of two, the BT.601 luma weights, the panel's 1264 by 1680);
word, everyday words, labels and English phrases ("New folder", "in the middle of the"); name, a natural name whose
code differs (createFolder, undoStack, panLastX); textbook, a formula or constant every textbook gives the same way (a
distance, two pi, the 1000th prime as a hash multiplier); licensed, a third-party file's own notice.

## Found on 2026-09-26, and rewritten

- **P-1, rewritten 2026-09-26.** Now ink/Selection.kt:108-122; pinned by SelectionTest ("the inside test answers as
  it did before the rewrite", 1,728 points, and "a C-shaped loop leaves its mouth empty and takes its body"). What was
  found: ink/Selection.kt:97-111, `contains`: PNPOLY (W. Randolph Franklin, wrfranklin.org, "Copyright (c) 1970-2003",
  a permissive licence that asks source copies to keep its notice), transliterated with the names changed: the
  crossing test `(yi > y) != (yj > y)`, the expression `x < (xj - xi) * (y - yi) / (yj - yi) + xi`, the trailing index
  `j = i` and the flipped flag. Notate's util/StrokeGeometry.kt:173-193 (isPointInPolygon) is the same routine. The
  rewrite keeps what it answers and says it our own way, for example: count how many edges of the loop cross the
  horizontal line through the point to its right, taking each edge from point k to point k + 1 (the last back to the
  first), skipping an edge whose two ends are on the same side of the line, and finding where it crosses from the
  fraction t = (y - ay) / (by - ay) along it; the point is inside when the count is odd. Test an edge's ends with the same
  (ay > y) against (by > y) comparison and count a crossing when it lies strictly right of the point, and the answer is
  the one today's code gives (the same half-open rule at a vertex; only a point exactly on an edge can round the other
  way), so SelectionTest passes unchanged; a test with a concave loop (a C
  shape, with a stroke in its mouth that must not be caught) should come with the rewrite, since today's tests use
  rectangles only.

## Ideas kept, and where each was learned

These are ideas and facts, not code. Where the notes app uses them, the code is ours.

| Idea | Learned from | Where it is in ours |
|---|---|---|
| The app stays out of the per-sample loop; exactly one layer owns the wet ink; never refresh per frame | Boox-EinkDraw's code and its issue tracker (docs/NOTE-APP-ARCHITECTURE.md) | NoteCanvasView draws nothing while the daemon inks; the daemon owns the wet line |
| Keep the stroke geometry with timestamps, segment into lines ourselves, feed each line's tail as pre-context (20 characters) | ML Kit's documentation | Recognizer, LineSegmenter |
| Points packed in one float array per stroke, not one object each | Notate (six floats a point there) | Stroke (four: x, y, pressure, time) |
| A highlighter's live trail as ordered dots, because the fast waveform cannot draw grey | Bigme's xNote (MarkPen) | LiveDither, NoteCanvasView.hiLivePaint |
| A pen-up clean debounced after the last lift, and the cleanup box unioned with the previous stroke's | Onyx's pen SDK (decompiled) | The daemon (tools/epdbridge), not this app |
| Refresh only on a real change; a watchdog on a refresh acknowledgement | Boox-EinkDraw | EpdBridgeBackend keeps checking for the daemon's answer for 6 s (2026-09-21) |
| Pressure stretched from this pen's real band (0.30 to 0.72) | Our own measurement, 2026-09-18 | StrokeRenderer.widthAt |
| The pad_rect rules (refresh the time, delete on detach, delete when rotated) | Our own bugs, 2026-09-17 | EpdBridgeBackend, NoteCanvasView |

Read and not used: Notate's shape recognition, scribble-to-erase, quadtree, region-sharded storage and millimetre sizes;
Onyx's Savitzky-Golay point reduction (apps/inknotes/BUILD-STATE.md: not built, rendering never needed it).

## Keeping it so

Run the sweep after any change to the notes app and whenever a new reference is read. A NEW line is either one to
explain in known.tsv (a platform call, an everyday word, a textbook formula) or code to rewrite.
