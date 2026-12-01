# BookedOS Predictive Refresh Engine: design and state specification

Started 2026-10-25 from the owner's specification. The device (BOOX Go 7, Android 17 generic image) was disconnected while
this was written: everything here is implemented and host-tested; nothing below is hardware-verified until the device
is back, and the engineering log at the end says which is which.

## 1. What exists, and what the engine is

The display daemon (`tools/epdbridge/cleanbuild/epdbridge.c`, one process, root, C) already is the refresh pipeline:
it finds every frame on the DRM plane, settles it, chooses a waveform per app mode and per situation (typing,
flings, pen strokes, dark theme, app switches, sleep) and drives the panel through the kernel's update ioctl. It has
per-app modes from E-Ink Settings, ghost control (the dark ring, periodic cleans), telemetry (the stats dump), and a
reversible key for every behaviour. That is the "existing refresh implementation" the specification requires as the
fallback, and it stays as it is.

The engine is a layer inside the same process, in one pure header (`engine.h`) fed by the daemon at three points:
each loop pass (signals in, a classification and a bounded policy out), each panel update sent (telemetry, the ghost
grid, the app profile), and a few lifecycle moments (app switch, sleep entry, config reload, a reset request). It
introduces no process, no IPC, no thread and no polling: it runs inside passes the daemon already makes.

Mapping of the specification's logical components onto this tree:

| specification | here |
|---|---|
| RefreshCoordinator, RefreshScheduler, DirtyRegionTracker | the daemon's settle, ring and send paths as they are (not duplicated); the engine only tunes their bounded knobs |
| DisplayCapabilityAdapter | `docs/refresh-engine/CAPABILITIES.md` (the matrix) and the daemon's existing probes of the driver (gld16_loaded, deep_frames, the update marker) |
| ActivityClassifier | `engine.h` eng_classify, deterministic, hysteretic |
| WaveformPolicyEngine | `engine.h` eng_policy: bounded values for existing keys (idle_ms, type_ms, fling_du, dark_switch_deep, clean cadence), by activity and goal |
| GhostingEstimator | `engine.h` eng_ghost_*: an 8 x 10 grid of partial-update counts and dark/light swings since the last clean |
| ApplicationProfileManager | `engine.h` eng_profile_*: 32 bounded aggregate records keyed by package, learned mode suggestion with evidence and hysteresis; E-Ink Settings' app= rules are the manual overrides and always win |
| RefreshTelemetry | `engine.h` eng_log ring of 96 decisions + counters in the stats dump + `engine_log` file for the Lab |
| RefreshSafetyController, EngineModeController | `engine.h` modes DISABLED, OBSERVE_ONLY, ADAPTIVE, SAFE_BASELINE; failure counters force SAFE_BASELINE |
| EngineStateStore, StateValidator, StateResetManager | `engine.h` codec: versioned, fingerprinted, checksummed record; atomic write by the daemon; quarantine on mismatch; reset by event |
| InputPredictionEngine | not implemented in this stage (Stage E of the staged plan); the daemon's existing early paints (type_live, fling_du, early_cap) stand |

## 2. Modes and controls

Keys (epd.conf from E-Ink Settings, or epd.override), reloaded within a second as every key is:

