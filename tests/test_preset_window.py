"""The Preset library window: library operations, search, online discovery (with fake indexes, no network), opening
presets in the EQ editor, import and export.

The Qt checks run in subprocesses (like tests/test_eq_editor.py), offscreen, with SQUIGMATCH_HOME pointed at a temp
folder so the real presets file, settings and caches are never touched.
"""
import textwrap
import unittest

from tests.test_audio_and_ui import _run_qt_script

HEADER = r"""
import os, sys, tempfile
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp(prefix="sm-preset-window-")
"""

# Fake online indexes in the shapes the real downloads have (OPRA: typed records; AutoEq: INDEX.md lines).
FAKES = r"""
import json, time
from squigmatch import online_presets as op

def _rec(kind, rid, data):
    return json.dumps({"type": kind, "id": rid, "data": data})

OPRA = [
    _rec("vendor", "v1", {"name": "HIFIMAN"}),
    _rec("product", "p1", {"name": "Ananda Stealth", "subtype": "in_ear", "vendor_id": "v1"}),
    _rec("eq", "e1", {"product_id": "p1", "author": "oratory1990", "details": "Harman target",
                      "parameters": {"gain_db": -4.6, "bands": [
                          {"type": "low_shelf", "frequency": 105, "gain_db": 2.0, "q": 0.7},
                          {"type": "peak_dip", "frequency": 1000, "gain_db": -3.0, "q": 1.2}]}}),
    _rec("product", "p2", {"name": "HE1000", "subtype": "over_the_ear", "vendor_id": "v1"}),
    _rec("eq", "e2", {"product_id": "p2", "author": "crinacle", "details": "",
                      "parameters": {"gain_db": -2.0, "bands": [
                          {"type": "peak_dip", "frequency": 3000, "gain_db": 4.0, "q": 1.0}]}}),
]
AUTOEQ = ("- [HIFIMAN Ananda Stealth](./oratory1990/in-ear/HIFIMAN%20Ananda%20Stealth) by oratory1990 on 711\n"
          "- [Sennheiser HD 650](./oratory1990/over-ear/Sennheiser%20HD%20650) by oratory1990 on 5128\n")
PARAMETRIC = "Preamp: -4.6 dB\nFilter 1: ON LS Fc 105 Hz Gain 2.0 dB Q 0.70\nFilter 2: ON PK Fc 1000 Hz Gain -3.0 dB Q 1.20\n"
op.download_opra_lines = lambda: OPRA
op.download_autoeq_index_text = lambda: AUTOEQ
op.download_text = lambda url: PARAMETRIC

def wait_for(app, cond, secs=20):
    end = time.time() + secs
    while time.time() < end:
        app.processEvents()
        if cond():
            return
        time.sleep(0.01)
    raise AssertionError("timed out waiting for the window")

def titles(pw):
    from squigmatch.ui.preset_window import ROLE_FIELDS
    return [pw.results.item(i).data(ROLE_FIELDS)[0] for i in range(pw.results.count())]
"""


