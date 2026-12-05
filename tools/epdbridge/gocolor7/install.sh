#!/bin/sh
# BookedOS / Boox Go Color 7: install the e-ink bridge as a boot service, and take it back off.
#
#   sh tools/epdbridge/gocolor7/install.sh            stage the module + the binary (activates next boot)
#   sh tools/epdbridge/gocolor7/install.sh --status    what the device says right now
#   sh tools/epdbridge/gocolor7/install.sh --start     start it now, no reboot (tests the same binary)
#   sh tools/epdbridge/gocolor7/install.sh --stop      stop it now, and keep it stopped
#   sh tools/epdbridge/gocolor7/install.sh --logs      the daemon's own log, tail
#   sh tools/epdbridge/gocolor7/install.sh --remove    module and binary gone; nothing of ours is left
#   sh tools/epdbridge/gocolor7/install.sh --reboot    stage, reboot, and report what came up
#
# WHY A MAGISK MODULE AND NOT A BOOT IMAGE. The unit already runs Magisk 31.1, and the Magisk root
# domain is the context measured reaching /dev/ebc with no avc denial, so nothing needs a sepolicy
# change and nothing needs a kernel patch. `boot_a` is never written: this whole path lives in
# /data/adb, which an OTA cannot touch and `--remove` deletes. That is the difference between a
# reversible dev loop and the one-way door docs/GO-COLOR-7.md §24 warns about.
#
# NOTHING REBOOTS UNLESS ASKED. Staging a module changes the next boot; run --status and --start
# first, and --remove before you decide it is wrong.
#
# Requires: adb on PATH (or ANDROID_HOME set), and a binary built by docs/BUILD.md's podman recipe
# at tools/epdbridge/cleanbuild/epdbridge.new.
set -e
# three levels up: tools/epdbridge/gocolor7/ -> the repo root. (Two levels put the repo-relative
# paths below under tools/ and made the build check report a binary that was sitting right there.)
cd "$(dirname "$0")/../../.." || exit 1
D=tools/epdbridge/gocolor7
BIN_SRC=tools/epdbridge/cleanbuild/epdbridge.new
DEV_DIR=/data/adb/gocolor7-epdbridge
DEV_BIN=$DEV_DIR/epdbridge.c7
MOD=/data/adb/modules/gocolor7-epdbridge
LOGF=/data/local/tmp/epdbridge.log
PIDF=/data/local/tmp/.epdbridge-watch
OFF=/data/local/tmp/epdbridge.off

if ! command -v adb >/dev/null 2>&1; then
    for c in "$HOME/Library/Android/sdk/platform-tools" "$ANDROID_HOME/platform-tools" /opt/homebrew/bin; do
        [ -x "$c/adb" ] && { PATH="$c:$PATH"; export PATH; break; }
    done
fi
command -v adb >/dev/null 2>&1 || { echo "!! adb not on PATH"; exit 1; }
adb get-state >/dev/null 2>&1 || { echo "!! no device on the bus (adb devices)"; exit 1; }
S() { adb shell "su -c \"$*\"" 2>&1 | tr -d '\r'; }
# Starting the bridge is followed on this unit by a transport hiccup - the poll shows exactly one
# "no devices/emulators found" second about three seconds after a launch, then recovery. Anything that
# asks the device a question right after a start therefore has to wait for the bus rather than report
# what the failure looked like (it did: "started: adb: no devices/emulators found" next to a daemon
# that was running fine, and a supervisor the script believed was down because the check went to the wall).
bus() { for i in 1 2 3 4 5 6 7 8 9 10; do adb get-state >/dev/null 2>&1 && return 0; sleep 1; done; return 1; }
S2() { for i in 1 2 3; do out=$(S "$*"); case "$out" in *"no devices/emulators"*|*"device not found"*|*"closed"*) bus || break; sleep 1; continue ;; esac; printf '%s\n' "$out"; return 0; done; printf '%s\n' "$out"; }
sha() { shasum -a 256 "$1" | cut -c1-64; }

