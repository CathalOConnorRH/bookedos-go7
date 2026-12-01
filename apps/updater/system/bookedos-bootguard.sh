#!/system/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# BookedOS boot guard: undoes an update the device cannot start on, with no help from the bootloader.
#
# The update engine arms it just before it switches to something new. From then on every start is counted in
# /metadata/bookedos until the system reports a good boot ("ok"). On start number LIMIT (default 3) with no good boot
# in between, the guard puts the old state back and restarts:
#
#   kind=system  the old logical-partition table of super, saved by the engine as raw bytes, written back with dd
#                (rollback-lp.bin to the two offsets in rollback-lp.env). The old system partition itself was never
#                touched, so the table is all it takes.
#   kind=patch   the files a patch replaced, renamed back from the patch's rollback folder (its undo.list:
#                "restore <n> <path>", "delete <path>", "rmdir <path>").
#
# A patch whose switch was cut short (no "done" in its journal) is undone on the very next start, before anything
# runs on a mix of old and new files.
#
#   bookedos-bootguard.sh check                       at early boot; always exits 0, a start is never blocked
#   bookedos-bootguard.sh watch                       a start that never reports "ok" within WATCH seconds is
#                                                     restarted, so a hang or a crash loop is counted as well
#   bookedos-bootguard.sh ok                          the system started well: stop counting
#   bookedos-bootguard.sh fail <reason>               the system started but is not well: undo on the next start
#   bookedos-bootguard.sh arm system <build>          before a table swap (the saved table must be in place)
#   bookedos-bootguard.sh arm patch <build> <dir>     before a patch's files are switched (<dir> holds undo.list)
#   bookedos-bootguard.sh status                      what is pending, how many starts, whether an undo happened
#   bookedos-bootguard.sh ack                         the user has been told about an undo: forget it
#   bookedos-bootguard.sh data                        once /data is up, before Android's package manager starts:
#                                                     if the system differs from the last start's (an update, an
#                                                     undo, a guard revert), clear the package manager's parse
#                                                     cache. It trusts a cached entry while the app's folder is
#                                                     older than the entry, and a swapped system keeps old folder
#                                                     dates (2026-11-11: the updater stayed 1.1.0 after 1.2.0 was
#                                                     installed); the identity rewrite keeps the fingerprint the
#                                                     same, so Android never clears it by itself.
#
# Every path and command can be replaced through the environment, so the test suite runs this script on plain files.

DIR=${BOOTGUARD_DIR:-/metadata/bookedos}
LIMIT=${BOOTGUARD_LIMIT:-3}
REBOOT=${BOOTGUARD_REBOOT:-reboot}
ROOT=${BOOTGUARD_ROOT:-}
REMOUNT_RW=${BOOTGUARD_REMOUNT_RW:-mount -o remount,rw /}
REMOUNT_RO=${BOOTGUARD_REMOUNT_RO:-mount -o remount,ro /}
WATCH=${BOOTGUARD_WATCH:-480}
SLEEP=${BOOTGUARD_SLEEP:-sleep}
STAGED=.bookedos-new

log() {
    [ -d "$DIR" ] || return 0
    if [ -f "$DIR/log" ] && [ $(($(wc -c < "$DIR/log"))) -gt 65536 ]; then : > "$DIR/log"; fi
    printf '%s up=%s %s\n' "$(date '+%Y-%m-%d %H:%M:%S' 2>/dev/null)" "$(cut -d' ' -f1 /proc/uptime 2>/dev/null)" "$*" >> "$DIR/log"
}

# value FILE KEY: the text after KEY= in FILE
value() {
    while IFS='=' read -r value_k value_v; do
        if [ "$value_k" = "$2" ]; then printf '%s' "$value_v"; return 0; fi
    done < "$1"
    return 1
}

is_number() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    return 0
}

# put FILE TEXT: replace FILE in one step
put() {
    printf '%s\n' "$2" > "$1.tmp" && mv -f "$1.tmp" "$1"
}

sha256_of() {
    if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | cut -d' ' -f1
    elif command -v shasum >/dev/null 2>&1; then shasum -a 256 "$1" | cut -d' ' -f1
    fi
}

