# A real note app, and why the daemon has to stop guessing

Written 2026-09-10 after the owner's redirect: "we're just optimizing it to work well in that draw
box and failing."

He is right, and the reason is architectural rather than a tuning problem.

## What we have been doing, and why it cannot win

The root daemon paints ink onto the panel behind the app's back. To do that it has to work out,
from the outside, what changed: poll DRM planes, scan the framebuffer in 32 px blocks, diff block
means, guess a bounding box, and paint into whichever buffer it believes is live. Every failure of
the last several rounds came from that inference, not from the panel:

- the compositor swapped the framebuffer under us 573 times in 15 seconds of writing
- region detection rejected every frame during a stroke, so the live path delivered nothing
- we submitted 117 updates a second against a panel that takes about 92, and the backlog read as
  "gaps that fill in afterwards"
- our own two-tone ink set the residue flag, which tripped a whole-screen flash on any stroke over
  a second

None of that exists if the thing that drew the ink simply says what it drew.

## The two hard constraints on this device

Measured, not assumed:

1. **There is no Onyx SDK.** The GSI replaced the stock system. `/system/framework` has no Onyx
   jar, no `com.onyx.android.sdk`, and the only Onyx files left are a vendor init script and, aptly,
   `android.hardware.onyx_unavailable_features.xml`. So any Boox note app that calls `TouchHelper`,
   `EpdController` or `RawInputCallback` will not run here. That is the single most important
   question to ask of any candidate app.
2. **Only root can open `/dev/ebc`.** It is `crw------- root root`. A normal app, even a privileged
   system app, cannot issue a panel update itself. It must go through something that already has
   the device open.

Together these force the design: **the app renders, the daemon updates, and the app tells the
daemon exactly what to update.** That is what Onyx's own framework does for stock firmware; we are
reimplementing the same split correctly for the GSI.

## The channel

An update request must cost the app almost nothing and reach the daemon within a millisecond, and
it has to survive SELinux. A socket between an untrusted app and an init-context daemon is the
usual answer and the usual fight. We already have a channel that works today: the app's own
directory, which the daemon reads for `epd.conf`, `events` and writes `pen_stats` into.

So: a small file in that directory, mmapped by both sides as a ring buffer.

    struct epd_ring {
        uint32_t magic, version;
        volatile uint32_t head;        /* app increments after filling a slot */
        uint32_t pad;
        struct {
            uint16_t x, y, w, h;       /* panel pixels */
            uint8_t  wave;             /* 1 DU, 2 GC16, 4 A2, 5 REGAL */
            uint8_t  flags;            /* bit 0: this is stroke ink, pace it */
            uint16_t seq;
        } slot[64];
    };

The app writes a slot and bumps `head`. No syscall, no context switch. The daemon keeps its own
tail and drains the ring every loop pass and inside `pen_pump()`, which already runs several times
per lap. The existing rate limiter and the measured ceiling apply unchanged, because those are
properties of the panel and stay true no matter who asks for the update.

What this deletes outright: the framebuffer block scanner, the region detector, the stroke mask,
the tile grid, the buffer-staleness check, and the whole class of bugs that came with them.

## What we keep

Everything learned the hard way, all of it measured on this device:

- **Waveform costs:** DU 16 frames 184 ms, A2 9.3 frames 127 ms, GC16 33 frames 383 ms. One frame
  is 11.25 ms, because the panel scans at 90 Hz from the device tree.
- **Update ceiling:** about 92 updates a second for 32 px rects, 88 at 64 px, 101 at 200 px. Going
  over it queues and the ink falls behind.
- **Non-blocking submit is essential.** Blocking submits serialise what the driver would otherwise
  merge: 100 updates took 13.4 s blocking against 1.3 s non-blocking.
- **`epdctask_status[11]` is the panel working, not a fault.** 89 of 89 samples read 11 during a
  heavy run while the panel advanced 516 frames; idle reads 0.
- **Nothing expensive may share a thread with input.** Four separate `popen("dumpsys")` calls were
  blocking the loop that drains the pen, up to 162 ms each.
- **The pen is not the constraint:** 442 Hz, no wake-up ramp, ~50 samples in the first 150 ms.
- **Synthetic strokes cannot measure latency.** At 14 Hz they never fill the input buffer; they
  reported 0.2 ms where the real pen measured 68 ms on the same build.

## The channel, built and proven on the device

