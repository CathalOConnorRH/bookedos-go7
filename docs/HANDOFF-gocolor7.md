# HANDOFF — Onyx Book Go Color 7, Gen 1

Resume point for work on this model. Updated 2026-12-04 (later session), after the first code of this
port: the Color 7 is a third `epdbridge` profile and the waveform-mode clamp exists, host-tested
(`3ea4702`). **Read §0 before anything else** — step 0, its parse and that code task are all done, and
this file's own claims have been wrong often enough that §4 is the running list (18 bullets when this
was written; count them rather than trusting that, it has been out of date before — most of them found
by *testing* a claim rather than re-reading it, including two found while writing the clamp).

Read first: `docs/GO-COLOR-7-PLAN.md` (phases, gates G1–G5 with G1a/b/c, and the risk table; its
numbered "gaps" are only **F1 and F2** — older notes here citing F9–F12 were inventing a range that
does not exist) and
`docs/GO-COLOR-7.md` (evidence: restore path §7, stock package §9, live device + vendor API §10,
`/dev/ebc` ABI §12, firmware files §13, waveform mode space §15–16, live read-only session §17,
bootloader state §18, offline payload dump + where the waveforms really are §19, **offline waveform
container, the panel's real mode list, and the temperature hazard nobody was accounting for §20 —
the newest work**).
This file only says *where things stand and what to do next*.

> Bare `§n` means a section of **`docs/GO-COLOR-7.md`**. Sections of this handoff are written
> "handoff §n". (`GO-COLOR-7.md` has no §8 — it runs 7 → 9; older notes citing "§8" for firmware
> mean §7/§9.)

State as of the last session: branch `GoColor7Gen1`. **Nothing on this branch is pushed and it has no
upstream** — `origin/GoColor7Gen1` does not exist, so every Go Color 7 finding in these docs lives on
one disk. Check `git rev-list --count origin/main..HEAD` rather than trusting a number written here, and
push before relying on any of it. Working tree clean apart from an untracked `pi-session-*.html` export
that should not be committed.

---

## 0. RESUME HERE — one decision is pending with the owner

**Nothing destructive has been done to the device in any session.** Every device contact in every
session has been read-only (§17, plus one `ls -ldZ` on 2026-12-04). The next step was presented to the
owner as a ladder and **awaiting approval**; do not assume any of it was authorised until they say so.

**Update 2026-12-05, LATER THE SAME DAY — the device half of §0 is finished; read this before the
older blocks below it, which describe a unit that is no longer on the table.**

The unit came back out of EDL by itself, the owner rooted it, and **the daemon is running on real Color 7
glass now**. What that changed, all of it measured and committed:

* **The ladder is moot.** Root is Magisk 31.1 (`su` → `u:r:magisk:s0`), installed by the owner. No
  session has written a partition and none needs to: persistence is a **Magisk module under
  `/data/adb`**, `tools/epdbridge/gocolor7/install.sh` (`--status` / `--start` / `--stop` / `--remove`),
  and `--remove` leaves nothing behind. KernelPatch, the patched boot, `fastboot boot` and the whole
  consent question around a boot write are off the critical path. §26.
* **Gate 1 in the readiness list below ("nothing can select the profile") is closed** without touching
  the image recipe: `--device gocolor7` from the Magisk context reaches `/dev/ebc` and there is **no
  `avc: denied` at all**, so the SEPolicy work §23 kept deferring is not needed for this install path.
* **T2 (one frame on the glass) ran, and its false negative is fixed.** The driver takes our update
  (`SET_EBC_SEND_UPDATE`, `put_last_image`, our marker echoed as `magic[N]`). `--frame` had been saying
  "sent, not confirmed" because its Go 7 gate watches `fp9931_display_enable` and that is not this
  board's PMIC (this one is a MAX17135). It now confirms on the marker round-trip and claims nothing
  beyond it. §27, §28.
* **The front light is left to the device.** Our `frontlight_tick` was mirroring a node the vendor
  framework owns here, holding the lamp at 4 of 32 and pulsing it every few seconds — which is what the
  owner had been reporting as *"the light seems to dim quickly"*. §25.
* **Idle cost of the installed daemon: ~0.5 %**, not the 97 % of the stray pre-existing binary that was
  on this unit before this session. §28.1.

**What is still open, in the order I would take it:** (1) **boot persistence is unproven** — the module
is staged and enabled and both scripts parse under the device's own `sh`, but nothing has rebooted, so
`service.sh` at boot is a hypothesis; it needs one `reboot` (ask the owner: the unit is theirs and on
their desk). (2) **Pacing is still a ceiling** — the start-up line says `UNCALIBRATED`; §27.2 got one
real number out of the kernel log (≈0.49 s ioctl→waveform-release for a full 1264×1680 pass) but not the
128-slot table. (3) **No per-update completion edge is readable on this kernel** (§27.3), so "the glass
finished" is still not something `--frame` can say. (4) **Colour**, §3 gate 3, untouched: everything
here was driven greyscale. (5) `suspend` through `/sys/power/state` is untested.

---

**Update 2026-12-05, three things changed at once — read before resuming:** (SUPERSEDED by the block
above: the unit is not in EDL, it is on the cable and rooted. Kept because §24 still documents why
`fastboot boot` is refused, which is a real finding.)

* **Root is now authorised.** The owner said "lets root it then". That lifts ground rule 4's pending
  question only. **Ground rule 3 still stands: no partition writes, so step 1 is RAM-only
  (`fastboot boot`), never `fastboot flash`.**
* **Ladder step 1's tool is chosen, dry-run verified on the host, and then FAILED ON THE DEVICE.**
  KernelPatch 0.13.9 patched image exists (`downloads/goc7/root/boot_kp.img`, `patched=true`, AVB preserved,
  ramdisk untouched; recipe + two build gotchas in `GO-COLOR-7.md` **§24**), but **`fastboot boot` is refused
  by this bootloader: `FAILED (remote: 'unknown command')`.** The step as written is **impossible on this
  unit** — see the next bullet, and read §24.4/§24.5 before proposing root again.
* **The unit is currently unreachable: it fell into Qualcomm EDL/download mode by itself**
  (USB `05c6:9008`, stable) between two read-only `adb shell` commands. Nothing was flashed or commanded;
  §24.4 has the state, the hypotheses and the non-destructive recovery. Get that back first.
* **The SEPolicy question the handoff kept deferring to a root session is answered without one** — the
  policy sources are world-readable on the partitions. There is **no `epdbridge` domain on this product at
  all**, and `/dev/ebc` is held by exactly two domains (`charger`, `surfaceflinger`). This kills the
  "install the daemon with a `seclabel`" story as written. `GO-COLOR-7.md` **§23**.

**Three claims in this file were believed for two sessions and are wrong** (there are more now — §4 is
the full list). All three were load-bearing, all were discovered by *testing* something rather than
re-reading the note, and none was flagged by re-reading — so treat assertions in these docs as
hypotheses until they have been run, **including the self-checks inside our own tools** (see the
`wbf.py` tiling entry in §4):

1. **`eink_waveform.wbf` is in `/system`, not `/vendor/firmware`** — so it never needed root. §19.
2. **"any app can read/write `/data/local/*`" is false** as written (ground rule 2). Measured
   `/data/local/tmp` is `drwxrwx--x shell:shell shell_data_file` — other UIDs get traverse-only. The
   surviving premise is that `/sdcard` is app-writable *shared storage* — see ground rule 2.
3. **The payload dump is ~90 s, not ~16 min**, and the images are plain ext4, so `simg2img` and
   `erofs-utils` were never the blocker. §19.

**Two things about the ladder below are stale:**

* The **MagBoot** citation in step 1 was **not verified** — MagBoot is not installed here, there is no
  recipe for the 2024-A13 generation, and `docs/boot-patching.md` does not exist. Step 1 is now written
  as "a patched stock boot, tool not yet chosen", and the patching step itself is a write (of a local
  file, not the device) requiring its own approval. **Resolved 2026-12-05: the tool is KernelPatch 0.13.9
  (`kptools` + `kpimg-android`), the patch ran clean against `stock/boot.img`, and the result verified by
  unpacking it. §24.**
* Step **0 has since been run** (see the row).

**Resume from here:** step **0 is DONE**, its parse is DONE, and so is the code task that followed
them. The per-profile mode clamp (§2 step 1) exists as of `3ea4702`: profile word `gocolor7`, a
clamp at `ebc_send()`, a per-profile refusal at `wave_ok()`, 16 host cases. Re-derive the map it is
written against with `tools/epdbridge/probe/modemap.py` over `kernel-9661` and the shipped
`.wbf` (no device); the `.wbf` sha256 matched §7 when this was written.

**§2 step 4 is DONE** (`ef79b55`, §21): the vendor's `refresh_mode_*` names resolve, through
`SysUIConfig.refreshConfigMap`, to `Constant.UPDATE_MODE_*` — the kernel's input space, not ours — and
the chain turned up a **second control path**, a JSON pipe at `/dev/onyx/epdc-listener`.

**§2 step 1's other half is DONE too** (2026-12-04): `wave_ms()` was the Go 7's measured table served
to all three profiles, so every Color 7 update was costed against a waveform this panel cannot run —
and §20.1 says those slot numbers do not even mean the same thing on this panel's `.wbf`. The table is
now `wave_ms_go7()` (untouched), the Color 7 has `wave_ms_c7()`, and `wave_ms()` dispatches. What the
Color 7 gets is **a ceiling, not an estimate**: `PACE_C7_CEILING_MS` (533, the slowest figure this tree
holds) for every waveform, `wave_gate()` never below that +70 ms, `epd.conf wave_ms_c7=N` to replace it
without a rebuild, `stats` printing `pace_ms`/`pace_c7_cfg`/`pace_c7_ceiling` so a log admits whether
it paced by a measurement or a ceiling, and one line at start-up saying **UNCALIBRATED**. The reasoning
— under-pacing wedges a controller, over-pacing is a latency complaint — is `GO-COLOR-7.md` **§20.5**,
which also records the sibling case nobody asked about: **`palma1` shares the Go 7 table and nothing in
this tree says those durations were ever checked on Palma glass.**

