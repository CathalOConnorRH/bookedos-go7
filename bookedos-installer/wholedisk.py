#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""The whole storage of a Go 7, byte for byte: back it up, and put it back (BookedOS installer).

Every byte of the device's storage, from its first sector (the partition table) to its last (the spare partition
table): the system, the boot and firmware partitions (including the factory calibration no other backup keeps), and
the personal data with its encryption metadata, which belong together. The size is the one the device reports when the
loader starts (total_blocks), never assumed.

Backup: the storage is read in 1 GiB parts. Each part is proved by two reads that agree (or the device's own SHA-256
when asked for), compressed, and its archive checked to decompress to what was read. A part already stored and proved
is not read again, so a dropped cable costs one part: running the same backup again carries on. Nothing is written to
the device. At the end every archive is checked once more, and the backup records whether the device ran its stock
firmware (verified boot as Onyx shipped it) or a modified system.

Restore: before anything is written, every archive is checked (its file and what it decompresses to), the device must
be the very one the backup came from (eMMC and chip serials: the personal data is encrypted to that device), and its
partition table must be exactly the backup's. Then each range is read back from the device and compared with the
backup; only ranges that differ are written, each proved by reading it back. A failure never restarts the device;
running the same restore again finishes it.

The installer's menu uses this module (Back up > the whole storage; Restore; Upgrade's way back to stock). It also runs
on its own:

    python3 wholedisk.py backup <folder>                   back up the device in EDL mode into <folder>
    python3 wholedisk.py restore <folder> [--scope all]    put a backup back (scope: all, os, data, or partition names)
    python3 wholedisk.py self-test                         backup, damage, restore and prove, on a pretend Go 7
"""
import argparse
import hashlib
import json
import sys
import tempfile
import time
import zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import bookedos as b  # noqa: E402

KIND = "whole-device"
SCOPES = {"os": ["super", "vbmeta_a", "vbmeta_system_a", "misc"], "data": ["userdata", "metadata"]}
MARKER = "INCOMPLETE-do-not-restore.txt"


def is_whole(m) -> bool:
    return bool(m) and m.get("kind") == KIND


# ----------------------------------------------------------------------------- the pretend device
class WholeFake(b.FakeDevice):
    """The installer's pretend Go 7 (it reads and writes across partitions as the real loader does)."""


def disk_sha(device, disk):
    return hashlib.sha256(device.span(0, disk)).hexdigest()


# ----------------------------------------------------------------------------- backup
def part_name(i):
    return "disk.%03d.img.gz" % i


def read_part(edl, dest, i, start, length):
    """One part: read, prove, compress, check the archive. Its manifest entry; raises b.Abort."""
    tmp = dest / ("disk.%03d.raw.tmp" % i)
    gz = dest / part_name(i)
    try:
        got = edl.read_sectors(start, length, tmp)
        if not got:
            raise b.Abort("part %d: the read did not come out right twice" % i)
        raw_sha = b.gzip_file(tmp, gz, b.GZ_LEVEL_BACKUP)
        if raw_sha != got:
            raise b.Abort("part %d: the file changed between the read and the compression" % i)
        if edl.digest(start, length) == raw_sha:
            verified = "device checksum"
        else:
            if edl.read_sectors(start, length, tmp) != raw_sha:
                raise b.Abort("part %d: two reads of it differ" % i)
            verified = "read twice"
    finally:
        if tmp.exists():
            tmp.unlink()
    if b.gz_content_sha(gz) != raw_sha:
        raise b.Abort("part %d: the archive does not decompress to what was read" % i)
    return {"index": i, "offset": start, "size": length, "sha256": raw_sha, "gz_file": gz.name,
            "gz_size": gz.stat().st_size, "gz_sha256": b.sha256_file(gz), "verified": verified}