# Writes the saved table back to both of its places and reads both back.
restore_table() {
    rt_env="$DIR/rollback-lp.env"; rt_bin="$DIR/rollback-lp.bin"
    if [ ! -f "$rt_env" ] || [ ! -f "$rt_bin" ]; then log "no saved table to put back"; return 1; fi
    rt_super=$(value "$rt_env" SUPER); rt_size=$(value "$rt_env" SIZE)
    rt_primary=$(value "$rt_env" PRIMARY); rt_backup=$(value "$rt_env" BACKUP); rt_sha=$(value "$rt_env" SHA256)
    if ! is_number "$rt_size" || ! is_number "$rt_primary" || ! is_number "$rt_backup" || [ -z "$rt_super" ]; then log "the saved table's description is damaged"; return 1; fi
    if [ "$rt_size" -le 0 ] || [ $((rt_size % 4096)) -ne 0 ] || [ $((rt_primary % 4096)) -ne 0 ] || [ $((rt_backup % 4096)) -ne 0 ]; then log "the saved table's offsets are not whole blocks"; return 1; fi
    if [ $(($(wc -c < "$rt_bin"))) -ne "$rt_size" ]; then log "the saved table has the wrong size"; return 1; fi
    rt_have=$(sha256_of "$rt_bin")
    if [ -n "$rt_sha" ] && [ -n "$rt_have" ] && [ "$rt_sha" != "$rt_have" ]; then log "the saved table does not match its checksum"; return 1; fi
    if [ ! -e "$rt_super" ]; then log "super is not at $rt_super"; return 1; fi
    rt_blocks=$((rt_size / 4096))
    for rt_at in "$rt_primary" "$rt_backup"; do
        dd if="$rt_bin" of="$rt_super" bs=4096 seek=$((rt_at / 4096)) count="$rt_blocks" conv=notrunc 2>/dev/null || { log "writing the table at $rt_at failed"; return 1; }
        sync
    done
    for rt_at in "$rt_primary" "$rt_backup"; do
        dd if="$rt_super" of="$DIR/readback.tmp" bs=4096 skip=$((rt_at / 4096)) count="$rt_blocks" 2>/dev/null
        if ! cmp -s "$DIR/readback.tmp" "$rt_bin"; then rm -f "$DIR/readback.tmp"; log "the table at $rt_at did not read back"; return 1; fi
    done
    rm -f "$DIR/readback.tmp"
    return 0
}

