# Zero-latency ink: plotter mode

Written 2026-09-09 after finger drawing was reported as delayed too. That single fact rules out
the pen digitizer, the pen waveform and the pen gate as the bottleneck. The delay is in how the
daemon turns any stroke into panel updates.

## What is actually happening today

Three causes, all in our own daemon, compounding:

1. **The live path is dead during a stroke.** Instrumented: every frame Android produced while a
   stroke was in progress was rejected by region detection (`dbg_noregion` 18 of 18). So no ink
   reaches the panel until the settle pass, which waits for frames to STOP, then 180 ms, then a
   383 ms quality update. About half a second after the finger or pen stops moving. That is the
   delay being felt, pen or finger.
2. **Direct ink was serialized.** `ink_segment()` already paints real pixels into the scanout
   buffer, but every rectangle went through one blocking worker at 127 to 184 ms each with
   merging. A moving nib produces rectangles faster than that, the queue backed up, boxes merged
   up to 320 px, and the line appeared in late chunks. "Completes after the fact."
3. **The compositor double-buffers.** Ink written into buffer A is absent from buffer B. The next
   update over that area, reading B, erased it.

The panel is frame-bound, not update-bound: every 11.25 ms frame drives every pixel, so any
number of non-overlapping regions can progress in the same frames. Serializing them threw that
away. Measured: one region at a time gives 8.4 updates/s; the panel can carry far more.

## The design

While a stroke is in progress, stop treating the panel as a display and treat it as a plotter.

- **Input straight from the digitizer and the touchscreen**, about 1 ms after contact. Never
  wait for Android to render, composite, or flip.
- **Stamp the segment into the scanout buffer AND into our own stroke mask** (one byte per
  panel pixel). The mask is the truth; the scanout buffer is whichever one is current.
- **Fixed 32 px tile grid.** A segment marks the tiles it crosses dirty. A dirty tile is
  submitted at once unless it is already in flight, in which case it is submitted again the
  moment its flight ends. Before every submit the tile is re-stamped from the mask, so a buffer
  flip can never erase ink.
- **Concurrent submission.** A small thread pool drives tiles with blocking updates so several
  are in flight at once and the controller advances them in the same frames. No queue, no
  merging, no chunks: each tile lands 127 ms after its own submission, and its first frames
  are visible well before that.
- **Pen up:** the existing quality pass repaints the stroke union from the app's own rendering,
  which replaces our ink with the app's line. The mask is cleared.
- **Finger:** the same scheduler, two policies. In apps listed as `draw_app=<pkg>` the finger
  is a pen: direct ink. Everywhere else the finger gets the eager path: tiles under recent
  movement are submitted on each Android frame, no region detection, no burst pacing, no fake
  ink. That is Android's own 30 to 50 ms plus the panel's first frames, instead of half a
  second.
- **Guards:** no finger ink while the pen is in range (palm), none with two contacts (pinch),
  none for a tap without movement, none for the eraser (eraser gets the eager path).

## What this should feel like

Submission about 1 ms after the input event. First visible darkening at the third or fourth
panel frame, 35 to 45 ms. Fully black at 127 ms. The lag is constant and short; it never grows
during a stroke because nothing queues. That is the same physics the stock firmware lives on.

## Settled on the device, 2026-09-10

**Submit mode was the whole game.** 100 non-overlapping A2 updates, content forced to change,
measured to panel completion:

| submit | wall | panel frames | updates/s |
|---|---|---|---|
| one blocking submitter | 13.4 s | 970 | 7.4 |
| eight blocking submitters | 8.5 s | 628 | 11.7 |
| **non-blocking** | **1.3 s** | **94** | **about 75** |

The driver merges queued non-overlapping regions into the same waveform pass, so a tile waits
at most one pass, never a queue of them. Blocking submits, which every earlier version used,
serialised that away. `ink_drive=0` is now the default; `ink_drive=1` keeps the blocking pool
for measurement only.

**Handwriting stroke through the plotter** (5.5 s, 32 px tiles, non-blocking): 44 to 46 tile
rectangles submitted, 432 to 452 panel frames during the stroke (the panel busy on essentially
every frame), worst submit 29 ms, nothing capped, no resets, update_err 0. Before today every
path delivered zero updates during a stroke.

**Finger** works through the same path: touchscreen `onyx_ts_istaric` on event5, raw
1263x1679 so the mapping is 1:1, protocol B parses, 163 tiles from one injected finger stroke
in the pad. The Stylus tab's pad is always a drawing surface for the finger;
`draw_app=com.google.android.keep` makes the finger a pen in Keep's drawing notes. Trade-off
there: a finger scroll in Keep's list leaves a black trail for about half a second until the
pen-up pass repaints it. `finger=eager` is the alternative (no fake ink, Android's own latency
plus the panel's first frames).

**Open:** the visible latency itself cannot be photographed; it rests on the first frames of a
two-tone waveform. Tile size (`ink_tile`, 16 to 128) is a runtime knob if a fast stroke ever
outruns the driver; at 32 px a handwriting stroke asks for about 8 rectangles a second against
a measured ceiling near 75.
