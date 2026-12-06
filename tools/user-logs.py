#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Fetch the installer logs people sent (logs.bookedos.dev) into reports/user-logs/inbox/, one file per report.

    python3 -I tools/user-logs.py            new reports since the last run, and a line for each
    python3 -I tools/user-logs.py --all      every report still kept (90 days)

The read key comes from this Mac's keychain (item bookedos-logs-read, made by the dashboard project's
scripts/set-read-key.sh); it is never printed. Reading only: nothing on the server changes.
"""
import json, subprocess, sys, time, urllib.error, urllib.request
from pathlib import Path

BASE = "https://logs.bookedos.dev/v1/logs"
INBOX = Path(__file__).resolve().parents[1] / "reports" / "user-logs" / "inbox"


def key() -> str:
    r = subprocess.run(["security", "find-generic-password", "-s", "bookedos-logs-read", "-w"], capture_output=True, text=True)
    if r.returncode or not r.stdout.strip():
        sys.exit("no read key in the keychain (item bookedos-logs-read): run the dashboard project's scripts/set-read-key.sh")
    return r.stdout.strip()


def get(path: str, k: str) -> dict:
    req = urllib.request.Request(BASE + path, headers={"Authorization": "Bearer " + k, "User-Agent": "bookedos-user-logs"})
    for _ in range(8):       # the inbox answers 4 requests a minute
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return json.loads(r.read())
        except urllib.error.HTTPError as e:
            if e.code != 429:
                raise
            time.sleep(20)
    sys.exit("the log inbox keeps answering 'too many requests'; try again in a few minutes")


def main() -> int:
    INBOX.mkdir(parents=True, exist_ok=True)
    mark = INBOX / ".last"
    after = 0 if "--all" in sys.argv or not mark.exists() else int(mark.read_text().strip() or 0)
    k = key()
    rows = get(f"?after={after}", k).get("logs", [])
    new = 0
    for r in rows:
        f = INBOX / f"{r['id']}.log"
        when = time.strftime("%Y-%m-%d %H:%M", time.localtime(r["at"] / 1000))
        if not f.exists():
            one = get("/one?id=" + r["id"], k)
            head = (f"Report {r['id']}\nWhen: {when}\nDoing: {r['job']}\nInstaller {r['installer']}, {r['image']}\n"
                    f"From: {r['contact'] or '(no name given)'}\nProblem: {r['problem']}\n\n")
            f.write_text(head + one.get("log", ""), encoding="utf-8")
            new += 1
            print(f"new  {r['id']}  {when}  {r['installer']}  {r['job']}  {r['contact'] or '-'}  {r['problem'][:110]}")
        after = max(after, r["at"])
    mark.write_text(str(after))
    print(f"{new} new of {len(rows)} listed; saved in {INBOX}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
