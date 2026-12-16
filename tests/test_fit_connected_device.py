"""Fit EQ for the connected USB/Bluetooth EQ device: the combo entry, shelves, Send to device, the DeviceTab signal."""
import textwrap
import unittest

from tests.test_audio_and_ui import _run_qt_script
from tests.test_device_tab import HEADER

EXTRA = r"""
from squigmatch.devices import DeviceProfile
from squigmatch.hwpeq.model import DeviceInfo, Slot
from squigmatch import squig

def fake(name="Fake DAC", types=("PK", "LSC", "HSC"), writable=True, family="fiio", key="k1", bands=5, gain=6.0):
    return DeviceInfo(key=key, vid=1, pid=2, product=name, family=family, model=name,
                      profile=DeviceProfile(name, max_bands=bands, gain_min=-gain, gain_max=gain, q_max=4.0),
                      types=types, slots=(Slot(1, "USER1", writable),), disabled_slot=None, pregain_range=(-10.0, 0.0))

def ws_of(w):
    return w.workspaces[squig.KIND_IEM]
"""


class FitConnectedDeviceTests(unittest.TestCase):
    def _check(self, body):
        r = _run_qt_script(HEADER + EXTRA + textwrap.dedent(body) + "\nprint('OK')\nsys.stdout.flush(); sys.stderr.flush()\n")
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_entry_appears_selected_and_sets_limits(self):
        self._check("""
            w = MainWindow(); ws = ws_of(w)
            n = ws.device_combo.count()
            ws.set_connected_device(fake())
            assert ws.device_combo.count() == n + 1
            assert ws.device_combo.itemText(0) == "Fake DAC (connected)"
            assert ws.device_combo.currentIndex() == 0
            assert ws._device().name == "Fake DAC"
            assert ws.bands_spin.maximum() == 5, ws.bands_spin.maximum()
            assert ws.boost_spin.maximum() == 6.0 and ws.cut_spin.minimum() == -6.0 and ws.q_spin.maximum() == 4.0
            assert ws.shelves_chk.isEnabled() and ws._device_index("Fake DAC") == 0
            ws.set_connected_device(fake(bands=7))        # update in place, not a second entry
            assert ws.device_combo.count() == n + 1 and ws.bands_spin.maximum() == 7
        """)

    def test_disconnect_restores_previous_selection(self):
        self._check("""
            w = MainWindow(); ws = ws_of(w)
            ws.device_combo.setCurrentIndex(2)
            before = ws._device().name; n = ws.device_combo.count()
            ws.set_connected_device(fake())
            ws.set_connected_device(None)
            assert ws.device_combo.count() == n and ws._device().name == before
            assert ws.bands_spin.maximum() == min(100, ws._device().max_bands)
            ws.set_connected_device(fake()); ws.device_combo.setCurrentIndex(1)   # user moved away, then it leaves
            ws.set_connected_device(None)
            assert ws.device_combo.count() == n
        """)

    def test_shelves_need_lsc_and_hsc(self):
        self._check("""
            w = MainWindow(); ws = ws_of(w)
            ws.shelves_chk.setChecked(True)
            ws.set_connected_device(fake(types=("PK",)))
            assert not ws.shelves_chk.isEnabled() and not ws.shelves_chk.isChecked()
            ws.device_combo.setCurrentIndex(1)
            assert ws.shelves_chk.isEnabled() and ws.shelves_chk.isChecked()
            ws.device_combo.setCurrentIndex(0)
            assert not ws.shelves_chk.isEnabled()
            ws.set_connected_device(fake(types=("PK", "LSC")))      # one shelf type is not enough
            assert not ws.shelves_chk.isEnabled()
            ws.set_connected_device(None)
            assert ws.shelves_chk.isEnabled() and ws.shelves_chk.isChecked()
        """)

    def test_send_button(self):
        self._check("""
            from squigmatch.dsp import PEQFilter
            w = MainWindow(); ws = ws_of(w)
            calls = []
            w.device_tab.write_fit = lambda kind: calls.append(kind)
            assert ws.send_btn.isHidden()
            ws.base_filters = [PEQFilter("PK", 1000.0, 2.0, 1.0)]
            ws._update_send_btn()
            assert ws.send_btn.isHidden()                       # a fit, but no connected device
            ws.set_connected_device(fake())
            assert not ws.send_btn.isHidden()
            assert ws.send_btn.toolTip() == "Write this fit to Fake DAC (shows a preview first)"
            ws.send_btn.click()
            assert calls == [squig.KIND_IEM] and w.tabs.currentWidget() is w.device_tab
            ws.device_combo.setCurrentIndex(1)
            assert ws.send_btn.isHidden()
            ws.device_combo.setCurrentIndex(0); ws.base_filters = []; ws._update_send_btn()
            assert ws.send_btn.isHidden()                       # connected, but no fit yet
        """)

    def test_signal_and_unsupported_or_readonly_never_appear(self):
        self._check("""
            got = []
            w, tab, sim = make([entry(KA15)])
            tab.connected_changed.connect(got.append)
            loaded(tab)
            assert got and got[-1] is not None and got[-1].supported, got
            n = len(got)
            tab.refresh(); wait_for(lambda: not tab.busy); app.processEvents()
            assert len(got) == n, "emitted again for an unchanged device"
            w2, tab2, _ = make([entry(UNKNOWN)])
            got2 = []; tab2.connected_changed.connect(got2.append)
            tab2.show_all_chk.setChecked(True); wait_for(lambda: tab2.device_combo.count() > 0); app.processEvents()
            assert tab2.entries and not tab2.entries[0][1].supported
            assert not [g for g in got2 if g is not None], got2
            # read-only slots: the emit helper filters them out
            tab3 = tab2
            import dataclasses
            ro = dataclasses.replace(identify(KA15), slots=(Slot(1, "Preset", False),))
            tab3.entries = [(KA15, ro)]; tab3.device_combo.addItem("x"); tab3._connected_key = "zz"
            tab3.device_combo.setCurrentIndex(0)
            got2.clear(); tab3._emit_connected()
            assert got2 == [None], got2
        """)


if __name__ == "__main__":
    unittest.main()
