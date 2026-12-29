"""Tests must never contact a device plugged into the PC: showing Device EQ looks for devices and reads the first one."""
import os
import subprocess
import sys
import unittest
from pathlib import Path

from tests.test_audio_and_ui import _run_qt_script
from tests.test_settings_ui import HEADER

ROOT = Path(__file__).resolve().parents[1]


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


# the child refuses to import anything that could reach a device, so it can't touch one even if the switch is ignored
SWITCH_SCRIPT = """
import json, sys
BLOCKED = ("squigmatch.hwpeq", "hid", "bleak", "winrt", "sounddevice")

class Block:
    def find_spec(self, name, path=None, target=None):
        if any(name == b or name.startswith(b + ".") for b in BLOCKED):
            raise ImportError("a device module was imported: " + name)

sys.meta_path.insert(0, Block())
from squigmatch_mobile import bridge
assert json.loads(bridge.hw_desk_list()) == []
assert json.loads(bridge.hw_desk_list(False)) == []
assert json.loads(bridge.hw_desk_presence()) == []
loaded = [m for m in sys.modules if any(m == b or m.startswith(b + ".") for b in BLOCKED)]
assert loaded == [], loaded
print("OK")
"""


class NoDeviceSwitchTests(unittest.TestCase):
    def test_the_desktop_bridge_looks_for_nothing_and_loads_no_device_code(self):
        r = subprocess.run([sys.executable, "-c", SWITCH_SCRIPT], cwd=ROOT, capture_output=True, text=True,
                           timeout=60, env={**os.environ, "SQUIGMATCH_NO_DEVICE_SCAN": "1"})
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout)


if __name__ == "__main__":
    unittest.main()
