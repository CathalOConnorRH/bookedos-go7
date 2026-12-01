# Pen latency plan

Produced 2026-09-09 by a 123-agent offline investigation with adversarial
verification. Every claim here survived three independent verifiers trying to refute it.
Nothing in it was measured on the device by those agents; they read source, kernel and images only.

# Pen latency plan, Boox Go 7 Gen II under LineageOS GSI

## Measurement protocol P (every number below must be taken this way)

A measurement on this driver is valid only if all six hold. Anything else is a false pass.

1. **In-daemon, not standalone.** A standalone process gets updates that are accepted and drive nothing. Every timing sample comes from inside the running epdbridge.
2. **Content actually changed.** The driver diffs the rectangle and skips a no-op. A real stroke qualifies; a repeated test pattern does not. Never reuse the same rectangle+colour across A/B arms.
3. **Duration, not the frame counter.** Time the `ioctl` with `UPD_FLAG_DRIVE` (0x10000) set. That flag is a wait-for-completion, not a commit (`refresh_rect` at epdbridge.c:1489 drives the whole device with flags 0). `ebc_frames()` (epdbridge.c:1034) is a corroborating signal only: it has moved in some runs and not others under identical input.
4. **Two independent signals.** A pass needs the duration change AND a driver-side statement of what mode ran (dmesg `waveform_mode_index`). Duration alone can move for unrelated reasons.
5. **Arms alternated.** A-B-A-B, never A-then-B, and both arms on the same handwriting task.
6. **Record the banner.** Loaded waveform file, `frame_rate=`, `mode_num=`, and ambient temp bin from dmesg go in the same log block as the samples.

Frames-to-ms on this device is **frames x 11.25 ms**, not /75 and not /85. The panel scans at 90 Hz regardless of the .wbf header; three independent boot-log measurements give 11.23 to 11.25 ms per frame end to end. Whether `cut_frame_num[3]` subtracts 3 frames per update is unresolved, so every prediction below carries a plus-or-minus 34 ms band.

---

## A. Safe now

Source and doc changes that touch only the pen path or nothing at all. None of these send a new value to the panel. All are Mac-side edits plus, where noted, a binary push and `stop epdbridge; start epdbridge`. No reboot risk.

**A1. Fix the two places that say A2 is mode 6.** `apps/epdsettings/app/src/main/java/com/bookedos/epdsettings/MainActivity.kt:261` offers `"A2" to 6`. User mode 6 is GLD16: on the file loaded today it resolves to file mode 5, 33 frames, about 371 ms, which is **slower than the current default**, and after the flash it maps to -1 and silently becomes GC16. Change to 4. Same correction at GSI-STATE.md:1197-1199 and in docs/EINK-PERFORMANCE-RESEARCH.md.
*Why it helps:* today, tapping the "A2" button on the settings screen makes writing roughly 1.7x slower. This is the only change here that a user can already trigger.
*Verify:* read back the shipped string from the APK; no device measurement needed.
*Down:* no. *Undo:* revert the constant, rebuild APK.

**A2. Clamp the waveform config keys.** `wave_pen`, `wave_live`, `wave_small` are parsed with bare `atoi` at epdbridge.c:513-519 with no upper bound, and `--wave-live`/`--wave-small` at :1555-1556 likewise. Restrict to `{1, 2, 4, 5, 255}`.
*Why:* user modes 15 and 16 currently resolve to file indices 9 and 8 in an 8-mode file. Out-of-range with unverified consequence, on a device that has been wedged three times today. Abstaining costs nothing since the daemon uses 1, 2, 5, 255.
*Verify:* set `wave_pen=15` in epd.conf, confirm the daemon logs a rejection and keeps the old value. Cannot false-pass: the driver is never reached.
*Down:* no. *Undo:* revert.

