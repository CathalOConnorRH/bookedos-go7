# Building BookedOS

BookedOS is assembled from a LineageOS 24 base image, our apps, our display engine and our resource overlays. The
build runs on macOS or Linux.

## Requirements

- JDK 21 (Android Studio's bundled JDK works) and the Android SDK build tools.
- Python 3.10 or newer.
- Docker, for the display engine (a static build in an Alpine container).
- About 40 GB free.

## Apps

Each app is a Gradle project under `apps/`:

```sh
cd apps/reader
./gradlew assembleRelease test
```

Shared UI code is in `libs/booked-ui`.

## Display engine

```sh
podman machine start                        # or docker; the client here is podman, docker is not installed
podman build -t bookedos-epd-builder -f builder.Dockerfile tools/epdbridge
cd tools/epdbridge/cleanbuild
podman run --rm -v "$PWD":/w -w /w bookedos-epd-builder \
    gcc -O3 -Wall -static-pie -I/usr/include/libdrm -o epdbridge.new epdbridge.c -lpthread
sh test/run.sh                              # 203 cases, exit 0 only when all pass
```

Build it as `epdbridge.new`: `.gitignore` ignores that name, and not `epdbridge`, so the plain name
leaves a 1.4 MB untracked binary in the tree. `gcc` is expected to be **quiet about errors and not
quiet otherwise** — the baseline on 2026-12-04 is 0 errors and 95 `-Wall` warnings (76 of them
`-Wmisleading-indentation`), none in the Color 7 profile block; diff against that rather than
expecting a clean build.

**`main` itself runs 4 red cases** as of the 2026-12-05 source snapshots (`BookedOS source snapshot`,
`3f2fc08`): the four `deep sleep` / `turn-off` cases call `sleep_deadline` with the interval in minutes
(`30`, `480`) while the daemon takes seconds, so `origin/main` measures **180 cases, 4 failed** on a
clean worktree. This branch is green because `8ffe34b` corrected those cases to seconds (1800, 28800);
the fix lives in the test, which is why a rebase over it re-breaks it if that commit is dropped. If
those 4 come back red after a sync, look for the minutes-vs-seconds arguments first. `sh test/run.sh` also runs inside this image (`podman run … sh test/run.sh`),
which is the run worth trusting: it compiles the same pure blocks with the musl gcc the product gets.
The Android NDK is **not** needed for the daemon; it was only ever wanted for `epdprobe.c`.

## Overlays

`tools/a17-overlay-build.sh <overlay>` builds one resource overlay from `overlays/`.

## The system image

`scripts/gsi/patch-aosp17.py` takes the LineageOS base image and the built parts, and writes the BookedOS system
image with a checklist of every step. Inputs it does not ship (the base image, the device's own firmware files) are
named by hash in the script and read from your machine; the build stops if one is missing or differs.

## Releases

`tools/release/bookedos_release.py` builds signed update bundles and update lists. See its `--help`.
