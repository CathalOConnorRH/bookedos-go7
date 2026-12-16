#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Derive an offline Color 7 bring-up system image."""

import argparse
import hashlib
import io
import json
import re
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path

BASE_SHA = "ed6edebd20e7fda85f4f4261c24a6abd32d0a2889e6b73306e27be901452aa27"
A16_BASE_SHA = "a0704a7909328cc077f314f25ed47c5ce02b4a095cc932dd36060e4a90d333a8"
A17_BOOT_BASE_SHA = "36ae280b4b5b3f4a98a355fc99e780b4f6232f0927102e31af28586aab6ea3f5"
A17_ARMV8A_BASE_SHA = "668a6e95e164f6bad0a029ca69805e3a6bfe3bb6ce14937a52b2b15ae5ff8123"
A17_GAPPS_SHA = "3e4cbb79d9b5caf74ebbbfaacf2097a59c48ad9432eaeff4c879842fda3bbd75"
WAVEFORM_SHA = "85a613f40daced2668dc05a45e88d5f0af5ebb018e42d46c4b0d5717c548c08f"
BRIDGE_SHA = "0e136570302f3c498b2ccc028e07bb5276eb2e09d1c65d1cbd49b9820a85f2d5"
A16_BRIDGE_SHA = "a62d7c0085f74a05e898f09124f28a47c5fb1a4aae327e52ab5d2cd909cf2deb"
A16_SLEEP_BRIDGE_SHA = "aa8621f53fb7f62856874feb337e52c494f64be0565a034d47d351fe69f4d976"
A16_FRONTLIGHT_BRIDGE_SHA = "8e0313041cb03f54d3e2763bf253cdc6ed9c73844c9cf45f1bc0dd62bc220747"
A16_WARMTH_BRIDGE_SHA = "8d3cf7669b5588959cf706efe0f3f0f2f46a6d958efc2e786f13eeaf0f854fe1"
A17_SLEEP_HOLD_BRIDGE_SHA = "cbe1c6259a3fad3c2120ebbc4bc39d6de18bb9203be4294a0c00a1003a16f6f0"
A17_NATIVE_SHADE_BRIDGE_SHA = "3b52238560c4684f1d76b59a8b275ddce120a32c7fc58e26d505818a41470179"
A17_IDLE_ART_BRIDGE_SHA = "294ae6cefe8588780a7dbb9892807b01f9e9a4cf2c80400fcb87fd234b4c6738"
SLEEP_APK_SHA = "442594a271b2619cc409811535d8621912d02afee773500a4cdcc334b2c2b7ae"
WARMTH_APK_SHA = "56ebb7168141f960b75e3564b7e6f5d79e1b095d99ac697244ff4dec0e90657e"
A17_KEYBOARD_APK_SHA = "66033a20157d729c8bcaf440d1591f8200c58457dcc38b5a5afb7ac2784407f3"


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def e2tool(name):
    for directory in ("/opt/homebrew/opt/e2fsprogs/sbin", "/usr/local/opt/e2fsprogs/sbin"):
        found = Path(directory) / name
        if found.is_file():
            return str(found)
    return shutil.which(name) or name


def build(base, waveform, bridge, output):
    for path, digest in ((base, BASE_SHA), (waveform, WAVEFORM_SHA), (bridge, BRIDGE_SHA)):
        if sha256(path) != digest:
            raise ValueError(f"{path} does not match the Color 7 test build inputs")
    boot_config = "/system/etc/booxos"
    update_config = "/system/etc/bookedos"
    removed = (
        "/system/etc/init/bookedos-updater.rc",
        "/system/priv-app/BookedUpdater/BookedUpdater.apk",
        f"{update_config}/channel.json",
        f"{update_config}/keys.json",
        f"{update_config}/keys/root-1.pem",
        f"{boot_config}/epd.override",
    )
    version = {
        "schema": 2, "name": "1.1.7-color7-test", "build": 2026120402,
        "base": "a17-20261204-1443", "device": "GoColor7", "device_id": "goc7",
        "variant": "lineage", "channel_family": "goc7-lineage",
    }
    replacements = {
        "/system/bin/epdbridge": (bridge.read_bytes(), "100755", "shell_exec"),
        "/waveform/eink_waveform.wbf": (waveform.read_bytes(), "100644", "rootfs"),
        "/system/etc/epdbridge.device": (b"gocolor7\n", "100644", "system_file"),
        f"{boot_config}/epd.conf.default": (b"adb_root=0\nra_ini=0\n", "100644", "system_file"),
        f"{update_config}/version.json": (
            (json.dumps(version, indent=2) + "\n").encode(), "100644", "system_file"
        ),
    }
    edit_image(base, output, removed, lambda _: ({}, replacements))