**A3. Correct the arithmetic in the docs.** Replace every /75 and /85 divisor in docs/EINK-PERFORMANCE-RESEARCH.md (tables at lines 69-72 and 99-105) with x 11.25 ms. Delete the "two single-frame modes / 11.8 ms / Dasung one-pulse" claim there and at GSI-STATE.md:1181, 1491, 1583, 1858. Modes 5 and 7 of the correct file are one frame of 1024 all-zero LUT cells sharing one 20-byte block at file offset 0x2cfda, and no user mode reaches them under mode_version 0x58. **Keep** the 11.8 ms figure where it is used as the frame period in the band-staggering design (research doc lines 27, 286; GSI-STATE:1247) but restate it as 11.25 ms.
*Why:* the whole fast-pen plan was aimed at a 12 ms update that does not exist. Leaving the claim standing guarantees someone re-derives the wrong target.
*Down:* no.

**A4. Build the latency instrument, gated behind `measure_pen=1`.** Two counters that mean something, replacing the 97% figure:
- Per-update: set `UPD_FLAG_DRIVE` on pen-path updates only when `measure_pen=1`, time the ioctl, log wall ms plus the mode sent. This is the only honest per-update duration available; it blocks the main loop for the waveform duration, which is why it stays behind a flag.
- Per-stroke (ink mode only): stamp the time when `ib_any` goes 0 to 1 (epdbridge.c:331 region), carry it to the flush that issues, publish median and worst ms over a 64-sample ring.

**A5. Retire the "held back" percentage.** `ink_deferred` (epdbridge.c:346, 350, 357) counts pen samples coalesced, not updates withheld: `ink_flush` fires once per EV_SYN while the pen is down (:413). At 111 to 179 Hz against a 100 to 250 ms update, 96% coalescing is arithmetic, not a defect, and the floor cannot go below about 94% by any scheduling. It is also structurally 0 with `worker=1` (the early return at :334-342 increments `ink_updates` unconditionally), so it is not comparable across settings. Relabel to "pen samples coalesced" and "stroke updates issued"; split the >220 px discard at :347 into its own counter; delete the percentage sentence at MainActivity.kt:318-320.
*Why:* `ink_tile` and the stroke waveform selector were both built to attack this number. They will look ineffective against it no matter how well they work.

**A6. Make the anim_assist term respect the ink override.** `live_now` at epdbridge.c:1634 ORs in `(anim_assist && burst >= anim_frames && ...)` with no ink condition, so with `ink=1` the general path can issue an A2 update over the same rectangle the ink path has in flight; `burst` is never reset at pen-down (:381-384). Correct scope is `&& !(cfg_ink && pen_down)`, not a bare `&& !pen_down` (which would stop app content reaching the panel during pen-driven page turns in reading apps). No-op at the shipped `ink=0` default.
*Verify:* with `ink=1`, log any refresh_rect call issued while `ib_any` is set; the count must be zero.
*Prerequisite for B2.* Note this closes only one direction: `ink_flush` still never reads `busy_until`, so a general update issued just before pen-down can still be running under the first ink flush. The complete fix registers both paths' rectangles in `infl[]`.

**A7. Make `marker` atomic.** Plain `unsigned` at epdbridge.c:918/:1275, incremented non-atomically from the worker (:944, outside `uq_m`) and the main thread (:1491). Confirmed as a data race in the shipped aarch64 binary (both sites compile to plain ldr/add/str at .data+0x44). Use `_Atomic unsigned`, not the queue mutex, which would put the worker lock on the main display path. **Not a blocker for anything**: the daemon never reads a marker back, issues only 0x700c and 0x7006, and already sends a duplicate marker on purpose from `guard_restore_now` (:1046). Ride it along with a build that is going out anyway; do not push for it alone.

---

## B. Needs a sitting

Batch these into one session where the owner can afford a reboot. Order matters. Each step's undo is `epd.conf` plus a daemon restart; only a controller wedge needs the reboot.

