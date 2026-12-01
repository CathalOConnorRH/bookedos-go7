# BOOX Go 7 e-ink capability matrix, as verified by this project (repo evidence only, 2026-10-25)

Read-only survey of the tree; the device was not touched. Status labels: VERIFIED (measured on the device, where and
when given), CODE (present in code, not verified), ABSENT, UNKNOWN. Sources: FU = reports/refresh-latency-followup-2026-10-18.md,
RL = reports/refresh-latency-2026-10-18.md, CAP = docs/EINK-REFRESH-CAPABILITIES.md, ARCH = docs/refresh-architecture-2026-09-25.md,
DCD = reports/dark-clean-2026-09-28-driver/STATE.md, ENC = reports/go7-epd-mode-encoding.md, EB = tools/epdbridge/cleanbuild/epdbridge.c.
One derived item: tools/waveform/wbfdecode.py run read-only on tools/waveform/eink_waveform_greyclean_mid.wbf (md5 a9a7c642, the device file per FU §0).

## 0. Two conflicts to read first
Frame period: 11.25 ms (90 Hz, device tree: EB:89-91, CAP:43); 85 Hz in the waveform header; 11.9 ms "84 fps" (RL §1); 12.04 ms /
83.1 fps derived from GC16 = 28 x 12.04 = 337 ms (FU §1, the latest and most direct); DSI fps=90 (audit-2026-10-09/VSYNC.md:35-38).
Stale per-mode numbers in the EB header (EB:92-96) date from the wrong 13.3-inch fallback waveform; use the wave_ms table at EB:822-842.

## 1. Partial (region) refresh
| item | status | evidence |
|---|---|---|
| partial refresh exists (update_mode 0 partial, 1 full) | VERIFIED 09-14 to 09-24 | CAP:29; EB:61-63 |
| no alignment required by the ioctl; the daemon rounds boxes to 8 px | VERIFIED 09-24 | CAP:34; ARCH:86; EB:1134, 8071 |
| a partial skips unchanged pixels (driver diffs the high nibble per 8-byte word; no differing word = dropped, no LUT); full skips the diff | VERIFIED (kernel disassembly) | DCD:22-26; CAP:15 |
| GC16 partial over unchanged content drives 0 frames; regal family drives every pixel | VERIFIED 09-24 | CAP:15, 29, 48-58 |
| full mode may be widened to the whole screen by the driver; GC16 + flag 0x8000 with update_mode 0 confines a full merge to the rect (29 frames) | confinement VERIFIED 09-24 | CAP:179-180, 228-232 |
| A2 (request 4) with update_mode 0 runs as a full-mode pass: status 11, every pixel of its box driven (16 frames at cut 0 over unchanged content). ebc flag 8 does the same to a GC16 partial (29 frames). The update after A2 or DU is NOT forced full (GC16 partial after either: 0 frames). go7-lineage's epd_policy.c rule "full after A2/DU" does not hold for this driver | VERIFIED 11-14 (tools/epdbridge/mprobe.c, rc checked, cut_frame_num 0) | lab notes 2026-11-14 |
| mode 12 cannot be confined: whole-screen DU full then GC16 full widened | VERIFIED 09-24 | CAP:219-227 |
| request 6 under file 0x19 is regal to the kernel (update_mode forced full, AA V2 edge pass) | VERIFIED 09-29 | DCD:97-101, 125-130, 458-461 |
| region size does not change duration (whole panel rescanned per frame) | VERIFIED | ARCH:109 |
| non-overlapping regions drive concurrently: ~75 updates/s for 32 px tiles non-blocking; one region at a time 7.4/s | VERIFIED 09-18 | ARCH:109; EB:713-716 |
| max regions: no hard number; epdc_active_luts is a 64-slot bitmap; daemon caps tiles at ink_luts=64, tracks infl[8] | CODE | ARCH:32; EB:1547, 3484, 716 |
| overlap: an update landing on a driving partial abandons it (13 of 29 frames); stacked updates have wedged the controller (status 11), recovered via reset_test | VERIFIED 09-14 | EB:5646-5674, 5859-5904; CAP:35 |
| update schemes CMD_SCHEME 0x7006 (0 snapshot, 1 queue = default, 2 queue-and-merge); scheme 2 gave no latency gain | CODE | EB:72-78, 5592-5612; reports/latency/ROUND2.md:55 |
| daemon worker queue UQ_N=3, merges up to 320 px; the driver reads the frame at ioctl time | CODE | EB:5487-5489, 5569-5590 |

