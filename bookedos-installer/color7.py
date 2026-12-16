# SPDX-License-Identifier: AGPL-3.0-only
"""Offline admission checks for the Go Color 7 Gen 1 slot-A test package."""

import gzip
import hashlib
import json
import shutil
import tempfile
import time
from pathlib import Path

import devstate
import ext4ro
import gptcheck
import lpmeta
import install
import txlog

HWID = "001b80e100000000"
PKHASH = "d40eee56f3194665574109a39267724ae7944134cd53cb767e293d3c40497955bc8a4519ff992b031fadc6355015ac87"
LOADER_SHA = "f7799eb9e38177ff7c7776e472b11c0e54c46e0a984232e3705000719cf30bba"
LAYOUT_SHA = "67ca7f6f7b3f2d581602d191025d6dd20aa7a721156e53f0709851d8062dc919"
DISK_SIZE = 62537072640
SUPER_SIZE = 4 << 30
GROUP = "qti_dynamic_partitions_a"
GROUP_CAP = 4290772992
# Unmodified boot.img from the GoColor7 build 9661 OTA, read back and boot-tested on the tablet.
STOCK_BOOT_SHA = "8eabd804e9a893bdecb9617c79ac181827b6c5818756d6ef3f070b3c50cbc8e8"
# Android 16 display test image built with this test Mac's ADB public key.
TEST_SYSTEM_SHA = "0f3e5de6cf4121d8475fa46ac0a0556201fa4748c25cb671ce9c54b11e97dcf6"
TEST_SUPER_SHA = "bb03e3a7bd2eafe9f37118509fecac7a6f3410b827198127a930c7f096078d2c"
SUPPORT = {
    "vbmeta": (65536, "f489966fc4f27ff8a3917727e867e0df5a1cb03e1b4186fdaa02a179b30c9284"),
    "metadata": (16777216, "41e86f814833670d10d78c3c3570693e8a745f06a13ba0752b0a2447e04e16e8"),
}
HEAD_SIZE = 1 << 20
UPGRADE_SYSTEM_SHA = "1533853f7f705dd4373d24d1c3513ffbd450c6378645261da96f3c3dddf1a510"
ANDROID17_PACKAGE = "a17-idle-art-bpf-gapps-share-slot-a"
ANDROID17_SYSTEM_SHA = "ac0cd79f3c48e846a6bba686b3fbc6f81366e8026215f5e9098796a58512f07d"
STOCK_VBMETA_SHA = "6ffe46dc57738e761db8108330e6b5cf18eb0dbf4d260f0393d5983b52d884cb"
ANDROID17_SHARE_SYSTEM_SHA = "a5181e6e594019ba1992a6ae35d43c6317d9844e83920bac3d9cc8fe026281c3"
ANDROID17_GAPPS_TEST_SHA = "dfd0bee00e50ccb02c8840f62c12b1db9bcf23765bff969ef39258a86d804234"
ANDROID17_GAPPS_SHARE_SHA = "c15e5ba77e78184b5c4f4a2dda994e7ee25f8aca2f883e84add4fdcabfe0a1a2"
ANDROID17_GAPPS_SYSTEMS = frozenset({ANDROID17_GAPPS_TEST_SHA, ANDROID17_GAPPS_SHARE_SHA})
ANDROID17_SYSTEMS = ANDROID17_GAPPS_SYSTEMS | {ANDROID17_SYSTEM_SHA, ANDROID17_SHARE_SYSTEM_SHA}
BOOT_SIZE = 96 << 20
ANDROID17_BOOT_FILE = "boot_a.img"
STOCK_BOOT_RECOVERY_FILE = "boot_a-before-android17.img"
ANDROID17_BOOT_SHA = "539313e032f9031d2370fa8b47f32167734bc6aa71301ac7bdaa7a7f4501b9bc"
ANDROID17_UPGRADE_SOURCES = frozenset({
    # Display, frontlight and sleep artwork with the artwork hold.
    "a5af9c23e3caf35732a8c1f9536bb2f225cd01f8ef85e088e3f21e20c86432c6",
    # First fade-overlay candidate, the source of the hardware-verified upgrade.
    "41f765f44f20ce83ee64e76319d93fbb94d8e43d00ca6102c88c359f723220a9",
})