def build_a16(base, waveform, adb_key, output, bridge=None, sleep_apk=None, frontlight=False, warmth_slider=False):
    if sha256(base) != A16_BASE_SHA:
        raise ValueError("base does not match the tested TrebleDroid Android 16 image")
    if sha256(waveform) != WAVEFORM_SHA:
        raise ValueError("waveform does not match the stock Color 7 waveform")
    bridge_sha = A16_SLEEP_BRIDGE_SHA if sleep_apk is not None else A16_BRIDGE_SHA
    if frontlight:
        if sleep_apk is None:
            raise ValueError("the front-light test requires the sleep-capable Color 7 build")
        bridge_sha = A16_FRONTLIGHT_BRIDGE_SHA
    if warmth_slider:
        if not frontlight:
            raise ValueError("the warmth slider requires Color 7 front-light control")
        bridge_sha = A16_WARMTH_BRIDGE_SHA
    if bridge is not None and sha256(bridge) != bridge_sha:
        raise ValueError("bridge does not match the tested Color 7 binary")
    apk_sha = WARMTH_APK_SHA if warmth_slider else SLEEP_APK_SHA
    if sleep_apk is not None and (bridge is None or sha256(sleep_apk) != apk_sha):
        raise ValueError("sleep artwork requires the tested Color 7 bridge and APK")
    key = adb_key.read_bytes().strip()
    if not re.fullmatch(rb"[A-Za-z0-9+/=]{700,750}(?: [^\r\n]+)?", key):
        raise ValueError("expected one Android ADB public key")
    removed = ("/system/etc/init/phh-ota.rc", "/system/etc/init/phh-remotectl.rc")

    def prepare(debugfs):
        system = "/system/build.prop"
        product = "/system/product/etc/build.prop"
        system_props = debugfs(f"cat {system}")
        product_props = debugfs(f"cat {product}")
        if "ro.system.build.version.sdk=36\n" not in system_props or not product_props:
            raise ValueError("Android 16 build properties could not be read")
        # The candidate defaults to unauthenticated ADB. Trust the debugging Mac only.
        system_props = re.sub(r"(?m)^(?:ro.adb.secure|persist.sys.usb.config)=.*\n", "", system_props)
        variant = "display-r5" if bridge is not None else "boot"
        if sleep_apk is not None:
            variant = "display-r7"
        if frontlight:
            variant = "display-r8"
        if warmth_slider:
            variant = "display-r9"
        system_props += f"\nro.adb.secure=1\npersist.sys.usb.config=adb\nro.booxos.build=gocolor7-a16-{variant}-test\n"
        product_props = re.sub(r"(?m)^persist.vendor.usb.config=.*\n", "", product_props)
        product_props += "\npersist.vendor.usb.config=adb\n"
        directories = {}
        replacements = {
            system: (system_props.encode(), "100600", "system_file"),
            product: (product_props.encode(), "100644", "system_file"),
            "/system/product/etc/security/adb_keys": (key + b"\n", "100644", "adb_keys_file"),
            "/system/etc/epdbridge.device": (b"gocolor7\n", "100644", "system_file"),
            "/waveform/eink_waveform.wbf": (waveform.read_bytes(), "100644", "rootfs"),
        }
        if bridge is not None:
            if re.search(r"(?m)^vendor\.display\.disable_partial_split=", system_props + "\n" + product_props):
                raise ValueError("base already configures the display composer partial split setting")
            replacements[system] = (
                (system_props + "vendor.display.disable_partial_split=1\n").encode(),
                "100600", "system_file",
            )
            init = Path(__file__).resolve().parents[2] / "tools/epdbridge/gocolor7/android16.rc"
            replacements["/system/bin/epdbridge"] = (bridge.read_bytes(), "100755", "phhsu_exec")
            service = init.read_bytes()
            if sleep_apk is not None:
                apk_dir = "/system/app/BookedSleepScreen"
                apk_file = f"{apk_dir}/BookedSleepScreen.apk"
                directories[apk_dir] = "system_file"
                replacements[apk_file] = (sleep_apk.read_bytes(), "100644", "system_file")
                anchor = b"    setenv EPDBRIDGE_ANDROID_POWER 1\n"
                if service.count(anchor) != 1:
                    raise ValueError("expected one Android power setting in the Color 7 init service")
                service = service.replace(anchor, anchor + f"    setenv EPDBRIDGE_SLEEP_ART {apk_file}\n".encode())
                if frontlight:
                    service = service.replace(anchor, anchor + b"    setenv EPDBRIDGE_COLOR7_FRONTLIGHT 1\n")
                if warmth_slider:
                    service = service.replace(anchor, anchor + b"    setenv EPDBRIDGE_COLOR7_WARMTH_SLIDER 1\n")
            replacements["/system/etc/init/gocolor7-epdbridge.rc"] = (service, "100644", "system_file")
        return directories, replacements

    edit_image(base, output, removed, prepare)


def add_a17_gapps(package, directories, replacements):
    gms_apex = "system/product/apex/com.google.android.gmssystem.prodvic.apex"
    gms_dir = "/system/product/priv-app/PrebuiltGmsCore"
    with zipfile.ZipFile(package) as archive:
        paths = sorted(entry.filename for entry in archive.infolist()
                       if not entry.is_dir() and entry.filename.startswith("system/")
                       and entry.filename != gms_apex
                       and not entry.filename.startswith(("system/addon.d/", "system/product/priv-app/VelvetTitan/")))
        for name in paths:
            path = Path(name)
            for parent in reversed(path.parents):
                if parent != Path("."):
                    directories.setdefault(f"/{parent}", "system_file")
            mode = "100755" if path.suffix in ("", ".sh") else "100644"
            replacements[f"/{name}"] = (archive.read(name), mode, "system_file")

        # BOOX lacks EROFS. Install the original Google-signed Play Services APK
        # as a privileged product app, as the BookedOS CP4A assembler does.
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            apex = root / "gms.apex"
            with archive.open(gms_apex) as source, apex.open("wb") as target:
                shutil.copyfileobj(source, target)
            with zipfile.ZipFile(apex) as bundle:
                payload = Path(bundle.extract("apex_payload.img", root))
            extracted = root / "extracted"
            subprocess.run(["fsck.erofs", f"--extract={extracted}", payload], check=True, capture_output=True)
            matches = list(extracted.rglob("PrebuiltGmsCoreVic.apk"))
            if len(matches) != 1:
                raise ValueError("expected one Google Play Services APK inside the pinned APEX")
            directories[gms_dir] = "system_file"
            replacements[f"{gms_dir}/PrebuiltGmsCoreVic.apk"] = (matches[0].read_bytes(), "100644", "system_file")


def add_a17_boot_markers(debugfs, replacements):
    path = "/system/etc/init/hw/init.rc"
    rc = debugfs(f"cat {path}")
    marker_dir = "/metadata/gocolor7-a17-boot"
    hooks = {
        "on early-init\n": (
            f"    mkdir {marker_dir} 0700 root root\n"
            f"    write {marker_dir}/01-early-init 1\n"
            f"    copy /proc/mounts {marker_dir}/early-mounts.txt\n"
        ),
        "    exec_start apexd-bootstrap\n": f"    write {marker_dir}/03-after-apexd-bootstrap 1\n",
        "on post-fs\n": f"    write {marker_dir}/05-post-fs 1\n",
        "on post-fs-data\n": f"    write {marker_dir}/06-post-fs-data 1\n",
        "on zygote-start\n": f"    write {marker_dir}/07-zygote-start 1\n",
    }
    for anchor, actions in hooks.items():
        if rc.count("\n" + anchor) != 1:
            raise ValueError(f"expected exactly one Android 17 init hook: {anchor.strip()}")
        rc = rc.replace("\n" + anchor, "\n" + anchor + actions, 1)
    if "reboot_on_failure reboot,bootloader,bootstrap-apexd-failed" not in debugfs(
        "cat /system/etc/init/apexd.rc"
    ):
        raise ValueError("unexpected apexd-bootstrap failure handling")
    bootstrap = "    exec_start apexd-bootstrap\n"
    rc = rc.replace(bootstrap, f"    write {marker_dir}/02-before-apexd-bootstrap 1\n" + bootstrap, 1)
    apex_config = f"    write {marker_dir}/03-after-apexd-bootstrap 1\n    perform_apex_config\n"
    if rc.count(apex_config) != 1:
        raise ValueError("unexpected init actions between APEX bootstrap and configuration")
    rc = rc.replace(apex_config, apex_config + f"    write {marker_dir}/04-after-apex-config 1\n")
    replacements[path] = (rc.encode(), "100644", "system_file")


