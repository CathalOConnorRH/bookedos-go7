#!/system/bin/sh
# Keeps one epdbridge alive. Detached by service.sh, so it is the only thing that may hold a
# process open after Magisk's service phase ends.
#
# Three device facts this is built around, all measured on the unit 2026-12-05:
#   * toybox `wait -n` does not exist AND returns rc 0 anyway, so a wait-based supervisor exits
#     instantly and never supervises. Liveness is `pgrep` instead (toybox `kill -0` is rejected
#     too - it prints usage rather than probing).
#   * the daemon is started with `setsid`, so it is NOT a child of this shell: when it dies there
#     is no zombie left here, and a /proc/$pid test would have gone stale on a recycled pid.
#   * the daemon must never run twice: two processes would both drive the panel ioctl and both
#     grab the input devices. So existence is re-checked before every start, and a daemon someone
#     else started is adopted rather than duplicated.

BIN=/data/adb/gocolor7-epdbridge/epdbridge.c7
LOG=/data/local/tmp/epdbridge.log
OFF=/data/local/tmp/epdbridge.off
STATE=/data/local/tmp/.epdbridge-boot
PIDF=/data/local/tmp/.epdbridge-watch
BOOTID=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)

log() { echo "$(date -u '+%m-%d %H:%M:%S') watch: $*" >>"$LOG"; }

# Restarts are bounded per boot: five, then the panel is left to the device until next boot.
budget() {
    N=$(grep -s "^$BOOTID " "$STATE" | cut -d' ' -f2); N=${N:-0}
    if [ "$N" -ge 5 ]; then return 1; fi
    echo "$BOOTID $((N + 1))" >"$STATE" 2>/dev/null
    return 0
}

log "supervisor up"
# One watcher. Without this, every manual start adds another loop and each of them can start a
# daemon, which is how six supervisors and one panel got made on 2026-12-05.
#
# This is keyed on a pidfile, NOT on pgrep -f: the launcher's own `su -c` command line contains
# this script's path (it is the argument being run), so a cmdline search reports the launcher as a
# watcher. That version made every supervisor quit at once because it saw an "older watcher" that
# was really the shell that had just started it. A recorded pid, checked against its own cmdline,
# cannot be fooled that way.
OTHER=$(cat "$PIDF" 2>/dev/null)
if [ -n "$OTHER" ] && [ "$OTHER" != "$$" ] && [ -r "/proc/$OTHER/cmdline" ]; then
    OC=$(tr '\0' ' ' <"/proc/$OTHER/cmdline" 2>/dev/null)
    # exact match on the launcher's own argv ("sh <this script>"), not a substring: the `su -c`
    # line that starts us contains this path too, plus redirections, and pids get recycled - a
    # substring test would let a dead watcher's pid, handed to some later adb command, persuade
    # every new watcher that an older one was on the job.
    if [ "$OC" = "sh $0 " ]; then
        # the older one keeps the job; "any other exists -> exit" would let two simultaneous
        # starters see each other and both walk away, leaving the daemon unwatched
        [ "$OTHER" -lt "$$" ] && { log "watcher $OTHER is already on the job, this one exits"; exit 0; }
    fi
fi
echo "$$" >"$PIDF" 2>/dev/null
while :; do
    sleep 5
    [ -f "$OFF" ] && { log "off switch present, supervisor exiting"; break; }
    RUNNING=$(pgrep -x epdbridge.c7 | tr '\n' ' ')
    [ -n "$RUNNING" ] && continue
    budget || { log "restart budget for this boot used up, leaving the panel alone"; break; }
    log "no daemon (was: $RUNNING); starting again"
    setsid "$BIN" --device gocolor7 >>"$LOG" 2>&1 &
    sleep 3
    pgrep -x epdbridge.c7 >/dev/null || log "the restart did not take; next pass tries again"
done
