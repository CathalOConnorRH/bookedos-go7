# Making a 7 inch Carta 1300 actually fast

Research for web browsing and video on the Boox Go 7 Gen II running our AOSP GSI, September 2026.

The short version: our 5 updates per second is not what this panel can do. It is what three
separate mistakes add up to. None of them is a hardware limit, and the physics ceiling is
roughly six times higher than where we are.

---

## How an e-paper update actually works

Everything below follows from one mechanism, so it is worth stating plainly.

The panel is a scanned array with a free running frame clock. On every clock frame, every pixel
gets a two bit instruction: do nothing, push toward black, or push toward white. A "waveform
mode" is nothing more than a per pixel program spanning some number of those frames.

So the update time of any mode is:

**frames in the waveform / panel frame rate**

Both numbers live in a `.wbf` waveform file the driver loads at boot. That file is the single
most important thing on the device for this question, and ours is the wrong one.

The model checks out against independent sources. E Ink's published mode timings, the Modos
Glider documentation, and our own device all agree: at 85 Hz a frame is 11.8 ms, a quality
16 grey update is around 38 frames or 450 ms, and the fast two tone mode is around 10 frames
or 120 ms. Our own measured 480 ms quality redraw sits exactly where the arithmetic predicts.

---

## Mistake 1: we are driving a 13.3 inch panel's waveform

The kernel says so at every boot. Ours:

```
fail to open /onyxconfig/waveform/waveform.wbf!
fail to open /waveform/eink_waveform.wbf!
onyx_epdc_fb_fw_handler(): fw->size=225533
o_w_p_p(): frame_rate=75HZ, mode_num=8, temp_num=14
o_w_p_p(): waveform file [320_R118_AFE001_ES133TT3P1_TC]
mode[0]=87 mode[1]=19 mode[2]=33 mode[3]=33 mode[4]=33 mode[5]=33 mode[6]=9 mode[7]=21
```

Stock Boox firmware, same device:

```
onyx_epdc_fb_fw_handler(): fw->size=484941
o_w_p_p(): frame_rate=85HZ, mode_num=11, temp_num=14
o_w_p_p(): waveform file [520_VSH080_HS0E01_ED070KC5C1_VD1400-G_ONYX]
mode[0]=75 mode[1]=16 mode[2]=29 mode[3]=23 mode[4]=23 mode[5]=1 mode[6]=8 mode[7]=1
mode[8]=29 mode[9]=29 mode[10]=45
```

`ES133TT3P1` is a 13.3 inch panel. `ED070KC5C1` is ours.

**Why.** The driver tries `/onyxconfig/waveform/waveform.wbf`, then
`/waveform/eink_waveform.wbf`, then the kernel firmware loader. The stock system partition
carried the correct file at the second path. We replaced the system partition with a GSI that
has no `/waveform` directory, so both paths fail and the loader falls back to a generic
waveform baked into the boot ramdisk, which happens to be for the 13.3 inch panel.

Verified offline from images we already had: the file is present in the stock `system.img`,
absent from our GSI image, and the 13.3 inch panel string is inside `boot_a.img`.

| | ours (13.3 inch) | correct (7 inch) |
|---|---|---|
| panel frame rate | 75 Hz | 85 Hz |
| modes available | 8 | 11 |
| fastest mode | 9 frames, 120 ms | **1 frame, 11.8 ms** |
| quality redraw | 33 frames, 440 ms | 29 frames, 341 ms |

**The correct file has two single frame modes. Ours has none.** A single frame waveform is one
voltage pulse. That is the mechanism behind every fast e-ink product on the market, and behind
Dasung's 2024 patent, which claims applying voltage "at most once" per pixel.

There is a quality argument too. A waveform is a calibrated dose for a specific panel's ink. We
have been using a recipe for different ink, so some of the contrast and ghosting we have been
designing around is probably not this panel's real behaviour.

**Fixed.** The file is extracted to `tools/waveform/eink_waveform.wbf` and
`scripts/gsi/patch-los.py` now writes it to `/waveform/eink_waveform.wbf` in the image with the
stock mode and SELinux label. No vendor or device partition is touched. Verification is one
line, because the kernel prints what it loaded.

---

## Mistake 2: our fast mode is not the fast mode

Our bridge sends waveform mode 1 and calls it A2. The device's own boot log gives the mapping:
`gc16[2] glr16[4] gld16[5] a2[6]`. That is the standard E Ink mode table, where **1 is DU and 6
is A2**. DU is roughly twice as many frames as A2.