Implemented in the daemon and tested end to end. A client fills a slot and bumps `head`:

    40 update requests: client cost mean 3.2 us, worst 44.3 us
    daemon consumed 40 of 40, ering_reqs=40, ering_bad=0, panel errors 0

Asking for an update costs a client about **3 microseconds**, no syscall and no context switch, so
an app can ask exactly when it draws rather than have us infer it later. Requests join the same
tile marking the ink uses, so the measured 92 updates/s limit and the one-rect coalescing apply
unchanged.

**Placement constraint, measured:** the ring currently lives in the settings app's own data
directory, whose parent is `drwx------`, so only that app's uid and root can reach it. A shell
process (uid 2000) gets `Permission denied`. Root reads any app's directory, so the rule is simply
that **the ring lives in the note app's own data directory** and the daemon reads it from there.
That works for anything we ship with zero SELinux policy work. A third-party app we do not
control could not use it without either a shared uid or new policy, which is a real argument for
shipping our own app rather than depending on someone else's package identity.

## Handwriting to text: settled

**Google ML Kit Digital Ink Recognition**, verified by taking the AAR apart rather than trusting docs:

- Genuine **online** recognition: `Ink.Point.create(x, y, t)` takes coordinates plus a millisecond
  timestamp, which is exactly the stroke geometry we already hold.
- Runs **fully in-process**: a 6.89 MB `libdigitalink.so` ships inside the APK.
- **Does not need Google Play Services.** No `GoogleApiAvailability` check, no module install; the
  model download is a plain anonymous HTTPS GET from `dl.google.com` over okhttp, confirmed
  returning 200 without auth. That settles the GSI question.
- English costs about **14 MB to download, 26 MB on disk**; the neural net is shared across all
  Latin languages so a second language adds only its ~22 MB language model.
- Free, no call limits, minSdk 23, current release 19.0.0 (Aug 2025), same technology as Gboard.
- One wrinkle for a privacy-focused reader: ML Kit reports performance metrics to Google, though
  the ink itself never leaves the device.

**The gotcha that shapes our data model:** the recognizer assumes a SINGLE LINE. We must segment
strokes into lines ourselves before calling it, grouping by vertical overlap. That is the single
biggest lever on output quality, and it is our job, not the model's. Feed previously recognized
text back as pre-context (max 20 chars) to disambiguate cursive, and keep `result.candidates`
rather than only the top one so alternates can be offered on tap.

Rejected: the ErikElcsics repo is a 33-line Streamlit wrapper around EasyOCR doing offline image
OCR ("online" there means a web app), useless here. Tesseract/tess-two is archived, trained on
print, and would force us to rasterize and throw away the stroke timing that is our best signal.
MyScript is the accuracy leader but proprietary and priced by sales conversation; it is the
escalation path only if ML Kit proves insufficient.

## Open questions, pending research

- Can Notable run without the Onyx SDK, and if not, how deep is the dependency?
- Is it a better base than writing our own, given we must supply the update channel either way?
- Handwriting to text: online recognition from stroke coordinates beats OCR of a rasterised image
  by a wide margin, so whatever we build should keep the stroke geometry, not just the bitmap.


## Boox-EinkDraw: no code to take, one idea worth everything

It is 100% Onyx SDK (`TouchHelper`, `EpdController`, `RawInputCallback`, a vendored
`libneo_pen.so` lifted from a device APK) and **has no LICENSE file at all**, so it is all rights
reserved: readable as a reference, not copyable. `TouchHelper.create()` would fail at construction
on this GSI. Its own issue tracker lists **Go 7 as "Drawing works, menu heavy flashing"**, our exact
device, on Onyx's own firmware.

**The transferable idea is the two-phase split, and it corrects my design above.** In their app the
app never draws during a stroke: the hardware paints a cheap live preview, and the app commits one
high-fidelity render on pen-up, then refreshes once. The author's structural rule is the important
part: *the app is not in the live loop at all.* Keep the Java layer off the per-sample path.

So the right architecture is **both** mechanisms, not one:

- **During a stroke:** the daemon owns it end to end. It reads evdev directly and paints its own
  preview ink. It does not need to guess anything here, because the preview is its own. This is
  what the plotter already does.
- **Everything else** (the commit on pen-up, page turns, UI, toolbars): the app asks through the
  ring. No inference, no framebuffer scanning.

