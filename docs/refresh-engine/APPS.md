# App integration inventory (read-only survey, 2026-10-25)

Line numbers are of that day's tree. Daemon = tools/epdbridge/cleanbuild/epdbridge.c.

## 1. The channel every app uses
Each app writes files in its own device-protected files/ directory; the daemon looks them up for the foreground package
(ering_attach :2260, pad_rect_tick :2595); no registration. Ring: struct ering { magic 'EPDR', version, head (app-written),
tail_seen (daemon-written), 256 slots of 12 bytes: u16 x,y,w,h; u8 wave, flags; u16 seq } (:2092). Drain in ering_tick (:2295-2355):
bit 2 dark clean first; wave 0/A2/pen two-tone = tile path; bit 1 DRY joins the pen-up cleanup; the rest merge into one quality box
(best wave wins); bit 0 with GC16 = full flash, bit 3+0 scrub, bit 5+0 reset; empty slot with bit 3 = turn hint (:1340); bit 4 = the
app's picture (epd_page, :2368). A quality box waits up to 0.3 s for the app's next frame (qreq_frame :2388).
Flag bits: reader FLAG_FLASH 1, FLAG_DARK_CLEAN 4, FLAG_TURN 8 (empty slot), FLAG_PICTURE 16, FLAG_RESET 32+1; notes CLEAN 1, DRY 2,
SCRUB 9, RESET 33.

## 2. BookedReader (apps/reader/.../epd/, ui/)
DeviceBackend: requestUpdate(rect, q), turnHint(), UpdateQuality FAST/TEXT/CLEAN/FLASH/TICK/TURN/RESET; PlainBackend no-op.
EpdBridgeBackend: waves FAST=4 A2, TEXT/CLEAN/FLASH/TURN/RESET=2 GC16, TICK=5; dark CLEAN = GC16 + DARK_CLEAN, dark TURN = GLD16 +
FLASH; post() synchronized, drops while !InFront.any, rotates to panel space; "nine tenths" guard: a whole-page GC16 TEXT/TURN is not
posted unless it carries a picture; writePicture = files/epd_page (16-byte header + RGBA), tmp + rename, the daemon deletes it.
Page turn: turn() :815 (turnHint on dark pages), show/present :487-545 (turnsSinceClean, periodic FLASH/CLEAN else TEXT), requestPageUpdate
:1189 (dark FLASH via askWhenShown 3 frames later; dark CLEAN sent as TEXT + picture + dark-clean rect; picture path only when nothing is
over the page; PagePictures newest-wins thread). Chrome show/hide, sheets open/close/dismiss, dialogs (PanelClean.hold/release), theme
change (recreate), screenReturned (CLEAN 450 ms later), wake (ScreenCleans), launches (RESET 300 ms), lists (InkScroll scrolled/turnStarting),
toasts, TICK lines. Throttling: PanelClean.standsAside, one pending runnable (450/70 ms), flashAskedAt dedupe, PagePictures newest-wins,
daemon merges. Libby: LibbyReadActivity turn() :574 (turnHint on dark, JS __booked.turn), turnSettle polls where(), turned() :603
(periodic clean, else light TEXT / dark nothing), cleanNow, requestPageUpdate (resumed + web visible), reflow settle; libby_skin.js queues
turns on placeKey() change or 600 ms; no JS-to-app bridge. Status line minute tick: updateStatus with no ring request (the daemon settles).
Signals not sent yet and their hooks: page-turn start on light pages (turn :815; Libby :574), turn complete (present :487-545, PagePictures.run
:77, Libby turned :603), content ready (landed :385, prefetch :406-413), idle (none; onPause :2057, PageOn), selection (startSelection :1063,
clearSelection :1108), annotation (highlightsChanged :610), layout change (relayout :224), chrome/sheet (:1315, :1532, :1538, :1597).

