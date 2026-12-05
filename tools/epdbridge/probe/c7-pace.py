#!/usr/bin/env python3
"""Watch a Go Color 7's panel driver drive, from an unprivileged adb shell.

Why this exists. The pacing question (docs/GO-COLOR-7.md 20.5) is "how long does one update take",
and the answer on this panel has been a ceiling -- PACE_C7_CEILING_MS, the slowest figure measured
anywhere -- because nothing on this glass had been timed. The probe that would time it,
`stress_wave`, needs /dev/ebc, which is `crw------- root root` (GO-COLOR-7.md 17). So the sending
half needs root.

The MEASURING half does not. The driver publishes, world-readable on this build (measured
2026-12-05, uid 2000, Enforcing):

    /sys/class/sepdc/debug/status    epdctask_status wf_status wb_status cb_state
                                     epdc_active_luts all_frames_completed frame[a:b:c]
    /sys/class/sepdc/debug/update_err
    /sys/class/sepdc/debug/dump_list

`frame[...]` is the same counter the daemon paces on (`ebc_frames()` reads the first field of this
same file) and `epdctask_status==11` is its `driver_busy` test. The vendor's own stack sends the
updates; this reads what the panel did about them. So a page turn, a wake, or a refresh-mode change
made through the stock UI can be timed with no root, no write to any partition, and no daemon.

What it prints per event: frames the panel drove, the wall-clock span over which the counter moved,
and the status fields seen while it moved. Frames x 11.25 ms is the 90 Hz scan the Go 7's table
agrees with, so frames and milliseconds are two views of the same measurement and the tool prints
both -- when they disagree, the wall clock includes the driver's 40-200 ms start latency and the
frames do not, which is itself the number a pacing gate cares about.

Usage:
    tools/epdbridge/probe/c7-pace.py                 # baseline idle, then the scripted event list
    tools/epdbridge/probe/c7-pace.py --idle 5 --out /tmp/c7.json
    tools/epdbridge/probe/c7-pace.py --events wake,unlock,swipe,qs,home,lock
    tools/epdbridge/probe/c7-pace.py --watch 20      # sample only, drive the unit yourself

Read-only by construction: the only thing this writes to the device is `input` key events, which is
what the stock UI does to itself, and it never opens a sysfs file for writing. The knobs that would
answer the harder questions -- time_test_level, cut_frame_num, submit_upd_work, night_mode,
/dev/ebc -- are root-write; 20.5 lists them for the session that has it.
"""
import argparse, json, re, statistics, subprocess, sys, threading, time

ADB_DEFAULT = None  # resolved by shutil-free lookup: PATH first, then the SDK location
STATUS = "/sys/class/sepdc/debug/status"
SCAN_MS = 1000.0 / 90.0   # the panel scan from the device tree, the figure epdbridge.c quotes

FIELDS = {
    "task": r"epdctask_status\[(\d+)\]",
    "wf": r"wf_status\[(\d+)\]",
    "wftask_wf": r"wftask_wf_status\[(\d+)\]",
    "wftask": r"wftask_status\[(\d+)\]",
    "wb": r"wb_status\[(\d+)\]",
    "wb_wf": r"wb_wf_status\[(\d+)\]",
    "cb": r"cb_state\[(\d+)\]",
    "done": r"all_frames_completed\[(\d+)\]",
}
FRAME_RE = re.compile(r"frame\[(\d+):(\d+):(\d+)\]")


def adb_bin():
    import os, shutil
    w = shutil.which("adb")
    if w:
        return w
    for c in (os.path.expanduser("~/Library/Android/sdk/platform-tools/adb"),
              os.path.expanduser("~/Android/Sdk/platform-tools/adb")):
        if os.path.exists(c):
            return c
    sys.exit("adb not found on PATH or in the usual SDK locations")


