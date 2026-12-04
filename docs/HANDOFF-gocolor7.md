# HANDOFF — Onyx Book Go Color 7, Gen 1

Resume point for work on this model. Updated 2026-12-04, after step 0 (the offline payload dump) and the
corrections that came out of writing it up. **Read §0 before anything else** — step 0 is done, the
`eink_waveform.wbf` is on disk, and three claims in this file were found to be wrong.

Read first: `docs/GO-COLOR-7-PLAN.md` (phases, gates G1–G5 with G1a/b/c, and the risk table; its
numbered "gaps" are only **F1 and F2** — older notes here citing F9–F12 were inventing a range that
does not exist) and
`docs/GO-COLOR-7.md` (evidence: restore path §7, stock package §9, live device + vendor API §10,
`/dev/ebc` ABI §12, firmware files §13, waveform mode space §15–16, live read-only session §17,
bootloader state §18, **offline payload dump + where the waveforms really are §19 — the newest work**).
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

**Three claims in this file were believed for two sessions and are wrong.** All three were load-bearing,
all were discovered by *testing* something rather than re-reading the note, and none was flagged by
re-reading — so treat assertions in these docs as hypotheses until they have been run:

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
  file, not the device) requiring its own approval.
* Step **0 has since been run** (see the row).

**Resume from here:** step **0 is DONE** offline, zero device writes, and it produced the artifact
everything was blocked on — `downloads/goc7/waveform/eink_waveform.wbf`. **Parsing that file is now the
next task**, and it needs no device, no root and no approval. Step **1** still needs a decision: first
re-verify the one unevidenced claim ("`fastboot boot` unsupported on this unit") with the *stock* image
(zero writes), then ask. Read this section before acting on anything below it.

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
| **1** `fastboot boot <a patched stock boot — tool not yet chosen, see above>` | **none** — RAM only | one root session: true dumps of `boot_a`/`vbmeta_a`/`super` metadata, firmware pull if 0 fails, **first `/dev/ebc` + DRM probes** | won't boot → power-cycle → stock, unchanged |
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
adb devices                                   # serial 6DE76BF0, model GoColor7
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

> **Newest first:** a read-only USB session happened (owner option 1) and is written up in
> `GO-COLOR-7.md` **§17**. It confirmed the kernel, captured the vendor's own `CONFIG` from
> `/proc/config.gz`, proved `/vendor/firmware` and `/dev/ebc` are unreachable without root, and
> found the panel geometry is identical to the Go 7 (1264x1680@40Hz, dpi 300). Several items
> below are now marked superseded.

**Read this first if you only read one section.** The display chain turned out to be
*FPGA + firmware files*, and the colour behaviour we want to reproduce lives in those files,
not in code we can read offline (`GO-COLOR-7.md` §13, §15):

* panel = Onyx **MXO1300** FPGA bridge (`compatible="onyx,mxo"`, I2C `0x40`, programmed at boot
  from `mxo/mxo1300_nvcm_8x.ied`) → **LFCPNX100** TCON (`lfcpnx/lfcpnx100_tcon_fw_*.bin`) →
  **MAX17135** power IC; waveforms are `request_firmware_nowait`ed from
  **`waveform/eink_waveform.wbf`**, a container with a mode × temperature table.
* mode numbers are mapped at runtime through a table built *from that file*
  (`get_waveform_mode_index` @ `0x5514e8`), so no static value set is the panel's mode set.