## 2. Waveform modes by driver request number
Request-to-slot: stock file (version 0x58, row 11): 1>1 DU, 2>2 GC16, 4>6 A2, 5>4 GLR16, 15>9 GLR16NM, 16>10 GLR16PLUS, 6>-1 (GC16
fallback) (DCD:33-35). Modified installed file (version 0x19, row 7): 0>0, 1>1, 2>2, 4>6, 5>4, 6>5, 7>3, 8>7, 14>0, 15>9, 16>8;
plain spare slots 3 and 7; regal slots 4, 5, 8, 9 (DCD:462-463). Installed: greyclean_mid (md5 a9a7c642), loaded at boot (FU:13).
Frame counts at band 8 (24-27 C): stock slots 0-10 [75,16,29,23,23,1,8,1,29,29,45]; installed [75,16,29,29,23,29,8,29,45,29,45].

| req | slot | role | frames | measured | stock/ours | evidence |
|---|---|---|---|---|---|---|
| 0 | 0 | INIT | 75 | ~930 ms | stock | CAP:50 |
| 1 | 1 | DU (EB's WAVE_A2) | 16 (13 at cut 3) | 184 ms (149 at cut 3) | stock | EB:815; RL/FU |
| 2 | 2 | GC16 | 29 | 337 ms (28 x 12.04); 354 full screen | stock | EB:816; FU:54-56 |
| 4 | 6 | A2 (WAVE_A2_REAL) | 8 in file; 6.3-8.3 fr at cut 3 (80-103 ms); 31.5 fr / 405 ms at cut 0 | stock | EB:817-820; ARCH:50 |
| 5 | 4 | GLR16 regal (with 0x8000) | 23 | 266-330 ms | stock (kernel zeroes 0>0, 30>30) | EB:818; CAP:55, 176 |
| 6 | 5 | dark blink / grey clean variant | 29 | 29 fr VERIFIED 09-29 | ours | EB:1407-1408; DCD:113-119 |
| 7 | 3 | dark quick grey clean (dark_clean_req=7) | 29 | 336-339 ms | ours | RL:16-17; DCD:417-446 |
| 8 | 7 | dark turn / quiet table (dark_req=8): 0>0 4 B at the end, 30>0 20 B | 29 | 336-339 ms | ours | RL:16-17; DCD:209 |
| 12 | driver: DU full whole screen then GC16 full (Onyx DEEP_GC16) | DEEP_GC (wave_big) | 45 (16+29); deep_cut 3/6/8 = 42/39/37 | 515 ms full; 515-575 | stock driver behaviour | CAP:171-174; EB:1121-1126 |
| 15 | 9 | GLR16NM | 29 | 326-390 ms; 336-339 | stock (diagonal zeroed) | CAP:58, 177; RL:16 |
| 16 | 8 | GLR16PLUS | 45 | ~575 ms | stock data relocated | DCD:41-43; CAP:57 |
| 255 | | AUTO = GC16 | | | | EB:840 |
Temperature changes every slot: band 0 (0-3 C) GC16 103 frames, DU 53, INIT 109. cut_frame_num trims the end of a pass (DU 13/16 at 3;
A2 trimmed; deep 45/42/39/37 at 0/3/6/8, 9 skips updates; GC16 and the dark tables ignore it); boot value 3; daemon writes cut_normal 0
at rest, cut_stroke 5 while plotting (EB:886-894, 1121-1126, 2647-2653). Dither: flag 0x2000 is a 1-bit threshold, not a dither; the
dither/quant fields are ignored (CAP:30; ARCH:84, 137). No stock non-flashing cleanup (decoded: CAP:120-126). DU as pen wave unreliable
(2 of 5 strokes), A2 is the pen wave (ARCH:47, 169).

## 3. Full-screen clean and flash mechanisms
| mechanism | cost | status |
|---|---|---|
| request 12: DU full then GC16 full | 45 fr, 515-575 ms; 37 fr at deep_cut=8 | VERIFIED |
| GC16 full | 29 fr, 337-354 ms, flashes | VERIFIED |
| light_sys: deep pass then GC16 full (light_clean=2); clean_tiers sizes it; box_flash; pre_wipe | ~45+29 fr; Settings cold open settled 2.4-2.7 s | VERIFIED (perf-sweep REPORT) |
| dark grey clean: one update on request 7, full mode | 29 fr, 337 ms | VERIFIED |
| dark switch: one deep clean (switch_one) | 45 fr | CODE EB:1048-1053 |
| old three-pass dark push | 964-983 ms | VERIFIED 09-26, off now |
| confined regional flash GC16 + 0x8000 | 29 fr over the rect | VERIFIED 09-24 |
| INIT | 75 fr, ~930 ms | VERIFIED |
| panel_init / panel_clean / panel_last nodes: reading starts a whole-screen update; never read | driver code | CAP:182-184 |
| fp9931 supply tail 0.4-0.5 s after the last frame; blocks only the next update | VERIFIED | ARCH:32; RL:18-19 |
| clock-minute partial: one 40x48 GC16 partial + one supply cycle | VERIFIED 10-18 | FU:144-146 |

## 4. Refresh completion signals
update_marker echoed in the kernel log (correlation only; EB:4239). Per-marker wait: ABSENT. SET_EBC_WAIT_ALL_UPDATE_COMPLETE: in the
kernel, never exercised. Flag 0x10000 DRIVE blocks for the drive's duration (ioctl time = submission spacing, not optical). Status node
/sys/class/sepdc/debug/status: epdctask_status 0/10/11, epdc_active_luts, all_frames_completed, frame[submitted:started:completed]
(global); each read dumps 12-30 kernel-log lines, one shared read per pass (EB:5617-5644). driver_busy() = status 11 (full passes only).
gate_tick opens on frame-counter advance (EB:5716-5756). Kernel log lines: waveform_clean_work_handler, fp9931_display_enable/disable,
onyx_epdc_put_last_image. Verify-and-repair re-sends a partial that drove under 7/10 of its frames (EB:5665-5714). Dma-buf fences: none
usable (fencepoll 35,853 polls, 0 not ready; FU §8.3). Frame completeness is known by content: settle 60 ms after the last flip.
Driver start latency 40-200 ms after the ioctl; idle panel first frame 45-58 ms (ROUND2:42-50). update_err stayed 0 (EB:6087-6092).

## 5. Queue depth and controller busy state
Observable: global frame counter, active-LUT bitmap, epdctask_status, all_frames_completed. Not observable: per-update completion, the
driver's queue depth. Stall: status 11 with no frame progress for 3 ticks, then reset_test (EB:5859-5904). No read-back of the scheme.
Unused nodes of unknown purpose: dump_list, submit_upd_work, time_test_level, update_disable, update_snapshot; debug_level = verbosity.

## 6. Display temperature
Ioctl temp field 0x1000 = read the sensor (used almost everywhere; 40 on narrow rects in refresh_rect, 24 on own pages). The driver
reports 24 C band 8 at boot; no sysfs panel temperature node exists. 14 bands exist and colder bands are longer (decoded). A fixed
temperature did not shorten first-frame latency (ROUND2:56). Policy: never touch u.temp (ARCH:131, 175).
11-14 sweep (tools/epdbridge/tprobe.c, GC16 full whole screen): temp 0x1000, 24, 2, 12, 40 C all ran 29 frames, ~370 ms. The driver
ignores the field; Onyx's device tree sets temp_deteck_enable[N] temp_deteck_from_pmic[N] (onyx_epdc_parse_dt, kmsg). Every update is
band 8 whatever the room. (wfprobe temps reads status 11 as "LOCKED": stale, status 11 is a full pass driving.)

## 7. Ghosting mitigation, hardware against this project
Driver: tables patched at load (GLR16 0>0 and 30>30 zeroed; GLR16NM diagonal zeroed; per-mode "part" tables); regal AA V2 edge pass on
regal slots only; no hardware ghost tracking beyond the per-pixel (current, previous) record. Project: the dark tables in slots 3, 5, 7;
ring marks OFF since 10-18 (every send carried them after fb_keep); ink_seen-seeded clean ring; dark_tiers, clean_tiers, box_flash,
ink_risk ledger, app_second, switch_one, fling_du's final clean. Ghosting is judged only by eye, by standing rule.

## 8. Geometry, DRM, SurfaceFlinger
1264x1680, 300 dpi (Android density 340), ED070KC5C1. Framebuffer XRGB pitch 1280; each fb dma-buf 8,601,600 B; GETFB2 absent (4.19).
Plane 89 the only plane with a buffer, flips 192>193>188 per composite. 3 client-target buffers; one GPU_TARGET pipe; PartialUpdate:false.
Kernel PRIME defect (reused GEM handle returns the previous dma-buf) fixed by fb_keep (FU:86-117). Content lands 2-6 ms before an
isolated flip, 8-38 ms after it inside bursts. The driver copies the current fb's buffer at the ioctl. SurfaceFlinger: stock GSI,
client composition for every layer (service call 1008), 40 Hz single mode; hardware vsync never released (events every 32 ms against
25 ms, mMoreSamplesNeeded=1; ~29 ms CPU/s). Vblank quirk: vblankoffdelay=-1 toggled the IRQ per event (373 RPMh IRQ/s); vblank_on=1
writes 0 (VERIFIED 10-19). Rotation: rendered into the same buffers; the daemon repaints the whole screen on a change.

## 9. Input devices
Touch IS56XX i2c 2-0055, protocol B, not grabbed; interrupt off at boot (daemon writes stylus_enable); was a wake source 514 times / 31 min
in 12 h before touch_sleep=1. input tap/swipe never reach the daemon (framework injection); tests use evdev writes. Pen: USI active pen
on the capacitive controller, pressure and tilt, raw 6760x9100 (~5.35 steps/px), 111-179 Hz, hover 73-577 ms before contact; pressure
range UNKNOWN. Buttons gpio-keys (rocker) grabbed and re-injected; qpnp_pon power grabbed; gpio-keys is a kernel wake source
(vol_wake=0 since 10-25). Hall sensor onyx-hall grabbed (close = power press, open = wakeup).

## 10. Measured latencies on record
Reader turn key to ioctl 140-200 ms (FU §6); swipe turn first panel frame 250-271 ms (p95 416-467), settled 571-585 (perf-sweep);
side-button turn first frame 307-355 ms; rapid turns coalesced. Handwriting kernel event to ioctl 2.6-4.6 ms (synthetic), ~13.5 ms to
ioctl return (09-18), 23 ms mean to first tile (10-16); pen first panel frame p50 71.7 / p95 78.6 ms (A2); pen down to first update
p50 7.3-7.5 ms (inknotes validation); continuous writing dead gap p50 41-42, p95 62-64 ms. Typing: first update p50 324 ms, p90 435 ms,
0.4 updates per letter (09-25); 6 updates in 13 s in a browser field (10-18). App open: Settings hot 78-106 ms, cold 604-620; tap to
first composite 364-366 ms; dark DU preview +509 ms after finger-up; GC16 clean +943 ms; settle work 26-43 ms; clock-minute partial
~30 ms after the frame; screencap 175-215 ms; deep clean 515 ms; GC16 337 ms. Optical readability is not measured anywhere.

## 11. Power facts on record
Screen-on idle ~80 mA at light 32 (settled); first runs 108-160 mA with instrument disagreement of 30 mA unexplained; preview A/B
inconclusive; vblank A/B: no measurable cost (3 mA under off, inside SE) while removing 340 jiffies/min and 373 to 40-60 IRQ/s;
standby Wi-Fi on 84-90 % suspended (RAs every ~50 s), off 96-98 %; night of 10-20: 97.7 % suspended, 23-70 mAh over 8 h; four days
~3.5 mA asleep inferred. Gauge: charge_counter 23.39 mAh steps, cc_soc corrects at rest; no battery-life figure claimed.

## 12. Tried and failed, rejected or reverted
SurfaceFlinger binary patch (blocked 10-02, stopped 10-09); debug.sf.latch_unsignaled=0, composition cache off, composer properties,
GPU clocks forced, cache slices off (no change; reverted; the cause was the PRIME defect); dark_wipe ("looks rough"); flash_changed
and the ink reset (rough); ring_marks (off 10-18); ring_pick (0); firmware RA filter (no change); light-mirror slot 5 (ghosting);
first GLD16 file (checksum; stuck logo), first GLD16 table, phase-2 erase, reset-4/6/7/8, agitation, uniform clean/push20/blink
(superseded by the grey clean); request 7 confined (worse sheets); dark_default (lost a blind A/B); 09-25 keys sc_count_fix/vfy_timing/
tail_hold/sc_heal/motion_fast/cut_live ("all of it is bad with actual usage"); idle scan 100 ms (missed bursts); DU pen wave; scheme 2,
DRIVE flag, fixed temperature (no start-latency gain); unknown high flag bits (latch a mode until reboot); mode 4 in motion (locks the
controller); pen_clean (0 frames); dark_skip_same (removed); compiling Settings to speed (no gain); idle_clean on any partial (random
refreshing; narrowed to drags).

## 13. Unknown, needs the device
Optical onset/settle per mode and any ghosting metric; behaviour at other temperature bands; pen pressure range; what requests 3, 9,
10, 11, 12 resolve to under 0x19; SET_EBC_WAIT_ALL_UPDATE_COMPLETE; the unused debug nodes; the 32 ms LUT-to-first-frame gap; the
source of the 32 ms vsync events; REAGL vs REAGL_PLUS residue; the vendor-tree PRIME confirmation; real-stylus validation of the 10-18
builds; the suspended 4 mA rail; whether /onyxconfig/waveform/waveform.wbf loads.

## Note Air6C
The repo targets the Go 7 only. The only Air6C material is reports/air6c-package-analysis.md (an encrypted OTA that could not be
decrypted; a 10.3-inch Kaleido 3 colour panel whose waveforms and timing would not port). No Air6C waveform, device tree, kernel,
binary, colour-panel code or measurement exists in the tree. Device-specific adapters for it cannot be written from this tree.
