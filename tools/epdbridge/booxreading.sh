#!/system/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# The reading mode's system side (epdbridge reading_location): while a book of BookedReader is in front with its
# "Quiet while reading" on, location off, Battery Saver on (a trial) and every web browser Restricted (no running in
# the background). Each is changed only where it is not that way already, and the state files under
# /data/local/onyx say what this script changed, so "stop" undoes only that, and only where it is still as this
# script left it: a person's own change while reading stands.
#
#   booxreading.sh start <location 0|1> <saver 0|1> <browsers 0|1>
#   booxreading.sh stop
#
# Run by epdbridge in the background (cmd location, cmd power and cmd appops take 0.1 to 0.3 s each). The owner,
# 2026-11-14: location "only while reading"; Battery Saver "as a trial"; "set Brave to restricted while in this mode,
# along with any other web browsers".
D=/data/local/onyx
LOC=$D/reading_location_off
SAVER=$D/reading_saver_on
BROWSERS=$D/reading_browsers
LOCK=$D/reading.lock

# one at a time: a quick start and stop must not interleave (up to 5 s, then go anyway)
i=0
while ! mkdir $LOCK 2>/dev/null; do
    i=$((i + 1)); [ $i -ge 50 ] && break
    sleep 0.1
done
trap 'rmdir $LOCK 2>/dev/null' EXIT

# every web browser installed: the apps that browse (APP_BROWSER) and the apps that open web links; never our own
browsers() {
    { cmd package query-activities --user 0 -a android.intent.action.MAIN -c android.intent.category.APP_BROWSER
      cmd package query-activities --user 0 -a android.intent.action.VIEW -d http://example.com; } 2>/dev/null |
        sed -n 's/.*packageName=//p' | sort -u | grep -v -E '^com\.bookedos\.'
}

# an app's background setting: ignore (Restricted), allow, or default
bg_mode() {
    m=$(cmd appops get "$1" RUN_ANY_IN_BACKGROUND 2>/dev/null | sed -n 's/^RUN_ANY_IN_BACKGROUND: \([a-z]*\).*/\1/p')
    echo "${m:-default}"
}

case "$1" in
start)
    if [ "$2" = 1 ] && [ ! -f $LOC ] && [ "$(cmd location is-location-enabled --user 0)" = true ]; then
        echo 1 > $LOC && cmd location set-location-enabled false --user 0
    fi
    if [ "$3" = 1 ] && [ ! -f $SAVER ] && [ "$(settings get global low_power)" != 1 ]; then
        echo 1 > $SAVER && cmd power set-mode 1
    fi
    if [ "$4" = 1 ] && [ ! -f $BROWSERS ]; then
        : > $BROWSERS.new
        for p in $(browsers); do
            m=$(bg_mode "$p")
            [ "$m" = ignore ] && continue
            echo "$p $m" >> $BROWSERS.new
            cmd appops set "$p" RUN_ANY_IN_BACKGROUND ignore
        done
        mv $BROWSERS.new $BROWSERS
    fi
    ;;
stop)
    if [ -f $LOC ]; then
        rm -f $LOC
        [ "$(cmd location is-location-enabled --user 0)" = false ] && cmd location set-location-enabled true --user 0
    fi
    if [ -f $SAVER ]; then
        rm -f $SAVER
        [ "$(settings get global low_power)" = 1 ] && cmd power set-mode 0
    fi
    if [ -f $BROWSERS ]; then
        while read -r p m; do
            [ -n "$p" ] && [ "$(bg_mode "$p")" = ignore ] && cmd appops set "$p" RUN_ANY_IN_BACKGROUND "$m"
        done < $BROWSERS
        rm -f $BROWSERS
    fi
    ;;
esac
exit 0
