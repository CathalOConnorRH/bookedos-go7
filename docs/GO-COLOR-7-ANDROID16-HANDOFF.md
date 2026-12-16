# BOOX Go Color 7 Gen 1 Android 16 handoff

## Pick up here

The tablet is running `gocolor7-a16-display-r8-test` on slot A. The build boots with the stock BOOX 9661 boot image, vendor, and waveform. Android starts the display bridge automatically after a guarded Qualcomm composer restart. Color output and physical touch have both been seen on the tablet. **r4 fixes one observed cause of stale e-ink output by bounding screen capture.** If the issue recurs, compare Android window focus, the rendered screenshot, the panel frame counter, and the bridge's thread state during the same transition.

This is a TrebleDroid Android 16 bring-up build. The worktree contains uncommitted changes from this effort. Run `git status --short` before editing, and preserve the existing changes and local firmware artifacts.

## Evidence from the tablet

- On the first r3 boot, Settings advanced the completed panel counter from 223 to 281 without a manual composer restart. The user saw the red, green, blue, and yellow bars in Gallery.
- When the user tapped Home, Android recorded a physical touch and the launcher gained focus while the user still saw the Gallery image. A repeat Gallery → Home transition over ADB advanced the panel from 397 to 427, and the user confirmed the launcher was visible.
- On the second r3 boot, the guard reported `done`, the bridge was `running`, and the Gallery test file survived. Opening the chart advanced the panel from 223 to 252. Returning to Home changed Android window focus, but the panel stayed at 252 during the test.
- Earlier builds could get stuck at frame 75. Qualcomm SDM reported an atomic validation failure with `Permission denied`, SurfaceFlinger reported `BAD_DISPLAY`, and some startup logs showed the kernel rejecting source split with `left:69 right:49`. A standalone test-pattern commit advanced the counter from 75 to 104. Check fresh logs before attributing an r3 stale transition to any of these earlier errors.
- An unguarded restart on `sys.boot_completed=1` caused a loop. The vendor composer restarts SurfaceFlinger, which can bring Android services back up and emit another boot-complete event. r2 guarded the restart but could still stall with the bridge already running. A live test restored updates by stopping the bridge before restarting the composer. r3 encodes that order. The exact cause of the intermittent stale transitions remains open.

## r4 capture timeout

While the r3 panel was stale, the bridge's main thread was blocked reading a pipe from a live `screencap` child waiting in a futex. Terminating that specific child let the panel counter advance from 281 to 368. A temporary bridge with a two-second hard timeout on all three screencap calls advanced the counter on each of three consecutive Settings → Home → Gallery → Home transitions, from 426 to 515. This establishes one cause of a stale panel. After the r4 system-only install, the full partition hash matched, the bridge started on boot, and the color-chart file was still in Downloads. The panel counter advanced on Settings and Gallery. The first Home attempt was interrupted by the lock screen taking focus. A retry while awake switched to the launcher and advanced the panel counter from 339 to 369. It is still worth checking DRM frame assignments if the panel stalls with no blocked capture.

The r4 bridge binary is `downloads/goc7/bringup/epdbridge-a16-display-r4`. Its source is `tools/epdbridge/cleanbuild/epdbridge.c`. The r4 raw image is `downloads/goc7/bringup/gocolor7-a16-display-r4.img`, and the installer package is `downloads/goc7/bringup/a16-display-r4-slot-a/`.

## r5 Android power handling

The r4 bridge requested its custom sleep screen and then injected `KEYCODE_SLEEP`. TrebleDroid does not ship the BookedOS activity that this path expects. r5 sets `EPDBRIDGE_ANDROID_POWER=1` for the Color 7 Android 16 bridge, leaving the PMIC power key and hall sensor with Android. The temporary r5 binary went through injected sleep and wake, and the launcher refreshed. The installed r5 image booted and retained the Gallery file. An ADB-triggered sleep/wake cycle advanced the panel counter from 152 to 210 after wake, with the launcher in focus. A physical power-button and touch check is still needed. The installed raw image is `downloads/goc7/bringup/gocolor7-a16-display-r5.img` and the installer manifest is in `downloads/goc7/bringup/a16-display-r5-slot-a/`.

The installer offline preflight passed against the r5 package and both stock backup reads. The installer now exposes the checksum-gated system-only path as `--color7-upgrade`. It accepts the pinned r4 source and r5 destination. A storage simulation using the actual artifacts verified the six writes stayed within `system_a`, the already-installed case made no writes, and an unsupported source was rejected before writing. See the installer README for invocation.

## r7 power-button sleep artwork

Android must render the artwork before sleeping. Direct framebuffer attempts produced driver acknowledgements while the user still saw Settings. The full-screen activity in `tools/epdbridge/gocolor7/sleep-ui/` renders the original BookedOS PNG and dismisses itself on wake. The bridge handles the short power-button press only when the sleep APK is present. The user confirmed the temporary bridge showed the artwork on sleep and the launcher on wake.

The supported `--color7-upgrade` command installed r7 from r5, verified nine changed blocks and the complete system partition, and preserved userdata. The installed bridge grabbed the physical power key after boot. The bundled activity launched after the temporary data-app copy was removed. The cover and automatic screen-timeout paths still use Android's usual sleep behavior. The package is `downloads/goc7/bringup/a16-display-r7-slot-a/`.

## r8 front light

The actual lamp channels are `onyx_bl_br` and `onyx_bl_ct`, each 0–32. The Android slider changes the Android brightness setting and previously affected only a panel node. r8 reads the setting directly via a bounded background query and applies it to the cool front-light channel. The bridge redirects the query's stderr away from the kernel log because the settings service rejects a transferred `/dev/kmsg` descriptor.

