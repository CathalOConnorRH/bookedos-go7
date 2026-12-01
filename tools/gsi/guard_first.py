#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""The boot guard must run before anything that can stop a start (QPR2 move, 2026-11-11).

Android's own init.rc starts apexd-bootstrap in its `on early-init` block, before any `on early-init` of the files in
/system/etc/init, and apexd.rc sends a failure of it to the BOOTLOADER (`reboot_on_failure
reboot,bootloader,bootstrap-apexd-failed`). That is what stopped the first QPR2 start: the next June start reported
ro.boot.bootreason = sys.boot.reason = "bootloader,bootstrap-apexd-failed" (reports/a17-qpr2/m8/pstore-after-attempt1;
pstore itself was empty). The tablet parked in fastboot, the guard (then in bookedos-updater.rc's early-init) never
ran, never counted a start, and the old system could only come back over EDL. Why apexd-bootstrap failed is still open.

Edits, used by the recipe (scripts/gsi/patch-aosp17.py) and the test image builders:
  init.rc   right before `exec_start apexd-bootstrap`, in the same `on early-init` action: `exec_start
            bookedos-earlycheck`, a named service like apexd-bootstrap (QPR2 tries 2 and 3: the guard started with a
            plain `exec` never ran there, while init ran on past it), the static early guard's
            check (counts the start, puts the old system back on start 3; apps/updater/system/earlyguard), then its
            bootstrap watchdog (a bootstrap that HANGS blocks init's actions; it restarts it, counted). A shell script
            cannot run there (2026-11-12, 17.0.12: sh and toybox load through /system/bin/linker64, which points into
            /apex and only exists after bootstrap). bookedos-updater.rc runs no check at boot; it defines the
            watchdog service and starts the shell watchdog `on init` for hangs after bootstrap.
  apexd.rc  a bootstrap failure restarts normally instead of stopping in the bootloader, so it is a counted start
            and the third one puts the old system back by itself.
Nothing about what apexd checks or trusts changes. A failure before init's second stage (policy load, first-stage
mount, an init crash) is still not counted: nothing in /system runs then (review 2026-11-12).
"""
import sys

GUARD_LINE = ("    # BookedOS: the boot guard first, so a start that apexd-bootstrap cannot finish is still counted. A static\n"
              "    # binary: nothing that loads through /system/bin/linker64 can run before apexd-bootstrap.\n"
              "    # Breadcrumbs written by init itself (no program needed), so a failed start shows how far it got\n"
              "    write /metadata/bookedos/bc-init-before-guard 1\n"
              "    copy /proc/mounts /metadata/bookedos/bc-init-mounts.txt\n"
              "    exec_start bookedos-earlycheck\n"
              "    write /metadata/bookedos/bc-init-after-guard 1\n"
              "    start bookedos-earlywatch\n"
              "    write /metadata/bookedos/bc-init-after-watch 1\n")
CHECK_CALL = "exec_start bookedos-earlycheck"
OLD_EXEC = "bookedos-earlyguard check"           # the `exec` form of 17.1.1/17.1.2, which never ran on QPR2
WATCH_START = "start bookedos-earlywatch"
SHELL_CHECK = "bookedos-bootguard.sh check"
BOOTSTRAP = "    exec_start apexd-bootstrap\n"
TO_BOOTLOADER = "reboot_on_failure reboot,bootloader,bootstrap-apexd-failed"
TO_RESTART = "reboot_on_failure reboot,bootstrap-apexd-failed"


class Refused(Exception):
    pass


def _bootstrap_at(text):
    """Where `exec_start apexd-bootstrap` is, after checking it is the only one and sits in `on early-init`."""
    if text.count(BOOTSTRAP) != 1:
        raise Refused(f"init.rc: expected exactly one '{BOOTSTRAP.strip()}', found {text.count(BOOTSTRAP)}")
    i = text.index(BOOTSTRAP)
    action = text.rfind("\non ", 0, i)
    if not text[action + 1:].startswith("on early-init\n"):
        raise Refused("init.rc: apexd-bootstrap is no longer started from 'on early-init'; review before editing")
    return i


def placed(text):
    """True only when the guard block is the one call of each, directly before apexd-bootstrap in its action."""
    i = _bootstrap_at(text)
    return (text[:i].endswith(GUARD_LINE) and text.count(CHECK_CALL) == 1 and text.count(WATCH_START) == 1)


def edit_init_rc(text):
    if placed(text):
        return text
    if CHECK_CALL in text or WATCH_START in text or SHELL_CHECK in text or OLD_EXEC in text:
        raise Refused("init.rc: a guard call is already there but not as the block right before apexd-bootstrap; review")
    i = _bootstrap_at(text)
    return text[:i] + GUARD_LINE + text[i:]


def edit_apexd_rc(text):
    if TO_RESTART in text and TO_BOOTLOADER not in text:
        return text
    if text.count(TO_BOOTLOADER) != 1:
        raise Refused(f"apexd.rc: expected one '{TO_BOOTLOADER}', found {text.count(TO_BOOTLOADER)}")
    return text.replace(TO_BOOTLOADER, TO_RESTART)


def check(init_rc, apexd_rc, updater_rc):
    """True when the three files say what this module wants (used by the recipe's final verify)."""
    try:
        ok_init = placed(init_rc)
    except Refused:
        return False
    return (ok_init and SHELL_CHECK not in init_rc and OLD_EXEC not in init_rc
            and "service bookedos-earlycheck /system/bin/bookedos-earlyguard check" in updater_rc and TO_RESTART in apexd_rc and TO_BOOTLOADER not in apexd_rc
            and CHECK_CALL not in updater_rc and SHELL_CHECK not in updater_rc and WATCH_START not in updater_rc
            and "service bookedos-earlywatch /system/bin/bookedos-earlyguard watch-bootstrap" in updater_rc
            and "start bookedos-bootwatch" in updater_rc)


if __name__ == "__main__":
    sys.exit(__doc__)
