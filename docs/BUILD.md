# Building BookedOS

BookedOS is assembled from a LineageOS 24 base image, our apps, our display engine and our resource overlays. The
build runs on macOS or Linux.

## Requirements

- JDK 21 (Android Studio's bundled JDK works) and the Android SDK build tools.
- Python 3.10 or newer.
- Docker, for the display engine (a static build in an Alpine container).
- About 40 GB free.

## Apps

Each app is a Gradle project under `apps/`:

```sh
cd apps/reader
./gradlew assembleRelease test
```

Shared UI code is in `libs/booked-ui`.

## Display engine

```sh
podman machine start                        # or docker; the client here is podman, docker is not installed
podman build -t bookedos-epd-builder -f builder.Dockerfile tools/epdbridge
cd tools/epdbridge/cleanbuild
podman run --rm -v "$PWD":/w -w /w bookedos-epd-builder \
    gcc -O3 -Wall -static-pie -I/usr/include/libdrm -o epdbridge.new epdbridge.c -lpthread
sh test/run.sh                              # 203 cases, exit 0 only when all pass
```

Build it as `epdbridge.new`: `.gitignore` ignores that name, and not `epdbridge`, so the plain name
leaves a 1.4 MB untracked binary in the tree. `gcc` is expected to be **quiet about errors and not
quiet otherwise** — the baseline on 2026-12-04 is 0 errors and 95 `-Wall` warnings (76 of them
`-Wmisleading-indentation`), none in the Color 7 profile block; diff against that rather than
expecting a clean build.

**`main` itself runs 4 red cases** as of the 2026-12-05 source snapshots (`BookedOS source snapshot`,
`3f2fc08`): the four `deep sleep` / `turn-off` cases call `sleep_deadline` with the interval in minutes
(`30`, `480`) while the daemon takes seconds, so `origin/main` measures **180 cases, 4 failed** on a
clean worktree. This branch is green because `8ffe34b` corrected those cases to seconds (1800, 28800);
the fix lives in the test, which is why a rebase over it re-breaks it if that commit is dropped. If
those 4 come back red after a sync, look for the minutes-vs-seconds arguments first. `sh test/run.sh` also runs inside this image (`podman run … sh test/run.sh`),
which is the run worth trusting: it compiles the same pure blocks with the musl gcc the product gets.
The Android NDK is **not** needed for the daemon; it was only ever wanted for `epdprobe.c`.

## Overlays

`tools/a17-overlay-build.sh <overlay>` builds one resource overlay from `overlays/`.

## The system image

`scripts/gsi/patch-aosp17.py` takes the LineageOS base image and the built parts, and writes the BookedOS system
image with a checklist of every step. Inputs it does not ship (the base image, the device's own firmware files) are
named by hash in the script and read from your machine; the build stops if one is missing or differs.

### BOOX Go Color 7 Gen 1 on Android 16

The Color 7 bring-up uses a pinned TrebleDroid Android 16 image and the BOOX 9661 vendor image
and waveform. Its builder takes an ADB **public** key for the test Mac. The r9 test package
includes the display bridge, the power-button sleep screen, Android brightness control, and
the **Front Light** app's warmth slider.

The bridge uses the Alpine build above. Image assembly requires `debugfs` and `e2fsck` from
e2fsprogs. To build the small Color 7 APK from source, use Android SDK Platform 36,
Build Tools 36.0.0, and a local Android debug keystore. Run from the repository root.

```sh
ANDROID_HOME=/path/to/android-sdk sh tools/epdbridge/gocolor7/sleep-ui/build.sh \
  /path/to/debug.keystore downloads/goc7/bringup/bookedos-front-light-local.apk
```

The image builder checks the exact hashes of the test binaries and firmware. The commands
below use the pinned r9 bridge and signed APK. Any changed input binary needs qualification
before its hash is pinned. A newly assembled package also needs its own installer pin if
its output hashes differ.

```sh
python3 scripts/gsi/build-gocolor7-test.py --android16 \
  --display-bridge downloads/goc7/bringup/epdbridge-warmth-test \
  --sleep-apk downloads/goc7/bringup/bookedos-front-light.apk \
  --frontlight --warmth-slider \
  downloads/goc7/bringup/trebledroid-a16-ci-20250617/system.img \
  downloads/goc7/waveform/eink_waveform.wbf \
  ~/.android/adbkey.pub \
  downloads/goc7/bringup/gocolor7-a16-display-r9.img

python3 scripts/gsi/pack-gocolor7-test.py \
  downloads/goc7/bringup/gocolor7-a16-display-r9.img \
  downloads/goc7/vendorimg/vendor.img \
  bookedos-installer/installer-files/payload/bookedos-image \
  downloads/goc7/bringup/a16-display-r9-slot-a
```

Use fresh output paths if the named artifacts already exist. The builder checks the ext4
image, and the packer verifies the slot-A logical partitions and writes the package manifest.
The installer accepts pinned packages. Flashing instructions, including the userdata-preserving
`--color7-upgrade` path from r8 to r9 and the separate stock-first install, are in the
[installer README](../bookedos-installer/README.md). Hardware findings and open verification
items are in the [Color 7 handoff](GO-COLOR-7-ANDROID16-HANDOFF.md).

### BOOX Go Color 7 Gen 1 on Android 17

The December 9 LineageOS 24 Pixel Tablet nightly supplies `system.img`, `product.img`, and
`system_ext.img` under `downloads/gsi/lineage-24-tangorpro-20261209/source/`. Generate the
allowlist from those images and use the previous BookedOS Android 17 image as a reference
for the GSI mount layout and neutral build properties.

```sh
python3 tools/gsi/lineage_allowlist.py --output downloads/gsi/lineage-24-tangorpro-20261209/allowlist
python3 tools/gsi/assemble_lineage.py downloads/goc7/bringup/lineage-24-tangorpro-20261209-assembled.img \
  --reference downloads/goc7/bringup/base-system.img \
  --allowlist downloads/gsi/lineage-24-tangorpro-20261209/allowlist/allowlist.tsv --size 3300M
python3 scripts/gsi/build-gocolor7-test.py --android17-boot \
  downloads/goc7/bringup/lineage-24-tangorpro-20261209-assembled.img \
  downloads/goc7/waveform/eink_waveform.wbf ~/.android/adbkey.pub \
  downloads/goc7/bringup/gocolor7-a17-20261209-boot-test.img
python3 scripts/gsi/pack-gocolor7-test.py \
  downloads/goc7/bringup/gocolor7-a17-20261209-boot-test.img downloads/goc7/vendorimg/vendor.img \
  bookedos-installer/installer-files/payload/bookedos-image downloads/goc7/bringup/a17-20261209-boot-slot-a
```

The boot builder pins the verified assembled input. A fresh assembly can change its hash, so
qualify any changed input before updating the pin. This offline package is for early-boot
diagnosis. The display bridge, sleep artwork, and front-light controls still need to be
ported and validated after Android 17 boots on the tablet.

On the Color 7 Gen 1, the December 9 bootstrap linker traps on `LDAPRB` at ELF
offset `0x5b664`. A separate diagnostic copy that substituted baseline acquire loads
then trapped on the LSE `CASAH` instruction at `0x513d8`. A source build targeting
the Color 7's Armv8-A CPU baseline is needed before another flash attempt. Both
faults were reproduced from stock Android without flashing.

For that rebuild, use a dedicated LineageOS 24.0 `tangorpro` source checkout on an
[x86-64 build host](https://lineageos.github.io/lineage_wiki/devices/tangorpro/build/).
After syncing the device trees, apply the
[Armv8-A patch](../tools/gsi/lineage24-gocolor7-armv8a.patch) to the GS201 device
repository. From the LineageOS checkout root, run:

```sh
git -C device/google/gs201 apply /path/to/bookedos-go7/tools/gsi/lineage24-gocolor7-armv8a.patch
. build/envsetup.sh
breakfast tangorpro
get_build_var TARGET_ARCH_VARIANT
get_build_var TARGET_CPU_VARIANT
m systemimage productimage systemextimage
```

The two variables should report `armv8-a` and `generic`. Expand the three
sparse images with the build host's `out/host/linux-x86/bin/simg2img`. Give the
directory of expanded images to both `lineage_allowlist.py` and
`assemble_lineage.py` with `--source`, and use the fresh allowlist for assembly.

The Armv8-A bootstrap linker passed a userspace smoke test from Android on the
Go Color 7. It resolved the rebuilt Toybox's dependencies and ran Toybox with
exit status 0. The boot builder accepts the assembled image whose bootstrap
linker matched the tested binary byte for byte. Build and pack it with the
commands above using distinct output paths for the Armv8-A candidate. Keep the
BOOX kernel and vendor image in the Color 7 package.

For the Android 17 fastboot fallback investigation, add `--early-boot-log` to
the Armv8-A boot builder, then shrink the output with `resize2fs IMAGE 539893`
and check it with `e2fsck -fn IMAGE` before packing. This fits the original
Android 16 r9 slot layout. The diagnostic install replaces only `system_a`.

The instrumented init writes numbered milestones to
`/metadata/gocolor7-a17-boot`. If Android returns to fastboot, enter EDL and
capture `metadata` before booting recovery. Replay the ext4 journal on a copy
of the capture if needed, then run
`debugfs -R 'ls -l /gocolor7-a17-boot' metadata.img`. The milestones bracket
APEX bootstrap and configuration and track later filesystem and zygote actions.
An empty capture can also mean init could not write to metadata.

The BOOX 9661 vendor partition declares SELinux policy 30.0. The LineageOS 24
image omits that mapping, which causes the pre-init policy compile to fail.
To build the diagnostic candidate, add
`--policy30-from downloads/goc7/bringup/gocolor7-a16-display-r9.img` together
with `--early-boot-log`, then shrink and pack it at the r9 size above.
The builder copies the two platform compatibility CIL files from the pinned
r9 image. The final candidate's combined policy compiles with the stock vendor
policy. The vendor's VINTF level 5 compatibility is a separate follow-up.

The policy 30.0 hardware test passed SELinux initialization and stopped in
`apexd-bootstrap`. For an APEX capture, compile the first-stage logger below
with `-DCOLOR7_APEX_SNAPSHOT` and pass the binary to the Android 17 boot builder
with `--apex-snapshot-helper`. This diagnostic runs the normal bootstrap
service, saves the kernel ring under `/metadata/apex/gocolor7-bootstrap.log`,
then requests a reboot to the bootloader. Use EDL to read the metadata
partition. This image is for a single diagnostic boot.

The APEX log identified `com.android.virt.apex` as the failed mount. Its
payload is EROFS and the BOOX kernel has no EROFS driver. Apply
[the ext4 patch](../tools/gsi/lineage24-gocolor7-virt-ext4.patch) in the
LineageOS checkout's `packages/modules/Virtualization` repository and run
`m com.android.virt` under the same Armv8-A build target. Pass the signed
`com.android.virt.apex` output to the Android 17 boot builder with
`--virt-apex`, alongside `--policy30-from` and `--early-boot-log`. Shrink
and pack it in the r9 layout. The successful-boot candidate omits
`--apex-snapshot-helper`, which would force a diagnostic reboot.

The first-stage diagnostic uses the stock BOOX boot ramdisk with a small static
Armv8-A wrapper for `/init`. It snapshots the kernel log to
`/metadata/gocolor7-first-stage.log` once first-stage init mounts metadata.
Compile `scripts/gsi/gocolor7-first-stage-log.c` with the LineageOS Clang toolchain:

```sh
clang --target=aarch64-linux-gnu -march=armv8-a -fuse-ld=lld \
  -O2 -ffreestanding -fno-stack-protector -nostdlib -static \
  scripts/gsi/gocolor7-first-stage-log.c -o first-stage-log
python3 scripts/gsi/pack-gocolor7-first-stage-boot.py \
  downloads/goc7/stock/boot.img first-stage-log /path/to/avbtool.py diagnostic-boot.img
```

The boot image builder preserves the stock kernel and device tree, verifies the
new AVB hash footer, and keeps the original init binary in the ramdisk. The
hardware test replaces only `boot_a` and uses the existing Android 17 system.
After a failure, capture `metadata` over EDL and extract the log with
`debugfs -R 'cat /gocolor7-first-stage.log' metadata.img`.

The hardware-verified Color 7 Android 17 upgrade package is
`downloads/goc7/bringup/a17-armv8a-r9-display-sleep-no-fade-r2-slot-a`.
It combines the Armv8-A base, BOOX policy and VNDK 30 compatibility, legacy device
rules, and the repaired tethering APEX with the Color 7 display features. For the
display configuration, supply the pinned sleep-hold bridge via `--display-bridge`,
then use `--frontlight --warmth-slider --frontlight-apk APK --sleep-artwork
--sleep-overlay OVERLAY_APK`. Build the fade overlay with
`COLOR7_FRAMEWORK_RES=/path/to/framework-res.apk sh tools/a17-overlay-build.sh gocolor7-sleep`
using the Android 17 base's framework resources. The assembler places the overlay in
the product partition embedded in `system_a`. The installer pins the verified output
and upgrades eligible test installations without wiping userdata. For stock-first
installation, pass `--android17-boot downloads/goc7/bringup/gocolor7-first-stage-kmsg-on-boot.img`
to the packer to add the verified boot companion. See the [installer
README](../bookedos-installer/README.md#go-color-7-gen-1-on-android-17).

For a share bundle, run `scripts/gsi/prepare-gocolor7-share.py` with the pinned
raw system image and its slot-A package. It removes the test host’s ADB key
and forced USB debugging from the image, then reports the new system and super
hashes. Pin those hashes in the installer before running
`tools/package-gocolor7.py IMAGE SUPPORT OUTPUT.zip`. The ZIP includes checksums
and installation instructions. Each recipient supplies the qualified programmer
and captures a recovery backup from their own tablet.

For a local Google apps test, download the
[November 27 MindTheGapps 17 ARM64 ZIP](https://github.com/MindTheGapps/17.0.0-arm64/releases/tag/MindTheGapps-17.0.0-arm64-20261127_104311)
and supply it to the Armv8-A boot builder with `--gapps /path/to/package.zip`.
The builder checks the ZIP's SHA-256 and copies its payload into the assembled
image's embedded product and system_ext trees. Install `fsck.erofs` on the
build host so the builder can extract the signed Play Services APK. The BOOX
kernel cannot mount the EROFS APEX that contains it, so the builder installs
the APK as a privileged product app. Give the image and slot-A package
distinct output paths. The larger GApps image requires a new logical
partition layout. The installer admits the layout change only for the pinned
GApps build and supported existing Android 17 installations.

## Releases

`tools/release/bookedos_release.py` builds signed update bundles and update lists. See its `--help`.
