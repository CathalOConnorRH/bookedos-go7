# Plan: BookedOS for the Onyx Boox Go Color 7 (Gen 1)

Status: proposal for review, 2026-12-02, branch `GoColor7Gen1` at `e8cc90d` ("BookedOS source snapshot").

**Update the same day: a Color 7 is connected and has been surveyed.** The measured facts are in
**`docs/GO-COLOR-7.md`**. Sections below keep the **[probe]** marker where something is still open and say
**[measured]** where the unit answered. Two of the three big unknowns came back good: the Color 7 is the
**same vendor generation as the Go 7** (Android 11 vendor, VNDK 30, kernel 4.19.157, Qualcomm SM6225, eMMC,
virtual A/B, **bootloader already unlocked**) and its panel geometry is **identical** (1264 × 1680 @ 300 dpi).
One came back as a new risk: **super is 4 GiB, not the Go 7's 6 GiB** (§12). And there is **no pen digitizer**,
which removes the pen half of the port.

---

## 0. What this repo actually is, in build terms

There is no top-level build. Five separate build domains, each with its own toolchain:

| Domain | Where | Toolchain | Output |
| --- | --- | --- | --- |
| Apps (11) + shared UI lib | `apps/*`, `libs/booked-ui` | Gradle 8.14.3, JDK 21, `compileSdk 36`, `minSdk 34` | APKs (unit tests on host) |
| Display engine | `tools/epdbridge/cleanbuild/epdbridge.c` (~12 000 lines) + `engine.h`, `coord.h` | musl gcc 14.2 in a container, `-static-pie` aarch64 | `/system/bin/epdbridge` |
| Resource overlays | `overlays/*` | `aapt2` + the device's own `framework-res`/`SystemUI` APKs on `-I` | overlay APKs |
| System image | `scripts/gsi/patch-aosp17.py` → `build-super.py` → `flash.py` | Python 3.10+, `lpmake`, EDL (bkerler), ext4 images | `super-gsi.img`, `go7-bookedos-<v>-system.img` |
| Installer + OTA | `bookedos-installer/bookedos.py`, `tools/installer-stage.py`, `tools/release/` | Python, bundled CPython, EDL payload | `go7-bookedos-<v>-installer.zip`, feed payloads |

Device identity is carried by **one word**: `/system/etc/epdbridge.device` (`go7`, `palma1`). That is the seam
this port should widen rather than work around.

Two facts established since the first draft change the shape of this plan:

- **Stock build 9661 is decryptable** (`Hagb/decryptBooxUpdateUpx`, `GoColor7` row in `BooxKeys.csv`), so stock
  `boot`/`dtbo`/`vbmeta` are in hand and verified against the running kernel — `GO-COLOR-7.md` §9. Rooting this
  device is reversible, which was the blocker on every hardware question.