class Sampler:
    """One adb shell loop on the device, timestamps on the device clock, streamed to the host.

    Sampling on-device matters: `adb shell cat` from the host costs a round trip per sample (~20 ms
    here), which is most of a DU pass. The loop costs two forks a line and lands at 60-150 Hz.
    """

    def __init__(self, adb, serial=None, threads=1):
        self.adb, self.serial = adb, serial
        self.threads = threads
        self.samples = []            # [(t, {field: int}), ...]
        self.stop = threading.Event()
        self.err = []
        self.lock = threading.Lock()

    def _cmd(self, *a):
        return [self.adb] + (["-s", self.serial] if self.serial else []) + list(a)

    def _loop(self):
        # date +%s.%N works on this build (toybox); the whole line is printed by the shell so the
        # timestamp and the read are as close as a fork gets.
        sh = ('while :; do printf "%s %s\\n" "$(date +%s.%N)" "$(cat ' + STATUS + ' 2>/dev/null)"; done')
        p = subprocess.Popen(self._cmd("shell", sh), stdout=subprocess.PIPE,
                             stderr=subprocess.STDOUT, text=True, bufsize=1)
        self.proc = p
        while not self.stop.is_set():
            line = p.stdout.readline()
            if not line:
                break
            self.parse(line)
        try:
            p.terminate()
        except Exception:
            pass

    def parse(self, line):
        line = line.strip()
        if not line:
            return
        ts, _, rest = line.partition(" ")
        try:
            t = float(ts)
        except ValueError:
            self.err.append(line[:120])
            return
        m = FRAME_RE.search(rest)
        if not m:                      # a permission denial, or a kernel message on the same fd
            self.err.append(line[:120])
            return
        d = {k: int(re.search(v, rest).group(1)) for k, v in FIELDS.items() if re.search(v, rest)}
        d["frame"], d["frame2"], d["frame3"] = (int(x) for x in m.groups())
        with self.lock:
            self.samples.append((t, d))

    def start(self):
        # One shell loop tops out near 30 Hz here: two forks a line (date, cat) is the floor in
        # toybox, and there is no way to re-read sysfs from a builtin. Loops are independent and the
        # timestamps come from one device clock, so N of them merge into one trace at N x 30 Hz --
        # which is the difference between seeing a 100 ms DU pass and seeing a smear.
        self.procs = []
        self.t = [threading.Thread(target=self._loop, daemon=True) for _ in range(self.threads)]
        for t in self.t:
            t.start()

    def wait(self, secs):
        self.stop.wait(secs)