def add_a17_apex_snapshot(debugfs, replacements, helper):
    init_path = "/system/etc/init/hw/init.rc"
    apexd_path = "/system/etc/init/apexd.rc"
    policy_path = "/system/etc/selinux/plat_sepolicy.cil"
    failure = "    reboot_on_failure reboot,bootloader,bootstrap-apexd-failed\n"
    apexd = debugfs(f"cat {apexd_path}")
    if apexd.count(failure) != 1:
        raise ValueError("unexpected APEX bootstrap failure action")
    # Let the diagnostic service collect the ring before init restarts the tablet.
    apexd = apexd.replace(failure, "    stdio_to_kmsg\n")
    apexd += (
        "\nservice gocolor7-apex-snapshot /system/bin/gocolor7-apex-snapshot\n"
        "    user root\n"
        "    group system\n"
        "    disabled\n"
        "    oneshot\n"
        "    capabilities SYSLOG\n"
    )
    init, mode, label = replacements[init_path]
    anchor = b"    exec_start apexd-bootstrap\n"
    if init.count(anchor) != 1:
        raise ValueError("unexpected APEX bootstrap call")
    init = init.replace(anchor,
                        b"    write /proc/sys/kernel/printk_devkmsg on\n"
                        b"    copy /proc/sys/kernel/printk_devkmsg /metadata/gocolor7-a17-boot/printk-devkmsg\n"
                        + anchor +
                        b"    exec_start gocolor7-apex-snapshot\n"
                        b"    write /proc/sys/kernel/printk_devkmsg ratelimit\n"
                        b"    setprop sys.powerctl reboot,bootloader,gocolor7-apex-snapshot\n")
    policy = debugfs(f"cat {policy_path}")
    if "(type apexd)" not in policy:
        raise ValueError("APEX SELinux domain missing")
    policy += "\n(allow apexd kernel (system (syslog_read)))\n(allow apexd self (capability2 (syslog)))\n"
    policy += (
        "(type gocolor7_proc_printk_devkmsg)\n"
        "(typeattributeset fs_type (gocolor7_proc_printk_devkmsg))\n"
        "(typeattributeset proc_type (gocolor7_proc_printk_devkmsg))\n"
        '(genfscon proc "/sys/kernel/printk_devkmsg" (u object_r gocolor7_proc_printk_devkmsg ((s0) (s0))))\n'
        "(allow init gocolor7_proc_printk_devkmsg (file (getattr open read write)))\n"
    )
    replacements[init_path] = (init, mode, label)
    replacements[apexd_path] = (apexd.encode(), "100644", "system_file")
    replacements[policy_path] = (policy.encode(), "100644", "system_file")
    replacements["/system/bin/gocolor7-apex-snapshot"] = (helper.read_bytes(), "100755", "apexd_exec")


def add_a17_post_fs_snapshot(debugfs, replacements, helper, *, late_boot_log=False, capture_sigill=False):
    init_path = "/system/etc/init/hw/init.rc"
    policy_path = "/system/etc/selinux/plat_sepolicy.cil"
    init, mode, label = replacements[init_path]
    command = b"    exec - system system -- /system/bin/vdc checkpoint markBootAttempt\n"
    if init.count(command) != 1 or b"\non late-fs\n" not in init:
        raise ValueError("unexpected Android 17 filesystem init actions")
    init = init.replace(command,
                        b"    start gocolor7-post-fs-snapshot\n"
                        b"    write /metadata/gocolor7-a17-boot/before-vdc 1\n" + command +
                        b"    write /metadata/gocolor7-a17-boot/after-vdc 1\n")
    init = init.replace(b"\non late-fs\n",
                        b"\non late-fs\n    write /metadata/gocolor7-a17-boot/late-fs 1\n", 1)
    if late_boot_log:
        aconfig = b"    exec_start mainline_aconfigd_init\n"
        if init.count(aconfig) != 1:
            raise ValueError("unexpected Android 17 mainline aconfig initialization")
        init = init.replace(
            aconfig,
            b"    write /metadata/gocolor7-a17-boot/before-mainline-aconfigd 1\n"
            + aconfig
            + b"    write /metadata/gocolor7-a17-boot/after-mainline-aconfigd 1\n",
        )
    capabilities = b"SYSLOG DAC_READ_SEARCH" if capture_sigill else b"SYSLOG"
    init += (
        b"\nservice gocolor7-post-fs-snapshot /system/bin/gocolor7-post-fs-snapshot\n"
        b"    user root\n"
        b"    group system\n"
        b"    disabled\n"
        b"    oneshot\n"
        b"    capabilities " + capabilities + b"\n"
    )
    policy = debugfs(f"cat {policy_path}")
    policy += "\n(allow apexd kernel (system (syslog_read)))\n(allow apexd self (capability2 (syslog)))\n"
    if capture_sigill:
        policy += (
            "(allow crash_dump bpfloader (process (ptrace)))\n"
            "(allow apexd system_data_root_file (dir (search)))\n"
            "(allow apexd tombstone_data_file (dir (getattr open read search)))\n"
            "(allow apexd tombstone_data_file (file (getattr open read)))\n"
        )
    replacements[init_path] = (init, mode, label)
    replacements[policy_path] = (policy.encode(), "100644", "system_file")
    replacements["/system/bin/gocolor7-post-fs-snapshot"] = (helper.read_bytes(), "100755", "apexd_exec")


def add_a17_virt_apex(debugfs, replacements, rebuilt):
    path = "/system/apex/com.android.virt.apex"
    with tempfile.TemporaryDirectory() as work:
        original = Path(work) / "virt.apex"
        debugfs(f"dump {path} {original}")
        with zipfile.ZipFile(original) as before, zipfile.ZipFile(rebuilt) as after:
            for name in ("apex_manifest.pb", "apex_pubkey"):
                if before.read(name) != after.read(name):
                    raise ValueError(f"rebuilt virtualization APEX changed {name}")
            with after.open("apex_payload.img") as payload:
                if payload.read(1082)[1080:1082] != b"\x53\xef":
                    raise ValueError("rebuilt virtualization APEX must use an ext4 payload")
    replacements[path] = (rebuilt.read_bytes(), "100644", "system_file")


def add_a17_legacy_device_rules(debugfs, replacements):
    contexts_path = "/system/etc/selinux/plat_file_contexts"
    contexts = debugfs(f"cat {contexts_path}")
    policy = debugfs("cat /system/etc/selinux/plat_sepolicy.cil")
    if not contexts or re.search(r"(?m)^/dev/ion\s", contexts) or "(type ion_device)" not in policy:
        raise ValueError("unexpected SELinux file contexts for the legacy ION device")
    contexts = contexts.rstrip("\n") + "\n/dev/ion    u:object_r:ion_device:s0\n"
    replacements[contexts_path] = (contexts.encode(), "100644", "file_contexts_file")

    ueventd_path = "/system/etc/ueventd.rc"
    ueventd = debugfs(f"cat {ueventd_path}")
    modern = "import /vendor/etc/ueventd.rc\n"
    legacy = "import /vendor/ueventd.rc\n"
    if ueventd.count(modern) != 1 or legacy in ueventd:
        raise ValueError("unexpected vendor imports in Android 17 ueventd.rc")
    replacements[ueventd_path] = (ueventd.replace(modern, modern + legacy).encode(), "100644", "system_file")


