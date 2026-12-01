#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
# Generates the decision tables for ALLOWLIST.md from apks.tsv / config.tsv and the unpacked tree.
import os, re, sys, csv
BASE = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))   # the repository root
TREE = f"{BASE}/downloads/gsi/cp4a-261105-040-a1/tree"
INV = f"{BASE}/reports/a17-qpr2/inventory"
GMS_MAIN_BYTES = 223082706   # PrebuiltGmsCoreVic.apk inside product/apex/com.google.android.gmssystem.prodvic.apex

def size(rel):  # rel = partition/path; file or dir, apparent bytes
    p = f"{TREE}/{rel}"
    if os.path.isfile(p):
        return os.path.getsize(p)
    t = 0
    for r, ds, fs in os.walk(p):
        for f in fs:
            fp = os.path.join(r, f)
            if not os.path.islink(fp):
                t += os.path.getsize(fp)
    return t

def mib(b):
    return f"{b/1048576:.1f}"

K, D = "KEEP", "DROP"
# ---------------- APK decisions: key = path relative to partition (directory part for apps) ----------------
SE = {  # system_ext
 "app/AccessibilityMenu": (K, "AOSP accessibility menu; today's image carries system_ext/app/AccessibilityMenu; uses-library org.apache.http.legacy (in /system/etc/permissions)"),
 "app/EmergencyInfoGoogleNoUi": (D, "emergency info; today's recipe already removes EmergencyInfo (REMOVE_DIRS); no modem"),
 "app/Flipendo": (D, "Pixel Extreme Battery Saver; runs in domain flipendo defined only by Pixel system_ext policy (system_ext_seapp_contexts)"),
 "app/PersistentBackgroundCameraServices": (D, "Pixel camera services (android.uid.system, vendor_pbcs_app domain from product_seapp_contexts); no camera on the Go 7"),
 "app/PersistentBackgroundServices": (D, "Pixel system service; pixelsystemservice_app domain only in Pixel system_ext policy"),
 "app/RepairMode": (D, "Pixel repair mode (DSU slot repairmode.lock, android.uid.system, repair_mode_app domain); hardware/bootloader bound"),
 "etc/security/fsverity": (D, "fs-verity digest manifest of the stock system_ext file set; stale once we merge a subset; today's image has none"),
 "priv-app/AvatarPickerGoogle": (D, "today's recipe removes AvatarPickerGoogle (REMOVE_DIRS); only referenced via config_avatar_picker_package in the dropped tangorpro RROs"),
 "priv-app/ConnectivityThermalPowerManager": (D, "Pixel modem thermal manager (optional google-ril; own SELinux domain); no modem"),
 "priv-app/DeviceConnectivityServicePrebuilt_26.04.00": (D, "Pixel connectivity service; dcservice_app domain only in Pixel system_ext policy"),
 "priv-app/DockSetup": (D, "Pixel Tablet speaker dock setup; no dock"),
 "priv-app/FactoryOtaPrebuilt": (D, "factory OTA; pairs with init.sota.rc, which runs /vendor/bin/misc_writer (not on the Onyx vendor)"),
 "priv-app/GoogleFeedback": (D, "today's recipe removes GoogleFeedback (REMOVE_DIRS)"),
 "priv-app/GoogleServicesFramework": (K, "Google core (GSF); sharedUserId com.google.uid.shared, the same as Play services (PrebuiltGmsCoreVic manifest); privapp entry in privapp-permissions-google-se.xml"),
 "priv-app/GoogleWallpaperDataClient": (D, "Pixel wallpaper data client; nothing kept declares a dependency on it"),
 "priv-app/HbmSVManager": (D, "Pixel display high-brightness-mode manager (libhbmsvmanager_jni, hbmsvmanager_app domain); Pixel panel only"),
 "priv-app/Iwlan": (D, "Wi-Fi calling transport (android.uid.system); needs a modem/IMS stack"),
 "priv-app/MagicPortraitWallpapers": (D, "AI wallpapers (56.8 MiB); colour live wallpaper, consumer extra"),
 "priv-app/Multiuser": (D, "Titan (hub) multi-user switcher app; dock/hub feature"),
 "priv-app/NexusLauncherRelease": (K, "Pixel Launcher (the owner's choice); priv-app, signer a86bdb05..; privapp entry in privapp-permissions-google-se.xml; only optional libraries (androidx.window.*, appfunctions)"),
 "priv-app/PixelNfc": (D, "Pixel NFC service; the Go 7 has no NFC"),
 "priv-app/PixelQualifiedNetworksService": (D, "com.android.qns; REQUIRES google-ril (uses-library) and android.uid.system; telephony"),
 "priv-app/PixelSearchStub_26.02.00": (D, "launcherconnector stub (Pixel search connector, Play-delivered); NexusLauncher only names it as a string, no uses-library; see open risks"),
 "priv-app/QuickAccessWallet": (D, "power-menu Wallet plugin; NFC payments"),
 "priv-app/SSRestartDetector": (D, "subsystem (modem) restart detector, android.uid.system"),
 "priv-app/SettingsGoogle": (K, "Pixel Settings = com.android.settings (the owner's choice); android.uid.system, signed with the CP4A platform key 09d0f80a.. = framework-res and plat_mac_permissions seinfo platform; uses-library org.apache.http.legacy (system)"),
 "priv-app/SetupWizardPixelPrebuilt_versioned": (D, "Pixel-specific setup steps; today's image runs the same Google SetupWizard without it; nothing kept references it except a string"),
 "priv-app/Sphyrnidae": (D, "Pixel screenshot-trigger stub (Pixel Screenshots); Play-delivered consumer feature"),
 "priv-app/StorageManagerGoogle": (K, "StorageManager counterpart: Settings Storage 'Free up space' / smart storage target; CP4A system has no AOSP StorageManager (today's image carries the AOSP one); uses-library org.apache.http.legacy"),
 "priv-app/SystemUIClocks-BigNum": (D, "lock-screen clock plugin; loads only via config_pluginAllowlist in the dropped SystemUITitan tangorpro RRO (base SystemUITitan allowlists only com.android.systemui)"),
 "priv-app/SystemUIClocks-Calligraphy": (D, "as SystemUIClocks-BigNum"),
 "priv-app/SystemUIClocks-Growth": (D, "as SystemUIClocks-BigNum"),
 "priv-app/SystemUIClocks-Inflate": (D, "as SystemUIClocks-BigNum"),
 "priv-app/SystemUIClocks-Metro": (D, "as SystemUIClocks-BigNum"),
 "priv-app/SystemUIClocks-NumOverlap": (D, "as SystemUIClocks-BigNum"),
 "priv-app/SystemUIClocks-Weather": (D, "as SystemUIClocks-BigNum (also needs the Weather app)"),
 "priv-app/SystemUITitan": (K, "Pixel Tablet SystemUI = com.android.systemui (the owner's choice); sharedUserId android.uid.systemui, platform key 09d0f80a..; only optional androidx.window.* libraries"),
 "priv-app/TelephonyGoogle": (D, "android.uid.phone telephony add-on; no modem"),
 "priv-app/TurboAdapter": (D, "Pixel power/battery adapter (turbo_adapter domain from Pixel policy)"),
 "priv-app/UvExposureReporter": (D, "Pixel UV/sensor reporter; no such sensor"),
 "priv-app/UwbVendorService": (D, "Qorvo UWB vendor service (seinfo uwb, uwb_vendor_app domain); no UWB"),
 "priv-app/WallpaperPickerGoogleRelease": (K, "Wallpaper & style app; named by Settings config_wallpaper_picker_package, SystemUI themepicker_overlayable_package and config_wallpaperPickerPackage, Launcher wallpaper_picker_package; carries app grid and themed icons; reverses the 09-27 ThemePicker removal, see risks"),
 "priv-app/grilservice": (D, "Google RIL service; modem"),
}
PR = {  # product apps and priv-apps (overlays separate)
 "app/CalculatorGooglePrebuilt_85011599": (D, "consumer app; not in today's image"),
 "app/CalendarGooglePrebuilt": (D, "consumer app; today's recipe removes Calendar"),
 "app/Chrome-Stub": (K, "Chrome stub (versionCode 782700532); today's image carries Chrome + stub"),
 "app/Chrome": (K, "Chrome 149.0.7827.5 as Chrome.apk.gz; uses-static-library trichromelibrary 782700532"),
 "app/DevicePolicyPrebuilt-v10572820": (D, "Android Device Policy (enterprise); not in today's image"),
 "app/Drive": (D, "consumer app; today's recipe removes Drive"),
 "app/GoogleContacts": (D, "today's recipe removes GoogleContacts"),
 "app/GoogleTTS": (K, "Google TTS (today's image carries GoogleTTS); voices in product/tts are dropped, see directories table"),
 "app/LatinIMEGooglePrebuilt": (D, "Gboard (82.6 MiB + 21 MiB models); today's image has AOSP LatinIME, BookedKeyboard is the keyboard; carry today's LatinIME as the fallback IME instead (19 MiB)"),
 "app/LocationHistoryPrebuilt": (D, "today's recipe removes LocationHistoryPrebuilt"),
 "app/Maps": (D, "consumer app; today's recipe removes Maps"),
 "app/MarkupGoogle_v2": (D, "screenshot markup editor; consumer extra, not in today's image"),
 "app/ModuleMetadataGoogle": (K, "Mainline module list for Play system updates (M4); framework must point config_defaultModuleMetadataProvider at com.google.android.modulemetadata (only PixelConfigOverlayCommon does today, see overlays)"),
 "app/NgaResources": (D, "Velvet assistant resources; Velvet dropped"),
 "app/Photos": (D, "consumer app; today's recipe removes Photos"),
 "app/PixelThemesStub2022_and_newer": (D, "Pixel Themes stub (Play-delivered); WallpaperPicker works without it"),
 "app/PixelWallpapers2023Tablet": (D, "Pixel wallpapers (37 MiB colour images)"),
 "app/PlayAutoInstallConfig": (D, "Play auto-install list for Pixel; would make Play push Pixel apps at setup"),
 "app/PlayBooksPrebuilt": (D, "consumer app"),
 "app/PrebuiltGmail": (D, "consumer app; today's recipe removes PrebuiltGmail"),
 "app/SafetyHubHideApps": (D, "Pixel Safety Hub stub"),
 "app/SafetyRegulatoryInfo": (D, "Pixel Tablet regulatory labels; wrong device"),
 "app/SoundAmplifierPrebuilt_v4.91.886631805": (D, "accessibility extra, not in today's image"),
 "app/SoundPickerPrebuilt_3.4": (D, "Google sound picker; the CP4A system keeps AOSP SoundPicker"),
 "app/SwitchAccessPrebuilt_1.17.0.877181440": (D, "accessibility extra, not in today's image"),
 "app/TrichromeLibrary-Stub": (K, "Trichrome stub; static library for Chrome and WebView"),
 "app/TrichromeLibrary": (K, "TrichromeLibrary.apk.gz, static-library com.google.android.trichromelibrary 782700532 (Chrome requires it)"),
 "app/Videos": (D, "consumer app; today's recipe removes Videos"),
 "app/VoiceAccessPrebuilt": (D, "accessibility extra, not in today's image"),
 "app/WallpaperEmojiPrebuilt-p26-foldable-wallpaper": (D, "colour wallpaper extra"),
 "app/WebViewGoogle-Stub": (K, "WebView stub (782700504)"),
 "app/WebViewGoogle": (K, "WebViewGoogle.apk.gz 149.0.7827.5; selected by GoogleWebViewOverlay config_webview_packages"),
 "app/YouTube": (D, "consumer app; today's recipe removes YouTube"),
 "app/YouTubeKidsPrebuilt": (D, "consumer app"),
 "app/YouTubeMusicPrebuilt": (D, "consumer app; today's recipe removes YouTubeMusicPrebuilt"),
 "app/arcore": (D, "ARCore; needs a camera"),
 "app/com.google.mainline.adservices_tplus": (K, "Mainline train marker 'Main components' (com.google.mainline.adservices), listed in ModuleMetadataGoogle res/xml/module_metadata.xml; 21 KiB; M4"),
 "app/com.google.mainline.telemetry_splus": (K, "Mainline train marker 'Support components' (com.google.mainline.telemetry), listed in module_metadata.xml; M4"),
 "app/talkback": (D, "accessibility extra, not in today's image"),
 "priv-app/AICorePrebuilt-aicore_20260703.00_RC01": (D, "Gemini Nano runtime; Tensor TPU"),
 "priv-app/ANGLE": (D, "GL-on-Vulkan; not used unless selected, not in today's image"),
 "priv-app/AdaptiveVPNPrebuilt-111042": (D, "Pixel VPN (wildlife)"),
 "priv-app/AmbientStreaming": (D, "Pixel cross-device streaming"),
 "priv-app/AndroidGlassesCoreStub": (D, "XR glasses stub"),
 "priv-app/AndroidMediaShell": (D, "Cast receiver for the dock/hub (mediashell_app domain via product_seapp_contexts)"),
 "priv-app/BetterBugStub": (D, "Google internal bug reporter"),
 "priv-app/CarrierLocation": (D, "carrier; no modem"),
 "priv-app/CarrierMetrics": (D, "carrier; no modem"),
 "priv-app/CastAuthPrebuilt": (D, "Cast auth for the dock"),
 "priv-app/CbrsNetworkMonitor": (D, "CBRS (cellular); no modem"),
 "priv-app/ConfigUpdater": (K, "Google core (today's image carries ConfigUpdater); privapp entry in privapp-permissions-google-p.xml"),
 "priv-app/CreativeAssistant": (D, "Pixel AI image editor"),
 "priv-app/CustomizationBundlePrebuilt": (D, "Pixel customization stub"),
 "priv-app/DeviceIntelligenceNetworkPrebuiltAstrea": (D, "Private Compute Services, only serves Android System Intelligence (dropped)"),
 "priv-app/DevicePersonalizationAiAiPrebuiltPixelTablet2023": (K, "Android System Intelligence (105 MiB, Pixel Tablet build). KEPT 2026-11-12 (the owner, search only): the Pixel Launcher's app search needs the search_ui service, which only starts when config_defaultSearchUiService names it (booxos-pixel overlay sets search, app prediction and Smartspace to ASI, nothing else); without it the launcher crashed (NPE in createSearchSession). Privapp entry in privapp-permissions-google-p.xml"),
 "priv-app/DiagnosticsToolPrebuilt": (D, "Pixel hardware diagnostics"),
 "priv-app/DockManagerPrebuilt": (D, "Pixel Tablet dock manager"),
 "priv-app/FilesPrebuilt": (D, "Files by Google; system DocumentsUI stays"),
 "priv-app/GoogleCamera": (D, "camera app (372 MiB); no camera"),
 "priv-app/GoogleHomePrebuilt": (D, "Google Home app"),
 "priv-app/GoogleRestorePrebuilt-v1111728": (D, "setup-time restore; today's image sets up without it"),
 "priv-app/HotwordEnrollmentOKGoogleFUSIONPro": (D, "hotword enrollment; requires com.android.hotwordenrollment.common.util and Velvet; DSP hotword"),
 "priv-app/HotwordEnrollmentXGoogleFUSIONPro": (D, "as above"),
 "priv-app/KidsHomePrebuilt": (D, "consumer app"),
 "priv-app/KidsSupervisionStub": (D, "Family Link supervision stub"),
 "priv-app/OTAConfigNoZeroTouchPrebuilt": (D, "work provisioning (named by config_deviceProvisioningPackage only in the dropped tangorpro RRO)"),
 "priv-app/OdadPrebuilt": (D, "Play Protect on-device abuse detection stub; not in today's image"),
 "priv-app/PartnerSetupPrebuilt": (K, "setup partner setup (today's image carries it); privapp entry in privapp-permissions-google-p.xml and -se.xml"),
 "priv-app/Phonesky": (K, "Play Store (today's image carries it); privapp entry in privapp-permissions-google-p.xml"),
 "priv-app/PixelCameraServices": (D, "Pixel camera services (126 MiB); no camera"),
 "priv-app/PixelLiveWallpaperPrebuilt-27000055": (D, "Pixel live wallpapers"),
 "priv-app/PixelSupportPrebuilt26Q4": (D, "Pixel support app (pixelsupport_app domain from product policy)"),
 "priv-app/PrebuiltBugle": (D, "Messages; today's recipe removes PrebuiltBugle"),
 "priv-app/PrebuiltDeskClockGoogle_76112331": (D, "Google Clock; BookedClock is the clock"),
 "priv-app/PrebuiltPixelCoreServices": (D, "Pixel Core Services"),
 "priv-app/PulsePrebuilt": (D, "Pixel app"),
 "priv-app/RecorderPrebuilt_953092853": (D, "Recorder app"),
 "priv-app/RelationshipsPrebuilt-301": (D, "Pixel contacts helper"),
 "priv-app/RetailCorePrebuilt": (D, "retail demo"),
 "priv-app/SCONE-v77459": (D, "Pixel connectivity (SCONE)"),
 "priv-app/ScribePrebuilt_v8.7.880674799": (D, "Live Transcribe"),
 "priv-app/SearchSelectorPrebuilt": (D, "EU search-engine choice screen in setup; not in today's image"),
 "priv-app/SettingsIntelligenceGooglePrebuilt": (K, "Settings search/suggestions: SettingsGoogle config_settingsintelligence_package_name = com.google.android.settings.intelligence (today's image carries the AOSP com.android.settings.intelligence)"),
 "priv-app/SetupWizardPrebuilt_versioned": (K, "Google setup wizard (today's image carries it)"),
 "priv-app/SmartDisplayPrebuilt": (D, "hub mode UI (com.google.assistant.hubui)"),
 "priv-app/TipsPrebuilt_v8.7.4.949233121": (D, "Pixel Tips"),
 "priv-app/TurboPrebuilt": (D, "Device Health Services; battery estimates, Pixel"),
 "priv-app/Velvet": (D, "Google app (370 MiB); today's recipe removes Velvet; neither GMS nor setup declares it (no uses-library, no sharedUserId)"),
 "priv-app/VerifierPrebuiltClassic": (K, "Google core (today's image carries it); privapp in com.google.android.verifier.xml"),
 "priv-app/WallpaperEffect": (D, "AI wallpaper effects"),
 "priv-app/WeatherPixelPrebuilt_10008663": (D, "Weather app"),
 "priv-app/WellbeingPrebuilt": (D, "Digital Wellbeing; today's recipe removes WellbeingPrebuilt"),
 "priv-app/PrebuiltGmsCore/app_chimera": (K, "Play services dynamite modules preinstalled for the PrebuiltGmsCoreVic APK (Cronet, DynamiteLoader, GoogleCertificates, Maps, Measurement, Ads, ModulesA/C)"),
 "priv-app/PrebuiltGmsCore/m/independent": (K, "AndroidPlatformServices module (today's image carries m/independent/AndroidPlatformServices)"),
 "priv-app/PrebuiltGmsCore/m/optional": (D, "optional GMS modules (Home graph, barcode, TFLite, Usonia); GMS fetches on demand; today's image carries none"),
}
OV_KEEP = {
 "GoogleConfigOverlay.apk": "GMS location and time-zone providers, credential manager; same resource set as today's GoogleConfigOverlay except 3 new entries",
 "GoogleWebViewOverlay.apk": "selects com.google.android.webview (today's image carries it)",
 "VerifierResOverlay.apk": "developer-verification provider = com.google.android.verifier (today's image carries it)",
 "DisplayCutoutEmulationCorner/DisplayCutoutEmulationCornerOverlay.apk": "AOSP developer option; today's image carries it",
 "DisplayCutoutEmulationDouble/DisplayCutoutEmulationDoubleOverlay.apk": "AOSP developer option; today's image carries it",
 "DisplayCutoutEmulationHole/DisplayCutoutEmulationHoleOverlay.apk": "AOSP developer option; today's image carries it",
 "DisplayCutoutEmulationTall/DisplayCutoutEmulationTallOverlay.apk": "AOSP developer option; today's image carries it",
 "DisplayCutoutEmulationWaterfall/DisplayCutoutEmulationWaterfallOverlay.apk": "AOSP developer option; today's image carries it",
 "FontNotoSerifSource/FontNotoSerifSourceOverlay.apk": "AOSP font option; today's image carries it",
 "NavigationBarMode3Button/NavigationBarMode3ButtonOverlay.apk": "nav mode switch (SystemUI/Launcher toggle it); today's image carries it",
 "NavigationBarModeGestural/NavigationBarModeGesturalOverlay.apk": "nav mode switch; today's image carries it",
 "NotesRoleEnabled/NotesRoleEnabledOverlay.apk": "notes role (BookedNotes); today's image carries it",
 "TransparentNavigationBar/TransparentNavigationBarOverlay.apk": "today's image carries it",
 "SettingsGoogleNoTelephonyOverlay.apk": "-> com.android.settings: hides SIM info, premium SMS, Wi-Fi hotspot page, clear calling (the right shape for a no-modem device)",
 "framework-res__tablet__auto_generated_characteristics_rro.apk": "-> android: 'tablet' wording for system strings (generated from characteristics=tablet); text only",
 "CompanionDeviceManager__tablet__auto_generated_characteristics_rro.apk": "-> companiondevicemanager: device_type 'tablet'; text only",
 "VirtualDeviceManager__tablet__auto_generated_characteristics_rro.apk": "-> virtualdevicemanager: tablet strings; text only",
}
OV_DROP = {
 "AccessibilityMenu__tangorpro__auto_generated_rro_product.apk": "tangorpro device RRO",
 "AvatarPickerPixelOverlay.apk": "target AvatarPickerGoogle dropped",
 "BiometricTangorproOverlay.apk": "-> android: Pixel fingerprint strings; no fingerprint sensor",
 "BuiltInPrintService__tangorpro__auto_generated_rro_product.apk": "target BuiltInPrintService is removed by today's recipe",
 "CaptivePortalLoginOverlay/CaptivePortalLoginOverlay.apk": "Pixel styling of the captive-portal module; not in today's image",
 "CellBroadcastReceiverOverlay/CellBroadcastReceiverOverlay.apk": "cell broadcast; no modem",
 "CellBroadcastServiceOverlay/CellBroadcastServiceOverlay.apk": "cell broadcast; no modem",
 "ContactsProvider__tangorpro__auto_generated_rro_product.apk": "tangorpro device RRO",
 "DeviceDiagnostics__tangorpro__auto_generated_rro_product.apk": "target removed by today's recipe",
 "DockSetup__tangorpro__auto_generated_rro_product.apk": "target DockSetup dropped",
 "EuiccSupportPixelOverlay/EuiccSupportPixelOverlay.apk": "eSIM; no modem",
 "Flipendo__tangorpro__auto_generated_rro_product.apk": "target Flipendo dropped",
 "GlanceableHubConfigOverlay.apk": "-> android: hub mode / dreams (config_glanceableHubEnabled, shortPressOnPowerBehavior 7)",
 "GlanceableHubSettingsConfigOverlay.apk": "-> settings: hub mode settings",
 "GlanceableHubSettingsConfigOverlay2022.apk": "-> settings: hub mode settings",
 "GlanceableHubSysuiConfigOverlay.apk": "-> systemui: hub mode",
 "GoogleConfigSideFpsOverlay.apk": "-> systemui: side fingerprint sensor dialogs",
 "GoogleDeviceLockControllerOverlay.apk": "device-lock (financed device) servers",
 "GoogleHealthConnectOverlay.apk": "Health Connect styling; not in today's image",
 "GooglePermissionControllerOverlay.apk": "PermissionController font/help links; cosmetic, not in today's image",
 "GooglePermissionControllerSafetyCenterOverlay.apk": "Safety Center expressive flag; cosmetic, not in today's image",
 "IdentityCheckSettingsOverlay.apk": "-> gms: Identity Check with Pixel Watch / biometrics",
 "LargeScreenConfigOverlay.apk": "-> android: letterbox/large-screen policy; plan 5.3 rules out assuming Pixel Tablet large-screen overlays",
 "ManagedProvisioningPixelOverlay.apk": "target ManagedProvisioning removed by today's recipe",
 "MediaProviderOverlay/MediaProviderOverlay.apk": "cloud media provider = Google Photos (dropped)",
 "MessagingReadRestrictionAllowlistOverlay.apk": "-> android: allowlist names two dropped apps (relationships, contacts)",
 "NetworkStackOverlay.apk": "Pixel network-stack tuning (APFv6 ND offload forced on); Pixel Wi-Fi firmware assumption",
 "PixelBatteryHealthOverlay.apk": "-> systemui: Pixel battery health index",
 "PixelConfigOverlay2018.apk": "-> android: Pixel DND/listener package lists, power-key chords",
 "PixelConfigOverlay2019.apk": "-> android: attention + rotation resolver via ASI (dropped)",
 "PixelConfigOverlay2019Midyear.apk": "-> android: Pixel DND/listener lists",
 "PixelConfigOverlay2021.apk": "-> android: default night mode 2 (dark), long-press power = assistant (5), deskclock dream",
 "PixelConfigOverlayCommon.apk": "-> android: ~80 Pixel service bindings (ASI, AICore, odad, betterbug, retail demo) and 'Pixel is starting'; the four values we need move into our booxos-framework overlay (see section 3)",
 "PixelConnectivityOverlay2022.apk": "Pixel connectivity tuning (wakeup packet mark); not in today's image",
 "PixelDocumentsUIGoogleOverlay/PixelDocumentsUIGoogleOverlay.apk": "hides the Files launcher icon (is_launcher_enabled false); not in today's image",
 "PixelSetupWizardOverlayExpressive.apk": "target pixel.setupwizard dropped",
 "PixelSetupWizardOverlayTangorpro.apk": "target pixel.setupwizard dropped; tangorpro",
 "PixelTetheringOverlay2021.apk": "Pixel tethering regexes; tethering is the project-built module (plan 6/8.2)",
 "RepairMode__tangorpro__auto_generated_rro_product.apk": "target RepairMode dropped",
 "SafetyRegulatoryInfo__tangorpro__auto_generated_rro_product.apk": "target dropped",
 "SconeCoexOverlayTangotron/SconeCoexOverlayTangotron.apk": "target SCONE dropped",
 "SettingsGoogleTangorproOverlay.apk": "-> settings: Pixel Tablet help links, limited-warranty package, charging sounds",
 "SettingsGoogle__tangorpro__auto_generated_rro_product.apk": "-> settings: Pixel Imprint strings, carrier lists, density max scale; tangorpro",
 "SettingsOverlayGTU8P.apk": "-> settings: inert anyway (requiredSystemProperty ro.boot.hardware.sku=GTU8P)",
 "SettingsProvider__tangorpro__auto_generated_rro_product.apk": "first-boot defaults for tangorpro (30 s timeout, auto-brightness); /data is migrated, defaults unused",
 "SfpsOverlayTablet.apk": "-> settings: side fingerprint sensor",
 "SimAppDialog__tangorpro__auto_generated_rro_product.apk": "target removed by today's recipe",
 "StorageManagerGoogle__tangorpro__auto_generated_rro_product.apk": "tangorpro device RRO (avatar picker, density)",
 "SystemUIGXOverlay.apk": "-> systemui (non-static): camera gesture = GoogleCamera, charging ripple",
 "SystemUITitan__tangorpro__auto_generated_rro_product.apk": "-> systemui: NFC/WLC conflict flags, side-fps animations, plugin allowlist for the dropped clocks; tangorpro",
 "TeleService__tablet__auto_generated_characteristics_rro.apk": "telephony; no modem",
 "TeleService__tangorpro__auto_generated_rro_product.apk": "telephony; tangorpro",
 "TelecomOverlayDeprecatedGoogle.apk": "telecom; no modem",
 "TelephonyProvider__tablet__auto_generated_characteristics_rro.apk": "telephony; no modem",
 "TelephonyProvider__tangorpro__auto_generated_rro_product.apk": "telephony; tangorpro",
 "TipsOverlayTangorpro.apk": "target Tips dropped",
 "TitanConfigOverlay.apk": "-> android: dock dreams, hub, Titan user switching, nav mode 2, assistant = Velvet",
 "TitanNexusLauncherOverlay.apk": "-> launcher: floating rotation button side only; Titan",
 "TitanSettingsOverlay.apk": "-> settings: Hub Mode and dock settings, hubui dreams",
 "TitanSettingsProviderOverlay.apk": "dock sounds default, 120 s timeout; Titan",
 "TitanSysuiConfigOverlay.apk": "-> systemui: communal service on, dock manager / docksetup / mediashell components, com.google.sensor.binned_brightness doze sensor",
 "Traceur__tangorpro__auto_generated_rro_product.apk": "target Traceur removed by today's recipe",
 "UwbOverlayT6pro/PixelUwbOverlayT6pro.apk": "UWB; no UWB",
 "WifiOverlayT6pro/PixelWifiOverlay2023_T6pro.apk": "Pixel Tablet Wi-Fi chip capabilities (11ax, SAE H2E, firmware alert codes); wrong for the Onyx Wi-Fi chip",
 "WildlifeSettingsVpnOverlay2022.apk": "Pixel VPN (dropped)",
 "WildlifeSysuiVpnOverlay2022.apk": "Pixel VPN (dropped)",
 "framework-res__tangorpro__auto_generated_rro_product.apk": "-> android: tangorpro device config (reverseDefaultRotation true, desktop mode, camera privacy light, repair mode, breel default wallpaper, oobconfig provisioning); config_wallpaperCropperPackage moves into our overlay",
}