PACKAGE_PINS = {
    # Target system SHA: (target super SHA, supported previous SHA or set, or None).
    ANDROID17_GAPPS_SHARE_SHA: (
        "3c8350a2350abe6053fc6c72731bd1f3ddcac7f667216a1cd167e4becff5d5fc",
        frozenset({ANDROID17_SYSTEM_SHA, ANDROID17_SHARE_SYSTEM_SHA, ANDROID17_GAPPS_TEST_SHA}),
    ),
    ANDROID17_GAPPS_TEST_SHA: (
        "f2652a1ded0bfe6cb45fb353cb1eb971498f0df9918d338082d5b1c12acb357a",
        frozenset({ANDROID17_SYSTEM_SHA, ANDROID17_SHARE_SYSTEM_SHA}),
    ),
    TEST_SYSTEM_SHA: (TEST_SUPER_SHA, UPGRADE_SYSTEM_SHA),
    ANDROID17_SHARE_SYSTEM_SHA: (
        "6ebd8bfcbf721a6efeb1534870661b9071e9677216211b3adb33b7e922d8359c",
        ANDROID17_UPGRADE_SOURCES | {ANDROID17_SYSTEM_SHA},
    ),
    ANDROID17_SYSTEM_SHA: (
        "e2b7d8845a22df0ebff500fc6492cdad67c26a368391c458c729f0ea872d901f",
        ANDROID17_UPGRADE_SOURCES,
    ),
    "5c58e1da3b070d9e629635881dc08c9dbf537bfc86474e022933fac42ed427ae": (
        "2be5400a0e920b5889a81d90b05b6c5ff6f694b32016ee1014a1bb7435278fdb",
        TEST_SYSTEM_SHA,
    ),
    "66b9fbddd3314df8c5d4552b62afce7890dd9d65e55dab83ebe5ba7e2b040d81": (
        "4db554922532e2098d1e4fe14c98f21aa155f64f7b62e8520ba224239d53e6fa",
        "5c58e1da3b070d9e629635881dc08c9dbf537bfc86474e022933fac42ed427ae",
    ),
    "f774e2c0e31ad4719dbe86c736284b12edf7ad2a26502509380820169bab1090": (
        "ebdbfa9b9d4822a195be36354304a8a550b5e4361b0b35728b2bd71f5e02b736",
        "66b9fbddd3314df8c5d4552b62afce7890dd9d65e55dab83ebe5ba7e2b040d81",
    ),
    "6e78b5ebb9856a7cf28d195997e7632610074cab5b25acbf046980655be1e172": (
        "fc3775341d3b8151ca90c858efb377a4b4bc35dd051965417b51117fa4e9f8b5",
        None,
    ),
    "fbb19e8370731c35faa39edf90291a6be4c507acc4927b687c26d2e8f0291881": (
        "4ba5b0c032de465b469f5211cb975fe4944f46fe18c67989b51c0f97f63b67e0",
        None,
    ),
}
CHANGED = {"super", "vbmeta_a", "metadata"}
PARTITIONS = {
    "super", "metadata", "misc", "boot_a", "boot_b", "dtbo_a", "dtbo_b",
    "vbmeta_a", "vbmeta_b", "vbmeta_system_a", "vbmeta_system_b", "recovery_a", "recovery_b",
}
LOGICAL = {"system_a", "vendor_a", "product_a", "system_ext_a"}
GPT_FILES = {"gpt-primary.bin", "gpt-backup.bin"}
CHUNK = 4 << 20


def file_hash(path):
    with path.open("rb") as stream:
        return hash_ranges(stream, [(0, path.stat().st_size)])