def add_a17_boox_bpf_fix(debugfs, replacements, source):
    tethering = "/system/apex/com.android.tethering.capex"
    files = {
        "/system/etc/init/netbpfload.rc": ("100644", "system_file"),
        "/system/etc/init/netd.rc": ("100644", "system_file"),
        "/system/lib64/libfakeuname.so": ("100644", "system_lib_file"),
        "/system/bin/bpfmapmk": ("100755", "bpfloader_exec"),
        tethering: ("100644", "system_file"),
    }
    with tempfile.TemporaryDirectory() as work:
        for index, (path, (mode, label)) in enumerate(files.items()):
            extracted = Path(work) / str(index)
            subprocess.run(
                [e2tool("debugfs"), "-R", f'dump {path} "{extracted}"', source],
                check=True, capture_output=True,
            )
            replacements[path] = (extracted.read_bytes(), mode, label)

        original = Path(work) / "original.capex"
        debugfs(f'dump {tethering} "{original}"')
        with zipfile.ZipFile(original) as before, zipfile.ZipFile(io.BytesIO(replacements[tethering][0])) as after:
            with zipfile.ZipFile(io.BytesIO(before.read("original_apex"))) as original_apex, \
                    zipfile.ZipFile(io.BytesIO(after.read("original_apex"))) as patched_apex:
                if original_apex.read("apex_manifest.pb") != patched_apex.read("apex_manifest.pb"):
                    raise ValueError("the BookedOS BPF fix requires the matching tethering APEX version")

    # Preserve the diagnostic policy additions and allow the shipped preload only for these services.
    policy_path = "/system/etc/selinux/plat_sepolicy.cil"
    policy, mode, label = replacements.get(
        policy_path, (debugfs(f"cat {policy_path}").encode(), "100644", "system_file")
    )
    # The BOOX kernel labels pinned maps fs_bpf even under netd_shared.
    # Keep the fallback read-only and limited to Network Stack.
    for rule in (
        b"(allow init bpfloader (process (noatsecure)))",
        b"(allow init netd (process (noatsecure)))",
        b"(allow network_stack fs_bpf (file (read getattr)))",
    ):
        if rule not in policy.splitlines():
            policy += b"\n" + rule + b"\n"
    replacements[policy_path] = (policy, mode, label)


def add_a17_armv8a_netbpfload(replacements):
    tethering = "/system/apex/com.android.tethering.capex"
    with tempfile.TemporaryDirectory() as work:
        payload = Path(work) / "tethering.img"
        executable = Path(work) / "netbpfload"
        with zipfile.ZipFile(io.BytesIO(replacements[tethering][0])) as capex:
            with zipfile.ZipFile(io.BytesIO(capex.read("original_apex"))) as apex:
                payload.write_bytes(apex.read("apex_payload.img"))
        subprocess.run(
            [e2tool("debugfs"), "-R", f'dump /bin/netbpfload "{executable}"', payload],
            check=True, capture_output=True,
        )
        binary = executable.read_bytes()

    # In this pinned ELF, .text has the same virtual address and file offset.
    offset = 0x6804
    if (hashlib.sha256(binary).hexdigest() != "387a6501c13c2f46519d0a71dc99fb648b93d2a57eeff6a332a5dcf9395b0ce3"
            or binary[offset:offset + 4] != bytes.fromhex("08 c1 bf 38")):
        raise ValueError("unexpected netbpfload binary or LDAPRB instruction")
    # LDARB w8, [x8] preserves the byte load and supplies acquire ordering on Armv8-A.
    patched = binary[:offset] + bytes.fromhex("08 fd df 08") + binary[offset + 4:]
    replacements["/system/bin/netbpfload"] = (patched, "100750", "bpfloader_exec")

    init_path = "/system/etc/init/netbpfload.rc"
    init, mode, label = replacements[init_path]
    original = b"service bpfloader_boox /apex/com.android.tethering/bin/netbpfload\n"
    if init.count(original) != 1:
        raise ValueError("unexpected BOOX BPF loader service")
    replacements[init_path] = (
        init.replace(original, b"service bpfloader_boox /system/bin/netbpfload\n"), mode, label
    )

    contexts_path = "/system/etc/selinux/plat_file_contexts"
    contexts, mode, label = replacements[contexts_path]
    replacements[contexts_path] = (
        contexts + b"/system/bin/netbpfload    u:object_r:bpfloader_exec:s0\n", mode, label
    )


def add_a17_tethering_apex(replacements, rebuilt):
    compressed_path = "/system/apex/com.android.tethering.capex"
    with zipfile.ZipFile(io.BytesIO(replacements.pop(compressed_path)[0])) as capex:
        with zipfile.ZipFile(io.BytesIO(capex.read("original_apex"))) as original, zipfile.ZipFile(rebuilt) as candidate:
            if original.read("apex_manifest.pb") != candidate.read("apex_manifest.pb"):
                raise ValueError("the rebuilt tethering APEX changed its module manifest")
            with candidate.open("apex_payload.img") as payload:
                if payload.read(1082)[1080:1082] != b"\x53\xef":
                    raise ValueError("the rebuilt tethering APEX requires an ext4 payload")
    replacements["/system/apex/com.android.tethering.apex"] = (rebuilt.read_bytes(), "100644", "system_file")


def add_a17_memevents_fix(debugfs, replacements):
    path = "/system/lib64/libmemevents.so"
    with tempfile.TemporaryDirectory() as work:
        source = Path(work) / "libmemevents.so"
        debugfs(f'dump {path} "{source}"')
        binary = source.read_bytes()

    # CP3A's .init_array points to the same aborting constructor as the June BOOX fix.
    offset = 0x40ec
    if (hashlib.sha256(binary).hexdigest() != "b6296448580ff5766b82ec1f4ccc14d376662f57c704ec0fd51f6dcc557e3841"
            or binary[offset:offset + 4] != bytes.fromhex("fd 7b ba a9")):
        raise ValueError("unexpected CP3A libmemevents constructor")
    patched = binary[:offset] + bytes.fromhex("c0 03 5f d6") + binary[offset + 4:]
    replacements[path] = (patched, "100644", "system_lib_file")


def add_a17_optional_ringbuf(debugfs, replacements):
    path = "/system/bin/bpfloader"
    with tempfile.TemporaryDirectory() as work:
        source = Path(work) / "bpfloader"
        debugfs(f'dump {path} "{source}"')
        binary = source.read_bytes()

    # In the pinned CP3A Rust loader the descriptor starts at 0x11fc0.
    # Its critical flag is at +0x40; false logs the error and continues the loop.
    descriptor = 0x11fc0
    critical = descriptor + 0x40
    filename = b"/system/etc/bpf/bpfRingbufProg.bpf"
    if (hashlib.sha256(binary).hexdigest() != "4ad1f698c4081ef24fd016240f9f7a26c3380335e98a48bccff5af3b3b329078"
            or binary[0x5636:0x5636 + len(filename)] != filename
            or binary[descriptor:descriptor + 16] != bytes.fromhex("36560000000000002200000000000000")
            or binary[critical] != 1):
        raise ValueError("unexpected CP3A BPF ring-buffer test descriptor")
    patched = binary[:critical] + b"\0" + binary[critical + 1:]
    replacements[path] = (patched, "100755", "bpfloader_platform_exec")


