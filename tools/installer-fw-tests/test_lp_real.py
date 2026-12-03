# SPDX-License-Identifier: AGPL-3.0-only
"""bookedos-installer/lpmeta.py against the pinned lpmake and lpdump (boox-tools:1), and against the Go 7's own
super head (maintainer tests, not shipped; skipped when docker or the inputs are missing).

    From the repository root: PATH=/opt/homebrew/bin:$PATH python3 -m unittest discover -s tools/installer-fw-tests -p "test_lp_real.py" -v

lpmake runs inside the container with its output in the container's own /tmp (a sparse 6 GiB file there costs
nothing); only the first 1 MiB (geometry and every metadata slot, up to the first logical sector) is copied out to
downloads/installer-fw-tests/, where lpdump also reads lpmeta's own heads.
"""
import hashlib
import os
import re
import shutil
import subprocess
import sys
import time
import unittest

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
sys.path.insert(0, os.path.join(REPO, "bookedos-installer"))
import lpmeta as L   # noqa: E402

TOOLS = os.path.join(REPO, "downloads", "tools", "boox-tools")
OUT_REL = "downloads/installer-fw-tests"
OUT = os.path.join(REPO, OUT_REL)
SUPER_HEAD = os.path.join(REPO, "downloads", "fw-4.3.1", "from-device", "super-head.img")
ENV = dict(os.environ, PATH="/opt/homebrew/bin:" + os.environ.get("PATH", ""))
MIB = 1 << 20
SYS42 = 2831155200
TIMES = {}


def docker_ok():
    if not os.path.exists(TOOLS) or not shutil.which("docker", path=ENV["PATH"]):
        return False
    r = subprocess.run(["docker", "info"], capture_output=True, env=ENV)
    return r.returncode == 0


DOCKER = docker_ok()


def tool(*args):
    return subprocess.run([TOOLS, *args], capture_output=True, text=True, env=ENV)


def lpmake_head(name, parts, *, group="qti_dynamic_partitions", cap=L.GO7_GROUP_CAP, super_size=L.GO7_SUPER_SIZE,
                metadata_size=65536, slots=3, virtual_ab=True, alignment=None):
    """Run lpmake as build-super.py does; returns (returncode, the first [head] bytes of its image or None, log)."""
    out = f"{OUT_REL}/lpmake-{name}.img"
    if os.path.exists(os.path.join(REPO, out)):
        os.unlink(os.path.join(REPO, out))
    dev = f"super:{super_size}" + (f":{alignment}:0" if alignment is not None else "")
    cmd = ["lpmake", "--metadata-size", str(metadata_size), "--metadata-slots", str(slots), "--super-name", "super"]
    cmd += ["--virtual-ab"] if virtual_ab else []
    cmd += ["--device", dev, "--group", f"{group}:{cap}"]
    for n, s in parts:
        cmd += ["--partition", f"{n}:readonly:{s}:{group}"]
    cmd += ["-F", "--output", "/tmp/super.img"]
    head = 1 * MIB
    script = " ".join(f"'{c}'" for c in cmd) + f" && dd if=/tmp/super.img of=/work/{out} bs={head} count=1 2>/dev/null"
    t = time.time()
    r = tool("sh", "-c", script)
    TIMES[f"lpmake {name}"] = time.time() - t
    data = None
    if r.returncode == 0:
        with open(os.path.join(REPO, out), "rb") as f:
            data = f.read()
    return r.returncode, data, r.stdout + r.stderr


def lpdump(path_rel, slot=None):
    args = ["lpdump"] + (["-s", str(slot)] if slot is not None else []) + [path_rel]
    return tool(*args)


def lpdump_extents(text):
    """{name: [(byte offset, bytes)]} from lpdump's partition table section."""
    out, cur, inside = {}, None, False
    for line in text.splitlines():
        if line.startswith("Partition table"):
            inside = True
            continue
        if inside and re.match(r"^[A-Z]", line):
            inside = False
        if not inside:
            continue
        m = re.match(r"\s*Name:\s*(\S+)", line)
        if m:
            cur = m.group(1)
            out[cur] = []
            continue
        m = re.match(r"\s*(\d+) \.\. (\d+) linear super (\d+)", line)
        if m and cur:
            out[cur].append((int(m.group(3)) * 512, (int(m.group(2)) - int(m.group(1)) + 1) * 512))
    return out


def go7(suffix, vendor, system=SYS42, odm=1056768, small=4 * MIB):
    return [(f"system{suffix}", system), ("system_x", system), (f"vendor{suffix}", vendor), (f"odm{suffix}", odm),
            (f"product{suffix}", small), (f"system_ext{suffix}", small)]