def hash_ranges(stream, ranges):
    digest = hashlib.sha256()
    for offset, length in ranges:
        stream.seek(offset)
        while length:
            data = stream.read(min(CHUNK, length))
            if not data:
                raise ValueError("unexpected end of image during readback")
            digest.update(data)
            length -= len(data)
    return digest.hexdigest()


def read_gpt(folder):
    primary = (folder / "gpt-primary.bin").read_bytes()
    backup = (folder / "gpt-backup.bin").read_bytes()
    tail = DISK_SIZE - len(backup)

    def read(offset, length):
        if offset < len(primary):
            return primary[offset:offset + length]
        if offset >= tail:
            return backup[offset - tail:offset - tail + length]
        raise ValueError("captured GPT does not cover the requested sectors")

    return check_gpt(gptcheck.read_gpt(read, DISK_SIZE))


def check_gpt(gpt, require_slot_a=True):
    layout = sorted((entry["name"], entry["offset"], entry["size"]) for entry in gpt["entries"])
    encoded = json.dumps(layout, separators=(",", ":")).encode()
    if hashlib.sha256(encoded).hexdigest() != LAYOUT_SHA:
        raise ValueError("GPT does not match the captured Go Color 7 layout")
    if require_slot_a and gptcheck.boot_control(gpt)["suffix"] != "_a":
        raise ValueError("the stock backup must be from successful slot A")
    return gpt


def check_snapshot_state(misc, metadata):
    state = devstate.decode_misc(misc)
    problem = (devstate.bcb_verdict(state, []) or devstate.vab_verdict(state, [(2, "none")])
               or devstate.ota_verdict(devstate.Ext4View(metadata)))
    if problem:
        raise ValueError(problem)


def verify_backup(backup, report):
    names = {name + ".img" for name in PARTITIONS} | GPT_FILES
    if set(report["images"]) != names:
        raise ValueError("the stock backup manifest is missing recovery files or has unexpected entries")
    first = backup / "first"
    gpt = read_gpt(first)
    for name in sorted(names):
        record = report["images"][name]
        size = 1 << 20 if name in GPT_FILES else gpt["by_name"][Path(name).stem]["size"]
        if record["size"] != size:
            raise ValueError(f"{name} has the wrong size in the stock backup manifest")
        for folder in (first, backup / "second"):
            image = folder / name
            if image.stat().st_size != size or file_hash(image) != record["sha256"]:
                raise ValueError(f"stock backup readback failed for {folder.name}/{name}")

    fs, source = ext4ro.open_image(first / "metadata.img")
    try:
        check_snapshot_state((first / "misc.img").read_bytes(), fs)
    finally:
        source.close()
    with (first / "super.img").open("rb") as stream:
        stock = lpmeta.parse_and_validate(stream.read(1 << 20), super_size=SUPER_SIZE)
        if not stock.ok:
            raise ValueError("the stock super metadata is invalid: " + "; ".join(stock.errors))
        return hash_ranges(stream, lpmeta.extents_of(stock, 0, "vendor_a"))


def package_pin(package):
    manifest = json.loads((package / "manifest.json").read_text())
    system_sha = manifest["logical"]["system_a"]["sha256"]
    pin = PACKAGE_PINS.get(system_sha)
    if pin is None or manifest["super"]["sha256"] != pin[0]:
        raise ValueError("package does not match a pinned Color 7 test image")
    return manifest, system_sha, pin[0], pin[1]


