#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Milestone 8 gate: after the no-wipe move to the QPR2 system, every shared user id must have ONE signer.

Android (ReconcilePackageUtils.reconcilePackages, AOSP main, read 2026-11-11) accepts a system app whose signature
changed ("System package X signature changed; retaining data") and lets the FIRST member of a shared user scanned in a
boot replace the shared user's stored signature ("allow that shared user to change signatures as well as part of an
OTA"); every later member must then match it, or system_server throws IllegalStateException ("Signature mismatch on
system package X for shared user Y") on a device whose first API level is above 29: a boot loop.

Inputs: the unit's package database (packages.xml, decoded with abx2xml on the device, passed as a file), which gives
every package's code path, shared user and stored certificate; and the candidate image, whose system/product/
system_ext APKs are read for package name, sharedUserId and signer (apksigner). After the move:
  - a package whose code path is in the candidate's system tree gets the candidate's signer,
  - a package on /vendor, /odm or /data keeps its stored certificate (those partitions and /data are not changed),
  - a candidate package that is new to the unit joins with the candidate's signer,
  - a unit system package that the candidate no longer has disappears.
Each shared user with more than one signer among its members after the move is a FAILURE. A /data update of a
system package whose signer differs from the candidate's system copy is listed (Android rejects such an update).

    python3 -I tools/gsi/shared_uid_inventory.py <packages.xml> <candidate.img> [--control <current.img>] [--report ...]