rows = list(csv.DictReader(open(f"{INV}/apks.tsv"), delimiter="\t"))
out = {"system_ext": [], "product": [], "overlay": []}
tot = {"system_ext": 0, "product": 0}
used_dirs = set()
def apk_key(part, path):
    if part == "product" and path.startswith("priv-app/PrebuiltGmsCore/"):
        for k in ("priv-app/PrebuiltGmsCore/app_chimera", "priv-app/PrebuiltGmsCore/m/independent", "priv-app/PrebuiltGmsCore/m/optional"):
            if path.startswith(k): return k
    if path.startswith("etc/security/fsverity"): return "etc/security/fsverity"
    return "/".join(path.split("/")[:2])

for r in rows:
    part, path, pkg = r["partition"], r["path"], r["package"]
    if part == "product" and path.startswith("overlay/"):
        key = path[len("overlay/"):]
        b = size(f"product/{path}")
        if key in OV_KEEP: dec, why = K, OV_KEEP[key]
        elif key in OV_DROP: dec, why = D, OV_DROP[key]
        else: sys.exit("no overlay decision: " + key)
        out["overlay"].append((dec, pkg, path, b, why))
        if dec == K: tot["product"] += b
        continue
    table = SE if part == "system_ext" else PR
    key = apk_key(part, path)
    if key not in table: sys.exit(f"no decision: {part} {key}")
    dec, why = table[key]
    b = size(f"{part}/{path}")
    out[part].append((dec, pkg, path, b, why))
    if dec == K: tot[part] += b
    used_dirs.add((part, key))