The r7-to-r8 system-only upgrade verified all writes and retained userdata. On the installed build, Android brightness 48 and 144 produced hardware levels 11 and 22, respectively. Doze sent the light to zero, and wake restored level 22. Setting the existing warmth configuration file to 8 independently drove the warm channel to 8 while Settings was awake. The test restored the previous brightness and warmth settings. A user-facing warmth slider is pending. The installer package is `downloads/goc7/bringup/a16-display-r8-slot-a/`.

## Check a stale transition

On the last connected Mac, ADB reports serial `ADB_SERIAL`. Verify the live serial and build before using these commands. The tablet can enter doze during a test. Capture power state with the rest of the evidence, and wake it before each run.

```sh
adb -s ADB_SERIAL shell 'getprop ro.booxos.build; getprop sys.boot_completed; su 0 getprop sys.gocolor7.composer_restart; getprop init.svc.gocolor7-epdbridge'
adb -s ADB_SERIAL shell 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; dumpsys power | grep mWakefulness; dumpsys window | grep mCurrentFocus; cat /sys/class/sepdc/debug/status'
adb -s ADB_SERIAL shell 'am start -W -a android.intent.action.VIEW -d file:///sdcard/Download/bookedos-color-test.png -t image/png -n com.android.gallery3d/.app.GalleryActivity'
adb -s ADB_SERIAL exec-out screencap -p > /tmp/goc7-gallery.png
adb -s ADB_SERIAL shell 'cat /sys/class/sepdc/debug/status; input keyevent KEYCODE_HOME'
adb -s ADB_SERIAL shell 'dumpsys window | grep mCurrentFocus; dumpsys power | grep mWakefulness; cat /sys/class/sepdc/debug/status'
adb -s ADB_SERIAL exec-out screencap -p > /tmp/goc7-home.png
```

Record counters shortly after the transition and again after the panel has settled. Use `am start -W -a android.intent.action.MAIN -c android.intent.category.HOME` if an injected Home key does not change window focus. Capture a successful and a stale transition in the same boot. Compare the bridge's observed DRM plane and CRTC framebuffer IDs, wake and update decisions, and the corresponding Qualcomm validation messages. The bridge daemon's polling loop in `tools/epdbridge/cleanbuild/epdbridge.c` checks for framebuffer ID changes. A reused framebuffer ID is a hypothesis worth checking against the rendered screenshots and frame timing. The last field of `frame[a:b:c]` is the completed-frame counter used in these tests. A counter advance indicates panel activity. Ask for visual confirmation when the actual contents matter.

## Source and artifacts

| Path | Role |
| --- | --- |
| `tools/epdbridge/gocolor7/android16.rc` | r3 init sequence. Restarts the composer once, observes its restart and return, then starts the bridge in `u:r:phhsu_daemon:s0`. |
| `scripts/gsi/build-gocolor7-test.py` | Builds the TrebleDroid image with `--android16 --display-bridge`, the stock waveform, authenticated ADB, and `vendor.display.disable_partial_split=1`. |
| `tools/epdbridge/cleanbuild/epdbridge.new` | Pinned bridge binary used for the earlier builds. The r4 binary is listed above. |
| `scripts/gsi/pack-gocolor7-test.py` | Packs and verifies the slot-A test `super.img`. |
| `bookedos-installer/color7.py` | Installer admission checks, pinned r5 package hashes, stock-first install and restore. |
| `downloads/goc7/bringup/gocolor7-a16-display-r3.img` | Previous raw system image. SHA-256 `d00266b063a0321936852e52e0e77fb6b0b13d1a623e2c73f3481a483497ba8e`. |
| `downloads/goc7/bringup/a16-display-r3-slot-a/manifest.json` | r3 package manifest and partition hashes. |
| `downloads/goc7/bringup/a16-slot-a/first-boot/` | Earlier panel test logs and screenshot evidence. |
| `downloads/goc7/stock-backup/` and `downloads/loader/sm6225.bin` | Verified stock backup, EDL write logs, and pinned programmer used on this unit. |

The image filesystem check, package verification, and 14 partition-layout tests passed. Full installer discovery ran 261 tests and reported one import error because `bookedos-installer/tests/go7-printgpt.txt` was missing, plus four skips. The firmware and test packages are local artifacts, and the ADB key is specific to the test Mac.

## Flashing and recovery notes

- The stock-first Color 7 installer deliberately erases userdata. The successful direct update used a separate, local EDL procedure that updated only the existing `system_a` extent. Fastbootd exposed the logical partition but rejected the actual write with `Unrecognized command flash`.
- On this unit, `adb reboot edl` worked during the r2 and r3 iterations. Use a fresh Sahara session, then verify the device identity, storage identity and capacity, GPT, active slot, unlock, boot and vbmeta hashes, snapshot state, and both copies of the live logical metadata using the repo's EDL checks. The validated slot-A extent is 2,211,401,728 bytes starting 1,048,576 bytes into physical `super`. A secondary metadata slot held a valid copy of the slot-A table after the fastboot attempt. Compare the active mapping and validate all metadata copies.
- The direct updater verified the full existing system hash, wrote only changed chunks in that extent, verified each write and the entire new system hash, and rebooted only after verification. The local script used in this chat is `/private/tmp/bookedos-color7-edl-display.py` if it is still present. Its source hash is pinned to the previous build. Review and update its preconditions before reuse. The stock backup and write logs remain under `downloads/goc7/stock-backup/`.
- Leave the current r8 system installed for diagnosis. If a later system-only write is interrupted, keep the tablet in EDL and inspect the transaction marker and log before any retry. The stock restore path is documented in `bookedos-installer/README.md` and erases userdata.
