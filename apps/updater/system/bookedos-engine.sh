#!/system/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# BookedOS update engine launcher (docs/specs/UPDATES.md). init runs this as root in the su domain
# (bookedos-updater.rc); the engine itself is the Updates app's APK run through app_process, so it is one file to
# update and it is only ever read from /system.
#
#   bookedos-engine.sh boot       once the system is up: confirm or undo a waiting update, publish the status
#   bookedos-engine.sh watch      wait for the app's requests (a file moved into its requests folder) and handle them
#   bookedos-engine.sh status     publish the status
#
# inotifyd calls this script again as "<events> <folder> <file>" for every request that arrives, one at a time.
APK=/system/priv-app/BookedUpdater/BookedUpdater.apk
PKG=com.bookedos.updater
HOME_DIR=/data/user_de/0/$PKG
REQUESTS=$HOME_DIR/files/requests
DEV=/data/misc/bookedos/dev

engine() {
    CLASSPATH=$APK exec /system/bin/app_process /system/bin com.bookedos.updater.engine.EngineMain "$@"
}

case "$1" in
    boot)
        # A development device on a test channel only (both files are in the engine's own folder, which only root
        # writes): what the test asked to be put back at the next start, run once. tools/updates-test-channel.sh uses
        # it to give adb its root back after the tunnel to the Mac needed it gone.
        if [ -f "$DEV/channel.json" ] && [ -f "$DEV/after-boot.sh" ]; then
            sh "$DEV/after-boot.sh"
            rm -f "$DEV/after-boot.sh"
        fi
        engine boot ;;
    status)
        engine status ;;
    watch)
        # The app makes its own folders the first time it runs (at the first start after it is installed). Root
        # creates and changes nothing in the app's storage here, and a link standing in for a folder is never taken.
        n=0
        until [ -d "$REQUESTS" ] && [ ! -L "$HOME_DIR/files" ] && [ ! -L "$REQUESTS" ]; do
            n=$((n + 1))
            if [ "$n" -le 12 ]; then sleep 5; else sleep 600; fi
        done
        # anything left from before this start
        CLASSPATH=$APK /system/bin/app_process /system/bin com.bookedos.updater.engine.EngineMain requests
        # The first start after an install has no app folders when "boot" publishes, so the status (and the
        # installer's check code) never reached the app (2026-12-02, the first 4.3.1 install). Publish again now the
        # folders exist, and tell the app; it shows a code or result only once, so a repeat says nothing new.
        CLASSPATH=$APK /system/bin/app_process /system/bin com.bookedos.updater.engine.EngineMain status
        /system/bin/cmd activity broadcast --user 0 -n $PKG/.EngineReceiver -a $PKG.ENGINE_STATUS >/dev/null 2>&1
        # "m" and "y" are a file moved out and a file moved in; the app only ever moves requests in
        exec /system/bin/inotifyd "$0" "$REQUESTS:my" ;;
    *)
        # called by inotifyd: $1 is the event letters, $2 the folder, $3 the file
        if [ "$2" = "$REQUESTS" ]; then engine requests; fi ;;
esac