That split explains the `fb_stale` pain precisely: guessing was never needed for our own preview,
only for painting it INTO the app's framebuffer, where the compositor kept swapping underneath.
Which points at a concrete lead worth testing: the update struct has
`EPDC_FLAG_USE_ALT_BUFFER (0x0100)` and an `alt_buffer_data` field carrying a physical address and
rectangle. If the driver honours it, the preview can be driven from **our own buffer** and the
compositor race disappears outright rather than being worked around.

Other findings worth keeping:

- **Never refresh per frame.** Their `onDraw` fires a full refresh unconditionally, and the open
  PR against them exists mainly to rip that out: "refreshes only on actual content changes". We
  reached the same conclusion the expensive way.
- **Exactly one layer may own the live ink.** Their fix was `FEATURE_SF_TOUCH_RENDER` alone rather
  than `FEATURE_ALL_TOUCH_RENDER`, because fighting the normal compositor produced flicker *and*
  whole-OS freezes. Our own history of stalls and flashes is the same disease.
- **Re-arm every parameter after a mode change.** `openRawDrawing()` resets the chip, so width and
  colour are set twice deliberately. Assume our scheme/waveform ioctls do the same.
- **Two point streams, reconciled by prefix.** A fast optimistic stream for the preview, an
  authoritative one for the commit, compared at 0.35 px: append the tail if the prefix agrees,
  otherwise rebuild from a snapshot. Directly implementable from one evdev source.
- **A snapshot bitmap per layer** makes "discard the in-progress stroke" a single blit instead of
  a replay, which is what makes reconciliation affordable.
- **Watchdog every async refresh acknowledgement.** They post a 120 ms fallback because the
  pen-up refresh callback is not reliable. Never leave a stale preview on the glass.
- **Different waveform per surface.** Handwriting mode for the canvas, a normal UI mode for
  chrome, because the fast mode skips small chrome-only changes.
- **One OR'd suppression flag** that any UI state can raise to kill the fast ink path, with a
  self-healing counter, since theirs could leak and permanently lose stylus input.
- **Texture through stamp density, not alpha.** The right mental model for a monochrome panel.


## Notable: cannot be adopted, but it handed us the answer

**It will not take ink on this device.** The Onyx SDK is not incidental there, it is the entire
input pipeline: `RawInputCallback` is the *only* source of stroke data in the app, and
`onyxsdk-device` reaches the panel by reflecting into `android.onyx.hardware.DeviceController`,
which lives in Onyx's patched `framework.jar` and is exactly what the GSI replaced. Their README
says it outright ("Handwriting functionality is currently not available on non-Onyx devices") and
the maintainer confirms it on issue #143. GPL-3.0, active, genuinely well built, wrong foundation
for us.

**But it revealed the portable low-latency stack, and that is the find of the session:**

    androidx.graphics.lowlatency.GLFrontBufferedRenderer
    androidx.input.motionprediction.MotionEventPredictor
    view.requestUnbufferedDispatch(event)

This is AOSP's standard low-latency stylus path. It needs no Onyx anything. It renders the wet
stroke **into the front buffer**, which is precisely the "exactly one layer owns the live ink"
rule that EinkDraw arrived at from the other direction, and it is the portable equivalent of
Onyx's `FEATURE_SF_TOUCH_RENDER`.

Why this matters more than anything else here: front-buffered rendering means **the compositor is
not swapping buffers underneath the wet stroke**. The `fb_stale` problem, 573 flips in 15 seconds
of writing, does not get worked around, it stops existing. And `MotionEventPredictor` gives
forward prediction on top, which hides latency we cannot otherwise remove.

Device checks, both favourable:

- `ro.product.manufacturer` = **Google**, brand **google**, model **Pixel 6** (our Pixel spoof), with
  only `ro.product.vendor.manufacturer` still ONYX. Notable branches on `Build.MANUFACTURER`, so on
  this device it takes the **OpenGL path, not the dead Onyx path**. That makes it directly testable.
- GL ES **3.2**, Adreno 619, EGL 1.5. Full support for front-buffered rendering.

In Notable that GL path is wired to draw but not to persist: `OpenGLRenderer` commits to the GL
layer and never into the page model or the database, and it hardcodes black and discards pressure
and tilt. Their non-Onyx users see ink that vanishes and "nothing to undo". That is a wiring gap,
not a platform limit.

## The architecture this settles on

1. **Wet stroke:** `GLFrontBufferedRenderer` in the app, fed by `requestUnbufferedDispatch` and
   `MotionEventPredictor`. No compositor swap, no framebuffer guessing, no mask, no tile grid.