def add_a17_display_bridge(debugfs, directories, replacements, bridge, *, frontlight=False, frontlight_apk=None, sleep_artwork=False):
    rc = Path(__file__).resolve().parents[2] / "tools/epdbridge/gocolor7/android17.rc"
    replacements["/system/bin/epdbridge"] = (bridge.read_bytes(), "100755", "gocolor7_epdbridge_exec")
    service = rc.read_bytes()
    if frontlight:
        config = b"    setenv EPDBRIDGE_COLOR7_FRONTLIGHT 1\n"
        if frontlight_apk is not None:
            config += b"    setenv EPDBRIDGE_COLOR7_WARMTH_SLIDER 1\n"
            apk_dir = "/system/app/BookedSleepScreen"
            directories[apk_dir] = "system_file"
            replacements[f"{apk_dir}/BookedSleepScreen.apk"] = (frontlight_apk.read_bytes(), "100644", "system_file")
            if sleep_artwork:
                config += f"    setenv EPDBRIDGE_SLEEP_ART {apk_dir}/BookedSleepScreen.apk\n".encode()
        anchor = b"    setenv EPDBRIDGE_ANDROID_POWER 1\n"
        if service.count(anchor) != 1:
            raise ValueError("expected one Android power setting in the Color 7 init service")
        service = service.replace(anchor, anchor + config)
    replacements["/system/etc/init/gocolor7-epdbridge.rc"] = (service, "100644", "system_file")
    policy_path = "/system/etc/selinux/plat_sepolicy.cil"
    policy, mode, label = replacements.get(
        policy_path, (debugfs(f"cat {policy_path}").encode(), "100644", "system_file")
    )
    # Keep permissive access local to the test bridge and its helper processes.
    policy += b"""
(type gocolor7_epdbridge)
(roletype object_r gocolor7_epdbridge)
(roletype r gocolor7_epdbridge)
(typeattributeset domain (gocolor7_epdbridge))
(typeattributeset coredomain (gocolor7_epdbridge))
(typepermissive gocolor7_epdbridge)
(type gocolor7_epdbridge_exec)
(roletype object_r gocolor7_epdbridge_exec)
(typeattributeset file_type (gocolor7_epdbridge_exec))
(typeattributeset exec_type (gocolor7_epdbridge_exec))
(typeattributeset system_file_type (gocolor7_epdbridge_exec))
(allow init gocolor7_epdbridge (process (transition siginh rlimitinh noatsecure)))
(allow init gocolor7_epdbridge_exec (file (getattr open read map execute)))
(allow gocolor7_epdbridge gocolor7_epdbridge_exec (file (getattr open read map execute entrypoint)))
"""
    # screencap and settings pass pipes to enforcing Binder services.
    for service in ("surfaceflinger", "system_server"):
        policy += (
            f"(allow {service} gocolor7_epdbridge (binder (call transfer)))\n"
            f"(allow {service} gocolor7_epdbridge (fd (use)))\n"
            f"(allow {service} gocolor7_epdbridge (fifo_file (read write getattr ioctl)))\n"
        ).encode()
    replacements[policy_path] = (policy, mode, label)