ALLOC = L.GO7_SUPER_SIZE - MIB   # allocatable bytes after the 1 MiB metadata area
CASES = {
    # name: (partitions, keyword arguments for both lpmake and build_layout)
    "a-4.2": (go7("_a", 594538496), {}),
    "b-4.3.1": (go7("_b", 594747392), {}),
    "b-4.3.1-suffixed-group": (go7("_b", 594747392), {"group": "qti_dynamic_partitions_b"}),
    "b-odd-sizes": ([("system_b", 2700 * MIB + 1), ("system_x", 2700 * MIB - 4096), ("vendor_b", 594747392 + 12345),
                     ("odm_b", 999), ("product_b", 0), ("system_ext_b", 4096)], {}),
    "a-three": ([("system_a", 3000 * MIB), ("vendor_a", 700 * MIB), ("odm_a", 1056768)], {}),
    "b-align-4k": (go7("_b", 594747392), {"alignment": 4096}),
    "a-v10.0-2slots": (go7("_a", 594538496), {"virtual_ab": False, "slots": 2, "metadata_size": 8192}),
    # the group cap filled to the byte (every size a whole MiB, so no alignment padding is lost)
    "b-exact-group": ([("system_b", L.GO7_GROUP_CAP - 1000 * MIB - 4 * MIB), ("vendor_b", 1000 * MIB),
                       ("odm_b", 4 * MIB)], {}),
    # super's allocatable space filled to the byte (cap above it)
    "b-exact-super": ([("system_b", ALLOC - 600 * MIB), ("vendor_b", 600 * MIB)], {"cap": L.GO7_SUPER_SIZE}),
}
REFUSE = {
    "b-over-group": ([("system_b", L.GO7_GROUP_CAP - 1000 * MIB - 4 * MIB), ("vendor_b", 1000 * MIB),
                      ("odm_b", 4 * MIB + 4096)], {}),
    "b-4.3.1-too-big-system": (go7("_b", 594747392, system=2900 * MIB), {}),
    "b-over-super": ([("system_b", ALLOC - 600 * MIB), ("vendor_b", 600 * MIB + 4096)], {"cap": L.GO7_SUPER_SIZE}),
    "b-alignment-waste": ([("system_b", ALLOC - 600 * MIB - 4096), ("vendor_b", 600 * MIB + 4096)],
                          {"cap": L.GO7_SUPER_SIZE}),   # fits by bytes, not after vendor moves to the next MiB
}


def ours(parts, kw):
    return L.build_layout(parts, group=kw.get("group", L.GO7_GROUP), group_cap=kw.get("cap", L.GO7_GROUP_CAP),
                          metadata_max_size=kw.get("metadata_size", 65536), metadata_slots=kw.get("slots", 3),
                          virtual_ab=kw.get("virtual_ab", True), alignment=kw.get("alignment", MIB))