## 3. BookedNotes (apps/inknotes/.../ui/NoteCanvasView.kt, NoteActivity.kt)
PenPad.kt is E-Ink Settings' stylus test pad (More tab), not the notes app. Claim: republishSurface :221-277 (released when detached,
ink suspended, no size, rotation != 0, mode != WRITE; else claims the view rect with nib/pressure/tones; whole-screen clean 500 ms after
a new claim); re-claimed on layout/attach/visible and onResume; released on pause/destroy. keepFresh touches pad_rect every 10 s; the
daemon drops a pad_rect older than 30 s, re-reads every 100 ms, drops on app switch; plot_allowed_at limits plotting to the rect. Who
draws: selfDraws = !fast || finger; when the app draws (drawLiveTail :778) it posts FAST per segment; when the daemon plots, the app draws
nothing wet. Stroke: startStroke :735, samples, finishStroke :807 (DRY only for pen + fast path + dryDiffers), cancel drops. Erase
eraseAt :843 = SCRUB over bounds; lasso FAST per move, TEXT on end, SCRUB on release; undo/redo TEXT over the area. Palm rejection:
accepts() :635 (stylus/eraser always; finger only if fingerDraws); hover counts as stylus. Other requests: pinch/pan TEXT at most every
350 ms, CLEAN on lift; text boxes TEXT; CLEAN dedupe 800 ms; sheets release the claim and clean 300 ms after close; openPage cleans.
The daemon pins its config while the notes app is in front (owned_pkgs :3659, owned_apply :3666).

## 4. BookedKeyboard
Typing reaches the screen only through InputConnection (ConnectionPort.kt); no daemon files or requests. PressFeedback MINIMAL/OUTLINE/
INVERT (default OUTLINE since 10-25) invalidates the key box. Daemon rules it depends on: IME detection by package name ("inputmethod",
".ime", "keyboard") without "Activity" (:4100); the app's mode stays (:4143); clean_after_ime (:4103); type_live (touch_low = lower 45 %
of the screen, :2561; kb_up/held/keys_now/typing_due :10085-10105: a run of frames painted every type_ms=300 while keys come in rhythm).

## 5. E-Ink Settings
Config.kt: epd.conf written tmp + rename; Mode QUALITY/FAST/A2/REGAL (+ hidden WEB, READING); app=<pkg>:<mode>; presets Reading/
Browsing/Night/Illustrated. UI: scope picker (device or app), tabs Display/Refresh/Buttons/Reading/Cover/More. Event feed (files/events,
EinkEventService.emit): SCREEN_OFF/ON, UNLOCKED, SHUTDOWN, AUTO_ROTATE, ROTATION, NIGHT, OPEN_PANEL/SHADE, SCROLL, SERVICE_UP, WINDOW pkg cls,
HEARTBEAT 45 s, CLOSE_ALL, SLEEP_REQUEST, REBOOT, POWER_OFF, SET <what> <n>, STATUS_ICONS, QS_*, DRAG, TOUCH_LOCK, LOCK_*, SLEEP_SCREEN_SHOWN,
POWERED_OFF_SHOWN, ROTATED, LAUNCH. Quick panel tiles and CmdReceiver (scroll, ink_cycle, preset_next). Diagnostics today: the daemon's
state file (every 2 s), btn_log (Buttons tab), pen_stats counters (More tab); no refresh-event viewer.

## 6. Browser
apps/bookedbrowser holds STATUS.md only (the Brave fork is blocked by the build host); no code. The daemon: browser_pkg by profile dirs,
MODE_WEB (live A2 while moving, GC16 when small), web_gate_ms 200, fling_du (A2/DU while the page moves after lift, one clean at rest).

## 7. Tests and daemon fakes
reader 907 tests: PanelClean.sink, PanelRecorder (DeviceBackend; turnHint not overridden), ReaderActivity.panelFor, FakeLibbyWebView +
FakeLibby, byte-level ring tests (PanelRequestTest). inknotes 158: RingTest with a real backend; NoteCanvasView.backend assignable.
keyboard 109: FakeEditor; PanelSupport.detect(path). epdsettings 43: pure-function tests; emit() asserted by reading files/events.
Daemon: HOSTTEST blocks + test/run.sh; engine.h has its own host test.
