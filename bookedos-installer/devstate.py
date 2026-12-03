# SPDX-License-Identifier: AGPL-3.0-only
"""The control state a device has, or will have after a Restore: the bootloader message (BCB) and the virtual A/B
message in misc, Onyx's OTA snapshot records and BookedOS's update guard in /metadata (AGREED.md, Admission 6 and
the Restore guard predicate). Pure functions over bytes and a read-only filesystem view; nothing touches a device.

A filesystem view is any object with exists(path) -> bool, listdir(path) -> list[str] (raises FileNotFoundError when
absent), read(path) -> bytes, and clean -> bool (superblock clean and no journal needing recovery). ext4ro provides it.
"""
import struct

BCB_COMMAND = (0, 32)
BCB_STATUS = (32, 32)
BCB_RECOVERY = (64, 768)
VAB_OFFSET = 0x8000
VAB_MAGIC = 0x56740AB0
MERGE_STATES = {0: "none", 1: "unknown", 2: "snapshotted", 3: "merging", 4: "cancelled"}

# What a BookedOS install challenge occupies in misc (AGREED.md, After the restart); the range is checked all-zero
# in the capture before use. 0x10000 is past the BCB (0-2 KiB), the vendor space and the virtual A/B message.
CHALLENGE_OFFSET = 0x10000
CHALLENGE_SIZE = 4096

GUARD_DIR = "/bookedos"
GUARD_ACTIVE = ("pending", "starts", "failed", "rollback-lp.bin", "rollback-lp.env", "restart-needed")
OTA_DIR = "/ota"


class StateError(Exception):
    pass


def _cstr(b: bytes) -> str:
    return b.split(b"\0", 1)[0].decode("ascii", "replace")


def decode_misc(misc: bytes) -> dict:
    if len(misc) < VAB_OFFSET + 64:
        raise StateError(f"misc is {len(misc)} bytes, too short")
    cmd = _cstr(misc[slice(BCB_COMMAND[0], sum(BCB_COMMAND))])
    rec = _cstr(misc[slice(BCB_RECOVERY[0], sum(BCB_RECOVERY))])
    v = misc[VAB_OFFSET:VAB_OFFSET + 64]
    vab = None
    if any(v):
        version, magic, merge, source = struct.unpack("<BIBB", v[:7])
        vab = {"version": version, "magic": magic, "merge_status": MERGE_STATES.get(merge, f"code {merge}"),
               "merge_code": merge, "source_slot": source, "valid": magic == VAB_MAGIC}
    challenge = misc[CHALLENGE_OFFSET:CHALLENGE_OFFSET + CHALLENGE_SIZE]
    return {"bcb_command": cmd, "bcb_recovery": rec, "bcb_raw_nonzero": any(misc[:2048]), "vab": vab,
            "challenge_range_zero": not any(challenge), "challenge_range_ours": install_check_record(challenge)}


def install_check_record(region: bytes) -> bool:
    """True when the misc range holds only an earlier BookedOS install's first-start check: a valid challenge
    ("BKOSCHL1", nonce, build, suffix, SHA-256) and, at 0x800, nothing or a valid answer to that same nonce
    ("BKOSRES1" ..., SHA-256), every other byte zero. A reinstall over BookedOS finds exactly this (2026-12-02: the 1.1.1
    install over 1.1.0 was refused for it); the writer replaces it with the new challenge."""
    import hashlib
    cb = 8 + 16 + 64 + 4
    if len(region) < 0x800 + 131 or region[:8] != b"BKOSCHL1" or hashlib.sha256(region[:cb]).digest() != region[cb:cb + 32]:
        return False
    used = bytearray(len(region))
    used[:cb + 32] = b"\x01" * (cb + 32)
    ab = 8 + 16 + 64 + 4 + 1 + 6
    ans = region[0x800:0x800 + ab + 32]
    if any(ans):
        if ans[:8] != b"BKOSRES1" or ans[8:24] != region[8:24] or hashlib.sha256(ans[:ab]).digest() != ans[ab:ab + 32]:
            return False
        used[0x800:0x800 + ab + 32] = b"\x01" * (ab + 32)
    return not any(b for b, u in zip(region, used) if not u)


def bcb_verdict(state: dict, harmless: list) -> str | None:
    """None when the bootloader message is empty or exactly one of the profile's harmless values for this abl;
    otherwise the reason to refuse."""
    cmd = state["bcb_command"]
    if not cmd and not state["bcb_recovery"]:
        return None
    if cmd in harmless and not state["bcb_recovery"]:
        return None
    return f"a bootloader command is pending in misc ({cmd or 'recovery arguments'})"


def vab_verdict(state: dict, qualified_idle: list) -> str | None:
    """qualified_idle: list of (version, merge_status) pairs the profile accepts, or "absent"."""
    vab = state["vab"]
    if vab is None:
        return None if "absent" in qualified_idle else "no virtual A/B message where one is expected"
    if not vab["valid"]:
        return "the virtual A/B message in misc is not recognised"
    if [vab["version"], vab["merge_status"]] in [list(x) for x in qualified_idle if x != "absent"]:
        return None
    return f"a system update is not finished (merge state {vab['merge_status']})"


