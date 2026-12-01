# Provenance: where BookedClock's code comes from

The owner, 2026-09-23, asking for the ROM's own clock: open source "for ideas only, no code copied" (GSI-A17-PROGRESS.md,
the BookedClock entries of that day). And on 2026-09-26: "Do a sweep of the BookedNotes and BookedReader app to ensure no
code is copied directly we've utilized from githubs, and it's our own. ... do the same for Android 17", of which
BookedClock is part: the image recipe bakes it into /system/priv-app (scripts/gsi/patch-aosp17.py:80-83, 783-786).

In short: the code is ours. All of apps/clock/app/src (26 Kotlin files in main, about 3,800 lines; 11 test files; the
manifest, resources and drawables) and the three system XML files were compared by script with 12,759 reference files
(AOSP DeskClock in three versions, the DeskClock and Fossify Clock files the design research read on 2026-09-23, Fossify
Clock and Commons, Simple Clock and Commons, the Simple Alarm Clock, Alarmio, BetterPickers, Material's time picker, the
framework's time pickers, and Google Clock 9.1, both its strings and its decompiled code) and with 20,195 icons
(Material Icons, Feather, Lucide, Tabler). The parts most likely to follow a reference were read side by side with it.
No Kotlin of anyone else's is in the app: every overlap the script finds is Android's vocabulary, generic code, everyday
words or standard values, each with its reason in docs/provenance/known.tsv.

One drawing follows a reference closely enough to redraw: **P-1**, the alarm clock icon (Design.kt's ALARM and its
status bar copy ic_stat_alarm.xml) is Lucide's alarm-clock (ISC) drawn again with its numbers moved. The sweep lists
exactly its two rows as REWRITE and exits 1 until it is redrawn. The full report is
reports/sweep-2026-09-26/prov-clock.md.

## Each part of the app, and where it came from

Kotlin paths are under apps/clock/app/src/main/java/com/bookedos/clock/, res/ and AndroidManifest.xml under
apps/clock/app/src/main/, unless given in full. "Ours" means written here and matching no reference beyond the
platform's names, generic code and ideas (each overlap is in known.tsv).

| Part | Files | Where it came from | Compared with, and how | Verdict |
|---|---|---|---|---|
| Alarm, day mask, schedule | model/Alarm.kt (Alarm, Days, Schedule) | Ours, on java.time. The day mask's bit order (Monday bit 0 to Sunday bit 6) is Google Clock's, kept so the owner's alarms carried across read the same (its Mon-Fri alarm is 31) | Sweep. Side by side: Schedule.nextFire with DeskClock's Alarm.getNextAlarmTime (a Calendar, the distance to the next allowed day, hour and minute set again for DST) and Fossify's getTimeOfNextAlarm (repeat(8) over Calendar days); Days with DeskClock's Weekdays (0x01 to 0x40, fromCalendarDays, three week orders) and Fossify Commons' day bits; Schedule.untilText with DeskClock's AlarmUtils.formatElapsedTimeUntilAlarm | Ours. The next ring is found the way anyone finds it (today and the days after until the mask allows one), written on java.time with our own rule for both DST nights. The bit order is a shared format. fromCalendarDays has DeskClock's name, not its code (a map lookup there, a DayOfWeek fold here). untilText rounds up to the minute and says "less than a minute", as DeskClock's toast does: the idea, in our own arithmetic and words |
| Store | model/Store.kt (TimerState, StopwatchState, Settings, Ringing, Store) | Ours: one JSON file through AtomicFile in device-protected storage | Sweep; DeskClock's provider and preferences (also in device-protected storage), Fossify's DBHelper, the framework's AtomicFile | Ours. AtomicFile is used through its API (startWrite, finishWrite, failWrite) |
| Keyboard time and length entry | model/TimeEntry.kt, model/DurationEntry.kt, ui/Design.kt NumberField (379-440) | Ours, for the owner's ask of 2026-09-23 (type the time on the number pad) | Sweep. Side by side with every keypad entry the code's shape suggests: KitKat DeskClock's TimerSetupView (digits shift in from the right), the Simple Alarm Clock's TimePickerPresenter (a digit list and a set of enabled keys), BetterPickers' TimePicker and HmsPicker (shifting digits), the framework's TimePickerClockDelegate (a tree of legal key sequences) and TextInputTimePickerView, Material's TimePickerTextInputKeyController | Ours. None fills fields in order with an advance rule like TimeEntry's (a 1 may start 10, 11 or 12; 6 to 9 can only be :06 to :09). Material's keyboard mode shares the platform's flags (IME_ACTION_NEXT, IME_FLAG_NO_EXTRACT_UI) and two behaviours every keyboard time entry has (Next moves to the minutes, delete on an empty minute goes back), in other code: key listeners there, an InputFilter handing digits to a model here |
| Scheduling, the RTC alarm path | engine/Scheduler.kt, engine/Receivers.kt (AlarmReceiver, BootReceiver, Boot, ActionReceiver) | Ours | Sweep. Side by side with DeskClock's AlarmStateManager (instance states, setExactAndAllowWhileIdle plus a surrogate setAlarmClock), AlarmInitReceiver and fixAlarmInstances (a missed instance's time to live), Fossify's setupAlarmClock and AlarmReceiver, the Simple Alarm Clock's AlarmSetter, Alarmio's AlarmData | Ours. One setAlarmClock per alarm keyed by a data URI, non-waking RTC look-agains for notices and the chip, and a restart that rings what is less than one auto-silence late: our design. Shared: the platform's calls, and the idea (DeskClock's and Fossify's too) of a show intent that opens the alarms tab |
| The ringing | engine/RingService.kt, engine/Sounds.kt (Sounds, AlarmPlayer) | Ours | Sweep. Side by side with DeskClock's AlarmService, AlarmKlaxon and AsyncRingtonePlayer (a handler thread, a decibel crescendo in 50 ms steps, an in-call tone), AlarmAlertWakeLock; Fossify's AlarmService (raises the system alarm volume); the Simple Alarm Clock's KlaxonPlugin and PlayerWrapper | Ours. Several rings answered as one, sound before any write, START_STICKY recovery from the store, sounds read by path, the ToneGenerator fallback: ours. The ramp's square law (0.1 + 0.9 f squared) is the textbook loudness curve; the Simple Alarm Clock squares a perceived volume too, with other code. A wake lock from receiver to service is the platform's pattern |
| Notifications and notices | engine/Notifier.kt, engine/Notices.kt, Schedule.notice in model/Alarm.kt | Ours (the owner's asks of 2026-09-23) | Sweep. Side by side with DeskClock's AlarmNotifications (two upcoming notices, predismiss), Fossify's UpcomingAlarmReceiver, SkipUpcomingAlarmReceiver and skipNextOccurrence | Ours. A pure plan (Upcoming, Skipped, Snoozed) recomputed from the store, a skip kept as a date, each button carrying its moment in the data URI: no reference works so. The ringing notification's calls (CATEGORY_ALARM, VISIBILITY_PUBLIC, a full-screen intent with FLAG_ACTIVITY_NEW_TASK and FLAG_ACTIVITY_NO_USER_ACTION) are the platform's documented way, in DeskClock too |
| Timer and stopwatch | engine/Timers.kt, ui/TimerPage.kt, ui/StopwatchPage.kt | Ours | Sweep; DeskClock's Timer (updateAfterTimeSet, updateAfterReboot), Stopwatch and Lap; Fossify's TimerState; Alarmio's TimerData | Ours. Keeping the wall clock and the since-boot clock of one moment is an idea DeskClock's Timer also has; ours moves an end instant by the measured jump, theirs recounts the time left |
| The platform's clock intents | ui/ApiActivity.kt, AndroidManifest.xml | Ours, from android.provider.AlarmClock | Sweep; side by side with DeskClock's HandleApiCalls and manifest, Fossify's IntentHandlerActivity | Ours. Shared: the API's actions and extras (a `when` over the same seven actions), SET_ALARM and the VOICE category, and two behaviours DeskClock has (no hour opens the editor; a matching alarm is reused). The alias .HandleSetAlarm has the name of KitKat DeskClock's alias and the Simple Alarm Clock's activity: a name; what it guards and how are ours |
| Pages, sheets, ring screen | ui/MainActivity.kt, AlarmsPage.kt, AlarmEditor.kt, ClockPage.kt (with CitySheet), SettingsSheet.kt, SoundSheet.kt, RingActivity.kt, Format.kt | Ours: framework views, one window, sheets instead of dialogs | Sweep; DeskClock's and Fossify's fragments and dialogs; Google Clock's strings and decompiled code | Ours. Shared: override signatures, layout parameters, everyday labels ("Snooze", "Missed alarm", "Time's up"). The page button setting (Snooze, Stop, Nothing) and a Back that does nothing on the ring screen are DeskClock's ideas too (its volume button setting); the code differs |
| World clocks | model/Cities.kt | Ours: every zone of the platform's zone database, named by its city | DeskClock's and Google Clock's curated city lists, Fossify's time zone list | Ours: no list is carried |
| E-ink digits | ui/Panel.kt | Ours: a client of our own daemon's update ring (tools/epdbridge), the same rotation BookedReader makes | Sweep | Ours |
| House style | ui/Design.kt (all but the icons) | Ours: BookedNotes' and BookedReader's style, framework views only | Sweep | Ours |
| Drawn icons | ui/Design.kt path() (82-161), 20 icons | Ours, on a 24 unit grid, except one | Pass 9b point by point with 20,195 icons, and each read beside the same subject in all four sets | 19 ours; ALARM (85-92) is P-1 |
| Drawables | res/drawable/ic_stat_alarm.xml, ic_stat_timer.xml, ic_launcher_foreground.xml, res/mipmap-anydpi-v26/ic_launcher.xml | Design.kt's ALARM and TIMER as paths for the status bar; the launcher an alarm clock of its own on the adaptive grid | Passes 9 and 9b | ic_stat_alarm.xml is P-1 with ALARM; ic_stat_timer.xml and the launcher ours (the launcher's bells are filled quarter wedges, its feet and hands its own numbers) |
| Tests | app/src/test (11 files, 127 tests) | Ours | Sweep | Ours: shared only zone names, clock readings and loop idioms |
| System files | apps/clock/system/*.xml | Ours, in the platform's formats | Sweep | Ours |
| Build files | build.gradle.kts (both), settings.gradle.kts, gradle/libs.versions.toml, gradle.properties | Ours | Sweep | Ours |
| Gradle's wrapper | apps/clock/gradlew, gradle/wrapper/gradle-wrapper.jar | Gradle's own, written by its wrapper task (Apache 2.0) | Passes 5 and 7 | Gradle's, with its header kept; a build tool, never in the APK or the image |
| What the image carries | apps/clock/app/build/outputs/apk/debug/app-debug.apk | Built from the above | Pass 8; its dex read with dexdump | Our classes, plus the Kotlin standard library and JetBrains' annotations (Apache 2.0) that every Kotlin app carries |

## What was compared

The references are not kept in this repo (Google Clock is Google's, several are GPL v3). For 2026-09-26 they were gathered
in the session scratchpad as clock-refs/, public projects cloned with git clone --depth 1, the rest linked or made from
local copies.

| Folder | Source, commit | Licence | Files read | Why |
|---|---|---|---|---|
| deskclock | AOSP platform/packages/apps/DeskClock, main, 04e481f (2025-02-27) | Apache 2.0 | 538 (161 Kotlin, 377 XML) | the clock the design research read ("DC" in its notes) |
| deskclock-read | the 33 DeskClock files that research copied on 2026-09-23 (scratchpad clocks/aosp) | Apache 2.0 | 33 | exactly what was read |
| lineage-deskclock | LineageOS android_packages_apps_DeskClock, lineage-23.2, f8d2258 | Apache 2.0 | 587 | the Java DeskClock, so a Kotlin rendering of Java is seen |
| deskclock-kitkat | DeskClock tag android-4.4_r1, c5d8885 | Apache 2.0 | 334 | its keypad time picker and H:M:S timer setup |
| fossify-clock | FossifyOrg/Clock, 28a7449 | GPL v3 | 243 | the research read it ("FC") |
| fossify-read | the 29 Fossify Clock files read on 2026-09-23 (scratchpad clocks/fossify) | GPL v3 | 29 | exactly what was read |
| fossify-commons | FossifyOrg/Commons, c757642 | GPL v3 | 706 | Fossify Clock's base; the research cites its BaseConfig.kt |
| simple-clock, simple-commons | SimpleMobileTools/Simple-Clock 28b9866, Simple-Commons 37078b1 | GPL v3 | 184, 608 | Fossify's origin |
| yuriy-alarmclock | yuriykulikov/AlarmClock (Simple Alarm Clock), 627c7e8 | Apache 2.0 | 240 | an alarm engine and a phone-style keypad time picker |
| alarmio | fennifith/Alarmio, 2b48ec5 | Apache 2.0 | 165 | alarms, timers, a stopwatch |
| betterpickers | code-troopers/android-betterpickers, d729f24 | Apache 2.0 | 275 | keypad time and H:M:S pickers |
| material-timepicker | material-components-android 60ff094, lib/java/com/google/android/material/timepicker | Apache 2.0 | 147 | its keyboard mode |
| aosp-widgets | frameworks/base main: TimePickerClockDelegate, TextInputTimePickerView, TimePickerSpinnerDelegate, Chronometer, DateUtils, AtomicFile | Apache 2.0 | 6 | the framework's keyboard time entry; DateUtils.formatElapsedTime, whose format Format.elapsed matches for the chip; AtomicFile |
| aosp-framework-read | the 21 framework sources read while the clock was built (AlarmClock, AlarmManager and its service, NotificationManager and its service, ActiveServices, BackgroundActivityStartController, ForegroundServiceTypePolicy, PowerManagerService, the permission and package services, SystemConfig) | Apache 2.0 | 21 | what was read for the platform's rules |
| systemui-read | the SystemUI chip file decompiled from the device on 2026-09-23 | AOSP's | 1 | read for the chip outline |
| google-clock | Google Clock 9.1 (965977594), the Play install (backups/google-clock-2026-09-23/base.apk): 17,918 string constants from its dex and 1,094 default strings from its resources, one quoted string a line | Google's | 1 (19,012 strings) | its dex and resources were dumped and read on 2026-09-23 |
| google-clock-jadx | the same APK decompiled with jadx 1.5.6 (names obfuscated) | Google's | 8,642 (1 over 2 MB skipped) | the shape pass sees code whatever its names |
| material-icons, material-icons-v3, feather, lucide, tabler | @material-design-icons/svg 0.14.15; material-design-icons 3.0.1's Android vectors; feathericons/feather 3dc050d; lucide-static 1.48.0; @tabler/icons 3.48.0 | Apache 2.0, Apache 2.0, MIT, ISC, MIT | 10,610, 960, 287, 2,118, 6,220 icons | passes 9 and 9b |

Our side: the files OURS in sweep.py lists, 53 in all (26 of them main code): all of app/src, the three system XML
files and the five Gradle files. Pass 5 also reads BUILD-STATE.md, tools/a17-clock-push.sh and a17-clock-check.sh, and
Gradle's wrapper script and properties.

### What the side-by-side reading found beyond the sweep

- The Kotlin: nothing. The parts most likely to follow a reference (the list above says against what) are built
  differently from every reference, and the few ideas taken (DeskClock's "no hour opens the editor", its rounded "time
  until" line, its volume button choice, a timer kept against both clocks, a show intent that opens the alarms tab) are
  written in our own code.
- The alarm clock icon: Design.kt's ALARM has the same six strokes as Lucide's alarm-clock in the same places, each point
  within 1.5 units of Lucide's (2 of 12 exact). Pass 9b's near measure was added for it (below); it is P-1.
- The other icons: none shares more than its pictogram's parts with the same subject in any set. The clock face with
  hands at 12 and about 4 is how Feather, Lucide and Tabler all draw a clock (ours shares only the centre with them); the
  hourglass comes near Material's only because every hourglass fills the same box (ours: two bars and four curves;
  Material's: an outline of straight segments with cut-outs); the stopwatch, reset, sound, trash, sliders, flag,
  backspace, snooze, search, play and pause share no point, or only a point any icon on the grid has.
- Names: fromCalendarDays (DeskClock's Weekdays) and HandleSetAlarm (KitKat DeskClock's alias, the Simple Alarm Clock's
  activity) are shared names; the code under each is ours. The tab constants share Fossify's names; its are bit flags (1, 2, 4, 8), ours indices (0 to 3).

### Not compared, and why

| What | Why |
|---|---|
| AOSP SystemUI's chip code (android17-release, read for the timer chip on 2026-09-23) | The chip is asked for through Notification's public API (setShortCriticalText and the promoted-ongoing extra, set by name); SystemUI is the other side of that API and none of its code can be in an app. The one SystemUI file decompiled from the device was compared |
| Material Symbols (the newer icon set) | The sets Android Studio offers were used, as for the system layer; the one icon that follows a reference is already found |
| Google Clock's alarms.db | the owner's two alarms, read to carry them across; data, no code |
| The alarm sounds (/product/media/audio/alarms) | The image's own files, played by path; nothing of them is in our tree |
| BookedReader's and BookedNotes' sources | Ours; Design.kt shares their house style and Panel.kt their ring client. Swept by their own sweeps |
| The panel daemon's ring protocol | Ours; swept with the system layer (docs/provenance-system.md) |
| The .gradle and build folders | Build outputs; the built APK is listed by pass 8 |

## Ideas and facts kept, and where each was learned

| What | Where we use it | Learned from |
|---|---|---|
| The AlarmClock intents and extras, SET_ALARM guarding the changing ones, the VOICE category | ui/ApiActivity.kt, the manifest | android.provider.AlarmClock (AlarmClock.java), DeskClock's manifest |
| No hour in SET_ALARM opens the editor; a matching alarm is reused, not doubled | ApiActivity.setAlarm | DeskClock's HandleApiCalls (idea) |
| The day mask's bit order, Monday bit 0 | model/Alarm.kt Days | Google Clock's alarms.db (the owner's alarms), the same as DeskClock's Weekdays |
| "Less than a minute", then minutes rounded up, for the time until an alarm | Schedule.untilText | DeskClock's alarm-set toast (idea) |
| Snooze, Stop or Nothing for the buttons while an alarm rings; Back does nothing there | RingActivity | DeskClock's volume button setting (idea) |
| A timer kept against both the wall clock and the since-boot clock | Timers.clockChanged | DeskClock's Timer (idea) |
| Rings that are late after a restart: ring if only just late, else a missed notice | Boot.afterRestart | DeskClock's fixAlarmInstances (idea; our rule and code differ) |
| The chip's paused format "03:42" | Format.elapsed | DateUtils.formatElapsedTime, which SystemUI's chip uses |

## Method

Text matching finds shared text; it cannot find a translation. So the sweep has two halves.

The scripted half, docs/provenance/sweep.py, is a thin wrapper around the system layer's sweep
(docs/provenance-system/sweep.py): the same passes, method and known.tsv rules, pointed at the clock and at the clock
references. Literals (with the text of XML strings as literals too, so a label kept in another clock's strings.xml meets
ours in Kotlin), shingles of 5 and 6 words, identifiers with a body likeness, code runs of 16 tokens, shapes of 32 tokens
with every name blinded, markers, constants, blobs (our binary files hashed against the Google Clock backup), the bake
list (what the recipe takes from apps/clock) and icons (runs of 6 path numbers). New here, **pass 9b**: every icon of
Design.kt (drawn with Path calls, which pass 9 cannot read) and every vector drawable, point by point against every icon
of the sets: the share of its points one icon has exactly, and the **near** share, the smaller of the two icons' shares
of points within 1.5 grid units of the other's (icons of 6 points or more, listed from 75 %). The near share sees a
drawing redrawn over another with its numbers nudged, which shares few exact points.

Checked on 2026-09-26 in a scratch copy outside the repo: Fossify's getTimeOfNextAlarm rendered in Kotlin with every name
changed was found by shingles (26 rows), code runs (10) and shapes (37); Material's alarm path pasted into a vector was
found by pass 9 (100 % of its runs) and 9b (100 % exact); DeskClock's four-line crescendo formula with its names changed
was found by no pass (too short for any run), which is what the reading half is for.

Every overlap found is kept in docs/provenance/known.tsv with its kind and reason (the kinds are in its header), reviewed
on 2026-09-26: by rules checked by eye (Android's and Kotlin's vocabularies, the XML grammar, everyday words), every row
the rules did not settle read, every shared run of words merged from overlapping shingles (131 runs; the longest English
one is 6 words, "in the middle of a drag"), every identifier, constant, blob and icon row.

The reading half: the parts most likely to follow a reference were read side by side with it (the table above says what
against what): the alarm scheduling and the RTC path, the ring service and its player, the notice engine, the timer and
stopwatch, the keyboard entry, the design and the drawables.

## Results

Run of 2026-09-26 (about 30 seconds), 12,759 reference files and 20,195 icons against our 53 files:

| Pass | Overlaps | Kinds |
|---|---|---|
| 1 literals | 159 | word 69, platform 61, standard 26, idiom 3 |
| 2 shingles of 6 words | 402 | platform 393, idiom 7, name 1, word 1 |
| 2 shingles of 5 words | 521 | platform 485, idiom 23, word 11, name 2 |
| 3 identifiers | 22 | name 22 (body likeness 5 % at most) |
| 4 code runs of 16 tokens | 43 | platform 39, idiom 4 |
| 4b shapes of 32 tokens | 0 | |
| 5 markers | 5 | licensed 5 (gradlew) |
| 6 constants | 7 | idiom 5, standard 2 |
| 7 blobs | 2 | licensed 1 (Gradle's wrapper jar), ours 1 (the rollback APK); neither has the bytes of a Google Clock file |
| 8 bake list | 1 | ours 1 (the built APK) |
| 9 icons, runs of 6 numbers | 0 | |
| 9b points, exact | 23 | idiom 23 (each icon's best exact match is an unrelated icon, or a two to four point glyph) |
| 9b near | 8 | idiom 6, **rewrite 2 (P-1)** |
| **Open** | **2** | **the REWRITE rows of P-1; the sweep exits 1 until the icon is redrawn** |

## Found on 2026-09-26

- **P-1** ui/Design.kt:85-92 (Icon.ALARM) and res/drawable/ic_stat_alarm.xml:5 follow Lucide's alarm-clock
  (lucide-static 1.48.0 icons/alarm-clock.svg:14-19, ISC): the same six strokes in the same places, face about (12, 13)
  (radius 7.5 where Lucide's is 8), the hand from (12, 9) to the centre and on to the lower right, each bell one diagonal
  stroke in a top corner, each foot one diagonal stroke out from the face; every point within 1.5 units of Lucide's, 2 of
  12 exactly. Redraw the alarm clock in a construction of our own (for example bells as short arcs capping the face's
  shoulders, feet as short upright ticks, hands at another hour, our own centre and radius), the same drawing in both
  files, keeping the stroke weights (1.7 in Design.kt, 2 in the status icon) and checking it on the panel at the tab
  size (25 dp) and the ring screen size (56 dp). ALARM is drawn at MainActivity.kt:36 (the Alarms tab), AlarmsPage.kt:64
  and RingActivity.kt:71; ic_stat_alarm at Notifier.kt:97, 112, 118 and 197.

## Running it again

The references are not kept in this repo. Gather them in one folder laid out as REFERENCES in sweep.py names them:

    git clone --depth 1 https://android.googlesource.com/platform/packages/apps/DeskClock deskclock
    git clone --depth 1 -b android-4.4_r1 https://android.googlesource.com/platform/packages/apps/DeskClock deskclock-kitkat
    git clone --depth 1 https://github.com/LineageOS/android_packages_apps_DeskClock lineage-deskclock
    git clone --depth 1 https://github.com/FossifyOrg/Clock fossify-clock
    git clone --depth 1 https://github.com/FossifyOrg/Commons fossify-commons
    git clone --depth 1 https://github.com/SimpleMobileTools/Simple-Clock simple-clock
    git clone --depth 1 https://github.com/SimpleMobileTools/Simple-Commons simple-commons
    git clone --depth 1 https://github.com/yuriykulikov/AlarmClock yuriy-alarmclock
    git clone --depth 1 https://github.com/fennifith/Alarmio alarmio
    git clone --depth 1 https://github.com/code-troopers/android-betterpickers betterpickers
    git clone --depth 1 https://github.com/material-components/material-components-android mdc
    ln -s mdc/lib/java/com/google/android/material/timepicker material-timepicker

Then aosp-widgets: the six framework files named above, from
https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/ with ?format=TEXT (base64;
the server answers 503 when asked too fast, so wait and ask again). google-clock-jadx: `jadx -q -r --no-res -d
gclock-jadx backups/google-clock-2026-09-23/base.apk`, and link gclock-jadx/sources. google-clock: dexdump -d each
classes*.dex of that APK and aapt2 dump resources it, keep every const-string and every default-locale string, and write
them one quoted string a line with five filler words between them (so no shingle spans two strings). The icon sets: npm
packages @material-design-icons/svg@0.14.15, material-design-icons@3.0.1, lucide-static@1.48.0 and @tabler/icons@3.48.0
unpacked, and feathericons/feather cloned; link each set's icons folder (material-icons and material-icons-v3 as the
package folders). deskclock-read, fossify-read, aosp-framework-read and systemui-read are the 2026-09-23 session's
scratch copies; the clones hold newer versions of the same files, and a folder that is not there is skipped. Then:

    python3 apps/clock/docs/provenance/sweep.py --refs /path/to/clock-refs

It prints anything new and a summary, and exits 1 while anything is new, marked REVIEW or marked rewrite. --details
prints every overlap with its reason (and every icon under 10 %); --list FILE writes every overlap with its context;
--write-known adds new ones to known.tsv as REVIEW. After P-1 is redrawn, its two REWRITE rows no longer appear: delete
them from known.tsv; pass 9b then lists the new drawing's best matches, which are read and given a reason (the near row
must not name an alarm clock of any set), and the sweep exits 0. Run it after any change to the app and whenever a new
reference is read.

## Update, 2026-09-26 (after the sweep): P-1 redrawn

The alarm clock glyph (ui/Design.kt Icon.ALARM and res/drawable/ic_stat_alarm.xml) is redrawn in our own construction:
a 7-unit face at (12, 13.5), two domed bells as quarter arcs over the shoulders, hands at ten o'clock and two splayed
feet, the same drawing in both files. Re-run, the sweep's near pass lists nothing for either drawing; two chance point
coincidences with unrelated Material icons (14 % and 13 %) have their rows in known.tsv. Passes 1 to 9 and 9b: 0 open,
exit 0. 127 unit tests pass; the launcher icon is unchanged, so versionCode stays 2.
