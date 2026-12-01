#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Milestone 5c: the offline gate for a CP4A candidate system image, before any flash (docs/A17-QPR2-PROGRESS.md;
plan section 6, "Offline gate before any flash"). Everything is read inside the images by exact path (debugfs).

Compares the candidate with the June image the unit runs (M4 rebake, downloads/gsi/m4/a17-booxos-m4.img) wherever
"the same as today" is the claim, and states absolute checks otherwise:

  fs        e2fsck -f -n clean
  policy    the candidate's own secilc (arm64 container, bionic) compiles plat + mapping 30.0 + system_ext + product
            + the Onyx vendor policy in init's order, -c 30 and 31; without -N, the neverallow failures equal the
            June image's except for named, explained differences; permissive domains equal June's (su only)
  vintf     framework matrices byte-identical to June's; the Onyx vendor matrix's framework HALs, vendor-ndk 30 and
            system-sdk 30 provided as on June (schedulerservice is absent on both)
  apex      every APEX payload ext4 (kernel 4.19 has no EROFS); no module name twice; tethering = the pinned build
  packages  no package name twice; every overlay's target installed; every service binary in /system exists;
            privileged apps without a privapp-permissions entry listed (log mode, not fatal)

    python3 -I tools/gsi/gate_cp4a.py <candidate.img> [report.md]