case "${1:-}" in
--status)
    echo "== module"
    S "ls -l $MOD/ 2>&1 | tail -4; cat $MOD/module.prop 2>/dev/null | head -3"
    echo "== boot scripts Magisk will run: $(S "ls $MOD/service.sh $MOD/supervise.sh 2>/dev/null | tr '\n' ' '")  disable/remove markers: $(S "ls $MOD/disable $MOD/remove 2>/dev/null | wc -l") (0 = enabled)"
    WP=$(S "cat $PIDF 2>/dev/null")
    echo "== supervisor: pid ${WP:-none} $(S "[ -d /proc/${WP:-0} ] && echo running || echo not-running")"
    echo "== process: $(S "pgrep -x epdbridge.c7 | tr '\n' ' '") $(S "pgrep -x epdbridge.c7 >/dev/null && ps -o pid,etime,args -p \$(pgrep -x epdbridge.c7 | head -1) | tail -1")"
    # A daemon can be alive and still be the PREVIOUS build: see running_bin() under --start. Reporting
    # the pid without this made --status agree with --start that all was well while the unit ran a
    # binary the module folder no longer contained.
    RP=$(S "pgrep -x epdbridge.c7 | head -1" | tr -dc '0-9')
    if [ -n "$RP" ]; then
        EXE=$(S "readlink /proc/$RP/exe" | tail -1)
        case "$EXE" in
        *"(deleted)"*) echo "== WARNING: pid $RP runs a binary the install replaced (inode unlinked): $EXE" ;;
        "$DEV_BIN") ;;
        *) echo "== WARNING: pid $RP executes $EXE, not $DEV_BIN" ;;
        esac
    fi
    echo "== binary on device: $(S "ls -l $DEV_BIN 2>/dev/null | tr -s ' ' | cut -d' ' -f5") bytes, sha $(S "sha256sum $DEV_BIN 2>/dev/null | cut -c1-64")"
    [ -f "$BIN_SRC" ] && echo "== binary in this repo: $(wc -c <"$BIN_SRC" | tr -d ' ') bytes, sha $(sha "$BIN_SRC")"
    echo "== off switch: $(S "ls $OFF 2>/dev/null || echo absent")"
    echo "== last 6 log lines"; S "tail -6 $LOGF 2>/dev/null"
    exit 0 ;;
--stop)
    # The off switch first, always: the supervisor checks it before every pass, so a kill without
    # the switch would just be restarted five seconds later.
    S "touch $OFF; pkill -f 'gocolor7-epdbridge/supervise[.]sh' 2>/dev/null; pkill -x epdbridge.c7 2>/dev/null; true"
    sleep 2
    S "rm -f $PIDF"
    echo "daemon: $(S "pgrep -c -x epdbridge.c7") processes, supervisor: $(S "[ -d /proc/\$(cat $PIDF 2>/dev/null || echo 0) ] && echo running || echo stopped")"
    echo "the off switch is in place, so the supervisor and the next boot both leave it down"
    echo "undo with --start (or --remove to take it off for good)"; exit 0 ;;
