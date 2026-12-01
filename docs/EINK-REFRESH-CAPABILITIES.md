# E Ink refresh: what this Go 7 actually exposes (2026-09-24)

The measurement step of the owner's content-aware refresh spec, done before any behavior changes. Everything below is
measured on the device, read from the kernel's own log, or decoded from the panel's waveform file with a validated
decoder. Nothing is inferred from other devices.

## Summary

1. There is **no dark-mode waveform (GLD16)** in this panel's file. The kernel says so: `gld16[-1]`.
2. **GLR16NM** (sent as mode 15) is the one grayscale mode that leaves a pixel that stays black, or stays white, completely
   undriven, in partial and full mode alike. It is the spec's "non-flashing GC16-class update". Nothing uses it today.
3. **Every mode that drives a pixel that stays black does so by swinging it toward white for 100 to 170 ms** (9 to 15
   frames) and back. There is no mild middle. So residue on a black background cannot be scrubbed without a flash of
   the area scrubbed: the dark strategy has to be prevention first, and small, rare, regional flashes second.
4. **GC16-class partial updates skip unchanged pixels** (0 frames driven on a static screen). A "regional QUALITY_PARTIAL
   cleanup" in GC16 of content that has not changed does nothing on this driver.
5. The app's current "clean" is mode 12, which the driver turns into Onyx's DEEP_GC16: a whole-screen DU pass, then GC16
   in full mode (45 frames, about 575 ms). GC16 full swings every black pixel toward white and back: the bright flash on
   dark screens. (First written here as GLR16PLUS; corrected below from the driver's code.)
6. Found while testing: the daemon's settle after an app-requested update can be judged "cut" and **re-sent in full mode
   (a GC16 flash)** when the app's request is matched to an earlier frame. The app now asks after its frame is up
   (InkScroll, the lab); the daemon side is for the system phase.

## The spec's measurement list

| Item | Finding |
|---|---|
| Interface | `/dev/ebc`, ioctl `0x700c` (SET_EBC_SEND_UPDATE), NXP mxcfb update struct reused by Onyx: rect, waveform_mode, update_mode, marker, temp, flags, dither, quant_bit, alt buffer (tools/epdbridge/ebcsend.c) |
| Partial / full | update_mode 0 / 1. Partial skips unchanged pixels for GC16-class modes; the Regal family (5, 12, 15, 16) drives every pixel in either |
| Flags honoured | 0x8000 USE_REGAL (set with mode 5); 0x2000 re-renders the region in 1 bit (text black, light backgrounds white). dither, quant_bit, FORCE_MONOCHROME and the alt buffer are ignored (measured 2026-09-15) |
| Waveform constants | See the table below: the kernel's names, the file's frame counts, and which number reaches which mode |
| Current selection | Daemon, for the reader: mode fast with live=0, so nothing is painted while frames arrive and a GC16 partial of the changed box goes out 180 ms after they stop; no periodic clean (selfclean_pkgs). App, through its ring: TEXT = GC16 partial, CLEAN = GC16 flag, sent as the big waveform (mode 12, GLR16PLUS, full), TICK = GLR16 partial |
| Framebuffer | DRM plane, 32 bpp XRGB, 1264 x 1680 portrait panel; the daemon polls the plane's fb_id about every 12 ms, maps the buffer and diffs it |
| Alignment | None required at the ioctl: 0,171 1264x1509 was accepted as sent. The daemon's own detector rounds to 8 |
| Collisions | An update arriving while another drives can abandon the first (a partial with a new frame composed during it drove 13 of 29 frames, 2026-09-14); the controller has wedged (status 11) on stacked updates. The daemon gates by waveform cost and polls status 11 |
| Temperature | The daemon sends temp 0x1000, the driver's own sensor. The file has 14 temperature ranges; the kernel's counts match range 8 (24 to 27 degC). Colder ranges run longer and flash longer (GC16 black to black: 51 toward-white frames at 0 to 3 degC) |
| Completion | Observable: `/sys/class/sepdc/debug/status` gives the active LUT slots and a panel frame counter; flag 0x10000 blocks until the update is done; SET_EBC_WAIT_ALL_UPDATE_COMPLETE exists |
| Vendor E Ink service | None on this GSI. The root daemon epdbridge is the only client of /dev/ebc; apps talk to it through a per-app ring file (epd_ring) |
| SurfaceFlinger / HWC | Stock GSI composition to the DRM plane, with no E Ink awareness; the daemon turns composed frames into panel updates |

## Waveform modes

Kernel table for this file (`520_VSH080_HS0E01_ED070KC5C1_VD1400-G_ONYX`, 85 Hz file, 90 Hz panel scan, 11.25 ms a
frame): `gc16[2] glr16[4] gld16[-1] a2[6] gcc16[-1] glrc16[-1] glr16nm[9] glr16plus[10]`.

Measured with ebcsend on a static band (scratchpad wmatrix.sh), frames driven on unchanged content, partial / full:

| Sent | File mode | Frames | Time | Unchanged, partial | Unchanged, full | Black stays black (full) | White stays white (full) |
|---|---|---|---|---|---|---|---|
| 0 | 0 INIT | 75 | ~930 ms | 0 | 75 | flash (B/W/B/W) | flash |
| 1 | 1 DU | 16 | ~180 to 240 ms | 16 (re-drives grays) | 16 | untouched | untouched |
| 2 | 2 GC16 | 29 | ~335 to 390 ms | 0 | 29 | flash, 11 frames white | flash |
| 3, 6 to 11 | GC16 class | 29 | ~390 ms | 0 | 29 | as GC16 | as GC16 |
| 4 | 6 A2 | 8 (+ the driver's own cleanup, 32 measured) | ~100 ms first pass | 16 | 32 | untouched | untouched |
| 5 | 4 GLR16 (Regal) | 23 | ~270 to 330 ms | 23 | 23 | flash, 9 frames white | untouched |
| 12 | DU full then GC16 full (DEEP_GC16) | 16 + 29 | ~575 ms | 45 | 45 | flash (GC16 full) | flash (GC16 full) |
| 16 | 10 GLR16PLUS | 45 | ~575 ms | 45 | 45 | flash, 15 frames white | untouched |
| 15 | 9 GLR16NM | 29 | ~390 ms | 29 (re-drives mid grays) | 29 | **untouched** | **untouched** |

The last two columns come from the decoded look-up tables (tools/waveform/wbfdecode.py, output in
reports/waveform-lut-decode-2026-09-24.txt). The decoder passed every check: the frame counts equal the kernel's exactly,
the two empty modes decode empty, DU and A2 never drive a level to itself, GC16 drives every mid gray to itself, and DU is
DC balanced at every temperature. Levels 0 = black and 30 = white were established from DU's own transitions.

GLR16NM's transitions for pixels that do change, room temperature (B toward black, W toward white, . none):
white to black `.WWWWWWBBBBBBBBBBBBBBBBBBBBB.`, black to white `............WWWWWWWWWWWWWWW..`: a changed pixel is driven
hard to its target, an unchanged black or white one not at all. Mid grays that stay the same are re-driven (anti-aliased
text edges), which is why partial mode reports 29 frames on a static page.

Abstract modes, confirmed only:

- **FAST_MONO**: A2 (sent as 4) and DU (1). Both leave black and white alone and threshold grays.
- **FAST_GRAY**: none confirmed. No DU4-class mode exists; GLR16 (5) is the fastest grayscale mode but flashes black.
- **QUALITY_PARTIAL**: GC16 partial (2) on light content; GLR16NM (15) on dark content.
- **QUALITY_FULL**: GC16 full (2, full) and GLR16PLUS (12). Both flash black.
- **INIT**: 0, full only.

## The spec against this device

1. **Regional cleanup in QUALITY_PARTIAL** works only in the Regal family, which drives unchanged pixels. In GC16 it is a
   no-op for content that has not changed.
2. **Dark cleanup without a flash** does not exist in this file for pure black pixels. The ladder for dark screens becomes:
   paint every change in GLR16NM (no flash, strong drive of changed pixels), let debt build only from what that leaves,
   and spend a flash (GLR16PLUS or GC16 full) only on the tiles whose debt says so, when the user is idle.
3. **Light screens** have a real non-flashing cleanup: GLR16 and GLR16PLUS leave white untouched and only re-drive the
   text. Whether that removes enough residue is one of the lab's questions.
4. **FAST_MONO for interaction** already exists as the daemon's live path, which is off for the reader (live=0, the owner's
   choice). The reader paints once per settled change; the scheduler decides the waveform of that one paint and of the
   cleanups.
5. **The ghost model** needs before and after pixels: the app can read its own window (PixelCopy), the daemon reads the
   composed frame. Weights have to be set by eye, since residue is physical and no screenshot shows it.
6. **Dirty rectangles**: the daemon collapses a frame's changes into one box. Per-region updates remain a daemon job.

## The visual test (needs the owner's eyes)

`scripts/refresh-lab.sh` (about 5 minutes; one test with its number as the argument) runs the lab screen
(apps/reader, debug builds only: lab/RefreshLabActivity):

| Test | What it answers |
|---|---|
| 1 GC16 partial on the left half | control: expected to do nothing at all |
| 2 GLR16 (Regal) | cleanup by the fast Regal: flash? cleaner? |
| 3 GLR16NM | cleanup that never touches black: does it clean anything? |
| 4 GLR16PLUS full | the app's current clean, the bright flash reference |
| 5 GC16 full | the classic full clean |
| 6 INIT | the heaviest clean |
| 7 checkerboard | the spec's spatially balanced cleanup: half the pixels, then the other half, then the page |
| 8 Regal on a light page | the non-flashing light cleanup |
| 9 dark page turns, GLR16NM left, GC16 right | the waveform dark page turns and scroll landings should use |
| 10 light page turns, GLR16NM left, GC16 right | whether one waveform can serve both palettes |

Scores: for 1 to 8, flash (none / grey shimmer / bright white) and left against right (cleaner / same / worse); for 9
and 10, flash as the pages turn on each half, and which half is cleaner at the end.

## Endpoint contrast restoration (the owner's second spec, 2026-09-24)

FAST_DARK (GLR16NM, sent as 15, the non-flashing dark refresh the lab showed) is kept as it is. The question was whether
black and white can be brought back to full depth without a bright cleanup.

**Same-state re-drive: what the driver offers.** The interface has no force, same-state or refresh-current flag; the only
force is update_mode FULL (every pixel of the rectangle), and what a pixel whose value does not change then gets is the
waveform's own same-level entry. Decoded for every mode: a pixel that stays black or stays white gets nothing (DU, A2,
GLR16NM) or a swing to the other end and back (GC16, GLR16, GLR16PLUS, INIT), which is the flash. No vendor entry pushes a
same-state endpoint deeper without that swing. The one near-endpoint entry with no opposite drive, DU's 2 to 0 (4 frames
toward black), could only be reached by first moving the driver's record of the pixel to 2 undriven, and every use
would leave a net same-polarity pulse (+4 frames): excluded by the spec, not pursued.

