"""Tests must never contact a device plugged into the PC: showing Device EQ looks for devices and reads the first one."""
import unittest

from tests.test_audio_and_ui import _run_qt_script
from tests.test_settings_ui import HEADER


class NoRealDevicesTests(unittest.TestCase):
    def test_showing_device_eq_never_scans_or_opens(self):
        r = _run_qt_script(HEADER + """
from squigmatch.hwpeq import discovery
from squigmatch.ui import device_tab
calls = []
discovery.list_all_desktop = lambda *a, **k: calls.append("scan") or []
if hasattr(discovery, "list_presence_desktop"):
    discovery.list_presence_desktop = lambda *a, **k: calls.append("presence") or []
device_tab.open_device = lambda *a, **k: calls.append("open")
win = MainWindow()
win.show()
win.tabs.setCurrentWidget(win.device_tab)
assert win.device_tab.isVisible()
wait_for(lambda: win.device_tab._scanned, 5)
win.device_tab.refresh()
wait_for(lambda: not win.device_tab.busy, 5)
assert win.device_tab._scanned and calls == [], calls
print("OK", flush=True)
os._exit(0)
""")
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout)


if __name__ == "__main__":
    unittest.main()
