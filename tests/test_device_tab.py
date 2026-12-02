"""The Device EQ tab, offscreen and without hardware: a simulated FiiO behind injected discover/open_transport.

Qt checks run in a subprocess (like tests/test_preset_window.py) with SQUIGMATCH_HOME on a temp folder.
"""
import textwrap
import unittest

from tests.test_audio_and_ui import _run_qt_script

HEADER = r"""
import os, sys, tempfile, time
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp(prefix="sm-device-tab-")
from PyQt6.QtWidgets import QApplication, QMessageBox
app = QApplication(sys.argv)
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from squigmatch.hwpeq.model import HwBand, HwEq
from tests.hwpeq_sim import SimFiio, candidate
from squigmatch.ui.main_window import MainWindow
from squigmatch.ui.device_tab import DeviceTab

def wait_for(cond, secs=20):
    end = time.time() + secs
    while time.time() < end:
        app.processEvents()
        if cond():
            return
        time.sleep(0.01)
    raise AssertionError("timed out")

def idle(tab):
    wait_for(lambda: not tab.busy)

KA15 = candidate()
UNKNOWN = candidate(vid=0x1234, pid=0x5678, product="Mystery Dongle")
BANDS = [HwBand("PK", 100.0, 3.0, 1.0), HwBand("PK", 1000.0, -2.0, 1.0)]

def make(discover_result, sim=None, **kw):
    sim = sim or SimFiio(bands=BANDS, pregain=-3.0)
    w = MainWindow()
    tab = DeviceTab(w.eq_editor, w.workspaces, discover=lambda: discover_result,
                    open_transport=lambda cand: FakeTransport(sim), poll_ms=0, **kw)
    return w, tab, sim

def entry(c):
    return (c, identify(c))

def loaded(tab):
    tab.refresh()
    wait_for(lambda: tab.dev_list.count() > 0)
    wait_for(lambda: tab.current is not None and not tab.busy)
"""