**Every changed endpoint already gets full drive.** Black to white is 15 frames toward white in DU, GC16, GLR16,
GLR16NM and GLR16PLUS alike; white to black is 15 toward black, and in GLR16NM 6 toward white then 21 toward black, the
most of any mode. So FAST_DARK's shallower blacks and dimmer whites are the pixels it never touches: a pixel that stays
black or white across updates, which the original clean re-drove through its flash every time.

**What restores them without a flash: the spatially balanced settle.** A few endpoint pixels at a time, spread by a 4 x 4
ordered pattern, are drawn at the other endpoint for one step and put back the next, each step an ordinary GLR16NM partial
through the app's own channel. Each re-driven pixel gets the vendor's balanced pair (black: 15 toward white, then 6 and
21 toward black; white: the reverse), so after all the groups every endpoint pixel has had a full swing, the reset the
original clean gave, while at any moment only 1/N of them stand at the other end: a dim glow, not a flash. Greys between
the thresholds (anti-aliased edges) are never touched. Lab: `--es settle N:WAVE:BLACK:WHITE:GAP --es on left|right|all`.

Measured (lab, left half 632 x 1590 of the dark test screen, 24 / 232: 733,839 black endpoints, 66,211 white, 204,830 grey):
N = 4 in GLR16NM is 5 updates, 2.0 to 2.8 s in all, each step one `app quality update wave=15 full=0 0,90 632x1590 (frame 1)`,
none painted by the daemon's GC16 settle and none cut, at every gap tried after a step's expected end (0, 20, 40, 80, 120,
200 ms). The pace is set by the daemon: it gates waveforms it does not know, 15 among them, at 0.75 s against GLR16NM's
326 ms. Inside epdbridge the settle could start at each update's completion (the driver's own wait, flag 0x10000).

