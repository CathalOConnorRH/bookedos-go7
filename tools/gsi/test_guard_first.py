#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Tests for guard_first.py on synthetic init.rc and apexd.rc fixtures shaped like Android 17 QPR2's (testdata/).

    python3 -I tools/gsi/test_guard_first.py
"""
import os, sys, unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import guard_first as g  # noqa: E402

FILES = os.path.join(HERE, "testdata")
EARLY = open(os.path.join(FILES, "init-early-init.rc")).read()
APEXD = open(os.path.join(FILES, "apexd.rc")).read()
UPDATER = open(os.path.join(HERE, "..", "..", "apps", "updater", "system", "bookedos-updater.rc")).read()
# a whole init.rc shape: something before early-init, the early-init block, an `on init` after it
INIT = "import /init.environ.rc\n\non init\n    sysclktz 0\n\n" + EARLY + "\non post-fs\n    start logd\n"


class GuardFirst(unittest.TestCase):
    def test_the_edit_puts_the_block_right_before_bootstrap_and_is_idempotent(self):
        out = g.edit_init_rc(INIT)
        self.assertTrue(g.placed(out))
        self.assertIn(g.GUARD_LINE + g.BOOTSTRAP, out)
        self.assertEqual(out, g.edit_init_rc(out))
        self.assertTrue(g.check(out, g.edit_apexd_rc(APEXD), UPDATER))

    def test_a_guard_line_in_an_earlier_action_is_refused(self):
        bad = INIT.replace("on init\n    sysclktz 0\n", "on init\n    sysclktz 0\n" + g.GUARD_LINE)
        self.assertFalse(g.placed(bad))
        with self.assertRaises(g.Refused):
            g.edit_init_rc(bad)
        self.assertFalse(g.check(bad, g.edit_apexd_rc(APEXD), UPDATER))

    def test_a_second_guard_call_is_refused(self):
        twice = g.edit_init_rc(INIT).replace("on post-fs\n", "on post-fs\n    exec_start bookedos-earlycheck\n")
        self.assertFalse(g.placed(twice))
        with self.assertRaises(g.Refused):
            g.edit_init_rc(twice)

    def test_the_updater_rc_runs_no_check_and_keeps_the_late_watchdog(self):
        out = g.edit_init_rc(INIT)
        self.assertFalse(g.check(out, g.edit_apexd_rc(APEXD), UPDATER + "\non init\n    start bookedos-earlywatch\n"))
        self.assertFalse(g.check(out, g.edit_apexd_rc(APEXD), UPDATER + "\non early-init\n    exec -- /system/bin/sh /system/bin/bookedos-bootguard.sh check\n"))
        self.assertFalse(g.check(out, g.edit_apexd_rc(APEXD), UPDATER.replace("    start bookedos-bootwatch\n", "")))

    def test_apexd_rc_restarts_instead_of_the_bootloader(self):
        out = g.edit_apexd_rc(APEXD)
        self.assertIn(g.TO_RESTART, out)
        self.assertNotIn(g.TO_BOOTLOADER, out)
        self.assertEqual(out, g.edit_apexd_rc(out))

    def test_the_old_exec_form_is_refused(self):
        old = INIT.replace(g.BOOTSTRAP, "    exec u:r:su:s0 root root -- /system/bin/bookedos-earlyguard check\n" + g.BOOTSTRAP)
        with self.assertRaises(g.Refused):
            g.edit_init_rc(old)

    def test_bootstrap_outside_early_init_is_refused(self):
        moved = INIT.replace(g.BOOTSTRAP, "").replace("on post-fs\n", "on post-fs\n" + g.BOOTSTRAP)
        with self.assertRaises(g.Refused):
            g.edit_init_rc(moved)


if __name__ == "__main__":
    unittest.main(verbosity=1)