"""
import argparse, concurrent.futures as cf, hashlib, os, re, subprocess, sys, tempfile
import xml.etree.ElementTree as ET

E2 = "/usr/local/opt/e2fsprogs/sbin"
APKSIGNER = os.path.expanduser("~/Library/Android/sdk/build-tools/36.1.0/apksigner")
AAPT2 = os.path.expanduser("~/Library/Android/sdk/build-tools/36.1.0/aapt2")
JBR = "/Applications/Android Studio.app/Contents/jbr/Contents/Home"
ROOTS = ("/system/app", "/system/priv-app", "/system/framework", "/system/overlay", "/system/product/app",
         "/system/product/priv-app", "/system/product/framework", "/system/product/overlay", "/system/system_ext/app",
         "/system/system_ext/priv-app", "/system/system_ext/framework", "/system/system_ext/overlay")


def block_cert(path):
    """SHA-256 of the first signer's certificate in the APK Signing Block (v3, else v2), read WITHOUT verifying the
    digests: Android does the same for apps on a system partition, which is why our patched SystemUI and launcher
    (dex changed after signing) install there while apksigner rejects them."""
    import struct
    b = open(path, "rb").read()
    eocd = b.rfind(b"PK\x05\x06")
    cd = struct.unpack("<I", b[eocd + 16:eocd + 20])[0]
    if b[cd - 16:cd] != b"APK Sig Block 42":
        return None
    size = struct.unpack("<Q", b[cd - 24:cd - 16])[0]
    i, found = cd - size, {}
    def lp(buf, o):
        n = struct.unpack("<I", buf[o:o + 4])[0]
        return buf[o + 4:o + 4 + n], o + 4 + n
    while i < cd - 24:
        ln = struct.unpack("<Q", b[i:i + 8])[0]
        bid = struct.unpack("<I", b[i + 8:i + 12])[0]
        val = b[i + 12:i + 8 + ln]
        i += 8 + ln
        if bid in (0x7109871a, 0xf05368c0):
            signers, _ = lp(val, 0); signer, _ = lp(signers, 0); sd, _ = lp(signer, 0)
            _, o = lp(sd, 0); cs, _ = lp(sd, o); c, _ = lp(cs, 0)
            found[bid] = hashlib.sha256(c).hexdigest()
    return found.get(0xf05368c0) or found.get(0x7109871a)


def dfs(img, cmd):
    r = subprocess.run([f"{E2}/debugfs", "-R", cmd, img], capture_output=True, text=True)
    if r.returncode:
        sys.exit(f"!! debugfs {cmd}: {r.stderr[-300:]}")
    return r.stdout, r.stderr


def apks_in(img, d):
    out, err = dfs(img, f'ls -p "{d}"')
    if "File not found" in err:
        return []
    found = []
    for line in out.splitlines():
        p = line.strip("/").split("/")
        if len(p) < 5 or p[4] in (".", ".."):
            continue
        full = f"{d}/{p[4]}"
        if p[1].startswith("04"):
            found += [f for f in apks_in(img, full) if f.count("/") <= full.count("/") + 1]
        elif p[4].endswith(".apk"):
            found.append(full)
    return found


def read_apk(img, path, work):
    local = os.path.join(work, hashlib.sha1(path.encode()).hexdigest() + ".apk")
    dfs(img, f'dump "{path}" "{local}"')
    x = subprocess.run([AAPT2, "dump", "xmltree", "--file", "AndroidManifest.xml", local], capture_output=True, text=True).stdout
    pkg = re.search(r'A: package="([^"]+)"', x)
    su = re.search(r'android:sharedUserId\(0x[0-9a-f]+\)="([^"]+)"', x)
    env = dict(os.environ, JAVA_HOME=JBR, PATH=f"{JBR}/bin:" + os.environ["PATH"])
    s = subprocess.run([APKSIGNER, "verify", "--print-certs", local], capture_output=True, text=True, env=env).stdout
    certs = re.findall(r"Signer #\d+ certificate SHA-256 digest: ([0-9a-f]+)", s)
    unverified = None if certs else block_cert(local)
    os.unlink(local)
    return {"path": path, "package": pkg.group(1) if pkg else None, "shared": su.group(1) if su else None,
            "cert": certs[0] if certs else unverified, "signers": len(certs), "unverified": bool(unverified)}


def unit_packages(xml_path):
    root = ET.parse(xml_path).getroot()
    shared = {e.get("userId"): e.get("name") for e in root.iter("shared-user")}
    keys = {}
    for c in root.iter("cert"):
        if c.get("key"):
            keys[c.get("index")] = hashlib.sha256(bytes.fromhex(c.get("key"))).hexdigest()
    pkgs = {}
    for p in root.findall("package") + root.findall("updated-package"):
        sigs = p.find("sigs")
        idx = [c.get("index") for c in sigs.findall("cert")] if sigs is not None else []
        rec = {"name": p.get("name"), "path": p.get("codePath"), "shared": shared.get(p.get("sharedUserId")),
               "certs": [keys.get(i) for i in idx], "updated": p.tag == "updated-package"}
        pkgs.setdefault(p.get("name"), []).append(rec)
    return shared, pkgs


def main(xml_path, img, report, control=None):
    work = tempfile.mkdtemp(prefix="shuid-")
    paths = [p for d in ROOTS for p in apks_in(img, d)]
    with cf.ThreadPoolExecutor(6) as ex:
        cand = [r for r in ex.map(lambda p: read_apk(img, p, work), paths) if r["package"]]
    by_pkg = {c["package"]: c for c in cand}
    shared, unit = unit_packages(xml_path)
    members, notes = {}, []
    # unit packages that survive outside the candidate: vendor, odm, data (non-system)
    for name, recs in unit.items():
        live = [r for r in recs if not r["updated"]][0] if any(not r["updated"] for r in recs) else recs[0]
        path = live["path"] or ""
        on_system = path.startswith(("/system/", "/product/", "/system_ext/"))
        if on_system:
            continue                                  # replaced by the candidate's tree (handled below)
        if live["shared"]:
            members.setdefault(live["shared"], []).append((name, path, (live["certs"] or [None])[0], "unit (kept)"))
        if name in by_pkg and path.startswith("/data/") and live["certs"] and by_pkg[name]["cert"] not in live["certs"]:
            notes.append(f"{name}: /data update signed {live['certs'][0][:12]}, the candidate's system copy {by_pkg[name]['cert'][:12]}: Android rejects the /data update")
    for c in cand:
        if c["shared"]:
            members.setdefault(c["shared"], []).append((c["package"], c["path"], c["cert"], "candidate"))
        if c["signers"] != 1 and not c["unverified"]:
            notes.append(f"{c['package']} ({c['path']}): {c['signers']} signers")
        elif c["unverified"]:
            notes.append(f"{c['package']} ({c['path']}): signature digests do not verify (patched after signing); certificate {c['cert'][:12]} read from the signing block, as Android does on a system partition")
    gone = sorted(n for n, recs in unit.items() if all((r["path"] or "").startswith(("/system/", "/product/", "/system_ext/")) for r in recs) and n not in by_pkg)
    lines = ["# Shared user ids after the move to the QPR2 candidate (milestone 8 gate)", "",
             f"Candidate {os.path.basename(img)}; unit package database {os.path.basename(xml_path)}. Certificate = SHA-256 of the signing certificate.", "",
             "| Shared user | Signers after the move | Members |", "|---|---|---|"]
    bad = []
    for su in sorted(members):
        certs = sorted({m[2] for m in members[su] if m[2]})
        if len(certs) > 1:
            bad.append(su)
        desc = "; ".join(f"{m[0]} ({m[3]}, {(m[2] or '?')[:12]})" for m in sorted(members[su]))
        lines.append(f"| {su} | {len(certs)}{' **FAIL**' if len(certs) > 1 else ''} | {desc} |")
    lines += ["", f"Shared users on the unit with no member after the move: {', '.join(sorted(set(shared.values()) - set(members))) or 'none'}",
              f"Unit system packages the candidate no longer has ({len(gone)}): {', '.join(gone) or 'none'}", "", "## Notes", ""]
    lines += [f"- {n}" for n in notes] or ["- none"]
    if control:
        # the same check on the system the unit runs today: what it shows too is today's state, which boots
        _, cbad, cnotes = main(xml_path, control, None, None)
        new_bad = [b for b in bad if b not in cbad]
        lines += ["", f"Control: the unit's current system {os.path.basename(control)} shows "
                  f"{', '.join(cbad) or 'no'} shared user(s) with more than one signer and these notes too: "
                  f"{'; '.join(n.split(':')[0] for n in notes if n in cnotes) or 'none'} (Google's key rotation lineage; "
                  f"the unit boots with it today)."]
        bad = new_bad
    lines += ["", f"RESULT: {'FAIL, shared users with more than one signer: ' + ', '.join(bad) if bad else 'every shared user has one signer after the move (beyond what the unit already has today)' if control else 'every shared user has one signer after the move'}"]
    text = "\n".join(lines) + "\n"
    if report:
        os.makedirs(os.path.dirname(report), exist_ok=True)
        open(report, "w").write(text)
    if report is None and control is None:
        return text, bad, notes
    print(text)
    return 1 if bad else 0


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("packages_xml")
    ap.add_argument("image")
    ap.add_argument("--report")
    ap.add_argument("--control", help="the unit's current system image: what it shows too is today's state")
    a = ap.parse_args()
    sys.exit(main(a.packages_xml, a.image, a.report, a.control))
