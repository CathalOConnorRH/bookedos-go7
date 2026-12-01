#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
import csv, os, re, sys, collections
INV = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "..", "reports", "a17-qpr2", "inventory")
K, D, R = "KEEP", "DROP", "REPLACE"
# (partition, regex on path) -> (group, decision, reason). First match wins.
RULES = [
 # ---------- system_ext ----------
 ("system_ext", r"^etc/build\.prop$", "system_ext build.prop", R, "tangorpro identity (ro.product.system_ext.*=Pixel Tablet, CP4A fingerprint) and ro.config.isolated_compilation_enabled=true (compos); write a neutral system_ext build.prop as the GSI does; keep ro.adb.secure=1"),
 ("system_ext", r"^etc/NOTICE\.xml\.gz$", "license notices", K, "legal notices for kept code; 0.3 MiB"),
 ("system_ext", r"^etc/(aconfig_flags\.pb|aconfig/)", "aconfig flag storage", K, "aconfig flag values for the system_ext container; SettingsGoogle/SystemUITitan/NexusLauncher read their flags from it"),
 ("system_ext", r"^etc/adaptivehaptics\.protolog\.pb$", "adaptive haptics protolog", D, "Pixel adaptive-haptics debug viewer data; no Pixel haptics"),
 ("system_ext", r"^etc/build_flags\.json$", "build flags record", K, "release-config record (text); harmless, today's image has one"),
 ("system_ext", r"^etc/(fs_config_dirs|fs_config_files|group|passwd|public\.libraries-google\.txt)$", "empty config stubs", K, "0-byte files the loaders expect (today's image has the same set; public.libraries-google.txt is empty)"),
 ("system_ext", r"^etc/(launcher\.quickstep|wmshell)\.protolog\.pb$", "Launcher/WMShell protolog", K, "protolog viewer configs for NexusLauncher (QuickStep) and SystemUI WMShell; today's image carries both names"),
 ("system_ext", r"^etc/init/android\.hidl\.allocator@1\.0-service\.rc$", "init: hidl_memory", K, "starts service hidl_memory (/system/system_ext/bin/hw/android.hidl.allocator@1.0-service, class hal); generic HIDL ashmem allocator the Onyx Android 11 HIDL HALs use; not Pixel hardware; today's image carries it"),
 ("system_ext", r"^etc/init/bluetooth_gci\.rc$", "init: bluetooth_gci", D, "starts bluetooth_gci (disabled oneshot, /system_ext/bin/bluetooth_gci); Pixel Bluetooth chip tool; hardware-bound; its label bluetooth_gci_exec exists only in Pixel system_ext policy"),
 ("system_ext", r"^etc/init/hwservicemanager\.rc$", "init: hwservicemanager", K, "starts hwservicemanager (critical, class animation); REQUIRED by the Onyx Android 11 HIDL vendor; not hardware-bound; label hwservicemanager_exec from plat_file_contexts"),
 ("system_ext", r"^etc/init/init\.gs_watchdogd\.rc$", "init: gs_watchdogd", D, "starts gs_watchdogd (class core, seclabel u:r:gs_watchdogd:s0) to pet /dev/watchdog on Google Tensor (gs101/gs201); hardware-bound; the domain does not exist without Pixel policy, init would fail the exec"),
 ("system_ext", r"^etc/init/init\.repair_mode\.rc$", "init: repair mode", D, "no service; property triggers for the repair-mode DSU and mkdir /metadata/repair-mode; Pixel bootloader feature; label from Pixel policy"),
 ("system_ext", r"^etc/init/init\.sota\.rc$", "init: factory OTA", D, "services vendor.enable_sota / vendor.save_sota_config run /vendor/bin/misc_writer; Pixel vendor binary, absent on Onyx"),
 ("system_ext", r"^etc/init/vendor\.google\.edgetpu_app_service@1\.0-service\.rc$", "init: edgetpu_app_service", D, "starts edgetpu_app_service (class hal); Tensor TPU; hardware-bound"),
 ("system_ext", r"^etc/init/wificond\.rc$", "init: wificond", K, "starts wificond (class main, user wifi); the framework Wi-Fi daemon, generic; today's image carries it"),
 ("system_ext", r"^etc/vintf/manifest\.xml$", "VINTF system_ext manifest", K, "declares android.hidl.manager@1.2 and token@1.0 (hwservicemanager); M5 must add the vendor-ndk 30 block (the recipe's step looks for a 31 block CP4A does not have)"),
 ("system_ext", r"^etc/vintf/manifest/android\.hidl\.allocator", "VINTF allocator fragment", K, "declares android.hidl.allocator@1.0::IAllocator/ashmem for hidl_memory; today's image carries it"),
 ("system_ext", r"^etc/vintf/manifest/com\.google\.pixel\.camera", "VINTF Pixel camera services", D, "declares 3 AIDL HALs served by the dropped PersistentBackgroundCameraServices; a declared HAL nobody serves makes clients wait"),
 ("system_ext", r"^etc/vintf/manifest/vendor\.google\.edgetpu", "VINTF edgetpu", D, "declares com.google.edgetpu IEdgeTpuAppService; Tensor"),
 ("system_ext", r"^etc/vintf/.*compatibility_matrix", "VINTF Pixel matrices", D, "framework matrices for aocx (Always-On Compute), camera interference avoidance, imageprocessing HAL; Pixel hardware"),
 ("system_ext", r"^etc/security/fsverity/", "fs-verity build manifest", D, "digests of the stock system_ext; stale after the merge"),
 ("system_ext", r"^etc/permissions/android\.software\.freeform_window_management\.xml$", "feature freeform windows", D, "desktop windowing on a 7 inch e-ink panel; not declared by today's image"),
 ("system_ext", r"^etc/permissions/androidx\.window\.(extensions|sidecar)\.xml$", "library androidx.window.*", K, "declares the libraries SettingsGoogle, SystemUITitan, NexusLauncher (and 76 other APKs) name as uses-library-not-required; today's image carries both"),
 ("system_ext", r"^etc/permissions/com\.android\.hotwordenrollment", "library hotwordenrollment", D, "only the dropped HotwordEnrollment apps require it"),
 ("system_ext", r"^etc/permissions/com\.android\.launcher3\.xml$", "privapp com.android.launcher3", D, "AOSP Launcher3 is not in CP4A; NexusLauncher's entries are in privapp-permissions-google-se.xml"),
 ("system_ext", r"^etc/permissions/com\.android\.qns\.xml$", "privapp qns", D, "QNS dropped"),
 ("system_ext", r"^etc/permissions/com\.android\.settings\.xml$", "privapp com.android.settings", K, "AOSP privileged permissions of SettingsGoogle (59 entries)"),
 ("system_ext", r"^etc/permissions/com\.android\.systemui\.xml$", "privapp com.android.systemui", K, "AOSP privileged permissions of SystemUITitan (90 entries)"),
 ("system_ext", r"^etc/permissions/com\.google\.android\.apps\.pixel\.(dcservice|launcherconnector)\.xml$", "privapp dcservice/launcherconnector", D, "packages dropped"),
 ("system_ext", r"^etc/permissions/com\.google\.android\.camera\.extensions\.xml$|^etc/permissions/com\.google\.pixel\.camera", "libraries Pixel camera", D, "camera extension/service libraries; only PixelCameraServices uses them (optional)"),
 ("system_ext", r"^etc/permissions/com\.google\.android\.factoryota\.xml$", "privapp factoryota", D, "package dropped"),
 ("system_ext", r"^etc/permissions/computercontrol\.extension\.xml$", "library computercontrol", D, "library + feature com.android.extensions.computercontrol; only Velvet uses it (optional)"),
 ("system_ext", r"^etc/permissions/google-ril\.xml$", "library google-ril", D, "Google RIL; required only by the dropped QNS"),
 ("system_ext", r"^etc/permissions/privapp-permissions-google-se\.xml$", "privapp Google system_ext", K, "Google privileged permissions for com.android.systemui, com.android.settings, nexuslauncher, storagemanager, gsf, partnersetup, apps.wallpaper (plus entries for absent packages, ignored)"),
 ("system_ext", r"^etc/permissions/privapp-perm(issions-(qorvo|sphyrnidae)|list_com\.google\.android\.(grilservice|iwlan))\.xml$", "privapp qorvo/sphyrnidae/gril/iwlan", D, "packages dropped"),
 ("system_ext", r"^etc/compatconfig/", "Settings compat config", K, "Settings platform-compat change list; today's image has etc/compatconfig"),
 ("system_ext", r"^etc/default-permissions/", "default grants dcservice/launcherconnector/factoryota/sphyrnidae", D, "all four packages dropped"),
 ("system_ext", r"^etc/sysconfig/android\.telephony\.satellite\.xml$", "library android.telephony.satellite", D, "satellite messaging needs a modem; only PrebuiltBugle and SCONE name it (optional); today's GSI carries it, dropping is safe"),
 ("system_ext", r"^etc/sysconfig/preinstalled-packages-merged-system_ext\.xml$", "user-type install list", K, "install-in-user-type for settings, systemui, accessibilitymenu (absent packages ignored; framework mode 13 = enforce + implicit allowlist)"),
 ("system_ext", r"^etc/sysconfig/sysconfig_com\.google\.android\.iwlan\.xml$", "power-save iwlan", D, "package dropped"),
 ("system_ext", r"^etc/selinux/system_ext_seapp_contexts$", "selinux seapp", R, "25 entries, all for dropped Pixel apps (flipendo, repairmode, dcservice, factoryota, grilservice, Shannon IMS, euicc...); none for Settings/SystemUI/Launcher/GMS; ship empty like today"),
 ("system_ext", r"^etc/selinux/system_ext_file_contexts$", "selinux file_contexts", R, "labels only gs_watchdogd, bluetooth_gci, edgetpu, backup_ota_log.sh, convert_to_ext4.sh, gpu_counter_producer, repair-mode metadata; ship empty like today"),
 ("system_ext", r"^etc/selinux/system_ext_sepolicy\.cil$", "selinux policy", R, "368 KB Pixel system_ext policy (gs_watchdogd, flipendo, dcservice, edgetpu...); nothing kept needs it; ship today's 1-byte file"),
 ("system_ext", r"^etc/selinux/system_ext_property_contexts$", "selinux property_contexts", R, "Pixel props (repair_mode, sota, pixelsystemservice, ssr, fingerprint ghbm, telephony ntn); ship today's generic file"),
 ("system_ext", r"^etc/selinux/system_ext_(service|keystore2_key|tee_service|hwservice)_contexts$", "selinux service contexts", R, "service_contexts names only com.google.edgetpu; the rest are empty; ship empty"),
 ("system_ext", r"^etc/selinux/system_ext_mac_permissions\.xml$", "selinux mac_permissions", R, "only seinfo uwb (Qorvo cert 8ffa6122..); Settings/SystemUI get seinfo platform from plat_mac_permissions (cert 09d0f80a.. matches both APKs); ship today's file"),
 ("system_ext", r"^etc/selinux/(bug_map|system_ext_sepolicy_and_mapping\.sha256)$", "selinux bug_map/sha", R, "regenerate for the shipped (empty) policy; a hash mismatch only forces on-device compile"),
 ("system_ext", r"^etc/selinux/mapping/", "selinux mapping", R, "202604.cil (5.7 KB) maps the dropped policy; ship today's empty/1-byte set; no 30.0 file needed for an empty system_ext policy"),
 ("system_ext", r"^apex/com\.android\.hardware\.biometrics\.(face|fingerprint)\.virtual\.apex$", "APEX virtual biometrics", D, "emulator fake face/fingerprint HALs; would advertise biometrics this device lacks (today's GSI carries the fingerprint one: drop it there too)"),
 ("system_ext", r"^apex/com\.google\.android\.compos\.apex$", "APEX compos", D, "isolated compilation in a pKVM VM; kernel 4.19 / SM6350 has no pKVM (CP4A system/apex com.google.android.virt is EROFS as well)"),
 ("system_ext", r"^lib64/com\.google\.edgetpu", "edgetpu NDK libs", D, "Tensor TPU client libraries"),
 ("system_ext", r"^lib64/libhbmsvmanager_jni\.so$", "HbmSVManager JNI", D, "Pixel display HBM; app dropped"),
 ("system_ext", r"^lib64/libpowerstatshaldataprovider\.so$", "power stats provider", D, "Pixel power-stats HAL data provider"),
 ("system_ext", r"^lib(64)?/hw/android\.hidl\.memory@1\.0-impl\.so$", "hidl memory impl", K, "passthrough impl loaded by hidl_memory; today's image carries lib64/hw/android.hidl.memory@1.0-impl.so"),
 ("system_ext", r"^framework/(oat/arm(64)?/)?androidx\.window\.(extensions|sidecar)\.", "jars androidx.window.*", K, "Jetpack WindowManager extensions (activity embedding, two-pane Settings); persist.wm.extensions.enabled=true in the product props to keep"),
 ("system_ext", r"^framework/(oat/arm(64)?/)?SatelliteClient\.", "jar SatelliteClient", D, "android.telephony.satellite library; no modem"),
 ("system_ext", r"^framework/(oat/arm(64)?/)?com\.android\.extensions\.computercontrol\.", "jar computercontrol", D, "Velvet-only optional library"),
 ("system_ext", r"^framework/(oat/arm(64)?/)?com\.android\.hotwordenrollment\.common\.util\.", "jar hotwordenrollment", D, "hotword apps dropped"),
 ("system_ext", r"^framework/(oat/arm(64)?/)?(com\.google\.android\.camera\.extensions|com\.google\.pixel\.camera\.)", "jars Pixel camera", D, "camera libraries; no camera"),
 ("system_ext", r"^framework/(oat/arm(64)?/)?google-ril\.", "jar google-ril", D, "Google RIL; no modem"),
 ("system_ext", r"^framework/oat/arm64/apex@com\.android\.compos@", "compos boot image", D, "dexpreopt of the dropped compos APEX"),
 ("system_ext", r"^bin/hwservicemanager$", "bin hwservicemanager", K, "see init: hwservicemanager; labelled by plat_file_contexts (/system/system_ext/bin/hwservicemanager)"),
 ("system_ext", r"^bin/wificond$", "bin wificond", K, "see init: wificond; labelled by plat_file_contexts"),
 ("system_ext", r"^bin/hw/android\.hidl\.allocator@1\.0-service$", "bin hidl allocator", K, "see init: hidl_memory; labelled hal_allocator_default_exec by plat_file_contexts"),
 ("system_ext", r"^bin/(bluetooth_gci|gs_watchdogd)$", "bin Pixel daemons", D, "see their init files; hardware-bound"),
 ("system_ext", r"^bin/hw/vendor\.google\.edgetpu", "bin edgetpu service", D, "Tensor TPU"),
 ("system_ext", r"^bin/(backup_ota_log|convert_to_ext4)\.sh$", "bin Pixel OTA scripts", D, "no rc in system_ext starts them (Pixel vendor init does); labels exist only in Pixel policy"),
 # ---------- product ----------
 ("product", r"^etc/build\.prop$", "product build.prop", R, "tangorpro identity, Titan-M2 strongbox, BT/zram/radio tuning for Tensor; replaced by our PRODUCT_PROPS plus the generic lines listed in section 3"),
 ("product", r"^etc/NOTICE\.xml\.gz$", "license notices", K, "legal notices"),
 ("product", r"^etc/(aconfig_flags\.pb|aconfig/)", "aconfig flag storage", K, "aconfig storage for the product container (tiny)"),
 ("product", r"^etc/build_flags\.json$", "build flags record", K, "harmless text record"),
 ("product", r"^etc/fonts_customization\.xml$", "font customization", K, "registers google-sans* and the Material 3 Expressive variable-* families used by the Pixel UI apps; needs product/fonts"),
 ("product", r"^etc/(fs_config_dirs|fs_config_files|group|passwd|linker\.config\.pb)$", "empty config stubs", K, "0-byte files; today's image has the same"),
 ("product", r"^etc/fstab\.postinstall$", "A/B postinstall fstab", D, "postinstall for the product slot; no slot b on this device"),
 ("product", r"^etc/preferred-apps/google\.xml$", "preferred apps", K, "same file today's image carries; entries for absent apps are ignored"),
 ("product", r"^etc/firmware/music_detector\.", "Now Playing models", D, "ambient music detector for the Pixel AoC DSP"),
 ("product", r"^etc/vintf/compatibility_matrix\.xml$", "product FCM", D, "Pixel HAL requirements (edgetpu, Samsung radio, fingerprints42, pixel display, touch context...)"),
 ("product", r"^etc/security/fsverity/", "GMS / Play fs-verity certs", K, "gms_fsverity_cert.der and play_store_fsi_cert.der; today's image carries both (Play updates of GMS/Play Store)"),
 ("product", r"^etc/ambient/", "Now Playing database", D, "51.5 MiB song fingerprint DB for Pixel Now Playing"),
 ("product", r"^etc/permissions/privapp-permissions-google-p\.xml$", "privapp Google product", K, "privileged permissions for gms (139), vending, configupdater, settings.intelligence, setupwizard, partnersetup; today's image carries the same file name"),
 ("product", r"^etc/permissions/com\.google\.android\.verifier\.xml$", "privapp verifier", K, "today's image carries it"),
 ("product", r"^etc/permissions/split-permissions-google\.xml$", "split permissions", K, "GMS ACTIVITY_RECOGNITION split; today's image carries it"),
 ("product", r"^etc/permissions/(android\.software\.angle|com\.google\.SSRestartDetector|com\.google\.android\.apps\.(diagnosticstool|mediashell|nest\.castauth|nest\.dockmanager\.app|setupwizard\.searchselector)|com\.google\.android\.odad|com\.google\.assistant\.hubui|privapp-permissions-glasses-core|privapp-permissions-google-(pearl|spoon)|velvet_app-privapp-permissions)\.xml$", "privapp files for dropped apps", D, "each names only a dropped package (angle, SSRestartDetector, diagnosticstool, mediashell, castauth, dockmanager, searchselector, odad, hubui, glasses, pixel.agent, pixel.psi, Velvet)"),
 ("product", r"^etc/permissions/com\.google\.android\.feature\.aicore_gms_onboarded\.xml$", "feature AICORE_GMS_ONBOARDED", D, "tells GMS AICore is present; it is not"),
 ("product", r"^etc/permissions/com\.google\.pixel\.camera\.", "Pixel camera impl libraries", D, "camera"),
 ("product", r"^etc/default-permissions/default-permissions-verifier\.xml$", "default grants verifier", K, "today's image carries it"),
 ("product", r"^etc/default-permissions/", "default grants other", D, "packages dropped (GoogleCamera, voiceaccess, scone, mediashell, ambient streaming, talkback, weather...); the one kept package in default-permissions.xml, settings.intelligence, needs no default grant to work"),
 ("product", r"^etc/sysconfig/google\.xml$", "sysconfig google.xml", K, "GMS/Play allowlists; identical to today's except one line (immutable-background-and-data-saver com.google.android.gms)"),
 ("product", r"^etc/sysconfig/google-hiddenapi-package-whitelist\.xml$", "hidden-api allowlist", K, "today's image carries it"),
 ("product", r"^etc/sysconfig/(google-initial-package-stopped-states|google-install-constraints-package-allowlist|google-staged-installer-whitelist|google-system-apps-update-ownership)\.xml$", "Play install policy", K, "initial stopped states (Chrome, Play not stopped), install-constraints allowlist for Mainline packages, Play as staged installer (APEX/Mainline updates, M4); update-ownership is empty"),
 ("product", r"^etc/sysconfig/preinstalled-packages-merged-product\.xml$", "user-type install list", K, "install-in-user-type for gms, gsf, vending, nexuslauncher, apps.wallpaper (FULL), storagemanager...; absent packages ignored"),
 ("product", r"^etc/sysconfig/app-lock-exempt-pixel\.xml$", "app-lock exemptions", K, "exempts com.android.settings (kept) and four dropped apps from App lock"),
 ("product", r"^etc/sysconfig/google_build\.xml$", "features GOOGLE_BUILD/GOOGLE_EXPERIENCE", K, "generic GMS-device features (EXCHANGE_6_2, GOOGLE_BUILD, GOOGLE_EXPERIENCE), not Pixel; see risks"),
 ("product", r"^etc/sysconfig/allowed_apex_com\.google\.android\.gmssystem\.xml$", "allowed vendor APEX gmssystem", D, "lets Play install com.google.android.gmssystem APEX updates; that APEX is EROFS and cannot mount on 4.19"),
 ("product", r"^etc/sysconfig/(pixel_experience_20\d\d(_midyear)?|pixel_tablet_experience_2023|nexus)\.xml$", "Pixel experience features", D, "PIXEL_20xx/PIXEL_TABLET_2023/PIXEL_EXPERIENCE features + modem power-save entries; SystemUITitan and SettingsGoogle test PIXEL_TABLET_2023_EXPERIENCE / PIXEL_EXPERIENCE (strings in their dex), so declaring them switches on Pixel-hardware paths"),
 ("product", r"^etc/sysconfig/(ambient_data|communal|contextual_search|game_service|google_xr_projected|kids_home_experience|nga)\.xml$", "feature flags for dropped apps", D, "AMBIENT_DATA, communal_mode + cast_receiver (hub), CONTEXTUAL_SEARCH (Circle to Search, Velvet), game_service, XR, Kids, NGA assistant"),
 ("product", r"^etc/sysconfig/(GoogleCamera_6gb_or_more_ram|google-nest-hiddenapi-package-whitelist|pixel_docking_experience_2022|pixel_2017-initial-package-stopped-states|pixel_tablet-initial-package-stopped-states)\.xml$", "sysconfig for dropped apps", D, "camera, dock manager, Pixel diagnostics, chromecast app"),
 ("product", r"^etc/sysconfig/component-overrides\.xml$", "component overrides", D, "enables SystemUI DreamOverlayService + LowLightClockDreamService and Settings DreamSetupActivity for the dock; disables dreams of dropped apps"),
 ("product", r"^etc/appcompat/compat_framework_overrides\.xml$", "per-app compat overrides", D, "157 Pixel large-screen app-compat overrides; not in today's image; plan 5.3 large-screen caution"),
 ("product", r"^etc/selinux/product_seapp_contexts$", "selinux seapp", R, "19 entries, all for dropped apps (pixelsupport, mediashell, camera services, GoogleCamera, betterbug, omadm); ship empty like today"),
 ("product", r"^etc/selinux/product_sepolicy\.cil$", "selinux policy", R, "321 KB Pixel product policy; nothing kept needs it; ship today's 1-byte file"),
 ("product", r"^etc/selinux/product_service_contexts$", "selinux service_contexts", R, "Pixel camera binder services, telephony.oem.oemrilhook; ship empty"),
 ("product", r"^etc/selinux/product_property_contexts$", "selinux property_contexts", R, "only ro.odm.cast.ssid_suffix (Cast dock); ship today's file"),
 ("product", r"^etc/selinux/product_mac_permissions\.xml$", "selinux mac_permissions", R, "seinfo PixelSupport and mediashell certs only; ship today's file"),
 ("product", r"^etc/selinux/(product_(file|hwservice|keystore2_key|tee_service)_contexts|product_sepolicy_and_mapping\.sha256|mapping/)", "selinux other", R, "empty or mapping for the dropped policy; ship today's set"),
 ("product", r"^apex/com\.google\.android\.gmssystem\.prodvic\.apex$", "APEX gmssystem.prodvic", D, "DROP the container, KEEP its APK: payload is EROFS (magic e2e1f5e0, 'Required upstream Linux kernel version: 5.4'), kernel 4.19 has no EROFS, so apexd cannot mount it; it is a vendor-codepath APEX (allowed_apex_...gmssystem.xml) and the plan excludes it. Its only content is priv-app/PrebuiltGmsCoreVic.apk (com.google.android.gms 26.32.37), its privapp allowlist (covered by privapp-permissions-google-p.xml) and an install-in-user-type file (covered by preinstalled-packages-merged-product.xml)"),
 ("product", r"^framework/(oat/arm(64)?/)?libhwinfo\.", "jar libhwinfo", D, "Pixel hardware-info library; no kept APK names it"),
 ("product", r"^overlay/", "overlays", None, "see table 2.3"),
]
rows = list(csv.DictReader(open(f"{INV}/config.tsv"), delimiter="\t"))
groups = collections.OrderedDict()
for r in rows:
    part, path, b = r["partition"], r["path"], int(r["bytes"])
    for p, rx, g, dec, why in RULES:
        if p == part and re.search(rx, path):
            key = (part, g)
            if key not in groups: groups[key] = [dec, why, [], 0]
            groups[key][2].append(path); groups[key][3] += b
            break
    else:
        sys.exit(f"unmatched: {part} {path}")
