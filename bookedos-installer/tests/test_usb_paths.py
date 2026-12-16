# SPDX-License-Identifier: AGPL-3.0-only
"""Installer 3.6: every way USB could still fail on a user's computer says why, and the cases the 2026-12-03 reviews
found are handled: a library that exists but does not load, a USB check that stalls, a failed setup in the installer's
own process, a refused interface claim, a device that refuses its serial string, Windows on ARM, a device Windows lists
before the USB library does, and the Linux access rule."""
import io
import os
import subprocess
import sys
import tempfile
import types
import unittest
from pathlib import Path
from unittest.mock import patch

HERE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE))
import bookedos as B   # noqa: E402
import session as S    # noqa: E402

STAGED = (B.SITE / "usb").is_dir() and (B.SITE / "edlclient").is_dir()


class Quiet(B.Ui):
    def __init__(self, answers=()):
        super().__init__(stream=io.StringIO(), colour=False)
        self.answers = list(answers)

    def ask(self, prompt, default=None):
        return self.answers.pop(0) if self.answers else (default if default is not None else "")

    @property
    def text(self):
        return self.out.getvalue()


class Color7Routing(unittest.TestCase):
    def test_upgrade_uses_default_android17_package_or_explicit_package(self):
        import color7

        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            default = root / "downloads" / "goc7" / "bringup" / color7.ANDROID17_PACKAGE
            default.mkdir(parents=True)
            with patch.object(B, "ROOT", root / "bookedos-installer"), patch.object(B, "color7_job", return_value=0) as job:
                self.assertEqual(B.main(["--color7-upgrade", "backup", "loader"]), 0)
                job.assert_called_once_with(Path("backup"), Path("loader"), default, None, write=True, upgrading=True)
                job.reset_mock()
                self.assertEqual(B.main(["--color7-upgrade", "backup", "package", "loader"]), 0)
                job.assert_called_once_with(Path("backup"), Path("loader"), Path("package"), None, write=True, upgrading=True)
                job.reset_mock()
                self.assertEqual(B.main(["--color7-install", "backup", "loader", "support"]), 0)
                job.assert_called_once_with(Path("backup"), Path("loader"), default, Path("support"),
                                            write=True, upgrading=False)
                job.reset_mock()
                self.assertEqual(B.main(["--color7-backup", "backup", "loader"]), 0)
                job.assert_called_once_with(Path("backup"), Path("loader"), capturing=True)

    def test_preflight_rejects_an_unqualified_loader_before_reading_backup(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            loader = path / "loader.bin"
            loader.write_bytes(b"other loader")
            result = subprocess.run(
                [sys.executable, str(HERE / "bookedos.py"), "--color7-preflight",
                 str(path / "missing-backup"), str(path / "missing-package"), str(loader)],
                capture_output=True, text=True,
            )
        self.assertEqual(result.returncode, 1)
        self.assertIn("loader does not match the qualified Go Color 7 programmer", result.stderr)

    def test_go_color_7_stops_before_reboot_or_cable_fallback(self):
        ui = Quiet()
        calls = []

        def adb(args):
            calls.append(args)
            return {
                "devices": "List of devices attached\nABC123\tdevice\n",
                "ro.product.brand": "onyx\n",
                "ro.product.model": "GoColor7\n",
            }.get(args[-1], "")

        edl = B.Edl(B.Env(ui, dry_run=True), ui, adb_runner=adb)
        edl.present = lambda: {"adb": ["18d1:4ee2"]}
        self.assertFalse(edl.wait(timeout=30, cable_after=0))
        self.assertFalse(any(args[-2:] == ["reboot", "edl"] for args in calls))
        self.assertIn("--go-color-7", ui.text)
        self.assertNotIn("Press and HOLD the cable", ui.text)


class Swap:
    """Set attributes for one test and put them back."""

    def __init__(self, *triples):
        self.triples, self.saved = triples, []

    def __enter__(self):
        for obj, name, value in self.triples:
            self.saved.append((obj, name, getattr(obj, name, None), hasattr(obj, name)))
            setattr(obj, name, value)
        return self

    def __exit__(self, *exc):
        for obj, name, value, had in reversed(self.saved):
            if had:
                setattr(obj, name, value)
            else:
                delattr(obj, name)
        return False


EDL_FINDER = r"""
import sys; sys.path.insert(0, sys.argv[1]); import bookedos as b
sys.path.insert(0, str(b.SITE))
import usb.libloader as ll
class P:
    @staticmethod
    def machine(): return "x86_64"   # pyusb's search of the usual package folders off: a Mac with no libusb installed
ll.platform = P
b.prepare_usb()
from edlclient.Library.Connection import usblib
u = usblib.usb_class(portconfig=[[0x05c6, 0x9008, -1]])
print(repr(b.USB_SETUP_ERROR), u.backend is not None and u.backend.lib._name == str(b.LIBUSB_MACOS))
"""


class Library(unittest.TestCase):
    @unittest.skipUnless(sys.platform == "darwin" and B.LIBUSB_MACOS.exists() and STAGED, "macOS with the runtime staged")
    def test_the_edl_tools_own_lookup_gets_the_bundled_library(self):
        env = dict(os.environ, DYLD_FALLBACK_LIBRARY_PATH="/var/empty")
        out = subprocess.run([sys.executable, "-I", "-c", EDL_FINDER, str(HERE)], capture_output=True, text=True,
                             env=env).stdout.strip().splitlines()[-1]
        self.assertEqual(out, "'' True")

    @unittest.skipUnless(sys.platform == "darwin", "the macOS library path")
    def test_missing_and_not_loading_are_told_apart(self):
        with tempfile.TemporaryDirectory() as td:
            with Swap((B, "LIBUSB_MACOS", Path(td) / "libusb-1.0.dylib")):
                d = B.usb_library_detail()
                self.assertTrue(d["missing"], d)
                (Path(td) / "libusb-1.0.dylib").write_bytes(b"not a library")
                d = B.usb_library_detail()
                self.assertFalse(d["missing"], d)
                self.assertIn("did not load", d["detail"])
                self.assertIn("-bit Python", d["detail"])


class Readiness(unittest.TestCase):
    def ready(self, probe, setup="", os_name="darwin"):
        ui = Quiet()
        env = B.Env(ui)
        env.os = os_name   # the advice differs per system; each case says which (review item 7)
        probed = []
        env.usb_probe = lambda: probed.append(1) or probe
        self.probed = probed
        with Swap((B, "USB_SETUP_ERROR", setup)):
            ok = env.usb_ready()
        return ok, ui.text

    def test_a_library_that_does_not_load_is_not_called_an_incomplete_folder(self):
        ok, t = self.ready({"error": "nolibusb", "missing": False, "detail": "libusb-1.0.dylib did not load: x"})
        self.assertFalse(ok)
        self.assertIn("did not load: x", t)
        self.assertNotIn("download it again", t)
        self.assertIn("logs folder", t)

    def test_a_missing_library_asks_for_a_fresh_download(self):
        ok, t = self.ready({"error": "nolibusb", "missing": True, "detail": "libusb-1.0.dylib is not in this folder"})
        self.assertFalse(ok)
        self.assertIn("download it again", t)

    def test_a_failed_setup_in_this_process_stops_even_when_the_helper_works(self):
        ok, t = self.ready({"edl": False, "dump": False, "adb": []}, {"missing": False, "detail": "set up failed: boom"})
        self.assertFalse(ok)
        self.assertIn("boom", t)

    def test_a_known_setup_failure_is_shown_without_waiting_on_the_probe(self):
        ok, t = self.ready({"error": "timeout"}, {"missing": False, "detail": "libusb did not load: why"})
        self.assertFalse(ok)
        self.assertIn("did not load: why", t)
        self.assertNotIn("within a minute", t)
        self.assertEqual(self.probed, [])

    def test_linux_gets_the_package_manager_advice(self):
        ok, t = self.ready({"error": "nolibusb", "missing": False, "detail": "no libusb-1.0 is installed"}, os_name="linux")
        self.assertFalse(ok)
        self.assertIn("sudo apt install libusb-1.0-0", t)

    def test_a_damaged_folder_never_loads_its_usb_library(self):
        ui = Quiet()
        env = B.Env(ui)
        called = []
        env.folder_writable = lambda: True
        env.payload_intact = lambda: False
        env.prepare_usb = lambda: called.append("prepare")
        env.usb_probe = lambda: called.append("probe") or {}
        self.assertFalse(env.check())
        self.assertEqual(called, [])

    def test_a_stalled_usb_check_is_a_message_not_a_crash(self):
        def stall(*a, **kw):
            raise subprocess.TimeoutExpired("probe", 60)
        with Swap((B.subprocess, "run", stall)):
            self.assertEqual(B.Env(Quiet()).usb_probe(), {"error": "timeout"})
        ok, t = self.ready({"error": "timeout"})
        self.assertFalse(ok)
        self.assertIn("no answer within a minute", t)


@unittest.skipUnless(STAGED, "the bundled USB packages are not staged")
class Guards(unittest.TestCase):
    def setUp(self):
        if str(B.SITE) not in sys.path:
            sys.path.insert(0, str(B.SITE))
        S.usb_guards()
        S.CLAIM_ERRORS.clear()

    def test_a_refused_claim_is_remembered_and_named(self):
        import usb.util
        with self.assertRaises(Exception):
            usb.util.claim_interface(object(), 0)
        self.assertTrue(S.CLAIM_ERRORS)
        self.assertIn("flashing interface was refused", S.claim_note())
        S.CLAIM_ERRORS.clear()
        self.assertEqual(S.claim_note(), "")

    def test_a_refused_serial_string_reads_as_none(self):
        import usb.core
        import usb.util

        def refuse(*a, **kw):
            raise usb.core.USBError("Pipe error")
        dev = types.SimpleNamespace(_serial_number=None, iSerialNumber=3)
        with Swap((usb.util, "get_string", refuse)):
            self.assertIsNone(usb.core.Device.serial_number.fget(dev))

    def test_the_guards_go_in_once(self):
        import usb.util
        first = usb.util.claim_interface
        S.usb_guards()
        self.assertIs(usb.util.claim_interface, first)


class Windows(unittest.TestCase):
    def test_arm_windows_starts_the_x64_python(self):
        bat = (B.ROOT / "Start on Windows.bat").read_text()
        self.assertIn('set "ARCH=amd64"', bat)
        for line in bat.splitlines():
            if 'set "ARCH=arm64"' in line:
                self.assertIn('if not exist "%SRC%payload\\python\\windows-amd64\\python.exe"', line)

    def test_device_manager_answers_are_told_apart(self):
        for out, want in (("", "absent"), ("present:\n", "none"), ("present:WinUSB\n", "winusb"),
                          ("present:a\npresent:b\n", "many")):
            done = types.SimpleNamespace(returncode=0, stdout=out)
            with Swap((B.subprocess, "run", lambda *a, **kw: done)):
                self.assertEqual(B.Edl.windows_edl_driver(), want, out)
        self.assertEqual(B.windows_driver_advice(1, "absent"), "ask")
        self.assertEqual(B.windows_driver_advice(1, "many"), "many")

    def wait_with(self, probes, driver):
        ui = Quiet()
        env = B.Env(ui, dry_run=True)
        env.os = "win32"
        e = B.Edl(env, ui, runner=lambda *a: (0, ""))
        seq = list(probes)
        e.present = lambda: seq.pop(0) if len(seq) > 1 else seq[0]
        e.windows_edl_driver = driver
        helped = []
        e.access_help = lambda error, edl_count=1, driver="ask": helped.append(error)
        clock = types.SimpleNamespace(t=0.0)

        def now():
            clock.t += 5
            return clock.t
        with Swap((B, "time", types.SimpleNamespace(time=now, sleep=lambda s: None, strftime=B.time.strftime))):
            ok = e.wait(timeout=120, cable_after=10_000)
        return ok, helped, ui.text

    def test_two_devices_where_the_usb_library_sees_one_are_not_accepted(self):
        ok, helped, t = self.wait_with([{"edl": True, "edl_access": True, "edl_count": 1, "dump": False, "adb": []}],
                                       lambda: "many")
        self.assertFalse(ok)
        self.assertIn("more than one device is in EDL mode", t)

    def test_the_driver_steps_are_shown_once_per_wait(self):
        hidden = {"edl": False, "dump": False, "adb": []}
        denied = {"edl": True, "edl_access": False, "edl_count": 1, "dump": False, "adb": []}
        ok, helped, t = self.wait_with([hidden, hidden, hidden, hidden, denied], lambda: "none")
        self.assertFalse(ok)
        self.assertEqual(len(helped), 1, helped)

    def test_a_device_windows_lists_without_a_driver_gets_the_driver_steps(self):
        ui = Quiet()
        env = B.Env(ui, dry_run=True)
        env.os = "win32"
        e = B.Edl(env, ui, runner=lambda *a: (0, ""))
        e.present = lambda: {"edl": False, "dump": False, "adb": []}
        e.windows_edl_driver = lambda: "none"
        helped = []
        e.access_help = lambda error, edl_count=1, driver="ask": helped.append(error)
        clock = types.SimpleNamespace(t=0.0)

        def now():
            clock.t += 5
            return clock.t
        with Swap((B, "time", types.SimpleNamespace(time=now, sleep=lambda s: None, strftime=B.time.strftime))):
            self.assertFalse(e.wait(timeout=120, cable_after=10_000))
        self.assertEqual(len(helped), 1, helped)
        self.assertIn("driver: none", helped[0])


class Linux(unittest.TestCase):
    def test_a_commented_rule_does_not_count(self):
        with tempfile.TemporaryDirectory() as td:
            f = Path(td) / "50-x.rules"
            f.write_text('# SUBSYSTEMS=="usb", ATTRS{idVendor}=="05c6", ATTRS{idProduct}=="9008", TAG+="uaccess"\n')
            self.assertFalse(B.Env.linux_rule_present(Path(td)))
            f.write_text('SUBSYSTEMS=="usb", ATTRS{idVendor}=="05C6", ATTRS{idProduct}=="9008", TAG+="uaccess"\n')
            self.assertTrue(B.Env.linux_rule_present(Path(td)))

    def test_the_rule_path_is_an_argument_not_shell_text(self):
        ran = []
        ui = Quiet(answers=["y"])
        env = B.Env(ui)
        odd = Path("/home/x/Mike's kit/payload/51-edl.rules")
        with Swap((B, "UDEV_RULE", odd), (B.os, "geteuid", lambda: 1000),
                  (B.subprocess, "run", lambda argv, **kw: ran.append(argv) or types.SimpleNamespace(returncode=0))):
            self.assertTrue(env.linux_rule_ok(denied=True))
        self.assertEqual(ran[0], ["sudo", "install", "-m", "644", str(odd), "/etc/udev/rules.d/51-edl.rules"])
        self.assertTrue(all("sh" not in a[1:2] for a in ran))

    def test_a_rule_with_the_values_swapped_does_not_count(self):
        with tempfile.TemporaryDirectory() as td:
            (Path(td) / "50-x.rules").write_text('SUBSYSTEMS=="usb", ATTRS{idVendor}=="9008", ATTRS{idProduct}=="05c6", MODE="0666"\n')
            self.assertFalse(B.Env.linux_rule_present(Path(td)))
            (Path(td) / "50-x.rules").write_text('SUBSYSTEMS=="usb", ATTRS{idProduct}=="9008", ATTRS{idVendor}=="05c6", MODE="0666"\n')
            self.assertTrue(B.Env.linux_rule_present(Path(td)))

    def test_no_sudo_is_a_message_not_a_crash(self):
        def missing(argv, **kw):
            raise FileNotFoundError(2, "No such file or directory", "sudo")
        ui = Quiet(answers=["y"])
        with Swap((B.os, "geteuid", lambda: 1000), (B.subprocess, "run", missing)):
            self.assertFalse(B.Env(ui).linux_rule_ok(denied=True))
        self.assertIn("as root, run", ui.text)

    def test_declining_the_rule_does_not_stop_a_computer_that_already_has_access(self):
        ui = Quiet(answers=["n"])
        env = B.Env(ui)
        env.os = "linux"
        env.usb_probe = lambda: {"edl": False, "dump": False, "adb": []}
        with Swap((B, "USB_SETUP_ERROR", ""), (B.os, "geteuid", lambda: 1000),
                  (B.Env, "linux_rule_present", staticmethod(lambda rules=None: False))):
            self.assertTrue(env.usb_ready())
        self.assertIn("USB ready", ui.text)


class Reset(unittest.TestCase):
    def test_a_stalled_reset_reads_as_a_failed_one(self):
        def stall(*a, **kw):
            raise subprocess.TimeoutExpired("reset", 60)
        ui = Quiet()
        e = B.Edl(B.Env(ui, dry_run=True), ui, runner=lambda *a: (0, ""))
        with Swap((B.subprocess, "run", stall)):
            self.assertFalse(e.usb_reset())


if __name__ == "__main__":
    unittest.main()
