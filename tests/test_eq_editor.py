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
            from PyQt6.QtWidgets import QApplication
            app = QApplication(sys.argv)
            from squigmatch.ui.main_window import MainWindow
            from squigmatch.manual_eq import MAX_BANDS
            w = MainWindow(); w.show()
            ed = w.eq_editor
            assert w.tabs.tabText(2) == "EQ editor" and w.tabs.widget(2) is ed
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

    def test_load_from_fit_paste_export_and_persistence(self):
        self._check("""
            from PyQt6.QtGui import QGuiApplication
            from PyQt6.QtWidgets import QApplication, QFileDialog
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
            from PyQt6.QtWidgets import QApplication, QInputDialog, QMessageBox
            app = QApplication(sys.argv)
            from squigmatch.ui import workspace as wsmod
            from squigmatch.ui.main_window import MainWindow
            apo = pathlib.Path(os.environ["SQUIGMATCH_HOME"]) / "apo_config"
            apo.mkdir()
            (apo / "config.txt").write_bytes(b"Preamp: -2 dB\\r\\n")
            wsmod.APO_CONFIG_DIRS = (apo,)
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Editor test", True))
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