def verify_package(package, stock_vendor):
    manifest, _, super_sha, _ = package_pin(package)
    if (manifest["device"] != "GoColor7" or manifest["slot"] != "a"
            or manifest["flash_ready"] is not False or manifest["group"] != GROUP
            or manifest["group_cap"] != GROUP_CAP):
        raise ValueError("expected an offline Go Color 7 slot-A test package")
    logical = manifest["logical"]
    if set(logical) != LOGICAL or logical["vendor_a"]["sha256"] != stock_vendor:
        raise ValueError("test package does not preserve the captured Color 7 vendor image")
    image = package / "super.img"
    if (manifest["super"]["file"] != image.name or manifest["super"]["size"] != SUPER_SIZE
            or image.stat().st_size != SUPER_SIZE or file_hash(image) != super_sha):
        raise ValueError("test super image does not match its manifest")
    sizes = {name: record["size"] for name, record in logical.items()}
    with image.open("rb") as stream:
        candidate = lpmeta.parse_and_validate(
            stream.read(1 << 20), super_size=SUPER_SIZE, require_device_alignment=True,
            expected={0: sizes, 1: {}, 2: {}},
        )
        if (not candidate.ok
                or candidate.geometry != {"metadata_max_size": 65536, "slot_count": 3, "logical_block_size": 4096}):
            raise ValueError("test super metadata does not match the Color 7 geometry")
        table = candidate.slots[0]["table"]
        if not any(group["name"] == GROUP and group["max_size"] == GROUP_CAP for group in table["groups"]):
            raise ValueError("test super does not contain the Color 7 slot-A group")
        for name, record in logical.items():
            actual = hash_ranges(stream, lpmeta.extents_of(candidate, 0, name))
            if actual != record["sha256"]:
                raise ValueError(f"test super readback failed for {name}")


def verify_loader(loader):
    if file_hash(loader) != LOADER_SHA:
        raise ValueError("loader does not match the qualified Go Color 7 programmer")


def capture_stock(connection, backup, unlocked, progress):
    if backup.exists():
        raise ValueError("choose a new directory for the Color 7 stock backup")
    if connection.disk != DISK_SIZE:
        raise ValueError("the live storage size differs from the supported Color 7")
    gpt = check_gpt(gptcheck.read_gpt(connection.read, connection.disk))
    parts = gpt["by_name"]
    info = parts["devinfo"]
    if unlocked(connection.read(info["offset"], info["size"])) is not True:
        raise ValueError("the live Color 7 bootloader unlock could not be confirmed")
    check_live_boot(connection, parts["boot_a"], "", False)
    install.Writer(connection, gpt, None, None, "_a").verify_protected({"vbmeta_a": STOCK_VBMETA_SHA})
    ranges = {name + ".img": (parts[name]["offset"], parts[name]["size"]) for name in sorted(PARTITIONS)}
    ranges.update({"gpt-primary.bin": (0, HEAD_SIZE), "gpt-backup.bin": (connection.disk - HEAD_SIZE, HEAD_SIZE)})
    manufacturer, serial = map(int, connection.unit.split(":"))
    backup.parent.mkdir(parents=True, exist_ok=True)
    if shutil.disk_usage(backup.parent).free < 2 * sum(size for _, size in ranges.values()):
        raise ValueError("insufficient free space for both Color 7 stock backup reads")
    with tempfile.TemporaryDirectory(dir=backup.parent, prefix=".color7-backup-") as work:
        staging = Path(work) / "backup"
        records = {}
        for pass_name in ("first", "second"):
            folder = staging / pass_name
            txlog.make_dir(folder)
            for name, (offset, size) in ranges.items():
                progress(f"Reading {pass_name} copy of {name}")
                path = folder / name
                digest = hashlib.sha256()
                with path.open("wb") as stream:
                    for pos in range(0, size, CHUNK):
                        length = min(CHUNK, size - pos)
                        data = connection.read(offset + pos, length)
                        if len(data) != length:
                            raise ValueError(f"{name} backup read ended early")
                        stream.write(data)
                        digest.update(data)
                txlog.flush_existing(path)
                record = {"size": size, "sha256": digest.hexdigest()}
                if pass_name == "first":
                    records[name] = record
                elif records[name] != record:
                    raise ValueError(f"the two stock backup reads differ for {name}")

        report = {
            "device": "GoColor7", "loader_sha256": LOADER_SHA,
            "sahara": {"hwid": HWID, "pkhash": PKHASH},
            "storage": {"manufacturer": manufacturer, "serial": serial, "bytes": connection.disk},
            "images": records,
        }
        verify_backup(staging, report)
        txlog.publish(staging / "verified-manifest.json", (json.dumps(report, indent=2) + "\n").encode())
        if backup.exists():
            raise ValueError("the Color 7 backup destination appeared during capture")
        staging.rename(backup)
    txlog._flush_dir(backup.parent)