@unittest.skipUnless(DOCKER, "docker (colima) with boox-tools:1 is not available")
class LpmakeIdentity(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        os.makedirs(OUT, exist_ok=True)

    def test_byte_identical(self):
        for name, (parts, kw) in CASES.items():
            with self.subTest(case=name):
                rc, theirs, log = lpmake_head(name, parts, **{k: v for k, v in kw.items()})
                self.assertEqual(rc, 0, log[-800:])
                t = time.time()
                md = ours(parts, kw)
                mine = L.serialize_head(md, others="same")
                TIMES[f"lpmeta {name}"] = time.time() - t
                # lpmeta's head ends at the first logical sector (1 MiB at the default alignment, 405,504 bytes
                # at 4 KiB); past it lpmake's image holds partition data, all zero here (no images given)
                self.assertLessEqual(len(mine), len(theirs))
                self.assertFalse(any(theirs[len(mine):]))
                theirs = theirs[:len(mine)]
                if mine != theirs:
                    diff = [i for i in range(len(mine)) if mine[i] != theirs[i]]
                    self.fail(f"{name}: {len(diff)} bytes differ, first at {diff[:8]}")
                print(f"\n  {name}: identical to lpmake, head sha256 {hashlib.sha256(mine).hexdigest()}", end="")

    def test_refusals(self):
        for name, (parts, kw) in REFUSE.items():
            with self.subTest(case=name):
                rc, _, log = lpmake_head(name, parts, **kw)
                self.assertNotEqual(rc, 0, f"lpmake accepted {name}")
                with self.assertRaises(L.LpError):
                    ours(parts, kw)

    def test_lpdump_reads_ours(self):
        """lpdump parses every head lpmeta writes (lpmake's replicated form and the installer's form, with the full
        table in each metadata slot lpdump can address) and reports the same extents as our checker."""
        for name, (parts, kw) in CASES.items():
            md = ours(parts, kw)
            for others, active in (("same", 0), ("empty", 0), ("empty", 1)):
                if active >= md.geometry.slot_count:
                    continue
                with self.subTest(case=name, others=others, active=active):
                    rel = f"{OUT_REL}/lpmeta-{name}-{others}-{active}.img"
                    head = L.serialize_head(md, active_slot=active, others=others)
                    with open(os.path.join(REPO, rel), "wb") as f:
                        f.write(head)
                    rep = L.parse_and_validate(head, super_size=md.block_devices[0].size,
                                               require_device_alignment=True,
                                               expected={active: {p.name: p.size for p in md.partitions}})
                    self.assertTrue(rep.ok, rep.errors)
                    for s in range(md.geometry.slot_count):
                        if s == active or others == "same":
                            self.assertEqual(len(rep.slots[s]["table"]["partitions"]), len(parts))
                        else:
                            self.assertEqual(rep.slots[s]["table"]["partitions"], [])
                    for slot in sorted({0, active} & {0, 1}):
                        r = lpdump(rel, slot)
                        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
                        got = lpdump_extents(r.stdout)
                        if slot == active or others == "same":
                            want = {p.name: md.byte_ranges(p.name) for p in md.partitions}
                            self.assertEqual(got, want)
                            for p in md.partitions:
                                self.assertEqual(L.extents_of(rep, slot, p.name), md.byte_ranges(p.name))
                        else:
                            self.assertEqual(got, {}, f"slot {slot} should be empty")


RELEASED = [os.path.join(REPO, "downloads", "gsi", "release", r, "flash", "super-m3.img")
            for r in ("BookedOS-1.0.0", "go7-bookedos-1.0.1")]


class ReleasedSupers(unittest.TestCase):
    def test_released_heads_equal_lpmeta(self):
        """The supers shipped as 1.0.0 and 1.0.1 (lpmake with real images) start with exactly lpmeta's 4.2 head."""
        found = [p for p in RELEASED if os.path.exists(p) and os.path.getsize(p) == L.GO7_SUPER_SIZE]
        if not found:
            self.skipTest("no released super image here")
        mine = L.serialize_head(ours(*CASES["a-4.2"]), others="same")
        for p in found:
            with self.subTest(image=p), open(p, "rb") as f:
                self.assertEqual(f.read(len(mine)), mine)


@unittest.skipUnless(os.path.exists(SUPER_HEAD), "the 4.3.1 device super head is not here")
class DeviceSuperHead(unittest.TestCase):
    def test_all_slots_validate(self):
        with open(SUPER_HEAD, "rb") as f:
            head = f.read()
        t = time.time()
        rep = L.parse_and_validate(head, super_size=L.GO7_SUPER_SIZE)
        TIMES["validate device head"] = time.time() - t
        print("\n  " + "\n  ".join(L.describe(rep)))
        self.assertTrue(rep.ok, rep.errors)
        self.assertEqual(rep.geometry, {"metadata_max_size": 65536, "slot_count": 3, "logical_block_size": 4096})
        self.assertEqual(rep.slots[0]["content"], "_a")
        self.assertEqual(rep.slots[1]["content"], "_b")
        self.assertEqual(rep.slots[2]["content"], "_a+_b")
        self.assertTrue(any("slot 2 holds a mixed table" in n for n in rep.notes))
        for s in rep.slots:
            self.assertTrue(s["copies_equal"])
        names1 = {p["name"] for p in rep.slots[1]["table"]["partitions"]}
        self.assertTrue({"system_b", "vendor_b", "odm_b", "product_b", "system_ext_b"} <= names1)
        vb = L.extents_of(rep, 1, "vendor_b")
        self.assertEqual(sum(n for _, n in vb), 594747392)

    @unittest.skipUnless(DOCKER, "docker (colima) with boox-tools:1 is not available")
    def test_extents_match_lpdump(self):
        rel = os.path.relpath(SUPER_HEAD, REPO)
        with open(SUPER_HEAD, "rb") as f:
            rep = L.parse_and_validate(f.read())
        for slot in (0, 1):   # this lpdump addresses slots 0 and 1 only
            r = lpdump(rel, slot)
            self.assertEqual(r.returncode, 0, r.stderr)
            want = lpdump_extents(r.stdout)
            got = {p["name"]: L.extents_of(rep, slot, p["name"]) for p in rep.slots[slot]["table"]["partitions"]}
            self.assertEqual(got, want)


def tearDownModule():
    if TIMES:
        print("\n  timings: " + ", ".join(f"{k} {v * 1000:.0f} ms" for k, v in TIMES.items()))


if __name__ == "__main__":
    unittest.main(verbosity=2)
