"""The manual EQ editor tab: editing through the inspector, the three band views, limits, undo, presets of text,
loading from a fit, export, persistence and pushing to Equalizer APO.

The Qt checks run in subprocesses (like the other GUI tests here), offscreen, with SQUIGMATCH_HOME pointed at a
temp folder so the real settings file and the real Equalizer APO folder are never touched.
"""
import textwrap
import unittest

from tests.test_audio_and_ui import _run_qt_script

HEADER = r"""
import os, sys, tempfile
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp(prefix="sm-eq-editor-")
"""


class EqEditorTests(unittest.TestCase):
    def _check(self, body):
        r = _run_qt_script(HEADER + textwrap.dedent(body))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_tab_inspector_views_limits_and_undo(self):
        self._check("""
            from PySide6.QtWidgets import QApplication
            app = QApplication(sys.argv)
            from squigmatch.ui.main_window import MainWindow
            from squigmatch.manual_eq import MAX_BANDS
            w = MainWindow(); w.show()
            ed = w.eq_editor
            assert w.tabs.tabText(3) == "EQ editor" and w.tabs.widget(3) is ed and w.tabs.tabText(2) == "Compare"
            assert ed.model.bands == [] and ed.selected == -1

            ed.add_band()
            assert len(ed.model.bands) == 1 and ed.selected == 0
            # inspector: typed values are committed on editing finished
            ed.gain_spin.spin.setValue(4.5); ed.gain_spin.spin.editingFinished.emit()
            assert abs(ed.model.bands[0].gain - 4.5) < 1e-9, ed.model.bands[0]
            ed.fc_spin.spin.setValue(3000); ed.fc_spin.spin.editingFinished.emit()
            assert ed.model.bands[0].fc == 3000
            ed.shape_combo.setCurrentIndex(1); ed.shape_combo.activated.emit(1)
            assert ed.model.bands[0].type == "LSC"
            ed.shape_combo.setCurrentIndex(0); ed.shape_combo.activated.emit(0)
            ed._step("q", 0.05)                                  # the +/- buttons
            assert abs(ed.model.bands[0].q - 1.05) < 1e-9
            ed.bypass_switch.setChecked(True)
            assert ed.model.bands[0].enabled is False
            ed.bypass_switch.setChecked(False)
            assert ed.model.bands[0].enabled is True
            assert ed.inspector.isEnabled()

            # the three views reflect the edit
            assert ed._cards[0].gain_lbl.text() == "+4.5 dB", ed._cards[0].gain_lbl.text()
            assert ed._faders[0]["slider"].value() == 45
            assert ed.table.item(0, 3).text() == "4.5" and ed.table.item(0, 2).text() == "3000"
            ed.table.item(0, 2).setText("2500")                  # editing the table edits the model
            assert ed.model.bands[0].fc == 2500, ed.model.bands[0]
            ed._faders[0]["slider"].setValue(-30)              # and so does a fader
            assert abs(ed.model.bands[0].gain + 3.0) < 1e-9
            ed.knob_value(0, "gain", 2.0)                       # and a knob
            assert ed._cards[0].gain_lbl.text() == "+2.0 dB"
            assert ed.count_lbl.text() == "1 band · 1 enabled", ed.count_lbl.text()

            # undo / redo: each change was one step
            ed.undo(); assert abs(ed.model.bands[0].gain + 3.0) < 1e-9   # the knob turn
            ed.redo(); assert abs(ed.model.bands[0].gain - 2.0) < 1e-9
            assert ed.undo_btn.isEnabled()

            # a drag on the graph is one undo step, however many moves it has
            before = len(ed.model._undo)
            ed.graph.drag_started.emit()
            for k in range(20):
                ed._drag_band(0, 1000 + 10 * k, 1.0 + 0.1 * k)
            ed.graph.drag_finished.emit()
            assert len(ed.model._undo) == before + 1, (before, len(ed.model._undo))
            assert abs(ed.model.bands[0].gain - 2.9) < 1e-6

            # 12-band limit: Add is disabled, and the model refuses a 13th
            while len(ed.model.bands) < MAX_BANDS:
                ed.add_band()
            assert len(ed.model.bands) == MAX_BANDS
            assert not ed.add_btn.isEnabled() and "at most 12" in ed.add_btn.toolTip()
            ed.add_band()
            assert len(ed.model.bands) == MAX_BANDS
            assert ed.count_lbl.text().startswith("12 bands")

            # selection, duplicate and delete from the menu actions
            ed.select(3); ed.remove_band(3)
            assert len(ed.model.bands) == MAX_BANDS - 1 and ed.selected == 3
            ed.undo(); assert len(ed.model.bands) == MAX_BANDS

            # clipping: a loud band clips; Avoid clipping clears the warning
            ed.model.reset(); ed.refresh()
            ed.add_band(); ed.model.set_field(0, "gain", 8.0); ed.refresh()
            assert not ed.clip_lbl.isHidden() and "Clipping risk" in ed.clip_lbl.text()
            ed.avoid_clipping()
            assert ed.clip_lbl.isHidden(), ed.clip_lbl.text()
            assert ed.model.preamp <= -7.9
            print("OK")
        """)

    def test_add_remove_remember_and_gap_placement(self):
        self._check("""
            from PySide6.QtWidgets import QApplication
            app = QApplication(sys.argv)
            from squigmatch.ui.eq_editor import largest_gap_fc
            from squigmatch.ui.main_window import MainWindow
            w = MainWindow(); w.show()
            ed = w.eq_editor
            assert largest_gap_fc([]) == 1000.0
            assert 20 < largest_gap_fc([1000]) < 1000 and abs(largest_gap_fc([1000]) - 141.4) < 1.0   # widest side: 20..1000
            # brand-new bands fill the widest gaps (0 dB, Q 1) instead of all landing at 1 kHz
            for _ in range(5):
                ed.add_band()
            fcs = sorted(b.fc for b in ed.model.bands)
            assert len(set(round(f) for f in fcs)) == 5, fcs
            assert all(b.gain == 0.0 and b.q == 1.0 and b.type == "PK" for b in ed.model.bands)
            for a, b in zip(fcs, fcs[1:]):
                assert b / a > 1.2, fcs
            # remove a tweaked band: Add band brings it back with the same values, as one undo step
            ed.model.set_field(2, "gain", 5.5); ed.model.set_field(2, "q", 2.5); ed.model.set_field(2, "type", "HSC")
            ed.model.set_field(2, "enabled", False)
            gone = ed.model.bands[2]
            gone = (gone.type, gone.fc, gone.gain, gone.q, gone.enabled)
            ed.refresh()
            n_undo = len(ed.model._undo)
            ed.remove_band(2)
            assert len(ed.model.bands) == 4 and len(ed.model._undo) == n_undo + 1
            ed.add_band()
            b = ed.model.bands[ed.selected]                     # back in its frequency-sorted place, selected
            assert (b.type, b.fc, b.gain, b.q, b.enabled) == gone, (b, gone)
            assert ed.selected == 2
            assert len(ed.model._undo) == n_undo + 2
            ed.undo(); assert len(ed.model.bands) == 4
            # two removed: the newest comes back first; one that now collides is skipped
            ed.remove_band(0)
            ed.remove_band(0)
            assert len(ed.model.bands) == 2
            ed.model.add(ed._removed[-1].fc * 1.05, "PK", 0.0, 1.0)         # within 1/6 octave of the newest
            ed.refresh()
            older = ed._removed[-2]
            ed.add_band()
            assert abs(ed.model.bands[ed.selected].fc - older.fc) < 1e-9, (ed.model.bands, older)
            print("OK")
        """)

    def test_reset_restore_and_band_reset(self):
        self._check("""
            from PySide6.QtWidgets import QApplication, QMessageBox
            app = QApplication(sys.argv)
            asked = []
            def question(*a, **k):
                asked.append(a[1]); return QMessageBox.StandardButton.Yes
            QMessageBox.question = staticmethod(question)
            from squigmatch.manual_eq import ManualEq
            from squigmatch.ui.main_window import MainWindow
            w = MainWindow(); w.show()
            ed = w.eq_editor
            assert not ed.restore_btn.isEnabled()                    # nothing differs at start
            text = "Preamp: -4.00 dB\\nFilter 1: ON PK Fc 100 Hz Gain 3.00 dB Q 1.20\\nFilter 2: ON HS Fc 8000 Hz Gain -2.5 dB Q 0.70\\n"
            from PySide6.QtGui import QGuiApplication
            QGuiApplication.clipboard().setText(text)
            ed.paste()                                               # a load: this is what Restore brings back
            loaded = ed.model.to_dict()
            assert not ed.restore_btn.isEnabled()
            ed.knob_value(0, "gain", 7.0); ed.end_edit() if ed._txn else None
            ed.model.set_field(1, "fc", 5000); ed.model.add(900, "PK", 2.0, 1.0); ed.model.set_preamp(-1.0); ed.refresh()
            assert ed.restore_btn.isEnabled()
            n = len(ed.model._undo)
            ed.restore_loaded()
            assert ed.model.to_dict() == loaded and len(ed.model._undo) == n + 1
            assert not ed.restore_btn.isEnabled()
            ed.undo()
            assert ed.model.bands[0].gain == 7.0 and len(ed.model.bands) == 3 and ed.restore_btn.isEnabled()

            # per-band reset: gain 0 and Q 1, frequency and shape stay, one undo step
            ed.model.set_field(1, "q", 4.0); ed.model.set_field(1, "gain", -5.0); ed.refresh()
            fc, kind = ed.model.bands[1].fc, ed.model.bands[1].type
            assert ed._cards[1].reset_btn.isEnabled()
            n = len(ed.model._undo)
            ed._cards[1].reset_btn.click()
            b = ed.model.bands[1]
            assert (b.gain, b.q, b.fc, b.type) == (0.0, 1.0, fc, kind) and len(ed.model._undo) == n + 1
            assert not ed._cards[1].reset_btn.isEnabled()

            # Reset (all bands) asks first and is one undo step; Cancel changes nothing. It keeps the band count
            # and resets everything: flat enabled peaks spread low to high, preamp 0 dB
            ed.model.set_field(2, "enabled", False); ed.model.set_field(0, "type", "HSC"); ed.refresh()
            before = ed.model.to_dict()
            QMessageBox.question = staticmethod(lambda *a, **k: QMessageBox.StandardButton.No)
            ed.reset_btn.click()
            assert ed.model.to_dict() == before
            QMessageBox.question = staticmethod(question)
            n = len(ed.model._undo)
            ed.reset_btn.click()
            assert asked and len(ed.model._undo) == n + 1
            from squigmatch.manual_eq import spread_bands
            assert ed.model.bands == spread_bands(3) and ed.model.preamp == 0.0, ed.model.bands
            assert all(b.gain == 0.0 and b.enabled and b.type == "PK" for b in ed.model.bands)
            fcs = [b.fc for b in ed.model.bands]
            assert fcs == sorted(fcs) and fcs[0] < 100 and fcs[-1] > 5000, fcs
            assert "Reset 3 bands" in ed.status_lbl.text(), ed.status_lbl.text()
            ed.undo(); assert ed.model.to_dict() == before

            # the old gain/Q-only reset is a Tools item: frequencies and shapes stay
            acts = {a.text(): a for a in ed.tools_btn.menu().actions() if a.text()}
            n = len(ed.model._undo)
            acts["Zero all gains (keep frequencies)"].trigger()
            assert len(ed.model._undo) == n + 1
            assert all(b.gain == 0.0 and b.q == 1.0 for b in ed.model.bands) and ed.model.preamp == 0.0
            assert [b.fc for b in ed.model.bands] == [x["fc"] for x in before["bands"]]
            assert [b.type for b in ed.model.bands] == [x["type"] for x in before["bands"]]
            ed.undo(); assert ed.model.to_dict() == before
            # the buttons exist with tooltips and shortcuts in them
            assert "Ctrl+Z" in ed.undo_btn.toolTip() and "Ctrl+Y" in ed.redo_btn.toolTip()
            assert all(x.toolTip() for x in (ed.restore_btn, ed.reset_btn, ed._cards[0].reset_btn))
            print("OK")
        """)

    def test_sorted_add_and_clear_all_bring_back(self):
        self._check("""
            from PySide6.QtWidgets import QApplication
            app = QApplication(sys.argv)
            from squigmatch.ui.main_window import MainWindow
            w = MainWindow(); w.show()
            ed = w.eq_editor
            for fc, g in ((100, 1.0), (3000, 2.0), (500, -3.0)):    # the user's own (unsorted) order is kept
                ed.model.add(fc, "PK", g, 1.0)
            ed.refresh()
            # double-click on the graph: inserted before the first higher band, and selected
            ed._add_at(1000.0, 4.0)
            assert [b.fc for b in ed.model.bands] == [100, 1000, 3000, 500], ed.model.bands
            assert ed.selected == 1
            ed.model.sort(); ed.refresh()
            ed.add_band()                                            # a new band also lands in order
            fcs = [b.fc for b in ed.model.bands]
            assert fcs == sorted(fcs) and len(fcs) == 5 and ed.model.bands[ed.selected].gain == 0.0, fcs
            assert len(ed._cards) == 5 and [c.fc_lbl.text() for c in ed._cards] == [f"{f:.0f}" for f in fcs]

            # Clear all, then Add band brings the bands back one at a time, lowest first, in order, as they were
            ed.model.set_field(3, "q", 3.0); ed.model.set_field(3, "type", "HSC"); ed.refresh()
            old = [(b.type, b.fc, b.gain, b.q, b.enabled) for b in ed.model.bands]
            n = len(ed.model._undo)
            acts = {a.text(): a for a in ed.tools_btn.menu().actions() if a.text()}
            acts["Clear all bands (no bands, preamp 0 dB)"].trigger()
            assert ed.model.bands == [] and len(ed.model._undo) == n + 1 and "Cleared 5 bands" in ed.status_lbl.text()
            got = []
            for k in range(5):
                ed.add_band()
                b = ed.model.bands[ed.selected]
                got.append((b.type, b.fc, b.gain, b.q, b.enabled))
                fcs = [x.fc for x in ed.model.bands]
                assert fcs == sorted(fcs), fcs
            assert got == old, (got, old)                             # lowest first, with their old settings
            assert [(b.type, b.fc, b.gain, b.q, b.enabled) for b in ed.model.bands] == old
            ed.add_band()                                             # then brand-new bands again
            assert len(ed.model.bands) == 6 and ed.model.bands[ed.selected].gain == 0.0
            # Clear all is one undo step and the bands' colours follow the frequency order
            acts["Clear all bands (no bands, preamp 0 dB)"].trigger(); ed.undo()
            assert len(ed.model.bands) == 6
            from squigmatch import band_colours as bc
            cols = [ed.colour(i) for i in range(6)]
            assert len(set(cols)) == 6
            ls = [bc.lightness(c) for c in cols]
            assert ls == sorted(ls), ls                              # sorted bands: darker to lighter
            assert ed._cards[0].badge._colour == cols[0] and ed._faders[5].badge._colour == cols[5]
            print("OK")
        """)

    def test_colour_schemes_picker_and_persistence(self):
        self._check("""
            from PySide6.QtWidgets import QApplication, QInputDialog
            app = QApplication(sys.argv)
            from squigmatch import band_colours as bc
            from squigmatch.ui.main_window import MainWindow
            w = MainWindow(); w.show()
            ed = w.eq_editor
            pk = ed.colour_picker
            names = [pk.combo.itemData(i) for i in range(pk.combo.count()) if pk.combo.itemData(i)]
            assert names[:len(bc.BUILTIN_SCHEMES)] == list(bc.BUILTIN_SCHEMES) and "__edit__" in names, names
            assert pk.current_name() == bc.DEFAULT_SCHEME
            for fc in (8000, 50, 900):                               # list order != frequency order
                ed.model.add(fc, "PK", 1.0, 1.0)
            ed.refresh()
            cols = [ed.colour(i) for i in range(3)]
            assert bc.lightness(cols[1]) < bc.lightness(cols[2]) < bc.lightness(cols[0]), cols   # by rank
            # a scheme change recolours cards, faders, graph labels and the inspector badge
            pk.choose("Ocean")
            new = [ed.colour(i) for i in range(3)]
            assert new != cols and new == bc.colours_by_rank(bc.BUILTIN_SCHEMES["Ocean"], [8000, 50, 900])
            assert ed._cards[1].gain_knob.colour == new[1] and ed._faders[2].badge._colour == new[2]
            assert ed.graph._label_state[0][2] == new[0]
            # a drag that moves a band past another keeps colours until the drag ends
            ed.begin_edit(); ed._drag_band(1, 20000.0, 0.0)
            assert ed.colour(1) == new[1]
            ed.end_edit()
            assert ed.colour(1) == bc.colours_by_rank(bc.BUILTIN_SCHEMES["Ocean"], [8000, 20000, 900])[1]
            # custom stops, then save them under a name; both persist
            assert pk.set_custom(["#FF0000", "#0000FF", "#00FF00"])
            assert pk.current_name() == bc.CUSTOM and pk.stops == ("#FF0000", "#0000FF", "#00FF00")
            import random
            rs = pk.randomise(rng=random.Random(5))                  # live: Custom, recoloured, never brown
            assert pk.current_name() == bc.CUSTOM and pk.stops == tuple(rs) and 2 <= len(rs) <= 4
            assert not any(bc.is_brownish(c) for c in rs)
            assert pk.set_custom(["#FF0000", "#0000FF", "#00FF00"])
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Mine", True))
            pk.save_current()
            assert pk.current_name() == "Mine" and pk.combo.findData("Mine") >= 0
            state = bc.load_state()
            assert state["scheme"] == "Mine" and state["saved"]["Mine"] == ["#FF0000", "#0000FF", "#00FF00"]
            w2 = MainWindow()
            assert w2.eq_editor.colour_picker.current_name() == "Mine"
            pk.delete("Mine")
            assert pk.current_name() == bc.DEFAULT_SCHEME and pk.combo.findData("Mine") < 0
            assert "Mine" not in bc.load_state()["saved"]
            # the swatch dialog: 2..5 stops
            from squigmatch.ui.band_colours import SwatchDialog
            d = SwatchDialog(["#112233"])
            assert len(d.stops) == 2 and not d.minus_btn.isEnabled()
            for _ in range(5):
                d._add_stop()
            assert len(d.stops) == 5 and not d.plus_btn.isEnabled() and len(d.swatches) == 5
            d.set_stop(4, "#abcdef"); assert d.stops[4] == "#ABCDEF" and d.swatches[4].colour == "#ABCDEF"
            d._remove_stop(); assert len(d.swatches) == 4
            print("OK")
        """)

    def test_load_from_fit_paste_export_and_persistence(self):
        self._check("""
            from PySide6.QtGui import QGuiApplication
            from PySide6.QtWidgets import QApplication, QFileDialog
            app = QApplication(sys.argv)
            from squigmatch import dsp
            from squigmatch.dsp import PEQFilter
            from squigmatch.manual_eq import ManualEq
            from squigmatch.ui import ui_settings
            from squigmatch.ui.main_window import MainWindow
            w = MainWindow(); w.show()
            ed = w.eq_editor

            # load from an IEM fit
            ws = w.workspaces["iem"]
            ws.base_filters = [PEQFilter("PK", 100, 3.0, 1.0), PEQFilter("LSC", 60, -2.0, 0.7)]
            ws.prefs = ws.prefs   # keep the workspace's own preferences
            ed.load_fit("iem")
            filters = ws.active_filters()
            assert [b.type for b in ed.model.bands] == [f.type for f in filters], ed.model.bands
            assert abs(ed.model.preamp - dsp.preamp_for(filters)) < 1e-9
            ed.undo(); assert ed.model.bands == []                        # one undo step
            ws.base_filters = [PEQFilter("PK", 100 * (i + 1), 1.0 + i, 1.0) for i in range(14)]
            ed.load_fit("iem")
            assert len(ed.model.bands) == 12 and "dropped" in ed.status_lbl.text(), ed.status_lbl.text()
            ws.base_filters = []
            ed.load_fit("headphone")
            assert "No headphone fit" in ed.status_lbl.text()

            # paste from the clipboard
            text = "Preamp: -4.00 dB\\nFilter 1: ON PK Fc 1000 Hz Gain 3.00 dB Q 1.20\\nFilter 2: OFF LS Fc 80 Hz Gain -2.5 dB Q 0.70\\n"
            QGuiApplication.clipboard().setText(text)
            ed.paste()
            assert ed.model.preamp == -4.0 and len(ed.model.bands) == 2
            assert ed.model.bands[1].enabled is False and ed.model.bands[1].type == "LSC"

            # copy and export produce the model's own text
            expected = ed.model.to_apo_text()
            acts = {a.text(): a for a in ed.tools_btn.menu().actions() if a.text()}
            acts["Copy as APO text"].trigger()
            assert QGuiApplication.clipboard().text() == expected
            import tempfile, pathlib
            out = pathlib.Path(tempfile.mkdtemp()) / "export.txt"
            QFileDialog.getSaveFileName = staticmethod(lambda *a, **k: (str(out), "Text (*.txt)"))
            acts["Export APO…"].trigger()
            assert out.read_text(encoding="utf-8") == expected
            assert ManualEq.from_text(out.read_text(encoding="utf-8"))[0].to_dict() == ed.model.to_dict()

            # the editor state is saved to ui.json and restored by a new window
            ed.save_now()
            saved = ui_settings.load_ui()["manual_eq"]
            assert saved == ed.model.to_dict()
            w2 = MainWindow()
            assert w2.eq_editor.model.to_dict() == saved
            # a damaged entry starts an empty editor instead of failing
            data = ui_settings.load_ui(); data["manual_eq"] = {"bands": "oops"}; ui_settings.save_ui(data)
            w3 = MainWindow()
            assert w3.eq_editor.model.bands == []
            print("OK")
        """)

    def test_push_to_apo_writes_profile_into_a_temp_folder(self):
        self._check("""
            import pathlib
            from PySide6.QtWidgets import QApplication, QInputDialog, QMessageBox
            app = QApplication(sys.argv)
            from squigmatch.ui import workspace as wsmod
            from squigmatch.ui.main_window import MainWindow
            apo = pathlib.Path(os.environ["SQUIGMATCH_HOME"]) / "apo_config"
            apo.mkdir()
            (apo / "config.txt").write_bytes(b"Preamp: -2 dB\\r\\n")
            wsmod.APO_CONFIG_DIRS = (apo,)
            wsmod._push_dialog = lambda parent, default_name, outputs, assignments: ("Editor test", "")
            wsmod.apo_outputs.list_outputs = lambda *a, **k: []
            QMessageBox.question = staticmethod(lambda *a, **k: QMessageBox.StandardButton.Yes)
            QMessageBox.warning = staticmethod(lambda *a, **k: print("WARN", a[1], flush=True))
            QMessageBox.critical = staticmethod(lambda *a, **k: print("CRIT", a[1], flush=True))
            from squigmatch.manual_eq import ManualEq
            w = MainWindow(); w.show()
            ed = w.eq_editor
            ed.model.reset(); ed.model.set_preamp(-3.0)
            ed.model.add(1000, "PK", 4.0, 1.0)
            ed.refresh()
            ed.push()
            target = apo / "Editor test.txt"
            assert target.exists(), list(apo.iterdir())
            text = target.read_text(encoding="utf-8")
            assert "Preamp: -3.00 dB" in text and "Filter 1: ON PK Fc 1000 Hz Gain 4.00 dB Q 1.000" in text, text
            assert "Editor test.txt" in (apo / "config.txt").read_text(encoding="utf-8")
            assert "Active in Equalizer APO: Editor test.txt" in ed.status_lbl.text(), ed.status_lbl.text()
            print("OK")
        """)