--start)
    S "rm -f $OFF"
    # Is the watcher alive? Judged by its own argv, read out of /proc, and not by the pid file alone:
    # pids get recycled, and the `su -c` line that starts the watcher contains this script's path too
    # (so it would satisfy a pid-exists check while being something else entirely).
    # Which shell is whose, here: S hands its argument through adb to a device shell, and command
    # substitution written inside it is eaten on the way (the first version of this ran `P=$(cat ...)`
    # remotely and the device reported /proc//cmdline, i.e. the kernel command line, for every pid).
    # So: read the pid host-side as --status does, then ask the device about that literal number, and
    # accept only digits back -- an adb error string filtered by tr was "00", which is not "0", and
    # made --start claim a watcher was running when nothing was.
    alive() {
        local p; p=$(S2 "cat $PIDF 2>/dev/null" | tr -dc '0-9')
        [ -z "$p" ] && { echo 0; return; }
        S2 "tr '\\0' ' ' </proc/$p/cmdline 2>/dev/null | grep -c supervise[.]sh" | tail -1 | tr -dc '0-9'
    }
    # Which binary does the running daemon actually execute? `pgrep` alone cannot tell, and after a
    # staging install that replaced the file under a live process, the old daemon keeps running the
    # PREVIOUS build out of an inode the filesystem has already unlinked - /proc/<pid>/exe then reads
    # ".../epdbridge.c7 (deleted)". Seen on the unit 2026-12-05: install.sh staged the rebased binary,
    # --start printed "started: 27629" and the Color 7 went on running the pre-rebase code. So: ask,
    # and if the answer is not "the installed file", take the stale daemon down before starting, since
    # --start's whole promise is that it runs what this repo just built.
    # The pid is read host-side and the device is asked about a literal number (see alive()).
    running_bin() {
        local p t
        p=$(S2 "pgrep -x epdbridge.c7 | head -1" | tr -dc '0-9')
        [ -z "$p" ] && { echo none; return; }
        t=$(S2 "readlink /proc/$p/exe" | tail -1)
        case "$t" in
        *"(deleted)"*) echo "stale:$p" ;;
        "$DEV_BIN") echo "installed:$p" ;;
        *) echo "other:$p:$t" ;;
        esac
    }
    # </dev/null on both launches: a daemon that inherits the adb shell's pty keeps that pty open after
    # the shell exits, and the transport then resets a moment later - "adb: no devices/emulators found"
    # on the very next command, which is how a successful --start managed to report failure.
    RB=$(running_bin)
    case "$RB" in
    stale:* | other:*)
        # Only the daemon goes here. The watcher is left alone: it re-checks every pass and will not
        # launch anything while the off switch is absent, and killing it would need a second start.
        RBP=$(printf '%s' "$RB" | cut -d: -f2)
        echo "restarting: pid $RBP runs $(case "$RB" in stale:*) echo 'a binary the install replaced (deleted inode)' ;; *) echo 'a different file' ;; esac), not $DEV_BIN"
        S2 "pkill -x epdbridge.c7"; sleep 2; bus ;;
    esac
    S2 "pgrep -x epdbridge.c7 >/dev/null || setsid $DEV_BIN --device gocolor7 >>$LOGF 2>&1 </dev/null & sleep 1"
    bus
    # The supervisor must outlive this adb session: setsid detaches it, but the session can still go
    # away before it has recorded itself, and "started" would then describe a watcher that is not
    # running (seen on the unit: daemon up, supervisor gone, and nothing restarted the daemon when it
    # was killed minutes later). So: start, check, and try again up to three times.
    for k in 1 2 3; do
        A=$(alive); case "$A" in ''|0) : ;; *) break ;; esac
        S2 "setsid sh $MOD/supervise.sh >>$LOGF 2>&1 </dev/null & sleep 1"
        bus
    done
    bus
    # "started" only when something was started; the line used to claim a start for a daemon that was
    # already up (and, above, for one running the replaced inode).
    WAS=$(running_bin)
    case "$WAS" in
    none) echo "!! nothing running - the launch did not take" ;;
    installed:*) echo "running: $(S2 "ps -o pid,etime,args -p ${WAS#installed:} | tail -1")  [$DEV_BIN]" ;;
    *) echo "!! running: $WAS - not the binary this repo built" ;;
    esac
    echo "context: $(S2 "cat /proc/\$(pgrep -x epdbridge.c7 | head -1)/attr/current")"
    W=$(S2 "cat $PIDF 2>/dev/null")
    if ! adb get-state >/dev/null 2>&1; then
        echo "!! the device dropped off adb during --start: nothing here is known to be running"
    else
        A=$(alive)
        case "$A" in
        ''|0) echo "!! supervisor: NOT running after 3 tries (pid ${W:-none}) - the daemon will not be restarted if it dies" ;;
        *) echo "supervisor: pid $W running" ;;
        esac
    fi
    exit 0 ;;
--logs)
    S "tail -40 $LOGF"; exit 0 ;;