Onyx's own developer documentation says the same thing in words: their animation mode is
"faster than DU", and their web and video mode is described as "heavier loss of details,
suitable for viewing webpage and playing videos".

| mode | name | frames (correct file) | time |
|---|---|---|---|
| 1 | DU, what we use today | 16 | 188 ms |
| 2 | GC16, our quality redraw | 29 | 341 ms |
| 4 | GLR16, Regal | 23 | 271 ms |
| **6** | **A2, the real fast mode** | **8** | **94 ms** |
| 5 and 7 | single frame modes | 1 | **12 ms** |

This one costs nothing to fix and does not even depend on the file swap. On our current wrong
file, moving from mode 1 to mode 6 takes the fast update from 253 ms to 120 ms.

It also explains the lockups. Mode 4 wedged the controller every time we tried it, and the
driver logs "ui mode dont support waveform_mode". These modes are not interchangeable, and A2
in particular expects the panel to already be in a two tone state.

---

## Mistake 3: we wait for every update to finish

This is the big one, and it is the part where the conventional wisdom is simply wrong.

Nothing in the hardware serialises updates. Non overlapping regions run concurrently, with no
fixed limit on how many are in flight. Partial updates are asynchronous and marker based.
Serialisation is something we imposed on ourselves with a fixed timeout gate, because guessing
too short locked the controller.

The measured evidence for lifting it is unambiguous, on the same class of panel:

| what | frames per second |
|---|---|
| Kindle DX, blocking on completion | 1.5 |
| Kindle 3, driver limited | 7.7 |
| Kindle 4, double buffered, ignoring completion | **24** |
| Kindle 5 diagnostics, driver never waits | **40 to 50** |

Same panels. The entire difference is not blocking. A 2026 project on a 20 dollar
microcontroller sustains 20 frames per second at 960 by 540 with four grey levels, using a
delta engine and ordered dithering, no FPGA anywhere.

Our own device tells us how much room there is. The driver's status line reports
`epdc_active_luts[0x0][0x0][0x0][0x0]`: four 32 bit words, a bitmap of the controller's
lookup table slots. This generation of controller has 64 of them, and each one can be running a
different region's waveform at the same time. **We have never had more than one bit set.**

And the driver we are talking to already exposes the right primitive. The kernel has
`SET_EBC_WAIT_ALL_UPDATE_COMPLETE`, and the `update_marker` field in the update struct exists
precisely so it can be handed back to a wait call. We guess instead.

---

## Two more defects found while cross checking

**Our update struct was two fields short.** Onyx's driver reuses Freescale's `mxcfb` interface
verbatim, which our own observations confirm: the temperature sentinel `0x1000` means read the
sensor, and the flag `0x8000` means Regal. The real structure ends with a quantisation field and
an alternate buffer descriptor. We declared neither, so the driver was reading them from
whatever followed our struct on the stack. Now fixed, and a plausible contributor to the random
lockups.

**We use update scheme 1.** Scheme 2 merges overlapping pending updates instead of colliding on
them. Our lockups are collisions.

---

## What is actually true about e-ink video

E Ink's own FAQ concedes the point: "using the faster update modes, E Ink screens can support
animation quality video rates", and they decline to ship it on **power** grounds, not speed.

But the physics does set a real price, and it is not the one people usually quote. Every pixel
has a drive time budget. You may spend it on speed or on contrast, never both.

| video frame rate | fraction of a full black to white swing per frame |
|---|---|
| 15 | 63% |
| 24 | 39% |
| 30 | **31%** |

Monochrome Carta is about 17:1 static contrast. At 30 frames per second you are getting under a
third of that while anything moves. Video on e-ink works mainly because most pixels are not
moving: still regions accumulate full dose and look right, moving regions sit washed out.

So the honest summary is that "e-ink cannot do video" is wrong about frame rate and right about
contrast. We can get to 20 or 30 updates a second. It will be grainy, two tone while moving, and
low contrast. Every product that claims otherwise looks like that in person, including Dasung's.

Two costs to budget rather than discover: sustained fast refresh is power hungry, and panels are
rated around a million refresh cycles. This belongs in a mode you turn on, not a default.

---

## The sentence that reframes the whole problem

Wenting Zhang, who built the fastest open e-paper controller there is, on why e-ink feels slow:

> what you feel as latency isn't the pixel fully changing, but when it starts changing

Our 5 updates per second measures **completion**. What a reader perceives is **onset**. A
serialising interface conflates the two, and that is the trap we walked into.

