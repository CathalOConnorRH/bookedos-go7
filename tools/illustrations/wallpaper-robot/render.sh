#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# The built-in home wallpaper (2026-12-02): the BookedOS robot (branding/logo-512.png) traced into outlines and drawn as a
# light grey 3D wireframe on white, 1680x1680 (the wallpaper's square; the robot in the middle of the screen (the app list covers the wallpaper), inside the
# middle 1264 rows and columns so both orientations show all of it). Headless Chrome draws it (render.html); the logo is
# embedded because a canvas cannot read a file:// image.
#   sh tools/illustrations/wallpaper-robot/render.sh <out.png>          the still picture
#   sh tools/illustrations/wallpaper-robot/render.sh <out.json> model    the wireframe the live wallpaper turns (res/raw/robot_wire.json)
#   sh tools/illustrations/wallpaper-robot/render.sh <out.png> dark      the Dark theme picture: the same robot in mid greys on black,
#                                                                        lines a little wider (the inverted light one was too faint)
# The shipped pictures: apps/epdsettings/app/src/main/res/raw/wallpaper.png and wallpaper_dark.png
set -e
HERE=$(cd "$(dirname "$0")" && pwd); ROOT=$(cd "$HERE/../../.." && pwd); T=$(mktemp -d)
Q="yaw=-26&pitch=14&depth=124&head=640&cy=860&rib=28&lwf=5&lwb=2.5"
case "$2" in model) Q="$Q&model=1";; dark) Q="yaw=-26&pitch=14&depth=124&head=640&cy=860&rib=28&lwf=6&lwb=3&bg=%23000&front=%23999999&back=%23666666";; esac
sed "s#P.get(\"logo\")||\"../../../branding/logo-512.png\"#\"data:image/png;base64,$(base64 -i "$ROOT/branding/logo-512.png")\"#" "$HERE/render.html" > "$T/r.html"
"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" --headless --disable-gpu --user-data-dir="$T/prof" \
  --virtual-time-budget=8000 --dump-dom "file://$T/r.html?$Q" 2>/dev/null \
 | python3 -c "import sys,re,base64,html; t=sys.stdin.read(); m=re.search(r'<pre id=.out.>MODEL(.*?)ENDMODEL',t,re.S)
if m: open(sys.argv[1],'w').write(html.unescape(m.group(1)))
else: m=re.search(r'data:image/png;base64,([A-Za-z0-9+/=]+)',t); open(sys.argv[1],'wb').write(base64.b64decode(m.group(1)))" "$1"
rm -rf "$T"; echo "$1"