class DeviceTabTests(unittest.TestCase):
    def _check(self, body):
        r = _run_qt_script(HEADER + textwrap.dedent(body))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_device_listed_and_read_fills_table(self):
        self._check("""
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            assert tab.dev_list.count() == 1 and "FiiO KA15" in tab.dev_list.item(0).text()
            assert tab.bands_tbl.rowCount() == 2
            assert tab.bands_tbl.item(0, 2).text() == "100 Hz" and tab.bands_tbl.item(1, 3).text() == "-2.0 dB"
            assert any("active" in tab.slot_list.item(i).text() for i in range(tab.slot_list.count()))
            assert "Device EQ" in [w.tabs.tabText(i) for i in range(w.tabs.count())]
            rep = tab.device_report()
            assert "FiiO KA15" in rep and "2972:0104" in rep.upper(), rep
            print("OK")
        """)

    def test_write_editor_to_slot_after_confirm(self):
        self._check("""
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            ed = w.eq_editor
            ed.model.reset()
            ed.model.add(2000.0, "PK", 4.0, 1.5)
            asked = []
            def yes(parent, title, text, *a, **k):
                asked.append(text)
                return QMessageBox.StandardButton.Yes
            QMessageBox.question = staticmethod(yes)
            QMessageBox.warning = staticmethod(lambda *a, **k: asked.append("WARN " + str(a[2])))
            calls = []
            from squigmatch.hwpeq import service
            real = service.write_with_backup
            def spy(drv, info, eq, slot):
                calls.append((info.model, eq, slot))
                return real(drv, info, eq, slot)
            service.write_with_backup = spy
            tab.slot_list.setCurrentRow(0)
            tab.write_editor(); app.processEvents()
            assert "read-only" in tab.status_lbl.text() and not asked, tab.status_lbl.text()
            tab.slot_list.setCurrentRow([s.writable for s in tab.info().slots].index(True))
            slot = tab.selected_slot()
            tab.write_editor()
            wait_for(lambda: len(calls) == 1 and not tab.busy)
            assert "FiiO KA15" in asked[0] and slot.name in asked[0], asked
            model, eq, sid = calls[0]
            assert sid == slot.id and [(b.fc, b.gain) for b in eq.bands] == [(2000.0, 4.0)], eq
            assert not any(a.startswith("WARN") for a in asked), asked
            assert "checked" in tab.status_lbl.text(), tab.status_lbl.text()
            assert tab.bands_tbl.rowCount() == 1 and tab.bands_tbl.item(0, 2).text() == "2000 Hz"
            QMessageBox.question = staticmethod(lambda *a, **k: QMessageBox.StandardButton.No)
            tab.write_editor()
            app.processEvents()
            assert len(calls) == 1 and tab.status_lbl.text() == "Nothing was written."
            print("OK")
        """)

    def test_copy_paste_open_in_editor_and_restore(self):
        self._check("""
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            QMessageBox.question = staticmethod(lambda *a, **k: QMessageBox.StandardButton.Yes)
            QMessageBox.warning = staticmethod(lambda *a, **k: None)
            tab.copy_eq()
            assert tab.clipboard is not None and len(tab.clipboard.bands) == 2
            tab.open_in_editor()
            assert [b.fc for b in w.eq_editor.model.bands] == [100.0, 1000.0]
            ed = w.eq_editor
            ed.model.reset()
            ed.model.add(500.0, "PK", 3.0, 1.0)
            tab.write_editor(); idle(tab)
            assert tab.bands_tbl.rowCount() == 1
            tab.paste_eq(); idle(tab)
            assert tab.bands_tbl.rowCount() == 2 and "checked" in tab.status_lbl.text(), tab.status_lbl.text()
            tab.restore(); idle(tab)
            assert tab.bands_tbl.rowCount() == 1 and "Restored" in tab.status_lbl.text(), tab.status_lbl.text()
            print("OK")
        """)

    def test_unsupported_device_shows_reason(self):
        self._check("""
            w, tab, sim = make([entry(UNKNOWN)])
            tab.refresh()
            wait_for(lambda: tab.dev_list.count() > 0)
            text = tab.dev_list.item(0).text()
            assert "not supported" in text and "1234:5678" in text, text
            assert "Not supported" in tab.reason_lbl.text()
            assert not tab.write_editor_btn.isEnabled() and not tab.read_btn.isEnabled()
            assert tab.current is None
            print("OK")
        """)

    def test_hidapi_missing_message_and_device_errors(self):
        self._check("""
            w, tab, sim = make([entry(KA15)], hid_available=lambda: False)
            tab.refresh(); app.processEvents()
            assert "hidapi" in tab.status_lbl.text() and not tab.hid_lbl.isHidden()
            assert tab.dev_list.count() == 0 and not tab.refresh_btn.isEnabled()
            shown = []
            QMessageBox.warning = staticmethod(lambda *a, **k: shown.append(a[2]))
            silent = DeviceTab(w.eq_editor, w.workspaces, discover=lambda: [entry(KA15)],
                               open_transport=lambda c: FakeTransport(lambda rid, p: []), poll_ms=0)
            silent.refresh()
            wait_for(lambda: shown and not silent.busy, 60)
            assert "device" in shown[0].lower() or "answer" in shown[0].lower(), shown
            print("OK")
        """)

    def test_slot_rename_is_stored_per_device(self):
        self._check("""
            from PyQt6.QtWidgets import QInputDialog
            w, tab, sim = make([entry(KA15)])
            loaded(tab)
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Jazz", True))
            tab.slot_list.setCurrentRow(1)
            tab.rename()
            assert "Jazz" in tab.slot_list.item(1).text()
            from squigmatch.ui import device_tab as dt
            assert dt.load_slot_names()[tab.info().key]
            print("OK")
        """)


if __name__ == "__main__":
    unittest.main()