**Before starting:** read `scripts/gsi/stress-matrix2.sh` case G offline and establish what "waveform 4 locks it every run" (GSI-STATE.md:224) actually tested. If that was an in-motion full-screen sweep against unchanged content, it does not bear on a stroke-sized A2 update. If it was a legitimate reproduction, mode 4 does not go on the reading path at all and B1 stops here. This is the single unreconciled contradiction in the whole plan and it must be settled on the Mac, not on the device.

**B1. `wave_pen=4` (real A2). Biggest single win, ~2x.**
User mode 4 maps to file mode 6 on both the current file (row 7, 9 frames, about 101 ms) and the correct file (row 11), so it is flash-independent. Current `WAVE_A2=1` is DU, file mode 1, 19 frames, about 214 ms.
*Change:* `wave_pen=4` in `/data/local/onyx/epd.conf`. Config only, so it touches the pen path and nothing else. Do **not** change the `WAVE_A2` constant at epdbridge.c:73 yet: it is also used by the keyguard (:875), live/web modes (:865-869) and the residue tracking (:1510), and `wave_gate` (:1280-1281) compares by value, so a saved `wave_pen=1` would silently lose its 285 ms gate.
*Sequencing, mandatory:* A2 drives only pure black and pure white. Enter it from a white or two-tone page, and leave through a quality pass. The existing pen-up cleanup at :1666-1671 already does the GC16 exit; do not disable it during this test.
*Expect:* the driver's own A2 cleanup (`du_a2_clean_enable[Y] a2_clean_mode[2]`) has never fired under this GSI because we were sending DU. Watch for a doubled cleanup flash alongside epdbridge's `a2_ghost` pass. That is expected, not a failure.
*Verify (protocol P):* alternate `wave_pen=1` and `wave_pen=4` over four arms of the same handwriting task with `measure_pen=1`. Pass requires both: median ioctl duration drops from about 214 ms to about 101 ms (or 180 to 68 if `cut_frame_num` applies), and dmesg names a different `waveform_mode_index`. A duration change with no mode change in the log is not a pass.
*Down:* the reader is usable throughout unless mode 4 wedges the controller. *Undo:* delete the line, restart the daemon. Wedge: reboot.

**B2. Retune `pen_gate_ms` from B1's measured number.** Currently 285 (epdbridge.c:171), sized for DU by an observed collision (two stalls in ten seconds at 240 ms). If B1 measures about 101 ms, the gate can come down toward 130 to 150, which is where the update rate goes from 3.5/s to about 7/s. **This is the second half of B1's win and it is worth as much as B1 itself.** Step it down 285, 200, 160, 130, three minutes of real writing each, and stop one step above the first stall. Do not compute it from frame arithmetic; the gate exists to exceed the real duration plus driver overhead, and GC16 already measured 432 ms against 367 ms predicted, so 20 to 65 ms of overhead is real and unquantified for A2.
*Verify:* stall count from `health_tick`, plus the `measure_pen` duration histogram. A gate that produces zero stalls across three runs is the pass; one stall fails the step.
*Undo:* raise the value, restart.

**B3. `ink=1`, only after A6 and only once B1/B2 are settled.** Direct ink removes the pen-to-app-to-SurfaceFlinger-to-us leg; the panel cost is unchanged. Sweep `ink_tile` at 96, 64, 48 using A4's sample-to-panel median, not the coalescing counters. Expect the win to be one compositor round trip plus the app's own draw, which is real but smaller than one waveform.
*Known open risk:* `ink_segment` writes into SurfaceFlinger's buffer with no `screen_off`/`sleeping` guard, and whether the digitizer still reports BTN_TOUCH with the display off is unknown. Test with the screen on only.
*Undo:* `ink=0`, restart.

**B4. `worker=1` last, and only if B3's latency numbers justify it.** It needs A7 in the same build. Its header comment at epdbridge.c:899 is wrong and must be rewritten before anyone reasons from it again: 0x10000 is a wait-for-completion, not a commit, and the probe that produced that claim sampled the frame counter 36 ms into one arm and 762 ms into the other (epdbridge.c.broken-display:1784). The worker is still defensible on its actual merit, which is that it serialises and is paced by the controller instead of by our estimate. It must not be wired back into `refresh_rect`; that is what made scrolling text vanish.