The corollary is worth stating because it kills a tempting idea. Modos Caster's per pixel early
cancellation, redirecting a pixel mid transition when its target changes, genuinely cannot be
reproduced through a "send a rectangle and a mode" interface, because that interface has no
representation for a partially driven pixel. The open Rockchip driver has a direct mode that
would allow it, but **our device is Qualcomm with Onyx's own controller driver**, confirmed from
the kernel image, so that path does not exist for us. What we can do instead is collision
avoidance: track which regions are in flight and split new damage so it lands outside them.

## A note on the competition, since it sets expectations

Dasung sells the fastest e-ink monitors on the market and advertises 60 Hz. Their own product
page says the figure drops to 27 Hz if the host cannot negotiate the mode, which means it
describes the video link, not the ink. The only independent measurement that exists anywhere in
public is a frame count off an owner's video: 5 frames per second. An industry review of their
13.3 inch model concludes plainly that it is "not a monitor to actually view videos on".

Their fast mode, confirmed from the reverse engineered control protocol, is a black and white
threshold plus dithering. Onyx's fast mode is the same. Modos's fast mode is the same. Everyone
is doing the same thing, and nobody has repealed the physics.

## Dithering: one rule, and it is not the one I expected

Reduce to 1 bit with an **ordered** kernel, Bayer or blue noise. Never error diffusion.

The obvious reason is temporal stability: error diffusion is sequential, so one changed pixel
perturbs everything downstream and half the screen flips. On a backlit screen that is invisible.
Here every flip is a real particle transition.

The disqualifying reason is better than that. **Error diffusion is fundamentally incompatible
with partial updates**, because dithering a small region correctly requires recomputing
everything around it. Partial updates are the entire basis of fast e-ink, so the two techniques
are fighting each other. Ordered dithering's threshold is a pure function of position, so a
static region produces an identical pattern every frame and costs nothing.

---

## The plan, ordered by payoff

1. **Flash the corrected waveform and confirm it loaded.** `sh tools/waveform-check.sh` prints
   the kernel's own report. Nothing else matters until it says 85 Hz and 11 modes.
2. **Measure every mode.** `tools/epdbridge/wfprobe` sweeps all 16 mode numbers using the update
   mode that forces every pixel to be driven, times each from the driver's completion status
   rather than a guess, recovers the controller between tests, and scans the ioctl range for the
   blocking wait call. This replaces the guessed mode table with measurements.
3. **Switch the fast path to the mode that measures fastest**, almost certainly 6 rather than 1.
4. **Stop blocking.** Replace the fixed gate with the driver's own completion wait, keep several
   non overlapping rectangles in flight, and switch to update scheme 2.
5. **Dither to 1 bit with Bayer before any two tone update.**
6. **Make browser scrolling discrete.** Continuous scroll is the pathological case: every pixel's
   target changes every frame. A page jump is one clean update. This is the single biggest
   readability win for browsing and it costs nothing at the panel.
7. **Then rebuild the Web browser mode** on measurements instead of inheritance.

Expected outcome, stated carefully, because there are two different numbers and conflating
them is how people end up disappointed. See the ceiling section below.

---

## Correction, after a 123-agent audit of this document (2026-09-09)

Two headline claims below are wrong. They are left in place so the reasoning can be followed, but
read this first.

**1. There are no single frame modes.** This document says the correct waveform file contains two
modes of one frame each, about 12 ms, and treats them as the unlock for pen latency. They are not
usable modes. Modes 5 and 7 of that file are a single frame of 1024 all-zero lookup cells sharing
one 20 byte block, and no user-facing mode number reaches them under this file's mode version.
The fastest reachable mode after the flash is 8 frames, not 1.

**2. The arithmetic used the wrong clock.** Frames convert at **11.25 ms each**, not by dividing
by 75 or 85. The panel scans at 90 Hz, fixed in the device tree, regardless of the rate written in
the waveform file's header. That header rate is the rate the voltage doses were calibrated for,
which is an image quality property, not a speed one. Stock firmware runs the 85 Hz file on the
same 90 Hz clock.

**What the flash actually buys**, recomputed:

| mode | today, wrong file | after the flash |
|---|---|---|
| DU | 19 frames, 214 ms | 16 frames, 180 ms |
| A2 | 9 frames, 101 ms | 8 frames, 90 ms |
| GC16 | 33 frames, 371 ms | 29 frames, 326 ms |

Fewer frames, not faster frames. Worth doing for correct calibration on this panel, but **it is
not where the pen latency is**, which is the opposite of what this document concluded.

**Where the latency actually is:** the daemon has been sending user waveform mode 1, which is DU
at 19 frames. Real A2 is user mode **4**, at 9 frames. That is a halving, it needs no flash, and
it is available today. The settings screen offered an "A2" button that sent mode 6, which is
GLD16 at 33 frames and therefore made writing slower; that is fixed.