# Directories that hold APKs but are not rows of apks.tsv
extra = [
 ("product", K, "com.google.android.gms 26.32.37 (263237035)", "apex/com.google.android.gmssystem.prodvic.apex -> priv-app/PrebuiltGmsCore/PrebuiltGmsCoreVic.apk", GMS_MAIN_BYTES,
  "Play services main APK exists ONLY inside the gmssystem APEX (EROFS payload, kernel 5.4+; dump.erofs). Extract it to /system/product/priv-app/PrebuiltGmsCore/ as a plain priv-app: plat_seapp_contexts maps isPrivApp com.google.android.gms to gmscore_app; privapp-permissions-google-p.xml covers all 138 permissions of the APEX's own allowlist (139 vs 138, none APEX-only)"),
 ("product", K, "com.android.chrome (full)", "app/Chrome/Chrome.apk.gz", size("product/app/Chrome/Chrome.apk.gz"), "counted in the Chrome row above (apks.tsv lists only the stub)"),
]
# fix: Chrome.apk.gz is already inside app/Chrome? apks.tsv has no app/Chrome row; check
have_chrome_row = any(r["path"].startswith("app/Chrome/") for r in rows)

def table(lines, title):
    s = [f"| Decision | Package | Path | MiB | Reason and evidence |", "|---|---|---|---|---|"]
    for dec, pkg, path, b, why in sorted(lines, key=lambda x: (x[0] != K, x[2].lower())):
        s.append(f"| **{dec}** | {pkg or '(none)'} | {path} | {mib(b)} | {why} |")
    return "\n".join(s)