**Not in this sitting:** update scheme changes. Schemes 0 to 3 are all accepted and none refuses an ordinary update, scheme 2's merge behaviour has never been measured here, and scheme 3 is SCHEME_HANDWRITE, which hard-rejects every non-handwrite update with no self-correction on this driver (epdc_ioctl 0x57c938). The fork-and-pipe scheme guard at epdbridge.c:1010-1060 is load-bearing and must not be removed.

---

## C. Gated on the waveform flash

The correct file is baked (`tools/waveform/eink_waveform.wbf`, 484,941 bytes, ED070KC5C1, mode_version 0x58, 11 modes) and `scripts/gsi/patch-los.py:198-210` writes it to `/waveform/eink_waveform.wbf`. Nothing is flashed yet.

**What the flash actually buys: fewer frames, not faster frames.** The panel clock is fixed at 90 Hz by the device tree (`qcom,mdss-dsi-panel-framerate = 90` in dtbo.img, both entries), and stock firmware runs the correct 85 Hz file at that same 90 Hz. The .wbf header rate is the rate the voltage doses were calibrated for, which is an image-quality variable, not a speed one.

| | today (13.3 in file) | after flash | delta |
|---|---|---|---|
| DU (user 1) | 19 fr, ~214 ms | 16 fr, ~180 ms | -34 ms |
| A2 (user 4) | 9 fr, ~101 ms | 8 fr, ~90 ms | -11 ms |
| GC16 (user 2) | 33 fr, ~371 ms | 29 fr, ~326 ms | -45 ms |
| fastest reachable | 9 fr | **8 fr** | there is no 1-frame mode |

**C1. Verify the flash with steps 1 and 2 of `tools/waveform-check.sh` only.** Step 1 (`dmesg | grep waveform file / frame_rate= / mode\[n\]`) is the authority on what loaded and what every mode costs. Step 2 checks the 484,941-byte file and its md5.
**Skip step 4.** `wfprobe` sweeps modes 0 to 15, which sends user modes 15 and 16, and it is a standalone process issuing updates against content it never changed. It cannot produce a valid number and it can send an out-of-range index. Correct the script to run steps 1 to 3 only, or run those steps by hand.

**C2. Re-read the per-mode frame table out of the boot log** and re-derive every ms figure as frames x 11.25. Do not carry today's numbers forward.

**C3. `wave_pen=4` stays correct.** Verified: map[4] = file 6 in both row 7 (today) and row 11 (post-flash). No revisit needed.

**C4. Re-check `WAVE_REGAL=5` after the flash.** `onyx_waveform_mode_swap_regal_and_regal_plus` (0x591000) swaps map[5] and map[16]; it had not run at either captured boot (no "swap." line, `gu_regal_enable[N]`), but its trigger is unknown, and row 11 has map[16] = 10. Grep the post-flash dmesg for "swap." before trusting mode 5.

**C5. User modes 15 and 16 become legal** (GLR16NM file 9, 29 frames, ~326 ms; GLR16PLUS file 10, 45 frames, ~506 ms). Both are GC16-class quality modes, not pen modes. Under mode_version 0x58 the row lookup is unambiguous (one matching row), unlike today's two rows both keyed 0x19 where the last match silently wins.

**C6. Re-run B2's gate sweep once after the flash.** A2 drops from 9 to 8 frames, which is inside the measurement noise, so expect the gate to stay where B2 left it. If it moves more than one step, something else changed and it needs explaining before it is kept.

**Not gated on the flash, contrary to the current notes:** the A2 fix, the gate retune, ink, and everything in section A. The flash is worth doing for calibration and for the 11 correct modes, but it is not where the pen latency is.

---

## D. Do not attempt

