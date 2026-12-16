#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Keep or drop every file of LineageOS's product and system_ext (milestone 2, docs/LINEAGE-BASE-PROGRESS.md).

The no-Google BookedOS ships LineageOS's own build of Android. LineageOS's Pixel Tablet build also carries Pixel hardware
support and Google files taken from the stock firmware (proprietary, not in its published build-manifest.xml); none of it
is ours to pass on and none of it is useful on the Go 7. This tool walks the unpacked tree and decides each file by the
first matching rule:

  DROP   proprietary Google/Pixel files, and Pixel Tablet (tangorpro, gs201) device specifics
  SWAP   LineageOS parts BookedOS replaces with its own (clock, updater)
  KEEP   everything else: open-source Android and LineageOS

Files no rule decides are KEEP but listed as REVIEW in the report. Writes reports/lineage-base/allowlist.tsv (partition,
path, decision, reason) and reports/lineage-base/ALLOWLIST.md (the summary). Reads only.

  python3 -I tools/gsi/lineage_allowlist.py
"""
import argparse
import collections
import os
import re

BASE = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = f"{BASE}/downloads/gsi/lineage-24-tangorpro-20261209/source"
OUT = f"{BASE}/reports/lineage-base"

PIXEL_PRIV = (r"CastAuthPrebuilt|DeviceIntelligenceNetworkPrebuilt\w*|DevicePersonalizationAiAi\w*|DockManagerPrebuilt|"
              r"HomegraphPrebuilt|HotwordEnrollment\w*|PixelCameraServices|SmartDisplayPrebuilt|UsoniaPrebuilt|"
              r"AndroidMediaShell|NowPlayingPrebuilt")
PIXEL_EXT = r"GoogleParts|grilservice|UwbVendorService|ConnectivityThermalPowerManager|HbmSVManager|Iwlan|DockSetup|PersistentBackgroundCameraServices"
DEVICE = r"[Tt]angorpro|[Tt]angotron|Scone|Gs201|gs201|Titan|tangorpro"

# (partition or *, regex on the path inside it, decision, reason). First match wins.
RULES = [
    ("*", rf"^(priv-app|app)/({PIXEL_PRIV})(/|$)", "DROP", "Pixel/Google prebuilt app (proprietary, from stock firmware)"),
    ("system_ext", rf"^(priv-app|app)/({PIXEL_EXT})(/|$)", "DROP", "Pixel hardware support app (Pixel radio, UWB, camera, thermal, dock)"),
    ("system_ext", r"^framework/(com\.google\.|google-ril|com\.android\.hotwordenrollment)", "DROP", "Pixel/Google framework library (camera, radio, hotword)"),
    ("system_ext", r"^framework/oat/[^/]+/(com\.google\.|google-ril|com\.android\.hotwordenrollment)", "DROP", "compiled copy of a dropped Pixel library"),
    ("product", r"^framework/(libhwinfo\.jar|oat/[^/]+/libhwinfo\.)", "DROP", "Pixel hardware-info library"),
    ("system_ext", r"^(bin/gs_watchdogd|etc/init/init\.gs_watchdogd\.rc|etc/init/vendor\.google\.)", "DROP", "Pixel (gs201) watchdog and Edge TPU service"),
    ("*", r"^etc/permissions/(com\.google\.|androidx\.camera\.extensions\.impl|privapp-permissions-google)", "DROP", "permissions for dropped Google/Pixel parts"),
    ("*", r"^etc/sysconfig/(pixel_|google|nexus\.xml|nowplaying|allowlist_com\.google|GoogleCamera|kids_home|communal\.xml|google-nest)", "DROP", "Pixel/Google system config"),
    ("*", rf"^overlay/.*(Pixel|Google|{DEVICE}|EuiccSupportPixel|Sfps|Biometric|__lineage_tangorpro__)", "DROP", "Pixel Tablet device overlay (our own overlays set the Go 7's values)"),
    ("system_ext", r"(edgetpu|com\.google\.pixel\.camera|public\.libraries-google\.txt|grilservice|google-ril\.xml|iwlan)", "DROP", "Pixel hardware support (Edge TPU, Pixel camera services, Pixel radio, Wi-Fi calling)"),
    ("*", r"^overlay/FontGoogleSansFlex", "KEEP", "Google Sans Flex font overlay (open font in LineageOS's manifest)"),
    ("*", r"^(app|priv-app)/(DeskClock)(/|$)", "SWAP", "BookedClock replaces it"),
    ("system_ext", r"^(priv-app/Updater(/|$)|etc/init/init\.lineage-updater\.rc)", "SWAP", "BookedUpdater replaces LineageOS's updater"),
    ("system_ext", r"^priv-app/QuickAccessWallet(/|$)", "DROP", "payments wallet panel; no use without Google Wallet"),
    ("*", r"^etc/sysconfig/.*deskclock", "SWAP", "config of the replaced clock"),
    ("*", r"^(app|priv-app|overlay|framework|lib64|lib|bin|etc|fonts|media|usr|apex|product_fake_packages|lost\+found)(/|$)", "KEEP", "open-source Android or LineageOS"),
]


def decide(part, rel):
    for p, rx, d, why in RULES:
        if p in ("*", part) and re.search(rx, rel):
            return d, why, rx.startswith("^(app|priv-app|overlay|framework|lib64")
    return "KEEP", "no rule", True


def main(source, output):
    os.makedirs(output, exist_ok=True)
    rows, review = [], []
    import importlib.util
    spec = importlib.util.spec_from_file_location("asm", f"{BASE}/tools/gsi/assemble_lineage.py")
    asm = importlib.util.module_from_spec(spec); spec.loader.exec_module(asm)
    for part in ("product", "system_ext"):
        # listed inside the image itself (debugfs): the Mac's case-insensitive disk would merge names such as terminfo/E and e
        tree = asm.walk(f"{source}/{part}.img", "/")
        for path, (kind, _m, _u, _g) in sorted(tree.items()):
            if kind == "d":
                continue
            rel = path.lstrip("/")
            if rel.startswith("lost+found"):
                continue
            if True:
                d, why, generic = decide(part, rel)
                rows.append((part, rel, d, why))
                if d == "KEEP" and generic and re.search(r"google|pixel|nest|tangor|gs201", rel, re.I) and "GoogleSansFlex" not in rel and "google-sans" not in rel.lower():
                    review.append((part, rel))
    with open(f"{output}/allowlist.tsv", "w") as t:
        t.write("partition\tpath\tdecision\treason\n")
        for r in rows:
            t.write("\t".join(r) + "\n")
    count = collections.Counter((r[0], r[2]) for r in rows)
    by_reason = collections.Counter((r[2], r[3]) for r in rows)
    apps = sorted({(r[0], "/".join(r[1].split("/")[:2]), r[2]) for r in rows if r[1].startswith(("app/", "priv-app/")) and r[2] != "KEEP"})
    with open(f"{output}/ALLOWLIST.md", "w") as m:
        m.write("# LineageOS product and system_ext: keep or drop (generated by tools/gsi/lineage_allowlist.py)\n\n")
        m.write("| Partition | KEEP | DROP | SWAP |\n|---|---|---|---|\n")
        for part in ("product", "system_ext"):
            m.write(f"| {part} | {count[(part,'KEEP')]} | {count[(part,'DROP')]} | {count[(part,'SWAP')]} |\n")
        m.write("\n## Apps dropped or swapped\n\n")
        for part, a, d in apps:
            m.write(f"- {d} {part}/{a}\n")
        m.write("\n## By reason\n\n")
        for (d, why), n in sorted(by_reason.items()):
            m.write(f"- {d}: {why} ({n} files)\n")
        m.write(f"\n## REVIEW: kept files whose names mention Google or Pixel ({len(review)})\n\n")
        for part, rel in review:
            m.write(f"- {part}/{rel}\n")
    print(f"{len(rows)} files; review {len(review)}; " + ", ".join(f"{p} {d} {n}" for (p, d), n in sorted(count.items())))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", default=SRC)
    parser.add_argument("--output", default=OUT)
    args = parser.parse_args()
    main(args.source, args.output)
