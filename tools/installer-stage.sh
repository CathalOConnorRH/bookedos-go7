#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Stage the BookedOS installer's payload from this repo: the device loader, the udev rule, and the
# BookedOS image set that downloads/gsi/flash holds, with a manifest that names files, not paths.
#
#   sh tools/installer-stage.sh "BookedOS a17-20260927-1113 (Android 17)"
#
# The one argument is the build number the image carries (ro.build.display.id, from the patch log); the installer
# shows it when it verifies the image.
#
# The images are gzip-compressed (level 6, about half the size) into payload/bookedos-image, each
# archive checked to decompress back to the image, so the installer folder can be zipped and handed out as it is.
cd "$(dirname "$0")/.." || exit 1
I=bookedos-installer
FL=downloads/gsi/flash
say() { echo "== $*"; }
mkdir -p $I/payload/bookedos-image $I/backups $I/logs
cp downloads/go7_loader.bin $I/payload/go7_loader.bin
cp downloads/edl/Drivers/51-edl.rules $I/payload/51-edl.rules 2>/dev/null
[ "$(shasum -a 256 $I/payload/go7_loader.bin | cut -c1-64)" = "1eadbcd4c5e64d7f7ae6b13f51f548148d53c7163fe960e50840e03daa742e73" ] || { echo "!! loader sha mismatch"; exit 1; }
say "loader staged"
[ -f $FL/manifest.json ] || { echo "!! no flash set in $FL (run build-super.py first)"; exit 1; }
DISPLAY="${1:-BookedOS (built $(python3 -c "import json;print(json.load(open('$FL/manifest.json'))['built'])"))}"
python3 - "$FL" "$I/payload/bookedos-image" "$DISPLAY" <<'EOF'
import json, os, shutil, sys, hashlib
fl, out, display = sys.argv[1], sys.argv[2], sys.argv[3]
m = json.load(open(os.path.join(fl, "manifest.json")))
new = {"built": m.get("built"), "display": display, "system_sha256": m.get("gsi_sha256"), "images": {}}
sys.path.insert(0, os.path.join(os.path.dirname(out), ".."))
import bookedos as B
for name, e in m["images"].items():
    src = e["file"]; gzname = os.path.basename(src) + ".gz"; dst = os.path.join(out, gzname)
    for stale in (os.path.join(out, os.path.basename(src)), dst):
        if os.path.exists(stale): os.unlink(stale)
    raw_sha = B.gzip_file(B.Path(src), B.Path(dst), B.GZ_LEVEL_IMAGE)
    assert raw_sha == e["sha256"], f"{name}: the source image differs from the manifest"
    assert B.gz_content_sha(B.Path(dst)) == raw_sha, f"{name}: the archive does not decompress to the image"
    new["images"][name] = {"gz_file": gzname, "size": e["size"], "sha256": e["sha256"],
                           "gz_size": os.path.getsize(dst), "gz_sha256": B.sha256_file(B.Path(dst))}
    print(f"   {name:10s} {gzname:25s} raw {e['size']:>14,} -> {os.path.getsize(dst):>13,}  {e['sha256'][:16]}")
json.dump(new, open(os.path.join(out, "manifest.json"), "w"), indent=2)
print("   manifest written:", new["display"])
EOF
say "image staged; installer folder: $(du -sh $I | cut -f1)"