**Found on the way, for the system phase:**
- The driver takes an update's frame from the display client epdbridge holds: another process's updates, or any update
  with epdbridge stopped, carry no frame (`currentAddressFb (null)` in the driver's log). The settle's final home is in
  epdbridge; tools/epdbridge/epsettle.c is its reference and does not work standalone.
- epdbridge gates mode 15 at 0.75 s (wave_gate's catch-all); GLR16NM costs 326 ms.
- epdbridge's own settle after an update the app asked for can be judged cut when the next change lands within about
  1.3 s, and is then re-sent in full (a GC16 flash): 7 in 12 dark page turns at 1.2 s apart, none at 1.8 s.
  Why, from epdbridge.c (review of 24q, verified): nothing clears `dirty` after a ring send, so once the app's GLR16NM
  pass has driven (gate_tick opens at 29 frames) the settle block sends its own GC16 partial of the detected change. The
  driver already holds that picture: 0 frames. It is gated about 0.35 s and armed for verify; at vfy_sent + 0.8 s,
  verify_tick judges it cut when a frame landed meanwhile and fewer than 20 frames were counted, which the next turn's
  pass (a frame, then its request about 0.1 s later) gives. vfy_attempt is never reset per settle, so the 4th such false
  cut re-sends refresh_rect(wave_big, full): GC16 full, a flash about every 4th turn. The light is not affected (there the
  settle drives its 29 frames). A turn asked in the 0.35 s gate also waits into the supply's off tail, where a cut
  GLR16NM paint is re-sent as GC16 full too. The fix, all in epdbridge: an app's partial is the settle of its box (the
  settle block sends nothing for a region inside it, arms no gate and no verify); refresh_rect resets vfy_attempt when a
  settle arms verify; ering_quality_tick holds a partial out of the off tail (t - sc_off_mono >= 0.2, as sc_tick does).

The visual comparison of A (the original clean), B (FAST_DARK) and C (FAST_DARK plus the settle, several variants) is
scripts/endpoint-lab.sh, for the owner's eyes.

## Corrections from the driver's own code (2026-09-24, workflow: LUT survey, driver search, adversarial check)

Read from the kernel image and the waveform loader; marked where not yet measured on the panel.

- **Mode 12 is not GLR16PLUS.** Every update path rewrites user mode 12 into a whole-screen DU full pass, then the
  caller's update as GC16 in full mode: Onyx's DEEP_GC16. 16 + 29 frames = the 45 measured, the same count as GLR16PLUS,
  which is why the frame count could not tell them apart. So the app's clean (CLEAN, the daemon's wave_big=12) is DU then
  GC16 full, and user 16 is the GLR16PLUS mode. The summary's item 5 and the table's "12, 16" row are wrong on this point.