- **The panel is named in the stock device tree**: E Ink **ED070KC3** (7" Kaleido 3) on a **Moxion MXO1300**,
  DSI **command mode at 24 bpp**, 40 MHz pixel clock, **~56.2 ms per full frame** — not Go 7's 11.25 ms.

---

## 1. Definition of done (a ladder, not a switch)

| Level | Outcome | Gate |
| --- | --- | --- |
| **D0** | Color 7 surveyed: panel, controller ABI, vendor/kernel generation, partition table, front light, pen, buttons | **G1** go/no-go |
| **D1** | Stock-based image boots on the Color 7 with a *monochrome* refresh path driven by `epdbridge` (`--device goc7`), and the stock backup + restore round-trips | **G2** |
| **D2** | Colour works: colour quantisation + waveforms chosen by measurement, colour ghosting cleanup, colour sleep/off images | **G3** |
| **D3** | Feature parity with the Go 7 build (refresh modes, typing, pen, quick panel, reader, notes, clock, updater) | **G4** |
| **D4** | Shippable: `goc7-bookedos-x.y.z-installer.zip`, own OTA channel and keys, docs, tests green | **G5** |

D2 is the only level with genuine research risk. Everything else is parameterisation and testing.
**Do not start D3 before G3** — a refresh engine tuned on the wrong colour waveforms wastes weeks.

---

## 2. How device-specific the code is today (inspection map)

| Area | File:line | What is Go 7 specific | Colour impact |
| --- | --- | --- | --- |
| Device profile | `tools/epdbridge/cleanbuild/epdbridge.c:136-165` | `enum { DEV_GO7, DEV_PALMA1 }`, word `go7`/`palma1`, fail-closed hardware cross-check | New `DEV_GOC7` profile + its own `ebc_send` allow-list |
| Panel geometry | `epdbridge.c:125-128` (`scr_w=1264, scr_h=1680`, `SCREEN_MAX 1680`; Palma `1648x824`) | Hardcoded default + max | **Same 1264×1680 @ 300 dpi [measured] — no geometry change needed** |
| Panel ABI | `epdbridge.c:59-71` `struct ebc_update` = NXP `mxcfb_update_data` (`/dev/ebc` ioctl `0x700c`), `dither`, `quant_bit`, `alt_buffer_data` | Waveforms 1/2/4/8/15, `UPD_PARTIAL/FULL`, `0x1000` temp sentinel | **Colour waveforms, colour LUT, ASD/alt-buffer semantics unknown [probe]** |
| Greyscale pipeline | diff → 4-level grey quantisation, `EPDC_FLAG_FORCE_MONOCHROME` 1-bit fast path, alt-buffer dither | Monochrome-only by design | The colour gap lives here (see §7) |
| Completion / timing | frame counter via DRM plane `fb_id` polling (12 ms), `11.25 ms/frame` scan model, `busy_until`, `coord` ledger | Measured on the Go 7 panel | Colour drives are slower; every constant must be re-measured |
| Front light | `epdbridge.c:942-943`, `6348-6350`: `/sys/class/backlight/onyx_bl_br`, `onyx_bl_ct`, `panel0*`, `/sys/class/sepdc/debug/night_mode` | Onyx vendor nodes | Probably identical **[probe]** |
| Sleep / power-off pictures | `apps/epdsettings/.../UserPictures.kt:26-27` `PANEL_W=1264 PANEL_H=1680`, writes **PGM (greyscale)** | Size + 8-bit grey | Colour sleep image needs PNG/APNG and colour artwork |
| Apps reading the device word | `epdsettings`: `MainActivity.kt:727`, `EinkEventService.kt:287`, `QuickPanelActivity.kt:220` (all `== "palma1"`) | Boolean device test | Needs a real device profile object, not `isPalma` |
| Reader layout | `apps/reader/.../Importer.kt:219` `book.layout(1264, 1680, …)`, `Design.kt:30` "632×840 dp = 1264×1680 at 2×" | Resolution + density assumptions | **[probe]** same size/density? |
| Resource overlays | `overlays/*`, `overlays/config/config.xml`, `tools/a17-overlay-build.sh` (needs `reports/framework-res-device.apk`, `reports/SystemUI-orig-device.apk`) | Linked against the **Go 7's own** framework/SystemUI binaries | Must be re-linked against the Color 7's pulled APKs |
| Partition table | `scripts/gsi/gsikit.py:37-49` (`super` = `mmcblk0p15` 6 442 450 944 B, boot/dtbo/vbmeta/metadata, eMMC), `LOADER=downloads/go7_loader.bin` + `LOADER_SHA` | Go 7 GPT, eMMC, one pinned EDL programmer | Color 7 table + its **own** firehose loader |
| super layout | `scripts/gsi/build-super.py:138-141` (`qti_dynamic_partitions`, group cap 6 438 256 640, super 6 442 450 944, virtual A/B) | Measured on the Go 7 | **Color 7 super is 4.00 GiB at `mmcblk0p13` [measured] — ~2 GiB less headroom, see §12** |
| Base-image recipe | `scripts/gsi/patch-aosp17.py:22-…`: "Onyx Go 7, **Android 11 vendor, VNDK 30, kernel 4.19.157**"; patches A (BPF/kernel), B (VNDK 30 apex + `mapping/30.0.cil`), C (compat matrix level 5), M (cgroup v2 option), I (`/dev/ion` labels), … | Whole recipe keyed to that vendor generation | **Decisive unknown [probe]** |
| Release identity | `tools/release/release_names.py:20`: `GO7_LINEAGE = {"device": "Go7", "device_id": "go7", "channel_family": "go7-lineage"}`; channels `v2/go7/lineage` | Single device id | New id + channel + keys |
| Installer | `bookedos-installer/bookedos.py:127-129` (`MODEL_OPT`, `model_ok`, `_edl_guards`) | The Sahara hwid/pkhash values that tell one model from another **ship OFF** until qualified on hardware; one GPT fixture (`tests/go7-printgpt.txt`) | Two model families make this check mandatory, not optional |
| Dev-loop pushers | `tools/a17-*.sh`, `scripts/gsi/stress-*.sh`, `wave-matrix.sh` (hardcoded `632 1300` taps, `1264x1600` rects) | Go 7 geometry | Parameterise by device |

---

## 3. The two facts that decide the whole plan

**F1 — Vendor generation: ANSWERED 2026-12-02, and it is the good answer [measured].** The Color 7 runs
`Onyx/GoColor7/GoColor7:**11**/…4.2-rel…` with `ro.vndk.version = 30`, `ro.board.api_level = 30` and kernel
**4.19.157-perf** on a Qualcomm **SM6225 (bengal)**, eMMC, virtual A/B — the same generation the Go 7 recipe
was written for. `patch-aosp17.py`'s patches A/B/C/I/H/M therefore carry over for the same reasons; what
changes are per-device values (partitions, loader, base blobs), not the recipe. **Gate G1a: passed.**
System side is Android 12 (`qssi-user`, `SP1A.210812.016`), and `ro.boot.flash.locked = 0` /
`verifiedbootstate = orange`, so a rooted dev environment needs no unlock wipe. **Confirmed live** (§18):
`flash.locked=0`, `vbmeta.device_state=unlocked`, slot `_a`, SoC **SM6225**, storage **eMMC**
(`bootdevice` → `soc/4744000.sdhci`, so the eMMC-vs-UFS question in Phase 0 step 2 is answered), and
userdata wiped-empty — someone already unlocked and reset this unit in an earlier session.

**F2 — Colour control.** On the Go 7's driver the daemon's `dither`, `quant_bit` and `alt_buffer_data` fields are
documented as ignored; everything goes through waveform numbers measured on glass. Kaleido 3 colour on Onyx
normally needs amplitude-shift dithering plus a colour waveform, and the exact ioctl/waveform/flag combination is
a per-panel fact. This is the one place where the port can fail outright.
→ Gate **G1b**: a standalone probe program that produces *one correct colour square* on the Color 7 panel.

*Status after the stock package analysis: far less blind than "unknown", still unmeasured.* From the decrypted
`dtbo`/kernel alone: panel **ED070KC3**, controller **Moxion MXO1300** (`onyx,mxo`, `mxo_mxo1300_nvc`), DSI
**cmd mode / 24 bpp / `rgb_swap_grb`**, front light on **DCS** (`bl_ctrl_dcs`, 0-255) behind Onyx's 0-32 sysfs
pair, and an update path that is a **LUT-indexed waveform queue with four `lut_map` slots**
(`waveform_desc … lut_map[%x][%x][%x][%x]`, `lut[%d] marker[%d] waveform[%d] update[%d] frame_cur[%d]
frame_total[%d]`, `ONYX_EBC_DRIVER_VERSION_2.00`, ops `GET_EBC_BUFFER` / `SET_EBC_SEND_BUFFER` /
`GET_EBC_BUFFER_INFO` / `SET_EBC_UPDATE_SCHEME`). What is still missing is the mapping from mode values — and
from the vendor's `Normal`/`Speed`/`HD`/`Regal` — to colour behaviour. Probe question, not a mystery.

*Status after the vendor-API pass on the live unit (`GO-COLOR-7.md` §10): the naming side of that question is
closed, the measurement side is not.* `framework.jar` + `dumpsys oec_service` + the per-model JSON in
`framework-res` give the vendor's own vocabulary outright: `UPDATE_MODE_*` = `normal/DEFAULT 0`, `DU 1`,
`A2 2`, `REGAL 3`, `X 4`, `REGAL_PLUS 5`; colour sets `optimal`/`vivid`/`custom`; `EpdColorMode` CFA = 1, and
`gocolor7_eac.json` is exactly `epdColorMode: 1`, `enableXMode: false`, `useRegalPlusMode: true` — so the
vendor's *configuration* is Normal/DU/A2/Regal/**Regal+**, *not* X. That is a product setting, not a kernel
limit: §20.2 shows framework mode 4 (`X`) has a waveform on this panel anyway (slot 6, 238 B at temp 0). Saturation 0-100, CFA brightness 0-5, contrast and
gamma 0-100, `ditherThreshold` 128|180, `quantBits` 3 are all read rather than guessed.

Two things that pass did **not** give us: (a) writes from `shell` are silently refused by the vendor service —
every setter returns success and every getter afterwards reports the old value — so nothing about actual panel
behaviour was measured; (b) the driver's accepted values and LUT selection were unread, which is `/dev/ebc`
territory (root). Treat the vendor numbers as the *target surface* our UI must present, not as the driver's ABI.

**(b) is now closed offline** — `GO-COLOR-7.md` §12, no device involved. `ebc_ioctl` is at `0x57161c` and
jump-tables over `cmd ∈ 0x7002..0x7029`; our `CMD_UPDATE 0x700c` and `CMD_SCHEME 0x7006` are both accepted, so
the Go 7 `_IO(0x70,n)` ABI carries over unchanged. The update struct the driver copies is **40 bytes**, which
means `quant_bit` and `alt_buffer_data` in our 72-byte `struct ebc_update` are never read — `EPDC_FLAG_USE_ALT_BUFFER`
is dead on this panel — while `UPD_FLAG_DRIVE 0x10000` is confirmed and `0x20000`/`0x40000` are Onyx additions.
17 commands are accepted and each has its own arm (`cmd → arm` table in §12); `0x7006` reaches
`SET_EBC_UPDATE_SCHEME`, `0x7002` is `GET_EBC_DRIVER_SN`, and the `0x701d`–`0x7029` group are scalar `get_user` /
`put_user` setters and getters backed by TCON registers (`CMD_TCON_CONTRAST`, `..._DISPLAY_MODE`,
`..._A2_FRAME_NUM`, `..._A2_THRESHOLD_WHITE/BLACK`) — i.e. the controls the vendor app exposes have a direct
kernel door, which is also a `/dev/ebc`-permission matter. Kernel is **4.19.157 + clang 10**, not the 3.18 the OTA
metadata implied, which softens the premise of decision **D2**.

**Two findings change the shape of the colour work** (`GO-COLOR-7.md` §13, §15):

* **Colour is generated in firmware files, not in the driver.** The panel is an Onyx **MXO1300 FPGA bridge**
  (`onyx,mxo`, I2C 0x40, programmed at boot) driving a **LFCPNX100 TCON** with a **MAX17135** power IC, and the
  driver `request_firmware_nowait`s **`waveform/eink_waveform.wbf`** plus `mxo/mxo1300_nvcm_8x.ied` and
  `lfcpnx/lfcpnx100_tcon_fw_*.bin` (filename table at `0x3334148`). A waveform is a parsed container with a
  mode × temperature table. So a third-party update chooses the *mode index and pixel encoding*, never the
  waveform — and **any image we flash must keep those files reachable** or the panel has no waveforms.
  Resolved by §19: the `.wbf` is at **`/system/waveform/`**, i.e. under the system side rather than vendor,
  so a GSI swap that drops `/system/waveform` would kill refresh; and the `.ied`/TCON blobs are in **no**
  partition the OTA ships, so they cannot be re-supplied by anything we build — another reason stock
  `vendor`/`persist` are not replaceable.
* **Mode numbers go through a per-panel map — and it is readable offline, which this plan used to deny.**
  19 descriptors of 76 bytes (`{u32 mode_version; u32 flag; s32 map[17];}`) at `0x37ea000+0x2f8`, **statically
  initialised in `.data`** — so a raw ARM64 `Image` carries them verbatim; only `.bss` is absent. The `.wbf`
  does not *build* the table, its `mode_version` byte (here **22**) selects which row applies (§20.2). The
  earlier wording here, "built from that file … zero-filled in the `Image`", was wrong on both counts.
  Resolved map for this panel: framework {0, 1, 2, 4, 5, 7, 11, 13, 15, 16} have a waveform (9 slots, not
  identity: `4→6`, `5→4`, `7→3`, `11→5`, `13→4`, `15→8`, `16→7`); {3, 6, 8, 9, 10, 12} return -1; 14 is a
  sentinel. The Regal `map[5]`↔`map[16]` swap **does not fire here** (its `waveform_file_format` ≥ 1 guard is
  absent from the shipped DT). So the `+0x10` values seen in §12 remain one code path's shape and must not be
  encoded in a profile: pass framework `UPDATE_MODE_*` numbers and let the driver map, which is what the
  daemon already does — **but see the handoff §2 step 1: five `WAVE_*` constants the daemon sends have no
  entry here at all, `WAVE_DEEP_GC`=12 included, and `wave_ok()` passes them on a Go 7 measurement.**

**Superseded by the read-only session (`GO-COLOR-7.md` §17).** The `adb pull` assumed above was aimed
at `/vendor/firmware`, which is unreadable to `shell` (SELinux `vendor_file`, `Enforcing`; `ls` cannot
even `stat` it), and the waveforms turn out *not* to be embedded in the kernel despite
`CONFIG_EXTRA_FIRMWARE` naming them — `boot.img`'s kernel decompresses byte-identically to our
`kernel-9661` and contains no cpio archive. The conclusion drawn there, that `.wbf` therefore needs
root or a `vendor.img` extraction, **was also wrong**:

**Obtained offline (`GO-COLOR-7.md` §19).** The waveforms are not in `vendor` — they ship at
**`/system/waveform/eink_waveform.wbf`** (599 622 B, sha256 `85a613f4…`), extracted from `system.img`
in about 90 s with `payload-dumper-go` plus `debugfs`. No root, no device contact. The `mxo/*.ied` and
`lfcpnx` blobs are in **no** partition the OTA ships, so those still need a rooted read — and they are
boot-loaded FPGA config, which makes `persist` a backup priority and stock `vendor`/`persist` something
a replacement build must not disturb.

**And G1b can no longer run first.** `/dev/ebc` on the live unit is `crw------- root root`,
label `ebc_device` — there is no unprivileged route to the ioctl interface on stock, so a
"throwaway probe on stock, before we take any risk" is not a thing that can be built. Two
consequences, both worth deciding deliberately rather than drifting into:

1. The cheap de-risking that remains on stock is **observation, not control**: the vendor's own
   `oec_service` exposes the real knob set (per-app `refresh_mode_N`, `updateMode`, CFA colour
   saturation, `supportRegal:false`) and `/sys/devices/virtual/sepdc/debug/frame[...]` counts real
   frames from an unprivileged context — usable as an honest "did it reach the glass" signal.
2. Any probe that *drives* the panel needs a rooted context, which means the unlock/flash decision
   (ground rule 1) now sits **upstream of G1b**, not downstream of it. The plan's ordering
   ("G1b probe first, before any risk") should be read as: G1b-observe on stock; G1b-drive after G2.

One open question the config raises, cheaply testable once a binary can be built:
`CONFIG_ONYX_EPDC_SEND_MODE_VIDEO=y` with `TCON_TYPE_LCDIF` suggests the panel is fed video-style by
the TCON and colour is applied by the FPGA from the `.wbf`. If so, an ordinary DRM scanout of an RGB
buffer may already display colour with no `/dev/ebc` call at all, and the ioctl layer becomes tuning
rather than the display path — which would make this port much smaller than D2 currently assumes.
(`/dev/dri/card0` is 0666 on the live unit, so the *DAC* half of that test is already permissive.)

---

## 4. Baseline measured on this machine (2026-12-02)

Environment: macOS arm64, Python 3.14.10, JBR 21.0.11, Android SDK `~/Library/Android/sdk`
(platforms `android-36`, `android-37.0`; build-tools 35/36), `adb`/`fastboot` present, **podman 6.0.2** (no docker).

| Check | Command | Result |
| --- | --- | --- |
| Gradle (any app) | `cd apps/calculator && ./gradlew help` | **FAILS**: `IllegalArgumentException: 25.0.4.1` from the Kotlin DSL compiler |
| …cause | `gradle.properties:2` in **all 12** projects pins `org.gradle.java.home=/Applications/Android Studio.app/Contents/jbr/Contents/Home`, whose `release` says `JAVA_VERSION="25.0.4.1"`; Gradle 8.14.3's bundled Kotlin cannot parse it | fix in Phase 1 |
| Gradle with JDK 21 | `-Dorg.gradle.java.home=<jbr-21>` + `ANDROID_HOME=$HOME/Library/Android/sdk` | `BUILD SUCCESSFUL` |
| App unit tests | `:core:test` | pass |
| Android APK | `:app:assembleDebug` | **APK produced** (2.4 MB) |
| Daemon host tests | `sh tools/epdbridge/cleanbuild/test/run.sh` | `166 cases, 4 failed` |
| Daemon cross-build | podman + `tools/epdbridge/builder.Dockerfile` | **builds**: ELF aarch64 static-pie, 0 errors / 95 warnings, `sha256 1370d28b3e00…` |
| …vs. the pin | `patch-aosp17.py` `PINNED["epdbridge"] = "1d27aa1c9296"` | **mismatch** → a rebuilt daemon cannot enter the image until the pin is updated or the source is restored |
| Installer unit tests | `cd bookedos-installer && python3 -m unittest discover -s tests` | **errors**: fixture `tests/go7-printgpt.txt` missing from the tree (101 tests blocked) |
| `scripts/gsi` tests | `python3 -m unittest discover -s scripts/gsi -p 'test_*.py'` | 13 tests, **2 failures + 1 error** — all need the real `backups/boot_a.img` from a device backup |
| `tools/gsi/test_guard_first.py` | | **OK** (7) |
| `tools/gsi/test_recipe_guards.py` | | **FAILS**: imports missing `tools/gsi/build-tethering.py` |
| `tools/release/tests` | `python3 -m unittest discover -s .` | **OK** (40) |
| CI | `.github/` has issues/PR templates only | **no workflows** — nothing runs on push |
| Build inputs | `downloads/`, `backups/`, `reports/`, `docs/specs/`, `tools/waveform/`, `tools/fakeuname/`, `apps/*/dist/`, `tools/gsi/build-tethering.py` | **absent** (gitignored or not in the snapshot) — the image build cannot run here yet |

So: **apps and the daemon are buildable and testable here today** (with one JDK workaround). **The system image,
installer payload and OTA are not**, because their inputs are not in the tree. That asymmetry drives the phase order.

---

## 5. Phase 0 — Survey the Color 7 (2–3 days, no writes, no risk)

Deliverables: `docs/GO-COLOR-7.md` (the device's facts) and `downloads/survey/goc7/` (raw captures, gitignored).
Work only in read mode: never flash, never `mount -o remount,rw`.

1. **Identity & vendor stack** — `adb shell getprop` full dump: `ro.product.model/device/name/brand`,
   `ro.build.version.release|sdk|sdk_full`, `ro.boot.bootloader`, `ro.hardware`, `ro.board.platform`,
   `ro.vendor.build.fingerprint`, `ro.booxos.build`. → answers **F1/G1a**.
2. **Kernel & SoC** — *done for the Color 7* (§18): kernel `4.19.157-perf-g9166c6b52b21-dirty`, SoC
   **SM6225**, storage **eMMC** via `4744000.sdhci`. Remaining here is only `cpuinfo` detail,
   `/proc/mtd`, `cat /proc/device-tree/compatible`.
3. **Panel & controller** — `ls -l /sys/class/sepdc /sys/class/ebc`, `cat /sys/class/ebc/version`,
   `/sys/class/sepdc/debug/*`, `ls /dev/ebc* /dev/dri/*`, `modetest`/DRM plane dump, `wm size`, `wm density`,
   `/proc/device-tree` panel node (panel model string, e.g. Kaleido 3 part), `dumpsys SurfaceFlinger | head -60`.
   Capture the stock colour behaviour for reference: which refresh modes the stock OS exposes on this model
   (Colour/Balanced/Fast, "Regal", "Anti-flicker") and screenshots of each. → **F2/G1b**.
4. **Stock colour reference app** — keep stock ROM's gallery/photo viewer; record what a colour photo looks like,
   and grab the vendor's e-ink service name + `service list` so we can see how the stock stack drives colour.
5. **Front light, buttons, pen, sensors** — `ls /sys/class/backlight`, values of `onyx_bl_br|onyx_bl_ct|panel0*`,
   `getevent -pl` (keycodes for the Go 7 side buttons/customisable key), pen device nodes, `/sys/class/power_supply/*`.
6. **Partitions & flashing** — `adb shell ls -l /dev/block/by-name`, sizes from
   `/sys/block/*/`*/size`, `ls -l /dev/block/mapper`; then a **full EDL stock backup** (the installer's Backup,
   with userdata excluded) → `backups/gsi/`. Capture its `manifest.json`, `printgpt` output (→ a new installer
   fixture `goc7-printgpt.txt`), the device's **own EDL firehose loader** (needed for `gsikit.LOADER`), and the
   Sahara answers in flashing mode — `hwid` and the public-key hash — which is what the installer's model check
   needs (`bookedos.py:127-129`); record them for the Color 7 and the Go 7 alike.
7. **Recovery of the recipe inputs** — pull `framework-res.apk`, `SystemUI.apk`, `Settings.apk`, the launcher,
   `boot.img`/`dtbo.img` hashes into `reports/` so overlays and the rebase can be linked. **G1c**.

**Gate G1** (go/no-go) = G1a vendor generation classified · G1b one correct colour square produced with a throwaway
probe · G1c stock backup taken and verified + loader in hand. If G1b fails, the port stops here and the finding is
written up; no app work is started.

Probe program: extend the existing pattern in `scripts/gsi/wave-matrix.sh` /
`tools/epdbridge/cleanbuild` into a tiny `epdprobe.c` (a few hundred lines: open `/dev/ebc`, fill
`struct ebc_update`, sweep `waveform_mode × update_mode × flags × dither × quant_bit` over a 200×200 colour
square, print the ioctl result). It is the same `struct ebc_update` the daemon already declares verbatim.

---

## 6. Phase 1 — Make the tree build and test on a clean machine (1–2 days, parallel, device-free)

This is worth doing whatever G1 says, and it is what makes the rest measurable.

1. **JDK pin.** Replace the hardcoded `org.gradle.java.home` in all 12 `gradle.properties` with either a commented
   line plus a documented `JAVA_HOME` requirement, or a JDK-21 toolchain (`settings.gradle.kts` +
   `org.gradle.java.installations.auto-detect`). Until then document the workaround:
   `ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew -Dorg.gradle.java.home="$(/usr/libexec/java_home -v 21)" test`.
2. **`scripts/env.sh`** exporting `JAVA_HOME`, `ANDROID_HOME`, `PATH`, plus `scripts/prebake.sh` that verifies the
   optional inputs (`downloads/`, `backups/`, `reports/`, loader hash) and prints exactly which build domains are
   possible on this machine. Today's silent failure mode is a builder discovering missing inputs deep inside a script.
3. **Restore/replace the missing test fixture** `bookedos-installer/tests/go7-printgpt.txt` (from the Go 7 backup
   manifest — or generate a synthetic GPT text the parser accepts) so the 101 installer tests run again.
4. **Fix the 4 stale C host-test cases.** `rules_host_test.c:109-116` calls `sleep_deadline()` with *minutes*
   (`30`, `240`) while the implementation (`epdbridge.c:1659`, `d = deep_since + deep_wait`) and the only real caller
   (`epdbridge.c:684`, passing `deep_wait_s()`) use *seconds*. Decide which is the contract, fix the other, and get
   `run.sh` to exit 0. This is a real, currently-red suite and it must be green before any device-profile change lands.
5. **Missing inputs**: `tools/gsi/build-tethering.py` (imported by `test_recipe_guards.py`) and
   `docs/A17-REBAKE-INVENTORY.md` / `docs/specs/*` referenced from `patch-aosp17.py`. Either restore them or point the
   references at what exists.
6. **Docs**: `docs/BUILD.md` says Docker; this machine has podman. Document both (and the fact that
   `builder.Dockerfile` builds `boox-bridge-builder:1` while BUILD.md's command tags it `bookedos-epd-builder`).
   Note that the aarch64 container on Apple Silicon produces the device binary natively — no cross-toolchain needed.
7. **Add `.github/workflows/ci.yml`** running everything that needs no device and no `downloads/`: the C host test,
   the four Python suites, `./gradlew test assembleDebug` for every app. This is the regression net for the port and
   it does not exist today.
8. **New `tools/check.sh`** = one command for "everything testable without a device", printing a per-domain table.

Exit criteria: `tools/check.sh` green on a fresh clone + this machine, and CI green on the PR.

---

## 7. Phase 2 — Colour refresh engine (the research; 2–4 weeks)

Only the daemon and a probe harness. Start with a written spike (`docs/research/goc7-colour.md`, the repo's habit):
every waveform/flag/rect combination tried, its measured latency and its photograph, before any policy code.

1. **Colour pipeline decisions** (each backed by a measurement, not by assumption):
   - colour quantisation of the XRGB frame (Kaleido 3 = 4 colour levels + 4 grey levels in practice) and the
     dithering that hides its banding; the existing 4-level **grey** path cannot be reused unchanged.
   - how colour reaches the panel: one colour waveform over the full frame, or the `alt_buffer_data` + ASD route,
     or a vendor colour flag. Which of `dither`/`quant_bit`/`alt_buffer_data` the Color 7's driver honours.
   - the cost model: frames × ms for each waveform on this panel, replacing the Go 7's `11.25 ms/frame` model.
2. **Re-measure the engine's constants** on the Color 7: settle times, `burst_ms`, `full_every`, the coordinator's
   `0.2 s start latency + frames × 12.04 ms + 30 ms` deadline, typing wave, `wave_gate`.
3. **Mode table for colour**: the seven modes (`quality fast a2 regal web reading live`) need colour behaviour
   defined per mode, and the Refresh Lab UI in E-Ink Settings needs to show what it is doing in colour terms.
4. **Ghosting policy in colour**: colour ghosting looks different from grey; the cleanup rule (full flash cadence,
   dark-grey enhancement, `a2_dirty` cleanup) needs a colour variant with its own measured thresholds.
5. **Colour sleep / power-off images**: `UserPictures.kt` writes greyscale **PGM** at a hardcoded 1264×1680;
   colour needs PNG (or the driver's accepted format) and colour artwork; `PANEL_W/PANEL_H` become device-profile data.
6. **Colour-aware apps**: the reader's text path can stay monochrome (sharper and faster on Kaleido 3), while
   images, covers, weather art, wallpapers and the clock need colour; keep the choice per-app and testable.

**Gate G3** = a colour test chart and a colour photo displayed on the Color 7 with (a) no visible banding the
stock ROM does not also show, (b) a full-clean cadence that removes colour ghosting, (c) typing latency within
10 % of the Go 7's numbers for text.

---

## 8. Phase 3 — Device profile in the tree, mono first (about 1 week)

Deliberately before §7 in *code*, after it in *scope*: get black-on-white working first.

1. `epdbridge.c` device profile: `DEV_GOC7`, word `goc7`, its hardware cross-check (which of `/sys/class/sepdc`,
   `/sys/class/ebc`, `/dev/ebc` exist on the Color 7), panel size from the survey, and a **fail-closed allow-list
   of waveforms/flags/update modes** exactly as the Palma profile does in `ebc_send`. Keep `--device NAME` working
   so the profile can be tested by pushing a binary onto a stock Color 7 with no image.
2. Geometry: `SCREEN_MAX`, the DRM plane reader, rotation/axis mapping (`ui_rows`, `touch_low`) validated on the
   Color 7's panel orientation.
3. **Kill the boolean device tests in Kotlin.** Replace `palma == …` in `MainActivity.kt:727`,
   `EinkEventService.kt:287`, `QuickPanelActivity.kt:220` with a small shared `DeviceProfile` in
   `libs/booked-ui` (id, panel w/h, density, buttons, colour yes/no), read from the device word with a documented
   fallback, and inject it in tests. Add `UserPictures.PANEL_W/H` and `Importer.kt:219`'s `layout(1264, 1680)` to it.
4. Device-specific drawings: the quick panel and setup wizard draw device silhouettes
   (`tools/gen-setupwizard-device-words.py`, `make-palma-rot-icons.py`) — a Go Color 7 artwork set is needed.
5. Host tests for every pure decision added (the `HOSTTEST BEGIN/END` extraction pattern in `test/run.sh`), so the
   profile logic is tested without a device.

---

## 9. Phase 4 — System image for the Color 7 (about 1 week after G1)

1. **Parameterise the recipe by device.** Today `patch-aosp17.py` is one recipe with the Go 7's facts inline.
   Introduce `scripts/gsi/devices/<id>.py` (or JSON) holding: base image + hashes, rebake input folder + `PINNED`,
   the vendor-generation switch (which of patches A/B/C/M apply), partition table, loader + hash, super/group sizes,
   device word, release identity. Go 7 keeps today's values byte-for-byte; `goc7` gets new ones.
   Guard it with a test that the Go 7 profile still produces the current bytes (the tree's habit of pinning inputs).
2. **`gsikit.py`**: `PARTITIONS`, `LOADER`, `LOADER_SHA`, `TOTAL_BYTES` become per-device (loaded from the new file).
   `build-super.py`: super size, group cap, virtual-A/B details from the survey.
3. **Overlays**: re-pull the Color 7's own `framework-res`/`SystemUI` and rebuild every overlay against them
   (`tools/a17-overlay-build.sh` already refuses to guess). Re-verify each overlay's effect on the new device, one
   overlay per commit — the tree records several crashes caused by wrongly-linked overlays.
4. **Debloat list** re-checked for the Color 7's vendor image (camera removal is wrong if it has a camera).
5. `docs/BUILD.md` gains the second device's command lines; `docs/INSTALL.md` gains the Color 7 section.

---

## 10. Phase 5 — Installer, releases and OTA (3–5 days)

1. `tools/release/release_names.py`: add `GOC7_LINEAGE = {"device": "GoColor7", "device_id": "goc7", "variant":
   "lineage", "channel_family": "goc7-lineage"}` (name to agree with the feed owner); update its 8 tests.
2. Feed: `v2/goc7/lineage/{stable,beta}` on ota.bookedos.dev, separate key list, `apps/updater` channel + boot guard
   tests updated; never mix the two device families in one channel — the updater must refuse a payload for another
   `device_id` (test that refusal).
3. **Qualify and turn on the installer's model check.** `bookedos.py:127-129` ships it off because the
   `hwid=…,pkhash=…` values were never qualified on hardware. With two device families in flashing mode it becomes
   mandatory: each payload carries its own values (captured on the Color 7 in Phase 0 step 6), and a test must prove
   that a Go 7 payload refuses a Color 7 and vice versa **before a single loader byte is sent**. This is the one
   change that can brick a user's device if left off.
4. `bookedos-installer`: new GPT fixture `goc7-printgpt.txt`, `payload/` staging for the new image set, the loader
   bundled, README/INSTALL text, and the whole `python3 -m unittest discover -s tests` suite green for both devices.
5. `tools/installer-stage.py --image` for the Color 7 set; `tools/release_kit.py` produces
   `goc7-bookedos-x.y.z-installer.zip`.

---

## 11. Phase 6 — The test plan (runs alongside every phase, not at the end)

### L0 — Static / offline, no device (`tools/check.sh`, CI on every push)
| Suite | Command | Today |
| --- | --- | --- |
| Engine host rules (C) | `sh tools/epdbridge/cleanbuild/test/run.sh` | 166 cases, **4 red** → must be 0 |
| Installer | `python3 -m unittest discover -s bookedos-installer/tests` | **blocked on fixture** → green |
| GSI backup guards | `python3 -m unittest discover -s scripts/gsi -p 'test_*.py'` | 3 need a real `backups/boot_a.img`; make them skip cleanly when absent |
| Recipe guards | `python3 tools/gsi/test_recipe_guards.py`, `test_guard_first.py` | 17 + 7, one **broken import** |
| Release tooling | `python3 -m unittest discover -s tools/release/tests` | **40 green** |
| Apps | `for a in apps/*; do (cd $a && ./gradlew test); done` | green with the JDK fix |
| Web OTA | `cd web/ota && npm ci && npm test` | not yet run here — add to CI |
| License/provenance | REUSE + `.gitleaks.toml` check | add to CI |

### L1 — Cross-build
`builder.Dockerfile` container produces the aarch64 static-pie binary; the build **asserts** the binary's sha256
against the device profile's pin and fails on drift with a message naming both hashes (today's mismatch would have
been a silent surprise later).

### L2 — Device bring-up smoke (per push, one script `tools/goc7-smoke.sh`)
boot to launcher · `epdbridge: device goc7, panel WxH` in the log · one full clean · one partial · one tap ·
front light both channels · buttons · pen draw · Wi-Fi connect · sleep + wake restores image · deep sleep + wake ·
`/sys/class/sepdc/debug/status` shows no stuck `epdctask_status` and `dmesg | grep -c "epdc error"` unchanged.
Pass = 3 consecutive boots with zero panel errors, using the existing `stress-matrix.sh` / `stress-verify.sh`
pattern with their hardcoded Go 7 coordinates replaced by device values.

### L3 — Refresh quality matrix (the port's real proof)
Rows = the seven modes × {Settings scroll, typing in Notes, pen writing, page turn in Reader, colour photo,
video 5 s, drag a widget, keyboard popup, quick panel}. Columns = measured latency, ghosting score (photographed
and compared against a reference sheet), stuck-update count, `epdc error` count. Two reference columns: **stock
Color 7 ROM** and **BookedOS Go 7**. Rule: no cell worse than stock by more than a stated margin; colour cells
judged against the stock ROM's colour cells, since Go 7 has none.

### L4 — Soak & failure injection
8 h mixed stress (`stress-bands.sh`, `stress-matrix*.sh` adapted); OTA failure injection mid-flash (kill USB at
25 %/75 % → fallback slot boots); restore-from-backup round-trip verified by the installer's own per-GiB hashes;
power-off sleep image survives; 100 page turns with no manual refresh; 1000 keystrokes.

### L5 — Upgrade & compatibility
Stock → BookedOS on a fresh Color 7; backup → install → restore returns to stock with data intact; OTA from the
device's own channel only; the Go 7 path is byte-identical before and after every shared-code change (compare the
built system image hash for the Go 7 profile in CI).

### Results artifact
`docs/testing/goc7-<date>.md`, one row per L2/L3 case with pass/fail, measured numbers and photographs, linked from
the PR. No device-facing feature merges without its row.

---

## 12. Risks

| Risk | Likelihood | Impact | Mitigation |
| --- | --- | --- | --- |
| Colour panel cannot be driven well outside the vendor stack (F2) | medium | kills the feature, not the port | was "G1b probe first" — impossible on stock, `/dev/ebc` is 0600 root (§17); now: observe `oec_service` on stock, then probe from a rooted context after G2. Fallback unchanged: mono-only with colour passthrough |
| No unprivileged route to any panel control (`/dev/ebc` 0600) | **confirmed** | reorders G1b after the root decision | `GO-COLOR-7.md` §17; decide the unlock question before writing probe code. Narrowed by §19: this is now only about `/dev/ebc` — the waveform files were never gated, they were in `/system` |
| FPGA config (`mxo/*.ied`, `lfcpnx`) lives outside the OTA, probably on `persist` | **new, from §19** | a build that disturbs it may leave the panel dark, and nothing can restore `persist` | back up `persist` before any flashing experiment; treat stock `vendor`/`persist` as not replaceable |
| Color 7 vendor ≠ Android 11 generation, so the A17 recipe does not apply | medium | +1–2 weeks | G1a first; the tree already holds a second profile (`patch-los.py`) to fork |
| EDL loader for the Color 7 not obtainable | **raised: medium-high** | installer work stalls, **and EDL is the last-resort recovery path** | memory type is settled (**eMMC**, §18) but `downloads/edl/loaders_index.txt` has **zero** Onyx/Boox entries and no SM6225 loader — so a destroyed `xbl`/`abl` has no documented route back. Do not treat EDL as a safety net; stay off those partitions |
| Root is far cheaper than assumed (unlocked unit, RAM-only `fastboot boot`) | confirmed | the "no root" ground rule may be blocking work for no reason | re-verify the unevidenced "`fastboot boot` unsupported" claim with the *stock* image, then decide (§0 of the handoff) |
| Colour pipeline perf: Kaleido 3 too slow for the Go 7's typing/pen feel | high | degraded UX, feature scoping | text stays monochrome; colour only for images/photos/covers (decided in §7) |
| Shared-code changes regress the shipping Go 7 product | medium | user-visible | device profile switch with Go 7 byte-for-byte default, L5 image-hash equality check in CI, one device per commit |
| Tree is missing build inputs (`downloads/`, `reports/`, `build-tethering.py`, rebake folder) | certain | image cannot be built here | Phase 1 §2 `prebake.sh`; document and stage the inputs on the build machine |
| Red suites today (4 C cases, 3 backup tests, 1 import) hide new breakage | certain | silent regressions | Phase 1 fixes them **before** any port code lands |
| **super is 4 GiB on the Color 7, 6 GiB on the Go 7** [measured] | high | the A17 set may not fit once virtual-A/B COW is counted | measure the image set against 4 GiB **before** any flash; plan a leaner `build-super.py` profile (more debloat, slot B left small or empty) |
| The colour panel is a Moxion **MXO1300** (`/sys/class/ebc/version = mxo1300-0x1e81978`) with undocumented colour semantics [measured] | medium | the engine's whole mode table is wrong | imitate the vendor: `com.onyx` = `kcb-release.apk` exposes `EpdController`/`EpdSDM`/`EpdcUpdateMode`/`EpdRenderColor`; `strace` one stock colour update first |
| `/dev/ebc` is root-only and stock `adb pull` is disabled [measured] | certain | every probe gets slower | work rooted; use `adb exec-out "cat <path>"` everywhere, never `pull` |

---

## 13. Sequencing

```
Week 0        Phase 1 (device-free build/test health)              -> tools/check.sh + CI green
Week 0-1      Phase 0 (survey, stock backup, epdprobe)             -> GATE G1 (go/no-go)
                ├─ G1a vendor generation  -> sizes Phase 4
                └─ G1b colour probe       -> gates everything colour
Week 1-2      Phase 3 code (goc7 profile, mono, DeviceProfile.kt)  -> GATE G2 (boots, mono works)
Week 2-5      Phase 2 (colour research + engine)                   -> GATE G3
Week 4-6      Phase 4 (image) + Phase 5 (installer/OTA) in parallel with L3/L4
Week 6-8      feature parity (D3) + soak (L4/L5)                   -> GATE G4
Week 8-9      release kit, docs, signed feed                       -> GATE G5 (D4)
```

Rough effort: 6–9 calendar weeks single-engineer, of which ~3 are the colour research (§7), the only part with
open technical risk. Nothing in Phase 1, 3 or 5 depends on unknown hardware facts and can start immediately.

## 14. Immediate next actions

**Done 2026-12-02:** the unit was surveyed and `docs/GO-COLOR-7.md` written — identity and vendor generation,
panel and geometry, input, storage, the vendor e-ink stack, and what is still open. F1 and geometry are
settled; there is **no pen** on this device; **super is 4 GiB**.

**Still no device needed:**

1. Fix the JDK pin so `./gradlew test` works from a clone (12 files).
2. Restore/generate `bookedos-installer/tests/go7-printgpt.txt`; fix the 4 `sleep_deadline` cases; fix the
   `build-tethering.py` import; make the 3 backup tests skip when `backups/boot_a.img` is absent.
3. Add `tools/check.sh` + `.github/workflows/ci.yml` and get them green.
4. Write `tools/epdbridge/probe/epdprobe.c` (colour square sweep against `/dev/ebc`, fields from the struct at
   `epdbridge.c:59-71`) so it is ready the moment the unit is rooted.
5. Size the current Go 7 image set against a **4 GiB** group cap and report the shortfall or the headroom,
   before anyone plans a flash.

**Waveforms: DONE offline, 2026-12-04 (`GO-COLOR-7.md` §19).** `eink_waveform.wbf` (599 622 B, sha256
`85a613f4…`) was extracted from the OTA's `system.img` and is at `downloads/goc7/waveform/`. It ships at
**`/system/waveform/`**, not `/vendor/firmware`, so **it never needed root** — three sections of the docs
asserted otherwise and have been corrected in place. The `mxo/*.ied` and `lfcpnx` TCON blobs are in **no**
partition the OTA ships, so they remain unreachable offline and point at `persist`.
**The parse is DONE too, same day (§20)** — 9 modes × 14 temperatures × 32 grey levels, layout proved by
exact tiling, mode map above. It answered **D3**'s structural half and left its aesthetic half (what the
slots look like on glass) plus one hazard: the daemon never *pins* a temperature — it assigns the
`0x1000` "read the sensor" sentinel — so the driver's own auto-read picks the waveform index on a
14-temperature container (§20.3).
The clamp that hazard and that map called for is **DONE too** (`3ea4702`, 2026-12-05): profile word
`gocolor7`, `wave_c7_resolve()` at the file's only `ioctl(CMD_UPDATE)`, `wave_ok()` per-profile, 16
host cases. Next device-free task is the vendor's own names for these modes — `refresh_mode_3` /
`refresh_mode_4` in `oec_service`, mappable to driver numbers out of the APKs in `downloads/goc7/`
(`HANDOFF-gocolor7.md` §2 step 4).

**Firmware: DONE.** Stock 9661 / 4.2-rel was downloaded (md5 `69b22e31…` exact), and although the `.upx` is
AES-128-CFB encrypted end to end, `Hagb/decryptBooxUpdateUpx` has a `GoColor7` key row: it decrypts to an
ordinary signed A/B OTA, and `payload-dumper-go` then yields stock **`boot` (101 MB), `dtbo`, `vbmeta`,
`vbmeta_system`** (plus `recovery`, `abl`, `modem`, `xbl` and the full `system`/`vendor`/`product`/
`system_ext`) — hash-pinned in `downloads/goc7/{stock/,SHA256SUMS}`, `boot.img` exactly `boot_a`-sized, its
kernel banner identical to the device's `uname -a`. Useful side products: `overlay.dts` (panel + e-ink
device-tree nodes) and `kernel-9661` (decompressed kernel). Full write-up: `GO-COLOR-7.md` §9.

Two cautions stand: Onyx says 4.2 **cannot be downgraded**, so a restore means restoring *this* build, never an
older one (which is exactly what these images are); and the release notes name colour modes
(`Normal` / `Speed` / `HD` / `Regal`) and say colour behaviour and Image Smoothing differ between them, so gate
G1b must measure rather than copy Go 7 numbers.

**Needs the owner's go-ahead, because both touch the device:**

6. A full stock EDL backup of this unit, its firehose loader, and its Sahara `hwid`/`pkhash`. **Lower priority
   than it was**: the boot chain is recoverable from the decrypted package now, so this is belt-and-braces for
   `super` and the remaining partitions rather than the only way back.
7. A rooted dev environment — no data wipe needed (bootloader already unlocked), and now reversible.
   **Corrected after trying it:** there is no zero-write route to root on this unit. `fastboot boot` is not
   supported by the bootloader (`Booting FAILED (remote: 'unknown command')`); stock recovery boots but its
   `adbd` came up `unauthorized` and consent cannot be shown on e-ink; and `vbmeta` verifies `boot`, `dtbo`
   *and* `recovery`, so any patched image needs AVB switched off — a persistent write. There is also no
   `scripts/gsi/mkbootimg.py` in this snapshot and no "Rooted debugging" toggle in this build, so
   `scripts/gsi/enable-root.sh` cannot be used. Root therefore costs: patched boot + disabled AVB, restored
   afterwards from `downloads/goc7/stock/`. That is the owner's call, not a default.
8. **Cheaper first, and no device at all:** extract the EBC ioctl numbers, mode constants and LUT selection
   logic from `downloads/goc7/kernel-9661` and `downloads/goc7/overlay.dts`, and diff them against the update
   struct at `epdbridge.c:59-71`. Only pay the AVB cost afterwards, with numbers in hand.
9. **Ground truth without root, if wanted:** drive the stock Settings colour page with `input` (writes
   through the vendor's own trusted path), screenshotting each state — the one way to make the screencap A/B
   meaningful after `shell` writes proved to be no-ops (`GO-COLOR-7.md` §10.4).

**Done 2026-12-02 (vendor API pass).** Device returned from recovery clean and untouched. Mapped
`oec_service` / `onyx_device_service`, recovered the AIDL transaction codes, read the live colour state, read
the vendor's per-model profile out of `framework-res`, and confirmed pen-less via `supportActivePen = false`.
New tool: `tools/epdbridge/probe/vendor-colour.py` (`get` / `sweep` / `restore` / `codes`). Artifacts:
`downloads/survey/GoColor7/{oec-dumpsys.txt,framework-res.apk,fwres/res/raw/gocolor7_*.json}`. Write-up:
`GO-COLOR-7.md` §10, including the measurement that was withdrawn as invalid.