- `engine_mode` = `disabled` | `observe` | `adaptive` | `safe` (default `observe` until the device validates `adaptive`).
- `engine_goal` = `auto` | `speed` | `balanced` | `quality` (the user's Adaptive Refresh setting; `auto` = balanced with adaptation).
- `engine_mod_classify`, `engine_mod_ghost`, `engine_mod_profiles`, `engine_mod_adapt` = 0/1: each module separately.
- Reset: the E-Ink Settings event `SET engine_reset 1` (the daemon's existing event feed), or the key `engine_reset=1` once.

User setting "Adaptive Refresh" (Refresh tab of E-Ink Settings, device scope; as built 2026-10-25): Off | Auto | Speed |
Balanced | Quality. A goal writes `engine_mode=adaptive` + `engine_goal=<goal>`; Off writes `engine_mode=observe` (the engine
keeps feeding the Refresh Lab and changes nothing on the panel) or `disabled` when the Lab's "Engine telemetry" switch is
off; the Lab's "Safe baseline" switch writes `engine_mode=safe` over any choice. No `engine_goal` line is written while
Off, so Off + Safe baseline reads back as Off. Off leaves every other setting and all application data alone.

Semantics:
- DISABLED: the daemon runs exactly as before the engine; no classification, no telemetry, no state writes.
- OBSERVE_ONLY: classification, telemetry, ghost grid and profiles are kept; no key is changed.
- ADAPTIVE: as OBSERVE_ONLY plus the policy's bounded values applied to the daemon's keys; a learned app mode may be
  suggested when evidence suffices; the user's app= rule always wins.
- SAFE_BASELINE: the conservative verified values (no fling DU, switch deep clean on, typing cadence 300 ms, idle scan 40 ms),
  telemetry kept, reset and diagnostics available. Forced automatically after `engine_failures` >= 3 in a session or when
  the state file is invalid and `engine_mode` was `adaptive`.

Mode changes take effect at the next loop pass: the policy's values are withdrawn (the user's own key values restored),
pending engine-owned suggestions dropped; panel updates already handed to the kernel are never touched.

## 3. State categories

| category | owner | lifetime | size bound | reset |
|---|---|---|---|---|
| per-frame | the daemon's pass | one pass | fixed | n/a |
| per-interaction (classification, stroke, fling) | eng_classifier | until the activity changes or the app/display/mode changes | fixed struct | cleared on every invalidation |
| per-app aggregate (profile) | eng_profiles | session, persisted as aggregates | 32 x 160 B | `SET engine_reset` or state invalid |
| device capability | CAPABILITIES.md + probes at start | per build | n/a | n/a |
| persisted adaptive (profiles, ghost thresholds, generation) | state file | across restarts while valid | one 8 KB record | reset, quarantine |
| failure / rollback | eng_failures, fallback reason | session + persisted counter | ints | reset |
| diagnostic history | eng_log ring | session | 96 entries | reset |

Persisted record `/data/local/onyx/engine.state`: magic `BKRE`, schema version, byte size, fingerprint (device model,
panel w x h, schema: `go7:1264x1680:schema1`; the daemon build id was left out on purpose, a rebuild would otherwise
discard every learned profile while the CRC and schema already guard the layout), generation, mode at save, profiles, ghost thresholds, failure counter, CRC32 over
the record. Written atomically (`engine.state.tmp` + rename) only at safe boundaries: extreme-sleep entry, a loop pass
with changed profiles at most once per 10 minutes, a mode change, and a reset (which deletes the record instead). Never from the send path. On load: wrong
magic, version, size, fingerprint or CRC = the file is renamed `engine.state.bad` (one kept) and the engine starts from
defaults with `state_valid=0` and the reason recorded; `adaptive` then runs as `observe` until a new record is written
and validated by the next start. Nothing in the record is content: no text, strokes, screenshots or package-private data,
only package names of apps seen and counts.

## 4. Classification

Deterministic from signals the daemon already has: display off/sleeping, pen down/stroking, finger down/moved/vertical
and velocity, frames in the current burst and their age, time since last frame/touch/key/app switch, the app's mode
(reading/web/other), keyboard up and the typing rhythm, the change's share of the screen and its row bands, a
page-turn hint from the reader, grey share of the plane. Priority order: SLEEP, HANDWRITING (pen, at once), TEXT_INPUT,
PAGE_TURN (hint or a whole-screen change in a reading app within 1.2 s of a key or tap), FAST_SCROLL (vertical drag or
fling above 900 px/s or a frame burst above 8 fps for 300 ms), SLOW_SCROLL, ANIMATION (frames keep coming with no finger
for 1.5 s), UI_INTERACTION (a tap and a partial change), IMAGE_VIEWING (large grey share, static), STATIC_READING
(reading app, no frames 2 s), IDLE (no frames 5 s elsewhere). A new activity must hold 250 ms before it replaces the
current one, except pen (immediate) and sleep. Classification is invalidated (back to IDLE with the reason) on app
switch, rotation, display on/off, mode change, reset. Confidence is low when signals conflict; low confidence selects
the conservative policy.

## 5. Policy bounds (ADAPTIVE)

| activity | knob | bounds | goal effect |
|---|---|---|---|
| TEXT_INPUT | type_ms | 150 to 300 | speed 150, balanced 220, quality 300 |
| FAST_SCROLL in web | fling_du | on/off, fling_du_ms 300 to 600 | speed on/300, quality off |
| STATIC_READING, IDLE | idle_ms | 40 to 60 | speed 40, others 60 |
| PAGE_TURN (dark) | dark_switch_deep | 1 fixed | never below the verified value |
| ghost cleanup | clean suggestion | at a natural pause only, never during pen or typing | thresholds per goal |

Every value is clamped to the bounds and written to the daemon's cfg variables with the user's value saved; disabling
restores the saved values. A learned app mode is only a suggestion in the diagnostics in this stage; it does not switch
the app's mode without the user's rule.

## 6. Ghost grid

8 columns x 10 rows over the panel. Each sent update adds to the cells it touches: 1 for a DU/A2 partial, 0.5 for a
GC16 partial, and resets for a whole-screen clean (request 12) or a flash; a dark/light swing adds 1 more. Score = the
largest cell count; cleanup is suggested when it passes the goal's threshold (speed 24, balanced 16, quality 10) and the
classifier says IDLE or STATIC_READING for 1 s. The grid is marked unknown on sleep, controller reset, daemon start and
engine reset; unknown means no suggestion until the next whole-screen clean seeds it. This is an estimate from history,
not a measurement of the glass, and the Lab labels it so.

## 7. Diagnostics (Refresh Lab, E-Ink Settings > Advanced > Developer)

As built (E-Ink Settings > More > Refresh Lab, 2026-10-25): reads the stats dump (`pen_stats`, the `engine_*` lines, written
by the daemon while the display is on), `engine_log` (the last 96 decisions, the Lab shows the last 14) and `engine_profiles`
(one line per app). Rows: Engine (mode / goal), Activity (with confidence and age), Reason, Ghost estimate (score / threshold,
"(unknown)" when the grid is not valid), Updates seen (and refused), Clean hints, Policy (type_ms, fling_du, idle_ms in force),
Applied (and "safe forced"), Learning (saved/fresh, generation, fallback reason), Profile (dominant activity over N
observations). Switches: Engine telemetry, Safe baseline. Buttons: Reset learning (`SET engine_reset 1` through the event
feed), Export (shares the three files as text through the system share sheet). The ghost figure is the engine's estimate,
never a measurement.

## 8. Staging

A Observation (this stage, host-tested): modes, telemetry, classifier, ghost grid, profiles, state, Lab, user setting;
default `observe`. B Application signals: the reader's turn hint exists; content-ready and idle signals added. C
Policy: `adaptive` after device validation of A. D System-wide profiles: present as aggregates. E Prediction: not in
this stage. F Persisted adaptation: profiles persist from A, but learned modes are suggestions only until F is tested.

## 9. Engineering log

- 2026-10-25: design written; engine.h and its host test written (31 checks).
- 2026-10-25, later: daemon side built (epdbridge.new 50d4cc98, staged, NOT installed): every CMD_UPDATE site goes through
  `eng_ioctl_update`; `eng_feed` once per main-loop pass; policy applied after every `load_conf` and on activity change, in
  adaptive/safe only, never for the notes app's pinned set; ghost hint = one `want_full = 1` at most every 60 s, adaptive only,
  never for the reader or notes app; record load at start with quarantine; save at extreme-sleep entry, mode change, and
  periodically; `SET engine_reset 1`; 40 `engine_*` stats lines; `engine_log` and `engine_profiles` written by the stats
  thread. The stats buffer grew from 2560 to 6144 bytes (the dump had already outgrown it). Host suites: 131 + 31 checks.
  Found on the way (inventory, DAEMON.md section 0): `lock_page_start` called itself since the first commit; fixed to start
  LockActivity. Latent only: the device runs lock_page=0.
- 2026-10-25: E-Ink Settings built (dist/eink-settings-2026-10-25a.apk, NOT installed): Adaptive Refresh row, Refresh Lab,
  Config round trip (44 tests). Three read-only inventories recorded: CAPABILITIES.md, APPS.md, DAEMON.md.

## 10. Unverified until the device is back (nothing below has run on hardware)

- That the daemon with the engine boots, holds its 40 ms loop pace and its idle CPU (the engine adds one classification
  and, under a mutex, a few counters per pass; the ghost update is per panel update). To check: `mon.sh`, the `sec()` loop
  budget, the stats line rate.
- That `observe` changes nothing visible: pen_stats `engine_applies` must stay 0 and the refresh behaviour must match
  09c89cba/c74fca6c in use (A/B by swapping binaries).
- That the classifier's states match real use: compare `engine_act` and `engine_why` in the Lab against what the owner is doing
  (reading, turning, scrolling Play, typing, writing in BookedNotes). The thresholds (900 px/s fast scroll, 0.25 s hold,
  the 5 s idle) are design values, not measured.
- The ghost estimate's correlation with visible ghosting: a judgement by eye, by standing rule. Until then the hint is
  adaptive-only and rate-limited.
- The `adaptive` policy's effect on latency and battery: nothing claimed. Baseline first (`safe`), then `adaptive`, with the
  existing reports' methods (send trace, mon.sh). No benchmark numbers exist for the engine.
- The record's survival across a reboot and a power cut (tmp + rename + fsync is the design; not exercised on this file
  system), and the quarantine path (write a bad file, restart the daemon, expect engine.state.bad and `engine_fallback`).
- `SET engine_reset 1` end to end (event feed to daemon to the Lab's "fresh").
- The Lab's share-sheet export on this build (an Intent chooser; no permission needed by design).
- The `lock_page_start` fix with lock_page=1 (the device runs 0; do not switch it on for this).
- Temperature bands other than 8, request numbers 3/9/10/11, per-update completion: unchanged unknowns (CAPABILITIES.md 13).
