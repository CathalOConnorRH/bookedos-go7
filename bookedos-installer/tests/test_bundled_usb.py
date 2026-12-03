# SPDX-License-Identifier: AGPL-3.0-only
"""The jobs that open USB in the installer's own process find the libusb in this folder, on a Mac with none of its own
(2026-12-02: a user's 1.1.3 install stopped at "NoBackendError: No backend available"; the maintainer's Mac had a libusb of its own)."""
import inspect
import os
import subprocess
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(HERE))
import bookedos  # noqa: E402

PROBE = r"""
import sys; sys.path.insert(0, sys.argv[1]); import bookedos as b
sys.path.insert(0, str(b.SITE))
import usb.libloader as ll
class P:
    @staticmethod
    def machine(): return "x86_64"   # pyusb's search of the usual package folders off: a Mac with no libusb installed
ll.platform = P
if sys.argv[2] == "prepared": b.prepare_usb()
import usb.core
try:
    list(usb.core.find(find_all=True, idVendor=0x05c6, idProduct=0x9008)); print("ok")
except Exception as e:
    print(type(e).__name__)
"""


class BundledUsb(unittest.TestCase):
    def test_usb_is_prepared_after_the_files_check_and_before_any_job(self):
        src = inspect.getsource(bookedos.Env.check)
        self.assertLess(src.index("self.payload_intact()"), src.index("self.prepare_usb()"))
        self.assertLess(src.index("self.prepare_usb()"), src.index("self.usb_ready()"))

    @unittest.skipUnless(sys.platform == "darwin" and bookedos.LIBUSB_MACOS.exists() and (bookedos.SITE / "usb").is_dir(),
                         "macOS with the bundled runtime staged")
    def test_a_mac_without_libusb_uses_the_bundled_one(self):
        env = dict(os.environ, DYLD_FALLBACK_LIBRARY_PATH="/var/empty")
        run = lambda mode: subprocess.run([sys.executable, "-I", "-c", PROBE, str(HERE), mode], capture_output=True, text=True, env=env).stdout.strip()
        self.assertEqual(run("bare"), "NoBackendError")   # the case the user hit, reproduced
        self.assertEqual(run("prepared"), "ok")


if __name__ == "__main__":
    unittest.main()