2. **Panel update:** the app tells the daemon through the ring (3.2 us per request), which applies
   the measured rate limit and waveform choice. The daemon stops inferring anything.
3. **Pen-up commit:** the app rasterizes the stroke properly into its page bitmap with pressure and
   tilt, then asks for one quality update over the stroke box.
4. **Recognition:** keep stroke geometry with timestamps, segment into lines ourselves, feed ML Kit.

Everything measured about the panel still applies, because it is a property of the panel: 92
updates a second, A2 at 127 ms, non-blocking submits, no whole-screen flash during a stroke.


## Notate: not a fork base either, but the only one we may legally copy from

**MIT licensed.** That alone separates it from the other two: EinkDraw has no LICENSE at all (all
rights reserved) and Notable is GPL-3.0. Notate is the one code donor available to us.

**Still not forkable.** It calls Onyx unconditionally at roughly 50 sites across 33 of its 128
files, with no device abstraction, no fallback, no stub and no feature flag, and
`NotateApplication.onCreate()` initialises Onyx's `ResManager` and `RxBaseAction` before anything
else runs. Its headline feature is Onyx hardware ink, which does not exist here.

**But the coupling is shallower than the numbers suggest, and the good parts are clean.** Of 48
Onyx imports, most are just `TouchPoint`, a plain POJO. Ten files import only that and nothing else
Onyx, so a rename to a local `InkPoint` frees them. Five of its six pen renderers are pure
`android.graphics`; only Brush touches Onyx natives.

Directly liftable, MIT, roughly 1,900 lines needing only that rename:

- `FountainPenRenderer.kt` (centripetal Catmull-Rom, velocity and pressure driven width)
- `BallpointPenRenderer.kt`, `CharcoalPenRenderer.kt` (tilt driven width, BitmapShader grain)
- `ShapeRecognizer.kt` (Douglas-Peucker vertices, competitive error scoring across six shapes)
- `ScribbleDetector.kt` (scored gesture, not a mode: 5 reversals over 140 degrees, density > 1.2,
  **and** average speed > 1.0 px/ms, which is what stops it firing on ordinary cursive)
- `Quadtree.kt`

**Its refresh policy is the crown jewel, and it independently confirms what we built today.**
A2/animation while the nib is down, DU for incremental edits and undo, a regional GC scoped to the
stroke's dirty rect on lift, and crucially **the GC deferred until the pen leaves hover plus two
seconds, so it never flashes mid-sentence**. We arrived at the same rule from the opposite
direction this afternoon as `ink_settle_s = 2.5`. Also: pen-state gating to PEN_PAUSE around
pan/zoom to stop stray marks, and a documented ordering for a hard refresh (disable raw drawing,
pause pen, GC, restore tool, resume pen, re-enable) that is exactly the kind of sequence that is
painful to rediscover. Their `onyx.md` is a 240-line reverse-engineering writeup of all of it, MIT.

**Design decisions worth adopting wholesale:**

- **Spatially sharded persistence:** one protobuf file per 4096-unit region inside a ZIP, with a
  separate bounds index and LRU eviction. Opening a large note costs only the visible regions.
- **Struct-of-arrays point packing:** a `FloatArray` of stride 6 (x, y, pressure, size, tiltX,
  tiltY) plus a parallel `LongArray` of timestamps. Smaller and faster than per-point messages, and
  it keeps full fidelity for recognition. Normalise pressure to 0..1 and record the source scale,
  which is the one thing they got wrong.
- **Author sizes in millimetres**, converting through `xdpi` at the edge. A 0.4 mm fineliner is
  0.4 mm on a 7 inch panel and on a 13 inch one.
- **A physical-size threshold that switches rendering paths** (above 10 mm, hardware ink off and a
  software cursor instead), which is a measured rule rather than a magic pixel number.
- **Highlighter compositing:** draw opaque offscreen, composite the layer at alpha, so self-overlap
  does not darken. Default z below ink.
- **Snapshot-test the ink renderers** against golden PNGs. They have 13, runnable off-device.

**Neither app has handwriting recognition.** That is greenfield either way, and both keep enough
stroke geometry that ML Kit is a bolt-on rather than a migration.

## Decision: build, and mesh

Nothing here is forkable, because both apps are Onyx-firmware apps and this device no longer runs
Onyx firmware. So we build, and take the best of each:

| From | What |
|---|---|
| Notable | The portable low-latency stack: `GLFrontBufferedRenderer` + `MotionEventPredictor` + `requestUnbufferedDispatch`. The discovery that makes this possible at all. |
| Notate (MIT) | The refresh state machine, the three pen renderers, shape recognition, scribble-to-erase, quadtree, region-sharded storage, mm sizing. |
| EinkDraw | Architectural rules only: the app is never in the per-sample loop; exactly one layer owns the live ink; never refresh per frame; re-arm parameters after a mode change; watchdog every async refresh. |
| ML Kit | Digital Ink Recognition, fed our retained stroke geometry, with our own line segmentation. |
| Ours | The daemon: `/dev/ebc`, the epd_ring, and every panel measurement (92 updates/s, A2 127 ms, non-blocking submit, no whole-screen flash during a stroke). |

## The Onyx SDK itself: dead for display, a usable spec for input

Their org was disassembled rather than read. The split is clean and decides what we build.

**`onyxsdk-device`, which is all of the E Ink control, is a dead end and there is no seam to
redirect.** The AAR contains no `jni/` directory, no `.so`, zero `System.loadLibrary`, zero native
methods, zero occurrences of `/dev/`. Every call resolves by reflection into `android.onyx.*`
classes that live in Onyx's patched `framework.jar`: `android.onyx.hardware.DeviceController`,
`android.onyx.ViewUpdateHelper`, even an added `android.view.View$EINK_MODE` inner class. On our
GSI each lookup returns a safe default, so every `EpdController` call is a silent no-op. Crucially
**the numeric waveform values are not in the SDK at all**; they are static fields inside the
framework jar we do not have. There is nothing to shim toward `/dev/ebc`, because the SDK never
had an opinion about `/dev/ebc` in the first place.

**`onyxsdk-pen` is the opposite: real native code doing plain evdev.** It ships
`libonyx_pen_touch_reader.so`, whose only device string is `/dev/input/event%d`, which it opens in
a loop and name-matches against `Wacom`, `hanvon`, `onyx_emp` (ours), then reads with
`poll`/`read` using `EVIOCGNAME`/`EVIOCGID`/`EVIOCGVERSION`. No HAL, no binder, no framework. It is
exactly what we would write ourselves.

**But do not link it, and do not defeat its check.** `DeviceUtils::isValid` calls
`systemIntegrityCheck` on the missing `DeviceController`, and on failure drops into a triple-nested
`sqrtf` loop bounded by 0xccccccc iterations: a deliberate CPU burn for running off Onyx firmware.
That check is access control on a licensed work; defeating it is a licence breach and pointless
anyway, since both of its render backends call straight back into `EpdController`. The AARs carry
no licence at all. **Reimplement from the specification, which we have already done.**

**The documentation is the prize, and it went Apache-2.0 last week.** Their `UpdateMode` taxonomy
maps almost one to one onto the mainline EPDC vocabulary our driver already speaks:

    DU                black and white update
    DU_QUALITY        DU with dither
    GU                16 level grey, partial
    GC                16 level grey, full screen
    ANIMATION         black and white, faster than DU, lower quality
    REGAL / REGAL_D   optimised 16 level partial for text pages

and the ghosting ladder they expose to users, verbatim: NORMAL for text, FAST_QUALITY for skimming,
REGAL for light backgrounds, FAST for scrolling, FAST_X for video. The constant names
(`EINK_WAVEFORM_MODE_*`, `EINK_UPDATE_MODE_FULL|PARTIAL`, `EINK_WAIT_MODE_WAIT|NOWAIT`,
`EINK_ONYX_AUTO_MASK`) confirm the mode word is a **bitfield of waveform, update mode, wait mode and
flags**, which is the mainline convention and matches what we found by probing.

Two figures from their 2017 wiki worth keeping: a GC full update is about **600 ms**, and a direct
waveform update about **200 ms**, with the explicit note that **continuous updates may be submitted
without waiting for the previous one to finish**. That is independent confirmation of our
non-blocking submit result (100 updates in 1.3 s non-blocking against 13.4 s blocking).

Their E Ink UX guide is worth applying to the app regardless: 16 level grey as the palette, no
transparency layers, paging rather than scrolling, minimum 14sp type, minimum 36dp touch targets
centrally and 48dp at the edges.

Unverified lead: the jar contains literal sysfs paths that are kernel level rather than framework,
including `/sys/class/backlight/white/brightness` and `/sys/class/backlight/warm/brightness`. Since
the GSI keeps the stock Onyx vendor kernel, those may be a more direct frontlight path than what we
use today. Worth poking, not yet tested.