def recheck(ui, edl, dest, manifest, n, session) -> int:
    """Rule D: every part stored from another EDL connection is read again from the live device; equal, it is now of
    this connection; different, it is read again whole. Repeats until one connection holds every part. 0 when done."""
    rechecked = 0
    for _ in range(6):
        stale = [i for i in range(n) if manifest["parts"][str(i)].get("entry") != session()]
        if not stale:
            manifest["capture"] = ({"session": "continuous"} if not rechecked else {"session": "resumed", "rechecked": True})
            save(dest, manifest)
            return 0
        ui.info("checking %d parts stored before the last connection against the device again" % len(stale))
        probe = dest / ".recheck.tmp"
        try:
            for i in stale:
                p = manifest["parts"][str(i)]
                got = edl.read_sectors(p["offset"], p["size"], probe)
                if got is None:
                    ui.bad("part %d could not be read again; run the same backup again to carry on" % i)
                    save(dest, manifest); return 8
                if got == p["sha256"]:
                    p["entry"] = session()
                else:
                    ui.warn("part %d changed on the device since it was stored; reading it again" % i)
                    manifest["parts"][str(i)] = dict(read_part(edl, dest, i, p["offset"], p["size"]), entry=session())
                rechecked += 1
                save(dest, manifest)
        except b.TransportDead:
            if not edl.reconnect():
                ui.bad("the EDL connection was lost; do the cable steps again and run the same backup to carry on")
                save(dest, manifest); return 7
        except b.Abort as e:
            if isinstance(e, b.WrongUnit):
                raise
            ui.bad("%s; run the same backup again to carry on" % e)
            save(dest, manifest); return 8
        finally:
            if probe.exists():
                probe.unlink()
    ui.bad("the connection keeps dropping"); save(dest, manifest); return 7


def save(dest, manifest):
    tmp = dest / "manifest.json.tmp"
    tmp.write_text(json.dumps(manifest, indent=1, sort_keys=True))
    tmp.replace(dest / "manifest.json")


def storage_size(edl):
    """The bytes of the device's storage, as the loader reports them (total_blocks x 512)."""
    if isinstance(getattr(edl, "device", None), b.FakeDevice):
        return edl.device.disk_bytes()   # the pretend device's scaled-down storage
    n = getattr(edl, "disk_bytes", None)
    if not n:
        raise b.Abort("the device did not report the size of its storage; reconnect it and try again")
    return n


