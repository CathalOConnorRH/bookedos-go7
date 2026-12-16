#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Build one resource overlay into overlays/<name>/build/<Apk>.apk, ready for tools/a17-overlay-push.sh.
#
#   sh tools/a17-overlay-build.sh booxos-systemui
#
# The link step needs the target's own resources on the include path, or a reference like
# @*com.android.systemui:drawable/x cannot resolve: android.jar for the framework, the device's own
# SystemUI.apk for SystemUI. Signed with the debug key, which is enough because packages on the
# system partition are parsed with skipVerify.
cd "$(dirname "$0")/.." || exit 1
D=${1:-booxos-systemui}
case $D in
  booxos-systemui) APK=BooxOsSystemUiOverlay.apk; EXTRA="-I reports/SystemUI-orig-device.apk";;
  booxos-framework) APK=BooxOsFrameworkOverlay.apk; EXTRA=""; BASE=reports/framework-res-device.apk;;
  booxos-launcher) APK=BooxOsLauncherOverlay.apk; EXTRA="";;   # never -I the launcher: an overlaid layout naming its ids crashed it (2026-10-12)
  booxos-settings) APK=BooxOsSettingsOverlay.apk; EXTRA="";;
  booxos-rotation) APK=BooxOsRotationOverlay.apk; EXTRA="";;
  gocolor7-sleep) APK=BookedColor7SleepOverlay.apk; EXTRA=""; BASE=${COLOR7_FRAMEWORK_RES:?Set COLOR7_FRAMEWORK_RES to the Color 7 Android 17 framework-res.apk};;
  # CP4A (QPR2, Pixel UI) only: linked against CP4A's own framework-res for the same reason as booxos-framework
  booxos-pixel) APK=BooxOsPixelOverlay.apk; EXTRA=""; BASE=reports/framework-res-cp4a.apk;;
  booxos-nexuslauncher) APK=BooxOsNexusLauncherOverlay.apk; EXTRA=""; RES=overlays/booxos-launcher/res;;
  # CP4A: the framework overlay's own source linked against CP4A's framework-res (2026-11-13). Its styles name private
  # framework resources (@*android:dimen/config_dialogCornerRadius, *android:progressBarCornerRadius, 82 in all), which a
  # link turns into numeric IDs; June's IDs point at other resources in QPR2 (0x0105010d is a white-balance value there),
  # and Dark theme crash-looped SystemUI. Same package and file name, built into its own folder.
  booxos-framework-cp4a) APK=BooxOsFrameworkOverlay.apk; EXTRA=""; BASE=reports/framework-res-cp4a.apk; RES=overlays/booxos-framework/res; MAN=overlays/booxos-framework/AndroidManifest.xml;;
  # CP4A: the Settings overlay's shared source plus QPR2-only values (overlays/booxos-settings-cp4a/res: BookedOS words,
  # outlined tonal buttons, Safety Center colours, Go 7 navigation pictures), linked against QPR2's own Settings
  # (reports/cp4a/SettingsGoogle.apk, pulled from the device) for the style's attrs. Same package and file name.
  booxos-settings-cp4a) APK=BooxOsSettingsOverlay.apk; EXTRA="-I reports/cp4a/SettingsGoogle.apk"; RES=overlays/booxos-settings/res; MAN=overlays/booxos-settings/AndroidManifest.xml;;
  # CP4A: the SystemUI overlay's shared source plus QPR2-only lock screen values (overlays/booxos-systemui-cp4a/res), linked
  # against QPR2's own SystemUITitan (reports/cp4a, pulled from the device) for private attributes. Same package and file name.
  booxos-systemui-cp4a) APK=BooxOsSystemUiOverlay.apk; EXTRA="-I reports/cp4a/SystemUITitan.apk"; BASE=reports/framework-res-cp4a.apk; RES=overlays/booxos-systemui/res; MAN=overlays/booxos-systemui/AndroidManifest.xml;;
  # CP4A: Pixel setup wizard says "your phone": its device word is BookedOS device
  booxos-setupwizard) APK=BooxOsSetupWizardOverlay.apk; EXTRA="";;
  # No-Google build (LineageOS 24): LineageOS's setup app says BookedOS, shows our wordmark, black and white (2026-11-15)
  booxos-lineage-setupwizard) APK=BooxOsLineageSetupWizardOverlay.apk; EXTRA="";;
  # No-Google build: palette style and Dark theme defaults that hold before setup is finished (2026-11-15)
  booxos-lineage-framework) APK=BooxOsLineageFrameworkOverlay.apk; EXTRA="";;
  # No-Google build: the Settings overlay's source plus its own few values (2026-11-15): the setup screen lock's
  # "Skip screen lock?" buttons (LineageOS Settings styles a plain framework Button as a Material3 text button, whose
  # colour list needs ?colorOnContainer, set only on real MaterialButtons: unresolved, Android draws it magenta) and
  # its "tablet" wording
  # No-Google build: one SystemUI value of its own (2026-11-15), the lock screen's padlock raised off the
  # "Unlock for all features and data" line. Kept apart from booxos-systemui: that overlay's later resources
  # (notification backgrounds, scrim alpha) crash LineageOS's KeyguardService, so the image keeps its 2026-11-11 copy
  booxos-lineage-systemui) APK=BooxOsLineageSystemUiOverlay.apk; EXTRA="";;
  # No-Google build: LineageOS platform values (target lineageos.platform): LiveDisplay off (2026-11-15)
  booxos-lineage-platform) APK=BooxOsLineagePlatformOverlay.apk; EXTRA="";;
  # No-Google build: system apps' icons in the Booked look (tools/icons/make_system_icons.py, 2026-11-15)
  booxos-lineage-jelly) APK=BooxOsLineageJellyOverlay.apk; EXTRA="";;
  booxos-lineage-documentsui) APK=BooxOsLineageDocumentsUiOverlay.apk; EXTRA="";;
  booxos-lineage-cellbroadcast) APK=BooxOsLineageCellBroadcastOverlay.apk; EXTRA="";;
  booxos-lineage-launcher) APK=BooxOsLineageLauncherOverlay.apk; EXTRA="";;
  booxos-lineage-a11ymenu) APK=BooxOsLineageA11yMenuOverlay.apk; EXTRA="";;
  # No-Google build: LineageParts (Trust onboarding) without LineageOS teal (2026-11-16)
  booxos-lineage-lineageparts) APK=BooxOsLineagePartsOverlay.apk; EXTRA="";;
  # No-Google build: setup's welcome page with the rolling wordmark (2026-11-22 on the Go 7, the Palma's since 2026-11-21).
  # Its layout names the setup app's own ids, styles and private attributes, so it links against a link-only copy of the
  # Go 7 base's setup app with every resource public (tools/setup-welcome/arsc_public.py, made here from the base tree),
  # under its own package id 0x80 (the app holds 0x7f). Frames: tools/setup-welcome/gen_setup_welcome.py
  booxos-lineage-setupwizard-welcome) APK=BooxOsLineageSetupWizardWelcome.apk
    SUWAPK=downloads/gsi/lineage-24-tangorpro-20261111/tree/system_ext/priv-app/LineageSetupWizard/LineageSetupWizard.apk
    [ -f "$SUWAPK" ] || { echo "!! the base's LineageSetupWizard.apk is missing (downloads/gsi/lineage-24-tangorpro-20261111/tree)"; exit 1; }
    mkdir -p overlays/$D/build; python3 -I tools/setup-welcome/arsc_public.py "$SUWAPK" overlays/$D/build/suw.public-link.apk >/dev/null || exit 1
    EXTRA="-I overlays/$D/build/suw.public-link.apk --package-id 0x80 --min-sdk-version 30 --target-sdk-version 36";;
  # No-Google build: setup's round back button in Settings' pages, white with a black ring (2026-11-23). Its layout names
  # Settings' private ids and attributes, so it links against a link-only copy of the base's Settings with every resource
  # public (tools/setup-welcome/arsc_public.py), under its own package id 0x80, as the welcome overlay does
  booxos-lineage-settings-back) APK=BooxOsLineageSettingsBackButton.apk
    SETAPK=downloads/gsi/lineage-24-tangorpro-20261111/tree/system_ext/priv-app/Settings/Settings.apk
    [ -f "$SETAPK" ] || { echo "!! the base's Settings.apk is missing (downloads/gsi/lineage-24-tangorpro-20261111/tree)"; exit 1; }
    mkdir -p overlays/$D/build; python3 -I tools/setup-welcome/arsc_public.py "$SETAPK" overlays/$D/build/settings.public-link.apk >/dev/null || exit 1
    EXTRA="-I overlays/$D/build/settings.public-link.apk --package-id 0x80 --min-sdk-version 30 --target-sdk-version 36";;
  booxos-settings-lineage) APK=BooxOsSettingsOverlay.apk; EXTRA=""; RES=overlays/booxos-settings/res; MAN=overlays/booxos-settings/AndroidManifest.xml;;
  *) echo "unknown overlay $D"; exit 1;;