---

## The real ceiling, and the correction it forces

A later measurement pass, decoding actual E Ink waveform files rather than reasoning from
timings, sharpens this and corrects a number I gave earlier.

**Three different rates, and they are not the same thing.**

| | rate | what it is |
|---|---|---|
| panel frame clock | 85 to 100 per second | how often the array is scanned |
| updates we can issue | one per frame, if regions do not overlap | the controller accepts them |
| **full contrast swings per pixel** | **about 10 per second** | **the ink's own limit** |

The last row is the physics. A two tone transition needs a certain impulse to carry pigment
across the microcapsule, and at fixed drive voltage that is a fixed number of milliseconds,
roughly 90 at room temperature. The A2 waveform bottoms out at 9 frames and stays there: the
lookup tables at 24 C and at 43 C are byte identical, so no amount of heat buys anything above
room temperature.

So my earlier estimate of 15 to 25 updates per second was wrong as stated. For a full contrast
whole screen change the ceiling is **9 to 11 per second**. Anything above that is achievable
only by issuing the next update before the ink finished, which is exactly what the Kindle
results above were doing, and it is why the person who measured them described bad smearing at
the top end and preferred 7.7 per second.

That is not a reason to abandon the plan. It reframes what the plan buys.

**What we actually get is a visual event every frame instead of every 200 ms.** The right
scrolling design falls straight out of the arithmetic: split the screen into as many horizontal
bands as the waveform has frames, and start one band per frame. Nine bands, one every 11.8 ms,
each taking 94 ms, means something on screen finishes moving every single frame while each
pixel still only transitions about 10 times a second. A hundred small motions a second reads as
continuous. Ten whole screen jumps a second reads as a stutter. Same pixel throughput.

Our bridge already has a band setting, currently 8. It sets one gate for the whole set rather
than staggering their starts, which is the change that matters.

**Three more measured findings worth acting on.**

Region size does not change how long an update takes. The controller rescans the whole panel
every frame regardless, so a 20 line band and a full screen finish in the same wall clock time.
Small regions buy concurrency, power and less ink fatigue, not latency. Our bridge currently
halves its gate for small rectangles, which is unsound and may be one source of collisions.

Dithering, measured rather than argued. Against a scrolling test page, error diffusion adds 21
to 25 percentage points of pure pixel churn over the content's own change rate, at every scroll
distance. An ordered mask tracks the content and stays slightly below it. And if the scroll step
is quantised to a multiple of the mask period, an ordered dither contributes **exactly zero**
extra transitions, because the pattern rides with the image instead of crawling through it.
Bayer 8 by 8 with scroll steps rounded to 8 pixels is the cheapest correct answer. Adding about
10 percent hysteresis to the threshold cuts churn by a further 59 percent for a negligible tone
error.

A2 has a precondition. It only accepts black or white as a source state, so it must be entered
from a white or already two tone screen and left through a quality redraw. That is very likely
why mode 4 wedged the controller, and it is a real constraint on step 3 of the plan rather than
a formality.

## The other half: stop producing frames the panel cannot absorb

Everything above is about driving the panel better. This is about asking it to do less, and it
is the half with the cheapest wins, because the panel can only absorb about ten full contrast
changes a second and the compositor is happily producing sixty.

**Discrete page turns already exist in the browser and we can reach them today.** Chromium maps
a page down key press to a scroll of 0.875 of the viewport, which is a built in 12.5 percent
overlap, and with smooth scrolling disabled that scroll is instant. Our accessibility service
already grabs the volume keys for the bridge. Pointing them at page up and page down inside a
browser gives proper page turns with no app modification and no injected gestures. Worth copying
one detail from EinkBro, which does exactly this: a long press on a volume key temporarily hands
volume control back, with a timer, so the keys are not lost.

**Killing fling is one framework overlay.** A fling is thirty to sixty distinct compositor
frames from a single flick, and it is the worst case for e-paper. Chromium reads Android's own
minimum fling velocity, so raising that one framework resource stops flinging in the system and
in the browser at the same time. We already ship framework overlays, so this is a build item,
not a research one. It is also the one change here that could make the device feel broken if it
misfires, so it wants testing on the device rather than baking blind.

**Browser flags, verified against Chromium source rather than folklore.** The single biggest is
disabling smooth scrolling, which collapses a 0.15 second animation, about nine frames, into one
per scroll command. Next is blocking animated images, which on the real web is plausibly the
largest source of frames nobody asked for. Then the overscroll spring and glow, both multi frame
animations at the end of every scroll. One unusual pick is worth calling out: telling the
compositor to finish every stage before drawing. It trades latency, which does not matter when a
frame costs 100 milliseconds, for never spending a whole panel update on a half rendered page.

