# Go Color 7 (Gen 1) — device survey

Measured 2026-12-02 over adb from a stock, un-rooted unit in USB-debugging mode. Serial omitted.
Raw captures: `downloads/survey/goc7/` (gitignored) — `getprop.txt`, `by-name.txt`, `screen1.png`,
`kcb.apk`, `libonyx_epd_listener.so`, `services.jar`.

Access level during this survey: `uid=2000(shell)`, `adbd cannot run as root in production builds`.
**`adb pull` is refused by this build (exit 1, no message); `adb exec-out "cat <path>" > file` works** —
every file in the captures above came that way. Worth knowing before writing any tooling for this device.

---

## 1. Identity and vendor generation — **same generation as the Go 7**

| Fact | Value |
| --- | --- |
| `ro.product.model` / `device` / `name` | `GoColor7` (Bluetooth name "Go Color 7") |
| System | Android **12**, SDK 32, `SP1A.210812.016`, flavor `qssi-user`, fingerprint `ONYX/BOOX_Tab_EEA/BOOX_Tab:12/…` |
| **Vendor** | `Onyx/GoColor7/GoColor7:**11**/2026-05-19_23-44_4.2-rel_0519_c76f35ce8/9661:user/release-keys` |
| `ro.vndk.version` / `ro.board.api_level` / `first_api_level` | **30 / 30 / 30** |
| Kernel | **`4.19.157-perf-g9166c6b52b21-dirty`**, aarch64, SMP PREEMPT, built 2026-05-14 |
| SoC | `SM6225` (Snapdragon 680), `ro.board.platform = bengal`, `ro.hardware = qcom`, ABI `arm64-v8a` |
| Firmware | Onyx `4.2-rel`, incremental `9661`, vendor build 2026-05-19 |
| Boot state | `ro.boot.flash.locked = **0**`, `verifiedbootstate = orange`, `vbmeta.device_state = unlocked`, `veritymode = enforcing`, `slot_suffix = _a` |
| A/B | virtual A/B, dynamic partitions (`ro.boot.dynamic_partitions = true`) |

**Plan consequence (F1 resolved, and it is the good answer).** The Go 7 recipe in
`scripts/gsi/patch-aosp17.py` is written against "Onyx Go 7, Android 11 vendor, VNDK 30, kernel 4.19.157".
The Color 7 is the same vendor generation: Android 11 vendor, VNDK 30, the same 4.19.157 kernel series,
Qualcomm, eMMC, virtual A/B. So patches **A** (BPF/kernel), **B** (VNDK 30 apex + `mapping/30.0.cil`),
**C** (compatibility matrix level 5), **I** (`/dev/ion` labels), **H** (legacy `ueventd.rc`), **M**
(cgroup `memory_recursiveprot`) are all expected to apply for the same reasons. This is no longer an
open risk; it is a transfer with per-device values.

**The bootloader being unlocked is the single most useful fact here**: a rooted development environment
on this unit needs no unlock procedure, and no data-wiping unlock step.

---

## 2. Panel and geometry — **identical to the Go 7**

| Fact | Value | How read |
| --- | --- | --- |
| Resolution | **1264 × 1680** | `wm size`, and `screencap` PNG is exactly 1264×1680 |
| Density | **300 dpi** | `wm density` |
| Framebuffer | DRM `card0` (`/dev/dri/card0`, `card0-DSI-1` + `card0-DSI-2`, `sde-crtc-0/1`), 32 bpp RGB | `ls /dev/dri`, `ls /sys/class/drm`, screencap |
| e-ink char device | **`/dev/ebc`** — `crw------- root root` (10,53): shell cannot open it | `ls -l /dev/ebc` |
| Controller driver | **`/sys/class/ebc/version` = `mxo1300-0x1e81978`** → Moxion **MXO1300** (M4 colour panel driver family) | `cat` |
| `chipid` | `0x43202b41` | `/sys/class/ebc/chipid` |
| Other `/sys/class/ebc` nodes | `power`, `sleep`, `verity`, `verity_fw`, `verity_repeat`, `dump_reg`, `erase`, `force_update_fw` | `ls -l` |
| EPDC debug class | **`/sys/class/sepdc/debug/`** present: `cut_frame_num debug_level dump_list night_mode panel_clean panel_init panel_last power reset_test status submit_upd_work subsystem time_test_level update_disable update_err update_snapshot` | `ls`, several readable from shell |
| `status` format | `epdctask_status[N] wf_status[..] wftask_wf_status[..] wftask_status[..] wb_status[..] wb_wf_status[..] cb_state[..] epd_active_luts[..] all_frames_completed[..] frame[a:b:c]` — **the same schema `epdbridge` and `stress-matrix.sh` parse** | `cat` |
| Front light | `/sys/class/backlight/onyx_bl_br` and `onyx_bl_ct`, `max_brightness` **32** each, both readable from shell — same node names `epdbridge.c:942-943` uses | `cat` |
| Panel calibration | `panel_clean`, `panel_init`, `panel_last` accept a write and answer `ok` (shell could read their state; not exercised) | `cat` |

**Plan consequence.** `SCREEN_MAX`, `scr_w/scr_h`, `UserPictures.PANEL_W/PANEL_H`, the Reader's
`layout(1264, 1680)`, the 632×840 dp @ 2× design grid and the sleep-image geometry **all stay as they are**.
The device-profile work is about the *panel driver*, not about geometry — which removes a whole class
of app changes from the plan.

`/dev/ebc` being root-only means every direct-ioctl probe needs root. See §6.

---

## 3. Input: touch, buttons, cover — and **no pen**

| Device | Node | Keys / axes |
| --- | --- | --- |
| Touch (Focaltech) | `event6` `fts_ts` | `ABS_MT_POSITION_X` max **1264**, `ABS_MT_POSITION_Y` max **1680**, 10 slots, `TOOL_TYPE` 0-15 |
| Power + Back | `event0` `qpnp_pon` | `KEY_POWER`, `KEY_BACK` |
| Volume | `event5` `gpio-keys` | `KEY_VOLUMEUP`, `KEY_VOLUMEDOWN` |
| Cover / hall | `event4` `onyx-hall` | `KEY_LEFTALT`, `KEY_POWER`, `KEY_WAKEUP` |
| Misc | `event3` `onyx-misc` | `KEY_POWER`, `KEY_WAKEUP` |
| Headset / button jack | `event7`, `event8` | `KEY_VOLUMEDOWN/UP`, `KEY_MEDIA`, `BTN_3` |

**There is no stylus/digitizer input device** — no Wacom/EMR node, only the Focaltech touch panel.
Treat the Color 7 as **pen-less** until proven otherwise: the pen half of the port (`PenPad.kt`,
`files/pad_rect`, `PEN-LATENCY-ZERO.md`, pen pressure/tilt rules, the pen pad rectangle that
`tools/a17-app-push.sh` deletes) does not apply to this device and its UI entries should be hidden by
the device profile rather than left as dead switches.

No side "customisable" key either: the physical set is power / back / volume up / volume down. The Go 7's
key rules and the `key=<mode>` config table need reviewing against this set.

---

## 4. Storage — **a real constraint: super is 4 GiB, the Go 7's is 6 GiB**

`/dev/block/by-name` (full capture in `by-name.txt`), eMMC (`mmcblk0`, 122 142 720 sectors = 58.2 GiB):

| Partition | Color 7 node | Go 7 node (`gsikit.PARTITIONS`) | Notes |
| --- | --- | --- | --- |
| **super** | `mmcblk0p13`, **4 294 967 296 B (4.00 GiB)** | `mmcblk0p15`, 6 442 450 944 B (6.00 GiB) | **different size and node** |
| boot_a / boot_b | `p11` / `p12` | `p13` / `p14` | |
| dtbo_a / dtbo_b | `p38` / `p39` | `p39` / `p40` | |
| vbmeta_a / vbmeta_b | `p66` / `p67` | `p68` / `p69` | |
| vbmeta_system_a / _b | `p14` / `p15` | `p18` / `p19` | |
| metadata | `p45` | `p20` | |
| misc | `p46` | `p46` | same |
| userdata | `p81`, 55 867 981 312 B (52.03 GiB) | `p80`, 52 848 082 432 B | excluded from backup, same reasons |

Live filesystem usage of the stock system side: `/system_ext` 365 MB, `/vendor` 481 MB,
`/product` 602 MB, all ext4 via device-mapper (`system_a` = `dm-1`, root = `dm-5`).

**Plan consequence, and it needs measuring early.** `build-super.py` today assumes a 6 442 450 944-byte
super and a `qti_dynamic_partitions` group capped at 6 438 256 640 bytes, and it prints the headroom of
the A17 `system_a` + `product_a` + … inside it. On a 4 GiB super that headroom shrinks by ~2.0 GiB before
the virtual-A/B COW is even accounted for. **Size the BookedOS image set against 4 GiB before any
flashing is planned**: the options if it does not fit are a leaner image (more aggressive debloat, no
`--release` extras), leaving slot B deliberately small/empty, or a smaller system partition with the
vendor side kept stock — each a different `build-super.py` profile, not a config tweak.

`gsikit.PARTITIONS`, `TOTAL_BYTES`, `LOADER` and `build-super.py`'s `SUPER_SIZE`/`GROUP_CAP` all need the
per-device table from §9 of the plan — this device confirms that refactor is required, not optional.

---

## 5. The vendor's own e-ink stack (what to imitate, and how to reach it without root)

- System services: **`onyx_device_service` → `android.onyx.services.IOnyxDeviceService`** and
  **`oec_service` → `android.onyx.optimization.IOECService`** (both in the AIDL service list).
- The framework is Onyx-patched: `services.jar` carries `android/onyx/hardware/DeviceController`,
  `android/onyx/config/{DeviceConfig,OnyxSystemConfig,PMConfig}`, `android/onyx/OnyxPenStateUtil`, etc.
- `/system/lib64/libonyx_epd_listener.so` — small (`32 KB`); it is only an **event listener**
  (`EpdListener::readEpdEventLoop`, `onEpdEvent`, `android.onyx.optimization.EpdEventListener`) plus a
  `ColorUtils` helper (`red/green/blue/gray/white/toRed/…`). Not the update path; useful as a hook point
  for observing what the vendor does.
- The owner of the e-ink UI and the EPD control is `**com.onyx`** = `/system/priv-app/kcb-release/kcb-release.apk`
  (72 MB). Its dex carries `EpdController`, `EpdDeviceManager`, `EpdDevice`, `EpdMode`, `EpdTurbo`,
  `EpdcUpdateMode`, `EpdRenderColor`, `EpdPost`, `EpdParamsImpl`, and per-platform implementations
  `EpdSDM` (Qualcomm display-manager path — the one that matters here), `EpdImx` (NXP), `EpdRk` (Rockchip).
  Its UI includes `HwtconRefreshModeSelectedBinding` (a TCON refresh-mode picker) and
  `RefreshModeSelectedBinding`, `RefreshIntervalItemBinding`, `DialogClockStyleWithRefreshInt`.
- Quick-setting tiles in the stock UI (`sysui_qs_tiles`): `**eink**`, `**refresh_screen**`, `**usage_mode**` —
  the stock refresh controls, owned by `com.onyx`.
- The vendor app reads `/sys/class/ebc/version` (the same node `epdbridge` uses for Palma detection) and
  uses `/sys/class/backlight/{warm,white}/brightness` as its front-light abstraction.

Not yet extracted: the numeric waveform/mode values and the exact update structure the colour path uses.
Dex strings alone will not give them; `EpdSDM` almost certainly calls into a native lib and then the
kernel driver, so the numbers come from a rooted probe (§6) or from `strace`/`ftrace` on a vendor update.

---

## 6. What is still unknown, and the shortest path to each

| Unknown | Needs | Shortest path |
| --- | --- | --- |
| Which `waveform_mode` / `update_mode` / `flags` values the Color 7's driver accepts, and which of `dither`, `quant_bit`, `alt_buffer_data` it honours (F2 / gate **G1b**) | root — the *vocabulary* is settled (§10.3), the *accepted values* are not | Boot a rooted environment (bootloader is already unlocked) and run `tools/epdbridge/probe/epdprobe.c` against `/dev/ebc` over a 200×200 colour square, sweeping the values; the struct is already declared verbatim in `epdbridge.c:59-71` |
| Latency and ghosting of each colour mode | root + photography | Same probe, driven like `scripts/gsi/wave-matrix.sh`, 100 unpaced updates per mode |
| What the vendor app actually sends for "colour" vs "black and white" | root: `shell` writes to `oec_service` are refused (§10.4) | `strace -e ioctl` on the vendor's EPD service, or `ftrace` on the driver, while toggling the stock `refresh_screen`/`eink` tiles |
| `epdctask_status` semantics on this driver | root, idle vs busy observation | The Go 7's `stress-matrix.sh` treats `status 11` as a *stuck* controller; this unit showed `epdctask_status[0]` and `[11]` at rest at different moments — do **not** reuse that pass/fail rule until re-derived |
| super layout internals (group name, per-partition sizes, COW reserve) | root | `dmctl list-super-partitions` / `lpdump` in a rooted shell, or from the raw super GPT in the stock backup |
| EDL firehose loader, Sahara `hwid`/`pkhash` (installer model check), full stock backup | device in EDL 9008 | **destructive-ish, needs the owner's go-ahead** — see §7 |
| Front-light curve, night-mode behaviour, colour temperature range | no root needed | `cat`/watch `onyx_bl_br|ct` while moving the stock sliders (values 0-32 confirmed) |
| Whether a Go 7 also reports `/sys/class/ebc/version` | a Go 7 | Compare with a Go 7 unit; decides whether `device_profile_select`'s Palma heuristic (`ebc` class and no `sepdc`) needs a third branch on hardware, not just on the word |

---

## 7. Stock firmware: the restore path (checked 2026-12-02)

Onyx's update API answers for this model. `where=` is a JSON document, URL-encoded, and the whole thing must
be encoded as one parameter value — raw spaces and split `% 22` sequences are what break a hand-written one:

```sh
# readable form (the values come straight off the device, nothing is guessed)
where={"buildNumber":0,"buildType":"user","deviceMAC":"","lang":"en_US",
       "model":"GoColor7","submodel":"",
       "fingerprint":"Onyx/GoColor7/GoColor7:11/2026-05-19_23-44_4.2-rel_0519_c76f35ce8/9661:user/release-keys"}

# build it properly rather than by hand
W=$(python3 -c 'import json,urllib.parse,sys; print(urllib.parse.quote(json.dumps(json.loads(sys.argv[1]),separators=(",",":")),safe=""))' \
  '{"buildNumber":0,"buildType":"user","deviceMAC":"","lang":"en_US","model":"GoColor7","submodel":"","fingerprint":"Onyx/GoColor7/GoColor7:11/2026-05-19_23-44_4.2-rel_0519_c76f35ce8/9661:user/release-keys"}')
curl -sS "http://data.onyx-international.cn/api/firmware/update?where=$W"
```

`buildNumber: 0` means "whatever is current", and the server answers with the record for the newest build.
Both a bare `fingerprint` product id (`Onyx/GoColor7/GoColor7`) and the full vendor fingerprint return the
same record, so the field is not being matched strictly — only `model` matters. Tested response, kept at
`downloads/survey/GoColor7/firmware.json`:

| Field | Value |
| --- | --- |
| `model` / `submodel` / `brand` | `GoColor7` / "" / `Onyx` |
| `buildNumber` / `buildDisplayId` | **9661** / `2026-05-19_23-44_4.2-rel_0519_c76f35ce8` |
| `fingerprint` | `Onyx/GoColor7/GoColor7:11/…4.2-rel_0519_c76f35ce8/9661:user/release-keys` |
| `md5` | `69b22e3124779043a53495891b33020d` |
| `size` | **1 824 770 930 B (1.70 GiB)** |
| `downloadUrlList` | `http://firmware-us.boox.com/69b22e3124779043a53495891b33020d/update.upx` (**encrypted**, see below) |
| `fwType` / `force` / `wipeData` / `lockBootloader` | `release` / false / **false** / **false** |

The unit on the desk is already on 9661, i.e. current. Verified the object is served: `HTTP/200`,
`Content-Length: 1824770930`, `Accept-Ranges: bytes` (so a download can be resumed).

```sh
mkdir -p downloads/goc7 && cd downloads/goc7
curl -sS -C - -o update.upx http://firmware-us.boox.com/69b22e3124779043a53495891b33020d/update.upx
echo "69b22e3124779043a53495891b33020d  update.upx" | md5 -c   # must say OK
```

**Measured, after downloading all 1.70 GiB: the package is encrypted and yields nothing directly.** md5
verified against the API (`69b22e3124779043a53495891b33020d`, 1 824 770 930 B), then analysed
(`downloads/goc7/update.upx`): 8.0000 bits/byte, header `7f5614a4…` with no container magic, a whole-file scan
finding **no `CrAU` (`payload.bin`), no zip entry, no zip EOCD, no `ANDROID!` boot image**, and **zero**
printable runs of 24 bytes or more in the first 20 MB. It is not a wrapped or header-offset OTA; it is encrypted
end to end. `update.upx` is referenced in `com.onyx`'s dex, so the device's own software can open it, but the
key is not a string in the APK. **Do not plan a restore around this file.**

Three consequences worth having in writing:

1. **The EDL backup is not the only restore path after all — see §9.** `Hagb/decryptBooxUpdateUpx` opens this
   model, and stock `boot`/`dtbo`/`vbmeta` for build 9661 are now on disk and verified against the running
   kernel. An EDL backup is still wanted (it covers `super` and the rest byte-exactly, and it is what
   `backup.py` exists for), but it no longer gates a boot-image experiment. Host side is prepared: `downloads/edl/.venv/bin/edl` (bkerler/edl, deps importing cleanly),
   brew `libusb-1.0` present, `fastboot` present, and `pyusb` confirmed able to enumerate this Mac's USB while
   the unit is attached in adb mode. What is still missing is the **firehose programmer**, which is not in an
   A/B OTA at all: `bookedos-installer/bookedos.py:72-76` shows the Go 7's is fetched from B. Kerler's public
   loader collection, and those files are named `<hwid>_<pkhash>_fhprg.bin` — so the Color 7's own Sahara
   `hwid`/`pkhash` (one short 9008 visit, no loader needed) is what selects it. The 883-file index is cached at
   `downloads/edl/loaders_index.txt`; the Go 7's pkhash `bdaf51b59ba21d8a` also appears under `meizu/`, so
   cross-vendor reuse of a signing key is normal and an SM6225 hit is plausible.
2. **No downgrade.** Onyx's own release note for 4.2 says "Once upgraded to this version, it can't be
   downgraded anymore" — anti-rollback is in play, so the restore plan is *restore the same build*, never an
   older one. Do not flash a stock image pulled from an earlier release.
3. **Colour refresh modes have names we can now use.** The same note advertises "Image Smoothing … only
   available under **HD** or **Regal** refresh mode" and "Optimized the color performance under **Speed**
   refresh mode". That is the vendor's colour mode vocabulary (`Normal` / `Speed` / `HD` / `Regal`) for the
   `DeviceProfile` mode table — and it confirms the colour behaviour differs per mode, which is precisely what
   gate G1b has to measure rather than assume.

## 9. The stock package, decrypted: the panel identified without touching the device

<https://github.com/Hagb/decryptBooxUpdateUpx> handles this model — `BooxKeys.csv` has a `GoColor7` row (and
`Go7`, and `GoColor7_2`). The container is **AES-128-CFB, segment 128, 4 KiB blocks**, key and IV per model
straight out of that CSV; `update.upx` -> `update.zip` in 6 seconds:

```sh
# pycryptodome only; the edl venv already has it
venv/bin/python DeBooxUpx.py GoColor7 update.upx update.zip
unzip update.zip                       # -> payload.bin (A/B OTA)
payload-dumper-go -p boot,dtbo,vbmeta,vbmeta_system -o stock update.zip
```