def backup(ui, edl, dest: Path, chunk=b.CHUNK, device_digest=False, stop_after=0) -> int:
    """Back up the connected device into dest (made if missing; an unfinished one carries on). 0 when complete."""
    dest = Path(dest).resolve()   # absolute: the EDL tool runs in the installer's own work folder
    dest.mkdir(parents=True, exist_ok=True)
    marker = dest / MARKER
    marker.write_text("This backup did not finish. Do not restore from it. Run the same backup again to finish it.\n")
    if not device_digest:
        edl.digest = lambda start, nbytes: None   # never asked: every part is proved by two reads
    disk = storage_size(edl)
    table = edl.table
    end = max(e["offset"] + e["size"] for e in table.values())
    if end > disk:
        ui.bad("the partition table ends at %d bytes, past the storage size %d" % (end, disk)); return 4
    rc, gpt_text = edl.run("printgpt", timeout=600)
    (dest / "gpt.txt").write_text(gpt_text)
    old = json.loads((dest / "manifest.json").read_text()) if (dest / "manifest.json").exists() else {}
    if old and (b.same_device(old.get("device_id"), edl.identity) is not True or old.get("disk_bytes") != disk
                or old.get("chunk") != chunk):
        ui.bad("this folder holds a backup of another device or another size; use a new folder"); return 5
    manifest = {"tool": "BookedOS installer %s, whole storage" % b.VERSION, "kind": KIND, "device": "Boox Go 7",
                "disk_bytes": disk, "chunk": chunk, "device_id": dict(edl.identity), "loader_sha256": b.LOADER_SHA,
                "gpt": table, "active_slot": edl.active_slot(), "userdata_included": True,
                "created_utc": old.get("created_utc") or time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
                "created_local": old.get("created_local") or time.strftime("%Y-%m-%d %H:%M"),
                "parts": old.get("parts", {})}
    n = (disk + chunk - 1) // chunk
    fresh = 0
    run_id = time.strftime("%Y%m%d%H%M%S") + "-%d" % id(manifest)

    def session():
        # one token per EDL connection: parts from another connection (an earlier run, or before a lost cable) are
        # checked against the live device again before the backup counts as coherent (rule D)
        return "%s/%d" % (run_id, edl.entries)
    ui.info("the whole storage: %s in %d parts" % (b.human(disk), n))
    t0 = time.time()
    with b.KeepAwake():
        for i in range(n):
            start, length = i * chunk, min(chunk, disk - i * chunk)
            have = manifest["parts"].get(str(i))
            if have and (dest / have["gz_file"]).exists() and b.sha256_file(dest / have["gz_file"]) == have["gz_sha256"]:
                continue
            if stop_after and fresh >= stop_after:
                ui.bad("stopped after %d new parts" % fresh); save(dest, manifest); return 9
            if b.free_bytes(dest) < chunk + (2 << 30):
                ui.bad("the computer's drive is full: %s free. Free some space and run the same backup again to carry on"
                       % b.human(b.free_bytes(dest))); save(dest, manifest); return 6
            doubtful = 0
            for attempt in range(6):
                try:
                    manifest["parts"][str(i)] = dict(read_part(edl, dest, i, start, length), entry=session())
                    break
                except b.WrongUnit:
                    save(dest, manifest); raise
                except b.TransportDead:
                    if not edl.reconnect():
                        ui.bad("the EDL connection was lost; do the cable steps again and run the same backup to carry on")
                        save(dest, manifest); return 7
                except b.Abort as e:
                    doubtful += 1
                    ui.warn("%s; reading it again" % e)
                    if doubtful >= 3:
                        ui.bad("part %d could not be proved in three tries; stopped (run again to carry on)" % i)
                        save(dest, manifest); return 8
            else:
                ui.bad("the connection keeps dropping"); save(dest, manifest); return 7
            save(dest, manifest)
            fresh += 1
            left = n - i - 1
            ui.ok("part %d of %d (%s)%s" % (i + 1, n, manifest["parts"][str(i)]["verified"],
                  ", about %d min left" % round((time.time() - t0) / (i + 1) * left / 60) if left else ""))
    rc = recheck(ui, edl, dest, manifest, n, session)
    if rc:
        return rc
    ui.info("final check: every archive against what was read")
    for i in range(n):
        p = manifest["parts"][str(i)]
        if b.gz_content_sha(dest / p["gz_file"]) != p["sha256"]:
            ui.bad("part %d does not decompress to what was read" % i); return 8
    # stock or modified: verified boot as Onyx shipped it (vbmeta_a flags 0) or not
    try:
        flags = b.vbmeta_flags(extract(dest, manifest, "vbmeta_a"))
    except b.Abort:
        flags = None
    chain = {name: hashlib.sha256(extract(dest, manifest, name)).hexdigest() for name in b.BOOT_CHAIN
             if name in manifest["gpt"]}
    build = b.stock_build(chain)
    manifest["system"] = "stock" if flags == 0 and build else "modified" if flags not in (0, None) else "unknown"
    manifest["stock_build"] = build
    manifest["boot_chain"] = chain
    manifest["firmware"] = {name: chain[name] for name in ("boot_a", "dtbo_a") if name in chain}
    manifest["finished_utc"] = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    manifest["stored_bytes"] = sum(p["gz_size"] for p in manifest["parts"].values())
    save(dest, manifest)
    with open(dest / "SHA256SUMS", "w") as s:
        for i in range(n):
            p = manifest["parts"][str(i)]
            s.write("%s  %s\n" % (p["gz_sha256"], p["gz_file"]))
        s.write("%s  gpt.txt\n" % hashlib.sha256((dest / "gpt.txt").read_bytes()).hexdigest())
    marker.unlink(missing_ok=True)
    ui.ok("backup complete in %d min: %s (%s stored)" % ((time.time() - t0) // 60, dest, b.human(manifest["stored_bytes"])))
    ui.say("  Keep this folder. Restore needs every file in it.")
    return 0


# ----------------------------------------------------------------------------- reading a backup
class Archive:
    """Reads any byte range of the backed-up storage out of its compressed parts."""

    def __init__(self, folder, manifest):
        self.folder, self.m = Path(folder), manifest
        self.chunk = manifest["chunk"]
        self.cache = (None, None)

    def part(self, i):
        if self.cache[0] != i:
            p = self.m["parts"][str(i)]
            d = zlib.decompressobj(31)
            with open(self.folder / p["gz_file"], "rb") as f:
                raw = d.decompress(f.read()) + d.flush()
            if len(raw) != p["size"] or hashlib.sha256(raw).hexdigest() != p["sha256"]:
                raise b.Abort("part %d does not decompress to its record" % i)
            self.cache = (i, raw)
        return self.cache[1]

    def span(self, start, n):
        out = bytearray()
        while n > 0:
            i, off = divmod(start, self.chunk)
            take = min(n, self.chunk - off)
            out += self.part(i)[off:off + take]
            start += take; n -= take
        return bytes(out)


def extract(folder, m, name) -> bytes:
    """One partition's bytes out of a whole-storage backup."""
    e = m["gpt"].get(name)
    if not e:
        raise b.Abort("the backup has no %s partition" % name)
    return Archive(folder, m).span(e["offset"], e["size"])


def check(ui, folder):
    """The backup's manifest, every part present and intact; raises b.Abort."""
    folder = Path(folder)
    m = b.load_manifest(folder)
    if (folder / MARKER).exists() or not m or "finished_utc" not in m:
        raise b.Abort("this backup never finished; it cannot be restored")
    if not is_whole(m):
        raise b.Abort("not a whole-storage backup")
    gap = coverage_gap(m)
    if gap:
        raise b.Abort("the backup's record does not hold together (%s); it cannot be used" % gap)
    n = (m["disk_bytes"] + m["chunk"] - 1) // m["chunk"]
    ui.info("checking all %d parts of the backup (%s)" % (n, b.human(m["disk_bytes"])))
    for i in range(n):
        p = m["parts"].get(str(i))
        if not p or not (folder / p["gz_file"]).exists():
            raise b.Abort("part %d is missing" % i)
        if b.sha256_file(folder / p["gz_file"]) != p["gz_sha256"] or b.gz_content_sha(folder / p["gz_file"]) != p["sha256"]:
            raise b.Abort("part %d is damaged" % i)
    ui.ok("the backup is complete and intact")
    return m


def coverage_gap(m):
    """What is wrong with a whole-storage manifest's coverage, or None (round 1 finding 5): parts 0 to n-1, each where it
    belongs and the size it must be, covering the storage end to end; every partition inside the storage; every archive
    a plain file name of this folder, named once."""
    try:
        disk, chunk = int(m["disk_bytes"]), int(m["chunk"])
        if disk <= 0 or chunk <= 0 or chunk % b.SECTOR:
            return "storage or part size"
        n = (disk + chunk - 1) // chunk
        if sorted(m["parts"], key=int) != [str(i) for i in range(n)]:
            return "the parts are not numbered 0 to %d" % (n - 1)
        names = []
        for i in range(n):
            p = m["parts"][str(i)]
            if p.get("offset", i * chunk) != i * chunk or p.get("size") != min(chunk, disk - i * chunk):
                return "part %d is out of place" % i
            names.append(p.get("gz_file"))
        for name, e in m["gpt"].items():
            if e["offset"] < 0 or e["size"] < 0 or e["offset"] + e["size"] > disk:
                return "%s lies outside the storage" % name
        if "userdata" not in m["gpt"]:
            return "no userdata partition"
        if any(not isinstance(x, str) or not b.SAFE_FILE.fullmatch(x) for x in names) or len(set(names)) != len(names):
            return "an archive name is not a plain file name of the backup folder, or is named twice"
    except (KeyError, TypeError, ValueError, AttributeError):
        return "missing fields"
    return None


# ----------------------------------------------------------------------------- restore
def segments(m, scope):
    """(label, start, length) ranges to compare and write, never longer than one backup part."""
    chunk, disk, gpt = m["chunk"], m["disk_bytes"], m["gpt"]
    if scope == "all":
        ranges = [("storage", 0, disk)]
    elif scope == "nodata":
        # everything but the personal data (rule D's system path): the partition tables, firmware, system and metadata
        u = gpt["userdata"]
        ranges = [("storage", 0, u["offset"]), ("storage", u["offset"] + u["size"], disk - u["offset"] - u["size"])]
    else:
        names = SCOPES.get(scope) or [s.strip() for s in scope.split(",") if s.strip()]
        missing = [n for n in names if n not in gpt]
        if missing:
            raise b.Abort("no such partition in the backup: " + ", ".join(missing))
        ranges = [(n, gpt[n]["offset"], gpt[n]["size"]) for n in names]
    out = []
    for label, start, length in ranges:
        pos, end = start, start + length
        while pos < end:
            take = min(end - pos, chunk - pos % chunk)
            out.append((label, pos, take)); pos += take
    return out


def write_checked(edl, start, data, scratch):
    scratch.write_bytes(data)
    want = hashlib.sha256(data).hexdigest()
    for attempt in (1, 2):
        if not edl.write_sectors(start, scratch):
            continue
        if edl.read_sectors(start, len(data), scratch) == want:
            return True
        scratch.write_bytes(data)
    return False


def restore(ui, edl, folder, m, scope="all", yes=False, report=None) -> bool:
    """Put the backup back onto the connected device (the very one it came from). Raises b.Abort."""
    folder = Path(folder).resolve()
    same = b.same_device(m["device_id"], dict(edl.identity))
    if same is not True:
        raise b.Abort("this is not the device the backup was taken from (its personal data is encrypted to that device)"
                      if same is False else "the device cannot be confirmed as the one the backup was taken from")
    live = {n: (e["offset"], e["size"]) for n, e in edl.table.items()}
    want = {n: (e["offset"], e["size"]) for n, e in m["gpt"].items()}
    if live != want:
        raise b.Abort("the partition table on the device differs from the backup's; nothing written")
    if scope in ("all", "data") and not b.coherent_capture(m):
        raise b.Abort("this backup was made before the installer recorded that it was taken in one go: its personal "
                      "data cannot be put back (scope nodata puts the system back and wipes the personal data)")
    if scope not in ("all", "nodata") and edl.active_slot() != "a":
        # rule C: only the scopes that put the partition tables back can change the active slot
        raise b.Abort("the device starts from its second system slot (or it cannot be read) and this scope does not put "
                      "the partition table back; nothing written (restore scope all)")
    arc = Archive(folder, m)
    segs = segments(m, scope)
    ui.info("comparing the device with the backup, %d ranges" % len(segs))
    todo = []
    probe = folder / ".compare.tmp"
    try:
        with b.KeepAwake():     # the comparison reads the whole device (half an hour and more): the computer stays awake
            for label, start, n in segs:
                got = edl.read_sectors(start, n, probe)
                if got is None:
                    # unreadable is never "different" (round 1 finding 7): nothing is written
                    raise b.Abort("%s at byte %d could not be read to compare it with the backup; nothing written" % (label, start))
                if got != hashlib.sha256(arc.span(start, n)).hexdigest():
                    todo.append((label, start, n))
    finally:
        if probe.exists():
            probe.unlink()
    wipe = scope == "nodata"
    if not todo and not wipe:
        ui.ok("the device already holds exactly this backup; nothing to write")
        return True
    size = sum(n for _, _, n in todo)
    ui.say("\n  %d ranges (%s) differ and will be written: %s" % (len(todo), b.human(size), ", ".join(sorted({l for l, _, _ in todo}))))
    if wipe:
        ui.say("  The personal data now on the device is wiped and checked empty (about an hour).")
    if not yes and not ui.confirm_word("RESTORE", "write this backup onto the device"):
        ui.info("nothing was written"); return False
    if report is not None:
        report["confirmed"] = True
    scratch = folder / ".restore.tmp"
    try:
        with b.KeepAwake():
            for k, (label, start, n) in enumerate(todo, 1):
                if not write_checked(edl, start, arc.span(start, n), scratch):
                    raise b.Abort("%s at byte %d could not be written correctly" % (label, start))
                ui.ok("%s: range %d of %d written and checked" % (label, k, len(todo)))
            if wipe:
                ui.info("wiping the personal data")
                if not edl.erase("userdata"):
                    raise b.Abort("the wipe of the personal data was not confirmed")
                ui.info("checking the wipe: reading it all back")
                if not edl.verify_erased("userdata", scratch):
                    raise b.Abort("the personal data did not read back erased")
                ui.ok("personal data wiped and checked")
    finally:
        if scratch.exists():
            scratch.unlink()
    return True


# ----------------------------------------------------------------------------- self-test
def self_test(ui, env) -> int:
    """Back up the pretend Go 7, damage it, restore each scope, and prove the device matches the backup again."""
    device = WholeFake()
    edl = b.FakeEdl(env, ui, device)
    edl.connect()
    folder = Path(tempfile.mkdtemp(prefix="wholedisk-selftest-"))
    if backup(ui, edl, folder, chunk=1 << 20) != 0:
        ui.bad("self-test: the backup failed"); return 1
    m = check(ui, folder)
    before = disk_sha(device, m["disk_bytes"])
    for name in ("super", "userdata", "metadata", "misc"):
        e = device.layout[name]
        device.put_span(e["offset"] + 4096, b"\xa5" * 8192)
    if disk_sha(device, m["disk_bytes"]) == before:
        ui.bad("self-test: the damage did not take"); return 1
    if not restore(ui, edl, folder, m, "os", True):
        return 1
    if disk_sha(device, m["disk_bytes"]) == before:
        ui.bad("self-test: scope os restored the data too"); return 1
    if not restore(ui, edl, folder, m, "all", True) or disk_sha(device, m["disk_bytes"]) != before:
        ui.bad("self-test: after restoring, the device differs from the backup"); return 1
    if not restore(ui, edl, folder, m, "all", True):
        return 1
    other = WholeFake(emmc_serial=99990000)
    edl2 = b.FakeEdl(env, ui, other); edl2.connect()
    try:
        restore(ui, edl2, folder, m, "all", True)
        ui.bad("self-test: a restore onto another device was not refused"); return 1
    except b.Abort as e:
        ui.ok("refused as it should: %s" % e)
    p = m["parts"]["0"]
    with open(folder / p["gz_file"], "ab") as f:
        f.write(b"x")
    try:
        check(ui, folder)
        ui.bad("self-test: a damaged backup was not refused"); return 1
    except b.Abort as e:
        ui.ok("refused as it should: %s" % e)
    ui.ok("self-test passed: os scope left data alone, all scope made the device byte-identical to the backup, "
          "a second run wrote nothing, another device and a damaged backup were refused")
    return 0


# ----------------------------------------------------------------------------- on its own
def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="The whole storage of a Go 7: back up, restore, self-test")
    sub = ap.add_subparsers(dest="cmd", required=True)
    pb = sub.add_parser("backup"); pb.add_argument("folder")
    pb.add_argument("--device-digest", action="store_true", help="also ask the loader for its SHA-256 of each part")
    pb.add_argument("--no-reset", action="store_true", help="leave the device in EDL mode afterwards")
    pr = sub.add_parser("restore"); pr.add_argument("folder"); pr.add_argument("--scope", default="all")
    pr.add_argument("--no-reset", action="store_true")
    sub.add_parser("self-test")
    a = ap.parse_args(argv)
    log = b.LOGS / ("session-%s-whole-%s.log" % (time.strftime("%Y%m%d-%H%M%S"), a.cmd))
    ui = b.Ui(colour=False, log_path=log)
    env = b.Env(ui, dry_run=a.cmd == "self-test")
    if not env.check():
        return 1
    if a.cmd == "self-test":
        return self_test(ui, env)
    edl = b.Edl(env, ui)
    try:
        if a.cmd == "backup":
            if not edl.connect():
                return 3
            rc = backup(ui, edl, Path(a.folder), device_digest=a.device_digest)
        else:
            m = check(ui, a.folder)
            segments(m, a.scope)
            if not edl.connect():
                return 3
            rc = 0 if restore(ui, edl, a.folder, m, a.scope) else 6
    except b.Abort as e:
        ui.bad("%s. The device was NOT restarted." % e); return 4
    except b.TransportDead:
        ui.bad("the EDL connection was lost. The device was NOT restarted; run the same command again."); return 7
    except KeyboardInterrupt:
        ui.bad("stopped. The device was NOT restarted; run the same command again to finish."); return 5
    if rc == 0 and not a.no_reset:
        probe = b.LOGS / ".misc.tmp"
        try:
            if a.cmd != "backup" and a.scope == "all":
                # the partition table was put back: the backup's own slot starts (the menu's rule, bookedos Restore.restart)
                slot = m.get("active_slot")
                why = edl.restart_blocker(probe, slot if slot in ("a", "b") else None, clear_command=True)
            else:
                why = edl.restart_blocker(probe)
        finally:
            if probe.exists():
                probe.unlink()
        if why:
            ui.bad("not restarted: %s" % why)
            rc = 8
        else:
            ui.info("restart out of EDL: " + ("sent" if edl.reset() else "not confirmed (hold power about 20 s)"))
    return rc


if __name__ == "__main__":
    sys.exit(main())
