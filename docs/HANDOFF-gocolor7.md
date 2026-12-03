# HANDOFF — Onyx Book Go Color 7, Gen 1

Resume point for work on this model. Updated 2026-12-03, after the offline kernel-ABI pass.

Read first: `docs/GO-COLOR-7-PLAN.md` (state, gaps F1–F12, gates G1–G5) and
`docs/GO-COLOR-7.md` (evidence: firmware §8–9, live device + vendor API §10,
**`/dev/ebc` ABI §12 — the newest work**). This file only says *where things stand and
what to do next*.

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
3. **Get `eink_waveform.wbf` by a route that works**: root, or dump `vendor.img` from the OTA payload.
   Then parse it against the driver's own printf contract (§13): `fpl_material_version`,
   `waveform_mode_version[0x10]`, `WFM_REV[0x16]`, `frame_rate`, `waveform_lookup_table_fmt`,
   `waveform_mode_table_address`, `mode_num`, `temp_num`. Deliverable: how many colour waveforms exist and
   which (mode, temp) pairs are populated — decision **D3**'s answer.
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

GoColor7, serial `M2526B3003681`, `6401G_3.3.3_20251121`, **completely unmodified**
(`ro.boot.veritymode=enforcing`, `flash.lock=true`, no `bootdevice/blk-sdcard`,
`id` = `uid=2000(shell)`). It reboots into **recovery** whenever it idles off power — that
is benign: `adb reboot`, then wait for `sys.boot_completed=1` (1–4 min; the boot animation
holds SurfaceFlinger so `uiautomator` blocks until it finishes). `adb` needs USB. Battery
was 100% on AC.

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
* The extracted OTA payload is **no longer on disk** (`downloads/goc7/` holds only the zip,
  `update.upx`, `stock/`, `kernel-9661`, `overlay.{dtb,dts}`, `SHA256SUMS`); re-extracting costs
  ~16 min. Also: `payload.bin` is `Stored` in the zip but its partition blobs are compressed
  per install operation, so **strings cannot be grepped out of it** (0 hits for `waveform`).

## 5. Ground rules (unchanged; do not re-learn these the hard way)

1. **Offline by default.** Device work needs an explicit yes each time.
2. **Nothing on device or SD card counts as evidence** — verified hostile; any app can
   read/write `/data/local/*` (`GO-COLOR-7.md` §3).
3. **No writes to system / boot / dtbo / vbmeta.** Restore images in `downloads/goc7/stock/`
   (+ `downloads/goc7/SHA256SUMS`); flashing is **not** authorised by "go ahead".
4. **No zero-write root on this unit** (owner, `u4`): `fastboot boot` unsupported, recovery
   `adbd` comes up `unauthorized` with no e-ink consent UI, `vbmeta` verifies
   boot+dtbo+recovery so any patch needs AVB off = persistent write. No "Rooted debugging"
   toggle in this build and no `scripts/gsi/mkbootimg.py`, so `scripts/gsi/enable-root.sh`
   does not apply.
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
* **Nothing committed.** Untracked on branch `GoColor7Gen1` (at `e8cc90d`):
  `docs/GO-COLOR-7.md`, `docs/GO-COLOR-7-PLAN.md`, `docs/HANDOFF-gocolor7.md`,
  `scripts/gsi/survey-device.sh`, `tools/epdbridge/probe/`. There is also an unrelated
  untracked `pi-session-*.html` at the repo root worth moving out or ignoring.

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
| `tools/epdbridge/probe/epdprobe.c` | raw `/dev/ebc` probe — **needs root**, unused |

Stock-package decryption is `/tmp/decryptBoox/DeBooxUpx.py` (scratch, not in the repo —
re-clone if the box has been cleaned). `colour-sweep/sweep.json` under the survey dir is
the **withdrawn** A/B measurement, kept only as the record of a negative result.