The decrypted zip is an ordinary signed A/B OTA (`ota-type=AB`, `pre-device=GoColor7`,
`post-build-incremental=9661`, security patch 2025-03-01) carrying:
`abl 160 kB, boot 101 MB, dtbo 8.4 MB, modem 36 MB, product 627 MB, recovery 101 MB, system 2.4 GB,
system_ext 381 MB, vbmeta 8.2 kB, vbmeta_system 4.1 kB, vendor 502 MB, xbl 3.2 MB`.

Extracted to `downloads/goc7/stock/`, hashes in `downloads/goc7/SHA256SUMS`:

| Image | Bytes | sha256 |
| --- | --- | --- |
| `boot.img` | **100 663 296** — exactly `boot_a` (`p11`) | `8eabd804e9a893bd…50cbc8e8` |
| `dtbo.img` | 8 388 608 | `352457d0f1a95177…3e0323f4` |
| `vbmeta.img` | 8 192 | `8e5adce9ba4c3426…c4c90c56` |
| `vbmeta_system.img` | 4 096 | `ba02d84739e8b034…0a4907be` |

**Proof these are *this* build's images:** `boot.img` is `ANDROID!` header v2, page size 4096, and its gzip'd
kernel banner reads `Linux version 4.19.157-perf-g9166c6b52b21-dirty (onyx@onyxUbuntu) (clang 10.0.7 …)` —
identical to `uname -a` on the unit. So a restore of the boot chain is now a plain two-command operation and
**rooting this device is no longer a one-way door**:

```sh
fastboot flash boot_a stock/boot.img && fastboot flash boot_b stock/boot.img   # undo a patched boot
fastboot --disable-verity --disable-verification flash vbmeta stock/vbmeta.img  # restore verification
```

### 9.1 Panel, from `dtbo.img` (`overlay.dts`, fragment@1)

The panel is named outright — no probing required:

```text
eink_timings: eink-timings {
    panel_name = "ED070KC3";        /* E Ink 7" Kaleido 3 colour panel */
    xres = <1264>;  yres = <1680>;  density = <200>;  frame_rate = <90>;
    left_margin = <10>;  right_margin = <34>;  upper_margin = <4>;  lower_margin = <14>;
    hsync_len = <15>;  vsync_len = <1>;  sdclk-frequency = <40000000>;  /* 40 MHz */
    kernel_init_mode_disable = <1>;
};
```

htotal 1323, vtotal 1699, pixel clock 40 MHz -> **one full panel frame is ~56.2 ms** (17.8 fps equivalent).
That is the number the refresh engine's timing model must be rebuilt on; the Go 7's measured 11.25 ms/frame is
not this panel's number and must not be carried over.

The panel node (`dsi_epdc_cmd`, and `qcom,dsi-default-panel = <&dsi_epdc_cmd>`) says:

- **DSI command mode**, controller 0 / phy 0 / virtual channel 0, `qcom,mdss-dsi-panel-physical-type = "eink"`,
  panel name `"onyx cmd mode dsi epdc panel"` (a `…_video` variant also exists but is not the default).
- **`qcom,mdss-dsi-bpp = 24`** with `color-order = "rgb_swap_grb"` — the link carries RGB888, i.e. colour pixels
  are pushed to the panel, unlike a mono panel's 8 bpp. This is the concrete difference the daemon must handle.
- `wr-mem-start = 0x2c`, `wr-mem-continue = 0x3c`, TE on (`te-pin-select`, `te-dcs-command`, `te-check-enable`),
  `ulps-enabled`, reset/TE GPIOs `&tlmm 0x52` / `0x51`.
- Front light is **`bl_ctrl_dcs`** with `bl-min-level 1`, `bl-max-level 255` — DCS-controlled, while the sysfs
  pair `onyx_bl_br` / `onyx_bl_ct` we read exposes 0-32; so those nodes are Onyx's abstraction over DCS writes
  and their 0-32 scale is *not* the panel's 0-255 scale.
- `mxo1300_gpios` and `mxo1300_gpios_prog` pinctrl nodes confirm the **Moxion MXO1300** bridge on the panel flex
  (matching `/sys/class/ebc/version` = `mxo1300-0x1e81978`).

### 9.2 Driver, from the kernel (`kernel-9661`, 60.5 MB decompressed)

Device-tree compatibles present: **`onyx,sepdc`**, **`onyx,sepdc_mfd`**, **`onyx,mxo`**. Panel driver tables
**`mxo_mxo1300_nvc`** and **`mxo_mxo4300_nvc`** (so the same driver carries a newer MXO4300 panel too),
`mxo_probe`, and `ONYX_EBC_DRIVER_VERSION_2.00` with operations `GET_EBC_BUFFER`, `SET_EBC_SEND_BUFFER`,
`GET_EBC_BUFFER_INFO`, `GET_EBC_DRIVER_SN`, `SET_EBC_UPDATE_SCHEME`, `SET_EBC_CAPTURE_START/ALL_START`.
Waveform machinery is explicit: `waveform_desc … lut_map[%x][%x][%x][%x] desc_num[%d] producer[%s]`,
`lut[%d] marker[%d] waveform[%d] update[%d] frame_cur[%d] frame_total[%d]`, `dump_waveform_list`,
`waveform_release_list` / `waveform_free_list` / `activity` / `work` queues — i.e. **a LUT-indexed waveform
list with four lut_map slots, queued per update**, which is exactly the layer a colour probe has to address.

**Net effect on the plan.** F2 (can colour be driven correctly outside the vendor stack) now has real evidence
to work from — panel part number, 24 bpp command-mode link, frame timing, controller family, and the shape of
the kernel's waveform/LUT queue — instead of guesswork. Driving `/dev/ebc` still needs root, but the *safety*
question that was blocking that root is answered.

## 10. The vendor's colour and refresh API, mapped without root (2026-12-02)

The unit came back from recovery clean, `adb` authorised, `uid=2000`. Everything in this section was read
with the bootloader untouched — no flashing, no AVB change, no persistent write.

### 10.1 Two binder services, both visible and callable from `shell`

```
126  oec_service         [android.onyx.optimization.IOECService]     # "EAC": per-app e-ink/colour config
128  onyx_device_service [android.onyx.services.IOnyxDeviceService]  # front light, VCOM, pen, system props
```

`framework.jar` carries the whole Onyx client surface (`android/onyx/**`, 1080 classes decompiled with
`jadx --no-res --no-debug-info`); `services.jar` only references it. The AIDL transaction codes were
recovered from `IOECService.java` / `IOnyxDeviceService.java` and are encoded in
`tools/epdbridge/probe/vendor-colour.py` (`./vendor-colour.py codes`). They belong to *this* vendor
generation (Android 11 / VNDK 30) and must not be assumed valid across a generation change.

`dumpsys oec_service` is readable and prints the vendor's entire per-app EAC database (168 app entries on
this unit) — archived to `downloads/survey/GoColor7/oec-dumpsys.txt`. Every field name in §10.3 was read
from there, not inferred.

### 10.2 The vendor's own device profile is a per-model JSON in `framework-res`

`android.onyx.config.ConfigLoader` resolves a config as raw resource **`<Build.MODEL>_<category>`** merged
over the base **`<category>`** (`loadObjectByPartialReplace`, `android/R$raw`; category names `eac`,
`config`, `light`, `systemui`, `refresh_mapping`). Pulled `framework-res.apk` and read the `GoColor7` set:

| raw resource | contents that matter |
| --- | --- |
| `gocolor7_eac.json` | `epdColorMode: 1`, `enableXMode: false`, `useRegalPlusMode: true`, `colorMode: "vivid"`, `saturationMinValue: 60`, `cfaSaturationDefault: 0`, `ditherThreshold: 128` |
| `gocolor7_light.json` | `useCTM: true`, `ctmTemperatureDefaultValue: 0`, `ctmBrightnessDefaultValue: 20` — matches the `onyx_bl_br`/`onyx_bl_ct` node pair in §5 |
| `gocolor7_systemui.json` | `activePenType: "optional"`, `hasSideButton: true`, `systemUIMode: 0` (reader layout) |
| `gocolor7_config.json` | `rotationOffset: 3`, `defaultLandscapeRotationReversed: true` — **check our framebuffer rotation and sleep-image orientation against this** |
| `eac.json` (base) | `colorModeSet` = `eac_color_type_1..3` → {gamma 30, saturation 0/50/30, brightness 0}, `bwScreenModeSet` (gamma 30/**80**/30, monoLevel 10), `dpiModeMap`, `allowUseRegalModePackage` |

`epdColorMode` is the vendor's canonical colour flag (`Constant.EpdColorMode`: `BW = 0`, `CFA = 1`).
Checked across all 13 `*_eac.json` in the same APK: it is `1` on exactly the colour models (`gocolor7`,
`noteair3c`, `notex3c`, `novaair3c`, `t10c`, `t10cplus`, `tab6c`) and absent (⇒ 0) on every mono one
(`go103`, `go103t`, `palma2`, `play5`, `notex3pro`, `tabultral2`). `DeviceController.isCfaDevice()` is just
`getEpdColorMode() == 1`. **That is the signal our `DeviceProfile` should key colour behaviour on** — and
the base-plus-per-model merge is a good precedent for how to shape ours.

`onyx_device_service` corroborates the pen finding: `supportActivePen` (code 47) returns **false**, while
`activePenType` says `"optional"` — the board can take a pen the SKU does not ship, which is why pen code
paths exist but are dead. Confirming §3: hide pen UI, do not leave switches.

### 10.3 The numeric vocabulary (what G1b now has to reproduce, not invent)

```
Constant.UPDATE_MODE_*   NORMAL = DEFAULT = 0   DU = 1   A2 = 2   REGAL = 3   X = 4   REGAL_PLUS = 5   UNKNOWN = -1
Constant.DEBOUNCER_UPDATE_MODE_MAP   {3→0, 5→0, 0→0}      # Regal / Regal+ debounced down to a normal update
EpdColorMode             BW = 0    CFA = 1
CFA_GRAY_SCALE_MODE      COLOR = 0 BW_ONLY = 1
ranges                   saturation 0..100   cfa brightness 0..5   contrast/gamma 0..100   ditherThreshold 128|180
refreshModeIndex         "refresh_mode_2" (2) / "refresh_mode_3" (46) / "refresh_mode_4" (122)   # per-app default
```

Live state read off the unit (`vendor-colour.py get`, all via `oec_service`; unchanged before and after):

| key | value | key | value |
| --- | --- | --- | --- |
| `color_mode` | `optimal` | `mono_level` | 10 |
| `color_config` | `{brightness:0, enable:false, gamma:0, monoLevel:0, saturation:0}` | `dither_threshold` | 128 |
| `bw_mode` | 0 (colour) | `global_contrast` | 30 |
| `cfa_saturation` | 0 | `anti_flicker` | 10 |
| `cfa_brightness` | 0 | `gc_interval` | 9 |
| `turbo` | 0 | `scrolling_refresh_mode` | 2 (= A2) |
| `user_mode` | 0 | `animation_duration` | 59 |
| `enhance` | 1 | `app_scope_refresh_mode` | 0 |

Note the split vocabulary: **colour set** (`optimal` / `vivid` / `custom`, `Constant.COLOR_SET_*`) is a
different axis from **refresh mode** (`UPDATE_MODE_*`). The release notes' `Normal`/`Speed`/`HD`/`Regal` are
the refresh axis; our UI needs both, named as the vendor names them.

`gocolor7_eac.json` disables X (`enableXMode: false`) and enables Regal+ (`useRegalPlusMode: true`), so the
mode set for this panel is Normal / DU / A2 / Regal / Regal+, **not** X. Combined with ED070KC3's ~56.2
ms/frame (§9.1) that is the shape of the timing model gate G1b must build — the Go 7's 11.25 ms/frame and
its mono DU/A2 assumptions do not transfer.

### 10.4 What `shell` may not do: the writes are silently refused

Every setter answers as if it worked and then does nothing. Measured on the unit:

| call | reply | getter after |
| --- | --- | --- |
| `setColorMode("vivid")` (61) | void, no exception | `getColorMode()` → still `optimal` |
| `setColorMode("eac_color_type_2")` (61, a key that does exist in `colorModeSet`) | void, no exception | still `optimal` |
| `setCFAColorSaturation(55, persist=true)` (35) | `Parcel(NULL)` | `getCFAColorSaturation()` → 0 |
| `setColorConfig("custom", {enable:true, saturation:50})` (59) | void | `getColorConfig()` → `enable:false, saturation:0` |
| `setBwMode(1)` (51, BW-only — very visible if it worked) | `Parcel(NULL)` | `getBwMode()` → 0 |