def backup_manifest(backup, loader):
    verify_loader(loader)
    manifest = json.loads((backup / "verified-manifest.json").read_text())
    if (manifest["device"] != "GoColor7" or manifest["sahara"] != {"hwid": HWID, "pkhash": PKHASH}
            or manifest["loader_sha256"] != LOADER_SHA or manifest["storage"]["bytes"] != DISK_SIZE):
        raise ValueError("backup does not identify the captured Go Color 7 and its programmer")
    return manifest


def read_support(folder):
    images = {}
    for name, (size, want) in SUPPORT.items():
        with gzip.open(folder / f"{name}.img.gz", "rb") as stream:
            data = stream.read(size + 1)
        if len(data) != size or hashlib.sha256(data).hexdigest() != want:
            raise ValueError(f"{name} does not match the test install support image")
        images[name] = data
    return images


def model_ok(hwid, pkhash):
    return (hwid or "").lower() == HWID and (pkhash or "").lower() == PKHASH


def read_android17_boot(package):
    with (package / ANDROID17_BOOT_FILE).open("rb") as stream:
        boot = stream.read(BOOT_SIZE + 1)
    if len(boot) != BOOT_SIZE or hashlib.sha256(boot).hexdigest() != ANDROID17_BOOT_SHA:
        raise ValueError("the Android 17 package boot_a image does not match the verified diagnostic boot")
    return boot


def check_live_boot(connection, partition, captured_sha, restoring, *, android17_upgrade=False, android17_recovery=False, interrupted_boot_write=False):
    digest = hashlib.sha256()
    for pos in range(0, partition["size"], CHUNK):
        length = min(CHUNK, partition["size"] - pos)
        digest.update(connection.read(partition["offset"] + pos, length))
    actual = digest.hexdigest()
    if android17_upgrade:
        if actual != ANDROID17_BOOT_SHA:
            raise ValueError("the Android 17 upgrade requires the verified Color 7 diagnostic boot_a image")
        return actual
    if android17_recovery and (actual == ANDROID17_BOOT_SHA or interrupted_boot_write):
        return actual
    if actual == STOCK_BOOT_SHA or (restoring and actual == captured_sha):
        return actual
    if restoring:
        raise ValueError("live boot_a matches neither clean BOOX firmware nor this stock backup")
    raise ValueError("Color 7 installation requires the unmodified BOOX build 9661 boot_a image")


def live_admission(connection, backup, manifest, restoring, unlocked, *, upgrading=False, android17_upgrade=False):
    if connection.disk != DISK_SIZE:
        raise ValueError("the live storage size differs from the Color 7 backup")
    live = check_gpt(gptcheck.read_gpt(connection.read, connection.disk), require_slot_a=not restoring)
    stock = read_gpt(backup / "first")

    def comparable(gpt):
        return [{k: v for k, v in entry.items() if not (restoring and k == "attrs")}
                for entry in gpt["entries"]]

    if live["header"]["disk_guid"] != stock["header"]["disk_guid"] or comparable(live) != comparable(stock):
        raise ValueError("the live partition table differs from this backup")
    by_name = live["by_name"]
    info = by_name["devinfo"]
    if unlocked(connection.read(info["offset"], info["size"])) is not True:
        raise ValueError("the live Color 7 bootloader unlock could not be confirmed")
    protected = {name: manifest["images"][name + ".img"]["sha256"] for name in PARTITIONS - CHANGED - {"misc"}}
    checks = dict(protected)
    captured_boot = checks.pop("boot_a")
    recovery = backup / STOCK_BOOT_RECOVERY_FILE
    android17_recovery = restoring and recovery.is_file()
    marker = backup / "color7-write-incomplete"
    interrupted_boot_write = android17_recovery and marker.is_file() and marker.read_bytes() in (
        b"install-android17\n", b"restore-android17\n",
    )
    if android17_recovery and (recovery.stat().st_size != BOOT_SIZE or file_hash(recovery) != STOCK_BOOT_SHA):
        raise ValueError("the saved clean Color 7 boot_a failed verification")
    protected["boot_a"] = check_live_boot(
        connection, by_name["boot_a"], captured_boot, restoring, android17_upgrade=android17_upgrade,
        android17_recovery=android17_recovery, interrupted_boot_write=interrupted_boot_write,
    )
    if not restoring:
        misc = by_name["misc"]
        metadata = by_name["metadata"]
        fs = ext4ro.Ext4(ext4ro.bytes_source(connection.read(metadata["offset"], metadata["size"])))
        check_snapshot_state(connection.read(misc["offset"], misc["size"]), fs)
        if upgrading:
            checks["vbmeta_a"] = SUPPORT["vbmeta"][1]
        else:
            checks.update({name: manifest["images"][name + ".img"]["sha256"] for name in ("super", "vbmeta_a")})
    install.Writer(connection, live, None, None, "_a").verify_protected(checks)
    return live, protected