"""
import hashlib, os, re, subprocess, sys, tempfile, zipfile, io, xml.etree.ElementTree as ET

BASE = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))   # the repository root
DFS = "/usr/local/opt/e2fsprogs/sbin/debugfs"
E2FSCK = "/usr/local/opt/e2fsprogs/sbin/e2fsck"
JUNE = f"{BASE}/downloads/gsi/m4/a17-booxos-m4.img"
VENDOR = f"{BASE}/downloads/gsi/vendor-fixed.img"            # = the unit's vendor (VINTF manifest sha 942c95f1)
VENDOR_CIL = f"{BASE}/downloads/gsi/a17/seltest/vendor"      # the unit's vendor policy, as used since 09-13
SELTEST = f"{BASE}/downloads/gsi/m5/seltest"
AAPT2 = os.path.expanduser("~/Library/Android/sdk/build-tools/36.1.0/aapt2")
TETHER_SHA = "1538b1aa923bb20f"
# Neverallow failures CP4A has and June has not, each understood (2026-11-11): new QPR2 BPF and debugfs types that the
# Onyx vendor's Android 11 policy (init/vendor_init attributes through the 30.0 mapping) and platform domain.te already
# reach. None comes from our rules. init compiles with -N, as on June.
NEVERALLOW_NEW_OK = {"fs_bpf_cpustats_events", "fs_bpf_cpustats_x86_perf", "fs_bpf_wakeupsources", "fs_bpf_wattson",
                     "debugfs_30_0 (lnk_file", "(neverallow domain base_typeattr_N (dir (write create link"}
POLICY_FILES = ["/system/etc/selinux/plat_sepolicy.cil", "/system/etc/selinux/mapping/30.0.cil",
                "/system/etc/selinux/mapping/30.0.compat.cil", "/system/system_ext/etc/selinux/system_ext_sepolicy.cil",
                "/system/product/etc/selinux/product_sepolicy.cil"]
VENDOR_REQ = [("android.frameworks.schedulerservice", 1, 0, "ISchedulingPolicyService", "default"),
              ("android.frameworks.sensorservice", 1, 0, "ISensorManager", "default"),
              ("android.hidl.allocator", 1, 0, "IAllocator", "ashmem"), ("android.hidl.manager", 1, 0, "IServiceManager", "default"),
              ("android.hidl.memory", 1, 0, "IMapper", "ashmem"), ("android.hidl.token", 1, 0, "ITokenManager", "default"),
              ("android.system.wifi.keystore", 1, 0, "IKeystore", "default")]

lines, fails = [], []


def say(ok, text):
    lines.append(("- [x] " if ok else "- [ ] **FAIL** ") + text)
    print(("  [ok]  " if ok else "  [!!]  ") + text)
    if not ok:
        fails.append(text)


def dfs(img, cmd):
    return subprocess.run([DFS, "-R", cmd, img], capture_output=True, text=True, errors="replace").stdout


def dump(img, path, local):
    subprocess.run([DFS, "-R", f'dump "{path}" "{local}"', img], capture_output=True)
    return os.path.exists(local)


def walk(img, root):
    """{path: mode} of every entry under root"""
    out, todo = {}, [root]
    while todo:
        d = todo.pop()
        for l in dfs(img, f'ls -p "{d}"').splitlines():
            p = l.strip("/").split("/")
            if len(p) < 5 or p[4] in (".", ".."):
                continue
            full = d.rstrip("/") + "/" + p[4]
            out[full] = p[1]
            if p[1].startswith("04"):
                todo.append(full)
    return out


def fs_check(img):
    r = subprocess.run([E2FSCK, "-f", "-n", img], capture_output=True, text=True)
    say(r.returncode == 0, f"fs: e2fsck -f -n clean ({(r.stdout.strip().splitlines() or ['?'])[-1]})")


def policy_check(img, work):
    for tag, src in (("cand", img), ("june", JUNE)):
        d = f"{SELTEST}/gate-{tag}"
        os.makedirs(f"{d}/bin/bootstrap", exist_ok=True)
        for p in POLICY_FILES:
            dump(src, p, f"{d}/{os.path.basename(os.path.dirname(p)) if 'mapping' in p else ''}{os.path.basename(p)}")
        dump(src, "/system/bin/secilc", f"{d}/bin/secilc")
        dump(src, "/system/bin/bootstrap/linker64", f"{d}/bin/bootstrap/linker64")
        for l in ("libc.so", "libdl.so", "libm.so"):
            dump(src, f"/system/lib64/bootstrap/{l}", f"{d}/bin/bootstrap/{l}")
        os.chmod(f"{d}/bin/secilc", 0o755); os.chmod(f"{d}/bin/bootstrap/linker64", 0o755)
    script = r'''#!/bin/sh
cd /w || exit 99
for t in cand june; do
  d=gate-$t; S="env LD_LIBRARY_PATH=/w/$d/bin/bootstrap /w/$d/bin/bootstrap/linker64 /w/$d/bin/secilc"
  IN="$d/mapping30.0.compat.cil $d/system_ext_sepolicy.cil $d/product_sepolicy.cil /w/vendor/plat_pub_versioned.cil /w/vendor/vendor_sepolicy.cil"
  for c in 30 31; do
    $S $d/plat_sepolicy.cil -m -M true -G -N -c $c $d/mapping30.0.cil -o $d/c$c.bin -f /dev/null $IN > $d/c$c.log 2>&1; echo "$t c$c $?"
  done
  $S $d/plat_sepolicy.cil -m -M true -G -c 30 $d/mapping30.0.cil -o $d/nv.bin -f /dev/null $IN > $d/nv.log 2>&1; echo "$t nv $?"
done
'''
    open(f"{SELTEST}/gate.sh", "w").write(script)
    os.makedirs(f"{SELTEST}/vendor", exist_ok=True)
    for f in ("plat_pub_versioned.cil", "vendor_sepolicy.cil"):
        open(f"{SELTEST}/vendor/{f}", "wb").write(open(f"{VENDOR_CIL}/{f}", "rb").read())
    env = dict(os.environ, PATH="/opt/homebrew/bin:" + os.environ["PATH"])
    r = subprocess.run(["docker", "run", "--rm", "--platform", "linux/arm64", "-v", f"{SELTEST}:/w", "debian:bookworm-slim",
                        "sh", "/w/gate.sh"], capture_output=True, text=True, env=env)
    res = dict((" ".join(l.split()[:2]), l.split()[2]) for l in r.stdout.splitlines() if len(l.split()) == 3)
    for c in ("c30", "c31"):
        log = open(f"{SELTEST}/gate-cand/{c}.log").read().strip()
        say(res.get(f"cand {c}") == "0" and not [l for l in log.splitlines() if "linker" not in l],
            f"policy: candidate secilc compiles the split policy, {c} (exit {res.get('cand ' + c)})")
    norm = {}
    for tag in ("cand", "june"):
        log = open(f"{SELTEST}/gate-{tag}/nv.log").read().splitlines()
        norm[tag] = sorted(re.sub(r"base_typeattr_\d+", "base_typeattr_N", log[i + 1].strip())
                           for i, l in enumerate(log) if "neverallow check failed" in l and i + 1 < len(log))
    new = [r for r in set(norm["cand"]) - set(norm["june"]) if not any(k in r for k in NEVERALLOW_NEW_OK)]
    say(not new, f"policy: neverallow failures {len(norm['cand'])} (June {len(norm['june'])}); unexplained new ones: {len(new)}"
        + ("" if not new else ": " + "; ".join(new[:3])))
    perm = {}
    for tag in ("cand", "june"):
        txt = "".join(open(os.path.join(f"{SELTEST}/gate-{tag}", f), errors="replace").read() for f in os.listdir(f"{SELTEST}/gate-{tag}") if f.endswith(".cil"))
        txt += "".join(open(f"{SELTEST}/vendor/{f}", errors="replace").read() for f in os.listdir(f"{SELTEST}/vendor"))
        perm[tag] = sorted(set(re.findall(r"\(typepermissive (\w+)\)", txt)))
    say(perm["cand"] == perm["june"], f"policy: permissive domains {perm['cand']} (June {perm['june']})")


def vintf_check(img):
    names = ["compatibility_matrix.%s.xml" % v for v in ("5", "7", "8", "202404", "202504", "202604", "device")]
    diff = [n for n in names if dfs(img, f"cat /system/etc/vintf/{n}") != dfs(JUNE, f"cat /system/etc/vintf/{n}")]
    have = walk(img, "/system/etc/vintf")
    extra = [p for p in have if "compatibility_matrix" in p and os.path.basename(p) not in names]
    say(not diff and not extra, f"vintf: framework matrices byte-identical to June's (differ: {diff or 'none'}, extra: {extra or 'none'})")

    def provides(src):
        hals, sdk, ndk = set(), set(), set()
        for d in ("/system/etc/vintf", "/system/system_ext/etc/vintf", "/system/product/etc/vintf"):
            files = [d + "/manifest.xml"] + [p for p in walk(src, d + "/manifest") if p.endswith(".xml")] if "Inode" in dfs(src, f"stat {d}/manifest") else [d + "/manifest.xml"]
            for f in files:
                try:
                    r = ET.fromstring(dfs(src, f"cat {f}"))
                except Exception:
                    continue
                for h in r.iter("hal"):
                    n = h.findtext("name")
                    for fq in h.iter("fqname"):
                        m = re.match(r"@(\d+)\.(\d+)::(\w+)/(\S+)", fq.text.strip())
                        if m:
                            hals.add((n, int(m[1]), int(m[2]), m[3], m[4]))
                    for itf in h.iter("interface"):
                        for inst in itf.iter("instance"):
                            for v in h.iter("version"):
                                a, b = v.text.split(".")[:2]
                                hals.add((n, int(a), int(b), itf.findtext("name"), inst.text))
                sdk |= {v.text for s in r.iter("system-sdk") for v in s.iter("version")}
                ndk |= {v.text for s in r.iter("vendor-ndk") for v in s.iter("version")}
        cover = tuple(any(h[0] == n and h[1] == a and h[2] >= b and h[3] == i and h[4] == s for h in hals) for n, a, b, i, s in VENDOR_REQ)
        return cover, "30" in sdk, "30" in ndk
    c, j = provides(img), provides(JUNE)
    missing = [VENDOR_REQ[k][0] for k, ok in enumerate(c[0]) if not ok]
    say(c == j and c[1] and c[2], f"vintf: vendor matrix needs met as on June (both lack: {missing or 'none'}; system-sdk 30 {c[1]}, vendor-ndk 30 {c[2]})")


def apex_check(img, work):
    bad, names, n = [], {}, 0
    for d in ("/system/apex", "/system/system_ext/apex", "/system/product/apex"):
        for p, mode in walk(img, d).items():
            if not re.search(r"\.(c?apex)$", p):
                continue
            n += 1
            local = f"{work}/a"
            dump(img, p, local)
            z = zipfile.ZipFile(local)
            if "original_apex" in z.namelist():
                z = zipfile.ZipFile(io.BytesIO(z.read("original_apex")))
            head = z.open("apex_payload.img").read(2048)
            if head[1080:1082] != b"\x53\xef":
                bad.append(p)
            mf = z.read("apex_manifest.pb")
            name = mf[2:2 + mf[1]].decode(errors="replace")
            names.setdefault(name, []).append(p)
            if p.endswith("tethering.apex"):
                say(hashlib.sha256(open(local, "rb").read()).hexdigest().startswith(TETHER_SHA), f"apex: tethering is the pinned CP4A build {TETHER_SHA}")
    say(not bad, f"apex: all {n} payloads ext4 (not ext4: {bad or 'none'})")
    dup = {k: v for k, v in names.items() if len(v) > 1}
    say(not dup, f"apex: {len(names)} module names, none twice ({dup or 'none'})")


def package_check(img, work):
    pk, overlays, priv = {}, [], []
    tree = {}
    for root in ("/system/app", "/system/priv-app", "/system/system_ext/app", "/system/system_ext/priv-app", "/system/product/app",
                 "/system/product/priv-app", "/system/system_ext/overlay", "/system/product/overlay", "/system/overlay"):
        tree.update({p: m for p, m in walk(img, root).items() if p.endswith(".apk")})
    for p in sorted(tree):
        local = f"{work}/p.apk"
        dump(img, p, local)
        out = subprocess.run([AAPT2, "dump", "badging", local], capture_output=True, text=True, errors="replace").stdout
        m = re.search(r"package: name='([^']+)'", out)
        if not m:
            continue
        pk.setdefault(m[1], []).append(p)
        t = re.search(r"overlay: targetPackage='([^']+)'", out)
        if t:
            overlays.append((p, t[1]))
        if "/priv-app/" in p:
            priv.append((m[1], p))
    dup = {k: v for k, v in pk.items() if len(v) > 1}
    say(not dup, f"packages: {len(pk)} package names in {len(tree)} APKs, none twice ({dup or 'none'})")
    orphan = [(p, t) for p, t in overlays if t not in pk and t != "android"]
    say(not orphan, f"packages: {len(overlays)} overlays, every target installed (orphans: {orphan or 'none'})")
    perm = ""
    for d in ("/system/etc/permissions", "/system/system_ext/etc/permissions", "/system/product/etc/permissions"):
        for p in walk(img, d):
            if p.endswith(".xml"):
                perm += dfs(img, f"cat {p}")
    named = set(re.findall(r'<privapp-permissions\s+package="([^"]+)"', perm))
    gap = sorted({n for n, p in priv if n not in named})
    lines.append(f"- [i] privileged apps with no privapp-permissions entry (log mode, not fatal): {', '.join(gap) or 'none'}")
    print("  ..    privileged apps with no privapp-permissions entry: " + (", ".join(gap) or "none"))


def init_check(img):
    def missing_in(src):
        miss, total = set(), 0
        for d in ("/system/etc/init", "/system/system_ext/etc/init", "/system/product/etc/init"):
            for p in walk(src, d):
                if not p.endswith(".rc"):
                    continue
                for m in re.finditer(r"^service\s+(\S+)\s+(/system/\S+)", dfs(src, f"cat {p}"), re.M):
                    total += 1
                    if "Inode" not in dfs(src, f"stat {m[2]}"):
                        miss.add(f"{os.path.basename(p)}:{m[1]} -> {m[2]}")
        return miss, total
    (c, total), (j, _) = missing_in(img), missing_in(JUNE)
    # absent on June and on the unit as well: adbd runs from the adbd APEX (its own rc), traced_relay is a disabled
    # VM relay; only a binary missing here and NOT on June fails
    say(not (c - j), f"init: {total} services in /system rc files; binaries absent: {sorted(c) or 'none'} "
                     f"(the same on June: {sorted(c & j) or 'none'}; new: {sorted(c - j) or 'none'})")


def main(img, report=None):
    work = tempfile.mkdtemp(prefix="gate-")
    sha = hashlib.sha256()
    with open(img, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 24), b""):
            sha.update(chunk)
    print(f"CANDIDATE {img}\nSHA256    {sha.hexdigest()}")
    lines.append(f"Candidate `{os.path.relpath(img, BASE)}`, sha256 {sha.hexdigest()}; compared with the June M4 image.\n")
    fs_check(img)
    policy_check(img, work)
    vintf_check(img)
    apex_check(img, work)
    package_check(img, work)
    init_check(img)
    verdict = "GATE PASSED" if not fails else f"GATE FAILED ({len(fails)})"
    print("\n" + verdict)
    if report:
        os.makedirs(os.path.dirname(report), exist_ok=True)
        open(report, "w").write("# Milestone 5c offline gate (tools/gsi/gate_cp4a.py)\n\n" + "\n".join(lines) + f"\n\n**{verdict}**\n")
    return 0 if not fails else 1


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    sys.exit(main(*sys.argv[1:3]))