def ota_verdict(fs) -> str | None:
    """Onyx's update records in /metadata/ota: refuse unless the filesystem is clean and holds no snapshot record.
    Only an empty or absent snapshots directory and no snapshot-boot marker count as idle."""
    if not fs.clean:
        return "the metadata partition was not shut down cleanly (start Boox OS, wait, shut down from the power menu)"
    try:
        top = fs.listdir(OTA_DIR)
    except FileNotFoundError:
        return None
    if "snapshot-boot" in top:
        return "a system update is waiting to finish (snapshot-boot)"
    unknown = sorted(set(top) - {"state", "snapshots"})
    if unknown:
        # qualified idle shape (4.3.1 capture 2026-12-01): an empty state file and an empty snapshots directory
        return "unrecognised system update records (" + ", ".join(unknown) + ")"
    if "snapshots" in top and fs.listdir(OTA_DIR + "/snapshots"):
        return "a system update left snapshot records"
    if "state" in top and fs.read(OTA_DIR + "/state").strip():
        state = fs.read(OTA_DIR + "/state")
        if not _ota_state_idle(state):
            return "a system update is recorded as in progress"
    return None


def _ota_state_idle(state: bytes) -> bool:
    # libsnapshot writes a SnapshotUpdateStatus protobuf; an idle device has state None (field 1 absent or 0).
    # Anything else (Initiated, Unverified, Merging, MergeNeedsReboot, MergeCompleted, MergeFailed, Cancelled)
    # is refused; only "field 1 absent or zero" passes.
    i = 0
    while i < len(state):
        key = state[i]
        i += 1
        field, wire = key >> 3, key & 7
        if wire == 0:
            val, shift = 0, 0
            while True:
                b = state[i]
                i += 1
                val |= (b & 0x7F) << shift
                shift += 7
                if not b & 0x80:
                    break
            if field == 1 and val != 0:
                return False
        elif wire == 2:
            ln, shift = 0, 0
            while True:
                b = state[i]
                i += 1
                ln |= (b & 0x7F) << shift
                shift += 7
                if not b & 0x80:
                    break
            i += ln
        elif wire == 1:
            i += 8
        elif wire == 5:
            i += 4
        else:
            return False
    return True


def guard_verdict(fs) -> str | None:
    """BookedOS's update guard (the any-firmware design): idle when /metadata/bookedos is absent, or holds none of
    the active files, no trial capture marker, no .tmp residue, no readback scratch and no malformed entry.
    A well-formed rolled-back notice alone is idle."""
    if not fs.clean:
        return "the metadata partition was not shut down cleanly"
    try:
        names = fs.listdir(GUARD_DIR)
    except FileNotFoundError:
        return None
    present = [n for n in GUARD_ACTIVE if n in names]
    if "rollback-lp.bin" in names and "pending" not in names:
        return ("an earlier BookedOS update was interrupted while saving its rollback table; this backup cannot "
                "be restored as it is, use an earlier backup")
    if present:
        return "a BookedOS update is not finished (" + ", ".join(present) + "); start BookedOS once, then back up again"
    bad = [n for n in names if n == "capture" or n.endswith(".tmp") or "readback" in n]
    if bad:
        return "a BookedOS update left unfinished files (" + ", ".join(sorted(bad)) + ")"
    if "rolled-back" in names:
        text = fs.read(GUARD_DIR + "/rolled-back").decode("ascii", "replace")
        keys = {line.split("=", 1)[0] for line in text.splitlines() if "=" in line}
        if not text.endswith("\n") or not {"kind", "build", "starts", "reason"} <= keys:
            return "the BookedOS rollback notice is malformed"
    return None


class Ext4View:
    """The read-only filesystem view the verdicts above expect, over an ext4ro.Ext4 (for example the metadata
    partition from a capture). clean = the superblock says cleanly unmounted with no errors AND no journal needs
    recovery: a dirty journal can leave s_state reading clean, so needs_recovery decides (ext4ro tests)."""

    def __init__(self, fs):
        self.fs = fs
        self.clean = bool(fs.clean) and not fs.needs_recovery

    def listdir(self, path):
        try:
            return [n for n in self.fs.list_dir(path) if n not in (".", "..")]
        except FileNotFoundError:
            raise
        except Exception as e:  # noqa: BLE001 an absent path in ext4ro raises its own error
            if "not found" in str(e).lower() or "no such" in str(e).lower():
                raise FileNotFoundError(path)
            raise StateError(f"{path}: {e}")

    def read(self, path):
        return self.fs.read_file(path)

    def exists(self, path):
        try:
            self.fs.stat(path)
            return True
        except Exception:  # noqa: BLE001
            return False


def dsu_verdict(fs) -> str | None:
    """A Dynamic System Update left in /metadata/gsi: Android starts the DSU system instead of the installed one
    when gsid's install_status is present and not "disabled" or "wipe". A leftover 'active' marker alone (seen on
    the maintainer unit, 2026-12-01, with stock starting normally) is not a boot instruction."""
    try:
        names = fs.listdir("/gsi/dsu")
    except FileNotFoundError:
        return None
    if "install_status" in names:
        status = fs.read("/gsi/dsu/install_status").decode("ascii", "replace").strip()
        if status not in ("disabled", "wipe"):
            return f"a temporary Android system (DSU) is set to start ({status or 'enabled'})"
    return None