def events_for(name, adb, serial):
    """Reversible key events -- what a hand on the unit would do. No writes, no settings changes.

    `wake`/`lock` are the power key, `home` the home key, `swipe` a page-sized drag on the home
    screen, `qs` a pull-down of Quick Settings. Each is what the vendor's own refresh modes are
    chosen for, so a frame burst under each event is the vendor deciding which waveform to use.
    """
    def key(k):
        subprocess.run([adb] + (["-s", serial] if serial else []) + ["shell", "input", "keyevent", k],
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def swipe(x0, y0, x1, y1):
        subprocess.run([adb] + (["-s", serial] if serial else []) +
                       ["shell", "input", "swipe", str(x0), str(y0), str(x1), str(y1), "180"],
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    if name == "wake":
        return lambda: key("KEYCODE_POWER")
    if name == "lock":
        return lambda: key("KEYCODE_POWER")
    if name == "home":
        return lambda: key("KEYCODE_HOME")
    if name == "appswitch":
        return lambda: key("KEYCODE_APP_SWITCH")
    if name == "swipe":
        return lambda: swipe(632, 1200, 632, 500)
    if name == "swipe_back":
        return lambda: swipe(632, 500, 632, 1200)
    if name == "qs":
        return lambda: swipe(632, 20, 632, 700)
    sys.exit("unknown event %r (wake lock home appswitch swipe swipe_back qs)" % name)


def windows(samples, min_frames=1):
    """Spans over which the frame counter moved. A drive is a run of advancing frames; the counter
    is cumulative and monotonic, so a gap is simply a span with no movement."""
    out, cur = [], None
    for t, d in samples:
        f = d["frame"]
        if cur is None:
            cur = {"t0": t, "t1": t, "f0": f, "f1": f, "task": set(), "wf": set(), "wb": set()}
            continue
        if f > cur["f1"]:
            cur["t1"], cur["f1"] = t, f
            for k, fld in (("task", "task"), ("wf", "wf"), ("wb", "wb")):
                if fld in d:
                    cur[k].add(d[fld])
        elif f == cur["f1"] and t - cur["t1"] > 0.40:      # quiet for 400 ms: that drive is over
            if cur["f1"] - cur["f0"] >= min_frames:
                out.append(cur)
            cur = {"t0": t, "t1": t, "f0": f, "f1": f, "task": set(), "wf": set(), "wb": set()}
    if cur and cur["f1"] - cur["f0"] >= min_frames:
        out.append(cur)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial")
    ap.add_argument("--idle", type=float, default=3.0, help="seconds of idle baseline first")
    ap.add_argument("--settle", type=float, default=1.6, help="seconds to watch after each event")
    ap.add_argument("--watch", type=float, default=0, help="sample only for N seconds, no events")
    ap.add_argument("--events", default="wake,unlock,home,swipe,qs,swipe_back,lock")
    ap.add_argument("--out", default="/tmp/c7-pace.json")
    ap.add_argument("--threads", type=int, default=3, help="parallel device loops (~30 Hz each)")
    ap.add_argument("--drag", type=float, default=0,
                    help="after idle, one slow drag this many seconds: does a continuously "
                         "changing picture move the panel's frame counter at all?")
    a = ap.parse_args()

    adb = adb_bin()
    s = Sampler(adb, a.serial, max(1, a.threads))
    s.start()
    marks = []

    def mark(name, at):
        marks.append((name, at))

    def drag(ms):
        # A held drag: the compositor repaints continuously, so this is the test of whether the
        # everyday picture goes to the panel through the video path (counter stays flat) or through
        # per-update ioctls (counter tracks it). Reads the same node; no writes.
        # Proof the picture really changed is screencap's own digest, taken either side -- the
        # counter staying flat means something only if the pixels did move.
        subprocess.run([adb] + (["-s", a.serial] if a.serial else []) +
                       ["shell", "input", "swipe", "632", "1300", "632", "500", str(int(ms))],
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def digest(tag):
        p = subprocess.run([adb] + (["-s", a.serial] if a.serial else []) +
                           ["shell", "screencap -p 2>/dev/null | md5sum"],
                           stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
        w = (p.stdout or "").split()
        h = w[0] if w else "?"
        print("   screencap %-9s %s" % (tag, h[:16]))
        return h

    if a.drag:
        time.sleep(a.idle)
        d_before = digest("before")
        mark("drag-start", time.time())
        pr = subprocess.Popen([adb] + (["-s", a.serial] if a.serial else []) +
                              ["shell", "input", "swipe", "632", "1300", "632", "500",
                               str(int(a.drag * 1000))],
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        time.sleep(a.drag / 2.0)
        d_mid = digest("mid-drag")
        pr.wait()
        mark("drag-end", time.time())
        d_after = digest("after")
        print("   picture %s between before and mid, %s between mid and after"
              % ("CHANGED" if d_before != d_mid else "identical",
                 "CHANGED" if d_mid != d_after else "identical"))
        time.sleep(1.0)
    elif a.watch:
        t0 = time.time()
        s.wait(a.watch)
    else:
        time.sleep(a.idle)
        mark("idle-end", time.time())
        for ev in [e.strip() for e in a.events.split(",") if e.strip()]:
            # "unlock" is a wake with no lock: the key event list is the operator's, and the
            # distinction that matters is which screen the vendor thinks it is refreshing.
            if ev == "unlock":
                fn = events_for("wake", adb, a.serial)      # screen is off after wake? see below
            else:
                fn = events_for(ev, adb, a.serial)
            t = time.time()
            fn()
            mark(ev, t)
            time.sleep(a.settle)

    time.sleep(0.5)
    s.stop.set()
    time.sleep(0.2)

    if not s.samples:
        sys.exit("no samples: is the device connected, and is %s readable? try --serial" % STATUS)

    t0 = s.samples[0][0]
    dur = s.samples[-1][0] - t0
    rate = len(s.samples) / dur if dur > 0 else 0
    wins = windows(s.samples)

    print("sampled %d lines in %.2f s (%.0f Hz), %s%s" %
          (len(s.samples), dur, rate, "serial " + a.serial if a.serial else "", ""))
    print("frame counter %d -> %d (%d frames)  epdctask_status seen: %s" %
          (s.samples[0][1]["frame"], s.samples[-1][1]["frame"],
           s.samples[-1][1]["frame"] - s.samples[0][1]["frame"],
           sorted({d["task"] for _, d in s.samples if "task" in d})))
    if s.err:
        print("unparsed lines: %d (first: %s)" % (len(s.err), s.err[0]))
    print()
    print("%-28s %6s %8s %8s   %s" % ("drive window", "frames", "wall ms", "scan ms", "status seen"))
    for w in wins:
        fr = w["f1"] - w["f0"]
        wall = (w["t1"] - w["t0"]) * 1000.0
        label = ""
        for name, at in marks:
            off = (w["t0"] - at) * 1000.0
            if -250 <= off <= 400:
                label = "%+4.0f ms after %s" % (off, name)
                break
        print("%-28s %6d %8.0f %8.1f   %s" %
              (label or "(unmarked)", fr, wall, fr * SCAN_MS,
               "task=%s wf=%s wb=%s" % (sorted(w["task"]) or "-", sorted(w["wf"]) or "-", sorted(w["wb"]) or "-")))

    # Durations of the drives themselves, the number 20.5 wants: median over windows with frames.
    walls = [(w["t1"] - w["t0"]) * 1000.0 for w in wins]
    frs = [w["f1"] - w["f0"] for w in wins]
    if walls:
        print("\n%d drives: frames median %.1f (min %d max %d), wall median %.0f ms (min %.0f max %.0f)" %
              (len(walls), statistics.median(frs), min(frs), max(frs),
               statistics.median(walls), min(walls), max(walls)))
    json.dump({"samples": [[t, d] for t, d in s.samples],
               "marks": marks, "windows": [{k: (sorted(v) if isinstance(v, set) else v)
                                            for k, v in w.items()} for w in wins]},
              open(a.out, "w"))
    print("raw samples -> %s" % a.out)


main()