**So the next task is the one thing in this area that is not code: measure it.** `stress_wave=N
stress_n=24` (the probe already in the tree, whose output produced the Go 7 numbers) on this glass
turns the ceiling into a per-slot table, and it belongs in the first session that has `/dev/ebc` —
which is gated on the owner's rule 1, not on anything left to write. The remaining device-free item is
the **Settings pickers** (`apps/epdsettings/`, Kotlin): never touched, and they may still offer the
refused numbers (§21.4's mode-3 tension is the same hole seen from the app side).

**Corrected 2026-12-05: that paragraph overstates how much of the measurement needs root.** Only the
*injecting* half does. `/sys/class/sepdc/debug/status` is `-r--r--r--` on this unit, and it is the same
file `ebc_frames()` and `driver_busy()` read — so the panel's frame counter and task status are
measurable by plain `adb shell`, and three of §20.5's open items closed that way (GO-COLOR-7 §22).
`tools/epdbridge/probe/c7-pace.py` (added there) does it: parallel on-device sampling loops (~30 Hz per
shell loop, 82–135 Hz at 3–6), `screencap` digests either side of a gesture so a flat counter cannot be
read as a finding, and it never writes a sysfs node or a setting. Measured: the frame counter **does**
run with ordinary scrolling (452 frames over a 4.1 s drag, 60–88 Hz, ~1.4 s after finger-up,
`epdctask_status` 11 throughout); a full-screen pass is **58 frames ≈ 652 ms scan / 854–1037 ms wall**,
the first one ever timed here and *above* the shipped 533 ms ceiling; and `all_frames_completed` never
leaves 0. What still needs `/dev/ebc` is the 128-slot table, because nothing can *ask* for a waveform.

**Readiness for a test on a Go Color 7 Gen1, asked on 2026-12-04 — answer: not yet, and the two gates
left are not code-quality ones.** Closed that day: `test/run.sh` is green (**189 cases, 0 failed**), on
the host's clang *and* inside the product image under musl gcc 14, and the daemon **builds** (the
container recipe in §6 — the NDK was never the blocker; `epdbridge.new`, ARM aarch64 static-pie, `gcc`
exit 0, `color7` strings present). Still gated, in order:

1. **Nothing can select the profile on a real image.** `grep -c gocolor7 scripts/gsi/patch-aosp17.py` →
   **0**: the image recipe never writes `/system/etc/epdbridge.device`, so today the only way in is the
   daemon's `--device gocolor7` flag (`epdbridge.c:10890`) — and that needs a rooted context, because
   `/dev/ebc` is `crw------- root root` (§17). Note the flag's trap: a typo'd word hits
   `for(;;) pause()` with one line in the log, which reads as a dead panel.
