# SPDX-License-Identifier: AGPL-3.0-only
"""The bundled flashing tool, started the way the installer starts it (a process of its own), must print what it
logs. Restore of a backup made by an older installer, and Heal, read from those lines which tablet is connected;
from 2026-12-02 to 2026-12-05 the lines went nowhere and no test ran the real process."""
import subprocess
import sys
import threading
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent


def _bundled_tool() -> bool:
    sys.path.insert(0, str(HERE))
    try:
        import bookedos
        return (Path(bookedos.SITE) / "edlclient").is_dir()
    except Exception:
        return False
    finally:
        sys.path.remove(str(HERE))


class TheToolsOwnLines(unittest.TestCase):
    # the flashing tool is part of a built kit, not of the source: without it there is no process to run
    @unittest.skipUnless(_bundled_tool(), "no bundled flashing tool in this folder (a source checkout)")
    def test_log_lines_reach_the_installer(self):
        # a USB id no device has: the tool starts, logs, and waits; nothing is ever sent anywhere
        p = subprocess.Popen([sys.executable, str(HERE / "bookedos.py"), "--edl", "--loader=none.bin", "--vid=0x0001",
                              "--pid=0x0001", "--memory=emmc", "printgpt"],
                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT, cwd=str(HERE))
        seen = []
        got = threading.Event()

        def pump():
            for raw in p.stdout:
                seen.append(raw.decode("utf-8", "replace"))
                if seen[-1].startswith("main - "):
                    got.set()
                    return

        threading.Thread(target=pump, daemon=True).start()
        try:
            self.assertTrue(got.wait(60), "the tool logged nothing the installer can read: " + "".join(seen)[:400])
        finally:
            p.kill()
            p.wait()
            p.stdout.close()


if __name__ == "__main__":
    unittest.main()