esac
# apksigner is a shell wrapper around java, and this Mac has no java on PATH: Android Studio's own JBR is it
JAVA_HOME=${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}
export JAVA_HOME; PATH="$JAVA_HOME/bin:$PATH"; export PATH
SDK=$HOME/Library/Android/sdk
AAPT2=$(ls -1 $SDK/build-tools/*/aapt2 2>/dev/null | tail -1)
ZIPALIGN=$(ls -1 $SDK/build-tools/*/zipalign 2>/dev/null | tail -1)
APKSIGNER=$(ls -1 $SDK/build-tools/*/apksigner 2>/dev/null | tail -1)
JAR=$(ls -1 $SDK/platforms/android-3*/android.jar 2>/dev/null | tail -1)
for t in "$AAPT2" "$ZIPALIGN" "$APKSIGNER" "$JAR"; do [ -n "$t" ] || { echo "!! missing build tool or android.jar"; exit 1; }; done
KEY=$HOME/.android/debug.keystore
[ -f "$KEY" ] || { echo "!! no debug keystore at $KEY"; exit 1; }
B=overlays/$D/build; mkdir -p $B
"$AAPT2" compile --dir "${RES:-overlays/$D/res}" -o $B/res.zip || exit 1
# The framework overlay links against the DEVICE's framework-res.apk and nothing else. android.jar is the SDK's
# full framework table, private resources included, and its private IDs are API 36's, not this Android 17 build's:
# linked against both, a private attribute like colorAccentPrimary resolved to the SDK's ID, which on the device is
# colorListDivider, and a style overlay came out with entries missing or landing on the wrong attributes
# (2026-09-23, res/values/dialog_themes.xml). One table, the device's own, gives every name its real ID.
# An overlay built from another's res (RES) may keep its own few values in overlays/<name>/res: compiled apart and
# linked with -R, so they override the shared ones (the Pixel launcher's dock search bar, 2026-11-13)
OWN=""; if [ -n "$RES" ] && [ -d overlays/$D/res ]; then "$AAPT2" compile --dir overlays/$D/res -o $B/own.zip || exit 1; OWN="--auto-add-overlay -R $B/own.zip"; fi
"$AAPT2" link -o $B/unsigned.apk --manifest "${MAN:-overlays/$D/AndroidManifest.xml}" -I "${BASE:-$JAR}" $EXTRA $B/res.zip $OWN || exit 1
rm -f $B/aligned.apk; "$ZIPALIGN" -f 4 $B/unsigned.apk $B/aligned.apk || exit 1
"$APKSIGNER" sign --ks "$KEY" --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey --out $B/$APK $B/aligned.apk || exit 1
ls -l $B/$APK