2. **The unit on the cable is stock.** Measured read-only: `adb devices` → `ADB_SERIAL` `GoColor7`,
   `ONYX/BOOX_Tab_EEA/BOOX_Tab:12/SP1A.210812.016`, Android 12, no `/system/bin/epdbridge`, **0**
   bookedos packages. So a test means either the root session (still the owner's call, rule 1) or the
   A17 GSI, which has never booted on this model (§2 step 3) *and* needs gate 1 fixed first.
3. **Colour itself is unmeasured, and it outranks the clamp.** The daemon is a greyscale engine; the
   colour waveform is not the one loaded by default and lives in a separate partition behind `0x7019`
   (§19.2, §20.1). Nobody has seen what a Go 7 waveform paints on this glass — B/W, washed, or artefacts.
   `epd_scheme` and the flag bits are Go 7 rules the Color 7 has never been measured against either.
   Pacing is in the same class and now says so instead of hiding it: an uncalibrated Color 7 books
   **533 ms for every update**, so expect it to feel slow and conservative on a first test — that is
   the ceiling working, not a bug, and `stats`' `pace_c7_cfg=0` is the tell.

**The cheap offline item is CLOSED: `useRegalPlusMode` is read by nothing this OTA ships.** SystemUI
is at `system_ext.img:/priv-app/SystemUI/SystemUI.apk` (26 289 914 B; `product` has none) and it *is*
Boox's own — `dexdump` counts `Landroid/onyx/RefreshModeUI;` 80 times, `SystemUIConfig` 321,
`EACRefreshConfig` 107, plus `refresh_mode_title_regal_plus` and the refresh-mode dialog resources —
yet across both `classes.dex` files the strings `useRegalPlusMode`, `refresh_mode_regal_plus`,
`isUseRegalPlusMode` and `get/setUseRegalPlusMode` appear **zero** times. What its picker keys on is
`isSupportRegal`/`setSupportRegal` (per-app; §21.4's live dump says `false` for all 40 apps) and the
`refreshConfigMap` titles. `/system/app/ProductionTest-release.apk` (43 201 112 B) — the other Onyx
app with refresh-mode UI — has its own `sModeRegalPlus` *display* string and 116 `android/onyx` refs,
and also never names the getter. So: **vestigial**, not a switch to honour, and the `true` in
`gocolor7_eac.json` is not evidence that Regal+ is wanted on this panel. §21.3.

Step **1** of the ladder (one RAM-only root session) is still the owner's call and is now **not
on the critical path**: D3's question — which modes are honestly offerable — was answered
offline. Before asking again, re-verify the one unevidenced claim ("`fastboot boot` unsupported
on this unit") with the *stock* image (zero writes). Read this section before acting on anything
below it.

### What the offline work produced (2026-12-04, second session)

* **The mode map, which §15 called hardware-only, is readable from the shipped files.**
  `.wbf` byte `0x10` = 22 selects descriptor row 17 of a statically-initialised table at kernel
  VA `0x37ea000+0x2f8`. Result: modes **{0, 1, 2, 4, 5, 7, 11, 13, 15, 16} have a waveform;
  3, 6, 8, 9, 10, 12 do not; 14 is a sentinel (the map is bypassed for it)**. §20.2.
* **The Regal `map[5]`/`map[16]` swap does not apply to this device** — its second guard is DT
  `waveform_file_format` ≥ 1, absent from both shipped DTs, so it defaults to 0. §20.2.
* **The container is proved by exact tiling**, not fitted: 121 distinct blobs + 1 168 B of
  tables = 599 622 B = file size. 9 modes × 14 temperatures, 32 grey levels, `mode_num`/
  `temp_num` stored zero-based. §20.1.
* **A hazard we ship with:** `epdbridge.c` never sets a temperature, so on a 9 × 14 container
  the driver's own auto-read picks the waveform and we do not know which index that is on this
  panel. The rule is runtime state (a parsed table at `epdc+0x9a8`, stride `0xd0`) and is not
  readable offline; a rooted probe should dump it. §20.3.
* **The hazard in our own code, which is the one to fix next:** *(fixed by `3ea4702`, kept as the
  finding; the numbers below are what the clamp is written against)* the daemon's outgoing wave numbers
  (`WAVE_*`, `epdbridge.c:207-227`) go straight into the ioctl field that this map indexes, and
  **3, 6, 8, 9 and 12 have no waveform here** — `WAVE_DEEP_GC`=12 among them, with 25 references.
  `wave_ok()` whitelists 1…12 on a probe run on a *Go 7*. §2 step 1.
* **The vendor's refresh-mode chain is mapped end to end, and it names a second control path.**
  `refresh_mode_*` is a slot name; `SysUIConfig.refreshConfigMap` resolves it to
  `Constant.UPDATE_MODE_*` (**0 NORMAL, 1 DU, 2 A2, 3 REGAL, 4 X, 5 REGAL+, -1 UNKNOWN**) — the driver's
  input space, not ours — and the framework then drives the panel over a **JSON pipe at
  `/dev/onyx/epdc-listener`** as well as by ioctl. The Color 7 inherits the base map unchanged, and the
  live `oec_service` dump shows readers on **A2** and everything else on **NORMAL**. §21.
* **A question for the glass, opened by the same work:** the shipped picker offers `mode 3` (REGAL,
  via `refresh_mode_2`) and §20.2 says this panel refuses 3. Four sibling colour/tablet overlays delete
  that slot and promote A2 into it; the Color 7 did not. Either the vendor entry is inert on colour or
  our read of the on-disk `.wbf` is not the runtime story. §21.4.
* **`downloads/goc7/update.zip` is a full A/B OTA** (`payload.bin`, 1 824 765 052 B, byte-identical to
  `update.upx`), so SystemUI and every other partition are available offline — the remaining reader of
  `useRegalPlusMode` is almost certainly in there. Needs a payload-header parser; no `7z`, `binwalk`,
  `payload_dumper` or python `protobuf` installed.
* Two tools carry the reasoning: `tools/epdbridge/probe/wbf.py` (container, sizes, and two structural
  checks it prints every run) and `tools/epdbridge/probe/modemap.py` (mode map, `--dt` settles the
  Regal swap, `--all` dumps all 19 rows). Both offline. Note that `wbf.py`'s first tiling check was
  **itself wrong** and reported a correct file as broken — §4, and worth knowing before trusting any
  PASS from a tool you wrote an hour ago.

### The fact that reframed it: the unit is already unlocked

Read live, `ro.boot.*`:

| key | value | meaning |
|---|---|---|
| `flash.locked` | `0` | bootloader unlocked |
| `vbmeta.device_state` | `unlocked` | ditto |
| `verifiedbootstate` | **`orange`** | *not* a locked retail state — someone already unlocked it |
| `bootreason` | `bootloader`, history entry `1796251494` = **2026-12-02 22:44:54** | it was put into fastboot in an earlier session |
| `vbmeta.digest` / `hash_alg` / `size` | `a02d1ec86536e22a…` / `sha256` / 7488 | current chained-vbmeta state, worth re-reading before any change |
| `ro.boot.slot_suffix` | `_a` | active slot |
| `ro.product.ab_ota_partitions` | `system,system_ext,product,vbmeta_system` | note **boot and vendor are not in the A/B OTA set** → `update_engine` cannot restore a broken boot |
| `ro.boot.dynamic_partitions` | `true`; `bootdevice` → `soc/4744000.sdhci` | **eMMC, not UFS** — answers the eMMC-vs-UFS half of Phase 0 step 2 |
| `ro.soc.model` | **SM6225** (QTI) | needed for any EDL/loader search |
| userdata | 52 G, 5.7 G used, `/sdcard` empty | consistent with the unlock already having wiped it |

So the risk that motivated the read-only rule — an AVB state change costing the owner a device or
their data — is largely already spent: there is no lock state left to change, and nothing on the
unit to lose. `GO-COLOR-7-PLAN.md` F1 already predicted this ("orange, so a rooted dev environment
needs no unlock wipe"); it is now confirmed live.

Therefore:

* **Nothing on the ladder has been run.** No `fastboot` command and no `adb` write of any kind has ever
  been issued to this device — including the "confirm `fastboot boot` works" test, which was only ever
  *proposed*, never run or refused.
* **Step 1 does not need unlock, root grant, or a flash.** It is a RAM-only boot of a patched image,
  reverted by a power-cycle, on a unit with no lock state left to change and nothing on it to lose.
* ~~the **one blocking artifact is still missing**: `eink_waveform.wbf`~~ — **OBTAINED, step 0**: it is at
  `downloads/goc7/waveform/eink_waveform.wbf` (599 622 B, sha256
  `85a613f40daced2668dc05a45e88d5f0af5ebb018e42d46c4b0d5717c548c08f`) and ships at **`/system/waveform/`**,
  *not* `/vendor/firmware` — which is why every earlier note here said it needed root. It never did: the
  name `CONFIG_EXTRA_FIRMWARE` prints is relative, so the search path and the SELinux label we hit were
  both red herrings. (§19.)
* **But the `mxo/*.ied` and `lfcpnx` TCON blobs are in NO partition the OTA ships** — absent from system,
  vendor, product and system_ext alike. An FPGA must be reprogrammed every boot, so they live somewhere
  the OTA cannot reach (probably `persist`). Consequence: they cannot be obtained offline, **`persist`
  is now the top backup priority** — nothing we hold can restore it, and a build that disturbs it may
  leave the panel dark.

### Also corrected since §17 was written

* **My own §17 framing was too pessimistic** ("an update path is only reachable from a rooted
  context" is still true; "root costs an AVB write" was not, on an already-unlocked unit).
* ~~**The offline firmware route is feasible after all.** `brew` has both `simg2img` and
  **`erofs-utils`** (`dump.erofs`)~~ — **wrong twice over.** The dumped images are plain ext4, so neither
  tool is usable here; what was missing was any ext4 reader (`brew install e2fsprogs`, now installed).
  And the route was pointed at `vendor`, which has no waveforms. `magboot`/`avbtool`/`pixiedust` remain
  absent; network is up (github 200).
* **What the boot image actually is** (this part is measured, unlike the tool choice below). `stock/boot.img` is
  `header_version 2`, `kernel_size 36779735`, **CPIO ramdisk present** (`ramdisk_size 1149707`),
  `page_size 4096`, os_version 11.9, cmdline starts `115200n8 earlycon=msm_geni_serial,0x4a90000
  androidboot.hardware=qcom …`. Kernel 4.19 **non-GKI, boot image carries its own ramdisk**, which is
  the shape a conventional boot-image patcher handles (a Magisk-style "patch this boot.img", or
  `magiskboot` directly).
* **Open, and deliberately not settled here: there is no boot-patching recipe in this repo.** No such
  doc exists, and nothing under `scripts/` or `tools/` flashes or patches a boot image — the gsi
  scripts stop at `enable-root.sh`, which does not apply to this build. So *which* tool to use on step
  1 is **unverified**, and any recollection of an AVB test-signing procedure is not documented here;
  it may belong to another project. Whoever attempts step 1 should write the procedure down as part
  of attempting it, before recommending it to anyone.
* `boot_a`/`boot_b` are `brw------- root root`, so a true pre-change block dump is impossible
  unprivileged — chicken-and-egg: the first root session is what makes it possible. Until then the
  restore asset is `stock/boot.img`, SHA-256 `8eabd804e9a893bdecb9617c79ac181827b6c5818756d6ef3f070b3c50cbc8e8`
  (re-verified against `downloads/goc7/SHA256SUMS`).

### The ladder that was put to the owner

| step | writes | gets | worst case |
|---|---|---|---|
| ~~**0** offline extract~~ **DONE** | none | got `eink_waveform.wbf` (from **`system`**, not `vendor`); got **no** `.ied`/TCON fw — not in the OTA | took **~90 s**, not the ~16 min assumed; images are plain ext4 |
| ~~**1** `fastboot boot <patched stock boot>`~~ **ATTEMPTED 2026-12-05, IMPOSSIBLE** | — | the bootloader has no `boot` verb: `Sending 'boot.img' OKAY` then `Booting FAILED (remote: 'unknown command')`. `adb root` is refused (`ro.debuggable=0`, `user` build) and recovery adbd comes up **`unauthorized`**, so there is **no zero-write root on this device at all**. §24.4 | one root session: true dumps of `boot_a`/`vbmeta_a`/`super` metadata, firmware pull if 0 fails, **first `/dev/ebc` + DRM probes**, and now a fourth thing it should not leave without: `stress_wave=N stress_n=24` per offerable slot, the measurement that turns the daemon's pacing ceiling into a table (§20.5) | won't boot → power-cycle → stock, unchanged |
| **2** flash patched boot to `boot_a` | one partition | persistent root for the dev loop | `fastboot flash boot_a downloads/goc7/stock/boot.img`, or `update.zip` sideload |
| **3** GSI into `super` | the big one | D2/D3 system side | needs a `super` backup first; **stays deferred** — and `super` here is only **4 GiB** (`mmcblk0p13`) vs the Go 7's 6 GiB (§4), so the image set has to be sized before it is attempted |

Step 0 was run on 2026-12-04 (`GO-COLOR-7.md` §19). What it disproved: `vendor.img` (501 641 216 B,
sha256 `36ade25e…`) is plain ext4 and contains **no** `waveform`, `mxo` or `lfcpnx` directory — a strings
scan finds zero hits for `eink_waveform`, `.wbf`, `lfcpnx`, `mxo1300`, `nvcm`, `.ied`. The waveforms were
found in `system.img` by grepping raw bytes for the filename, decoding the ext4 directory entry (inode
`0x104e` = 4174) and running `debugfs ncheck`.

**Recommendation given: approve 0 and 1, hold 2 until the dev loop needs persistence, treat 3 as a
separate later decision.** **0 is now done**, so the only live ask is **1** — and even that is not on the
critical path any more, because the `.wbf` parse (no device, no root) came first and may shrink what step
1 is for. Step 1 answers the question that sizes the whole port: does colour come
out of a plain DRM scanout (`SEND_MODE_VIDEO=y` + `TCON_TYPE_LCDIF` suggest it might, and
`/dev/dri/card0` is 0666), or is the `.wbf`-driven ioctl layer the display path? Until then D2's
scope is a guess.

### Never touch (the real reason to stay off firmware partitions)

`persist` (panel/serial calibration), `modem_a/b`, `fsg`, `fsc` (IMEI), `frp`, `tee`, and
`xbl`/`abl`.

**`persist` moved up this session (§19).** The MXO `.ied` and LFCPNX TCON blobs are in **no** partition
the OTA ships, so the FPGA config must come from somewhere the OTA cannot reach — `persist` is the
leading candidate. That makes it the first thing worth backing up (it is not in `stock/`, nothing can
restore it, and a build that disturbs it may leave the panel dark rather than merely bootlooped).

**EDL is not our safety net**: `downloads/edl/loaders_index.txt` has **zero** Onyx/Boox
entries and no SM6225 loader matched, so if the bootloader were destroyed there is no documented way
back. The EDL cable question the owner asked stays answered as before — normal USB-C data cable for
`fastboot`/`adb`; EDL would need the BHI test-point short and it is *not* the recovery path we rely on.

### Cold-start checklist for the next session

```bash
export PATH="$HOME/Library/Android/sdk/platform-tools:$PATH"
adb devices                                   # serial ADB_SERIAL, model GoColor7
adb shell getenforce; adb shell id -u          # expect Enforcing / 2000 until rooted
fastboot --version                             # 37.0.3 on this host
```

Then, in order:

**(a) Step 0, offline — no device at all.** `update.zip` is a normal signed A/B OTA whose stored
member is `payload.bin` (verified: `unzip -l` lists `payload.bin` 1 824 765 052 B plus
`payload_properties.txt`, `care_map.pb`); `update.upx` is the *encrypted* vendor package that
`/tmp/decryptBoox/DeBooxUpx.py` decrypted into this zip, so work from `update.zip`, not `.upx`.
`payload.bin` is **not on disk** but does not need to be — and the dumper is already installed; it is
what produced `stock/*.img`:

**This recipe was wrong and has been replaced.** `simg2img`/`erofs-utils` were never the gap — the
images are plain ext4 — and `vendor` is the wrong partition. What actually worked:

```bash
brew install e2fsprogs            # keg-only; debugfs lands in /opt/homebrew/opt/e2fsprogs/sbin
D=/opt/homebrew/opt/e2fsprogs/sbin/debugfs
payload-dumper-go -p system -o downloads/goc7/imgs downloads/goc7/update.zip   # ~75 s
$D -R 'ls -l /waveform'        downloads/goc7/imgs/system.img
$D -R 'ncheck 4174'            downloads/goc7/imgs/system.img   # inode -> pathname
$D -R 'dump /waveform/eink_waveform.wbf' downloads/goc7/imgs/system.img out.wbf
```

To find a file whose path nobody knows: grep the raw image for the name and decode the ext4 directory
entry — the inode number is the u32 immediately before `rec_len`, and `ncheck` turns it into a path. A
4-byte grep can also land inside file *content*, so confirm with `ncheck` before believing it.

Filenames to look for are known exactly from `CONFIG_EXTRA_FIRMWARE` (§13):
`waveform/eink_waveform.wbf`, `mxo/mxo1300_nvcm_{81,82,83}.ied`, `mxo/mxo4300_nvcm_{81,82}.ied`,
`lfcpnx/lfcpnx100_tcon_fw_{91,92,94,97,98,99,9e,a7}.bin`. `-p boot` is a free cross-check: it should
reproduce `8eabd804…`.

Two corrections to what an earlier session concluded (now amended in `GO-COLOR-7.md` §13): "no dumper
exists on this host" was **wrong** — `payload-dumper-go` is here and was used for `stock/`; and
"blobs are compressed per install op so the files are unreachable offline" only rules out `strings`,
not a dumped partition. What *is* genuinely missing is any filesystem reader: `debugfs`, `dumpe2fs`,
`fuse-ext2`, `mount_erofs` all absent — hence the `brew install`. `mke2fs` is present (e2fsprogs
partially installed), which is why the gap is easy to miss.

**(b) Step 1 is gated on the colour question, not on (a) failing.** Even a successful step 0 leaves the
biggest unknown open — whether colour comes from plain DRM scanout or from the `.wbf` ioctl layer — and
only a rooted probe answers that. So re-verify the `fastboot boot` claim whenever that question needs
answering, whether or not (a) worked. Rule 4 below
says "`fastboot boot` unsupported" on this unit, but **that claim has no evidence in
`GO-COLOR-7.md`** — it exists only as a line in this handoff, and the same rule asserts a device state
the unit now contradicts (`flash.lock=true`). Cheap safe test, still zero writes: boot to fastboot and
run `fastboot boot downloads/goc7/stock/boot.img` — the *stock* image, unpatched, from RAM. If the
unit comes up normally the mechanism works and step 1 is real; if the subcommand is rejected, step 1
is dead and the only root route is a flash (step 2).

**(c) Device-independent, zero risk, still open:** the §16 waveform whitelist in `epdbridge.c`
(host-testable, no device), and mapping `oec_service`'s `refresh_mode_3/_4` to driver mode numbers
out of the APKs already in `downloads/goc7/`.

---

## 1. Status: kernel read as far as it goes; the live unit says the control path needs root

> **Newest first:** this section's own state comes from a read-only USB session (§17), which confirmed
> the kernel, captured the vendor's own `CONFIG` from `/proc/config.gz`, proved `/vendor/firmware` and
> `/dev/ebc` are unreachable without root, and found the panel geometry identical to the Go 7
> (1264x1680@40Hz, dpi 300). Two offline sessions came after it (§19 the payload dump, §20 the
> waveform parse) and removed the "needs root" premise from most of what this section calls blocked.
> Several items below are marked superseded; §0 is what is actually current.

**Read this first if you only read one section.** The display chain turned out to be
*FPGA + firmware files*, and the colour behaviour we want to reproduce lives in those files,
not in code we can read offline (`GO-COLOR-7.md` §13, §15):

* panel = Onyx **MXO1300** FPGA bridge (`compatible="onyx,mxo"`, I2C `0x40`, programmed at boot
  from `mxo/mxo1300_nvcm_8x.ied`) → **LFCPNX100** TCON (`lfcpnx/lfcpnx100_tcon_fw_*.bin`) →
  **MAX17135** power IC; waveforms are `request_firmware_nowait`ed from
  **`waveform/eink_waveform.wbf`**, a container with a mode × temperature table.
* ~~mode numbers are mapped at runtime through a table built *from that file*~~ — **wrong** (§20.2):
  it is a **19-row table statically initialised in the kernel's `.data`**, and the `.wbf`'s
  `mode_version` byte only selects which row applies. So the panel's mode set *was* readable offline
  all along, and is now: 9 slots, framework modes {0, 1, 2, 4, 5, 7, 11, 13, 15, 16} offerable.
* therefore: any image we build must ship those files. The waveforms are in hand (§20); the
  `.ied`/TCON blobs are not (§0), and that is what still forces a device.
* ~~cheapest way to read them: one read-only `adb pull` of `/vendor/firmware/{waveform,mxo,lfcpnx}`~~
  **tried and blocked** (§17): that directory is `u:object_r:vendor_file:s0`, `Enforcing`, and `shell`
  cannot even `stat` it. The kernel does *not* carry the blobs either, despite `CONFIG_EXTRA_FIRMWARE`
  naming them (no cpio anywhere in `boot.img`'s kernel).
  **Both routes since ran, and the premise was wrong** (§19): the `.wbf` ships in `system`, not
  `vendor`, and came out with `debugfs` in ~90 s with no root. Still unreachable offline: the
  `mxo/*.ied` and `lfcpnx` TCON set, which is in no partition the OTA ships.

Done since the previous handoff (all verified, all with no device contact):

* `tools/epdbridge/probe/kimage.py` **fixed and working** (the broken `if` and two
  further matcher bugs). `ebcdisp.py` and `ioctlmap.py` added.
* Kernel identified: **`Linux version 4.19.157-perf-g9166c6b52b21-dirty`, clang 10.0.7,
  ThinLTO**, raw ARM64 `Image` (`text_offset 0x80000`), no `IKCONFIG`, no symbols.
* EBC driver located: Onyx `ONYXEPDC_FB $Revision: 2.0 $`, code region
  **0x520000–0x586000** (placed by string-reference density, not guesswork).
* **`ebc_ioctl` = 0x57161c**, dispatching `cmd ∈ 0x7002..0x7029` through a 40-entry u16
  jump table at `0x16439ec`. Accepted: `0x7002 0x7006 0x7008 0x7009 0x700a 0x700b 0x700c
  0x700e 0x701d 0x701f 0x7021 0x7024..0x7029`. **Our `CMD_UPDATE 0x700c` and `CMD_SCHEME
  0x7006` are both real on this kernel** — the Go 7 `_IO(0x70,n)` ABI carries over.
* **The update struct the driver reads is 40 bytes**, via `copy_from_user(…, 0x28)`, in an
  implementation shared by five entry points (`0x7006/0x7008/0x7009/0x700a/0x700c`). Field
  offsets and how each is used are tabulated in `GO-COLOR-7.md` §12.
* `UPD_FLAG_DRIVE 0x10000` **confirmed**; bits `0x20000`, `0x40000` are Onyx additions.
* `quant_bit` / `alt_buffer_data` are **never read** by this driver → `EPDC_FLAG_USE_ALT_BUFFER`
  is dead on this panel. Worth a comment at `epdbridge.c:59-71` (not yet made).
* Mode field (`struct +0x10`) accepts **{1, 2, 4, 0xff}**; `0` and `3` are rejected. It is
  forwarded to the **LFE5U TCON** (`lfe5u_ctrl_send_cmd`, `CMD_TCON_GC_FULL_MODE`), so it
  is a mode command, not just a LUT index.

What this section called the one part of G1b still open — **which modes exist at all** — is now
answered offline (§20.2): 9 slots, and framework modes {0, 1, 2, 4, 5, 7, 11, 13, 15, 16} have a
waveform while {3, 6, 8, 9, 10, 12} return -1 and 14 is a sentinel. What remains open about G1b is
what those slots **look like**, which is a measurement on glass and no file can settle it.

## 2. Next steps, in order

**Done by the live session** — kernel provenance confirmed (`uname -r` identical to the decoded OTA
kernel); `/proc/config.gz` captured (gate **G3** largely closed); panel geometry, node permissions,
`sepdc`/`ebc` sysfs state and the vendor's `oec_service` knob set recorded in §17.

1. ~~**Add a per-profile mode clamp in `epdbridge.c`.**~~ — **DONE 2026-12-04 (`3ea4702`)**; the
   hazard write-up below is kept because it is what the clamp is written against, and the remaining
   halves of this item are at the end of it. One site already exists: `ebc_send()`
   (`:169-188`) is every `0x700c` the daemon issues, and the `IS_PALMA` block inside it is the
   template — it rewrites `waveform_mode` to one of {1, 2, 4} and logs what it changed. The Color 7
   needs the same shape with its own set, and §20.2 makes that set evidence rather than guesswork.

   **The specific hazard, cross-referenced just now:** the bridge's outgoing wave numbers are
   `WAVE_*` (`epdbridge.c:207-227`) and they are put straight into `ebc_update.waveform_mode`, so the
   Color 7's kernel indexes them through the map in §20.2. Five of the eleven have **no waveform on
   this panel** and the driver answers `-1`, which the caller turns into `0xff` — meaning *the panel
   keeps whatever waveform it already had*, not an error the bridge can see:

   | constant | sent as | on the Color 7 | uses in `epdbridge.c` |
   |---|---|---|---|
   | `WAVE_GC4` | 3 | **no waveform** | 2 |
   | `WAVE_REAGL` | 6 | **no waveform** | 2 |
   | `WAVE_DU4` | 8 | **no waveform** | 3 |
   | `WAVE_REAGL_PLUS` | 9 | **no waveform** | 2 |
   | `WAVE_DEEP_GC` | 12 | **no waveform** | **25** |

   Note the map is not identity: `4→6`, `5→4`, `7→3`, `11→5`, `13→4`, `15→8`, `16→7`, with 5 and 13
   sharing slot 4; `0, 1, 2, 4, 5, 7, 11` resolve, and a bare `10` (no constant, but reachable) does
   not. So a clamp must be written against the *map*, not the constant's name — `WAVE_REGAL` (5) is
   offerable while `WAVE_REAGL` (6) is not, which nobody reading the names would guess.

   **The second site, and it is the more important one:** `wave_ok()` (`:235-243`) is a
   user-facing whitelist that accepts **1…12 plus 255**, and its comment states the basis — "Only
   these user waveform numbers are known to map to a real entry in this panel's table", widened
   "after `wave-probe.sh` drove every one of them, 24 unpaced updates each, with zero driver
   errors" **on a Go 7**. It is a global, not per-profile, so on a Color 7 it would pass six numbers
   that have no entry there: **3, 6, 8, 9, 10, 12**. Its own comment already describes the failure
   mode for values outside the range — "resolve to whatever row the driver's version-specific
   transform happens to land on", which is the transform §20.2 mapped.

   `WAVE_DEEP_GC` at 25 references is the one to fix first: a dark-page path used heavily on the Go 7
   would silently do nothing on a Color 7, and "the refresh happened but nothing moved" is the
   hardest class of bug to notice from a log. Both sites are host-testable, no device, no root, no
   approval — the best work available while the root question is open.

   **What landed** (`tools/epdbridge/cleanbuild/epdbridge.c`, the path this item has always meant):
   a third profile `DEV_GOCOLOR7`, word `gocolor7` in `/system/etc/epdbridge.device`; pure
   `wave_c7_offerable` / `wave_c7_resolve` / `wave_c7_config_ok` carrying the §20.2 map with the
   kernel addresses beside it; the clamp in `ebc_send()` (the file's only `ioctl(CMD_UPDATE)`, so it
   also catches the three `waveform_mode = 8` literals that `wave_ok` never sees); a per-profile
   refusal in `wave_ok()`; and 16 cases in `test/rules_host_test.c` (166 → 182) including the one
   that pins `WAVE_REGAL`(5) offerable against `WAVE_REAGL`(6) not. Every unmapped number becomes
   GC16 (2) and AUTO (255) passes through — see the reasoning in the code comments; the six targets
   are deliberately all the same value until a glass session says otherwise.

   **Chosen, and why:** the profile is selected on the image's word and the hardware is only
   *reported*, not obeyed, because the unit has both `/sys/class/ebc/version` and `/sys/class/sepdc`
   (§17) and whether a Go 7 has the ebc class is still unmeasured (§14) — a hang on an unverified
   heuristic is a dark panel with one line in the log. **That makes the Go 7 ebc-class question
   worth settling**, and it is one read-only `ls` on a Go 7: `test -e /sys/class/ebc/version`.

   * ~~`wave_ms()` is still the Go 7's measured table~~ — **DONE 2026-12-04**, and the claim in this
     bullet when it was written was itself too narrow. It was true of the *clamp* (cost the requested
     mode, so a remap to something cheaper gets over-paced, `WAVE_GC4` 5 ms the exception) and silent
     about the rest: the table's own figures were measured on a different vendor `.wbf` than the one
     this panel loads (§20.1, slot numbers are per-file), and four of `wave_gate`'s margins (0.24 /
     0.34 / 0.48 / 0.75 s) sat **below** the cost this profile books, i.e. under-pace — the direction
     the file's own comments say wedges the controller. Now `wave_ms_go7` / `wave_ms_c7` /
     `wave_gate_go7` + a per-profile `wave_gate`, ceiling +70 ms, `wave_ms_c7=N` to calibrate, `stats`
     reporting which it is. §20.5.

   **What remains of this item**, in order of value:
   * the Settings app's waveform pickers (Kotlin, `apps/epdsettings/`) were not touched and may
     still offer numbers the panel refuses — worth a look before any Color 7 image ships.
   * slots 3…8 remain unknown-looking (§20.4): a glass session, and decision D3. **Their durations
     too** — `stress_wave=N stress_n=24` per slot, added to the ladder's step-1 ask above, is what
     replaces the ceiling; `wave_ms_c7=N` then takes it with no rebuild.
   * 13/15/16 have waveforms and are refused anyway by `wave_ok`'s global 1..12 gate; widening it is
     a per-panel decision, deliberately not taken here.
2. **Reinstall the Android NDK.** `~/Library/Android/ndk/25.2.9519653` disappeared mid-session along
   with `tools/epdbridge/probe/epdprobe.c` (never committed — commit probe code the moment it compiles).
   Until a binary can be built, the open DRM question in §17 (does `shell`'s domain get `card0`, and do
   Onyx controls appear as DRM object properties?) cannot be tested.
3. ~~**Get and parse `eink_waveform.wbf`**~~ — **DONE offline, no root** (§0, §20). Answers **D3**:
   9 waveform slots × 14 temperatures, 32 grey levels, and the mode map in the bullet list above.
   Two things it did *not* answer, both needing glass or root: what slots 3…8 look like, and which
   temperature index the driver chooses at room temperature (§20.3).
4. ~~**Cross-check the vendor's mode names against the driver's**~~ — **DONE offline, no device
   (§21)**. The answer, in one line: `refresh_mode_*` is a *slot name*, `SysUIConfig.refreshConfigMap`
   turns it into a `{mode, title, turbo}` and the `mode` inside is
   `android.onyx.optimization.Constant.UPDATE_MODE_*` (**0 NORMAL, 1 DU, 2 A2, 3 REGAL, 4 X, 5 REGAL+,
   -1 UNKNOWN**) — the same space §20.2's driver table is keyed by, *not* the bridge's `WAVE_*` space.
   The Color 7 inherits the base map unchanged (`gocolor7_systemui.json` has three unrelated keys), so
   slot 1 = REGAL+ (5), slot 2 = REGAL (3), slot 3 = A2 (2), slot 4 = NORMAL (0), and on the live unit
   readers resolve to **A2** and everything else to **NORMAL**. Two things came out of it that are worth
   more than the mapping itself, both in §21: the framework drives the panel over a **JSON pipe at
   `/dev/onyx/epdc-listener`** as well as by ioctl (a second injection point, and a plaintext
   observation point for G1a), and **mode 3 is in the shipped picker while §20.2 says this panel refuses
   it** — a question for the glass, not a finding. Also unblocked: `downloads/goc7/update.zip` is a full
   A/B OTA and `payload-dumper-go` is installed, so every partition is readable offline; the images are
   on disk, and SystemUI has since been read — the `useRegalPlusMode` question came back **negative**
   (§0).
(Retired from this list: "name the five SEND_UPDATE entry points" and "LUT index → panel
data" — the arms are mapped (§12), and the LUT question was overtaken by §13/§15 when the `.wbf`
became the thing to read. **The `.wbf` has now been read (§20), so that framing is retired too**:
nothing on this list is blocked on the file any more.

Also retired, and **wrong where it stood**: an earlier item 4 asked for "a Color 7 waveform whitelist
at the ioctl boundary" on the basis that "the driver branches only on `{1, 2, 4, 255}`" and that "the
Go 7 paths that send 5, 6, 8, 9, 11, 12 or 15 must be gated". Two errors: `{1, 2, 4, 0xff}` is one code
path's telemetry (§4 says so in terms), and of the numbers it listed, **11 and 15 do have waveforms**
while 3 and 10 — absent from its list — do not. It is superseded by item 1, which is written against
the map rather than the guess. Its `epdbridge.c:171-181` citation had also drifted; the block is 169-188.

5. **Only then** consider paying for root (`tools/epdbridge/probe/epdprobe.c` against
   `/dev/ebc`) to *measure* rather than read — for what §20 cannot answer: what the slots look like on
   glass, and which temperature index the driver picks. Still the owner's call (§0 has the real state;
   the older "it costs an AVB write" reason does not apply to a unit that is already unlocked).
6. Decide what to do with the `0x28`-vs-72-byte struct finding in the daemon: at minimum a
   comment at `epdbridge.c:59-71`; possibly a per-profile flag so alt-buffer code paths are
   not offered on the Color 7.

## 3. Device state

GoColor7, `6401G_3.3.3_20251121`. Two different serials have been seen across sessions —
`M2526B3003681` (older note below) and `ADB_SERIAL` (the live one, `ro.serialno` matches the latter,
model reported as `Onyx GoColor7`); treat `ADB_SERIAL` as current and check `adb devices` before
pointing any tool at a serial.

Live truth (read-only session, §17): **bootloader unlocked** (`flash.locked=0`,
`vbmeta.device_state=unlocked`, `verifiedbootstate=orange`), `veritymode=enforcing`, SELinux
`Enforcing`, `id -u` = 2000 (`shell`), slot `_a`, eMMC on `4744000.sdhci`, 52 G userdata with
`/sdcard` empty, battery 100 % on AC. Display 1264x1680@40 Hz, dpi 300. Firmware shows
`fw_version 6401G-260519_9661-release-keys`, fingerprint `.../9661`.

**Still no root, nothing written, no partition changed.** It reboots into **recovery** whenever it
idles off power — benign: `adb reboot`, then wait for `sys.boot_completed=1` (1–4 min; the boot
animation holds SurfaceFlinger so `uiautomator` blocks until it finishes). `adb` needs USB.

**State as of 2026-12-05 ~13:05: the unit is in EDL, not Android, not fastboot, not recovery.** USB
enumerates only `idVendor 0x05c6 idProduct 0x9008` (`QUSB_BULK_CID:043A_SN:SAHARA_SERIAL`) and `adb devices`
is empty; it stayed there across retries and an `adb kill-server`/`start-server` cycle. Last successful
device command was a read-only `cat` of `plat_sepolicy.cil`. Two candidate causes, neither confirmed:
the battery (§17 recorded discharge-while-charging and idle watchdog reboots; a 9008 enumeration with too
little charge to finish booting looks like this) or the same idle fault that already drops it to recovery,
later in the sequence. **Recovery is physical and non-destructive — charge, then a long power-button
hold; do not `edl` or `fastboot flash` anything** (no loader exists for this SoC, §18). `kpatch` and the
patched boot are staged on the **host only**: the `adb push` of them is what first revealed the dropout.

Older note, kept because it was true of a different unit/state and is now **contradicted** by the
above: "serial `M2526B3003681`, completely unmodified, `flash.lock=true`, no
`bootdevice/blk-sdcard`".

**Re-checked read-only 2026-12-05** (§22): same unit and state — `ADB_SERIAL`, `user` /
`ro.debuggable=0`, Enforcing, uid 2000, `verifiedbootstate orange`, `flash.locked 0`, firmware `9661`,
no `/system/bin/epdbridge`, no `epdbridge` process, nothing under `/data/local/tmp`. **Nothing written
to the device in that session**: the only things sent were `input` key/swipe events and one `am start
settings`; it left the unit `Awake`, focus back on `com.onyx/.reader.main.ui.MainActivity`,
`screen_brightness` untouched at 102. The trap it found: idling off power lands the screen in the Boox
**dream** (focus window `Sys2043:dream`), where `input` goes nowhere and `screencap` comes back
byte-identical — a gesture run in that state measures nothing. Check `mWakefulness` before trusting any
screen-driven measurement, and prove the picture moved.

## 4. Corrections on the record (so they are not re-believed)

* **§13's `all_frames_completed` is not a usable completion signal on the Color 7, and building
  §20.5's proposed `driver_busy` on it would hang the sender.** §13 states, measured on a *rooted Go 7*,
  that the bit "flops 0,1,0 in video mode and holds 1 only when idle", and §20.5 item 3 proposes a Color
  7 `driver_busy` that waits on it. Measured here it is **0 in every sample**: 217 (idle) + 443 (event
  walk) + 706 (drag) + 1769 (135 Hz across two full-screen flashes), plus 12 direct `cat` reads at idle —
  ~3,150 reads, quiescent and mid-pass, all `all_frames_completed[0]`, confirmed both by parsing and by
  grepping the raw line. Either this driver build does not maintain it, or it is only set on a path
  reached through `/dev/ebc`; telling those apart is itself a rooted question. **The engineering
  consequence does not wait for that**: a `driver_busy` that waits for the bit to read 1 would never
  clear on this unit. `grep -c all_frames_completed` over `epdbridge.c` is **0** — the port does not read
  it, so nothing is broken today; this is a warning about the next change, not a bug report. §22.5.
* **Related, and it changes how `driver_busy` should be read on this profile:** it is
  `epdctask_status == 11` alone (`epdbridge.c:6789`), it is not profile-gated, and on this glass that
  predicate holds for **the whole of an ordinary 4.1 s scroll** plus ~1.4 s of settling. So "not busy"
  means "nothing is scrolling", not "our update landed" — which is what §20.2 warned and is now measured
  on Color 7 hardware rather than argued. §22.3.

* `epd_lut_map_idx` / `epd_lut_map_waveform` **do not exist** in `kernel-9661`
  (`grep -c` = 0). An earlier version of this handoff named them from memory.
* `SHA256SUMS` is at `downloads/goc7/SHA256SUMS`, **not** `downloads/goc7/stock/`.
* The `0x7006`–`0x7010` cluster at `0x99bde0` is **not** the EBC driver (density test).
  "Dense run of ioctl-looking numbers" is not sufficient to name a driver.
* "Zero string references" in a PIE image means the tool is broken, not that the code is
  absent — see the two matcher bugs in `kimage.py`'s docstrings.
* Stock kernel is **4.19.157**, not the 3.18 that `update-info.json` implied. Relevant to
  decision **D2** (3.18 was the argument for the stock+GSI route).
* The `+0x10` mode values **`{1, 2, 4, 0xff}` are not the panel's mode set** — they are one
  code path's shape. Mode numbers go through a 19-row table that lives in the kernel's `.data`
  and is *selected* by a byte in `eink_waveform.wbf` (§20.2; §15 said the table was parsed out of
  the file at runtime, which is the error corrected below). Do not put `{1, 2, 4, 0xff}` in a profile.
* **`wbf.py`'s own tiling check was wrong, and reported a correct file as broken** ("GAP -- the layout
  above is wrong") — it compared blob bytes against `file size − w.modes[0][0]`, but that field is a
  temperature-table pointer (`0x90`), not the blob area (`0x490`). The layout is exact: 598 454 + 1 168
  = 599 622 B, 0 gaps, 0 overlaps, ends at EOF. Fixed in `ea8a929`, where `verify()` walks the
  intervals instead. Recorded because a self-check that argues against the right answer is worse than
  none: I very nearly documented a gap that did not exist.
* **`payload.bin` is not on disk and does not need to be.** `payload-dumper-go` reads partition blobs
  straight out of `update.zip`; nothing has to be re-extracted from `update.upx`, and step 0 ran that
  way in ~90 s. The underlying observation stands and is useful: `payload.bin` is `Stored` in the zip but
  each partition's data is compressed per install operation, so **strings cannot be grepped out of it**
  (0 hits for `waveform`) — you must dump a partition first, then grep the dumped image.
* "`fastboot boot` is unsupported on this unit" (rule 4) is **not evidenced anywhere in
  `GO-COLOR-7.md`** and sits in the same rule as `flash.lock=true`, which the device now contradicts.
  Re-test it before treating step 1 as impossible — or as certain.
* `kernel-9661` (60 547 584 B) was **never truncated**: it is byte-identical to `boot.img`'s kernel
  once that gunzips (`kernel-full` on disk is the proof). `image_size` in the header is only larger
  because it counts BSS.
* `CONFIG_EXTRA_FIRMWARE` **does not mean the blobs are embedded**. `boot.img`'s kernel contains no
  cpio archive (`070701` appears 0 times in `boot.img`), so §13's filename table is plain strings,
  not cpio headers. Do not re-attempt to carve waveforms out of the kernel.
* **"The mode table is populated at boot, so it cannot be read offline" (§15) was wrong**, and it
  was wrong in its one load-bearing premise: `.bss` is absent from a raw `Image` but `.data` is
  verbatim, and these descriptors are statically initialised. Checked by *dumping them*, not by
  re-reading the note. `GO-COLOR-7.md` §20.
* **`kimage.find_strings()` silently missed 15 % of the driver's log messages**, because kernel text
  starts with KERN_SOH (`\x01` + level digit) and the printability filter rejected it. A miss here
  reads as "that string is not in this kernel", which is how a driver gets declared absent. Fixed
  in `a488cac`; if you bisect a string search to before that commit, the tool was the problem.
* **`0xffffffff` and `0x7fffffff` are different selector states** — *not yet looked up* vs *lookup
  failed*. Conflating them hides the one failure mode that matters: a panel whose `mode_version` the
  kernel does not know returns -1 for *every* mode, and updates go silently waveform-less.
* **My own §20 needed correcting within the same day** (written from hexdump impressions rather than
  a measurement): blob sizes do *not* shrink monotonically with temperature (10 of 117 steps
  increase), and the `55 ff`/`aa ff` word layout is **mode 0 only** — the other 107 blobs are
  4-byte records whose fields are undecoded. Both fixed in `38d2728`. The lesson is the same one as
  above, one level down: hexdumping the *first* blob is not evidence about blobs.
* The §16 note that the swap "fires unconditionally" was wrong twice over: it is guarded (twice),
  and its §20.2 guard resolves *against* firing on this device.
* **"`epdbridge.c` never sets a temperature" (§20.3) is false as written**, and it sends a reader
  hunting for a missing assignment instead of at the one that is there. The daemon sets
  `u.temp = 0x1000` at essentially every send site, which the struct's own comment at line 62 names:
  *"degrees C, or 0x1000 = read the sensor"* (`TEMP_USE_AMBIENT`). One site pins a literal
  (`own_upd.temp = 24`, near the `waveform_mode` sites). So the hazard survives, restated: we always
  ask the driver for its own reading and never pin an index, which is why "which index does it pick
  at room temperature" is still a rooted measurement. Found while writing the clamp, which is the
  same lesson as everything else in this list — reading the call sites beat reading the note about
  them.
* **`stress_wave=12` on a Color 7 would have measured GC16 and called it 12.** The probe everyone was
  going to run for the pacing table sends through `eng_ioctl_update()` → **`ebc_send()`**, which is
  where the clamp lives, so the rewrite happens between the request and the panel and the report line
  prints the *requested* number. Fixed the same day it was found: the probe now announces the
  substitution before the run and counts what actually went out after it (§20.5). The general form is
  worth keeping, because it is not specific to this probe — **a measurement harness that reports its
  input rather than what reached the hardware produces numbers that look measured**, and this one was
  two files away from being the basis of a calibration table.
* **`test/run.sh` was red since the first commit** (`7af2dce`), so its own promise — "exit 0 only
  when every case passes" — was never true of this tree: 4 of its cases failed on a clean checkout,
  all `sleep_deadline`. **Fixed 2026-12-04**, and the diagnosis holds: the function's `deep_wait`
  parameter is in **seconds** (its only caller passes `deep_wait_s()`, which already multiplies
  `cfg_deep_sleep_min` by 60) while the four cases passed minutes and asserted `×60`. **The product
  code was right and the cases were wrong**, so the fix is 4 numbers in
  `test/rules_host_test.c` and an explicit units comment; nothing in `epdbridge.c` moved. A green
  baseline now exists (`189 cases, 0 failed`, on the host's clang **and** inside the product image
  with musl gcc — see §6) so a red run means something again.
* **Two claims in the previous session's own summary are not in the code at all**: an `epd_status()`
  function that "returns 0 early on a Color 7", and an `abort()` added to `device_profile_select`'s
  unknown-word path. `grep -c epd_status` and `grep -c abort()` over `epdbridge.c` are both **0**, and
  `git diff HEAD` on that file was empty when checked. The real code is what §2 step 1 describes:
  `wave_c7_offerable` / `wave_c7_resolve` / `wave_c7_config_ok`, the clamp in `ebc_send` (`:260-267`),
  the refusal in `wave_ok` (`:332-335`), and `for(;;) pause()` on an unknown profile word. Recorded
  because the summary is what the next session inherits, and this is the same disease as every other
  entry in this list: a claim about code, never run.
* **"There is no payload tool on this machine, so reading the OTA needs a hand-rolled parser" is
  false** (written into §21.5 and this file's §7 on 2026-12-04, and into §2 step 0's own history):
  **`payload-dumper-go` is installed at `/opt/homebrew/bin/payload-dumper-go`** and step 0 already ran
  with it in ~90 s — which is where `downloads/goc7/imgs/system.img` came from, an artifact listed two
  rows below the claim in the same §7 table. So the open thread in §21.3 (SystemUI owns
  `useRegalPlusMode`) is not a parser project at all: SystemUI is inside an ext4 image already on this
  disk. The one true part: **`debugfs` is not on the host**, so listing that image needs a Linux
  container with `e2fsprogs` (podman is up — see §6).

## 5. Ground rules (two revised 2026-12-03 where the device contradicted them; the rest stand)

1. **Offline by default.** Device work needs an explicit yes each time.
2. **Do not treat a file on shared storage as evidence about who wrote it.** `/sdcard` is a symlink to
   `/storage/self/primary` — a FUSE view of `/data/media` that any app holding storage permission can
   write. That much of the old rule survives, but the wording it was recorded in was **wrong**, and it
   cited a section that does not say it:
   * "any app can read/write `/data/local/*`" — measured read-only on the live unit:
     `/data/local` is `drwxrwxrwx` `u:object_r:system_data_file:s0`, **but** `/data/local/tmp` is
     `drwxrwx--x shell:shell` `u:object_r:shell_data_file:s0`, so other UIDs get traverse-only, not
     write. And `docs/INKNOTES.md:50-52` already established the opposite for this very reason: "an
     unprivileged app cannot reach `/data/local/onyx` under SELinux, for the same reason it cannot
     reach `/data/local/tmp`".
   * the citation "`GO-COLOR-7.md` §3" points at **Input: touch, buttons, cover**, which contains
     nothing about storage or hostile apps.

   So the discipline stays (don't infer an actor from a file on shared storage), but the "verified
   hostile / `/data/local` is world-writable" premise must not be repeated as fact.

   **Two claims §0 told the next session to distrust turned out to be TRUE when finally measured
   (2026-12-05), so "unevidenced" must not be read as "probably wrong":** `fastboot boot` really is
   unsupported (LK answers `unknown command`), and recovery `adbd` really does come up `unauthorized` with no
   way to accept the key. Both were re-tested because §18 called them folklore; both are now evidence. §24.4 If the original
   intent was different — e.g. that the vendor stack can observe or alter on-device state, or that a
   screenshot/sysdump can be spoofed by an app — write that out explicitly instead of inheriting this
   sentence.
3. **No writes to system / boot / dtbo / vbmeta.** Restore images in `downloads/goc7/stock/`
   (+ `downloads/goc7/SHA256SUMS`); flashing is **not** authorised by "go ahead".
4. **No root without a decision from the owner** (owner, `u4`) — **decision given 2026-12-05: "lets root it
   then".** Scope as understood here: a RAM-only root session for measurement (§24, `fastboot boot` of a
   KernelPatch-patched image, nothing written, stock on reboot). It does **not** relax rule 3, and it does
   not authorise step 2 (flashing the patched boot) — that needs its own ask. The reasons originally recorded
   here were: `fastboot boot` unsupported; recovery `adbd` comes up `unauthorized` with no e-ink consent
   UI; `vbmeta` verifies boot+dtbo+recovery so a patch needs AVB off. **Re-read §0 first** — the unit
   is unlocked, which changes the arithmetic, and the `fastboot boot` claim is unevidenced.
   Specifically still true and useful: no "Rooted debugging" toggle in this build, no
   `scripts/gsi/mkbootimg.py`, so `scripts/gsi/enable-root.sh` does not apply.
5. **`shell` writes to `oec_service` are refused** (§10.4): setters return success or
   `Parcel(NULL)` and change nothing.
6. **Never quote a colour claim from a screenshot** — `screencap` is pre-transform, so
   "the driver applies the colour" cannot be shown that way.
7. Remaining measurement paths: drive the stock Settings UI with `input` (trusted caller),
   or root.

## 6. Decisions and repo state

* **D1** (how far from stock) — open, owner's.
* **D2** (GKI AOSP-17 vs stock + GSI) — open, owner's; now to be re-argued on 4.19.157
  rather than 3.18, plus the signed-recovery route (`GO-COLOR-7-PLAN.md` §4).
* **D3** (waveform policy) — **evidence is now in hand (§20.2)**: 9 waveform slots, and the modes
   that have one are {0, 1, 2, 4, 5, 7, 11, 13, 15, 16}. What is still missing is aesthetic, not
   structural: what slots 3…8 look like on glass. Owner's call on how to spend that measurement.
* **D4** (new) — G1b can no longer run "on stock, before any risk": `/dev/ebc` is `0600` root, so a
  panel-driving probe needs a rooted context and the root decision moved upstream of G1b. Open,
  owner's; §0 is the ask.
* **Committed, never pushed.** First was `69c882a` (the three docs, `scripts/gsi/survey-device.sh`,
  the probe scripts) on snapshot parent `e8cc90d`. Wording corrected 2026-12-05, because "no upstream
  is configured" reads as "there is no remote" and that is **false**: there is one — `origin
  git@github.com:CathalOConnorRH/bookedos-go7.git`, whose `origin/main` sits at the `e8cc90d` snapshot.
  What has no upstream is the *branch*: `@{u}` on `GoColor7Gen1` is `fatal: no upstream configured`. So
  `git push origin GoColor7Gen1` **would** work and has deliberately not been run — `origin/main` still
  predates every Color 7 commit, which is the fact that bullet was reaching for. **No commit count is
  written here any more:** the last two that were (`14` at `ea8a929`) were stale the moment the next
  session committed, which is the same failure this file keeps recording about other people's claims.
  The only honest form is the command, run it: `git rev-list --count origin/main..HEAD`.
* **Where the daemon actually is:** `tools/epdbridge/cleanbuild/epdbridge.c`. Sections of this file
  and of `GO-COLOR-7.md` cite it as bare `epdbridge.c:NNN`, and those line numbers had already drifted
  once (§2's retired note). The code written 2026-12-04 is at the profile block (`DEV_GOCOLOR7`,
  `wave_c7_*`) and in `wave_ok`; `test/run.sh` runs its `HOSTTEST` blocks on the host.
* Still untracked and should stay that way: `pi-session-*.html` at the repo root (an agent export,
  move it out or add it to `.gitignore`).
* **The daemon builds, and it does not need the NDK** (checked 2026-12-04, after §2 step 2 assumed it
  did for two sessions). The toolchain is the container in `tools/epdbridge/builder.Dockerfile`:
  ```sh
  podman machine start                                        # the VM was down; libkrun, "default"
  podman build -t bookedos-epd-builder -f builder.Dockerfile tools/epdbridge
  cd tools/epdbridge/cleanbuild
  podman run --rm -v "$PWD":/w -w /w bookedos-epd-builder \
      gcc -O3 -Wall -static-pie -I/usr/include/libdrm -o epdbridge.new epdbridge.c -lpthread
  ```
  Verified output: `ELF 64-bit LSB pie executable, ARM aarch64, static-pie linked`, 1 472 432 B,
  `gcc` exit 0, and the `color7` clamp strings are in it. **Write the binary to `epdbridge.new`, not
  `epdbridge`**: `.gitignore:15` ignores the former and *not* the latter, so the command as written in
  `docs/BUILD.md:29` leaves a 1.4 MB untracked binary in the tree — and that file says `docker`, which
  is not installed here (podman forwards `/var/run/docker.sock`, so the *socket* exists and the
  *client* does not).
  **Warning baseline, so a future build can be diffed rather than re-judged: 0 errors, 95 `-Wall`
  warnings** — 76 `-Wmisleading-indentation`, 6 `-Wunused-function`, 4 `-Wunused-variable`,
  3 `-Wstringop-truncation`, plus `snprintf` truncation notes (e.g. `char path[64]` against
  `"/dev/input/%s"` at `:1175`). **None of them is in the Color 7 block (`:140-345`).** Untouched:
  cleaning 76 indentation warnings is a commit of its own, not a side effect of a port.
  The suite also passes inside that image (`podman run … sh test/run.sh`), which is the closer claim:
  the pure blocks now compile and pass under **musl gcc 14**, not only under Apple clang.
* **Every date this work has been dated with has been one or two days in the future.** `date` on
  this host says **Fri 4 Dec 2026**, yet the clamp's own code comments said `2026-12-05` (written at
  18:08 today, committed as `3ea4702` at 18:12) and §0, §4 and §21.5 said `2026-12-06` in prose
  written an hour ago. All of it is now `2026-12-04`, in `epdbridge.c`, both docs and
  `GO-COLOR-7-PLAN.md`; `git log --format='%h %ad'` is the authority and the commits agree. It gets
  its own entry for the same reason as everything else in this list: a wrong date is how today's
  session reads as stale to the next one. Run `date` before dating anything.
* **`read` truncates at 50 KB and this file is 56 KB, so a scripted read-modify-write of these
  docs silently deletes their tail.** Caught on 2026-12-04 only because the
  script's own `findIndex` missed a row that `grep` could see in §7; the write never happened.
  The rule for these three big docs (`HANDOFF` 56 KB, `GO-COLOR-7.md` 97 KB, `PLAN`): edit them with
  in-place tools (`edit`, or python opening the file itself), never through a truncated read. Check
  `wc -l` after any scripted edit of them.
* **Three ways this host said "the file is not there" when it was.** (a) **`debugfs` *is* installed** —
  `/opt/homebrew/opt/e2fsprogs/sbin/debugfs`, 1.47.4, from the `brew install e2fsprogs` this file's own
  §2 recipe asks for; `ls`, `ncheck` and `dump` all work natively (it is how `ProductionTest.apk` came
  out), so §7's "`debugfs` is not on this host" and the container detour are both unnecessary. (b)
  **`dirsearch` silently returns empty on these images**: `dirsearch / SystemUI` against `system_ext.img`
  finds nothing while `/priv-app/SystemUI/SystemUI.apk` dumps out 26 MB clean — a negative from
  `dirsearch` is not evidence, enumerate directories instead (and on `system.img` remember the root is
  super-style: `/system/app`, `/system/priv-app`). (c) **`strings` on an `.apk` says nothing about its
  code** — the dex is deflate-compressed, so `strings SystemUI.apk | grep -c onyx` → 0 while the
  `classes.dex` inside the same file has 95 `android/onyx` references. Unzip `classes*.dex` before
  concluding anything about an APK; (c) nearly produced a "SystemUI has no Onyx code" finding, and
  SystemUI turns out to be *the* refresh-mode UI (80 `RefreshModeUI` refs).
* **Toolchain gotchas on this host:** the Android NDK at `~/Library/Android/ndk/25.2.9519653`
  disappeared mid-session *together with* `tools/epdbridge/probe/epdprobe.c`, which was uncommitted
  and is unrecoverable — so `epdprobe.c` is **gone from disk** (§7 still lists it; it needs rewriting
  alongside an NDK reinstall). Rule learned: **commit probe code in the same step it compiles.**

## 7. Artifacts

| path | what |
|---|---|
| `downloads/goc7/update.zip` | stock full OTA (1.8 GB zip; payload blobs compressed per-op — not greppable). Read it with **`/opt/homebrew/bin/payload-dumper-go -p <partition> -o <dir> update.zip`** — installed, and how every image below got here (§19.1: `vendor` ~20 s, `system,product,system_ext` ~75 s) |
| `downloads/goc7/update.upx` + `stock/{boot,dtbo,recovery,vbmeta,vbmeta_system}.img` | decrypted; the restore set |
| `downloads/goc7/kernel-9661` | decrypted kernel, 60.5 MB ARM64 `Image` — source of §12 |
| `downloads/goc7/overlay.{dtb,dts}` | panel timing, `panel-power-mode`, `update_region_alignment` |
| `downloads/survey/GoColor7/` | live survey: `oec-dumpsys.txt`, `framework-res.apk`, `framework.jar`, `fwres/res/raw/gocolor7_*.json` (there is also a `downloads/survey/goc7/` from a later session — screenshots like `screen1.png`; the two dirs are not the same set) |
| `tools/epdbridge/probe/kimage.py` | `refs` / `disasm` / `imm` / `str` / `strings` over a raw `Image`; needs `pip install capstone` |
| `tools/epdbridge/probe/ioctlmap.py` | annotate a dispatcher: cmd → arm → strings → calls |
| `tools/epdbridge/probe/ebcdisp.py` | immediate compares in a function range (weak for jump tables — use `ioctlmap`) |
| `tools/epdbridge/probe/vendor-colour.py` | vendor `oec_service` probe (`get`/`sweep`/`mode`/`sat`/`restore`/`codes`) — reads and writes `oec_service`, and §10.4 says the writes are refused on this build |
| `tools/epdbridge/probe/c7-pace.py` | **read-only** panel-pacing sampler, no root: watches `/sys/class/sepdc/debug/status` from `shell` through parallel on-device loops (3–6 → 82–135 Hz), marks `input` gestures, proves the picture moved with `screencap` digests, and prints frames-per-drive with wall and 90 Hz scan time beside each other (`--watch N`, `--drag S`, `--events …`, `--threads N`, `--out f.json`). Source of §22; it never opens a sysfs node for writing |
| `tools/epdbridge/probe/epdprobe.c` | raw `/dev/ebc` probe — **no longer on disk** (uncommitted, lost with the NDK); rewrite when a root session is authorised |
| `downloads/goc7/device/config-4.19.157-perf-g9166c6b52b21.gz` (+ `config-4.19.157.txt`) | **the vendor's own kernel config**, read off the device via `/proc/config.gz` — largely gate G3 |
| `downloads/goc7/device/oec_service-eac-appconfigs.txt` | the 40 `EACAppConfig` blobs (§17 knobs); §21.4 reads `refreshModeIndex` / `updateMode` / `supportRegal` out of them — note it is a **slice**, not the whole app config |
| `downloads/goc7/kernel-full` | gunzip of `boot.img`'s kernel; identical to `kernel-9661`, proves provenance |
| **`downloads/goc7/waveform/eink_waveform.wbf`** | **the colour/refresh waveforms**, 599 622 B, sha256 `85a613f40daced2668dc05a45e88d5f0af5ebb018e42d46c4b0d5717c548c08f` — from `/waveform/` inside `system.img`. **Deliberately not committed**: `downloads/` is gitignored by design (`.gitignore:19`, "inputs each builder supplies from their own device or download"), so this is another vendor blob and the sha256 above is the reproducibility contract. Re-derive in ~90 s with the `debugfs` recipe in §2 of this file, then check the hash before trusting §20 |
| `tools/epdbridge/probe/wbf.py` | offline `.wbf` container reader — layout, slot table, sizes, `--table`/`--dump`/`--extract`/`--json`. Prints two structural checks every run (`layout check`: gaps/overlaps/EOF; `trailer`: the `c0 08 40 06` counts) and refuses rather than guesses on non-monotonic offsets |
| `tools/epdbridge/probe/modemap.py` | framework mode → waveform index, resolved from the kernel's descriptor table + the file's `0x10` byte; `--dt` decides the Regal swap, `--all` dumps all 19 rows |
| *(no tool, a recipe)* reading the vendor's Java | `apktool`/`baksmali` are **not installed**; use `~/Library/Android/sdk/build-tools/36.0.0/dexdump -d classes.dex`, then `LC_ALL=C grep` and a small script that slices one `Class descriptor` block out of the dump (§21 came out of that). Output is megabytes and contains binary strings, so never `awk` it raw |
| `downloads/goc7/{imgs,vendorimg}/*.img` | scratch: `system` (2 350 972 928 B), `product`, `system_ext`, `vendor`, re-dumpable from `update.zip` in ~95 s (§19.1) — **do not commit**, ~3.8 GB. **`debugfs` is on this host after all** — `/opt/homebrew/opt/e2fsprogs/sbin/debugfs`, 1.47.4, shipped by
the `brew install e2fsprogs` §2 asks for, and `ls`/`ncheck`/`dump` work with it (only `dirsearch`
silently fails — §4); the container recipe below also works and is **verified** 2026-12-04, two details matter (`e2fsprogs` alone ships no `debugfs` on Alpine, and `/usr/sbin` is not on the container PATH): `cd downloads/goc7 && podman run --rm -v "$PWD":/w -w /w alpine:3.22 sh -c 'apk add --no-cache e2fsprogs-extra >/dev/null && /usr/sbin/debugfs -R "ls /" /w/imgs/system.img'`. It shows a **super-style root**: `system`, `system_ext`, `vendor`, `product`, `res`, `onyxconfig` and **`waveform`** are entries at its root, so paths are `/system/…`, never `/priv-app`; reads clean (`dumpe2fs -h`: state clean, inode size 256). **Closed 2026-12-04:** `SystemUI` is at `system_ext.img:/priv-app/SystemUI/SystemUI.apk` (26 289 914 B) and does **not** read `useRegalPlusMode` — §0, §21.3 |
| `downloads/goc7/systemdump/` | scratch, gitignored, re-dumpable in a minute: `SystemUI.apk` (from `system_ext`), `ProductionTest.apk` (from `/system/app/ProductionTest-release`), plus the unzipped `sui_dex/` and `pt_dex/` that settled §21.3 |

Stock-package decryption is `/tmp/decryptBoox/DeBooxUpx.py` (scratch, not in the repo —
re-clone if the box has been cleaned). `colour-sweep/sweep.json` under the survey dir is
the **withdrawn** A/B measurement, kept only as the record of a negative result.

> The `downloads/` tree is gitignored (`.gitignore:19`), so these paths are this machine only.