def upgrade_system(connection, gpt, backup, package, progress):
    """Upgrade an admitted Color 7 installation without touching userdata."""
    marker = backup / "color7-write-incomplete"
    if marker.exists():
        raise ValueError("a Color 7 write was interrupted; inspect the transaction log before recovery")

    super_part = gpt["by_name"]["super"]
    base = super_part["offset"]
    manifest, system_sha, super_sha, previous_sha = package_pin(package)
    with (package / "super.img").open("rb") as source:
        if super_part["size"] != SUPER_SIZE or hash_ranges(source, [(0, SUPER_SIZE)]) != super_sha:
            raise ValueError("super size or upgrade image differs from the verified package")
        source.seek(0)
        candidate_head = source.read(HEAD_SIZE)
        candidate = lpmeta.parse_and_validate(candidate_head, super_size=SUPER_SIZE,
                                              require_device_alignment=True)
        live_head = connection.read(base, HEAD_SIZE)
        live = lpmeta.parse_and_validate(live_head, super_size=SUPER_SIZE,
                                         require_device_alignment=True)
        if not live.ok or not candidate.ok or live.geometry != candidate.geometry:
            raise ValueError("live logical partition metadata is invalid or differs from the package")
        active = {part["name"] for part in live.slots[0]["table"]["partitions"]}
        if active != LOGICAL:
            raise ValueError("live slot A contains unexpected logical partitions")
        previous_systems = previous_sha if isinstance(previous_sha, frozenset) else {previous_sha}
        if system_sha in ANDROID17_GAPPS_SYSTEMS and any(
            lpmeta.extents_of(live, 0, name) != lpmeta.extents_of(candidate, 0, name) for name in LOGICAL
        ):
            upgrade_super_layout(connection, gpt, backup, source, live, live_head,
                                 candidate, candidate_head, manifest["logical"], previous_systems, progress)
            return
        for name in sorted(LOGICAL):
            ranges = lpmeta.extents_of(candidate, 0, name)
            if lpmeta.extents_of(live, 0, name) != ranges:
                raise ValueError(f"{name} extent differs from the verified upgrade package")
            if name != "system_a":
                digest = hashlib.sha256()
                for offset, length in ranges:
                    for pos in range(0, length, CHUNK):
                        digest.update(connection.read(base + offset + pos, min(CHUNK, length - pos)))
                if digest.hexdigest() != hash_ranges(source, ranges):
                    raise ValueError(f"live {name} differs from the verified upgrade package")
        system = lpmeta.extents_of(candidate, 0, "system_a")
        if len(system) != 1:
            raise ValueError("expected one contiguous system_a extent")
        offset, length = system[0]
        current = hashlib.sha256()
        target = hashlib.sha256()
        changed = []
        progress("Verifying installed system_a")
        for pos in range(0, length, install.STEP):
            size = min(install.STEP, length - pos)
            before = connection.read(base + offset + pos, size)
            source.seek(offset + pos)
            after = source.read(size)
            if len(before) != size or len(after) != size:
                raise ValueError("short read while planning system_a upgrade")
            current.update(before)
            target.update(after)
            if before != after:
                changed.append((pos, size, hashlib.sha256(after).digest()))
        if target.hexdigest() != system_sha:
            raise ValueError("upgrade source changed while planning system_a writes")
        if current.hexdigest() == system_sha and not changed:
            progress("The verified system_a image is already installed")
            return
        if current.hexdigest() not in previous_systems or not changed:
            raise ValueError("live system_a is not a supported source for this Color 7 upgrade")
        txlog.publish(marker, b"upgrade-system_a\n")
        log = txlog.Log(backup / f"color7-upgrade-{time.time_ns()}.log")
        try:
            writer = install.Writer(connection, gpt, None, log, "_a")
            for number, (pos, size, want) in enumerate(changed, 1):
                source.seek(offset + pos)
                data = source.read(size)
                if hashlib.sha256(data).digest() != want:
                    raise ValueError("upgrade source changed during write")
                writer._write(f"system_a@{pos}", base + offset + pos, data)
                progress(f"system_a: verified changed block {number} of {len(changed)}")
            result = hashlib.sha256()
            for pos in range(0, length, install.STEP):
                result.update(connection.read(base + offset + pos, min(install.STEP, length - pos)))
            if result.hexdigest() != system_sha:
                raise ValueError("full system_a readback does not match the upgrade")
            if connection.read(base, HEAD_SIZE) != live_head:
                raise ValueError("logical partition metadata changed during system_a upgrade")
            writer.verify_gpt()
        finally:
            log.close()
        txlog.remove(marker)


