# Ink Notes

A handwriting notes app for the Go 7, at `apps/inknotes`, package `com.bookedos.inknotes`.

Written 2026-09-18. What follows is the reasoning, not a feature list; `apps/inknotes/BUILD-STATE.md`
holds what is built, what is not, and what has never been run on the device.

## The two questions that had to be answered first

### Play Services: available, and it does not matter as much as feared

Checked on the device rather than assumed:

- Play Services **26.33.32 is installed and enabled**. The `enabled=0` in dumpsys is
  COMPONENT_ENABLED_STATE_**DEFAULT**, not disabled, which is a genuinely easy thing to misread.
- `com.android.vending` is present. Nothing under mlkit, chimera or dynamite is disabled. The
  components I turned off are the OTA set (`gms.update.*`) plus DroidGuard.
- WiFi is connected and validated.

But the more useful finding is that **ML Kit Digital Ink does not need Play Services at all**. The
`com.google.mlkit:digital-ink-recognition` artifact is the standalone family, not
`com.google.android.gms:play-services-mlkit-*`. The whole engine, a 6.6 MB `libdigitalink.so`, ships
inside the APK. There is no Dynamite module and no `GoogleApiAvailability` anywhere in its code path.

The real dependency is one nobody expects: models are fetched through the **AOSP platform
DownloadManager**, so it needs `com.android.providers.downloads`, not GMS. That package is present
and enabled here. Checked, because it is exactly the sort of thing that would have been turned off
on this device.

Cost of the decision, stated plainly because this is the privacy project: ML Kit is **proprietary**
under the ML Kit Terms of Service, and it reports usage metrics to Google through
`com.google.android.datatransport`, which cannot be turned off short of dropping the library. The
notes themselves never leave the device. Recognition is a JNI call against local files, and the
only network access in the whole app is a one-time ~26 MB model download from `dl.google.com`.

I looked hard for an alternative and there is not a good one. Open online-stroke recognition is
close to an empty field: the whole GitHub topic is six repositories, the most relevant has no
licence at all, and the best is GPL and four years stale. Everything credible and open is OFFLINE
image recognition, which throws away the stroke timing that makes cursive tractable in the first
place.

One genuinely promising lead turned out not to apply here: Boox firmware exposes MyScript over AIDL,
and two open apps use it instead of ML Kit on accuracy grounds. **It is not on this device.** No
Onyx service, no Onyx package, no Onyx library in `/system`. The GSI removed it, the same way it
removed everything the Onyx SDK needs.

### Option A or B: B, with the hardcoded path replaced rather than duplicated

Ship the notes app as its own package, and change the daemon. But **not** by adding a neutral path
such as `/data/local/onyx/pad_rect`, which was the suggestion. That does not work: an unprivileged
app cannot reach `/data/local/onyx` under SELinux, for the same reason it cannot reach
`/data/local/tmp`. A neutral path would have forced the notes app to be a privileged app, which
means a `/system` remount and a reboot for every install.

Instead the daemon now DERIVES both paths from whichever package is in the foreground:

    /data/user_de/0/<foreground package>/files/pad_rect
    /data/user_de/0/<foreground package>/files/epd_ring

This is better than a neutral path on three counts, and the first is the one that matters:

1. A rectangle can only ever apply to the app whose own directory it came from, and only while
   that app is on screen. The failure that shipped on 2026-09-17, where a rect that outlived its
   view inked every finger scroll in every app, is now impossible **by construction** rather than
   being caught by a 30 second staleness timer. The timer is still there as a second line.
2. No allow-list, no config key, no registration. Putting the file there is the opt-in.
3. epdsettings is untouched. Its file is already at exactly that path.

The daemon runs as `u:r:su:s0`, so it can read any app's 0700 directory; each app can only write
its own. Package names are validated against `[A-Za-z0-9._]` so a name can never walk out of
`/data/user_de/0`.

## The architecture

Two channels, and the division between them is the whole design.

**pad_rect, for wet ink.** The app publishes its writing rectangle and then does nothing at all
while the pen is down. The daemon reads the digitizer at evdev and paints straight to the panel.
The app records samples but does not draw and does not invalidate, because an invalidate hands the
compositor a frame that does not contain the daemon's ink and wipes it. Doing nothing is the
feature.

**epd_ring, for everything a pen lift will not announce.** A 256-slot mmapped ring that has existed
in the daemon since 2026-09-17 and that nothing had ever written to. After an ordinary stroke the
daemon runs its own settled repaint, so asking again would only buy a second panel update. The ring
is for erase, undo, paste, page turn, template change and arriving at a search result.

The app writes the ring's head with a release VarHandle so the daemon cannot see a head that runs
ahead of the slot behind it. The app creates the ring file, never the daemon: a file the root
daemon created inside an app's directory carries the daemon's SELinux label, and the app would then
be unable to open the very file meant for it. That is very likely why the ring has never been used.

**The claim comes and goes with the mode.** Writing claims the rectangle. Erasing and lassoing
release it, because the daemon inks anything inside a claimed rect and a lasso painted as ink is
the 2026-09-17 bug wearing a different hat.

**AndroidX Ink was considered and rejected**, which is worth recording because it is the obvious
choice. It is Apache 2.0, stable at 1.0.0, minSdk 23, and would be right on almost any other
device. Its whole value is front-buffered rendering through `SurfaceControl` and `HardwareBuffer`,
chosen purely by `SDK_INT` with no capability-based fallback and no public escape hatch. Here the
compositor is not the bottleneck; the panel is, and the daemon owns it. So it would add 1.2 MB of
native code and a rendering path with known risk on e-ink, in exchange for solving a problem this
device does not have.

## Storage: the page is a list of what was done to it

Strokes are appended to a log and the file is never rewritten in place. Autosave is therefore not a
job on a timer racing the next stroke. Finishing a stroke IS the save, it costs one append of a few
hundred bytes, and a process killed at any instant loses at most the stroke still under the pen.
There is no window in which the file on disk is a half-written version of the page, which is the
usual way a notes app eats someone's work. A test cuts the file mid-record and asserts everything
before it still reads.

Undo appends the INVERSE operation rather than truncating, so the file only ever grows forwards.
Undoing a delete restores the strokes themselves, not just their ids, and a test checks the geometry
came back and not merely the count.

## The thing ML Kit does not do

`RecognitionResult` returns a flat list of candidate strings. No bounding boxes, no words, no lines.
Google's own guidance says the recogniser "assumes that the writing area only contains a single line
of text". Hand it a page and it returns one run-on guess.

So reading order, line breaks and paragraphs are entirely `LineSegmenter`'s problem, recovered from
geometry alone. Letters form the lines first and small marks are attached afterwards, because the
dot of an i and the cross of a t sit well outside the band of the letters they belong to and letting
them help define a line puts each of them on a line of its own. Each line's tail is fed to the next
call as pre-context, capped at the 20 characters the API uses, which is what carries a sentence
across a line break.

Not handled, and worth knowing rather than discovering: multiple columns, text wrapped around a
diagram, and margin notes all read as one column.

## Measuring

`scripts/gsi/inknotes-latency.sh` injects real pen events at `/dev/input/event6`, which is the only
kind the daemon can see, and reports two numbers that must not be confused:

- the daemon's `lat_total`, pen event to panel update submitted. The closest thing to
  pen-to-visible-ink obtainable without a high speed camera, and still a floor: it excludes the
  panel's own settle.
- the app's own commit time, pen up to stored and drawn. Not latency to ink at all. It is what the
  app adds, and the number that would grow as a page fills or while recognition runs.

Neither is pen-to-visible-ink. The script says so in its own output.
