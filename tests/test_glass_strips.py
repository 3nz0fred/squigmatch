"""D1b: text that sits straight on the Glass backdrop goes on frosted strips (run in a subprocess: it builds the
real main window in Glass, which must not leak style state into other tests)."""
import textwrap
import unittest

from tests.test_audio_and_ui import _run_qt_script
from tests.test_settings_ui import HEADER


class StripTests(unittest.TestCase):
    def test_text_rows_on_the_window_are_glass_strips_in_glass(self):
        r = _run_qt_script(HEADER + textwrap.dedent("""
            from PyQt6.QtWidgets import QPushButton
            us.save_style("glass")
            win = MainWindow()
            assert style.is_glass()
            tab_bar = win.tabs.tabBar()
            assert tab_bar.objectName() == "glassStrip"          # a pill around the tabs, not a square box

            def strip_of(w):
                while w is not None and w.objectName() != "glassStrip":
                    w = w.parentWidget()
                return w
            for kind in ("iem", "headphone"):
                ws = win.workspaces[kind]
                lib = next(b for b in ws.findChildren(QPushButton) if b.text().endswith("library…"))
                reindex = next(b for b in ws.findChildren(QPushButton) if b.text() == "Re-index")
                bar = ws.norm_combo.parentWidget()               # the toolbar is one bar of its own (QFrame#toolbar)
                assert bar.objectName() == "toolbar" and lib.parentWidget() is bar and reindex.parentWidget() is bar
                assert strip_of(lib) is None
                assert strip_of(ws.status_lbl) is not None and strip_of(ws.status_lbl) is strip_of(ws.progress)
            ct = win.compare_tab
            for w in (ct.rig_lbl, ct.converter_btn, ct.note_lbl):
                assert strip_of(w) is not None, w
            assert strip_of(ct.rig_lbl) is strip_of(ct.converter_btn) and strip_of(ct.note_lbl) is not strip_of(ct.rig_lbl)
            assert ct.rig_lbl.property("glassPill") is True, "status labels carry the pill marker"
            ws0 = win.workspaces["iem"]
            ws0._refresh()
            assert not ws0.rig_warn.text() and ws0.rig_warn.property("glassPill") is False, "no pill without a message"
            assert ct.norm_combo.parentWidget().objectName() == "toolbar" and ct.norm_combo.parentWidget() is ct.channel_combo.parentWidget()
            assert strip_of(ct.use_source_btn) is not None and strip_of(ct.norm_combo) is None
            win.close()
            print("OK")
        """))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout)

    def test_strips_change_nothing_in_current(self):
        r = _run_qt_script(HEADER + textwrap.dedent("""
            from PyQt6.QtGui import QColor
            us.save_style("current")
            win = MainWindow()
            win.resize(1200, 800); win.show()
            for _ in range(10): app.processEvents()
            ws = win.workspaces["iem"]
            strip = ws.progress.parentWidget()
            assert strip.objectName() == "glassStrip" and strip.layout().contentsMargins().left() == 0
            img = win.grab().toImage()
            c = img.pixelColor(strip.mapTo(win, strip.rect().center()).x(), strip.mapTo(win, strip.rect().topLeft()).y() + 1)
            assert QColor(c).name().upper() == style.BG.upper(), (c.name(), style.BG)    # no fill, no edge
            win.close()
            print("OK")
        """))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout)

    def test_conditional_rows_take_no_room_while_empty_and_show_with_their_widgets(self):
        r = _run_qt_script(HEADER + textwrap.dedent("""
            us.save_style("glass")
            win = MainWindow()
            win.resize(1400, 900); win.show()
            for _ in range(10): app.processEvents()
            ct = win.compare_tab
            def strip_of(w):
                while w is not None and w.objectName() != "glassStrip":
                    w = w.parentWidget()
                return w
            rig, note = strip_of(ct.rig_lbl), strip_of(ct.note_lbl)
            assert not rig.isVisible() and not note.isVisible()
            win.tabs.setCurrentWidget(ct)
            for _ in range(10): app.processEvents()
            assert not rig.isVisible() and not note.isVisible(), "hidden children: no empty strip"
            ct.note_lbl.setText("A note"); ct.note_lbl.setVisible(True)
            for _ in range(10): app.processEvents()
            assert note.isVisible() and not rig.isVisible()
            ct.rig_lbl.setText("Rig warning"); ct.rig_lbl.setVisible(True)
            for _ in range(10): app.processEvents()
            assert rig.isVisible()
            ct.rig_lbl.setVisible(False); ct.converter_btn.setVisible(False)
            for _ in range(10): app.processEvents()
            assert not rig.isVisible()
            win.close()
            print("OK")
        """))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout)