md = []
md.append("### 2.1 system_ext APKs (apks.tsv rows with partition system_ext)\n")
md.append(table(out["system_ext"], ""))
md.append("\n### 2.2 product apps and priv-apps (apks.tsv rows with partition product, outside overlay/)\n")
prod = out["product"]
# the gz payloads of Chrome/Trichrome/WebView are not rows in apks.tsv: add them
for d, why in (("Chrome", "full Chrome, unpacked to /data by PackageManager at first boot (as today's recipe relies on)"),
               ("TrichromeLibrary", "full Trichrome static library"), ("WebViewGoogle", "full WebView")):
    if not any(x[2].startswith(f"app/{d}/") for x in prod):
        b = size(f"product/app/{d}")
        prod.append((K, {"Chrome":"com.android.chrome","TrichromeLibrary":"com.google.android.trichromelibrary","WebViewGoogle":"com.google.android.webview"}[d],
                     f"app/{d}/{d}.apk.gz (not a row in apks.tsv)", b, why))
        tot["product"] += b
prod.append((K, "com.google.android.gms", "priv-app/PrebuiltGmsCore/PrebuiltGmsCoreVic.apk (from apex/com.google.android.gmssystem.prodvic.apex; not a row in apks.tsv)", GMS_MAIN_BYTES, extra[0][5]))
tot["product"] += GMS_MAIN_BYTES
md.append(table(prod, ""))
md.append("\n### 2.3 product overlays (apks.tsv rows under overlay/; MiB is the file size, apks.tsv's 8.4 is the whole overlay directory)\n")
md.append(table(out["overlay"], ""))
open(sys.argv[1], "w").write("\n".join(md) + "\n")
# machine-readable form (2026-11-11, milestone 5): one row per kept or dropped package directory
with open(sys.argv[2] if len(sys.argv) > 2 else os.path.splitext(sys.argv[1])[0] + "-apks.tsv", "w") as t:
    t.write("partition\tdecision\tpath\n")
    seen = set()
    for part, lines in (("system_ext", out["system_ext"]), ("product", prod), ("product", out["overlay"])):
        for dec, pkg, path, b, why in lines:
            p0 = path.split(" ")[0]
            if p0.startswith("overlay/"):
                key = p0
            elif p0.startswith("priv-app/PrebuiltGmsCore/") or p0.startswith("etc/security/fsverity"):
                key = apk_key(part, p0)
            else:
                key = "/".join(p0.split("/")[:2])
            if (part, key) in seen:
                continue
            seen.add((part, key))
            t.write(f"{part}\t{dec}\t{key}\n")
print("APK keep bytes", tot, {k: mib(v) for k, v in tot.items()})
print("rows", len(rows), {k: len(v) for k, v in out.items()})
print("keep counts", {k: sum(1 for x in v if x[0]==K) for k,v in out.items()})