**Flag bits.**
- Never set flags bit 21 (0x200000). Traced: `__onyx_epdc_buf_put_queue` at kernel 0x577cf4 tests it, jumps to 0x5787f8, sets the global byte at ctx+0x2c2c, logs "set epdc shutdown!", and every later update returns -1 from a path the ioctl discards, so userspace sees success while the panel is dead. Two instructions in the whole image touch that byte and neither clears it. Reboot is the only recovery.
- The recorded "flags >= 0x400000 latch a bad mode" rule is very likely a misattribution: no test of any bit above 21 exists in that function, and the sweep at epdbridge.c.broken-display:1703-1706 tried 0x200000 immediately before them, so the larger values were measuring the already-latched state. Treat both as the same prohibition. Do not sweep the flag field again on this device.
- Do not write a positive "safe bits" allowlist. The daemon sets only 0x10000 and 0x8000; 0x8, 0x800, 0x4000 and 0x20000 could not be traced at all. Keep the rule negative.

**The handwrite path.** Every route into it was refuted independently: EPDC_FLAG_HANDWRITE as bit 18, bit 17 as a source-buffer selector, `mmap` returning a handwrite canvas, ioctl 0x701d as a buffer refill, ioctl 0x701f as a pen-down flag, and the exact stock update record. None survived. Scheme 3 hard-rejects normal updates on this driver with no auto-recovery, so a crash while holding it freezes the reader until reboot.

**`/sys/class/sepdc/debug/status` as a pen-loop pacing oracle.** Refuted. `ebc_frames()` is fine as the once-a-second health signal it already is.

**`pwrdown_delay` via SET_EBC_UPD_LIST_SIZE, and the hardware dither flag bits (0x8, 0x800, 0x2000, 0x4000).** Both refuted. The Y1 dither idea in particular was the argument for making A2's black-and-white precondition automatic; it does not hold.

**`a2probe` and standalone `wfprobe` timing.** Retire `tools/epdbridge/a2probe.c` and its binary. All four rows send PARTIAL against a screen the probe never wrote to, with the bridge stopped, no 0x10000, a 40-byte struct against the driver's 72, mode 1 mislabelled as A2, and `one()` returning the 0.5 s guard value for every no-op. Every mean it prints is contaminated. The "~200 ms full-screen A2, 5 updates a second is the hardware ceiling" sentence at GSI-STATE.md:1119-1122 rests on two of its 24 samples and should be struck. **`web_gate_ms=200` is unaffected** and stays: it was chosen from the live-bridge run table at GSI-STATE.md:1111-1118 (200 and 180 clean over three runs, 170 and below locking up), which is sound. Only the explanation attached to it was wrong.

**The 97% held-back ratio as a KPI.** See A5. It cannot go below about 94% while the panel takes 100 ms, and it reads 0% with the worker on.

**"Fixing" the 85 Hz header against the 90 Hz clock by changing panel timing.** Stock ships exactly that pairing. It is the vendor configuration.

**Re-running `wait_probe`.** The question it was built for is already answered from source: `refresh_rect` at :1489 never sets 0x10000 and drives everything the owner reads. Rewrite the comment at epdbridge.c:899 with an editor; do not re-measure it on the reader.

**Sending modes 5, 7, 15, 16, or anything above 16 "just to check", before or after the flash.** A mode that is accepted and drives nothing is precisely the failure that latched a bad state.

---

## Ordered by expected value

1. **B1 `wave_pen=4`** — about 2x, and it does not need the flash (blocked on reconciling the stress-matrix2 case G contradiction offline).
2. **B2 gate retune** — up to another 2x on update rate, entirely dependent on B1's measured number.
3. **A4/A5 instrument** — no speed at all, but nothing above can be honestly accepted without it, so it is built first.
4. **B3 `ink=1`** — one compositor round trip, real but smaller than one waveform.
5. **C flash** — 10 to 45 ms per update depending on mode, plus correct calibration and 11 real modes. Worth doing, not the pen win it was believed to be.