def upgrade_super_layout(connection, gpt, backup, source, live, live_head, candidate,
                         candidate_head, logical, previous_systems, progress):
    """Verify all old extents, write the larger layout, and publish its header last."""
    base = gpt["by_name"]["super"]["offset"]
    names = sorted(LOGICAL)
    old_ranges = {name: lpmeta.extents_of(live, 0, name) for name in names}
    new_ranges = {name: lpmeta.extents_of(candidate, 0, name) for name in names}
    if any(len(ranges) != 1 for ranges in (*old_ranges.values(), *new_ranges.values())):
        raise ValueError("the Color 7 layout upgrade requires contiguous logical partitions")

    def live_hash(offset, length):
        digest = hashlib.sha256()
        for pos in range(0, length, install.STEP):
            size = min(install.STEP, length - pos)
            block = connection.read(base + offset + pos, size)
            if len(block) != size:
                raise ValueError("short read in Color 7 logical partition")
            digest.update(block)
        return digest.hexdigest()

    for name in names:
        progress(f"Verifying installed {name}")
        expected = previous_systems if name == "system_a" else {logical[name]["sha256"]}
        if live_hash(*old_ranges[name][0]) not in expected:
            raise ValueError(f"installed {name} is not supported by this Color 7 layout upgrade")

    marker = backup / "color7-write-incomplete"
    txlog.publish(marker, b"upgrade-super-layout-preserve-data\n")
    log = txlog.Log(backup / f"color7-upgrade-layout-{time.time_ns()}.log")
    try:
        writer = install.Writer(connection, gpt, None, log, "_a")
        for name in names:
            [(offset, length)] = new_ranges[name]
            for pos in range(0, length, install.STEP):
                size = min(install.STEP, length - pos)
                source.seek(offset + pos)
                data = source.read(size)
                if len(data) != size:
                    raise ValueError(f"short source read for {name}")
                writer._write(f"{name}@{pos}", base + offset + pos, data)
                if (pos + size) % (256 << 20) == 0 or pos + size == length:
                    progress(f"{name}: {(pos + size) >> 20}/{length >> 20} MiB verified")
            if live_hash(offset, length) != logical[name]["sha256"]:
                raise ValueError(f"full readback differs for {name}")
        if connection.read(base, HEAD_SIZE) != live_head:
            raise ValueError("logical partition metadata changed before layout publication")
        writer._write("super metadata", base, candidate_head)
        writer.verify_gpt()
    finally:
        log.close()
    txlog.remove(marker)