def build_a17_boot(base, waveform, adb_key, output, *, gapps=None, early_boot_log=False, policy_source=None,
                   apex_snapshot=None, virt_apex=None, post_fs_snapshot=None, embedded_partition_links=False, restore_vndk30=False,
                   legacy_device_rules=False, late_boot_log=False, boox_bpf_from=None, capture_sigill=False, armv8a_netbpfload=False,
                   tethering_apex=None, fix_memevents=False, optional_ringbuf=False, display_bridge=None,
                   frontlight=False, frontlight_apk=None, sleep_artwork=False, sleep_overlay=None,
                   keyboard_apk=None):
    build_ids = {
        A17_BOOT_BASE_SHA: "gocolor7-a17-20261209-boot-test",
        A17_ARMV8A_BASE_SHA: "gocolor7-a17-armv8a-boot-test",
    }
    base_digest = sha256(base)
    build_id = build_ids.get(base_digest)
    if build_id is None:
        raise ValueError("base does not match a pinned assembled Android 17 image")
    if gapps is not None:
        if build_id != "gocolor7-a17-armv8a-boot-test" or sha256(gapps) != A17_GAPPS_SHA:
            raise ValueError("Google apps require the Armv8-A base and pinned MindTheGapps 17 ARM64 ZIP")
        build_id += "-gapps"
    if early_boot_log:
        build_id += "-early-log"
    if policy_source is not None:
        if base_digest != A17_ARMV8A_BASE_SHA or sha256(policy_source) != (
            "f774e2c0e31ad4719dbe86c736284b12edf7ad2a26502509380820169bab1090"
        ):
            raise ValueError("the policy test requires the pinned Armv8-A base and Android 16 r9 image")
        build_id += "-policy30"
    if apex_snapshot is not None:
        build_id += "-apex-snapshot"
    if virt_apex is not None:
        build_id += "-virt-ext4"
    if post_fs_snapshot is not None:
        build_id += "-post-fs-log"
    if embedded_partition_links:
        build_id += "-mount-links"
    if restore_vndk30:
        build_id += "-vndk30"
    if legacy_device_rules:
        build_id += "-legacy-device-rules"
    if late_boot_log:
        build_id += "-late-boot-log"
    if boox_bpf_from is not None:
        if base_digest != A17_ARMV8A_BASE_SHA or sha256(boox_bpf_from) != BASE_SHA:
            raise ValueError("the BOOX BPF fix requires the pinned Armv8-A base and BookedOS system image")
        build_id += "-boox-bpf"
    if capture_sigill:
        build_id += "-sigill"
    if armv8a_netbpfload:
        build_id += "-armv8a-netbpfload"
    if tethering_apex is not None:
        build_id += f"-tethering-{sha256(tethering_apex)[:12]}"
    if fix_memevents:
        build_id += "-memevents"
    if optional_ringbuf:
        build_id += "-optional-ringbuf"
    if display_bridge is not None:
        bridge_sha = A16_BRIDGE_SHA
        build_id += "-display-bridge"
        if frontlight:
            bridge_sha = A16_FRONTLIGHT_BRIDGE_SHA
            build_id += "-frontlight"
        if frontlight_apk is not None:
            if sha256(frontlight_apk) != WARMTH_APK_SHA:
                raise ValueError("the Android 17 warmth slider requires the pinned Color 7 Front Light APK")
            bridge_sha = A16_WARMTH_BRIDGE_SHA
            build_id += "-warmth"
        if sleep_artwork:
            bridge_sha = A17_SLEEP_HOLD_BRIDGE_SHA
            build_id += "-sleep-artwork-hold"
            sleep_bridge_sha = sha256(display_bridge)
            if sleep_bridge_sha == A17_IDLE_ART_BRIDGE_SHA:
                bridge_sha = A17_IDLE_ART_BRIDGE_SHA
                build_id += "-native-shade-idle-art"
            elif sleep_bridge_sha == A17_NATIVE_SHADE_BRIDGE_SHA:
                bridge_sha = A17_NATIVE_SHADE_BRIDGE_SHA
                build_id += "-native-shade"
        if sleep_overlay is not None:
            build_id += "-no-fade"
        if base_digest != A17_ARMV8A_BASE_SHA or sha256(display_bridge) != bridge_sha:
            raise ValueError("the Android 17 display test requires the pinned Armv8-A base and matching Color 7 bridge")
    if keyboard_apk is not None:
        if sha256(keyboard_apk) != A17_KEYBOARD_APK_SHA:
            raise ValueError("the Android 17 keyboard requires the pinned BookedKeyboard APK")
        build_id += "-keyboard"
    if sha256(waveform) != WAVEFORM_SHA:
        raise ValueError("waveform does not match the stock Color 7 waveform")
    key = adb_key.read_bytes().strip()
    if not re.fullmatch(rb"[A-Za-z0-9+/=]{700,750}(?: [^\r\n]+)?", key):
        raise ValueError("expected one Android ADB public key")

    def prepare(debugfs):
        system = "/system/build.prop"
        product = "/system/product/etc/build.prop"
        system_props = debugfs(f"cat {system}")
        product_props = debugfs(f"cat {product}")
        if "ro.system.build.version.sdk=37\n" not in system_props or not product_props:
            raise ValueError("Android 17 build properties could not be read")
        system_props = re.sub(r"(?m)^(?:ro.adb.secure|persist.sys.usb.config|ro.booxos.build)=.*\n", "", system_props)
        system_props += f"\nro.adb.secure=1\npersist.sys.usb.config=adb\nro.booxos.build={build_id}\n"
        if display_bridge is not None:
            system_props = re.sub(r"(?m)^vendor\.display\.disable_partial_split=.*\n", "", system_props)
            system_props = re.sub(r"(?m)^qemu\.hw\.mainkeys=.*\n", "", system_props)
            system_props += "vendor.display.disable_partial_split=1\nqemu.hw.mainkeys=0\n"
        product_props = re.sub(r"(?m)^persist.vendor.usb.config=.*\n", "", product_props)
        product_props += "\npersist.vendor.usb.config=adb\n"
        directories = {"/system/product/etc/security": "system_file", "/waveform": "rootfs"}
        replacements = {
            system: (system_props.encode(), "100600", "system_file"),
            product: (product_props.encode(), "100644", "system_file"),
            "/system/product/etc/security/adb_keys": (key + b"\n", "100644", "adb_keys_file"),
            "/system/etc/epdbridge.device": (b"gocolor7\n", "100644", "system_file"),
            "/waveform/eink_waveform.wbf": (waveform.read_bytes(), "100644", "rootfs"),
        }
        if gapps is not None:
            add_a17_gapps(gapps, directories, replacements)
        if early_boot_log:
            add_a17_boot_markers(debugfs, replacements)
        if policy_source is not None:
            for name in ("30.0.cil", "30.0.compat.cil"):
                path = f"/system/etc/selinux/mapping/{name}"
                policy = subprocess.check_output([e2tool("debugfs"), "-R", f"cat {path}", policy_source])
                if not policy:
                    raise ValueError(f"missing policy compatibility file: {path}")
                replacements[path] = (policy, "100644", "system_file")
            matrix_path = "/system/etc/vintf/compatibility_matrix.device.xml"
            matrix = debugfs(f"cat {matrix_path}")
            # Advertise policy 30.0 alongside the matching policy mapping already installed above.
            first_version = "        <sepolicy-version>31.0</sepolicy-version>"
            if matrix.count(first_version) != 1 or "<sepolicy-version>30.0</sepolicy-version>" in matrix:
                raise ValueError("unexpected SELinux version list in the Android 17 framework matrix")
            matrix = matrix.replace(first_version, "        <sepolicy-version>30.0</sepolicy-version>\n" + first_version)
            replacements[matrix_path] = (matrix.encode(), "100644", "system_file")
        if restore_vndk30:
            path = "/system/system_ext/apex/com.android.vndk.v30.apex"
            with tempfile.TemporaryDirectory() as work:
                source = Path(work) / "vndk30.apex"
                subprocess.run(
                    [e2tool("debugfs"), "-R", f'dump {path} "{source}"', policy_source],
                    check=True, capture_output=True,
                )
                with zipfile.ZipFile(source) as apex, apex.open("apex_payload.img") as payload:
                    if payload.read(1082)[1080:1082] != b"\x53\xef":
                        raise ValueError("the VNDK 30 APEX must use an ext4 payload")
                replacements[path] = (source.read_bytes(), "100644", "system_file")
            # The stock vendor matrix also requires the VNDK version provided by this APEX.
            manifest_path = "/system/system_ext/etc/vintf/manifest.xml"
            manifest = debugfs(f"cat {manifest_path}")
            if "<vendor-ndk>" in manifest or manifest.count("</manifest>") != 1:
                raise ValueError("unexpected vendor NDK declarations in the Android 17 framework manifest")
            manifest = manifest.replace(
                "</manifest>", "    <vendor-ndk>\n        <version>30</version>\n    </vendor-ndk>\n</manifest>"
            )
            replacements[manifest_path] = (manifest.encode(), "100644", "system_file")
        if legacy_device_rules:
            add_a17_legacy_device_rules(debugfs, replacements)
        if apex_snapshot is not None:
            add_a17_apex_snapshot(debugfs, replacements, apex_snapshot)
        if virt_apex is not None:
            add_a17_virt_apex(debugfs, replacements, virt_apex)
        if post_fs_snapshot is not None:
            add_a17_post_fs_snapshot(debugfs, replacements, post_fs_snapshot,
                                     late_boot_log=late_boot_log, capture_sigill=capture_sigill)
        if boox_bpf_from is not None:
            add_a17_boox_bpf_fix(debugfs, replacements, boox_bpf_from)
        if armv8a_netbpfload:
            add_a17_armv8a_netbpfload(replacements)
        if tethering_apex is not None:
            add_a17_tethering_apex(replacements, tethering_apex)
        if fix_memevents:
            add_a17_memevents_fix(debugfs, replacements)
        if optional_ringbuf:
            add_a17_optional_ringbuf(debugfs, replacements)
        if display_bridge is not None:
            add_a17_display_bridge(debugfs, directories, replacements, display_bridge,
                                   frontlight=frontlight, frontlight_apk=frontlight_apk, sleep_artwork=sleep_artwork)
        if sleep_overlay is not None:
            overlay_dir = "/system/product/overlay"
            directories[overlay_dir] = "system_file"
            replacements[f"{overlay_dir}/BookedColor7SleepOverlay.apk"] = (
                sleep_overlay.read_bytes(), "100644", "system_file",
            )
        if keyboard_apk is not None:
            keyboard_dir = "/system/product/app/BookedKeyboard"
            directories[keyboard_dir] = "system_file"
            replacements[f"{keyboard_dir}/BookedKeyboard.apk"] = (keyboard_apk.read_bytes(), "100644", "system_file")
        directories.setdefault("/system/product/etc/security", "system_file")
        directories["/waveform"] = "rootfs"
        return directories, replacements

    links = (("/product", "/system/product"), ("/system_ext", "/system/system_ext")) if embedded_partition_links else ()
    removed = ("/system/apex/com.android.tethering.capex",) if tethering_apex is not None else ()
    if keyboard_apk is not None:
        # Keep a single system IME so first boot selects the keyboard that draws on this device.
        removed += ("/system/product/app/LatinIME/LatinIME.apk",)

    edit_image(base, output, removed, prepare, links=links)