* therefore: any image we build must ship those files, and the next real unlock is **reading them**.
* ~~cheapest way to read them: one read-only `adb pull` of `/vendor/firmware/{waveform,mxo,lfcpnx}`~~
  **tried and blocked** (§17): that directory is `u:object_r:vendor_file:s0`, `Enforcing`, and `shell`
  cannot even `stat` it. The kernel does *not* carry the blobs either, despite `CONFIG_EXTRA_FIRMWARE`
  naming them (no cpio anywhere in `boot.img`'s kernel). Remaining routes: root, or a `vendor.img`
  dumper + ext4/erofs reader for the OTA payload.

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

The one part of G1b still open: **what the modes actually are and do** — needs the `.wbf`
(§15: mode numbers are indices into a table parsed out of that file) and then eyes on panel.

## 2. Next steps, in order

**Done by the live session** — kernel provenance confirmed (`uname -r` identical to the decoded OTA
kernel); `/proc/config.gz` captured (gate **G3** largely closed); panel geometry, node permissions,
`sepdc`/`ebc` sysfs state and the vendor's `oec_service` knob set recorded in §17.

1. **Answer the ordering question with the owner** (it is a ground-rule-1 decision, not a coding one):
   `/dev/ebc` is 0600 root, so *no* probe can drive the panel on stock. Either accept a rooted
   environment before G1b, or keep the "observe only, no writes" line and let G1b slip behind G2.
   Do not write probe code before this is settled — it has no runnable target either way (see 2).
2. **Reinstall the Android NDK.** `~/Library/Android/ndk/25.2.9519653` disappeared mid-session along
   with `tools/epdbridge/probe/epdprobe.c` (never committed — commit probe code the moment it compiles).
   Until a binary can be built, the open DRM question in §17 (does `shell`'s domain get `card0`, and do
   Onyx controls appear as DRM object properties?) cannot be tested.
3. ~~**Get `eink_waveform.wbf` by a route that works**: root, or dump `vendor.img`~~ — **DONE offline,
   no root** (see §0). It is at `downloads/goc7/waveform/eink_waveform.wbf`. **The parse is the next
   task, and it needs no device, no root and no approval.** Parse it against the driver's own printf
   contract (§13): `fpl_material_version`, `waveform_mode_version[0x10]`, `WFM_REV[0x16]`, `frame_rate`,
   `waveform_lookup_table_fmt`, `waveform_mode_table_address`, `mode_num`, `temp_num`. The header's
   material string is already readable — `…EC070KC1U3_SC1452-G_ONYX` — and the body is near-binary
   (350 `strings` hits in 600 KB, all noise), so the layout has to come from the kernel's parse function,
   not from the file. Deliverable: how many colour waveforms exist and which (mode, temp) pairs are
   populated — decision **D3**'s answer, and the input that makes §16's ioctl whitelist evidence-based.
4. **Add a Color 7 waveform whitelist at the ioctl boundary** (`GO-COLOR-7.md` §16): the driver branches only
   on `{1, 2, 4, 255}` (DU / GC16 / A2 / AUTO) and *does not cleanly reject* the others, so the Go 7 paths that
   send 5, 6, 8, 9, 11, 12 or 15 must be gated per-profile. `epdbridge.c:171-181` (`IS_PALMA`) is the existing
   template — small, self-contained, and **host-testable with no device at all**, which makes it the best
   work to do while the root question is open.
5. **Cross-check the vendor's mode names against the driver's**: `oec_service` speaks `refresh_mode_3` /
   `refresh_mode_4` (§17) while the kernel speaks numbers (§12/§15/§16). That mapping is framework-side and
   is probably readable out of the APKs in `downloads/goc7/` without any device.
(Retired from this list: "name the five SEND_UPDATE entry points" and "LUT index → panel
data". The arms are mapped — §12 — and the LUT question was overtaken by §13/§15: the LUT
bytes come from the `.wbf`, so the file is now the critical path, not more disassembly.)
5. **Only then** consider paying for root (`tools/epdbridge/probe/epdprobe.c` against
   `/dev/ebc`) to *measure* rather than read. Still the owner's call; still costs an AVB
   write (§5 rule 4).
6. Decide what to do with the `0x28`-vs-72-byte struct finding in the daemon: at minimum a
   comment at `epdbridge.c:59-71`; possibly a per-profile flag so alt-buffer code paths are
   not offered on the Color 7.

## 3. Device state

GoColor7, `6401G_3.3.3_20251121`. Two different serials have been seen across sessions —
`M2526B3003681` (older note below) and `6DE76BF0` (the live one, `ro.serialno` matches the latter,
model reported as `Onyx GoColor7`); treat `6DE76BF0` as current and check `adb devices` before
pointing any tool at a serial.

Live truth (read-only session, §17): **bootloader unlocked** (`flash.locked=0`,
`vbmeta.device_state=unlocked`, `verifiedbootstate=orange`), `veritymode=enforcing`, SELinux
`Enforcing`, `id -u` = 2000 (`shell`), slot `_a`, eMMC on `4744000.sdhci`, 52 G userdata with
`/sdcard` empty, battery 100 % on AC. Display 1264x1680@40 Hz, dpi 300. Firmware shows
`fw_version 6401G-260519_9661-release-keys`, fingerprint `.../9661`.

**Still no root, nothing written, no partition changed.** It reboots into **recovery** whenever it
idles off power — benign: `adb reboot`, then wait for `sys.boot_completed=1` (1–4 min; the boot
animation holds SurfaceFlinger so `uiautomator` blocks until it finishes). `adb` needs USB.

Older note, kept because it was true of a different unit/state and is now **contradicted** by the
above: "serial `M2526B3003681`, completely unmodified, `flash.lock=true`, no
`bootdevice/blk-sdcard`".

## 4. Corrections on the record (so they are not re-believed)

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
  code path's shape. Mode numbers go through a per-panel table parsed from `eink_waveform.wbf`
  (`GO-COLOR-7.md` §15). Do not put them in a profile.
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
   hostile / `/data/local` is world-writable" premise must not be repeated as fact. If the original
   intent was different — e.g. that the vendor stack can observe or alter on-device state, or that a
   screenshot/sysdump can be spoofed by an app — write that out explicitly instead of inheriting this
   sentence.
3. **No writes to system / boot / dtbo / vbmeta.** Restore images in `downloads/goc7/stock/`
   (+ `downloads/goc7/SHA256SUMS`); flashing is **not** authorised by "go ahead".
4. **No root without a decision from the owner** (owner, `u4`). The reasons originally recorded here
   were: `fastboot boot` unsupported; recovery `adbd` comes up `unauthorized` with no e-ink consent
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
* **D3** (waveform policy) — waiting on §2 steps 3–5.
* **D4** (new) — G1b can no longer run "on stock, before any risk": `/dev/ebc` is `0600` root, so a
  panel-driving probe needs a rooted context and the root decision moved upstream of G1b. Open,
  owner's; §0 is the ask.
* **Committed:** `69c882a` on `GoColor7Gen1` — the three docs above, `scripts/gsi/survey-device.sh`,
  and the probe scripts. **Not pushed.** Snapshot commit `e8cc90d` is its parent, so the whole
  `docs/` history for this model is local; push before relying on it.
* Still untracked and should stay that way: `pi-session-*.html` at the repo root (an agent export,
  move it out or add it to `.gitignore`).
* **Toolchain gotchas on this host:** the Android NDK at `~/Library/Android/ndk/25.2.9519653`
  disappeared mid-session *together with* `tools/epdbridge/probe/epdprobe.c`, which was uncommitted
  and is unrecoverable — so `epdprobe.c` is **gone from disk** (§7 still lists it; it needs rewriting
  alongside an NDK reinstall). Rule learned: **commit probe code in the same step it compiles.**

## 7. Artifacts

| path | what |
|---|---|
| `downloads/goc7/update.zip` | stock full OTA (1.8 GB zip; payload blobs compressed per-op — not greppable) |
| `downloads/goc7/update.upx` + `stock/{boot,dtbo,recovery,vbmeta,vbmeta_system}.img` | decrypted; the restore set |
| `downloads/goc7/kernel-9661` | decrypted kernel, 60.5 MB ARM64 `Image` — source of §12 |
| `downloads/goc7/overlay.{dtb,dts}` | panel timing, `panel-power-mode`, `update_region_alignment` |
| `downloads/survey/GoColor7/` | live survey: `oec-dumpsys.txt`, `framework-res.apk`, `framework.jar`, `fwres/res/raw/gocolor7_*.json` |
| `tools/epdbridge/probe/kimage.py` | `refs` / `disasm` / `imm` / `str` / `strings` over a raw `Image`; needs `pip install capstone` |
| `tools/epdbridge/probe/ioctlmap.py` | annotate a dispatcher: cmd → arm → strings → calls |
| `tools/epdbridge/probe/ebcdisp.py` | immediate compares in a function range (weak for jump tables — use `ioctlmap`) |
| `tools/epdbridge/probe/vendor-colour.py` | vendor `oec_service` probe (`get`/`sweep`/`mode`/`sat`/`restore`/`codes`) |
| `tools/epdbridge/probe/epdprobe.c` | raw `/dev/ebc` probe — **no longer on disk** (uncommitted, lost with the NDK); rewrite when a root session is authorised |
| `downloads/goc7/device/config-4.19.157-perf-g9166c6b52b21.gz` (+ `config-4.19.157.txt`) | **the vendor's own kernel config**, read off the device via `/proc/config.gz` — largely gate G3 |
| `downloads/goc7/device/oec_service-eac-appconfigs.txt` | the 42 `EACAppConfig` blobs (§17 knobs) |
| `downloads/goc7/kernel-full` | gunzip of `boot.img`'s kernel; identical to `kernel-9661`, proves provenance |
| **`downloads/goc7/waveform/eink_waveform.wbf`** | **the colour/refresh waveforms**, 599 622 B, sha256 `85a613f4…` — from `/waveform/` inside `system.img`. **The artifact; worth committing or pinning in a manifest** |
| `downloads/goc7/{imgs,vendorimg}/*.img` | scratch: `system` (2.35 GB), `product`, `system_ext`, `vendor`, re-dumpable from `update.zip` in ~90 s — **do not commit**, ~3.8 GB |

Stock-package decryption is `/tmp/decryptBoox/DeBooxUpx.py` (scratch, not in the repo —
re-clone if the box has been cleaned). `colour-sweep/sweep.json` under the survey dir is
the **withdrawn** A/B measurement, kept only as the record of a negative result.

> The `downloads/` tree is gitignored (`.gitignore:19`), so these paths are this machine only.