class PresetWindowTests(unittest.TestCase):
    def _check(self, body, fakes=True):
        code = HEADER + (FAKES if fakes else "") + textwrap.dedent(body)
        r = _run_qt_script(code)
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_library_tabs_search_and_actions(self):
        self._check("""
            from PySide6.QtWidgets import QApplication, QInputDialog, QMessageBox, QPushButton
            app = QApplication(sys.argv)
            from squigmatch.ui import preset_window as pwmod
            from squigmatch.ui.main_window import MainWindow
            from squigmatch.ui.preset_window import PresetWindow, ROLE_FIELDS
            w = MainWindow(); w.show()
            ed = w.eq_editor

            # the Presets button in the editor header opens the window (non-modal, its own top-level window)
            header_btn = [b for b in ed.findChildren(QPushButton) if b.text() == "Presets"][0]
            header_btn.click()
            pw = w.presets_window
            assert isinstance(pw, PresetWindow) and pw.isVisible() and not pw.isModal()
            assert pw.count_head.text().startswith("0 in My Library"), pw.count_head.text()
            w.presets_btn.click()                       # the corner button reuses the same window
            assert w.presets_window is pw

            # save from the editor (Tools > Save as preset...), kind guessed from the last workspace
            ed.model.add(1000, "PK", 3.0, 1.0)
            ed.refresh()
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Test EQ", True))
            ed.save_as_preset()
            assert titles(pw) == ["Test EQ"], titles(pw)           # the editor's signal reloads the open window
            assert pw.count_head.text().startswith("1 in My Library")
            assert w.eq_editor.presets.list()[0].kind == "iem"
            ed.model.add(3000, "HSC", -2.0, 0.8); ed.refresh()
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Second EQ", True))
            ed.save_as_preset()
            assert titles(pw) == ["Second EQ", "Test EQ"], titles(pw)

            def select(name):
                for i in range(pw.results.count()):
                    if pw.results.item(i).data(ROLE_FIELDS)[0] == name:
                        pw.results.setCurrentRow(i)
                        return
                raise AssertionError(f"no row {name!r}")

            # the right pane shows the curve, bands, tiles and enabled buttons for a library preset
            select("Test EQ")
            assert pw.name_lbl.text() == "Test EQ" and pw.detail.isVisible()
            assert pw.tile_preamp.value.text() == "0.0 dB" and pw.tile_filters.value.text() == "1"
            assert pw.tile_fits.value.text() == "Yes" and pw.bands_tbl.rowCount() == 1
            assert pw.open_btn.isEnabled() and pw.rename_btn.isEnabled() and not pw.save_btn.isVisible()
            assert pw.send_btn.isEnabled() and pw.send_btn.text().startswith("Send to DAC") and pw.send_btn.toolTip()

            # live search filters the local list
            pw.search.setText("second")
            assert titles(pw) == ["Second EQ"], titles(pw)
            pw.search.setText("")
            assert len(titles(pw)) == 2

            # rename
            select("Test EQ")
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Renamed", True))
            pw.rename_btn.click()
            assert titles(pw) == ["Renamed", "Second EQ"], titles(pw)

            # duplicate keeps the new copy selected
            select("Renamed")
            pw.dup_btn.click()
            assert "Renamed (copy)" in titles(pw) and pw.name_lbl.text() == "Renamed (copy)", pw.name_lbl.text()

            # favourite: the star shows in the list and the Favourites tab lists it
            select("Renamed")
            pw.fav_btn.click()
            assert pw.fav_btn.text() == "★ Favourite"
            pw.tabs.setCurrentIndex(1)
            assert titles(pw) == ["Renamed"], titles(pw)
            assert pw.results.item(0).data(ROLE_FIELDS)[3] is True
            pw.tabs.setCurrentIndex(0)

            # the kind chips filter the local list (both saved presets are IEM)
            pw.kind_seg.buttons[2].click()
            assert titles(pw) == [], titles(pw)
            pw.kind_seg.buttons[1].click()
            assert len(titles(pw)) == 3
            pw.kind_seg.buttons[0].click()

            # delete asks first; No keeps it
            select("Renamed (copy)")
            QMessageBox.question = staticmethod(lambda *a, **k: QMessageBox.StandardButton.No)
            pw.delete_btn.click()
            assert len(titles(pw)) == 3
            QMessageBox.question = staticmethod(lambda *a, **k: QMessageBox.StandardButton.Yes)
            pw.delete_btn.click()
            assert "Renamed (copy)" not in titles(pw) and len(w.eq_editor.presets.list()) == 2
            print("OK")
        """)

    def test_discover_online_with_fake_indexes(self):
        self._check("""
            from PySide6.QtWidgets import QApplication
            app = QApplication(sys.argv)
            from squigmatch.ui.main_window import MainWindow
            from squigmatch.ui.preset_window import ONLINE, ROLE_FIELDS
            w = MainWindow(); w.show()
            w.open_presets(); pw = w.presets_window
            pw.tabs.setCurrentIndex(ONLINE)
            assert pw.source_seg.isVisible() and pw.search_btn.isVisible()
            assert pw.results.count() == 0 and "Search AutoEQ" in pw.count_lbl.text()

            pw.search.setText("stealth")
            pw.search_btn.click()
            wait_for(app, lambda: pw.results.count() == 2)
            assert sorted(titles(pw)) == ["HIFIMAN Ananda Stealth", "HIFIMAN Ananda Stealth"], titles(pw)
            # the first result is selected and its preset is downloaded for the preview
            wait_for(app, lambda: pw._shown is not None)
            assert pw.tile_preamp.value.text() == "-4.6 dB", pw.tile_preamp.value.text()
            assert pw.save_btn.isEnabled() and pw.online_note.isVisible()
            assert not pw.rename_btn.isEnabled()

            # source chips re-run the search: AutoEq only, then OPRA only
            pw.source_seg.buttons[1].click()
            wait_for(app, lambda: pw.results.count() == 1 and pw.results.item(0).data(ROLE_FIELDS)[2] == "AutoEQ")
            pw.source_seg.buttons[2].click()
            wait_for(app, lambda: pw.results.count() == 1 and pw.results.item(0).data(ROLE_FIELDS)[2] == "OPRA")
            pw.source_seg.buttons[0].click()
            wait_for(app, lambda: pw.results.count() == 2)

            # kind chips: nothing with "stealth" is headphones; both are IEMs
            pw.kind_seg.buttons[2].click()
            wait_for(app, lambda: pw.results.count() == 0)
            assert "No results" in pw.count_lbl.text(), pw.count_lbl.text()
            pw.kind_seg.buttons[1].click()
            wait_for(app, lambda: pw.results.count() == 2)

            # HE1000 is an OPRA headphone
            pw.kind_seg.buttons[0].click()
            pw.search.setText("HE1000")
            pw.search_btn.click()
            wait_for(app, lambda: pw.results.count() == 1)
            pw.kind_seg.buttons[2].click()
            wait_for(app, lambda: pw.results.count() == 1)
            assert pw.results.item(0).data(ROLE_FIELDS)[0] == "HIFIMAN HE1000"

            # an empty query is refused without a search
            pw.search.setText("   ")
            pw.search_btn.click()
            assert "Type a name" in pw.status_lbl.text()
            print("OK")
        """)

    def test_send_to_dac_loads_editor_switches_tab_and_starts_write(self):
        self._check("""
            from PySide6.QtWidgets import QApplication, QInputDialog
            app = QApplication(sys.argv)
            from squigmatch.ui.main_window import MainWindow
            from squigmatch.ui.preset_window import MY, ROLE_FIELDS
            w = MainWindow(); w.show()
            ed = w.eq_editor
            ed.model.add(1000, "PK", 3.0, 1.0); ed.refresh()
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Send me", True))
            ed.save_as_preset()
            ed.model.reset(); ed.refresh()
            w.open_presets(); pw = w.presets_window
            assert pw.send_btn.text().startswith("Send to DAC")
            pw.search.setText("zzz-no-match")
            assert not pw.send_btn.isEnabled(), "nothing selected"
            pw.search.setText("")
            pw.results.setCurrentRow(0)
            assert pw.send_btn.isEnabled() and pw.send_btn.toolTip()

            # with a (fake) device tab: loads the editor, switches to Device EQ, starts the write handler
            calls = []
            w.device_tab.write_editor = lambda: calls.append([(b.fc, b.gain) for b in ed.model.bands])
            w.device_tab.info = lambda: type("I", (), {"supported": True})()
            pw.send_btn.click()
            assert w.tabs.currentWidget() is w.device_tab
            assert calls == [[(1000.0, 3.0)]], calls
            ed.undo()
            assert ed.model.bands == [], "the load is one undo step"

            # no supported device: Device EQ still shows, with a message, and nothing is written
            calls.clear()
            w.device_tab.info = lambda: None
            w.tabs.setCurrentWidget(ed)
            pw.send_btn.click()
            assert w.tabs.currentWidget() is w.device_tab and not calls
            assert "ready to write" in w.device_tab.status_lbl.text(), w.device_tab.status_lbl.text()
            assert [(b.fc, b.gain) for b in ed.model.bands] == [(1000.0, 3.0)]
            print("OK")
        """)

    def test_open_in_editor_saves_online_copies_and_loads_bands(self):
        self._check("""
            from PySide6.QtWidgets import QApplication
            app = QApplication(sys.argv)
            from squigmatch.manual_eq import MAX_BANDS
            from squigmatch.ui.main_window import MainWindow
            from squigmatch.ui.preset_window import ONLINE, ROLE_FIELDS
            w = MainWindow(); w.show()
            ed = w.eq_editor
            w.open_presets(); pw = w.presets_window
            pw.tabs.setCurrentIndex(ONLINE)
            pw.search.setText("stealth")
            pw.search_btn.click()
            wait_for(app, lambda: pw.results.count() == 2)

            def select(source):
                for i in range(pw.results.count()):
                    if pw.results.item(i).data(ROLE_FIELDS)[2] == source:
                        pw.results.setCurrentRow(i)
                        break
                wait_for(app, lambda: pw._shown is not None)

            # AutoEq result: Open in editor saves a copy to My Library and loads the bands
            select("AutoEQ")
            pw.open_btn.click()
            assert w.tabs.currentWidget() is ed, "the EQ editor tab should be showing"
            assert [b.type for b in ed.model.bands] == ["LSC", "PK"], ed.model.bands
            assert abs(ed.model.preamp + 4.6) < 1e-9
            copies = ed.presets.list()
            assert len(copies) == 1 and copies[0].source == "autoeq" and copies[0].kind == "iem", copies
            assert "Loaded 2 bands" in ed.status_lbl.text(), ed.status_lbl.text()

            # opening the same result again does not add a second copy
            w.tabs.setCurrentIndex(0)
            pw.open_btn.click()
            assert len(ed.presets.list()) == 1

            # Save to My Library on an OPRA result keeps it without loading it
            select("OPRA")
            ed.model.reset(); ed.refresh()
            pw.save_btn.click()
            names = sorted(p.name for p in ed.presets.list())
            assert names == ["HIFIMAN Ananda Stealth", "HIFIMAN Ananda Stealth"], names
            assert ed.model.bands == [], "saving must not load the EQ"

            # a preset with more than 12 bands loads the 12 strongest, with a note
            big = {"preamp": -3.0, "bands": [{"type": "PK", "fc": 100.0 * (i + 1), "gain": float(i % 5), "q": 1.0,
                                             "enabled": True} for i in range(14)]}
            p = ed.presets.save("Big", big)
            pw.tabs.setCurrentIndex(0)                 # My Library: the local row is only listed there
            pw.reload(("local", p.id))
            pw.open_btn.click()
            assert len(ed.model.bands) == MAX_BANDS, len(ed.model.bands)
            assert "2 dropped" in ed.status_lbl.text(), ed.status_lbl.text()
            print("OK")
        """)

    def test_import_export_and_write_slot(self):
        self._check("""
            import pathlib, tempfile
            from PySide6.QtWidgets import QApplication, QFileDialog, QMessageBox
            app = QApplication(sys.argv)
            from squigmatch.presets import Library
            from squigmatch.ui.main_window import MainWindow
            from squigmatch.ui.preset_window import ROLE_FIELDS
            w = MainWindow(); w.show()
            w.open_presets(); pw = w.presets_window
            tmp = pathlib.Path(tempfile.mkdtemp())

            # import a .txt (Equalizer APO) as one preset named after the file
            src = tmp / "Imported EQ.txt"
            src.write_text("Preamp: -2.00 dB\\nFilter 1: ON PK Fc 1000 Hz Gain 3.00 dB Q 1.20\\n", encoding="utf-8")
            QFileDialog.getOpenFileName = staticmethod(lambda *a, **k: (str(src), ""))
            pw.import_file()
            assert pw.results.item(0).data(ROLE_FIELDS)[0] == "Imported EQ", pw.status_lbl.text()
            imported = w.eq_editor.presets.list()[0]
            assert imported.manual_eq().bands[0].fc == 1000 and imported.manual_eq().preamp == -2.0

            # export the whole library as JSON, then merge it into an empty library: a full roundtrip
            out = tmp / "library.json"
            QFileDialog.getSaveFileName = staticmethod(lambda *a, **k: (str(out), ""))
            pw.export_library("all")
            text = out.read_text(encoding="utf-8")
            other = Library(tmp / "other.json")
            result = other.import_library(text)
            assert result["added"] == len(w.eq_editor.presets.list()) == len(other.list()), result
            assert other.list()[0].eq == w.eq_editor.presets.list()[0].eq

            # favourites export holds only the favourites (none yet: an empty list)
            fav = tmp / "fav.json"
            QFileDialog.getSaveFileName = staticmethod(lambda *a, **k: (str(fav), ""))
            pw.export_library("favourites")
            assert '"presets": []' in fav.read_text(encoding="utf-8")

            # APO export of one preset is the model's own text
            apo = tmp / "apo.txt"
            QFileDialog.getSaveFileName = staticmethod(lambda *a, **k: (str(apo), ""))
            pw.export_preset("apo")
            assert "Preamp: -2.00 dB" in apo.read_text(encoding="utf-8")

            # a file that is neither .txt nor .json is refused with a message
            QMessageBox.warning = staticmethod(lambda *a, **k: print("WARN", a[2], flush=True))
            bad = tmp / "notes.md"
            bad.write_text("hi", encoding="utf-8")
            QFileDialog.getOpenFileName = staticmethod(lambda *a, **k: (str(bad), ""))
            pw.import_file()
            assert "Choose a .txt file" in pw.status_lbl.text(), pw.status_lbl.text()
            print("OK")
        """, fakes=False)


if __name__ == "__main__":
    unittest.main()
