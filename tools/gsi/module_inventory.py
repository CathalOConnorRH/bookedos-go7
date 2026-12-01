#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Milestone 7 (plan 8.1, 8.2): what Mainline modules the QPR2 candidate carries, read from the image itself.

For every .apex/.capex under /system/apex, /system/system_ext/apex and /system/product/apex of the candidate:
  module name and version (apex_manifest.pb inside the payload container), the APEX signing key (apex_pubkey),
  whether the file is byte-identical to Google's file in the OTA tree (untouched Google bytes), the outer APK
  signature (apksigner) and the inner payload's AVB key (avbtool info_image) against apex_pubkey;
then the same module on the unit today (the device baseline's apex.txt: version, factory or /data) and the key of the
June image's copy, so a change of signing key between June and QPR2 is visible (a staged update must carry the key
of the preinstalled copy, so a key change matters for the curated channel).

Tethering (plan 8.2): our project-built tethering must not carry Google's key. apexd only activates a staged or
/data APEX whose apex_pubkey equals the preinstalled one's, so Google's own tethering is refused by key on this image.
The proof here is the key comparison; the device-side negative test belongs to the cable session (M8).

    python3 -I tools/gsi/module_inventory.py [--report reports/a17-qpr2/m7/MODULES.md]
"""
import argparse, hashlib, io, json, os, re, subprocess, sys, tempfile, zipfile

BASE = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))   # the repository root
E2 = "/usr/local/opt/e2fsprogs/sbin"
CAND = f"{BASE}/downloads/gsi/m6/cp4a-2700.img"
JUNE = f"{BASE}/downloads/gsi/m6/m4-2700.img"
OTA = f"{BASE}/downloads/gsi/cp4a-261105-040-a1/tree"
STOCK_TETHER = f"{BASE}/downloads/gsi/m5/stock/com.google.android.tethering-cp4a.capex"
DEVICE_APEX = f"{BASE}/reports/a17-qpr2/baseline/20261111-1733/apex.txt"
AVBTOOL = f"{BASE}/downloads/tools/avbtool"
APKSIGNER = os.path.expanduser("~/Library/Android/sdk/build-tools/36.1.0/apksigner")
JBR = "/Applications/Android Studio.app/Contents/jbr/Contents/Home"
OURS = {"com.android.tethering": "ours (project-built, M5)", "com.android.vndk.v30": "ours (June VNDK 30 transplant)",
        "com.android.virt": "ours (QPR2's files, ext4, no-VM layout, tools/gsi/build-virt.py, 2026-11-12)"}
DIRS = ("/system/apex", "/system/system_ext/apex", "/system/product/apex")


def dfs(img, cmd):
    r = subprocess.run([f"{E2}/debugfs", "-R", cmd, img], capture_output=True, text=True)
    if r.returncode:
        sys.exit(f"!! debugfs failed on {img} ({cmd}): {r.stderr.strip()[-300:]}")
    return r.stdout, r.stderr


def listing(img, d):
    """the .apex/.capex files of folder d; a folder that does not exist is empty, any other read failure stops"""
    out_text, err = dfs(img, f'ls -p "{d}"')
    if "File not found by ext2_lookup" in err:
        return []
    if not out_text.strip() or "rror" in err:
        sys.exit(f"!! cannot list {d} in {img}: {err.strip()[-300:] or 'empty listing'}")
    out = []
    for line in out_text.splitlines():
        p = line.strip("/").split("/")
        if len(p) >= 5 and re.search(r"\.c?apex$", p[4]):
            out.append(f"{d}/{p[4]}")
    return out


def varint(b, i):
    v = s = 0
    while True:
        c = b[i]; i += 1; v |= (c & 0x7f) << s; s += 7
        if c < 0x80:
            return v, i


def manifest(mf):
    """name (field 1) and version (field 2) of apex_manifest.pb"""
    i, name, ver = 0, None, None
    while i < len(mf):
        key, i = varint(mf, i)
        f, t = key >> 3, key & 7
        if t == 0:
            v, i = varint(mf, i)
            if f == 2:
                ver = v
        elif t == 2:
            n, i = varint(mf, i)
            if f == 1:
                name = mf[i:i + n].decode()
            i += n
        elif t == 5:
            i += 4
        elif t == 1:
            i += 8
        else:
            break
    return name, ver


def inner(path):
    """(the APEX container as a ZipFile, its bytes) for an .apex or a .capex (original_apex inside)"""
    z = zipfile.ZipFile(path)
    if "original_apex" in z.namelist():
        data = z.read("original_apex")
        return zipfile.ZipFile(io.BytesIO(data)), data
    return z, open(path, "rb").read()


def avb_key_sha1(z, work):
    """SHA-1 of the public key that signed the payload's AVB hashtree footer (avbtool info_image)"""
    p = os.path.join(work, "payload.img")
    with open(p, "wb") as f:
        f.write(z.read("apex_payload.img"))
    r = subprocess.run([sys.executable, AVBTOOL, "info_image", "--image", p], capture_output=True, text=True)
    m = re.search(r"Public key \(sha1\):\s+([0-9a-f]+)", r.stdout)
    return m.group(1) if m else None