- **The kernel patches the file's tables at load:** GLR16 (5) gets 0 to 0 and 30 to 30 zeroed (black and white that stay
  put are undriven at runtime, not flashed as the file says); GLR16NM (15) gets its whole diagonal zeroed (unchanged mid
  greys are not re-driven either; its 29 frames on a still page are the pass, not drive); GLR16PLUS (16) keeps 0 to 0,
  its flash. Every mode also gets a "part" table with the diagonal zeroed, which partial updates read.
- **Flag 0x8000 on any waveform** forces the full merge over exactly the rectangle sent (no enlargement): the one way to
  re-drive a sub-rectangle as it stands. A plain update_mode 1 may be widened to the whole screen. Neither measured yet.
- **No ioctl or node re-drives the current image without a waveform's same-level entries:** 0x700b only stops queued
  updates of different waveforms merging; panel_init, panel_clean and panel_last are read-only, and READING one starts a
  whole-screen update (INIT; a synthetic 30-frame black and white shake, waveform 14; GC16 full of the last frame). Do not
  cat them casually.
- **A flash-free black push does exist in the tables, three steps:** DU 0 to X (undriven), A2 X to 30 (undriven, A2 never
  drives a grey source), then 30 to 0 in DU, GC16, GLR16 or GLR16PLUS: 15 frames toward black only at room temperature.
  It is a net same-polarity pulse (+15 frames per use; +52 in the cold), the kind the endpoint spec rules out, and it has
  not been tried on the panel. No white-side equivalent exists except through levels 1 and 3, which the controller never
  assigns (it keeps the luma's top four bits).

## Ladder: black depth by waveform (the owner's eyes, 2026-09-24)

Four solid stripes, white to black, each by one waveform through the app's channel, all cleaned together first
(scripts/ladder-lab.sh black). Deepest first: **GLR16PLUS, GLR16NM, GC16, Regal**, and "it took a lot of staring to
identify": for a pixel that changes, the waveforms land nearly the same black, and GLR16NM (FAST_DARK) is second. The
deeper black of the original clean in the A/B test therefore comes from re-driving pixels that were already black through
a swing and back, which is its flash, not from a better transition.

## Controlled for the light (the owner's eyes, 2026-09-24)

The ladder repeated with every waveform moved to another stripe (ORDER="16 5 15 2"): the third stripe looked deepest
again, whatever painted it. The rankings above followed the position on the glass (the frontlight and the viewing angle),
not the waveform: for a pixel that changes, the four land the same black to the eye.

Test 1 of the endpoint lab mirrored (SIDE=right, the original clean on the right half):

| Run | Clean on | Deeper black | Whiter text |
|---|---|---|---|
| first | left | left | right (FAST_DARK) |
| mirrored | right | left | left (FAST_DARK) |

Black follows the side of the glass, not the refresh: the original clean and FAST_DARK reach the same black to the eye.
White text follows the refresh: FAST_DARK's is whiter, on either side. So on a freshly painted dark screen FAST_DARK
(GLR16NM) is as dark as the original clean and whiter, with no flash, and a contrast settle has nothing to restore; the
settle's dimmer text in the A/B/C run fits its re-driving the text, and its "right half darker" the light. What stays
open is time: whether FAST_DARK's screen holds up over many updates without any clean (residue, drift), untested here.
Every comparison from now on is run both ways round.

## Correction: the original clean cannot be confined to half the screen (2026-09-24, late)

The owner saw the drift lab's "left half" clean flash the whole screen. The driver's own log (debug_level 1) shows why: mode 12
sent for the left half goes out as a DU full pass over the whole screen (`upd_rect [l=0, t=0, w=1264, h=1680] update_mode[1]
waveform_mode[1] flags[0x100000]`), then GC16 full for the half, which the driver widens to the whole screen as well. So the
endpoint lab's test 1 and its mirrored run cleaned BOTH halves, and the conclusions drawn from them in "Controlled for the
light" above (the same black, whiter text with FAST_DARK) are withdrawn: those runs compared nothing. The ladder stands (its
stripes were plain partial updates, each confined to its stripe).