keep = collections.Counter()
out = []
for part in ("system_ext", "product"):
    out.append(f"\n### 4.{1 if part=='system_ext' else 2} {part} configuration (config.tsv rows with partition {part})\n")
    out.append("| Decision | Group | Files | KiB | Reason and evidence |")
    out.append("|---|---|---|---|---|")
    for (p, g), (dec, why, files, b) in groups.items():
        if p != part or dec is None: continue
        fl = ", ".join(files) if len(files) <= 6 else ", ".join(files[:4]) + f", ... ({len(files)} files)"
        out.append(f"| **{dec}** | {g} | {fl} | {b/1024:.0f} | {why} |")
        if dec == K: keep[part] += b
open(sys.argv[1], "w").write("\n".join(out) + "\n")
# machine-readable form (2026-11-11, milestone 5): one row per file
with open(sys.argv[2] if len(sys.argv) > 2 else sys.argv[1].rsplit(".", 1)[0] + "-cfg.tsv", "w") as t:
    t.write("partition\tdecision\tpath\n")
    for (p, g), (dec, why, files, b) in groups.items():
        if dec is None: continue
        for f in files:
            t.write(f"{p}\t{dec}\t{f}\n")
print("config keep bytes", dict(keep), {k: f"{v/1048576:.2f}" for k, v in keep.items()})
print("groups", len(groups), "rows", len(rows))
