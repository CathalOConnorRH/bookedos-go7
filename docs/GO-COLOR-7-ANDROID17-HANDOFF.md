# BOOX Go Color 7 Gen 1 Android 17 handoff

The Android 17 bring-up boots on the 64 GB Go Color 7 Gen 1. We restored the
tablet to BOOX build 9661, confirmed BOOX setup appeared, then ran the Color 7
installer from fresh EDL. It verified the writes, rebooted into LineageOS setup,
and mounted a fresh `/data`. This is a hardware-verified test build for this
model and stock baseline.

The current GApps development image was installed in place on that tablet with
userdata preserved. It verified the automatic sleep artwork, the browser over
Wi-Fi, the Quick Settings swipe and Back and Home gestures, and Play Store launch.
The GApps share image removes the development computer’s ADB authorization and
forced USB-debugging settings. It uses the same diagnostic boot image.

## What we verified

| Area | Result |
| --- | --- |
| Stock restore and fresh install | Verified on the 64 GB tablet with an unlocked bootloader and slot A. The fresh install saved the clean BOOX `boot_a` before writing the Android 17 diagnostic companion. Both operations erase userdata. |
| In-place upgrade | The installer verifies the source build, diagnostic boot image, and logical layout, then writes only changed blocks of `system_a`. The development images were upgraded on hardware without wiping userdata. A repeat against the same target makes no writes. |
| E-ink display | The Color 7 bridge starts after a guarded Qualcomm composer restart. The owner confirmed the physical display became visible, and the fresh install reached LineageOS setup with the bridge running. |
| Touch, colour, and Wi-Fi | Earlier tests confirmed real touch events and visible colour bars. Wi-Fi association and Android network validation passed on the development tablet after a staged networking update. Reconnect, sustained use, and the next share image still need testing. |
| Frontlight | On Android 17, brightness settings of 48 and 144 drove the cool channel to 11 and 22 out of 32. The **Front Light** app moved the warm channel from 0 to 16. The bridge turned the frontlight off in sleep and restored it on wake. |
| Sleep artwork | A short power-button press shows the book-and-moon artwork after the first unlock. We held the artwork through display-off and disabled Android’s screen-off fade. The owner confirmed that the image stayed clear on the physical panel. |
| Compatibility | The framework now declares support for stock BOOX SELinux policy 30.0 and VNDK 30. The verified build booted without the earlier Android System compatibility warning. |

The Wi-Fi password screen exposed a keyboard issue. LatinIME was enabled and
Android reported its window visible, but Android’s screenshot contained no
keyboard. Installing and selecting BookedKeyboard made the keyboard render on
the same password screen. The development tablet was fixed without a reflash.
Use the pinned `--keyboard-apk` builder option for the next image and verify
default keyboard selection on a fresh install.

Joining Wi-Fi also exposed an Armv8.1 instruction in `libnetdutils.so`.
`netd` hit `CASAL` in the DNS-over-TLS validation thread at `0x14d70`.
The [Color 7 netdutils patcher](../scripts/gsi/patch-gocolor7-netdutils.py)
replaces that instruction and the related `SWPAL` with Armv8-A exclusive
load/store loops, then signs and verifies the tethering APEX. The first staged update exposed additional Armv8.1 atomics in the TLS path.
The second update includes source-built Armv8-A `libcrypto.so` and `libssl.so`,
with their compiler-provided exclusive load/store fallbacks selected. The
owner confirmed Wi-Fi connects, and Android reported a validated network
with Private DNS still in Automatic mode. The verified APEX is
`downloads/goc7/bringup/tethering-dot-crypto/com.android.tethering.apex`.
It and BookedKeyboard need to be included and tested in the next share image.

Android’s native shade and navigation were also tested over USB. The bridge
was repeatedly disabling the shade while trying to run a theme script absent
from the Color 7 image. The updated bridge skips that pass. The image
builder now sets `qemu.hw.mainkeys=0` so SystemUI creates a navigation bar.
With Gesture navigation selected, injected swipes opened the shade, went back
from Front Light, and returned to Home. On the development tablet the bridge
and navigation-bar property were applied live for this test. Bake them into
the next image to retain them across reboot. Select Gesture navigation in
Android settings for edge Back and swipe-up Home. The old launcher workaround
also collapsed Quick Settings shortly after a swipe. The live configuration
now disables that workaround, and the next bridge build skips it when
Android owns the shade.

The display bridge uses a permissive SELinux domain for this test build.
Android still reports SELinux as enforcing overall. Before the first unlock,
Android can block the artwork activity and the tablet sleeps normally. Cover
and idle-timeout sleep continue through Android’s usual power handling. One
rapid repeat of power-button sleep timed out while waiting for the artwork.

## Build and installer

The LineageOS 24 base is built for Armv8-A with a generic CPU target. The build
uses the BOOX kernel, vendor partition, and waveform from build 9661. The
virtualization APEX uses ext4 for the stock kernel. The system also carries
the policy mappings, VNDK 30, legacy device rules, and the tested networking
APEX and BPF compatibility fixes. The existing diagnostic boot image preserves
the BOOX kernel and device tree.

The Armv8-A and ext4 patches are kept in [tools/gsi](../tools/gsi/), and both
were confirmed applied on the build VM. The updated build and packaging
sources are in `~/bookedos-go7-color7` on that VM. Keeping those patches in
BookedOS is sufficient for the current build. We can use a LineageOS local
manifest with forks of `device/google/gs201` and
`packages/modules/Virtualization` if we want `repo sync` to apply them
automatically later.

- Use the [Color 7 quick start](../bookedos-installer/COLOR7-QUICKSTART.md) for a shared bundle and the [installer README](../bookedos-installer/README.md#go-color-7-gen-1-on-android-17) for a source checkout.
- Use [BUILD.md](BUILD.md) for the LineageOS inputs, Android 17 image assembly, and share packaging. The [Android 16 handoff](GO-COLOR-7-ANDROID16-HANDOFF.md) records the earlier display bring-up.
- The GApps share artifact is `BookedOS-Go-Color-7-Gen1-Android17-GApps.zip`, with a companion `.sha256` file. The build VM stores both under `~/bookedos-go7-color7/artifacts/`. The archive contains the installer, system image, and boot companion. Each recipient supplies the qualified `sm6225.bin` programmer and uses a verified recovery backup from their own tablet.
- The loader on the tested unit refused its erase command. The installer fell back to writing zeros. That write alone took about 37 minutes per wipe, followed by verification. Keep the device connected until the installer verifies the writes and reboots.

## Remaining work

1. **Validate the share image on hardware.** Run its stock-first path from the ZIP, finish setup, confirm the normal ADB authorization flow, and reboot. Repeat touch, visible colour output, brightness, warmth, and sleep checks on that exact image.
2. **Exercise everyday use.** Test Wi-Fi association, reconnect after sleep, and sustained traffic. Check page keys, power and cover behavior, long idle sleep, and repeated sleep/wake cycles. Retest the artwork immediately after unlock and after a rapid wake-then-sleep cycle.
3. **Make the build repeatable.** Record the exact input revisions and hashes for the boot companion, bridge, VNDK, virtualization and tethering APEXes. Move the Armv8-A instruction fixes and old-kernel networking work into documented source builds where practical so a future update can regenerate the images.
4. **Review what is needed for wider distribution.** Replace the permissive bridge policy with tested access rules, review the diagnostic boot and logging defaults, and validate backup, recovery, and USB handling on the intended host platforms and any additional stock builds or storage variants.