def apex_pubkey_sha1(z):
    return hashlib.sha1(z.read("apex_pubkey")).hexdigest()


def outer_sig(path):
    env = dict(os.environ, JAVA_HOME=JBR, PATH=f"{JBR}/bin:" + os.environ["PATH"])
    r = subprocess.run([APKSIGNER, "verify", "--print-certs", path], capture_output=True, text=True, env=env)
    m = re.search(r"Signer #1 certificate SHA-256 digest: ([0-9a-f]+)", r.stdout)
    return (r.returncode == 0, m.group(1)[:16] if m else None)


def describe(img, path, work):
    local = os.path.join(work, "m.apex")
    if os.path.exists(local):
        os.unlink(local)
    dfs(img, f'dump "{path}" "{local}"')
    if not os.path.exists(local) or os.path.getsize(local) == 0:
        sys.exit(f"!! could not read {path} from {img}")
    z, data = inner(local)
    name, ver = manifest(z.read("apex_manifest.pb"))
    ok, cert = outer_sig(local)
    return {"path": path, "name": name, "version": ver, "sha256": hashlib.sha256(open(local, "rb").read()).hexdigest(),
            "pubkey": apex_pubkey_sha1(z), "avb_key": avb_key_sha1(z, work), "outer_ok": ok, "cert": cert}


def device_modules():
    out = {}
    for m in re.finditer(r'<apex-info moduleName="([^"]+)" modulePath="([^"]+)" preinstalledModulePath="([^"]+)" '
                         r'versionCode="(\d+)"[^>]*isFactory="(\w+)" isActive="(\w+)"', open(DEVICE_APEX).read()):
        if m.group(6) == "true":
            out[m.group(1)] = {"version": int(m.group(4)), "factory": m.group(5) == "true", "path": m.group(2)}
    return out


