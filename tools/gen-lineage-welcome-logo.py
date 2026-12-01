#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""The welcome picture of LineageOS's setup app (raw/lottie_welcome, the teal LineageOS logo) as the BookedOS wordmark, for
the no-Google build (2026-11-15: "it needs to say Welcome to BookedOS and our color and style treatments").

The wordmark is cut from our own boot animation (downloads/bootanim/bookedos-blink-bootanimation.zip, the owner's loading.gif):
eyes open, half closed, closed, so it blinks as it does while the device starts. Each frame becomes a PNG in the ink's
colour with the paper made transparent (black for light theme, white for Dark theme), embedded in a Lottie file the setup
app plays as before. Writes overlays/booxos-lineage-setupwizard/res/raw/lottie_welcome.json and raw-night/.
The finish screen's logo (drawable/logo, LineageOS's logo as a vector) becomes the open-eyed wordmark as a PNG on a
transparent margin of half its size each way, so the screen's fit-to-width picture shows it at about 1:1:
drawable-nodpi/booxos_wordmark.png and drawable-night-nodpi/.

    python3 -I tools/gen-lineage-welcome-logo.py
"""
import base64, json, os, subprocess, tempfile, zipfile

BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ZIP = f"{BASE}/downloads/bootanim/bookedos-blink-bootanimation.zip"
OUT = f"{BASE}/overlays/booxos-lineage-setupwizard/res"
CROP = (672, 128, 296, 672)          # w, h, x, y: the wordmark's ink (309-955 x 683-789) plus a 12 px margin
FRAMES = {"open": "frame_00004.png", "half": "frame_00013.png", "shut": "frame_00014.png"}
FPS, END = 10, 30                    # the boot animation's 10 fps; one blink every 3 s
SEQ = [("open", 0, 12), ("half", 12, 13), ("shut", 13, 15), ("half", 15, 16), ("open", 16, END)]
W, H = 1024, 520                     # the setup app's own picture is 512 x 260: same shape, the wordmark at about 1:1


def png(frame, ink, work):
    src = os.path.join(work, frame); dst = os.path.join(work, f"{ink}-{frame}")
    w, h, x, y = CROP
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", src, "-vf",
                    f"crop={w}:{h}:{x}:{y},format=rgba,geq=r='{ink}':g='{ink}':b='{ink}':a='clip((250-g(X\\,Y))*255/220\\,0\\,255)'",
                    "-frames:v", "1", dst], check=True)
    return base64.b64encode(open(dst, "rb").read()).decode()


def lottie(ink, work):
    w, h = CROP[:2]
    assets = [{"id": k, "w": w, "h": h, "u": "", "p": "data:image/png;base64," + png(f, ink, work), "e": 1}
              for k, f in FRAMES.items()]
    layers = [{"ddd": 0, "ind": i + 1, "ty": 2, "nm": k, "refId": k, "sr": 1, "ao": 0, "bm": 0, "st": 0, "ip": a, "op": b,
               "ks": {"o": {"a": 0, "k": 100}, "r": {"a": 0, "k": 0}, "p": {"a": 0, "k": [W / 2, H / 2, 0]},
                      "a": {"a": 0, "k": [w / 2, h / 2, 0]}, "s": {"a": 0, "k": [100, 100, 100]}}}
              for i, (k, a, b) in enumerate(SEQ)]
    return {"v": "5.7.0", "fr": FPS, "ip": 0, "op": END, "w": W, "h": H, "nm": "bookedos_welcome", "ddd": 0,
            "assets": assets, "layers": layers}


def main():
    work = tempfile.mkdtemp(prefix="welcome-")
    with zipfile.ZipFile(ZIP) as z:
        for f in FRAMES.values():
            open(os.path.join(work, f), "wb").write(z.read(f"part0/{f}"))
    w, h, x, y = CROP
    for folder, ink in (("drawable-nodpi", 0), ("drawable-night-nodpi", 255)):
        os.makedirs(f"{OUT}/{folder}", exist_ok=True)
        dst = f"{OUT}/{folder}/booxos_wordmark.png"
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", os.path.join(work, FRAMES["open"]), "-vf",
                        f"crop={w}:{h}:{x}:{y},format=rgba,geq=r='{ink}':g='{ink}':b='{ink}':a='clip((250-g(X\\,Y))*255/220\\,0\\,255)',"
                        f"pad={2 * w}:{2 * h}:{w // 2}:{h // 2}:color=black@0", "-frames:v", "1", dst], check=True)
        print(dst)
    for folder, ink in (("raw", 0), ("raw-night", 255)):
        os.makedirs(f"{OUT}/{folder}", exist_ok=True)
        with open(f"{OUT}/{folder}/lottie_welcome.json", "w") as fh:
            json.dump(lottie(ink, work), fh, separators=(",", ":"))
        print(f"{OUT}/{folder}/lottie_welcome.json")


if __name__ == "__main__":
    main()