The clean that can be confined: GC16 with flag 0x8000 (USE_REGAL) and update_mode 0. The driver queues it as sent (left
half, update_mode 0) and runs its full merge over exactly that rectangle: 29 frames on a still page, where a plain GC16
partial drives 0 (measured twice each). That is the original clean's own GC16 pass, without the whole-screen DU pass, and
the one way to flash only a region: the spec's regional cleanup. The app cannot ask it yet (the daemon sets 0x8000 only
for mode 5): a system-phase item. The lab scripts now use it (drift-lab.sh, endpoint-lab.sh test 1).

## Drift: 80 dark page turns with no clean (the owner's eyes, 2026-09-24, both ways round)

scripts/drift-lab.sh: both halves the same dark book page, one whole-page clean, then 80 pages turned in GLR16NM only
(81 painted each run; the two runs' only re-sends were at the very start, before the turns), then a clean confined to one
half (GC16 + 0x8000, checked in the driver's log each time) and the halves compared.

| Run | Cleaned half | the owner |
|---|---|---|
| left | left | the right half (80 turns, no clean) looks cleaner |
| right | right | the left half (80 turns, no clean) looks good |

The half with no clean held up whichever side it was on. After a long run of page turns, the dark refresh is at least as
clean as a freshly cleaned screen: dark pages need no periodic clean, which is how the reader now runs (EpdBridgeBackend
.waveFor: the periodic "Flash-clean the page" is the dark refresh on dark pages).


## The dark clean: a black push with nothing bright (2026-09-26, afternoon)

The owner, after real use of 24q's dark refresh had been rolled back and then re-installed by the day's sweep build: "in dark
mode there's a lot of artifacts when changing pages. Is there a quick clean cycle to have that reduced that's not bright
white but keeps the bg nice and very dark?"

What the tables allow. No mode re-drives a pixel that stays black without the swing to white (the flash): the same-level
entries are nothing (DU, A2, GLR16NM) or the swing (GC16 and the rest). But the driver's record of a pixel can be moved
without a drive, and the decoded file (tools/waveform/wbfdecode.py, checked at all 14 temperature ranges) gives one path
round: DU black to grey 16 is undriven; A2 grey 16 to white is undriven; GC16 white to black is a straight push toward
black (15 frames at 24 to 27 C, 52 at 0 C) with not one frame toward white, and so is DU's. Three passes over the box
therefore give every near-black pixel one full push to black, which is the half of the flash that cleans a dark page,
and nothing else moves: the text and its anti-aliased edges are never in the mask, so their record never changes and
they get no drive at all.

How epdbridge does it (dark_clean_tick, final build 07db2e7e of 2026-09-26; ring flag bit 2, key dark_clean, default on):
1. The box is taken from the reader's request (the whole page). The clean starts no sooner than 0.3 s after the request
   (the app's own frame after it has landed by then), after the settle that paints the page, with the driver idle and
   nothing queued in it, and never with the pen down.
2. Pass 1: the box is copied from the plane buffer, every pixel with all three channels under 16 (the driver keeps the
   luma's top four bits, so that is its level 0) is painted 0x88 (level 16), and the box is sent in DU, partial. The
   paint stays in the plane until the driver's task is seen running (status 10 or 11), or 0.3 s, or the plane flips to
   another buffer, and is then taken out pixel by pixel where the value is still the paint's own (a pixel the app drew
   over meanwhile is left as drawn). The driver reads the plane when its task starts, up to 200 ms after the ioctl,
   not during it: the first build put the paint back right after the ioctl and the driver saw no change and dropped
   the pass on most runs.
3. Pass 2: the same with white, painted 0xFE (level 30, and not the 0xFF a frame's own white is, so the paint can be
   told from the app's pixels) in A2. The mask can only shrink: a pixel the app changed meanwhile is left with its
   record at grey, from which every transition to the new frame is an ordinary one, while a pixel newly black would be
   driven white by A2 if it were added.
4. Pass 3: the frame as it is, GC16 partial: the masked pixels go from white to black in the driver's record, the drive
   the tables promise; anything else the app changed meanwhile is painted with GC16's greys. Its 29 frames are the
   proof the chain held (a GC16 partial with nothing changed drives 0).
5. Between passes the driver's task status is waited on, not a timer: sent on a fixed 250 ms, pass 2 went out before
   pass 1 had begun to drive. A flip before the task started means the driver read the new buffer, without the paint,
   and dropped the pass: it is made again at once from the frame as it is then (once per pass). The settle, the
   quality box, the verify pass and the supply guard stand aside while it runs, and the guard's and the verify pass's
   pending records are dropped at its start. Every pass is logged (wave, pixels masked, buffer, seen driving or not,
   frames, time), and the clean as a whole ("dark clean 0,0 1264x1680: N pixels pushed to black; passes drove 16, 16
   and 29 frames in 964 ms").

What the app sends (BookedReader from 2026-09-26c, EpdBridgeBackend.waveFor): on dark pages a CLEAN is the GC16 wave
byte with flag 4 and no flash flag, so a daemon that does not know the flag paints the old flash. Every CLEAN is one:
the periodic "Flash-clean the page" (its hint says so on dark pages), the residue cleans after a dialog, a popup, the
keyboard or a toast, a screen return, and "Clean the screen". FLASH is the white flash in either palette and is offered
by name on dark pages as "Flash the screen" beside it. Turns are the daemon's GC16 settle in either palette, as before
2026-09-24: the 24q dark refresh (GLR16NM asked on every turn) is gone.

On the Go 7 (dark, a throwaway Alice, 17 taps 2 s apart, the periodic clean every 8; reader 26e, daemon 07db2e7e):
every turn "left to the settle"; each periodic clean three "dark" sends (DU, A2, GC16) over 0,0 1264x1680 and then
settles only, no full-mode re-send, no whole-screen strips; the daemon's passes drove 16, 16 and 29 frames in 964 and
983 ms (about 2.03 to 2.08 million of the 2.12 million pixels masked, that is the whole background); the reader's 579
unit tests pin the request bytes. The four builds before that one are in reports/dark-clean-2026-09-26/STATE.md, each
with what the unit showed wrong (a pass sent before the last had started, a whole-box restore over a fresh frame, the
request taken for the pen's tiles, the driver's late read of the plane).

Not tried by eye yet: the owner's verdict after real reading is the test that counts (the lab's numbers did not predict his
09-25 verdict on the dark refresh).