def write_trial(connection, gpt, backup, package, support, protected, restoring, progress):
    """Write from an admitted session. Leave the tablet in EDL if any operation fails."""
    manifest = json.loads((backup / "verified-manifest.json").read_text())
    stock = backup / "first"
    marker = backup / "color7-write-incomplete"
    if marker.exists() and not restoring:
        raise ValueError("a Color 7 write was interrupted; use the stock recovery command")
    mode = "restore" if restoring else "install"
    super_image = (stock if restoring else package) / "super.img"
    vbmeta = (stock / "vbmeta_a.img").read_bytes() if restoring else support["vbmeta"]
    metadata = (stock / "metadata.img").read_bytes() if restoring else support["metadata"]
    hashes = {name: manifest["images"][name + ".img"]["sha256"] for name in CHANGED | {"misc"}} if restoring else {
        "super": package_pin(package)[2], "vbmeta_a": SUPPORT["vbmeta"][1], "metadata": SUPPORT["metadata"][1],
    }
    support_writes = {"vbmeta_a": vbmeta, "metadata": metadata}
    recovery = backup / STOCK_BOOT_RECOVERY_FILE
    if restoring:
        support_writes["misc"] = (stock / "misc.img").read_bytes()
        if recovery.is_file():
            with recovery.open("rb") as stream:
                support_writes["boot_a"] = stream.read(BOOT_SIZE + 1)
            hashes["boot_a"] = STOCK_BOOT_SHA
            mode = "restore-android17"
    elif package_pin(package)[1] in ANDROID17_SYSTEMS:
        support_writes["boot_a"] = support["boot_a"]
        hashes["boot_a"] = ANDROID17_BOOT_SHA
        mode = "install-android17"
    with super_image.open("rb") as image:
        if hash_ranges(image, [(0, SUPER_SIZE)]) != hashes["super"]:
            raise ValueError("super image changed since preflight")
        for name, data in support_writes.items():
            if len(data) != gpt["by_name"][name]["size"] or hashlib.sha256(data).hexdigest() != hashes[name]:
                raise ValueError(f"{name} does not match the verified write plan")
        if mode == "install-android17":
            entry = gpt["by_name"]["boot_a"]
            clean_boot = bytearray()
            for pos in range(0, entry["size"], CHUNK):
                clean_boot.extend(connection.read(entry["offset"] + pos, min(CHUNK, entry["size"] - pos)))
            if len(clean_boot) != BOOT_SIZE or hashlib.sha256(clean_boot).hexdigest() != STOCK_BOOT_SHA:
                raise ValueError("could not save the verified clean Color 7 boot_a")
            txlog.publish(recovery, clean_boot)
        txlog.publish(marker, (mode + "\n").encode())
        log = txlog.Log(backup / f"color7-{mode}-{time.time_ns()}.log")
        writer = install.Writer(connection, gpt, None, log, "_a")
        try:
            progress("Writing and checking super")
            done = 0

            def wrote(length):
                nonlocal done
                done += length
                if done % (256 << 20) == 0 or done == SUPER_SIZE:
                    progress(f"super: {done >> 20} of {SUPER_SIZE >> 20} MiB verified")

            writer.write_partition_file("super", image, HEAD_SIZE, wrote)
            writer.write_partition("vbmeta_a", vbmeta)
            writer.write_partition("metadata", metadata)
            progress("Erasing userdata")
            last_status = None

            def erase_progress(status):
                nonlocal last_status
                if status != last_status:
                    progress(status)
                    last_status = status

            writer.erase_verified("userdata", erase_progress)
            if restoring:
                writer.write_partition("misc", support_writes["misc"])
            if "boot_a" in support_writes:
                progress("Writing and checking boot_a")
                writer.write_partition("boot_a", support_writes["boot_a"])
            writer.verify_gpt()
            writer.verify_protected(protected | hashes)
        finally:
            log.close()
        txlog.remove(marker)