# Renames a patch's replaced files back. Only paths under /system, and nothing with "..", are touched.
restore_files() {
    rf_dir=$(value "$DIR/pending" undo)
    case "$rf_dir" in /system/*) ;; *) log "the patch's rollback folder is not under /system"; return 1 ;; esac
    case "$rf_dir" in *..*) log "the patch's rollback folder is not a plain path"; return 1 ;; esac
    rf_list="$ROOT$rf_dir/undo.list"
    if [ ! -f "$rf_list" ]; then log "no undo list at $rf_dir"; return 1; fi
    $REMOUNT_RW || { log "could not make /system writable"; return 1; }
    # every step must succeed before the list is dropped: a step that fails leaves the list, the journal and the
    # pending state in place, so the next start runs the whole list again (each step is safe to repeat)
    rf_bad=0
    while read -r rf_op rf_a rf_b; do
        case "$rf_op" in
            restore)
                is_number "$rf_a" || continue
                case "$rf_b" in /system/*) ;; *) continue ;; esac
                case "$rf_b" in *..*) continue ;; esac
                # a kept file can still be a second name of the file in place (the switch never reached it): drop the name
                if [ -e "$ROOT$rf_dir/$rf_a" ]; then
                    if [ "$ROOT$rf_dir/$rf_a" -ef "$ROOT$rf_b" ]; then rm -f "$ROOT$rf_dir/$rf_a" || rf_bad=1
                    else mv -f "$ROOT$rf_dir/$rf_a" "$ROOT$rf_b" || { rf_bad=1; log "could not put $rf_b back"; }; fi
                fi
                rm -f "$ROOT$rf_b$STAGED" || rf_bad=1 ;;
            delete)
                case "$rf_a" in /system/*) ;; *) continue ;; esac
                case "$rf_a" in *..*) continue ;; esac
                rm -f "$ROOT$rf_a" "$ROOT$rf_a$STAGED" || { rf_bad=1; log "could not remove $rf_a"; } ;;
            rmdir)
                case "$rf_a" in /system/*) ;; *) continue ;; esac
                case "$rf_a" in *..*) continue ;; esac
                rmdir "$ROOT$rf_a" 2>/dev/null ;;
        esac
    done < "$rf_list"
    if [ "$rf_bad" -ne 0 ]; then
        sync
        $REMOUNT_RO || log "could not make /system read-only again"
        log "the patch is not fully undone yet: the next start tries again"
        return 1
    fi
    rm -f "$ROOT$rf_dir/journal" "$rf_list" "$rf_list.tmp"
    rmdir "$ROOT$rf_dir" 2>/dev/null
    rmdir "$ROOT${rf_dir%/*}" 2>/dev/null
    sync
    $REMOUNT_RO || log "could not make /system read-only again"
    return 0
}

# True when the pending patch's journal says every file was switched.
patch_switched() {
    ps_dir=$(value "$DIR/pending" undo)
    [ -f "$ROOT$ps_dir/journal" ] || return 1
    while read -r ps_line; do
        if [ "$ps_line" = done ]; then return 0; fi
    done < "$ROOT$ps_dir/journal"
    return 1
}

check() {
    [ -d "$DIR" ] && put "$DIR/last-check" "$(cut -d' ' -f1 /proc/uptime 2>/dev/null)"
    [ -f "$DIR/pending" ] || return 0
    c_kind=$(value "$DIR/pending" kind); c_build=$(value "$DIR/pending" build)
    c_n=$(cat "$DIR/starts" 2>/dev/null)
    is_number "$c_n" || c_n=0
    c_n=$((c_n + 1))
    put "$DIR/starts" "$c_n"
    sync
    c_super=absent; [ -e /dev/block/by-name/super ] && c_super=present
    log "start $c_n on an unconfirmed $c_kind update (build $c_build; super $c_super)"
    c_why=starts
    if [ -f "$DIR/failed" ]; then c_why=$(cat "$DIR/failed"); fi
    case "$c_why" in ''|*[!a-z]*) c_why=starts ;; esac
    if [ "$c_kind" = patch ] && ! patch_switched; then
        c_why=interrupted
    elif [ "$c_n" -lt "$LIMIT" ]; then
        return 0
    fi
    case "$c_kind" in
        system) restore_table || return 0 ;;
        patch) restore_files || return 0 ;;
        *) log "unknown kind '$c_kind'"; return 0 ;;
    esac
    printf 'kind=%s\nbuild=%s\nstarts=%s\nreason=%s\n' "$c_kind" "$c_build" "$c_n" "$c_why" > "$DIR/rolled-back.tmp" && mv -f "$DIR/rolled-back.tmp" "$DIR/rolled-back"
    rm -f "$DIR/pending" "$DIR/starts" "$DIR/failed" "$DIR/rollback-lp.bin" "$DIR/rollback-lp.env"
    sync
    log "build $c_build is undone ($c_why, start $c_n): the previous $c_kind state is back, restarting"
    $REBOOT
    return 0
}

# A start that hangs, or keeps crashing without the device restarting, never reaches "ok" and would never be counted
# again. This waits WATCH seconds and restarts the device if the update is still unconfirmed, so it is.
watch() {
    # tell the early guard's bootstrap watchdog that this start reached `on init` (/dev is a fresh tmpfs every start)
    : > "${BOOTGUARD_HANDOFF:-/dev/.bookedos-late-watch}" 2>/dev/null
    # the early guard undid an update but its own restart did not happen: restart through init now
    if [ -f "$DIR/restart-needed" ]; then log "the early guard asked for a restart: restarting"; sync; $REBOOT; return 0; fi
    [ -f "$DIR/pending" ] || return 0
    w_secs=$WATCH
    if [ -f "$DIR/watch" ]; then w_secs=$(cat "$DIR/watch"); fi
    if ! is_number "$w_secs" || [ "$w_secs" -lt 30 ]; then w_secs=$WATCH; fi
    $SLEEP "$w_secs"
    [ -f "$DIR/pending" ] || return 0
    log "no good start reported within $w_secs s: restarting"
    sync
    $REBOOT
    return 0
}

# The system is up but not well (the engine's own checks failed): the very next start undoes the update.
fail() {
    [ -f "$DIR/pending" ] || { echo "fail: nothing is pending" >&2; return 1; }
    case "$1" in ''|*[!a-z]*) echo "fail: the reason is one lowercase word" >&2; return 2 ;; esac
    put "$DIR/failed" "$1" && put "$DIR/starts" $((LIMIT - 1)) && sync
}

arm() {
    if ! is_number "$2"; then echo "arm: build must be a number" >&2; return 2; fi
    mkdir -p "$DIR" || return 1
    case "$1" in
        system)
            if [ ! -f "$DIR/rollback-lp.bin" ] || [ ! -f "$DIR/rollback-lp.env" ]; then echo "arm: save the current table first" >&2; return 1; fi
            a_text=$(printf 'kind=system\nbuild=%s' "$2") ;;
        patch)
            case "$3" in /system/*) ;; *) echo "arm: the rollback folder must be under /system" >&2; return 2 ;; esac
            if [ ! -f "$ROOT$3/undo.list" ]; then echo "arm: no undo.list in $3" >&2; return 1; fi
            a_text=$(printf 'kind=patch\nbuild=%s\nundo=%s' "$2" "$3") ;;
        *) echo "arm: kind must be system or patch" >&2; return 2 ;;
    esac
    rm -f "$DIR/rolled-back" "$DIR/failed" "$DIR"/kmsg-start*.txt "$DIR"/bc-*
    put "$DIR/starts" 0 && put "$DIR/pending" "$a_text" && sync
}

# The system's identity for "data": its version file (every BookedOS build and every patch changes it).
data() {
    d_now=$(cksum < "$ROOT/system/etc/bookedos/version.json" 2>/dev/null)
    [ -n "$d_now" ] || return 0
    [ "$d_now" = "$(cat "$DIR/last-system" 2>/dev/null)" ] && return 0
    d_cache=${BOOTGUARD_PKGCACHE:-/data/system/package_cache}
    if [ -d "$d_cache" ]; then
        rm -rf "${d_cache:?}"/* "${d_cache:?}"/.[!.]* 2>/dev/null
        # only a cache that is really empty counts: otherwise try again at the next start, and say so
        if [ -n "$(ls -A "$d_cache" 2>/dev/null)" ]; then
            log "the system changed since the last start, but the package cache could NOT be cleared"
            return 1
        fi
    fi
    mkdir -p "$DIR" && put "$DIR/last-system" "$d_now" && sync
    log "the system changed since the last start: package cache cleared"
}

case "$1" in
    check) check; exit 0 ;;
    data) data; exit $? ;;
    watch) watch; exit 0 ;;
    ok) rm -f "$DIR/pending" "$DIR/starts" "$DIR/failed" "$DIR/rollback-lp.bin" "$DIR/rollback-lp.env"; sync; exit 0 ;;
    fail) fail "$2"; exit $? ;;
    arm) arm "$2" "$3" "$4"; exit $? ;;
    ack) rm -f "$DIR/rolled-back"; exit 0 ;;
    status)
        if [ -f "$DIR/pending" ]; then echo "pending=yes"; cat "$DIR/pending"; echo; echo "starts=$(cat "$DIR/starts" 2>/dev/null)"; else echo "pending=no"; fi
        if [ -f "$DIR/rolled-back" ]; then
            echo "rolled_back=yes"
            while IFS='=' read -r st_k st_v; do [ -n "$st_k" ] && echo "rolled_$st_k=$st_v"; done < "$DIR/rolled-back"
        else echo "rolled_back=no"; fi
        exit 0 ;;
    *) echo "usage: $0 check | watch | data | ok | fail <reason> | arm system <build> | arm patch <build> <dir> | status | ack" >&2; exit 2 ;;
esac
