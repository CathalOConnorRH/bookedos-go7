# SPDX-License-Identifier: AGPL-3.0-only
"""anyfw: the three first-start outcomes, never success by default; Recover puts the five written partitions back
from a one-connection capture and refuses when anything else changed (fast, shipped)."""
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))
import anyfw  # noqa: E402
import install as I  # noqa: E402

N = bytes(range(16))


class Ui:
    def __init__(self, answers):
        self.answers, self.lines = list(answers), []

    def say(self, s=""): self.lines.append(s)
    ok = bad = warn = info = say

    def ask(self, prompt, default=None):
        return self.answers.pop(0) if self.answers else ""


class Clock:
    def __init__(self): self.t = 0.0
    def __call__(self): return self.t
    def sleep(self, n): self.t += n


def run(answers, seen=({},)):
    ui, clock = Ui(answers), Clock()
    it = iter(list(seen) + [{}] * 1000)
    got = anyfw.first_start(ui, lambda: next(it), N, "2026120201", "_b", wait=30, sleep=clock.sleep, clock=clock)
    return got, ui


class FirstStart(unittest.TestCase):
    def test_healthy_code_verifies(self):
        self.assertEqual(run([I.answer_code(N, "2026120201", "_b", True)], [{}, {"adb": True}])[0], "verified")

    def test_unhealthy_code_says_started(self):
        self.assertEqual(run([I.answer_code(N, "2026120201", "_b", False)])[0], "started")

    def test_no_code_is_not_observed_even_with_usb_up(self):
        self.assertEqual(run([""], [{"adb": True}])[0], "not observed")

    def test_wrong_codes_three_times(self):
        got, ui = run(["000000", "111111", "222222"])
        self.assertEqual(got, "not observed")

    def test_a_code_for_another_slot_does_not_verify(self):
        self.assertEqual(run([I.answer_code(N, "2026120201", "_a", True)])[0], "not observed")

    def test_dump_mode_is_not_observed(self):
        self.assertEqual(run(["x"], [{"dump": True}])[0], "not observed")


from test_gpt_state import A_ACTIVE, A_IDLE, DISK_SECTORS, SEC, make_disk  # noqa: E402
import takecapture  # noqa: E402

PARTS = [("boot_a", 100, 199, A_IDLE), ("boot_b", 200, 299, A_ACTIVE), ("super", 300, 899, 0), ("vbmeta_b", 900, 909, 0),
         ("metadata", 910, 999, 0), ("misc", 1000, 1009, 0), ("userdata", 1010, 3900, 0)]


class Dev:
    def __init__(self, disk):
        self.disk, self.ops, self.lost, self.first_mode = disk, 0, False, "sahara"
        self.unit, self.loader_sha, self.resets, self.closed, self.writes = "214:1", "ab", 0, 0, 0

    def read(self, off, n):
        self.ops += 1
        return bytes(self.disk[off:off + n])

    def program(self, off, data):
        self.writes += 1
        self.disk[off:off + len(data)] = data

    def reset(self):
        self.resets += 1
        return True

    def close(self):
        self.closed += 1


class Edl:
    def wait(self):
        return True


class Recover(unittest.TestCase):
    def setUp(self):
        self.disk = make_disk(PARTS)
        for lba in range(100, 3900, 7):
            self.disk[lba * SEC:lba * SEC + 4] = lba.to_bytes(4, "little")
        self.folder = Path(tempfile.mkdtemp()) / "cap"
        takecapture.take(Dev(self.disk), self.folder, DISK_SECTORS * SEC, "test", chunk=1 << 19)
        self.original = bytes(self.disk)

    def recover(self, dev):
        ui = Ui([])
        ui.progress = ui.progress_end = lambda *a: None
        r = anyfw.Recover(None, ui, Edl(), self.folder, None, "", 0, 0, session_factory=lambda unit: dev).run()
        return r, ui

    def test_puts_the_written_partitions_back(self):
        dev = Dev(bytearray(self.disk))
        for lba in (310, 905, 950, 1001, 2000):              # super, vbmeta_b, metadata, misc, userdata changed
            dev.disk[lba * SEC:lba * SEC + 8] = b"BOOKEDOS"
        ok, ui = self.recover(dev)
        self.assertTrue(ok, ui.lines)
        self.assertEqual(bytes(dev.disk), self.original)
        self.assertEqual(dev.resets, 1)
        self.assertEqual(dev.writes, 5)

    def test_refuses_when_a_partition_it_never_writes_changed(self):
        dev = Dev(bytearray(self.disk))
        dev.disk[150 * SEC] ^= 1                              # boot_a differs
        dev.disk[310 * SEC:310 * SEC + 8] = b"BOOKEDOS"
        ok, ui = self.recover(dev)
        self.assertFalse(ok)
        self.assertEqual(dev.resets, 0)                       # something was written: never restarted
        self.assertTrue(any("differs from the backup" in l for l in ui.lines), ui.lines)


if __name__ == "__main__":
    unittest.main()


class ReinstallCheckRecord(unittest.TestCase):
    """A reinstall over BookedOS finds the earlier install's check in misc; admission accepts only that, exactly."""

    def test_an_earlier_install_check_is_ours_and_nothing_else_is(self):
        import hashlib
        import devstate as D
        import install as I
        n = bytes(range(16))
        reg = bytearray(4096)
        ch = I.challenge_block(n, "2026120201", "_b")
        reg[:len(ch)] = ch
        self.assertTrue(D.install_check_record(bytes(reg)))
        code = I.answer_code(n, "2026120201", "_b", True)
        body = b"BKOSRES1" + n + I._f("2026120201", 64) + I._f("_b", 4) + b"\x01" + code.encode()
        reg[0x800:0x800 + len(body) + 32] = body + hashlib.sha256(body).digest()
        self.assertTrue(D.install_check_record(bytes(reg)))
        stray = bytearray(reg); stray[3000] = 7
        self.assertFalse(D.install_check_record(bytes(stray)))
        damaged = bytearray(reg); damaged[10] ^= 1
        self.assertFalse(D.install_check_record(bytes(damaged)))
        other = bytearray(reg); other[0x800 + 8] ^= 1   # an answer to another nonce
        self.assertFalse(D.install_check_record(bytes(other)))
        self.assertFalse(D.install_check_record(bytes(4096)))
