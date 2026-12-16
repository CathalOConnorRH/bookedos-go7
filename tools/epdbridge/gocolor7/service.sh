#!/system/bin/sh
# BookedOS e-ink bridge, started at boot by Magisk. Magisk runs this as root in the magisk SELinux
# domain, which is the context measured reaching /dev/ebc on this unit with no avc denial - so no
# sepolicy.rule and no boot-image patch are needed, and `--remove` undoes everything.
#
#   OFF, no root needed:  adb shell touch /data/local/tmp/epdbridge.off
#   (then kill it, or reboot: this script and supervise.sh both check for it before starting)
#
# The binary lives outside the module folder so a module reinstall cannot leave a stale copy
# running; install.sh compares its sha256 against the one this repo built.

MODDIR=${0%/*}
BIN=/data/adb/gocolor7-epdbridge/epdbridge.c7
LOG=/data/local/tmp/epdbridge.log
OFF=/data/local/tmp/epdbridge.off

log() { echo "$(date -u '+%m-%d %H:%M:%S') service: $*" >>"$LOG"; }

[ -f "$OFF" ] && { log "off switch present, not starting"; exit 0; }
[ -x "$BIN" ] || { log "no binary at $BIN"; exit 0; }

# Wait for the system to be up. The daemon reads settings values and opens the input devices at
# startup, so coming up before the UI means coming up half-configured. Bounded at 180 s: if the
# boot never completes, this is not the thing that should be holding the line.
i=0
while [ "$i" -lt 90 ]; do
    [ "$(getprop sys.boot_completed)" = "1" ] && break
    sleep 2; i=$((i + 1))
done
[ "$i" -ge 90 ] && { log "boot_completed never came; giving up"; exit 0; }
sleep 5   # the input nodes and the settings provider settle just after the flag

# One daemon, ever. If something is already running (a manual start, or a module reload) do not
# add a second one to the same panel and the same input devices.
if pgrep -x epdbridge.c7 >/dev/null; then
    log "already running: $(pgrep -x epdbridge.c7 | tr '\n' ' ')"
else
    log "starting: $BIN --device gocolor7"
    setsid "$BIN" --device gocolor7 >>"$LOG" 2>&1 &
    sleep 3
    pgrep -x epdbridge.c7 >/dev/null || log "start did not take; the supervisor gets another pass"
fi

# Hand the lifetime over to the supervisor, detached, so this script returns and Magisk's service
# phase finishes. setsid: it must not die with the process group this script is running in.
if [ -f "$OFF" ]; then
    log "off switch appeared during boot, not supervising"
else
    setsid sh "$MODDIR/supervise.sh" >>"$LOG" 2>&1 &
fi
exit 0