def main(report):
    work = tempfile.mkdtemp(prefix="modinv-")
    cand = [describe(CAND, p, work) for d in DIRS for p in listing(CAND, d)]
    if not any(c["name"] == "com.android.tethering" for c in cand) or len(cand) < 30:
        sys.exit(f"!! the candidate lists only {len(cand)} modules (or no tethering): the image was not read in full")
    june = {x["name"]: x for x in (describe(JUNE, p, work) for d in DIRS for p in listing(JUNE, d))}
    dev = device_modules()
    rows, problems = [], []
    for c in sorted(cand, key=lambda x: x["name"]):
        rel = c["path"].replace("/system/system_ext/", "/system_ext/").replace("/system/product/", "/product/")
        ota = os.path.join(OTA, rel.lstrip("/").replace("system/apex", "system/system/apex", 1)) if rel.startswith("/system/") \
            else os.path.join(OTA, rel.lstrip("/").split("/", 1)[0], rel.lstrip("/"))
        if not os.path.exists(ota):
            ota = next((os.path.join(r, f) for r, _, fs in os.walk(OTA) for f in fs if f == os.path.basename(c["path"])), None)
        google = bool(ota) and hashlib.sha256(open(ota, "rb").read()).hexdigest() == c["sha256"]
        tether = c["name"] in OURS
        if not c["outer_ok"]:
            problems.append(f"{c['name']}: outer signature does not verify")
        if c["avb_key"] != c["pubkey"]:
            problems.append(f"{c['name']}: payload AVB key {c['avb_key']} is not apex_pubkey {c['pubkey']}")
        if not google and not tether:
            problems.append(f"{c['name']}: not byte-identical to the OTA's file")
        j, d = june.get(c["name"]), dev.get(c["name"])
        key_same = j and j["pubkey"] == c["pubkey"]
        rows.append((c["name"], c["path"], c["version"], OURS.get(c["name"]) if tether else ("Google, untouched" if google else "CHANGED"),
                     f'{c["pubkey"][:12]} / cert {c["cert"]}', d["version"] if d else "-", ("factory" if d["factory"] else "/data") if d else "-",
                     ("same" if key_same else "DIFFERENT") if j else "new"))
    # tethering key proof
    sz, _ = inner(STOCK_TETHER)
    stock_key = apex_pubkey_sha1(sz)
    ours = next(c for c in cand if c["name"] == "com.android.tethering")
    tether_ok = ours["pubkey"] != stock_key and ours["avb_key"] == ours["pubkey"]
    if not tether_ok:
        problems.append("tethering: our key equals Google's (or the payload is not signed by apex_pubkey)")
    lines = ["# QPR2 candidate: Mainline modules (milestone 7, plan 8.1/8.2)", "",
             f"Candidate {os.path.basename(CAND)}; device column = the unit's active module today (baseline "
             f"{os.path.basename(os.path.dirname(DEVICE_APEX))}); key column = apex_pubkey SHA-1; 'June key' = the June "
             "image's copy of the module has the same signing key (a staged update must match the preinstalled key).", "",
             "| Module | Path in candidate | Candidate version | Bytes | APEX key / outer cert | Unit today | Unit copy | June key |",
             "|---|---|---|---|---|---|---|---|"]
    lines += [f"| {r[0]} | {r[1]} | {r[2]} | {r[3]} | {r[4]} | {r[5]} | {r[6]} | {r[7]} |" for r in rows]
    gone = sorted(set(dev) - {c["name"] for c in cand})
    lines += ["", f"On the unit but not in the candidate: {', '.join(gone) or 'none'}",
              f"Unit modules running from /data (updated, not factory): {', '.join(sorted(k for k, v in dev.items() if not v['factory'])) or 'none'}",
              "", "## Tethering", "",
              f"- Ours (candidate): apex_pubkey {ours['pubkey']}, payload AVB key {ours['avb_key']}.",
              f"- Google's stock CP4A tethering: apex_pubkey {stock_key}.",
              f"- {'DIFFERENT keys: apexd refuses Google tethering as an update of ours (it requires the preinstalled key).' if tether_ok else 'PROBLEM: keys equal'}",
              "", "## Checks", ""]
    lines += [f"- {p}" for p in problems] or ["- every Google module is byte-identical to the OTA's file, its outer "
                                               "signature verifies and its payload is signed by its own apex_pubkey"]
    text = "\n".join(lines) + "\n"
    if report:
        os.makedirs(os.path.dirname(report), exist_ok=True)
        open(report, "w").write(text)
    print(text)
    return 0 if not problems else 1


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--report")
    sys.exit(main(ap.parse_args().report))