if __name__ == "__main__":
    unittest.main()


class GrabSliderTests(unittest.TestCase):
    def test_fader_grabs_anywhere_fine_drag_and_double_click(self):
        r = _run_qt_script(HEADER + textwrap.dedent("""
            from PySide6.QtCore import QPoint, QPointF, Qt
            from PySide6.QtTest import QTest
            from PySide6.QtWidgets import QApplication
            app = QApplication(sys.argv)
            from squigmatch.ui.main_window import MainWindow
            w = MainWindow(); w.show()
            ed = w.eq_editor
            ed.add_band(); ed._show_view(1); app.processEvents()
            s = ed._faders[0]["slider"]
            s.resize(48, 240); app.processEvents()
            assert s.value() == 0
            steps = len(ed.model._undo)
            # a press near the top (nowhere near the 0 dB handle in the middle) jumps there, a drag follows
            QTest.mousePress(s, Qt.MouseButton.LeftButton, pos=QPoint(40, 12))
            top = ed.model.bands[0].gain
            assert top > 10, top
            QTest.mouseMove(s, QPoint(5, 60))
            QTest.mouseRelease(s, Qt.MouseButton.LeftButton, pos=QPoint(5, 60))
            mid = ed.model.bands[0].gain
            assert 0 < mid < top, (mid, top)
            assert len(ed.model._undo) == steps + 1, "press + drag + release is one undo step"
            # Shift drag moves a tenth as far
            from PySide6.QtGui import QMouseEvent
            from PySide6.QtCore import QEvent
            def move(y, mods):
                p = QPointF(20, y)
                app.sendEvent(s, QMouseEvent(QEvent.Type.MouseMove, p, s.mapToGlobal(p), Qt.MouseButton.NoButton,
                                             Qt.MouseButton.LeftButton, mods))
            QTest.mousePress(s, Qt.MouseButton.LeftButton, Qt.KeyboardModifier.ShiftModifier, QPoint(20, 60))
            move(60, Qt.KeyboardModifier.ShiftModifier)
            g1 = ed.model.bands[0].gain
            move(160, Qt.KeyboardModifier.ShiftModifier)
            fine = g1 - ed.model.bands[0].gain
            QTest.mouseRelease(s, Qt.MouseButton.LeftButton, Qt.KeyboardModifier.ShiftModifier, QPoint(20, 160))
            coarse_per_100px = 2 * 30.0 * 100 / 240           # roughly, for the full ±30 dB over ~240 px
            assert 0 < fine < coarse_per_100px / 4, (fine, coarse_per_100px)
            # double-click puts it back to 0 dB
            QTest.mouseDClick(s, Qt.MouseButton.LeftButton, pos=QPoint(20, 30))
            assert ed.model.bands[0].gain == 0.0, ed.model.bands[0].gain
            print("OK")
        """))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])