No `SecurityException` crosses the binder: the service (Onyx's `com.onyx` stack) ignores callers outside its
own trust set rather than refusing loudly. Reads are open, writes are not. **Net: from `shell` the vendor API
is a read-only model of the colour path — enough to learn the vocabulary and the ranges, not enough to
measure panel behaviour.** A real sweep needs either the stock Settings UI (driving it with `input` works and
stays reversible) or root.

**One measurement deliberately withdrawn.** The sweep captured the screen under `optimal`, `vivid` and
`custom` and got byte-identical frames (grid hash `3094815143` three times, then `2322981401` three times).
That is *not* evidence about where the colour transform sits, because the writes above were no-ops — the
screen was never actually asked to change. It must be redone after a write that demonstrably takes effect, so
do not carry the earlier conclusion forward.

### 10.5 Tool

`tools/epdbridge/probe/vendor-colour.py` — `get` / `sweep` / `mode` / `sat` / `restore` / `codes`. It
snapshots state to `state.json` before writing and restores it afterwards, decodes PNG screenshots itself
(stdlib only, filter-aware), and hashes the sampled grid so a moving screen cannot masquerade as a colour
change. Two host-side gotchas now encoded in it: this build's `service call` takes **space-separated** typed
arguments (`s16 STR`, `i32 N`, not `s16:STR`), and bare `screencap` emits a raw width/height-framed RGBA
dump — `-p` is required for PNG.

### 10.6 What this changes for the port

1. The colour **parameter model** is settled without root: names, ranges, defaults, per-app scoping, and
   which modes this panel is allowed to use.
2. The colour **implementation** still has to come from `/dev/ebc`: `epdbridge` is a native daemon facing a
   gated Java-side service, and BookedOS replaces the vendor's composition path anyway. The kernel
   reverse-engineering of §9.2 is now the critical path for G1b.
3. `rotationOffset: 3` is a new, cheap correctness item to verify early — our sleep image and any raw
   framebuffer write must match the vendor's rotation assumption.
4. Colour-state parity becomes testable: after flashing BookedOS, the `oec_service` getters are a legitimate
   assertion surface for "did we preserve the vendor's behaviour".

## 11. Decisions the owner has to make before the next step

1. **Root path.** The bootloader is already unlocked, so a dev `boot`/`vbmeta` pair gets root without an
   unlock wipe. Still: flashing boot/vbmeta on the owner's daily unit is their call, and a full stock
   backup (via EDL) first is the only sane order. Backup needs the device in EDL 9008 and ~10 GB free.
2. **Order of the two probes.** Either
   (a) *zero-risk*: a small unprivileged app driving the vendor `IOnyxDeviceService` / Onyx EPD SDK to
   answer "what colour modes exist and how fast do they measure" — no flashing, no wipe, but it measures
   the vendor's path, not ours; or
   (b) *decisive*: stock backup → rooted dev environment → `epdprobe` against `/dev/ebc` — answers F2
   outright. Recommended order is (a) then (b), since (a) also yields the mode vocabulary the UI needs.
3. **Is this unit the reference device** for the port (the Go 7's "one device everything is measured on")?
   If so it must keep a working stock image, which means the backup before any experiment.

## 12. `/dev/ebc` read out of the kernel, with no device (2026-12-02)

This is gate **G1b** done offline: the command numbers, the update struct size and the
accepted mode values, taken from `downloads/goc7/kernel-9661` alone. Tools:
`tools/epdbridge/probe/kimage.py` (string→reference→disasm over a raw ARM64 `Image`),
`ioctlmap.py` (annotates a dispatcher with the strings each arm references),
`ebcdisp.py`.

**Kernel identity.** Banner `Linux version 4.19.157-perf-g9166c6b52b21-dirty`, built with
**clang 10.0.7** and ThinLTO (cross-TU inlining is visible in the output). Raw ARM64
`Image`: `text_offset 0x80000`, `image_size 0x3b2b000`, no `IKCONFIG`, no usable symbol
table. Consistent with the survey's `ro.kernel.version = 4.19`; the running `uname -r` is
not in the surviving artifacts and should be re-read once (cheap, and it proves this
kernel is the one in use).

**Addressing model, and two tools bugs that hid it.** `VA == file offset + K` with `K`
page-aligned, so `adrp`+`add` pairs resolve with *file-relative* arithmetic and the base
need never be known. It looked for a while as though **no** code referenced the driver's
strings; that was two bugs in my matcher, not a property of the kernel — (a) `adrp_refs`
compared page *addresses* against a set of page *numbers*, and (b) the matcher required
the `add`'s destination register to equal the `adrp`'s, which fails for the common
`adrp x8, p ; add x0, x8, #off`. Both fixed; a "zero references" result on a
position-independent image should be treated as a tool failure until reproduced by hand.
Corollary, also learned the hard way: **static `file_operations` are not recoverable this
way** — absolute pointers are relocation-relative and `.bss` is not in the file, so
anchoring on `.unlocked_ioctl` is a dead end. Anchor on strings instead.

**The driver.** Onyx's own `ONYXEPDC_FB $Revision: 2.0 $` / `ONYX_EBC_DRIVER_VERSION_2.00`.
Its code is the contiguous region **0x520000–0x586000** (established by reference density:
482/344/321/314/309 references per 64 KB block, against ≤49 everywhere else). Waveform
machinery is `waveform_desc` + `lut_map[%x][%x][%x][%x]` + `dump_waveform_list` +
`waveform_release_list`/`waveform_free_list` + `epdc_waveform_buf_release_and_clean`, with
temperature compensation (`set temp[%d] temp_index[%d]`, `onyx_epdc_set_temp`).

*Correction to §3 step 6 of `HANDOFF-gocolor7.md`:* `epd_lut_map_idx` and
`epd_lut_map_waveform` **do not exist** in this kernel (`grep -c` = 0). Those names were
recalled, not read. The real identifiers are the ones above.

**`ebc_ioctl` = 0x57161c.** Signature is the 4.19 form `(struct file *f, unsigned cmd,
unsigned long arg)` — `w1`→`w21` is cmd, `x2`→`x20` is arg, `file->private_data` at
`[x0, #0xc8]`. Dispatch is a jump table, not a compare chain:

```
0x571664  mov  w9, #-0x7002
0x571668  add  w9, w21, w9        ; idx = cmd - 0x7002
0x57166c  cmp  w9, #0x27
0x571670  b.hi 0x5745f0           ; outside 0x7002..0x7029 -> reject
0x571674  adrp x10, #0x1643000 ; add x10, x10, #0x9ec   ; u16 offsets, 40 entries
0x571688  br   x11
```

So the **`_IO(0x70, n)` numbering our daemon already uses is intact on the Color 7**, and
the accepted set is exactly the range whose table entries are not the reject arm:

| accepted | rejected in-range |
|---|---|
| `0x7002` `0x7006` `0x7008` `0x7009` `0x700a` `0x700b` `0x700c` `0x700e` `0x701d` `0x701f` `0x7021` `0x7024`–`0x7029` | everything else in `0x7002..0x7029` |

`0x700c` (**our `CMD_UPDATE`**) and `0x7006` (**our `CMD_SCHEME`**) are both there.
`0x7002` reads the driver serial (`GET_EBC_DRIVER_SN`, a 30-byte copy).

**Every accepted command, its arm, and what it touches** (`u16` table at `0x16439ec`,
relative to `adr x11, #0x57174c`; the reject arm is `0x5746b0`, which is where the other 23
in-range numbers go). Each entry point lands inside an inlined `access_ok()`, so the
*body* is reached by the first unconditional branch:

| cmd | entry | body | shape |
|---|---|---|---|
| `0x7002` | `0x5726f0` | — | 30-byte serial copy (`GET_EBC_DRIVER_SN`) |
| `0x7006` | `0x57174c` | `0x572b50` | `get_user`; nearest diagnostic `SET_EBC_UPDATE_SCHEME` (inferred, not proven unique) |
| `0x7008` | `0x571930` | `0x572c20` | `put_user(1)` — getter |
| `0x7009` | `0x5719b0` | `0x572c90` | SEND_UPDATE family |
| `0x700a` | `0x571a30` | `0x572840` | SEND_UPDATE: `copy_from_user(0x28)`, prints marker/flags |
| `0x700b` | `0x572770` | — | — |
| `0x700c` | `0x571ab0` | `0x572840` | SEND_UPDATE, joins `0x700a` after the copy |
| `0x700e` | `0x571b88` | — | — |
| `0x701d` `0x7021` `0x7024`–`0x7027` `0x7029` | `0x571c08` … `0x571fe8` | `0x572d60` … `0x5730b0` | scalar `get_user` **setters** |
| `0x701f` `0x7028` | `0x571c54` `0x571f64` | `0x572dc8` `0x573040` | scalar `put_user` **getters** |

The scalars write TCON parameters — the register names reachable from these arms are
`CMD_TCON_CONTRAST`, `CMD_TCON_DISPLAY_MODE`, `CMD_TCON_A2_FRAME_NUM`,
`CMD_TCON_A2_THRESHOLD_WHITE`, `CMD_TCON_A2_THRESHOLD_BLACK`, `CMD_TCON_DEBOUNCE_PARM`,
`CMD_TCON_AUTO_MODE_CTRL`, `CMD_TCON_GC_FULL_MODE` — which is the same vocabulary the
vendor app exposes through `oec_service` (§10). Naming saturates here: individual scalar
commands cannot be tied to a *unique* name offline, because the diagnostic `pr_info`s sit on
conditional paths shared by several arms and the strings are `[%s]`-formatted at runtime.
Per §15 the mode/waveform index is table-driven anyway, so the precise scalar names are not
needed for the port; what is needed is permission to touch `/dev/ebc` at all.

**The update struct is 40 bytes, not 72.** Five entry points — `0x7006`, `0x7008`,
`0x7009`, `0x700a`, `0x700c` — share one implementation which does
`copy_from_user(buf, arg, 0x28)` and prints
`SET_EBC_SEND_UPDATE -- update_marker[%d] flags[0x%x]`. With the buffer at `sp+0x10`, the
fields the driver actually touches are:

| struct off | loaded as | how |
|---|---|---|
| `0x10` | `w9` (`ldp` at 0x571a94) | gated, see below |
| `0x14` | `w8` (`ldp` at 0x571a94) | `cmp #1` |
| `0x18` | update_marker | printed |
| `0x20` | flags | `tbnz` bits **16, 17, 18** (`0x10000`, `0x20000`, `0x40000`) |
| `0x24` | dither | |

Two consequences for `tools/epdbridge/cleanbuild/epdbridge.c:59-71`, which declares a
72-byte `struct ebc_update` ending in `quant_bit` + `alt_buffer_data`:

1. The Color 7 driver **never reads `quant_bit` or `alt_buffer_data`** — it copies 40
   bytes. Passing the long struct is harmless, but `EPDC_FLAG_USE_ALT_BUFFER` (0x100) and
   any quant-bit trick are dead on this panel and must not be part of a colour design.
2. Our `UPD_FLAG_DRIVE 0x10000` is confirmed real: bit 16 is tested on this path (along
   with two Onyx bits above the NXP set, `0x20000` and `0x40000`).

**Accepted values of the mode field (`+0x10`).** Straight after the copy:

```
if (B == 1 && A == 2)  -> 0x572958
if (A >  3)            -> 0x572830:  A == 4 -> 0x572a1c ; A == 0xff -> ok ; else reject
if (A == 1)            -> 0x5729ec
if (A == 2)            -> 0x572840
else                   -> reject (0x5745f0)
```

so **`A ∈ {1, 2, 4, 0xff}` is accepted and `A == 0`, `A == 3` are rejected** — with `0xff`
a deliberate sentinel with its own path. Each arm inlines `lfe5u_ctrl_send_cmd()` and names
`CMD_TCON_GC_FULL_MODE`, i.e. the value is forwarded to the **LFE5U TCON bridge as a mode
command**, not merely used as a LUT index.

What that does *not* settle: whether `+0x10` is the same enum as the framework's
`UPDATE_MODE_*` (§10.3: normal 0, DU 1, A2 2, REGAL 3, X 4, REGAL+ 5).

> **Superseded by §15.** The value is an index into a per-panel mapping table that the driver
> builds from `eink_waveform.wbf`, so `{1, 2, 4, 0xff}` is the shape of this one code path and
> must not be recorded as the panel's mode set.

**Also found:** a second, folded dispatcher in the same region — `cmd ∈ [0x7202, 0x7212]`
(18-entry table at `0x1643a3c`) plus `0x7301`, `0x7302`, `0x7310`, `0x7311`. Its device
identity is not established. A third cluster with `0x7006`–`0x7010` at `0x99bde0` turned
out **not** to be the EBC driver at all (wrong region by the density test) — a reminder to
place code by string-reference density before naming a function.

**Still unknown:** how a LUT index maps to panel data, the `temp_index` table, what the
five SEND_UPDATE entry points differ by, and every measurement of actual panel behaviour.

## 13. Colour lives in firmware files, not in the driver (2026-12-03)

The most consequential finding of the kernel pass, and it changes what G1b has to be.

**The driver loads the waveforms at runtime.** `onyx_epdc_init_wavefw` /
`onyx_epdc_fb_fw_handler` build a directory with the template **`/%s/waveform/`** and
`request_firmware_nowait` a file whose default name is **`eink_waveform.wbf`**
(`%s(): Error! Can't find any waveform file!`, `Vendor Can't find firmware. Trying fallback
fw [%s]!`). A rodata filename table at **0x3334148** lists the whole set, relative to the
firmware search path:

```
waveform/eink_waveform.wbf                 # the display waveforms
mxo/mxo1300_nvcm_81.ied   mxo/mxo1300_nvcm_82.ied   mxo/mxo1300_nvcm_83.ied
mxo/mxo4300_nvcm_81.ied   mxo/mxo4300_nvcm_82.ied
lfcpnx/lfcpnx100_tcon_fw_{91,92,94,97,98,99,a7}.bin
```

The `.wbf` is a parsed container, not a blob: the parser reports `fpl_material_version`,
`waveform_mode_version[0x10]`, `WFM_REV[0x16]`, `frame_rate`, `waveform_lookup_table_fmt`,
`waveform_mode_table_address`, `mode_num`, `temp_num`, and refuses unknown
`waveform_file_format`. So it holds a **mode × temperature table of waveforms** — matching
`lut_map[%x][%x][%x][%x]` and `set temp[%d] temp_index[%d]` in §12.

**What the hardware actually is**, from `overlay.dts` + the table above: the panel is not
driven by a conventional EPD controller but by an **Onyx FPGA bridge** — `mxo1300@40`,
`compatible = "onyx,mxo"`, on I2C at 0x40, with `program_enable_gpio`/`program_init_gpio`/
`fpga_12v_core_en_gpio` (i.e. the FPGA is programmed at boot from the `.ied` bitstream) —
feeding a TCON whose firmware is the `lfcpnx100` set (Lattice LFCPNX100; the older `lfe5u_*`
symbols in §12 are the same driver's support for the smaller LFE5U family). Panel power is
a **MAX17135** (`max17135@48`, VCOM regulator, `Unable to get VCOM regulator`).

Corollaries, all of them narrowing the design:

1. **Colour is generated inside the FPGA/TCON from the waveform file.** No amount of
   userscript cleverness reproduces that physics; what a third-party update can choose is
   the *waveform/mode index and the pixel encoding*, not the waveform itself.
2. Therefore **any image we flash must carry those firmware files** at the same paths, or
   the panel simply has no waveforms. They are ordinary files in the vendor firmware
   directory — a read-only `adb pull` gets them, no root, no unlock.
3. `onyx_waveform_mode_swap_regal_and_regal_plus` and
   `onyx_waveform_mode_transform_init` explain §12's odd accepted set `{1,2,4,0xff}`: the
   driver rewrites mode numbers at load, so the *runtime* enum is not the framework enum.
   This is now the leading explanation of the 3-rejected/4-accepted result — still to be
   confirmed by reading the transform, not by guessing.

**Why the files were not obtained offline.** `payload.bin` is `Stored` in the zip, so its
bytes are directly addressable, but its partition blobs are **compressed per install
operation**: a 1.7 GB scan found 0 occurrences of `waveform` and no ext4/erofs superblock
(the 7 "ext4" hits were random data with garbage volume names). Reaching `vendor` means
re-running the 16-minute payload dump, then `simg2img` and an ext4 reader — **none of which
exist on this host** (no `7z`, no `debugfs`, no `unsparse`). The 115 apparent `.wbf` hits
are noise in compressed data. Cheapest correct route by a wide margin: read-only
`adb pull` of the three directories on the stock unit.

## 14. Where G1b stands

Settled from the kernel alone (§12, §13): command space and accepted set; 40-byte update
struct and which fields are live; flags bits actually tested; mode field accepted values;
driver identity; waveform storage format and file paths; the true display chain.

Done since that paragraph was written: the mode transform is read (§15) and the numbering
hazard it exposes is documented (§16).  **And the two items below that were written as
"needs the device" are now closed offline (§20)** — the `.wbf` was world-readable in
`/system/waveform/`, and the mode map is statically initialised `.data`, which a raw
`Image` carries verbatim.  What is left genuinely needs eyes on glass.

Still open, in the order that will pay:

1. ~~the `.wbf`~~ **closed offline, §20**: layout proven by exact tiling, 9 waveform slots
   × 14 temperatures, and the mode map resolved to descriptor row 17 — no root was needed;
2. the `w4` TCON sub-mode argument (5 vs 6 on the accepted paths, §16) — if colour mode is
   selected there rather than by LUT index, a probe must set it;
3. the *effect* of a mode on the panel — cannot be inferred from code, must be looked at, and
   cannot be looked at through `screencap` (§3 rule 6);
4. independently of all of the above, the §16 whitelist can be written and host-tested now.

## 15. The mode enum is a table read out of the waveform file (2026-12-03)

Resolves the loose end in §12 ("is `+0x10` the framework `UPDATE_MODE_*` enum?") with
something better than a yes/no: the driver never uses a mode number directly.

`get_waveform_mode_index` (**0x5514e8**) is the whole story:

```
x2 = [0x37ea000 + 0x89c]            ; selected transform-table row, or 0x7fffffff
if (row unset)  pr_err(...); return -1
if (mode > 0x10) return -1
entry = 0x37ea000 + 0x2f8 + row * 0x4c      ; 76-byte descriptors, 19 of them
return (mode == 0xe) ? mode : entry->map[mode]     ; map[] at +0x8, int32 per mode 0..16
```

So the number that arrives over `/dev/ebc` is an **index into a per-panel mapping table**,
and the row of that table is chosen by a driver global that is filled in while parsing the
`.wbf`.

> **Corrected 2026-12-04.** This section went on to say the table was "zero-filled in the
> `Image` and only populated at boot from the firmware file, which is exactly why it cannot
> be read offline".  That is wrong in its one load-bearing premise: a raw ARM64 `Image`
> omits `.bss`, but `.data` — statically initialised globals — is carried verbatim, and
> these 19 descriptors are statically initialised.  Only the *row selector* (`+0x89c`) is
> runtime state, and even that we do not have to read, because `get_glr16_mode_index`
> (**0x551600**) derives the row from a byte of the `.wbf` itself.  The mode list this
> section said required hardware is in `downloads/goc7/`; see §20.
>
> The lesson is worth keeping: "this value is computed at boot" is a claim about a
> symbol, and it needs to be checked against *how* it is initialised before it is used to
> send someone to a device.

`onyx_waveform_mode_swap_regal_and_regal_plus` (**0x5511f8**) then walks all 19 descriptors
by comparing `descriptor->field+0x00` against a runtime value and, on a match,
**swaps `map[5]` (+0x1c) with `map[16]` (+0x48)** of that descriptor before logging
`onyx_waveform_mode_swap_regal_and_regal_plus`. A third helper (0x551568) is
"is this mode one of `map[5]`, `map[6]`, `map[16]`" — the Regal family, treated specially
elsewhere.

Two corrections to §12 follow, and both matter for the probe:

* The accepted set **`{1, 2, 4, 0xff}` is the shape of one code path, not the panel's mode
  list.** Any mode `0..0x10` can be legal at runtime; whether it does anything is decided by
  `map[]`, which comes from `eink_waveform.wbf`. `0xff` is best read as "leave waveform
  alone", not as a mode. Do **not** encode `1/2/4/0xff` as the colour-capable set in a
  profile.
* Because the mapping is per-panel data, the *only* safe way to name modes is the framework
  enum (`UPDATE_MODE_normal 0 / DU 1 / A2 2 / REGAL 3 / X 4 / REGAL+ 5`, §10.3) passed
  through `get_waveform_mode_index` semantics — i.e. **hand the driver the framework number
  and let it map**, rather than pre-mapping in userspace. Our current daemon already passes
  framework numbers, which is the right choice; the §12 numbers should be treated as
  telemetry from one path, not as an ABI.

This closed decision **D3**'s evidence question — which refresh/colour modes are
*honestly offerable* is a property of the `.wbf` shipped with this build — and the answer
is now read out of that file rather than awaited from hardware: §20.

## 16. Waveform numbering: two enums that collide (2026-12-03)

Comparing the kernel's accepted values (§12) against what this repo's daemon already sends
found a live porting hazard. Worth reading before any Go 7 → Color 7 code transfer.

**What our daemon sends**, from `tools/epdbridge/cleanbuild/epdbridge.c` (measured on Go 7 /
Palma hardware, not guessed) — lines 207-227, 1767, plus literals:

| value | daemon name | meaning on our hardware |
|---|---|---|
| 1 | `WAVE_A2` "really DU" | DU |
| 2 | `WAVE_GC16` | GC16 |
| 3 | `WAVE_GC4` | |
| 4 | `WAVE_A2_REAL` | A2 |
| 5 | `WAVE_REGAL` | Regal |
| 6 | `WAVE_REAGL` / `WAVE_GLD16` | |
| 8 | `WAVE_DU4` (also a bare literal at line 8299) | |
| 9 | `WAVE_REAGL_PLUS` | |
| 11, 12 | `WAVE_GCC16`, `WAVE_DEEP_GC` | |
| 15 | bare literal, line 9332 | |
| 255 | `WAVE_AUTO` | |

**What the Color 7's SEND_UPDATE path branches on**: `0x10` ∈ **{1, 2, 4, 0xff}** — exactly
**DU, GC16, A2, AUTO**: the same three numbers that `epdbridge.c:135` records as *the only
ones ever seen working on the Palma's glass*, plus AUTO. `0` and `3` are explicitly rejected;
5, 6, 8, 9, 11, 12 and 15 take no path in that switch at all.

> Strictly: those other values branch to the function's shared epilogue at `0x5745f0`, which
> returns whatever `w8` holds — `-EFAULT` is set only on the sibling arm at `0x5745ec`. So the
> driver does not clearly hand back `-EINVAL`; treat "no path" as "unvalidated", which is
> worse than a clean refusal because a caller cannot tell.

**The collision.** The vendor's Java-level enum (§10.3, from `framework-res`) is
`UPDATE_MODE_normal 0, DU 1, A2 2, REGAL 3, X 4, REGAL_PLUS 5`. Numerically it overlaps our
kernel numbers but *means different things at the same integers*:

| int | our kernel-level meaning | vendor Java meaning |
|---|---|---|
| 2 | GC16 | A2 |
| 4 | A2 | X |
| 5 | Regal | Regal+ |
| 0 | (rejected by the driver) | "normal", the vendor default |

So any code that lifts a number from the vendor's settings layer and puts it in the ioctl's
`waveform_mode`, or the other way round, silently picks the wrong waveform rather than
failing. `get_waveform_mode_index` (§15) is the reconciling layer — which is exactly why the
driver must be given the framework number and left to map it.

**Two open points this raises, both cheap to settle once the `.wbf` is in hand:**

1. `gocolor7_eac.json` says `useRegalPlusMode: true`, yet Regal(5)/Regal+(9) have no path in
   the switch — consistent with Regal reaching the panel *through the transform table*
   (`onyx_waveform_mode_swap_regal_and_regal_plus` swaps `map[5]`↔`map[16]`) rather than
   through this fast path. Unproven.
2. All four accepted paths call `lfe5u_ctrl_send_cmd()` with a further argument that differs
   (`w4` = 5 on the `waveform 1` path, 6 on the `4`/`0xff` path) — a TCON-side mode number we
   have not interpreted. If colour modes turn out to be selected there rather than by LUT
   index, that changes what a probe must set.

**Consequence for the port, to apply before G1b:** the Color 7 profile must whitelist
`{1, 2, 4, 255}` at the ioctl boundary the way the Palma profile already does
(`epdbridge.c:173`) — that single existing check is a good template — and every Go 7 code path
that sends 5, 6, 8, 9, 11, 12 or 15 must be gated off or remapped, because the Color 7 driver
will not reject them cleanly.

## 17. The read-only session on the live unit (2026-12-03)

One USB session, **no writes of any kind** (owner authorisation: option 1, and standing ground
rule 1). Unit `ADB_SERIAL`, `model GoColor7`. This closed some gates and *falsified* one plan.

**Kernel provenance: confirmed.** `uname -r` = `4.19.157-perf-g9166c6b52b21-dirty` — byte-identical
to the kernel decoded out of the OTA (§12). Everything inferred from that `Image` applies to what
is running. The `9661` in our filename is the build number, also seen in
`ro.bootimage.build.fingerprint` = `Onyx/GoColor7/GoColor7:11/2026-05-19_23-44_4.2-rel_0519_c76f35ce8/9661`
(vendor/ODM on Android 11, `ro.build.*` on 12 — a split tree).

**The vendor's own kernel config came off the device.** `/proc/config.gz` is world-readable
(SHA-256 `c5250db0d4204c23213a8f240e2c900bb248d6a31ed351cd6e3a4ed619eac6fd`, 5722 lines) — this is
most of gate **G3**, which the plan had assumed would need the kernel source:

| config | value | why it matters |
|---|---|---|
| `CONFIG_FB_ONYX_SOFTWARE_EPDC` | `=y` | the software-EPDC family, as §12 implied |
| `CONFIG_ONYX_EPDC_TCON_TYPE_LCDIF` | `=y` | **`TCON_TYPE_EBC` is not set** — the EBC path in the binary is not the selected TCON |
| `CONFIG_ONYX_EPDC_DISPLAY_BUF_PIXEL_FORMAT_RGBA` | `=y` | GGGG not set: the display buffer is **RGBA**, so colour is carried as pixels, not as an index |
| `CONFIG_ONYX_EPDC_FIRMWARE_WAVEFORM_KERNEL` | `=y` | waveform-from-kernel-firmware build option (§13's file route) |
| `CONFIG_ONYX_EPDC_INIT_WAVE_FLASH` | not set | waveforms do not come from panel flash |
| `CONFIG_ONYX_EPDC_SEND_MODE_VIDEO`, `_SEGMENT`, `_PANEL_DATA_CTRL_END_SWAP` | `=y` | panel wiring details for any DT we author |
| `CONFIG_MODULES` | `=y` | and **`CONFIG_MODULE_SIG` is not set** → unsigned out-of-tree modules are acceptable input |
| `CONFIG_LOCALVERSION` | `"-perf"`, `AUTO=y` | explains the exact `uname` |

`CONFIG_EXTRA_FIRMWARE` names the whole firmware set from §13
(`waveform/eink_waveform.wbf`, `mxo/mxo1300_nvcm_{81,82,83}.ied`, `mxo/mxo4300_nvcm_{81,82}.ied`,
`lfcpnx/lfcpnx100_tcon_fw_{91,92,94,97,98,99,9e,a7}.bin`). That *looked* like a gift — extra
firmware is normally embedded as a cpio and would have meant we already had the waveforms. It is
not: `boot.img`'s kernel (gzip at `0x1000`, `kernel_size` `0x23136d7`, decompressed to
60,547,584 B — identical to our `kernel-9661`, so that file was never truncated; the
`image_size` header field is larger only because it counts BSS) contains **no cpio archive**
(`070701` appears 5 times in the Image and 0 times in `boot.img`; the single valid header is a
`dev/c` node), and the §13 filename table is a plain string list with names packed back-to-back
(`...waveform/eink_waveform.wbf\0\0\0\0\0\0mxo/mxo1...`), not cpio headers. So the config declares
the list but the **contents are not in the kernel**.

> **Corrected by §19.** This section went on to say they "live in `/vendor/firmware`", and everything
> downstream inherited that. **They do not.** `vendor.img` has no `waveform`, `mxo` or `lfcpnx`
> directory and no trace of those filenames; `eink_waveform.wbf` ships at **`/system/waveform/`** and
> has been extracted offline. The statement below about `/vendor/firmware` being unreadable is *true*
> but was pointed at the wrong directory — and it is what made root look unavoidable.

The `/vendor/firmware` denial, for the record: `/vendor/firmware` is unreadable to `shell` — not a mode
bit but SELinux, `ls` cannot even `stat` it (`d?????????`), label `u:object_r:vendor_file:s0`,
`getenforce` = `Enforcing`. Recorded as a dead end rather than retried with a workaround. **This did
not block the waveforms.**

**Live driver state that *was* readable** (all read-only; every write-only node left alone):

* `/sys/class/ebc/` — `chipid` = `0x43202b41`, `version` = **`mxo1300-0x1e81978`**, `verity` = 1,
  `verity_fw` = 1, `verity_repeat` = 0; `dump_reg` returns a masked `mxo reg  = *****`;
  `erase` and `force_update_fw` are `--w-------` and were not touched.
* `/sys/devices/platform/onyx_epdc_fb.0/waveform_version` = `onyx waveform sg`.
* `/sys/devices/virtual/sepdc/debug/` — `status` =
  `epdctask_status[0] wf_status[99] wftask_wf_status[99] wftask_status[0] wb_status[30] wb_wf_status[0] cb_state[99] epdc_active_luts[0x0][0x0][0x0][0x0] all_frames_completed[0] frame[3973:3973:3973]`,
  `update_err` = 0, `dump_list` = 1, `debug_level` = 0, `cut_frame_num` = 3, `update_disable` = 0,
  and `panel_init` / `panel_clean` / `panel_last` all `ok`. (A frame counter we can read from an
  unprivileged context is useful later: it is an *honest* check that an update reached the glass.)
* the `mxo` driver is bound at `i2c-2/2-0040`, exactly as `overlay.dts` said (§13).

**Node access — the decisive result for the plan:**

| node | mode | label | consequence |
|---|---|---|---|
| `/dev/ebc` | `crw------- root root` | `ebc_device` | **no unprivileged access, ever.** The vendor app cannot be doing the ioctl itself; it must go through a privileged service |
| `/dev/dri/card0` | `crw-rw-rw-` (0666) | `graphics_device` | DAC allows anyone; only SELinux is untested (see the toolchain note) |
| `/dev/onyx` | stat itself denied | — | not a route |
| fbdev | **absent** | — | no `/dev/graphics`, `/sys/class/graphics` empty → the stack is DRM (`card0-DSI-1`, `card0-DSI-2`, `sde-crtc-0/1`) |

Two things follow. First, **the architecture matches ours already**: `open_all()` in
`tools/epdbridge/cleanbuild/epdbridge.c:10103-10110` opens `/dev/ebc` *and* `/dev/dri/card0`
(plus `DRM_CLIENT_CAP_UNIVERSAL_PLANES`), so the Color 7 is not a rewrite — it is a new profile on
the same model. Second, because `/dev/ebc` is 0600 root, **an update path is only reachable from a
rooted context** — which is what the GSI already provides (decision **D1/D2** stand, and the
"app-side only" idea is dead).

**Panel geometry carries over.** `dumpsys display`: one mode, **1264 x 1680 @ 40 Hz**, density 300
(300.052 x 300.507 dpi), `colorMode 0` with `supportedColorModes [0]` (NATIVE only — no colour-mode
negotiation at the DRM/HWC level), no HDR, `port=129`, `manufacturerPnpId=QCM`. Identical resolution
and density to the Go 7 profile, so `SCREEN_W/SCREEN_H` and the layout work transfer unchanged.

**The vendor's real colour/refresh knobs are per-app JSON in `oec_service`.**
`dumpsys oec_service` emits 42 `EACAppConfig` blobs (saved). Aggregated across all of them:

| field | observed | reading |
|---|---|---|
| `refreshModeIndex` | `refresh_mode_4` ×32, `refresh_mode_3` ×10 | the vendor's own mode names — and **not** the numbers in §12/§16 |
| `updateMode` | `0` ×40, `2` ×2 | |
| `supportRegal` | **`false` ×42** | independent corroboration of §16: no Regal path on this panel |
| `bwMode` | `0` ×42 | B&W mode is a *per-app* override, not global |
| `cfaColorBrightness` / `cfaColorSaturation` / `cfaColorSaturationMin` | 0 / {0, 50} / 60 | **CFA = colour filter array**: a Kaleido-type panel whose colour is tuned per app |
| `ditherThreshold` | 128 ×37, 180 ×5 | |
| `monoLevel` 10, `contrast` 30, `gcInterval` 20, `antiFlicker` 10, `turbo` 0, `colorMode` `vivid` | constant | |
| `supportEAC` | `true` for the reading/browser apps | EAC (text enhancement) is opted in per app |

So "colour mode" on this machine is not one ioctl: it is (`waveform mode` × `CFA colour tuning` ×
`per-app policy`). Any BookEDoS shim has to cooperate with `oec_service` rather than write over it.

**Toolchain loss — why the DRM question is still open.** `tools/epdbridge/probe/epdprobe.c` and its
`BUILD.md` are gone from disk (never committed, not recoverable), and the Android NDK that built it
(`~/Library/Android/ndk/25.2.9519653`) is no longer on this machine — both existed earlier in this
session. So no new on-device binary could be compiled: whether `shell`'s SELinux domain may
`ioctl` the world-writable `/dev/dri/card0`, and whether the Onyx controls appear as DRM object
properties, remain untested. Lesson recorded: probe code gets committed in the same step it is written.

## 18. The bootloader is already unlocked, and the root question is much smaller than recorded (2026-12-03)

Read from `/proc/cmdline` and `getprop` in the same read-only session as §17 — **no writes, no
reboot, no fastboot command issued.** This materially changes the risk model that §11 and the handoff's
ground rules were written against.

| property | value | reading |
|---|---|---|
| `ro.boot.flash.locked` | `0` | unlocked |
| `ro.boot.vbmeta.device_state` | `unlocked` | unlocked |
| `ro.boot.verifiedbootstate` | **`orange`** | locked retail is `green`; someone already unlocked this unit |
| `ro.boot.veritymode` | `enforcing` | dm-verity still on — unrelated to lock state |
| `ro.boot.vbmeta.digest` / `hash_alg` / `size` | `a02d1ec86536e22a…` / `sha256` / 7488 | current chained-vbmeta state; worth re-reading before any change |
| `ro.boot.slot_suffix` | `_a` | active slot |
| `ro.product.ab_ota_partitions` | `system, system_ext, product, vbmeta_system` | **`boot` and `vendor` are not OTA partitions** → `update_engine` cannot restore a broken boot; the restore asset is `stock/boot.img` |
| `ro.boot.dynamic_partitions` | `true`, `bootdevice` → `soc/4744000.sdhci` | dynamic partitions on **eMMC, not UFS** — settles the memory-type question the plan's Phase 0 step 2 asked and its "different memory type (UFS)" risk row |
| `ro.soc.model` / `manufacturer` | **SM6225** / QTI | the key for any EDL loader search |
| userdata | 52 G total, 5.7 G used, `/sdcard` empty | consistent with the unlock having wiped the unit |
| `ro.boot.bootreason` history | `bootloader` @ epoch 1796251494 = **2026-12-02 22:44:54** | it was entered into fastboot in an earlier session |

**Consequences.** (1) There is no lock state left to change, so "rooting costs an AVB write" is not the
barrier §11 assumed; and with an unlocked bootloader `fastboot boot <img>` runs an image **from RAM with
nothing written**, reverting to stock on reboot. (2) The unit carries no owner data to lose, which was the
other half of that barrier. (3) `CONFIG_MODULE_SIG` is unset (§17), so unsigned out-of-tree probe modules
are loadable — no signing detour needed.

**What has *not* changed:** nothing has been written to this device in any session; `boot_a`/`boot_b` are
`brw------- root root`, so a true pre-change block dump is impossible until there is root — the first root
session is what makes the honest backup possible, and until then the restore asset is
`stock/boot.img` (SHA-256 `8eabd804e9a893bdecb9617c79ac181827b6c5818756d6ef3f070b3c50cbc8e8`, re-verified
against `downloads/goc7/SHA256SUMS`).

**Why the caution must stay, even unlocked:** **EDL is not a safety net.** `downloads/edl/loaders_index.txt`
(54 KB, the `edl` tool's loader index) contains **zero** Onyx/Boox entries and no SM6225 loader we can match,
so if `xbl`/`abl` were destroyed there is no documented way back. That, not AVB, is the reason to stay off
`xbl`, `abl`, `persist` (panel/serial calibration), `modem_a/b`, `fsg`, `fsc` (IMEI), `frp`, and `tee`.
The owner's EDL-cable question keeps its earlier answer: ordinary USB-C data cable for `adb`/`fastboot`;
EDL would additionally need the BHI test-point short, and it is not the recovery path this project relies on.

**Correction to §13's "why the files were not obtained offline".** That paragraph is wrong in two ways,
and the honest version is that the offline route is open:

* *"no dumper exists on this host"* — **false**: `/opt/homebrew/bin/payload-dumper-go` is installed, and it
  is what produced `downloads/goc7/stock/{boot,dtbo,vbmeta,vbmeta_system,recovery}.img`. The command needed
  is `payload-dumper-go -p vendor -o downloads/goc7/vendorimg downloads/goc7/update.zip`. §7 of this same
  document already shows that command line — the contradiction was intra-document, which is how it survived
  a full review pass.
* *"blobs are compressed per install operation"* therefore unreachable — that only rules out `strings`
  over the payload; it says nothing about a **dumped** partition, which is the actual plan.
* What is genuinely missing is any filesystem reader: `debugfs`, `dumpe2fs`, `fuse-ext2`, `mount_erofs` are
  all absent (`mke2fs` *is* present, e2fsprogs partially installed, which is how the gap got mis-stated).
  `brew install simg2img erofs-utils` closes it — both formulae exist.
* `update.zip` is a normal signed A/B OTA with a stored member `payload.bin` (1 824 765 052 B) plus
  `payload_properties.txt` and `care_map.pb`; `update.upx` is the *encrypted* vendor package. Work from the zip.
* Decisive, and already recorded in §7's partition list: the OTA **carries `vendor` at 502 MB**. It was
  simply never dumped — `stock/` holds `boot, dtbo, recovery, vbmeta, vbmeta_system` only. So reading the
  waveforms offline is not speculative, it is one command plus a filesystem reader.

Also worth pinning down before any boot-image work, from `stock/boot.img` directly: `header_version` **2**,
`kernel_size` 36 779 735 (`0x23136d7`), `ramdisk_size` 1 149 707 (**CPIO ramdisk present**), `second_size` 0,
`page_size` 4096, os_version 11.9, cmdline beginning `115200n8 earlycon=msm_geni_serial,0x4a90000
androidboot.hardware=qcom androidboot.console=ttyMSM0 …`. Kernel 4.19 **non-GKI with its own ramdisk** is
the shape a conventional boot-image patcher handles (Magisk's own patcher, or `magiskboot` directly);
none of `magboot`, `avbtool`, `simg2img`, `erofs-utils` are installed on this host.

**No boot-patching recipe exists in this repo** — there is no such document and no script that patches
or flashes a boot image (`scripts/gsi/enable-root.sh` is the nearest thing and does not apply to this
build). So the tool choice above is a *hypothesis to verify*, not a procedure anyone here has run; if
step 1 of the root ladder is ever attempted, the working recipe should be written into these docs as
part of attempting it.

One more constraint to keep in view when the GSI step eventually comes (§4): **`super` here is 4 GiB**
(`mmcblk0p13`, 4 294 967 296 B) against the Go 7's 6 GiB, so the BookedOS image set has ~2 GiB less headroom
before virtual-A/B COW is even counted.

Two claims in the handoff's ground rules still need re-testing rather than re-believing, because the device
now contradicts the state they were recorded against (`flash.lock=true`, serial `M2526B3003681`):

* **"`fastboot boot` is unsupported on this unit"** — no evidence for this exists anywhere in this document,
  and step 1 of the root ladder depends on it. Cheap test with zero writes: `fastboot boot
  downloads/goc7/stock/boot.img`, the *unpatched* stock image from RAM. If the unit comes up normally the
  mechanism works; if the subcommand is rejected, RAM-only root is dead and the only route is a flash.
* **The serial.** Live sessions report `ADB_SERIAL` (`ro.serialno` agrees, model `Onyx GoColor7`); the older
  handoff note says `M2526B3003681`. Check `adb devices` before pointing a tool at a serial.

**Two storage facts, measured in the same read-only pass** (`ls -ldZ`, prompted by a ground rule that
turned out to misstate them):

```
drwxrwxrwx root :root  u:object_r:system_data_file:s0   /data/local
drwxrwx--x shell:shell u:object_r:shell_data_file:s0    /data/local/tmp
lrw-r--r-- root :root  u:object_r:rootfs:s0             /sdcard -> /storage/self/primary
```

`/data/local` itself is world-writable, but `/data/local/tmp` gives other UIDs **traverse-only**
(`--x`, plus `shell_data_file`), so "any app can read/write `/data/local/*`" is not true as written — and
`docs/INKNOTES.md:50-52` says so explicitly for this device family. What *is* app-writable is shared
storage: `/sdcard` is a FUSE view of `/data/media`. Evidence discipline should rest on that, not on a
`/data/local` claim.

## 19. Step 0 offline dump: the waveforms were in `system`, and never needed root (2026-12-04)

Ran with **no device contact and no writes anywhere** except files under `downloads/`. This closed the
blocker that §13, §17 and two handoffs described as needing root, an OTA re-dump, or both.

**The dump is cheap.** `payload-dumper-go -p vendor -o downloads/goc7/vendorimg downloads/goc7/update.zip`
finished in **about 20 seconds**, not the "~16 minutes" carried in three earlier notes;
`system,product,system_ext` together took ~75 s. The 16-minute figure was never re-checked.

**`vendor.img` does not contain the waveforms.** 501 641 216 B, sha256
`36ade25e70c7273e54c62cfabdd1102ba0bad74687c79ac85d2639b17c96e7fd`, and `file(1)` calls it plain
`Linux rev 1.0 ext2 filesystem data … (extents)` with volume name `vendor` — **not** android-sparse and
**not** erofs, so neither `simg2img` nor `erofs-utils` is needed. `debugfs` listing of `/firmware` shows
only Qualcomm and peripheral blobs (`awinic/`, `tp_fw/`, `wigig/`, `wlan/`, `a6xx_zap`, `fpchips.*`);
`/firmware_mnt` is an empty mountpoint; a strings scan over the whole image finds **zero** hits for
`eink_waveform`, `.wbf`, `lfcpnx`, `mxo1300`, `mxo4300`, `nvcm`, `.ied`.

**Where they actually are.** A byte grep across the four dumped filesystems found the filename exactly
once, in `system.img` at byte offset 2 306 183 200. That offset is an ext4 directory entry — the eight
header bytes decode as `inode 0x104e`, `rec_len 0x0fe8`, `name_len 0x11` (17), `file_type 0x01`
(regular) — and `debugfs ncheck 4174` resolves it to:

```
/waveform/eink_waveform.wbf      size 599 622   mode 0644   root:root
```

i.e. **`/system/waveform/eink_waveform.wbf` on the device**. Extracted to
`downloads/goc7/waveform/eink_waveform.wbf`, sha256
`85a613f40daced2668dc05a45e88d5f0af5ebb018e42d46c4b0d5717c548c08f`. Its header begins
`5f ef 75 43 46 26 09 00 …` and carries a material string
`…570_VSK012_HV2E01_EC070KC1U3_SC1452-G_ONYX` — panel `EC070KC1U3` with an `SC1452-G` source driver,
independent corroboration of §9's panel identification.

### What this falsifies

* **"The blobs live in `/vendor/firmware`" (§13, §17, handoff) is wrong.** They ship in `system`.
  The SELinux denial we hit in §17 was real but was on the *wrong directory*: `/system` content is
  labelled `system_file`, which the `shell` domain can read. **The single artifact everything was
  blocked behind never needed root, never needed a payload re-dump, and was obtainable from day one.**
* **The `brew install simg2img erofs-utils` advice in the handoff was wrong too** — the images are
  plain ext4. What was actually missing was any ext4 reader, so `brew install e2fsprogs` (bottled,
  keg-only; `debugfs` at `/opt/homebrew/opt/e2fsprogs/sbin/debugfs`) is the one install that was needed,
  and it is now installed.
* The likely reason the path works at runtime: `CONFIG_EXTRA_FIRMWARE` lists *relative* paths and the
  kernel's firmware search path is extensible via `/sys/module/firmware_class/parameters/path`, so
  vendor init can point `waveform/eink_waveform.wbf` at `/system/`. **Unverified** — one read-only
  `cat /sys/module/firmware_class/parameters/path` and `ls -l /system/waveform` on the unit settles it,
  and also confirms the device copy matches this OTA byte for byte.

### The part that is still missing, and it matters more than before

`.ied`, `nvcm`, `lfcpnx`, `tcon_fw` appear in **none** of `system`, `vendor`, `product`, `system_ext`.
So the MXO1300 FPGA image and the LFCPNX100 TCON firmware are **not in the full OTA at all**, even though
`CONFIG_EXTRA_FIRMWARE` names all fourteen of them. An FPGA's configuration is volatile — it must be
reprogrammed at every boot — so whatever supplies those files lives on a partition the OTA does not
ship. The candidate is `persist` (absent from the OTA, survives flashing, and Onyx is known to keep
panel-specific data in vendor partitions of that kind); `catefv`/`cateloader`/`catecontentfv` are also
present in `by-name` and unexplained.

Three consequences:

1. **These blobs cannot be obtained offline, ever.** Only a rooted read can.
2. **`persist` becomes the highest-priority backup target**, above `boot`: nothing in the OTA or in
   `downloads/goc7/stock/` can restore it, and unlike `boot` there is no equivalent to re-flash.
3. For **D1/D2**, a build that replaces or empties whatever the FPGA loader reads may leave the panel
   dark — a harder failure than a bootloop, because the display is the only way to see anything. Keeping
   stock `vendor` and `persist` intact is a design constraint, not just caution.

### Files now on disk

| path | bytes | note |
|---|---|---|
| `downloads/goc7/waveform/eink_waveform.wbf` | 599 622 | **the colour/refresh waveforms**, sha256 `85a613f4…` |
| `downloads/goc7/vendorimg/vendor.img` | 501 641 216 | sha256 `36ade25e…`, ext4, no waveforms |
| `downloads/goc7/imgs/system.img` | 2 350 972 928 | ext4; source of the `.wbf` |
| `downloads/goc7/imgs/product.img` | 627 208 192 | ext4, nothing relevant |
| `downloads/goc7/imgs/system_ext.img` | 380 678 144 | ext4, nothing relevant |

All four are reproducible from `update.zip` in under two minutes, so they are scratch, not artifacts —
the `.wbf` is the artifact and is the only one worth committing (or checksumming into a manifest).

> **None of the above is in git.** `.gitignore:19` is `/downloads/`, so the entire artifact tree —
> including `eink_waveform.wbf`, `stock/boot.img` and `SHA256SUMS` — exists only on this machine, exactly
> like the branch's unpushed commits. The `.wbf` is reproducible from `update.zip` (~90 s) *if* `update.zip`
> survives, but `update.zip` itself is 1.8 GB in the same ignored directory. If this box is the only copy,
> the restore set and the waveforms should get a second home before anything else is attempted.

## 20. The waveform file and the mode map, both offline (2026-12-04)

Everything in this section came from `downloads/goc7/` with no device attached, and it
closes §14 items 1 and 4. Two tools now carry the reasoning:
`tools/epdbridge/probe/wbf.py` (container) and `tools/epdbridge/probe/modemap.py` (mode map).

### 20.1 `eink_waveform.wbf` layout

| region | bytes | contents |
|---|---|---|
| `0x00` | 48 | header; magic `5f ef 75 43 46 26` (`_.uCF&`) |
| `0x30` | 16 | `00 03 06 09 0c 0f 12 15 18 1b 1e 21 26 2b 30 47` — ascending, step 3 then 5 then a jump to 0x47; **not interpreted**, and not the temperature thresholds (14 of those, and the driver keeps them in a parsed runtime table, §20.3) |
| `0x40` | 43 | `0x2a` = 42, then the material string **`570_VSK012_HV2E01_EC070KC1U3_SC1452-G_ONYX`** |
| `0x6c` | 36 | mode table: 9 entries of `u24 file offset + u8 tag`, pointing at that mode's temperature table (`0x90, 0x100, 0x170 … 0x410`) |
| `0x90` | 952 | nine temperature tables, **stride `0x70`**, each `14 × 4 B` of `u24 offset + u8 tag` followed by **`0x38` bytes of zero** — the stride has room for **28** temperatures and this file uses 14 (verified: all nine pads are zero, so the spare half is reserved, not data). Ends `0x448` |
| `0x448` | 72 | mostly zero, but not all: `… 00 01 00 b0 04 b0 04 c0 08 40 06 00 00 00 00 00 77`. **Uninterpreted** — see the trailer note below |
| `0x490` | 598 454 | the waveform blobs themselves |

Field names are not guessed. The driver prints them at **0x320aecc** —
`frame_rate=%dHZ, waveform_lookup_table_fmt = %d, waveform_mode_table_address=0x%x,
mode_num=%d, temp_num=%d, gray_num=%d` — and the fill site is 0x5533c0..0x553548. Two
things that file says and intuition gets wrong:

* **`mode_num`/`temp_num` are stored zero-based.** Bytes `0x25`/`0x26` are 8 and 13; the
  driver adds 1 (0x553560-0x553574). A file byte of 8 means **9 modes**.
* **`gray_num` is not in the file at all** — it is derived (0x5534cc): 32 when
  `waveform_lookup_table_fmt == 4`, else 16. This file has fmt 4 → **32 grey levels**,
  and there is a separate `is_5bit_to_4bit` path that renders 32 levels into 4-bit planes.

The layout is **proved, not fitted**: the 121 distinct blobs sum to 598 454 bytes and the
first begins at `0x490`, and 598 454 + 1 168 = **599 622 = file size**. The file tiles
exactly from the first blob to EOF, so there is no room for a region the parser missed.

One structural surprise that a naive reader reports as a bug: **mode 6 aliases `temp`
8…13 to a single blob** at `0x6756b` (178 B). 126 (mode, temp) pairs, **121 distinct**
blobs. Sizes are therefore taken as the delta between *distinct* offsets in file order;
`wbf.py` refuses to guess if a file's offsets ever decrease.

Blob *content* comes in two shapes, and only the first is legible:

* **mode 0, all 14 temperatures** — a run of 16-bit words whose high byte is `ff`
  (`55 ff` × 72, then `00 ff`, then `aa ff`, then a short tail `ff 5e 01 00 b0 04 b0 04
  c0 08 40 06 …`). 14 blobs, 120…240 B. Consistent with a per-frame voltage list.
* **modes 1…8, 107 blobs** (94…17 474 B) — 4-byte records, e.g. mode 4 temp 0 begins
  `8a 00 00 1e | 8a 00 00 0e | 8a 00 00 ce | 8a 00 00 0e …`, while mode 7 temp 0 begins
  `20 00 00 03 | fc 20 02 fc | 00 09 fc 20 | 02 fc 00 03`. Record boundaries are not
  uniform and the fields are **not decoded**. Anything in this repo that needs the actual
  phase voltages (rather than the mode index) still needs this decode or a rooted trace.

There is a **trailer**, measured across all 121 blobs rather than spotted, and **not decoded**.
`c0 08 40 06` sits exactly **10 bytes from the end of 119 of 121 blobs**, and everything after it
is one of exactly two shapes:

| blobs | the bytes after `c0 08 40 06` | the 2 bytes before it |
|---|---|---|
| 106 | `00 00 00 00 00 77` | `b0 04` |
| 13 | `00 00 d0 00 1e 19` | `fb 1e` |
| 2 | *absent* | — |

The two exceptions are the aliased mode-6 blob (canonical `(6,8)`, shared by temps 8…13) and
`(8,13)` — and both are blobs whose *extent* is already known to be special: the first is the
file's only alias, the second is the last blob in the file, so its size is a lower bound against
EOF rather than a measured delta. A trailer that goes missing in exactly the two blobs whose
boundaries are least certain is therefore weak evidence of a real absence, which is the main
reason this is recorded as counts and not as a finding about the format.

Two bounds on how far to trust it. Nothing here says "the frame count is at offset X": the
two-byte variation (`b0 04` / `fb 1e`) could be a length, a checksum or a mode flag, and the
size rule above measures **blob start to next distinct blob start**, so a trailer is folded
into every reported size and the 119/121 split is measured on data whose end is inferred, not
stated. The flip side is that §20.2's mode map does not depend on the trailer at all, so getting
it wrong costs a decode, not the mode list.

`wbf.py` prints both of these checks (`layout check`, `trailer`) on every run, and they are the
reason the tool exists in its present form: the first version's tiling check compared blob bytes
against `file size − w.modes[0][0]`, but that field is mode 0's **temperature-table** pointer
(`0x90`) rather than the start of the blob area (`0x490`), so it declared a correctly parsed file
broken. A self-check that argues against the right answer is worse than no self-check.

### 20.2 The mode map, which §15 said needed hardware

`.wbf` byte **`0x10`** is `waveform_mode_version` (the printf names the offset), and it is
**22** here. `get_glr16_mode_index` (**0x551600**) walks 19 statically-initialised
descriptors at `0x37ea000+0x2f8` (`{u32 mode_version; u32 flag; s32 map[17];}`), compares
each `mode_version` to that byte, and stores the matching row into the selector. Row 17 is
the one that claims 22:

| framework mode | → waveform slot | slot size at temp 0 |
|---|---|---|
| 0 normal/GLR | 0 | 236 B |
| 1 DU | 1 | 840 B |
| 2 A2 | 2 | 14 504 B |
| 3 REGAL | — | refused |
| 4 X | 6 | 238 B |
| 5 REGAL+ | 4 | 17 474 B |
| 7 | 3 | 14 744 B |
| 11 | 5 | 17 035 B |
| 13 | 4 | 17 474 B |
| 15 | 8 | 14 356 B |
| 16 | 7 | 12 426 B |
| **6, 8, 9, 10, 12** | — | refused (`map == -1`) |
| **14** (0e) | — | **map bypassed**: 0x551530 returns 14 itself; out of range for a 9-slot file, so a sentinel consumed elsewhere |

So the honest sentence for the UI is: **modes {0, 1, 2, 4, 5, 7, 11, 13, 15, 16} have a
waveform on this panel; 3, 6, 8, 9, 10, 12 do not.** §12's `{1, 2, 4, 0xff}` was telemetry
from one code path and must not be used as the mode list.

What makes this actionable rather than academic is that the bridge numbers its outgoing waves
`WAVE_*` (`epdbridge.c:207-227`) and writes them straight into `ebc_update.waveform_mode`, so the
kernel indexes them with this map: `WAVE_GC4`=3, `WAVE_REAGL`=6, `WAVE_DU4`=8,
`WAVE_REAGL_PLUS`=9 and `WAVE_DEEP_GC`=12 are all refused here, and `WAVE_DEEP_GC` has **25
references** in the daemon. `wave_ok()` (`:235-243`) is the config-side whitelist and accepts
**1…12 + 255** on the strength of a measurement made on a *Go 7* — "`wave-probe.sh` drove every
one of them, 24 unpaced updates each, with zero driver errors" — so six of the numbers it passes
have no entry on this panel. Its own comment describes what happens outside its range ("resolve to
whatever row the driver's version-specific transform happens to land on" — that transform is the
lookup at 0x551530, named in the table above) and it is a global rather than per-profile, which is
the whole reason §16 asked for a per-profile list. Both sites are in `HANDOFF-gocolor7.md` §2 step 1.

Three details that had to be read rather than assumed:

* **The Regal swap does not fire on this device.** The call site (0x5428ec) has **two**
  guards before `bl onyx_waveform_mode_swap_regal_and_regal_plus`: `tbz` on bit 31 of the
  sign-extended byte at `epdc+0x888`, so that byte must be **negative**; then `cmp
  epdc+0x4c, #1` + `b.lt`, so it must be **>= 1**. `+0x4c` is the DT property
  **`waveform_file_format`** (store at 0x55878c), and it is absent from both shipped DTs,
  so it defaults to 0, `b.lt` is taken, and `map[5]`/`map[16]` keep their stored values.
  Applying the swap would have mis-stated exactly two modes. `+0x888` cannot rescue the
  case either way: a first guard can only ever *permit* a swap, never force one past a second
  guard that already fails — and it is unreadable offline besides. Fields this deep are written
  through computed offsets (`strb w1, [x0, x9]` with `mov x9, #0x2300`, as `set_temp` does at
  0x5351ec), so a search for `strb [x?, #0x888]` finds nothing; and the five `mov #0x888` that
  *do* exist are not offsets at all — 0xbdb388 and 0xf28a6c pass 0x888 as a **source line number**
  to the printk helper at 0xd0c10, alongside a format string. Checked rather than assumed, because
  a reader grepping for 0x888 finds those and would reasonably doubt the note.
* **Two sentinels, not one.** Selector `0xffffffff` means *not yet looked up*
  (`cmn w2, #1`, 0x55161c); `0x7fffffff` means *lookup failed* (0x5517d4). Conflating them
  hides the real failure: if the kernel does not know the panel's `mode_version`, **every**
  mode returns -1 and updates silently stop changing waveform.
* **-1 becomes `0xff` in the caller** (0x5514a0). That is why `0xff` shows up in traces
  without ever appearing in the file — it means "no waveform for this mode", not mode 255.

Corroboration rather than assumption: rows 7 and 11 contain indices 9 and 10, impossible
for a 9-slot file, so `mode_version` is doing real selection; a table that could be matched
by eye would not filter that way.

### 20.3 Temperature: 14 variants per mode, and the bridge never picks one

Blob size falls steeply with `temp` index — **every** mode's temp-0 blob is larger than its
temp-13 blob, by factors `1.97, 5.68, 3.80, 3.81, 4.46, 4.44, 1.34, 3.80, 3.30` — but it is
**not monotonic**: 10 of 117 temperature steps increase (mode 0 `t4→t5` 140→240; mode 4
`t10→t11` 4174→4302; mode 8 twice), and mode 6's last six temps are the one aliased blob.
So the size curve supports a *direction* and nothing finer.

Since the Go 7 measures the same transition as 15 frames at room and 52 in the cold (§9.1),
and longer sequences live in the larger blobs, **the inference** is index 0 = coldest, 13 =
hottest. Inference, not read: no threshold table is in the file's header or in the DT, and
the driver's
`auto read temperature[%d], temp_diff[%d]` path (0x53741c) calls through a **function
pointer at `struct+0x2468`**, i.e. the °C source is registered at runtime, not static.

What the disassembly *does* add is the shape of what a rooted probe should read back.
`onyx_epdc_set_temp` (**0x5351e0**) stores the requested index at `epdc+0x2300` and compares
it against the current one at `epdc+0x8d8`; the lookup beside it (**0x5351b0**, **0x53523c**)
walks `[epdc+0x884]` entries of stride **0xd0** from `epdc+0x9a8`, comparing each entry's
first byte unsigned and returning the first entry above the requested value. So the
thresholds live in a parsed runtime table — 208 bytes per temperature — which is precisely
why they are unrecoverable offline, and precisely what to dump: the count at `+0x884`, then
byte 0 of each `+0x9a8 + i*0xd0`.

The porting consequence is concrete: **`epdbridge.c` never *pins* a temperature.** (Corrected
2026-12-04, first written here as "never sets a temperature", which is false: the daemon assigns
`u.temp = 0x1000` at essentially every send site, and the struct's own comment names that sentinel
— "degrees C, or 0x1000 = read the sensor"; one site does pin a literal 24. See
`HANDOFF-gocolor7.md` §4.) On a 9 × 14
container the driver's own auto-read therefore chooses the waveform, and we do not know
which index that is on this panel. A probe that reads back the chosen `temp` index at room
temperature is a five-minute measurement with real consequences for grey accuracy, and it
belongs in the first session that has `/dev/ebc`.

### 20.4 What is still not known, and how each one closes

* the checksum algorithm — the driver has five distinct checksum faults (`cs1`, `cs2`,
  `temp region`, `mode tab`, `temp region pointer`) and none of sum/xor/crc8-07/0x31/0x8c
  reproduces the tag byte; so **`wbf.py` must not be used to validate a hand-edited file**;
* the *meaning* of slots 3…8 on glass, and the name of modes 6…16 — only 0…5 are named by
  the §10.3 enum; needs a look at the panel, not `screencap` (§3 rule 6);
* the `w4` TCON sub-mode argument (§16);
* the `0x30` 16-byte table and the tag byte;
* the temperature→index rule above.

None of these blocks writing the profile. All of them block shipping a mode list as though
it were measured.

### 20.5 Pacing: the file says which waveforms exist, not how long any of them takes

§20.2 answered *may this number be sent*. The next question is asked of every update and is not
answered by a waveform file at all: **how long does the panel stay busy**, because that is what
`wave_ms()` books against `busy_until` and what `wave_gate()` then refuses to interrupt. Getting it
low is not a latency bug — it is an update submitted to a drive already in progress, which is the
failure this daemon has the most scar tissue about:

```c
static double wave_gate_go7(int wave) {
    /* … the controller has been wedged by updates landing on a live drive, and 145 ms of margin
       is worth more than 90 ms of latency. */
```

The table `wave_gate_go7`/`wave_ms_go7` hold was written for this repo's own Go 7 and its own file, and every number
in it is a measurement quoted from glass — `mode 2 GC16 29.0 fr / 335 ms`, `mode 5 REGAL 23.0 fr /
266 ms`, the `stress_wave=N stress_n=24` means behind GC4/7/DU4/REGAL+/GCC16, and DEEP_GC's 533 ms
with the note *"the old default of 335 would have under-paced it by 200 ms on every single
update"*. §20.1 is why none of that may be reused here: **this panel loads a different vendor file**
(`570_VSK012_HV2E01_EC070KC1U3`, 9 modes, 14 temperatures) from the one those figures were taken on
(`520_VSH080_HS0E01_ED070KC5C1`, 11 modes), and §20.2 established that slot indices are per-file —
so there is no mapping from a Go 7 figure to a Color 7 slot, let alone a measurement.

The code now says so in types instead of leaving it implied:

| name | whose number it is |
|---|---|
| `wave_ms_go7(w)` | measured on this repo's Go 7 glass, unchanged, still the answer for `go7` and `palma1` |
| `wave_ms_c7(w, cfg)` | the Color 7's own rule, which is a **ceiling**: `PACE_C7_CEILING_MS` |
| `wave_ms(w)` | dispatches on the profile, and is the only thing callers use |
| `wave_gate(w)` | the wait before an interrupting update may go out; on a Color 7 never below `wave_ms(w) + 70 ms` |

The ceiling is `PACE_SLOWEST_MS`, the slowest figure the tree holds (DEEP_GC, 533 ms), and the
reason for choosing the top rather than a middle value is the asymmetry, not caution for its own
sake: over-pacing costs latency, which is visible, reversible and one config line from being
changed; under-pacing costs a locked controller. On a panel nobody has looked at, the first is the
only error worth making deliberately. Two things keep it honest:

* `stats` prints `pace_ms` beside `pace_c7_cfg` and `pace_c7_ceiling`, so a log says whether the
  number it paced by was a measurement or a ceiling;
* `epd.conf` / `epd.override` `wave_ms_c7=N` replaces it with no rebuild, which is the whole point:
  the first session on glass runs the probe and types the answer in. Until then the daemon says so at
  start-up: `epdbridge: color7: waveform pacing is UNCALIBRATED on this panel`.

The probe is **the daemon's own config keys** — `stress_wave=N stress_n=M` (`epdbridge.c:4457-4458`,
`stress_waveform()` at `:7172`, listed with its siblings `stress_px`/`stress_full`/`stress_temp`/
`stress_cut`/`stress_flags` in `docs/refresh-engine/DAEMON.md`'s key table), driven by writing
`/data/local/onyx/epd.override`, which is the file that survives the settings app rewriting `epd.conf`.
The method is written beside the table it produced: *"stress_wave=N stress_n=30..60 from inside the
daemon, two or more runs per arm"*.

One property of that probe had to be fixed before it could be used here, and the fix is in the same
commit: `stress_waveform()` builds its own `ebc_update` and sends it through `eng_ioctl_update()`
(`:10806`) — **which is `ebc_send()`**, the one function that carries the profile clamps. So on a
Color 7, `stress_wave=12` never reached slot 12: the clamp rewrote it to GC16 first and the run
happily reported *"waveform 12 done: mean 335 ms"*, which is GC16's cost wearing another slot's name.
A calibration table assembled from those runs would have looked measured — six identical rows, and a
reason to believe them. The probe now says which number it actually drove:

```
epdbridge: stress: NOTE waveform 12 has no entry on this panel; the clamp will send 2, so this run measures 2 and NOT 12
epdbridge: stress: NOTE the panel never saw waveform 12 -- 24 of 24 updates went out as 2, so the figures above are 2's
```

(the first before the run, since the point is not to waste a session on glass; the second counted
from the struct after the ioctl, because `ebc_send` rewrites in place — the pool path with
`stress_threads>1` builds its own updates and is not observed, which is why the single-thread path is
the one to calibrate with). Not a loss, incidentally: the offerable slots are precisely the ones
production can send, so "measure 1 2 4 5 7 11 and the AUTO path" is the whole job. What it would have
been is six fabricated rows.

`stress_px`/`stress_full`/`stress_temp`/`stress_cut`/`stress_flags` control what it drives, and its
report ends with `mean %.0f ms` — the figure `wave_ms_c7` wants — plus the panel's own
`/sys/class/sepdc/debug/status` and `update_err` afterwards, which is how you tell a slow slot from a
refused one. It also opens with `if (IS_PALMA) return;`, written as a Go 7 tool; a Color 7 passes that
guard by not being a Palma, which is the only reason it runs here at all.

What is **not** in the tree is the wrapper the table's comments name: `scripts/gsi/wave-probe.sh`
appears in no commit on any branch (`git log --all -- "*wave-probe*"` is empty), so whoever re-runs
this drives the keys directly — and should commit the driver this time, for the same reason §2 item 2
records `epdprobe.c` being lost. It matters more than a missing script usually does: the script is the
only place the *procedure* could have lived, and 533 ms of this file's pacing rests on a comment
describing a run nobody else can reproduce.

`wave_ms_c7` ignores the waveform argument on purpose, and its test cases say why rather than
letting the next reader assume it was an oversight: the property to preserve is *cost(requested) ≥
cost(sent)*, because `wave_c7_resolve` rewrites DEEP_GC (533 ms assumed) into GC16 before the send,
and a gate that learned the cheaper figure from the clamp and kept waiting for the old trigger
would quietly under-pace every big refresh. A flat ceiling satisfies it for any table that replaces
it; a per-slot table will have to satisfy it explicitly.

One honest loose end of the same shape, for the record: `palma1` shares the Go 7 table. Its own
rule in `ebc_send` restricts it to {DU, GC16, A2} and that is a rule about which waveforms *exist*,
not how long they take — so nothing in this tree records that the Go 7 durations were ever verified
on Palma glass. That profile is running on borrowed numbers too; it was simply never the one being
asked about.

## 21. The refresh-mode chain, end to end, offline (2026-12-04)

§16 stopped at "two enums collide" and §20.4 left open what a JSON `mode` actually *is*. Both are
closed now from bytecode and shipped JSON, with no device attached. The short version: the numbers in
`systemui.json` are the vendor's Java enum — the same space §20.2's driver table is keyed by — and the
framework has a **second, non-ioctl route to the panel** that the bridge has to know exists.

### 21.1 The enum, read off the class rather than inferred

`android.onyx.optimization.Constant`, as static field initialisers in `framework.jar`:

| constant | value | constant | value |
|---|---|---|---|
| `UPDATE_MODE_UNKNOWN` | -1 | `UPDATE_MODE_REGAL` | 3 |
| `UPDATE_MODE_NORMAL` | 0 | `UPDATE_MODE_X` | 4 |
| `UPDATE_MODE_DEFAULT` | 0 | `UPDATE_MODE_REGAL_PLUS` | 5 |
| `UPDATE_MODE_DU` | 1 | `APP_UPDATE_MODE_DEFAULT` | 1 |
| `UPDATE_MODE_A2` | 2 | | |

That table is not an inference, because the vendor ships its own decoder:
`EACUtils.updateModeToString(int)` is a six-arm switch returning exactly those names, with
`UPDATE_MODE_UNKNOWN` on the default arm. So *this* is the domain of a `mode` integer, and §20.2's
left column is the same domain — which is why the two tables matched numbers without either section
saying so at the time. The kernel is handed a framework update mode and converts it
(`get_glr16_mode_index`); it is not handed a LUT slot.

Two more numberings live in the same stack and none of them agree:

* `android.onyx.RefreshModeUI` (`<clinit>`, `framework.jar`) is **HD 0, DU 1, REGAL_PLUS 2,
  SMOOTH 3, NEW_SPEED 4**. Note `RefreshModeUI.REGAL_PLUS` is 2 while `UPDATE_MODE_REGAL_PLUS` is 5.
* The `title` strings in `systemui.json` are those UI names used as **labels**, attached to modes
  that are not their ordinals: `{mode 5, title "REGAL_PLUS"}`, `{mode 3, title "HD"}`,
  `{mode 2, title "NEW_SPEED"}`. A reader who decoded `"HD"` as `HD = 0` would be wrong twice over.

So a bare "mode" in this stack is ambiguous four ways (kernel `WAVE_*`, `UPDATE_MODE_*`,
`RefreshModeUI` ordinal, JSON `title`) and only the second one is a payload. This is §16's collision
rule, now with the full cast list.

### 21.2 The chain, and the pipe nobody mentioned

`EACBaseRefreshImpl.caculateRefreshConfig(EACRefreshConfig)` is the decision point, and it is short
enough to transcribe from the smali:

```java
RefreshModeIndex idx = RefreshModeIndex.toEnum(cfg.getRefreshModeIndex());
int mode  = cfg.getUpdateMode();
int turbo = cfg.getTurbo();
if (idx != RefreshModeIndex.NONE) {
    RefreshModeData d = SysUIConfig.getRefreshConfigByIndex(idx.name().toLowerCase());
    if (d != null) return d;          // the JSON map wins
}
RefreshModeData d = new RefreshModeData();
d.setMode(mode); d.setTurbo(turbo);   // the per-app raw int is only a fallback
return d;
```

**The alias wins; the raw int is the fallback.** That matters because both are shipped in the same
per-app JSON object and only one of them is live. Then `RefreshModeData.getMode()` fans out to:

* `EACUtils.applySFDebouncer(pkg, mode, delay, forceDelay, gcInterval)`;
* `TabletEACRefreshImpl.applyAppScopeUpdateMode(pkg, mode)`;
* `PipeMessage.epdcHookUpdateMessage(...)`, whose fields are
  `{msg, updateMode, pkgName, clsName, pid, viewType, drawCount, eventAction, eventType, keyCode,
  activityState, screenNoteState}` with `MSG_EPDC_UPDATE = 0` — and
  `EACUtils.writePipeMsg(PipeMessage)` **serialises it with FastJSON and writes the UTF-8 bytes to
  `Constant.PIPE_FILE_PATH`, which `<clinit>` initialises to `/dev/onyx/epdc-listener`**
  (`/dev/onyx/listener` is a different, sibling constant).

So the vendor's refresh mode reaches the display stack as a JSON line on a character device, not only
through `ioctl(CMD_UPDATE)`. Consequences, in the order that will bite:

1. Our bridge and the stock stack are **two injection points into one panel**. A bridge update and a
   vendor update are indistinguishable on the glass, which is exactly what a measurement session must
   not get wrong: "mode 2 did nothing" and "the vendor overwrote my mode 2" look identical in a photo.
2. The listener is also a **read-only observation point**, and a better one than anything in §14:
   whatever the stock UI asks for arrives as plaintext JSON. §17 found `/dev/onyx` itself stat-denied,
   so the node's permissions are unmeasured; note that *writing* it is a write, and rule 1 stands.
3. `updateMode` in that JSON is in `UPDATE_MODE_*` space. The moment anyone wires the bridge to the
   same field name, §16's trap is armed.

### 21.3 What the Color 7 actually maps, and how its siblings differ

`ConfigLoader.loadObjectByPartialReplace(cls, overrideName, baseName)` was read to be sure of the
merge direction, because it is easy to get backwards:

* `if (isEmpty(cfg(override))) return loadObjectByName(cls, base)`;
* `if (isEmpty(cfg(base)))` logs `"loadObjectByPartialReplace failed, base config is missing"` and
  returns **null** — a device overlay without its base does not fall back to defaults, it yields no
  config object at all;
* otherwise both are parsed and **every top-level key of the override is `put` into the base**, which
  is then deserialised. Per **top-level key**, not per nested field: an overlay that redefines
  `refreshConfigMap` replaces the whole map, it cannot add one entry to it.

`gocolor7_systemui.json` contains three keys in total —
`{activePenType: "optional", hasSideButton: true, systemUIMode: 0}` — none of them refresh-related.
**So the Color 7 inherits the base map verbatim**, and the base map is:

| slot | `mode` | `title` | name via `updateModeToString` | `turbo` |
|---|---|---|---|---|
| `refresh_mode_1` | 5 | REGAL_PLUS | REGAL+ | absent |
| `refresh_mode_2` | 3 | HD | REGAL | absent |
| `refresh_mode_3` | 2 | NEW_SPEED | A2 | absent |
| `refresh_mode_4` | 0 | HD | NORMAL | absent |

with `refreshConfig` (the per-app picker) = `[refresh_mode_1, refresh_mode_2, refresh_mode_3]`,
`refreshConfigForSystemApp` = `[refresh_mode_4, refresh_mode_3]`,
`refreshMigrateMap` = `{0:3, 1:2, 2:2, 3:3, 4:2}` and
`refreshMigrateMapForSystemApp` = `{0:0, 1:2, 2:2, 3:2, 4:2}` (a legacy 0-4 stored setting migrated
into this same enum).

Of the 16 device overlays shipped in this `framework-res`, 10 override the map, and the split is
informative:

| devices | slot 2 | slot 3 | slot 5 |
|---|---|---|---|
| `go103`, `noteair3`, `notex3`, `notex3pro`, `notex3s`, **`palma2`** | `{3, HD}` | `{2, NEW_SPEED, turbo 2}` | — |
| `noteair3c`, `notex3c`, `t10c`, `t10cplus` | `{2, NEW_SPEED, **turbo 5**}` | *key absent* | `t10cplus` only: `{2, SMOOTH, turbo 7}` |
| `gocolor7` | inherited `{3, HD}` | inherited `{2, NEW_SPEED}` | — |

Two readings. `turbo` (0/2/5/7) only ever appears beside `mode 2` = A2, so it is a sub-parameter of
the A2 path rather than a fourth mode; and the four `c`-suffixed, tablet-leaning devices **drop mode 3
from the map entirely** and promote A2 into its slot. `turbo` reaches `EInkHelper` and `OECService`
through `getTurbo()`, so it is not display decoration.

### 21.4 Two tensions this opens, and how each one closes

* **Mode 3 is offered, and §20.2 says this panel refuses it.** The inherited `refreshConfig` picker
  contains `refresh_mode_2` = mode 3 = REGAL, while §20.2's row for `mode_version 22` refuses 3
  (`map == -1`, which the caller turns into `0xff` = "keep the waveform you have"). A shipping product
  that offers a dead picker entry is unlikely, so one of these is not the runtime story: the `.wbf` on
  disk is not the one loaded, or the colour path converts before `get_glr16_mode_index`, or the picker
  entry is genuinely inert on colour — which is what the `c`-devices' map edit suggests someone
  concluded. It is answerable from the glass without root: select that entry, drive an update, and look
  for `0xff` in the driver's own trace. Until then this is a question, not a finding, and §20.2's mode
  list stays as written.
* **`useRegalPlusMode: true` has no reader in anything extracted.** `gocolor7_eac.json` sets it; in
  `framework.jar` it appears only as `EACConfig.useRegalPlusMode` plus its getter and setter, and
  `isUseRegalPlusMode()` has **zero call sites** there. Searched with no hits: `framework.jar`,
  `services.jar`, `Settings.apk`, and `kcb-release.apk` (`com.onyx`, 10 dex). The obvious remaining
  reader is SystemUI, and reaching it needs no new tooling (corrected 2026-12-04, an hour after this
  paragraph claimed a hand-rolled payload parser was required): `payload-dumper-go` is installed at
  `/opt/homebrew/bin` and takes `-p <partition>`, which is how §19.1 dumped `vendor` in ~20 s and
  `system,product,system_ext` in ~75 s — so all three images are already under `downloads/goc7/imgs`.
  `debugfs` is on this host (`/opt/homebrew/opt/e2fsprogs/sbin/debugfs`, from §19.1's own
  `brew install e2fsprogs`) even though handoff §7 said it was not — handoff §4; a container works too
  and is what the first pass used. Measured the same day: `system.img` is a **super-style root** whose entries include `system`,
  `system_ext`, `vendor`, `product`, `res`, `onyxconfig` and `waveform`, and **SystemUI is not in its
  `/system/priv-app`** (only `OnyxOtaService`) **nor the head of `/system/app`** (only
  `OnyxLatinIME-release`) — so the search moves to `system_ext` and `product`, both on this disk.
  The claim this correction replaces — "no `7z`, `binwalk`, `payload_dumper` or python `protobuf`, so a
  hand-rolled payload-header reader is needed" — was written without checking the tool list, §19.1's own
  command line, or the artifact table two rows below it in the handoff.
* **The search ran, and it is a negative: `useRegalPlusMode` has no reader anywhere in this OTA**
  (2026-12-04, offline). SystemUI is at `system_ext.img:/priv-app/SystemUI/SystemUI.apk`, 26 289 914 B
  (`product` ships none) and it is Boox's own build, not AOSP: `dexdump` counts
  `Landroid/onyx/RefreshModeUI;` 80 times, `Landroid/onyx/systemui/SystemUIConfig;` 321,
  `Landroid/onyx/optimization/data/v2/EACRefreshConfig;` 107, and it carries
  `refresh_mode_title_regal_plus`, `REGAL_PLUS`, `onyx.action.SHOW_REFRESH_MODE_SETTINGS` and
  `com.onyx.action.REFRESH_MODE_CHANGED`. Across `classes.dex` + `classes2.dex` the strings
  `useRegalPlusMode`, `refresh_mode_regal_plus`, `isUseRegalPlusMode`, `getUseRegalPlusMode` and
  `setUseRegalPlusMode` appear **0 times**. What its refresh-mode dialog does use is
  `isSupportRegal`/`setSupportRegal` — the per-app field whose live value is `false` for all 40 apps in
  §21.4's dump — plus the `refreshConfigMap` titles, so a "Regal+" **label** in the UI does not mean the
  EAC flag is consulted. The other Onyx app carrying refresh-mode strings,
  `/system/app/ProductionTest-release.apk` (43 201 112 B, 7 dex, 116 `android/onyx` refs), has its own
  `sModeRegalPlus` display string and `applyRegalUpdate`/`enableRegalModeOnce` methods but likewise never
  names the getter. With `framework.jar` (definition only, zero call sites), `services.jar`,
  `Settings.apk` and `kcb-release.apk` already searched, the honest statement is: **written by
  `ConfigLoader`, read by nothing we can reach.** Treat it as vestigial — in particular, do not read
  `useRegalPlusMode: true` in `gocolor7_eac.json` as vendor intent that this panel should run Regal+.
  That is the inference §20.2's refusal of modes 3 and 9 would otherwise have to be squared against, and
  it evaporates: nothing consumes the flag, on this build or (given `supportRegal` is `false` for all 40
  sampled apps) in practice. Two tool traps made this take two passes, both now in handoff §4:
  `debugfs dirsearch` returns silently empty on these images, and `strings` on a compressed `.apk` finds
  no code at all — which together first said "SystemUI is not on this image" and then "SystemUI has no
  Onyx code", and SystemUI is both on the image and *the* refresh-mode UI.
* Runtime corroboration, from the read-only session's `oec_service` dump
  (`downloads/goc7/device/oec_service-eac-appconfigs.txt`, 40 apps): `refreshModeIndex` is only ever
  `refresh_mode_3` (10 apps — every `supportEAC: true` reader: weread, weread.eink, kmxs.reader,
  eudic, mobileqq, kada, offcn, ucmooc, chrome, xmind) or `refresh_mode_4` (30); `supportRegal` is
  `false` for all 40; `turbo` is 0 for all 40; and the fallback `updateMode` field is 0 for 38 apps
  and 2 for `org.chromium.chrome` and `net.xmind.doughnut`. So on the unit as shipped the effective
  modes are **2 (A2) for readers and 0 (NORMAL) for everything else**, mode 3 is not selected by any
  app in the sample, and the two raw `updateMode: 2`s are dead code while the alias resolves. Note
  the dump is 40 apps, a slice rather than the whole config.

## 22. Pacing measured on the Color 7, without root (2026-12-05)

Section 20.5 left the pacing of this panel entirely open and said a device session was needed. Part of it
turned out to need only half a session: **root is required to *inject* an update, not to *measure* one.** The
distinction is the whole of this section, and it is not stated anywhere in §1-§20.

### 22.1 The observation half of the panel driver is world-readable

Re-measured on this unit (stock 9661, `user`, SELinux **Enforcing**, `adb shell` as uid 2000, no `su`):

| node | mode | from `shell` |
| --- | --- | --- |
| `/dev/ebc` | `crw------- root root` | **no** — still `EACCES`, so `stress_wave` and every waveform number still need root |
| `/dev/onyx` | `d---------` | no |
| `/sys/class/sepdc/debug/status` | `-r--r--r--` | **yes** |
| `/sys/class/sepdc/debug/{update_err,dump_list,cut_frame_num,debug_level,time_test_level,update_disable}` | `-rw-r--r--` / `-r--r--r--` | **yes** |
| `/sys/class/ebc/{chipid,power,sleep,verity,version}` | world-readable | **yes** (`chipid 0x43202b41`, `version mxo1300-0x1e81978`) |

`status` is the file `ebc_frames()` and `driver_busy()` already read, and `update_err` is the file
`stress_wave` counts fails in. So the frame-count-per-waveform experiment can be *read* by anyone who can
plug a USB cable in; only the sending side is gated. The §17 line "a probe daemon as root must stay bound to
one fd" is about writes and still stands; it should not be read as saying the measurement needs root.

Tool: **`tools/epdbridge/probe/c7-pace.py`** (added here). Read-only by construction — the only thing it
sends to the device is `input` key events and one `am start`, it never opens a sysfs node for writing, and it
never touches a setting.

### 22.2 Sampling the counter: one shell loop is not enough, and a flat counter is not a finding

Two operational facts learned the hard way, both now built into the tool.

**Rate.** A host-side `adb shell cat` loop costs a round trip per sample and lands near 30 Hz, which is
coarser than most of the events being measured. The fix is a loop *on the device* (`while :; do printf
"$(date +%s.%N) $(cat status)"; done`, toybox `date +%s.%N` works on this build), whose floor is the two forks
per line — still ~30 Hz. Loops are independent and share one device clock, so N parallel loops merge into one
trace at N × 30 Hz. Three loops measured 82-106 Hz, six measured 135 Hz.

**A flat counter means nothing until the picture is shown to have moved.** The first drag run sampled 0 frames
over 4 s and looked like a discovery about the video path. It was not: the unit had dropped into Boox's dream
screensaver (focus window `Sys2043:dream`), `input swipe` was going nowhere, and the screen was static. The
tool now takes `screencap -p | md5sum` either side of the gesture and prints `CHANGED`/`identical`, and a run
whose picture did not change is discarded rather than reported. This is the same discipline that made §10.4
withdraw its screenshot comparison, for the same reason.

### 22.3 The frame counter counts ordinary scrolling (closes §20.2's biggest unknown, off real Color 7 glass)

4.1 s held drag over a scrolling list in Settings, 3 loops, picture digest confirmed moving:

```
sampled 706 lines in 8.63 s (82 Hz)
frame counter 5575 -> 6027 (452 frames)   epdctask_status seen: [0, 10, 11, 12]
per-0.25 s buckets during the drag: 24 56 68 88 72 68 84 80 80 60 84 68 84 76 76 80 72 72 76 72 60 80 16 Hz
```

The counter advances continuously at **60-88 Hz (median ~76)** for the whole gesture, keeps driving for about
**1.4 s after the finger lifts**, and `epdctask_status` sits at **11 for every one of the 310 samples taken
during the drive**.

That resolves, on the actual Color 7 panel rather than by argument, the question §20.2 called the port's
biggest unknown: on this glass the panel's own frame counter **is** fed by the everyday video path, so
`frames` and "updates we asked for" are not the same quantity. It reproduces the rooted Go 7 result (§13)
without root, and it is the reason §20.2's warning matters operationally: `driver_busy()` in this tree is
`epdctask_status == 11` alone (line 6789, no profile gate, ~40 gated send paths), and on this unit that
predicate is **true for the entire duration of an ordinary scroll**. Paths that must not send during a fling
are therefore correctly held; a path that waits on `driver_busy()` expecting it to mean "our update is over"
will wait until scrolling stops.

### 22.4 The first timed full pass on this panel: 58 frames, above the shipped ceiling

Three full-screen passes, caught while the vendor itself triggered them (Quick Settings pull, wake, home):

| drive | frames | wall | scan time at 11.25 ms |
| --- | --- | --- | --- |
| after `qs` | 58 | 1037 ms | 652 ms |
| unmarked | 58 | 861 ms | 652 ms |
| unmarked | 58 | 854 ms | 652 ms |

All three are **exactly 58 = 2 × 29 frames** — the 29-frame full pass of the Go 7 table (§12), twice. First
timed full pass on Color 7 hardware, and it is **longer than `PACE_C7_CEILING_MS` (533 ms)**, the constant
that §20.5 set up as a placeholder and that the clamp currently reports for every waveform.

What that does and does not put at risk, read through the call sites: a whole-screen update is gated by the
fixed `busy_until` at line 9970 (1.3 s / 0.7 s), not by `wave_ms()`, so the common full pass is covered.
`wave_ms()` governs the **tile flight bar** (`wave_ms(wave) + 10`, line 2609) and the **small-box** gates
(lines 3265, 7482), which for the Color 7 are all 543 ms and 633 ms respectively. Since 543 ms is less than
the 652 ms a 58-frame pass actually takes, a GC-class send could have its tile unbarred while the panel is
still driving it. That is not yet a demonstrated defect — the only passes measured here were whole-screen and
used the fixed gate, and small boxes may well use much shorter partial waveforms — but it is the specific
number to re-check in the rooted session, and it argues against treating 533 as "conservative" for anything
other than partial updates.

### 22.5 `all_frames_completed` is stuck at 0 here, so §13's recommended signal must not be built

§13 reports that `all_frames_completed` in this same status line "flops 0,1,0 in video mode and holds 1 only
when idle", measured on a rooted Go 7, and §20.5 item 3 accordingly proposes it as the completion test for a
Color 7 `driver_busy`. On this unit it never leaves zero:

```
idle trace    217 samples  all_frames_completed: {0: 217}   epdctask_status: {0: 217}
events trace  443 samples  all_frames_completed: {0: 443}
drag trace    706 samples  all_frames_completed: {0: 706}   (310 of them epdctask_status 11)
135 Hz trace 1769 samples  all_frames_completed: {0: 1769}  across two full-screen flashes
12 direct `cat status` reads at idle: 12 × all_frames_completed[0]
```

Roughly 3,150 reads, including a quiescent panel and mid-pass samples, all zero, parsed from the raw text and
separately confirmed by grep on the unparsed line. Two explanations remain open — the bit is not maintained
by this driver build, or it is only set on a path reached through `/dev/ebc` that `shell` cannot drive — and
telling them apart needs the root the rest of §22 does not. Either way the engineering consequence is
immediate and identical: **a Color 7 `driver_busy` written as `all_frames_completed == 1`, exactly as §20.5
suggests, would never clear on this unit.** The port is currently safe only by accident: `all_frames_completed`
appears nowhere in `epdbridge.c` (grep: zero occurrences). Do not implement §13's recommendation on the Color
7 profile until the rooted session shows the bit going to 1.

### 22.6 What is still open, and which half needs the reboot into ADB root

Answered here, off the unit as shipped: video path vs frame counter (22.3), the first full-pass duration
(22.4), whether the recommended completion bit exists (22.5), and the sampling method (22.2).

Still needing `/dev/ebc`: the 128-slot per-waveform frame table (§20.5's main request, now readable at 80-135
Hz once something can *send*), the real per-waveform `busy` durations to replace 533 ms, temperature 14-vs-1
(§20.3), and whether the panel really runs 600 Hz internal against a 90 Hz scan. `cut_frame_num` currently
reads 3, `debug_level` 0, `time_test_level` 0, `update_disable` 0 — all four are `-rw-r--r--` and would be the
first things to set on a rooted unit, which is precisely why this session wrote to none of them.

Unit left as found: `mWakefulness=Awake`, `screen_brightness 102` (never written), focus returned to
`com.onyx/.reader.main.ui.MainActivity`, no settings writes, no partition writes.

## 23. The SEPolicy answer, read off the unit with no root and no reboot (2026-12-05)

§22.6 and the handoff both left the same question for a glass/root session: *is the daemon's domain allowed
rw on `/dev/ebc`?* It turns out to be answerable from the running unit as shipped, because Android's policy
sources are **world-readable files on the partitions**. Pulled with `adb shell cat` (a plain `adb pull` of the
same paths silently produced nothing — see §23.4):

| file | bytes | `epdbridge` | `ebc_device` | `onyx` |
|---|---|---|---|---|
| `/vendor/etc/selinux/vendor_sepolicy.cil` | 731 993 | **0 hits** | declared + 2 rules | several |
| `/system/etc/selinux/plat_sepolicy.cil` | 1 817 735 | 0 | 0 | 0 |
| `/system_ext/etc/selinux/system_ext_sepolicy.cil` | 171 293 | 0 | 0 | 2 |
| `/product/etc/selinux/product_sepolicy.cil` | 49 342 | 0 | 0 | 49 |
| `/vendor/etc/selinux/precompiled_sepolicy` | 832 700 | (binary, not queried — the CIL above is complete for vendor) | | |

### 23.1 `/dev/ebc` is a two-domain device

`ebc_device` is declared at `vendor_sepolicy.cil:2176` (`roletype object_r ebc_device` at 2177) and is
granted access in **exactly two rules**, both `(chr_file (ioctl read write map open))`:

```
7519: (allow charger_30_0 ebc_device (chr_file (ioctl read write map open)))
7605: (allow surfaceflinger_30_0 ebc_device (chr_file (ioctl read write map open)))
```

(`_30_0` is the versioned alias the vendor policy uses for the platform type at mapping version 30, i.e.
plain `charger` and `surfaceflinger`.) Nothing else — not `system_server`, not `init`, not `shell` — is in
the list, which matches the live denial §22 measured (`avc: denied { write } … scontext=u:r:shell:s0
tcontext=u:object_r:ebc_device:s0`).

### 23.2 There is no `epdbridge` domain on this product

`epdbridge` appears **zero times** in all four policy sources. The Go 7 Color's daemon domain is a Buildroot
artifact of *that* product; the Color 7's vendor never carried it over. Consequences, in order of
importance:

1. **The vendor-sanctioned install story from the handoff is dead as written.** An init service with
   `seclabel u:r:epdbridge:s0` would fail at `setexeccon` — the context does not exist in the loaded policy,
   so init refuses the service, it does not run it unconfined. Adding the domain means shipping policy,
   which means writing `vendor`/`odm` (forbidden: rule 3, and `vendor` is where the panel drivers live).
2. The only pre-existing domain with the `/dev/ebc` grant is **`surfaceflinger`** — which is exactly the
   `caller=RenderEngine` shape §20 saw in the driver's own sysfs. So the vendor's colour path is
   *framework → SurfaceFlinger → `/dev/ebc`*, and any out-of-process injector is by design outside the ACL.
3. For a dev session the practical route is therefore **not** "borrow the vendor domain" but "run as a task
   the kernel lets through anyway" — see §24.

### 23.3 The second injection path is app-only, and `shell` is not one of them

`/dev/onyx/epdc-listener` (the JSON FIFO of §20.6, labelled `onyx_listener_file` by
`/dev/onyx(/.*)?` in `vendor_file_contexts`) is writable by: `system_server_30_0`, `platform_app_30_0`,
`priv_app_30_0`, `system_app_30_0`, `gmscore_app_30_0`, `permissioncontroller_app_30_0` and `oec_service`
(the last three as `fifo_file (write getattr open)` plus `file (write create)` on the dir).
**`untrusted_app` and `shell` are absent.** So a sideloaded helper APK cannot use the listener either — the
FIFO is reserved for apps that live in system partitions, which is the same wall as 23.2(1).

Also new here, and unexplained: `product_sepolicy.cil` declares a Boox domain **`onyx_shell`** with entrypoint
`onyx_shell_exec` and full rw on `onyxconfig_file`, transitioned to from `init`:

```
(allow init onyx_shell (process (transition)))
(allow onyx_shell onyx_shell_exec (file (read getattr map execute open entrypoint)))
(allow onyx_shell onyxconfig_file (file (ioctl read write create getattr setattr lock append map unlink rename open …)))
```

What binary carries `onyx_shell_exec`, and whether an rc file starts it on this SKU, is **not** established —
nor does it hold the `ebc_device` grant, so it is not an escape hatch for pacing work. Recorded so the next
session does not mistake it for one.

### 23.4 Two host-side traps found doing this

* `adb pull /system/etc/selinux/plat_sepolicy.cil .` exits non-zero and writes **nothing**, while
  `adb shell cat <same path> > file` returns the real 1 817 735 bytes. Use `cat`, and assert the byte count.
* `sesearch`/`sesearch`-equivalents are not installed here (`setools` is not a brew formula). Do not reach for
  a binary-policy parser while `vendor_sepolicy.cil` is sitting there as 732 KB of **readable text**: grep the
  CIL, and keep `precompiled_sepolicy` as the authority to diff against only if the CIL grep is ambiguous.

**Nothing was written to the unit in this section.** Reads only: `ls`, `cat`, `getprop`, `pm path`,
`settings get`, `/proc/modules`.

## 24. Root ladder step 1: the tool is chosen and dry-run verified offline (2026-12-05)

The handoff's ladder step 1 said "a patched stock boot — **tool not yet chosen**", and §18 asked that a
working recipe be written into these docs *as part of attempting it*. The tool has now been chosen and the
whole pipeline run end-to-end **on the host, against `stock/boot.img`, with no device command at all**.

**Choice: KernelPatch 0.13.9** (`kpimg-android`) driven by `kptools`, not Magisk and not KernelSU.
Reasons, each checked rather than assumed:

| option | why it is not the pick |
|---|---|
| Magisk / `magiskboot` | needs a ramdisk patch (this boot has a real CPIO ramdisk, 1 149 707 B) and `magiskboot` is not installed; KernelPatch leaves the ramdisk byte-identical |
| KernelSU 3.x (LKM) | needs `ksu.ko` built against this kernel's source — the tree is gone from `/tmp/kc` and is not in this repo |
| **KernelPatch** | patches the stripped kernel image directly; needs nothing but the boot image, and gives SELinux transparency without any policy file |

### 24.1 The feasibility gate, passed: the stripped kernel still yields its symbols

`CONFIG_KALLSYMS` is on and the tables are in the image, so `kptools` recovers everything it hooks (it needs
no source and no System.map — which is why the loss of `/tmp/kc` does not block this):

```bash
cd /tmp/c7rs/KernelPatch/tools && cmake -S . -B build -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_FLAGS="-I$PWD/kpinc" && cmake --build build -j4   # see the gotcha below
./build/kptools unpack stock/boot.img        # header v2, page 4096, GZIP kernel → 60 547 584 B
./build/kptools -d -i kernel                 # 116 769 symbols; _stext, commit_creds, prepare_kernel_cred
```

Build gotcha, so nobody rediscovers it: `tools/` `#include "preset.h"` but does not add `kernel/include` to
the path. **Copy** `kernel/include/preset.h` into a private dir and add only that dir — putting
`kernel/include` on the include path shadows the SDK's `stdint.h` and dies on `typedef redefinition`, and a
*symlink* there makes `cp` fail later through the dangling link.

Symbols `kpimg` resolved on this kernel (`kptools -p` output, offsets from `_stext`):
`rest_init` `0x01280860`, `kernel_init` `0x01280940`, `copy_process` `0x0003b968`, **`avc_denied`
`0x0043ae88`**, `slow_avc_audit` `0x00439df8`, `input_handle_event` `0x009209a8`, `paging_init` `0x034482c8`.
It reported **no CFI handler symbols** (`report_cfi_failure`, `__cfi_slowpath*`) — this is a clang-10 4.19
build with **no kCFI**, which removes the "random reboots on any kpatched page" failure mode that KernelPatch
warns about for Android 13+ GKI kernels. That is the single biggest reason this device is a better KernelPatch
candidate than a modern one.

### 24.2 The patched image, and how it was verified

```bash
curl -sSL -o kpimg-android https://github.com/bmax121/KernelPatch/releases/download/0.13.9/kpimg-android  # 299 312 B
kptools -p -i stock/boot.img -k kpimg-android -S <superkey> -o /tmp/c7rs/boot_kp.img
```

`-S` (root superkey, stored as a hash, key changeable at runtime) mirrors what APatch's own `boot_patch.sh`
does; the plaintext key used for the lab image is `bookedos7`, hash `84b12702862405f5…` — it protects nothing
except a physically-connected USB session on a lab unit, and a future session needs it to run `kpatch`.

Verification was done by unpacking the output, never by trusting the tool's exit code:

* `kptools unpack boot_kp.img` → kernel **60 850 608 B** (stock 60 547 584 B; the +303 024 is `kpimg` + patch
  trampolines).
* `kptools -l -i kernel` → `patched=true`, `version=0xd09`, `config=android,release`, `arch=arm64`,
  `root_superkey=84b12702…`, `[extras] num=0`.
* the repacked `banner=` line is **byte-identical** to `/proc/version` read off the live unit
  (`4.19.157-perf-g9166c6b52b21-dirty … #36 SMP PREEMPT Thu May 14 15:14:53 CST 2026`), which also proves
  `stock/boot.img` (sha256 `8eabd804e9a893bd…`, re-verified against `downloads/goc7/SHA256SUMS`) **is the
  kernel this unit is running**, slot `_a`. That was an assumption before today.
* repack preserved AVB (`Preserved original AVB metadata at offset 38363136`) and left `second`/`recovery_dtbo`
  at 0 as found.

### 24.3 The userspace helper, without the NDK that §17 lost

No root *binary* has to be compiled: APatch 11289's APK ships the KernelPatch CLI as an installable lib.

```bash
curl -sSL -o apatch.apk https://github.com/bmax121/APatch/releases/download/11289/APatch_11289_e5b8618_HEAD-release-signed.apk
unzip -oq apatch.apk "lib/arm64-v8a/*"     # libkpatch.so 36 312 B (ELF aarch64 PIE), libapd.so, libbusybox.so, assets/kpimg
adb push libkpatch.so /data/local/tmp/kpatch && adb shell chmod 755 /data/local/tmp/kpatch
/data/local/tmp/kpatch <superkey> -c 'id; getenforce'          # root shell, no su domain needed
```

Why this is enough for our purpose, from `kernel/patch/common/accctl.c`: KernelPatch inline-hooks
`avc_denied`, and for any task carrying its `task_ext.sel_allow` flag it fills the decision with
**`avd->allowed = 0xffffffff`** (and `slow_avc_audit` returns silently, so no avc spam). `kpatch -Z <ctx>`
docs in the binary say a non-existent context "bypass all selinux permission". So §23's ACL problem — no
`epdbridge` domain, `ebc_device` held only by `charger`/`surfaceflinger` — is **moot for a measurement
session**: the task is permitted by the hook, and policy on the partitions is never touched. KernelPatch also
hooks `input_handle_event` for its superkey-entry combo; harmless for panel timing, but worth remembering if
a pacing run ever shows odd input behaviour.

### 24.4 The attempt ran (2026-12-05 ~13:13) and it killed the RAM-only plan

The unit came back (charger + power button, by the owner), was confirmed healthy — `sys.boot_completed=1`,
slot `_a`, Enforcing, `id -u` 2000, `uname -r` unchanged — and `kpatch`/`apd` were pushed to
`/data/local/tmp` and confirmed to execute. Then the first `fastboot` command ever issued on this unit:

```
$ fastboot devices
ADB_SERIAL         fastboot                       # came up in 8 s from `adb reboot bootloader`
$ fastboot boot downloads/goc7/root/boot_kp.img
Sending 'boot.img' (98304 KB)                      OKAY [  2.262s]
Booting                                            FAILED (remote: 'unknown command')
```

**So §5 ground rule 4's original claim was right and §18's doubt was wrong: this LK's fastboot has no `boot`
command.** The image transferred fine (the download path works, `max-download-size: 789915648`) and the
bootloader rejected the *verb*. `fastboot reboot` afterwards returned the unit to stock Android in ~30 s,
so the test cost nothing and changed nothing.

Three zero-write root routes were then tried, in order of preference, and all three are closed on evidence:

| route | result |
|---|---|
| `fastboot boot` (RAM) | **`FAILED (remote: 'unknown command')`** — LK has no `boot` verb |
| `adb root` | **`adbd cannot run as root in production builds`** — measured `ro.debuggable=0`, `ro.secure=1`, `ro.build.type=user`. (Build is `test-keys`, which is *not* what gates this.) |
| recovery-mode adbd (would run as root, and our host key is already authorised on the unit) | **`device unauthorized`** — recovery came up at `ADB_SERIAL unauthorized` and never became authorised. §5's "no e-ink consent UI" claim is now *measured*, not inherited; on an FBE unit recovery does not have `/data/misc/adb/adb_keys` available to it. It did exit recovery by itself into Android a minute later (`bootreason=recovery`). |

Consequence, stated plainly because it changes the decision in front of the owner: **KernelPatch on this
device cannot be tried without writing a boot partition.** There is no RAM-boot path, no root-debuggable
adbd, and no usable recovery shell. That is the whole of the option set.

### 24.5 The lowest-risk way to write a boot partition, if the owner approves one

Rule 3 says flashing is not authorised by "go ahead", so this is a proposal, not a plan of record. But the
obvious target is the wrong one: **do not `fastboot flash boot_a` — `boot_a` is the only copy of the running
kernel and is not in the OTA.**

Flash the **inactive** slot instead, and leave `boot_a` byte-intact:

```bash
fastboot flash boot_b downloads/goc7/root/boot_kp.img   # boot_a untouched
fastboot --set-active=b && fastboot reboot
# if it does not come up:
fastboot --set-active=a && fastboot reboot              # back to the untouched stock kernel, no image write
```

Why this is the shape to argue for: the revert is a **slot-metadata flag**, not a re-flash, so a bad patched
kernel costs a reboot rather than depending on the stock image re-flashing cleanly. Before doing any of it,
read the A/B metadata (`fastboot getvar all` is read-only) to confirm what is actually in slot `_b` and
whether the bootloader auto-falls-back on repeated boot failure (`slot-retry-count`) — neither is known yet.

Residual risks that stay on the record whatever gets chosen: `vbmeta` is already unlocked
(`flash.locked=0`, `verifiedbootstate=orange`) so AVB will not block a modified boot (that is in our favour),
but a kernel that panics very early on an e-ink device shows nothing on screen, and **EDL is not a way back**
(no SM6225/Onyx loader in `downloads/edl/loaders_index.txt`). Recovery for a hard failure is therefore
physical power-cycle plus slot flag only.

### 24.6 State as left

* `boot_a`, `boot_b`, `vbmeta`, `dtbo`, `recovery`, `persist`: **not written, not once, in any session.**
* On the unit: `/data/local/tmp/kpatch` (36 312 B) and `/data/local/tmp/apd` (3 728 240 B), both `755`,
  both inert without a patched kernel — harmless, and they survived the recovery excursion.
* On the host: `downloads/goc7/root/` holds `boot_kp.img` (sha256 `09b21097d3404073…`), `kpatch`, `apd`,
  `kpimg-android`, `kptools`, the five policy files, and `SHA256SUMS`.
* Unit: slot `_a`, stock, Awake, Enforcing, `uid 2000`, nothing left running.
* The sequence prepared for the unit, in order, is: push `kpatch` → `adb reboot bootloader` →
  `fastboot boot /tmp/c7rs/boot_kp.img` → verify `id`/`getenforce` → then, and only then, the §20.5
  `stress_wave` sweep, `dmesg` for wave ids, and the 128-slot frame table.
* **Do not `fastboot flash` anything.** `boot_a` is not an OTA partition (§18), so `stock/boot.img` is the
  only restore asset for it; and EDL is not a safety net (no SM6225/Onyx loader in
  `downloads/edl/loaders_index.txt`).
* **2026-12-05 ~13:05, the unit dropped off the bus by itself.** Between two read-only `adb shell` commands
  it stopped enumerating as `ADB_SERIAL` and now sits stable at **USB VID `0x05c6` PID `0x9008`
  (`QUSB_BULK_CID:043A_SN:SAHARA_SERIAL`) — Qualcomm EDL / download mode**. No write, no `fastboot` command, no
  boot command and no patched image was ever sent to it; the last successful command was
  `cat /system/etc/selinux/plat_sepolicy.cil`. Leading hypothesis is the battery: §17 already recorded
  *discharge-while-charging* plus idle watchdog reboots on this unit, and a 9008 enumeration with the battery
  too low to complete a boot looks exactly like this. Recovery is physical and non-destructive: leave it on
  the charger, then a long power-button hold. **Nothing may be flashed over EDL.** No `edl` command has been
  issued. Artefacts for a root session stay staged on the host: `/tmp/c7rs/boot_kp.img`, `/tmp/c7rs/kpatch`
  (the push of these to the unit **failed** — they are *not* on the device).

---

## 25. The front light is not ours on this panel, and Palma's mirror was dimming it (2026-12-05, rooted)

Root arrived by a different road than §24 planned: the unit came back with **Magisk 31.1** already
installed by its owner (`31.1:MAGISK:R`, `/data/adb/magisk`, one module `boox-ams-fix`). `su` gives
`uid 0` in `u:r:magisk:s0` and `/dev/ebc` (`crw------- root root u:object_r:ebc_device:s0`) opens with
no avc denial, so **§23's SEPolicy wall is a no-root answer and does not apply to a rooted device** —
and §24's boot-image patch was never needed: `boot_a`, `boot_b`, `vbmeta`, `dtbo`, `recovery` and
`persist` remain unwritten, slot `_a`, `verifiedbootstate` orange.

### 25.1 The mirror is wrong here, and the way it is wrong is a dimming

`frontlight_tick` mirrors Android's backlight node into the two Onyx channels and writes the Android
setting back. On the Go 7 that is coherent, because the node it mirrors is inert by that code's own
description — `epdbridge.c:6493`: `panel0-backlight` is 0..255, "what Android's slider drives (a dead
DSI backlight)". On the Color 7 the same node is **live and owned by the vendor framework**, so the
value the mirror reads is a curve output rather than the user's level:

```
settings system screen_brightness                 102   the owner's chosen level
/sys/class/backlight/panel0-backlight/brightness   13   what the framework actually applied
cold_of_android(13)                                 4   what we then wrote to onyx_bl_br
onyx_bl_ct                                          0   we forced the warmth out
dmesg: frontlight android=102 -> cold=17 / android=13 -> cold=4, trading places every 3-6 s
```

A lamp alternating between 12 % and 53 % of full every few seconds is what the owner saw as "the light
seems to dim quickly". §5's panel facts already said why: the backlight is **`bl_ctrl_dcs`, 0..255**
behind Onyx's 0..32 sysfs, and `panel0-backlight` is the DCS-side node. (Naming, since the code carries
three profiles: this is the **Go 7** comparison — `enum { DEV_GO7, DEV_PALMA1, DEV_GOCOLOR7 }`, and
Palma1 is a different, 1648x824 machine. An earlier draft of this section said "Palma", and commit
`5701817` repeated it; the mirror's premise comes from the Go 7 work.)

### 25.2 Ownership, measured with the bridge stopped

* Walking `settings system screen_brightness` 255 → 200 → 128 → 64 → 16 → 1 moved `onyx_bl_br` and
  `onyx_bl_ct` **not at all** (they held 4 and 23). Android's setting is not the lamp path on this unit.
* A direct write to the two channels lands and is visible: 0/0, 32/0, 0/32, 16/16, each read back.
* Sleep drives both to 0/0 and wake restores 24/23 **with us doing neither**.

So the device has a working vendor lamp path, and there is no readable source for the level the mirror
wants. `lamp_mine()` returns false on the Color 7 (commit `5701817`): `frontlight_tick` returns before
it reads anything and both sleep and wake leave the channels alone. The brightness and warmth keys still
write the nodes directly — that is the path measured good — so an owner action moves the light and
nothing else does, until this device's own level source is found.

**A claim of mine that was wrong, recorded so it does not get re-inferred:** I asserted that this repo's
plan named `lcd_power` as the lamp and that `onyx_bl_br`/`onyx_bl_ct` were Palma leftovers. `grep` finds
`lcd_power` **nowhere in the repo**, and `GO-COLOR-7.md:53` had the Onyx nodes at `max_brightness 32`
and §5's `bl_ctrl_dcs` note all along. The plan was right; the claim was mine, and it came from
summarising rather than reading.

Still open, and it needs eyes: whether the 0 → 32 → 0, /32, 16/16 test blink was actually visible on
the glass. Every number above is a sysfs read.

## 26. A boot install that never touches `boot` (2026-12-05)

`tools/epdbridge/gocolor7/` installs the daemon as a Magisk module: `module.prop`, `service.sh` (waits
for `sys.boot_completed`, bounded at 180 s, refuses a second daemon, starts the binary, hands the
lifetime to a detached watcher) and `supervise.sh` (restarts a dead daemon, five times per boot, stops
when the off switch appears), driven by `install.sh` with
`stage | --status | --start | --stop | --logs | --remove | --reboot`.

* **No boot write.** `/data/adb` is not reachable by an OTA and `--remove` deletes every trace, which is
  the whole difference from the §24 one-way door. No `sepolicy.rule`: the Magisk domain already opens
  `/dev/ebc`.
* **The binary lives outside the module folder** (`/data/adb/gocolor7-epdbridge/epdbridge.c7`) and
  `install.sh` stops unless its sha256 equals what this repo built — a module reinstall must not leave a
  stale daemon running. Everything is `chown`ed `root:root`, because `adb push` lands files as `shell`
  and a boot script any adb session can rewrite is a local root.
* **Emergency off needs no root**: `adb shell touch /data/local/tmp/epdbridge.off`, and both scripts
  check for it before starting.

Three device facts, each of which broke a first draft:

1. **toybox `wait -n` does not exist and returns rc 0 anyway.** A wait-based supervisor therefore
   "waited", got 0, concluded the daemon had stopped cleanly, and quit without ever supervising.
   `kill -0` is not a probe either (toybox prints usage). Liveness is `pgrep -x` on the daemon's name.
2. **init restarts `adbd` on this unit about every 32 s and `libprocessgroup` kills its cgroup** (six
   `Service 'adbd' ... received signal 9` in one dmesg, 32.0 s apart, with `service.adb.root=1`). This is
   a hazard to keep in mind for anything started from an adb `su` session — but it is recorded here as an
   observation, **not** as the cause of the deaths above: those turned out to be mine, a `pkill` in a
   measurement script plus the broken pattern of the next item. The daemon, started from adb in
   `u:r:magisk:s0`, was seen to run for over ten minutes straight across several of these restarts (its
   cgroup is `memory:/apps`, not adbd's), so no case has been made that a boot-started daemon would be
   more durable than this one. What a boot proves is *persistence across power-cycling*, nothing more.
3. **`pgrep`/`pkill` match the command line that carries them.** The module id is `gocolor7-epdbridge`, so
   the script is `.../gocolor7-epdbridge/supervise.sh`; a pattern of `gocolor7/supervise.sh` matches
   nothing — it reported a live watcher as dead, let six pile up, and would have had `--stop` say
   "stopped" while the watcher restarted the daemon five seconds later. Detection is a pidfile plus a
   cmdline check on that pid now, and every pattern that must not self-match has a bracketed dot.

Measured: sha verified and module enabled; daemon live from the module path in `u:r:magisk:s0`; `kill -9`
on the daemon produced a new pid within 9 s (`watch: no daemon; starting again`); `--stop` held both down
for 14 s and the watcher logged `off switch present, supervisor exiting`.

**Not proven: that it comes up by itself.** Persistence needs a boot, and `install.sh` does not reboot
unless `--reboot` is asked for.

## 27. What actually confirms an update on this panel: the marker round-trip, not the supply (2026-12-05)

`--frame` on this unit ends with `sent, not confirmed (panel frames 27098 -> 27185)` and, per attempt,
`ioctl N: supply never switched on`. That is a **false negative, not a failed write**: the shipped gate
decides "driven" from the panel supply switching on, and it looks for it in the kernel lines
`fp9931_display_enable` / `fp9931_display_disable` (`epdbridge.c:5322-5323`). `fp9931` is not this
board's PMIC — the Color 7's panel regulator is a **MAX17135** (§4, `max17135@48`, and the driver's own
`Unable to get VCOM regulator`) — so those two lines can never appear in this kernel and the gate can
never be satisfied here, however well the glass is being driven.

### 27.1 The signal we already have: our own marker, echoed by the kernel

The bridge stamps every update with `magic = update_marker`, and this driver logs it:

```
epdc_ioctl(): SET_EBC_SEND_UPDATE -- magic[5001] [x=0 y=0 w=1264 h=1680]!flags = 0x0!
onyx_epdc_put_last_image(): layer_buffer ion fd[138] map vaddr[000000006c821089]!
```

`km_parse` already parses it (`epdbridge.c:5321`, `sc_on_send`). The question is whether anything *else*
on this device emits it. Measured with the bridge and its watcher stopped, `/dev/kmsg` streamed to a
file, and the phases delimited by sentinel records written into `/dev/kmsg` itself — with a real reader
app on screen, focus confirmed (`mCurrentFocus=Window{… org.koreader.launcher/…MainActivity}`):

| window | records | `SET_EBC_SEND_UPDATE` | `put_last_image` | `waveform_clean` |
|---|---|---|---|---|
| idle, 12 s | 26 | **0** | 0 | 3 |
| ko Reader, 10 slow swipes, 20 s | 19 | **0** | 0 | 0 |
| our three `--frame` sends | 165 | **3** | **3** | 3 |

The vendor UI refreshes this panel without ever logging `SET_EBC_SEND_UPDATE`. **The marker round-trip is
ours alone**, so it is a legitimate confirmation that the kernel took our update — which is exactly what
`--frame` should be claiming on this device, instead of borrowing a Palma PMIC's log line.

### 27.2 What it must not be confused with: `waveform_clean_work_handler` is not ours

Each of our full-screen sends is followed by `waveform_clean_work_handler(): will release
work_waveform_desc.` at **0.484 / 0.484 / 0.485 s** (first run) and **0.489 / 0.492 / 0.490 s** (second).
That looks like a completion edge and nearly is one, but the same line appears **3 times in a 12 s idle
window with no bridge running**, and under the running daemon 9 updates produced 8 cleans with
partial-update gaps of **avg 0.378 s, min 0.001 s, max 0.524 s** — a 1 ms gap means the clean belongs to
the *previous* update. So "the next clean after my send" is not a per-update completion test. What the
number is good for is pacing: **about 0.49 s from ioctl to waveform release for a full 1264×1680 pass**,
against the uncalibrated ceiling the profile currently costs every update at (§20.5, and the daemon says
so on every start: `waveform pacing is UNCALIBRATED on this panel`).

### 27.3 The other candidates, and why none of them work today

| candidate | on this unit |
|---|---|
| `all_frames_completed` (`/sys/class/sepdc/debug/status`) | stuck at 0 across ~3 150 reads (§22.5) |
| `update_snapshot` | mode `--w-------`: **write-only**; root cannot read it back |
| `submit_upd_work` | `Permission denied` even as root |
| `panel_last`, `panel_clean` | hold `ok` before and after our sends: they do not move |
| the frame counter (`ebc_frames`) | counts composer frames, not our paint: 27 098 → 27 185 while our three updates went out |

So the Color 7 gate has one honest rung today — *the kernel echoed our marker* — and no measured rung for
*the glass finished*. Building the second one is the open item; `--frame` should report acceptance and stop
short of claiming more. (Done in §28 the same day.)

### 27.4 Four measurement traps on this kernel, each of which produced a wrong number first

1. **A fresh `cat /dev/kmsg` replays the whole ring buffer.** Windowing by record count gave a 20 s "idle"
   phase containing 232 `SET_EBC_SEND_UPDATE` lines that had been sent an hour earlier. Phases must be cut
   by records written at the edges (`echo "ZZ PHASE idle" > /dev/kmsg`), not by counts.
2. **`/dev/kmsg` timestamps are `CLOCK_MONOTONIC`, `/proc/uptime` is boottime** — about 3 100 s apart on
   this unit, so windowing by uptime selected *nothing* (three phases, zero records each).
3. **The ring saturates** (9.4 MB read in one go), so `dmesg | tail -n +N` returns only the newest burst.
4. **`pkill -f epdbridge.c7` inside `su -c "…"` matches the command line that carries it** and kills the
   script running it. Use `-x`, or a bracketed pattern. This is the same class of bug as §26's watcher
   check, and it is worth assuming of any `pgrep`/`pkill -f` in a one-liner here.

## 28. `--frame` now confirms on Color 7 terms (2026-12-05), and what that took

Following §27 up: `frame_main` had one rung — wait for `fp9931_display_enable` followed by
`fp9931_display_disable`, and call the frame driven if the supply stayed on ≥ 0.45 s. That is the Go 7's
PMIC. On this board the two lines never appear, so the attempt loop ran all three tries, printed
`supply never switched on` three times, and returned `sent, not confirmed` for a frame that had been
taken (three `SET_EBC_SEND_UPDATE`, three `put_last_image`).

The Color 7 branch now accepts the round-trip of our own marker and claims nothing beyond it:

```
epdbridge: --frame: ioctl 1: the driver took our update (magic[5001], 0 panel frames)
epdbridge: --frame …: taken by the panel driver (the drive itself is not measurable on this board)
```

Three rules went into that one line, each because it was wrong without it:

1. **The echo must be *ours*.** `update_marker` starts at 5000 in every process, so a daemon running
   beside a hand-run `--frame` is answering its own 5001 while we wait for ours. The gate therefore
   requires the echoed value both to equal what this attempt stamped and to have *moved* since just
   before the send. That removes an answer already sitting on the ring; it does not remove a live
   concurrent sender, so:
2. **A second bridge process makes the answer unknowable, and then nothing is claimed.** `other_bridges()`
   counts `/proc/<pid>/comm` matches, and if it finds one the run prints why and reports
   `sent, not confirmed` rather than guessing. Measured, daemon up:
   ```
   epdbridge: --frame: 1 other epdbridge process(es) running: every bridge numbers its
     updates from 5000, so a driver echo of our number may not be our update. …
   epdbridge: --frame …: sent, not confirmed (panel frames 28315 -> 28315)
   ```
   It sends once and stops: resending cannot make an echo any more ours. `comm`, not the command line,
   because the `su -c` line that runs `--frame` contains `epdbridge --frame` and counts itself (§27.4).
3. **The summary line says what was observed, per device.** "on the panel" stays reserved for a device
   where the drive was seen; here the sentence ends at the driver.

`0 panel frames` in the accepted line is not a contradiction: the counter counts composer frames, and
nothing was composing (§27.3). It is printed because it used to be the whole test, and a reader should be
able to see it is not doing any work here.

Build and suite as usual: 0 errors, the documented 95 warnings, 189 host cases 0 failed,
`epdbridge.new` 1 472 528 bytes sha `7fa9b581d2387a4d…`, which is what is installed and running
(`--status` says the same, and the running daemon's `/proc/<pid>/exe` points at that file).

### 28.1 What the running daemon costs when nothing is happening

`/proc/<pid>/stat` utime+stime, ten seconds apart, on the daemon the module starts:
**263 → 268 jiffies**, i.e. 0.05 s of CPU in 10 s ≈ **0.5 %** at 100 Hz (`ps` reports 3.3 % because it
averages over the process lifetime, startup refresh included). The untracked pre-existing binary that
was on this unit before this session sat at **97 %**; a watcher that restarts a daemon would restart
that one forever, so this number is worth having on the record next to the install.

### 25.1 It is quiet on the lamp now (checked against the installed daemon)

With the module's daemon running (`--status` green, sha `7fa9b581d2387a4d…`):

```
epdbridge: front light left to the device: this model's level source is not measured
           (the brightness and warmth keys still move it)
lamp-now:        br=24 ct=23 android=13
lamp-after-20s:  br=24 ct=23 android=13
```

`br=24` of 32 is the vendor's level, not the 4 the mirror was holding it at, and it does not move while
the daemon runs. The line appears once per daemon process (`static int said`), so seeing it three times
in `dmesg` means three daemons started — which is what had happened, not a repeating write.

## 29. "Suspend" does not happen on this unit; the transition to test is doze (2026-12-05)

The plan's T2c was "`/sys/power/state` suspend — does the vendor keep the panel quiet through it?" It
cannot be asked that way, because **this unit never enters kernel suspend**:

```
/sys/power/suspend_stats: success 0, fail 0, every failed_* counter 0, last_failed_dev empty
/sys/power/autosleep: off
/sys/power/state: freeze mem          (so the state exists; nothing has ever used it)
```

Those counters are since boot and the unit had been on and in use for hours. Pressing the power key puts
Android into **`mWakefulness=Dozing`** — an always-on/lock screen drawn without suspending — and the key
again returns it to `Awake`. So the transition that matters for the bridge, and the one its `screen_off`
and `sleeping` paths actually see, is **doze**, and that is what was measured instead.

### 29.1 The panel is quiet in doze, and our own freeze is what holds it

A 25 s window with the screen off, `/dev/kmsg` captured between two sentinels (the §27.4 method):
**640 records, one `SET_EBC_SEND_UPDATE`**. The bridge's half of that:

```
epdbridge: display off, panel frozen
epdbridge: waves in force: live=2 small=1 big=2 dither=0
```

One update across 25 s of doze is as quiet as this gets, and it is the behaviour we want: nothing is
being pushed at the glass while the screen is off.

### 29.2 Two things the bridge fights with Android while the screen is off

Fifteen seconds into the same window:

```
epdbridge: live wallpaper had been dropped, restoring it (fix 13)
epdbridge: accessibility service had been turned off, re-enabling it (fix 13)
```

Both are Go 7 repairs (the vendor used to drop them and the bridge puts them back — "fix 13"). On the
Color 7 in doze, Android turning the accessibility service off is *normal housekeeping for the low-power
state*, and re-enabling it is the bridge working against the thing the system was trying to do. Nothing
broke in the 25 s observed, but this is a battery-shaped question and it is the kind of thing that reads
as "the Color 7 drains differently" without ever naming itself. **Open item, not yet a fix:** the two
restorations should probably be suspended while `screen_off`/`sleeping`, and re-checked on the Color 7
profile specifically rather than assumed from the Go 7.

### 29.3 The per-profile clamp is firing on real glass

Also in that log, unremarkable at the time and worth stating:

```
epdbridge: color7: wave 12 has no entry in this panel's table, sent 2 (1 fixed)
```

`WAVE 12` is one of the modes §20.2's offline map says this panel's `.wbf` has no waveform for, and the
clamp refused it and sent a legal one instead — the §2 profile clamp doing its job under a real app's
demand rather than in the host cases.

## 30. The Go 7 installer will not refuse a Color 7 today (2026-12-05)

Ran the real installer from this repo against the unit on the cable — every step stopped at Quit, nothing
written. It gets all the way there now that `payload/` is staged (§ `installer-stage` commit):

```
[ok]  installer files complete                      (1311 files, payload.sha256)
      Fetch it now? (y/n) [y]:  [ok]  device loader fetched and checked
                                                        bkerler/Loaders@afb01ac1, sha 1eadbcd4c5e64d7f…
[ok]  USB ready
      1. Install … 6. Quit  →  Bye.
```

`bookedos.py --usb probe` while the Color 7 sits attached in adb mode:

```json
{"edl": false, "dump": false, "adb": ["18d1:4ee2"], "edl_count": 0,
 "adb_usb": {"id": "18d1:4ee2", "speed": "USB 2 (480 Mbit/s)", "hubs": 0}}
```

**That `edl: false` is the only thing standing between this kit and that unit.** Not a model check:

* `MODEL_CHECK = False` (`bookedos.py:130`), which is the documented "ships OFF until qualified on
  hardware".
* …and stricter than that: the check is not merely disabled, it is **never installed**. The kit passes
  `MODEL_OPT + GO7_MODEL` (`:1213`) and `GO7_MODEL = ""`, so the tool receives `--bookedos-model=`, which
  is falsy in `_edl_guards()` (`:796`), so the `sahara.upload_loader` wrapper that would compare
  `hwidstr`/`pkhash` is not applied at all.
* The guard that *does* run, Rule A (`expect`), compares the storage **maker:serial** of the connection
  against the unit the operation was started for. That is a same-session "a second device appeared
  mid-write" guard. It cannot tell a Go 7 from a Color 7 — it never looks at the model.

So the failure mode is open, not closed: put this Color 7 into 9008, start *Install BookedOS*, and the Go 7
Firehose loader is uploaded and the writes go ahead. Two hardware families, one tool, no identity test.
§7 already lists the Color 7's Sahara identity as wanted and destructive-ish; this is why it is wanted, and
it is more urgent than "wanted": the values recorded so far have never been reconciled either — §7 has the
Go 7's pkhash as `bdaf51b59ba21d8a`, while `bookedos.py:131` carries `hwid 0013f0e100000000 / pkhash
d40eee56f3194665` as "seen in this project's logs, not yet qualified".

In cost order, what closes it:

1. **Fail closed.** No qualified model → no real (non-dry) write, with a documented dev override. One
   value is already recorded and the guard's own comment says the values are unqualified — that should
   stop a flash, not skip the test.
2. **One short 9008 visit on this unit** (owner's go-ahead; §7 treats it as destructive-ish, and no loader
   is needed for the Sahara answers alone). That gives the Color 7's `hwid`/`pkhash`, which both selects
   its own `<hwid>_<pkhash>_fhprg.bin` out of the 883-file index at `downloads/edl/loaders_index.txt` and
   lets the installer refuse a kit built for the other family.
3. Reconcile the two Go 7 identities above before either goes into a "known models" list.