Several popular suggestions turn out not to exist or to be backwards, and are deliberately not
used: the property that supposedly forces software rendering parses only one other value, the
commonly cited blur property is not in the source at all, disabling partial raster makes the
renderer do more work rather than less, and forcing reduced motion only changes a CSS media
query that sites must opt into.

**Do not use dark mode.** The contrast ratio is identical on reflective ink, there is no
emissive power saving, and a dark page flips about 90 percent of the pixels where a light one
flips 10. Every update gets slower and ghosts more.

**Two free system wide levers.** Setting the animation scales to zero also makes the browser
report reduced motion, at the cost of one extra frame per animation rather than zero, which our
settle window already absorbs. And a single persistent property makes SurfaceFlinger apply a
luminance matrix itself, giving system wide greyscale that survives reboots.

**Contrast for the whole system, for free.** SurfaceFlinger accepts a colour matrix over its
service interface, and although the documented shape has no bias column, the fourth column
multiplies alpha, which is always one for composited display content. So a straight gain and
offset is expressible, which is a real contrast stretch applied to everything on screen by the
compositor. Android's own colour inversion uses exactly this trick. It needs root, which we
have, and it is not persistent, so it wants re applying at boot.

**Clean frames at a chosen rate, as a first class mechanism.** A virtual display can be created
with a requested refresh rate, and the compositor genuinely drops it from the composition list
on off phase frames rather than merely throttling delivery. Mirroring the display at ten frames
a second into an image reader would give our daemon whole settled compositions instead of
whatever it catches by polling. That is a real alternative to the framebuffer scraping we do
now, and worth prototyping.

Staged and ready to run: `tools/eink-browser-setup.sh`, which applies the browser command line
and the system settings and can undo all of it.

## Dithering, now with published numbers rather than our own experiment

This turns out to be a named, measured problem in the literature, and the field even uses our
exact cost function. Hsu, Lu and Pei, in a 2011 paper explicitly about electronic paper, define
the average temporal frequency of flickering as the fraction of pixels whose halftone value
changes between consecutive frames. That is precisely what a panel transition costs us.

| dithering method | pixels toggling per frame | spatial quality |
|---|---|---|
| Bayer ordered | 1.2 to 2.7 percent | baseline |
| Floyd Steinberg, per frame | 15 to 26 percent | 3 to 7 dB better |

**Nine to eighteen times fewer transitions**, for a real but bounded loss of spatial quality. Our
own scrolling experiment landed in the same place independently, which is reassuring.

The literature also names the failure mode on the other side, which we should design for rather
than discover. Too few pixels toggling when the scene does change is called the dirty window
effect, and an ordered mask has the worst of it: a moving object drags across a threshold field
that is fixed in screen space, so the dot pattern stays put while the image slides under it.
Ordered dithering has low flicker and high dirty window; error diffusion has exactly the
reverse. Nothing in the literature solves both without motion compensation.

**A caution on the hysteresis I recommended.** It is a published technique, not an invention,
traceable from 1989 through to 2010, and it does buy a further two to four times. But it has
three documented failure modes, all from freezing pixels without regard to the halftone
structure: an edge can leave a residual shadow that persists until the content changes
substantially, a slow gradient can never cross the threshold at all so the scene simply stops
updating, and freezing part of a region while updating the rest destroys the dot dispersion and
leaves visible dirty blocks. The published fix is to pick the dead band at the knee of a
measured rate against distortion curve rather than by taste. So: implement it, but behind a
number we measured, and force it off after any clean redraw.

**One thing to avoid.** Spatiotemporal blue noise, the current state of the art in graphics, is
built to make each pixel's threshold change every frame so that a temporal filter converges
quickly. On a panel where every threshold change is a physical particle transition, that is
close to the worst possible objective. Take the spatial mask from that line of work, which
fixes the visible crosshatch of a Bayer pattern for free, and leave the temporal machinery.

## Sources worth keeping

E Ink's own FAQ on animation rates. The Modos Caster Verilog, which is the clearest published
description of per pixel e-paper state machines and early cancellation. The mainline Rockchip
EBC driver, whose scheduler documents exactly when concurrent regions collide and when they do
not. geekmaster's instrumented Kindle measurements from 2012. The EPD_Painter project from 2026.
Onyx's own SDK documentation of their update modes. FBInk's mode tables. And the device's own
kernel, which turned out to be the best source of all.