def edit_image(base, output, removed, prepare, *, links=()):
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        image = Path(temp) / "system.img"
        shutil.copyfile(base, image)

        def debugfs(command):
            result = subprocess.run(
                [e2tool("debugfs"), "-R", command, image],
                check=True, capture_output=True, text=True,
            )
            return result.stdout

        directories, replacements = prepare(debugfs)
        commands = [f"rm {path}" for path in removed if "Inode:" in debugfs(f"stat {path}")]
        if links:
            (Path(temp) / "link-label").write_bytes(b"u:object_r:system_file:s0\0")
        for path, target in links:
            entries = re.findall(r"^/\d+/[^/]+/[^/]+/[^/]+/([^/]+)/", debugfs(f"ls -p {path}"), re.M)
            if set(entries) != {".", ".."} or "Type: directory" not in debugfs(f"stat {target}"):
                raise ValueError(f"expected an empty mount directory and embedded partition for {path}")
            commands.extend((f"rmdir {path}", f"symlink {path} {target}",
                             f"set_inode_field {path} mode 0120644",
                             f"ea_set -f link-label {path} security.selinux"))
        for index, (directory, label) in enumerate(directories.items()):
            if "Inode:" not in debugfs(f"stat {directory}"):
                label_path = Path(temp) / f"dir-label-{index}"
                label_path.write_bytes(f"u:object_r:{label}:s0\0".encode())
                commands.extend((f"mkdir {directory}", f"set_inode_field {directory} mode 040755",
                                 f"ea_set -f {label_path.name} {directory} security.selinux"))
        for index, (path, (content, mode, label)) in enumerate(replacements.items()):
            # Run debugfs from the working directory to keep paths with spaces out of its command language.
            (Path(temp) / str(index)).write_bytes(content)
            (Path(temp) / f"label-{index}").write_bytes(f"u:object_r:{label}:s0\0".encode())
            if "Inode:" in debugfs(f"stat {path}"):
                commands.append(f"rm {path}")
            commands.extend((
                f"write {index} {path}", f"set_inode_field {path} mode 0{mode}",
                f"set_inode_field {path} uid 0", f"set_inode_field {path} gid 0",
                f"ea_set -f label-{index} {path} security.selinux",
            ))
        (Path(temp) / "commands").write_text("\n".join(commands) + "\n")
        subprocess.run(
            [e2tool("debugfs"), "-w", "-f", "commands", image.name], cwd=temp,
            check=True, stdout=subprocess.DEVNULL,
        )

        for index, (path, (content, mode, label)) in enumerate(replacements.items()):
            recovered = Path(temp) / f"readback-{index}"
            debugfs(f'dump {path} "{recovered}"')
            stat = debugfs(f"stat {path}")
            attrs = debugfs(f"ea_list {path}")
            if (not recovered.is_file() or recovered.read_bytes() != content
                    or not re.search(rf"Mode:\s+0*{mode[-3:]}\b", stat)
                    or f'u:object_r:{label}:s0' not in attrs):
                raise ValueError(f"Image verification failed for {path}")
        for path in removed:
            if "Inode:" in debugfs(f"stat {path}"):
                raise ValueError(f"Image still contains {path}")
        for path, target in links:
            if (f'Fast link dest: "{target}"' not in debugfs(f"stat {path}")
                    or "u:object_r:system_file:s0" not in debugfs(f"ea_list {path}")):
                raise ValueError(f"Image link verification failed for {path}")

        subprocess.run([e2tool("e2fsck"), "-fn", image], check=True)
        digest = sha256(image)
        image.replace(output)
    print(f"{digest}  {output}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    version = parser.add_mutually_exclusive_group()
    version.add_argument("--android16", action="store_true", help="build the TrebleDroid test with an ADB public key")
    version.add_argument("--android17-boot", action="store_true", help="build a pinned LineageOS Android 17 boot test with an ADB public key")
    parser.add_argument("--display-bridge", type=Path, help="include the pinned bridge in the Android 16 or 17 display test")
    parser.add_argument("--sleep-apk", type=Path, help="include the pinned Color 7 sleep artwork activity")
    parser.add_argument("--frontlight", action="store_true", help="use Android brightness for the Color 7 front light")
    parser.add_argument("--warmth-slider", action="store_true", help="include the Front Light warmth slider")
    parser.add_argument("--keyboard-apk", type=Path, help="replace LatinIME with the pinned BookedKeyboard on Android 17")
    parser.add_argument("--sleep-overlay", type=Path, help="include the Color 7 framework overlay that disables the screen-off fade")
    parser.add_argument("--sleep-artwork", action="store_true", help="include the Android 17 Color 7 sleep artwork")
    parser.add_argument("--frontlight-apk", type=Path, help="include the pinned Front Light APK in the Android 17 test")
    parser.add_argument("--gapps", type=Path, help="include the pinned MindTheGapps ZIP in the Android 17 Armv8-A test")
    parser.add_argument("--early-boot-log", action="store_true", help="record Android 17 init milestones on /metadata")
    parser.add_argument("--policy30-from", type=Path, help="restore BOOX policy 30.0 compatibility from the pinned r9 image")
    parser.add_argument("--apex-snapshot-helper", type=Path, help="capture the kernel ring after APEX bootstrap and reboot")
    parser.add_argument("--virt-apex", type=Path, help="include the rebuilt ext4 virtualization APEX in the policy 30.0 test")
    parser.add_argument("--optional-ringbuf", action="store_true",
                        help="make the unsupported CP3A BPF ring-buffer test object nonfatal")
    parser.add_argument("--fix-memevents", action="store_true",
                        help="apply the BOOX libmemevents constructor fix to the pinned CP3A binary")
    parser.add_argument("--tethering-apex", type=Path,
                        help="replace the BOOX tethering CAPEX with the rebuilt Armv8-A APEX")
    parser.add_argument("--armv8a-netbpfload", action="store_true",
                        help="run the pinned BOOX BPF loader with LDAPRB replaced by LDARB")
    parser.add_argument("--capture-sigill", action="store_true",
                        help="enable targeted tombstone capture with a COLOR7_SIGILL_LOG helper")
    parser.add_argument("--boox-bpf-from", type=Path,
                        help="copy the complete BPF fix from the pinned BookedOS system image")
    parser.add_argument("--late-boot-log", type=Path,
                        help="use a rolling kernel snapshot helper built with COLOR7_LATE_BOOT_LOG")
    parser.add_argument("--legacy-device-rules", action="store_true",
                        help="restore ION labeling and import the BOOX legacy ueventd rules")
    parser.add_argument("--restore-vndk30", action="store_true",
                        help="include the pinned Android 16 r9 VNDK 30 package for BOOX vendor services")
    parser.add_argument("--embedded-partition-links", action="store_true",
                        help="expose embedded Android 17 product and system_ext at their root paths")
    parser.add_argument("--post-fs-snapshot-helper", type=Path,
                        help="capture the kernel ring during the filesystem-init checkpoint")
    parser.add_argument("paths", nargs="+", type=Path)
    args = parser.parse_args()
    usage = "BASE WAVEFORM ADB_PUBLIC_KEY OUTPUT" if args.android16 or args.android17_boot else "BASE WAVEFORM BRIDGE OUTPUT"
    if len(args.paths) != 4:
        parser.error(f"expected {usage}")
    if args.display_bridge is not None and not (args.android16 or args.android17_boot):
        parser.error("--display-bridge requires --android16 or --android17-boot")
    if args.sleep_apk is not None and not args.android16:
        parser.error("--sleep-apk requires --android16")
    if args.sleep_apk is not None and args.display_bridge is None:
        parser.error("--sleep-apk requires --display-bridge")
    if args.frontlight and not (args.display_bridge and (args.android17_boot or args.sleep_apk)):
        parser.error("--frontlight requires --display-bridge, plus --sleep-apk on Android 16")
    if args.keyboard_apk is not None and not args.android17_boot:
        parser.error("--keyboard-apk requires --android17-boot")
    if args.sleep_overlay is not None and not args.sleep_artwork:
        parser.error("--sleep-overlay requires --sleep-artwork")
    if args.sleep_artwork and not (args.android17_boot and args.frontlight_apk):
        parser.error("--sleep-artwork requires --android17-boot and the bundled --frontlight-apk")
    if args.frontlight_apk is not None and not (args.android17_boot and args.warmth_slider):
        parser.error("--frontlight-apk requires --android17-boot and --warmth-slider")
    if args.android17_boot and args.warmth_slider and args.frontlight_apk is None:
        parser.error("--warmth-slider requires --frontlight-apk on Android 17")
    if args.warmth_slider and not args.frontlight:
        parser.error("--warmth-slider requires --frontlight")
    if args.gapps is not None and not args.android17_boot:
        parser.error("--gapps requires --android17-boot")
    if args.early_boot_log and not args.android17_boot:
        parser.error("--early-boot-log requires --android17-boot")
    if args.policy30_from is not None and not args.android17_boot:
        parser.error("--policy30-from requires --android17-boot")
    if args.apex_snapshot_helper is not None and not (args.early_boot_log and args.policy30_from):
        parser.error("--apex-snapshot-helper requires --early-boot-log and --policy30-from")
    if args.virt_apex is not None and args.policy30_from is None:
        parser.error("--virt-apex requires --policy30-from")
    if args.optional_ringbuf and not args.android17_boot:
        parser.error("--optional-ringbuf requires --android17-boot")
    if args.fix_memevents and not args.android17_boot:
        parser.error("--fix-memevents requires --android17-boot")
    if args.tethering_apex is not None and not args.boox_bpf_from:
        parser.error("--tethering-apex requires --boox-bpf-from")
    if args.armv8a_netbpfload and not (args.boox_bpf_from and args.legacy_device_rules):
        parser.error("--armv8a-netbpfload requires --boox-bpf-from and --legacy-device-rules")
    if args.boox_bpf_from is not None and not args.android17_boot:
        parser.error("--boox-bpf-from requires --android17-boot")
    if args.legacy_device_rules and not args.restore_vndk30:
        parser.error("--legacy-device-rules requires --restore-vndk30")
    if args.restore_vndk30 and not (args.policy30_from and args.embedded_partition_links):
        parser.error("--restore-vndk30 requires --policy30-from and --embedded-partition-links")
    if args.embedded_partition_links and not args.android17_boot:
        parser.error("--embedded-partition-links requires --android17-boot")
    if args.capture_sigill and args.late_boot_log is None:
        parser.error("--capture-sigill requires --late-boot-log")
    if args.late_boot_log is not None and args.post_fs_snapshot_helper is not None:
        parser.error("--late-boot-log replaces --post-fs-snapshot-helper")
    post_fs_snapshot = args.late_boot_log or args.post_fs_snapshot_helper
    if post_fs_snapshot is not None and not (
        args.early_boot_log and args.virt_apex and not args.apex_snapshot_helper
    ):
        parser.error("post-filesystem logging requires --early-boot-log and --virt-apex without --apex-snapshot-helper")
    output = args.paths[-1]
    if output.exists():
        parser.error(f"{output} already exists")
    try:
        if args.android16:
            build_a16(*args.paths, bridge=args.display_bridge, sleep_apk=args.sleep_apk,
                      frontlight=args.frontlight, warmth_slider=args.warmth_slider)
        elif args.android17_boot:
            build_a17_boot(*args.paths, gapps=args.gapps, early_boot_log=args.early_boot_log,
                           policy_source=args.policy30_from, apex_snapshot=args.apex_snapshot_helper,
                           virt_apex=args.virt_apex, post_fs_snapshot=post_fs_snapshot,
                           embedded_partition_links=args.embedded_partition_links, restore_vndk30=args.restore_vndk30,
                           legacy_device_rules=args.legacy_device_rules, late_boot_log=args.late_boot_log is not None,
                           boox_bpf_from=args.boox_bpf_from, capture_sigill=args.capture_sigill,
                           armv8a_netbpfload=args.armv8a_netbpfload, tethering_apex=args.tethering_apex,
                           fix_memevents=args.fix_memevents, optional_ringbuf=args.optional_ringbuf,
                           display_bridge=args.display_bridge, frontlight=args.frontlight,
                           frontlight_apk=args.frontlight_apk, sleep_artwork=args.sleep_artwork,
                           sleep_overlay=args.sleep_overlay, keyboard_apk=args.keyboard_apk)
        else:
            build(*args.paths)
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
