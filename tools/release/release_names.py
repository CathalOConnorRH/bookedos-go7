# SPDX-License-Identifier: AGPL-3.0-only
"""Release file names, made from the release's identity, never typed by hand (owner's rule, 2026-11-19).

Every file of a release is named <device_id>-bookedos-<version>, plus a type suffix where one release has several
files:

    go7-bookedos-1.0.1-installer.zip     the end-user kit (tools/release_kit.py), its folder go7-bookedos-1.0.1-installer/
    go7-bookedos-1.0.1-system.img        the raw system image in the release folder (scripts/gsi/patch-aosp17.py)
    go7-bookedos-1.0.1-system.img.zst    a whole-system payload on the feed (tools/release/bookedos_release.py)
    go7-bookedos-1.0.2-patch.zip         a patch payload on the feed

device_id is the identity's (version.json, the v2 contract: "go7"), version is the release's name ("1.0.1"). On the
feed a payload lives at releases/<build>/<that name>. Android app ids are not release files and are not affected.
"""
import re

PROJECT = "bookedos"
# the no-Google Go 7 build's identity (version.json v2 fields besides name, build and base)
GO7_LINEAGE = {"device": "Go7", "device_id": "go7", "variant": "lineage", "channel_family": "go7-lineage"}
SUFFIX = {
    "installer": "-installer.zip",      # the kit
    "installer-dir": "-installer",      # the kit's folder
    "image": "-system.img",             # the raw system image
    "system": "-system.img.zst",        # whole-system payload
    "patch": "-patch.zip",              # patch payload
    "notes": "-notes.md",               # release notes kept beside the files (the feed keeps its own notes.md)
}
_ID = re.compile(r"[a-z0-9][a-z0-9-]{0,31}\Z")
_VERSION = re.compile(r"[0-9][0-9A-Za-z.]{0,31}\Z")


def release_name(identity, version):
    """<device_id>-bookedos-<version>, such as go7-bookedos-1.0.1"""
    device_id = identity["device_id"] if isinstance(identity, dict) else identity
    if not isinstance(device_id, str) or not _ID.match(device_id):
        raise ValueError(f"bad device id {device_id!r}: lower-case letters, digits and '-'")
    if not isinstance(version, str) or not _VERSION.match(version):
        raise ValueError(f"bad release version {version!r}: digits and dots, such as 1.0.1")
    return f"{device_id}-{PROJECT}-{version}"


def release_file(identity, version, kind):
    """one file of a release: release_name plus its type suffix (see SUFFIX)"""
    if kind not in SUFFIX:
        raise ValueError(f"unknown release file kind {kind!r}: one of {', '.join(SUFFIX)}")
    return release_name(identity, version) + SUFFIX[kind]


def parse(name):
    """(device_id, version, kind) of a release file name, or None"""
    for kind, suf in sorted(SUFFIX.items(), key=lambda kv: -len(kv[1])):
        if name.endswith(suf):
            m = re.fullmatch(rf"([a-z0-9][a-z0-9-]*?)-{PROJECT}-([0-9][0-9A-Za-z.]*)", name[:-len(suf)])
            if m:
                return m.group(1), m.group(2), kind
    return None