--remove)
    S "touch $OFF; pkill -f 'gocolor7-epdbridge/supervise[.]sh' 2>/dev/null; pkill -x epdbridge.c7 2>/dev/null; true"
    S "rm -rf $MOD $DEV_DIR; rm -f $OFF $LOGF /data/local/tmp/.epdbridge-boot $PIDF"
    echo "removed: module dir $(S "ls -d $MOD 2>&1 | tail -1" | grep -c 'No such file') / 1 present-as-absent"
    echo "binaries of ours left on the device: $(S "ls /data/local/tmp/epdbridge* 2>/dev/null | wc -l")"
    echo "boot_a was never written by this script; Magisk itself (boox-ams-fix) is untouched."
    exit 0 ;;
""|--reboot) ;;
*) echo "unknown option: $1 (see the header)"; exit 2 ;;
esac

[ -f "$BIN_SRC" ] || { echo "!! $BIN_SRC missing - build it first (docs/BUILD.md, podman recipe)"; exit 1; }
SRC_SHA=$(sha "$BIN_SRC")
echo "== staging  binary $(wc -c <"$BIN_SRC" | tr -d ' ') bytes  sha ${SRC_SHA%% *}"

adb push "$BIN_SRC" /data/local/tmp/epdbridge.c7.new >/dev/null
S "mkdir -p $DEV_DIR"
adb push "$D/module.prop" "$D/service.sh" "$D/supervise.sh" /data/local/tmp/ >/dev/null
S "mkdir -p $DEV_DIR; mv -f /data/local/tmp/epdbridge.c7.new $DEV_BIN; chmod 755 $DEV_BIN"
S "mkdir -p $MOD; mv -f /data/local/tmp/module.prop /data/local/tmp/service.sh /data/local/tmp/supervise.sh $MOD/"
# root-owned: adb push lands the files as shell, and a boot script that shell can rewrite is a
# local root path we would be handing to any adb session.
S "chown -R 0:0 $MOD $DEV_DIR; chmod 755 $MOD/service.sh $MOD/supervise.sh; chmod 644 $MOD/module.prop; chmod 755 $DEV_BIN"

DEV_SHA=$(S "sha256sum $DEV_BIN" | cut -c1-64)
[ "$DEV_SHA" = "$SRC_SHA" ] || { echo "!! the binary on the device ($DEV_SHA) is not the one this repo built ($SRC_SHA)"; exit 1; }
echo "== verified on device: sha matches, 755, at $DEV_BIN"
for f in service.sh supervise.sh; do sh -n "$D/$f" || { echo "!! $f does not parse"; exit 1; }; done
echo "== both boot scripts parse on the host; module: $(S "cat $MOD/module.prop" | head -2 | tr '\n' ' ')"
S "sh -n $MOD/service.sh && sh -n $MOD/supervise.sh" && echo "== and they parse under the device's own toybox sh"
# NOTE: this reads the *output*, not the exit status - S() pipes through tr, so $? there is tr's
# and would report a marker that does not exist.
MARK=$(S "ls $MOD/disable $MOD/remove 2>/dev/null")
[ -n "$MARK" ] && echo "!! the module folder carries a marker: $MARK" || echo "== module enabled for the next boot"
echo "== ownership: $(S "ls -l $MOD | tail -3" | awk '{print $3":"$4}' | sort -u | tr '\n' ' ')"

if [ "${1:-}" = "--reboot" ]; then
    echo "== rebooting (consent given by --reboot)"
    adb reboot
    echo "   waiting for the unit..."
    adb wait-for-device
    for i in $(seq 1 60); do
        [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && break
        sleep 3
    done
    sleep 8
    echo "== boot id $(adb shell getprop ro.boot.slot_suffix | tr -d '\r')"
    echo "== processes: $(S "ps -o pid,ppid,etime,args | grep epdbridge.c7 | grep -v grep")"
    echo "== service log"; S "grep service: $LOGF | tail -4"
    echo "== daemon log"; S "tail -6 $LOGF"
else
    echo
    echo "staged. Nothing has rebooted. Check it with --status, run it now with --start,"
    echo "undo with --remove. Persistence is only proven by a boot (--reboot)."
fi
