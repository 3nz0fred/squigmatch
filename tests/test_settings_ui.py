"""Settings window, themes, start-up defaults, profiles and the update check (Qt, run in a subprocess).

Like the other GUI tests, each check runs in its own offscreen process with SQUIGMATCH_HOME pointed at a temp
folder, so the real ui.json is never touched. The IEM index and GitHub are replaced by stubs.
"""
import textwrap
import unittest

from tests.test_audio_and_ui import _run_qt_script

HEADER = r"""
import os, sys, tempfile, time
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp(prefix="sm-settings-ui-")
from PyQt6.QtWidgets import QApplication, QInputDialog, QMessageBox
app = QApplication.instance() or QApplication(sys.argv)
from squigmatch import updates, squig
updates.fetch_releases = lambda timeout=15.0: []                       # never touch the network
squig.build_index = lambda force_refresh=False, progress=None, max_workers=16, kind="iem": []
from squigmatch import target_curves
target_curves.build_index = lambda *a, **k: []  # no network
from squigmatch.ui import style, ui_settings as us
from squigmatch.ui.main_window import MainWindow
from squigmatch.ui.settings_window import SettingsWindow

def wait_for(cond, timeout=15.0):
    end = time.time() + timeout
    while time.time() < end:
        app.processEvents()
        if cond():
            return True
        time.sleep(0.02)
    return False
"""

NEWER = r"""
RELEASES = [{"tag_name": "v99.0.0", "prerelease": False, "draft": False, "html_url": "https://example.test/r",
             "assets": [{"name": "SquigMatch.exe", "browser_download_url": "https://example.test/x.exe"}]}]
"""


class SettingsUiTests(unittest.TestCase):
    def _check(self, body, pre=""):
        r = _run_qt_script(HEADER + pre + textwrap.dedent(body))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_theme_stylesheets_for_all_three_themes(self):
        self._check("""
            out = []
            for name in style.THEMES:
                p = style.palette(name)
                css = style.stylesheet(p)
                assert "__CHEVRON__" in css and "None" not in css and "{c." not in css, name
                assert p["BG"] in css and p["CARD"] in css, name
                out.append(name)
            assert out == ["dark", "black", "light"], out
            from squigmatch.ui import themes
            for fam in style.THEMES:                     # the built-ins are Android's default roles
                r, q = themes.default_roles(fam), style.palette(fam)
                assert (q["BG"], q["CARD"], q["ACCENT"], q["TEXT"]) == (r["surface"], r["surfaceContainerLow"], r["primary"], r["onSurface"]), fam
            assert style.palette("black")["BG"] == "#000000"
            light = style.palette("light")
            style.set_theme("light")
            roles, chart = themes.default_roles("light"), themes.default_chart(True)
            assert style.THEME == "light" and style.BG == roles["surface"] and style.ACCENT == roles["primary"]
            assert style.TERTIARY == roles["tertiary"] and style.ERROR == roles["error"]
            assert style.TARGET == chart["target"] and style.BG != style.PALETTES["dark"]["BG"]
            assert not any(hasattr(style, k) for k in "GREEN ORANGE YELLOW RED PINK PURPLE TEAL INDIGO".split())
            assert style.SIDE_COLOUR["target"] == light["TARGET"]
            style.set_theme("black")
            assert style.BG == "#000000" and style.INK == "#FFFFFF"
            style.set_theme("dark")
            print("OK", out)
        """)

    def test_apply_sets_the_stylesheet_for_the_theme(self):
        self._check("""
            style.apply(app, "light")
            assert style.THEME == "light" and style.BG == style.palette("light")["BG"]
            assert style.palette("light")["BG"] in app.styleSheet() and style.palette("dark")["BG"] not in app.styleSheet()
            print("OK")
        """)

    def test_stored_theme_falls_back_to_dark(self):
        self._check("""
            assert us.load_theme() == "dark"
            us.set_setting("theme", "light"); assert us.load_theme() == "light"
            us.set_setting("theme", "neon"); assert us.load_theme() == "dark"
            print("OK")
        """)

    def test_style_choice_saves_and_asks_restart(self):
        self._check("""
            win = MainWindow()
            dlg = SettingsWindow(win.devices, win.workspaces["iem"], parent=win)
            asked = []
            titles = []
            dlg._ask_restart = lambda what, title="Theme saved": (asked.append(what), titles.append(title))
            assert [b.text() for b in dlg.style_seg.buttons] == ["Current", "Glass"]
            assert dlg.style_seg.current() == 0 and us.load_style() == "current"
            dlg.style_seg.clicked.emit(1)
            assert us.load_style() == "glass" and asked == ["The Glass style"], asked
            assert titles == ["Style saved"], titles
            dlg.style_seg.clicked.emit(1)
            assert asked == ["The Glass style"], "unchanged choice must not ask again"
            dlg.style_seg.clicked.emit(0)
            assert us.load_style() == "current" and asked[-1] == "The Current style", asked
            dlg.close(); win.close()
            print("OK")
        """)

    def test_restart_prompt_titles(self):
        self._check("""
            from PyQt6.QtWidgets import QMessageBox
            seen = []
            QMessageBox.exec = lambda self: seen.append((self.windowTitle(), self.text())) or 0
            win = MainWindow()
            dlg = SettingsWindow(win.devices, win.workspaces["iem"], parent=win)
            dlg.style_seg.clicked.emit(1)
            dlg._ask_restart("The Dark theme")
            assert seen == [("Style saved", "The Glass style shows when SquigMatch restarts."),
                            ("Theme saved", "The Dark theme shows when SquigMatch restarts.")], seen
            us.save_style("current")
            dlg.close(); win.close()
            print("OK")
        """)

    def test_glass_segment_disabled_without_styles_json(self):
        self._check("""
            from squigmatch.ui import glass_spec
            glass_spec.glass_values = lambda: None
            win = MainWindow()
            dlg = SettingsWindow(win.devices, win.workspaces["iem"], parent=win)
            glass_btn = dlg.style_seg.buttons[1]
            assert not glass_btn.isEnabled()
            assert glass_btn.toolTip() == "styles.json is missing or damaged"
            dlg.close(); win.close()
            print("OK")
        """)

    def test_settings_window_opens(self):
        self._check("""
            win = MainWindow()
            dlg = SettingsWindow(win.devices, win.workspaces["iem"], parent=win)
            dlg.show()
            app.processEvents()
            assert dlg.isVisible() and dlg.windowTitle() == "SquigMatch Settings"
            assert dlg.theme_seg.current() == style.THEMES.index("dark")
            assert dlg.channel_seg.current() == 0 and dlg.start_chk.isChecked()
            assert dlg.profile_list.count() == 0
            dlg._downloading = True                                # a download keeps the window open
            dlg.reject(); app.processEvents()
            assert dlg.isVisible()
            dlg._downloading = False
            dlg.reject(); app.processEvents()
            assert not dlg.isVisible()
            dlg.close()
            win.close()
            print("OK")
        """)

    def test_profiles_save_load_rename_delete(self):
        self._check("""
            win = MainWindow()
            ws = win.workspaces["iem"]
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Mine", True))
            ws.bands_spin.setValue(15)
            ws.pref_spins["tilt"].setValue(1.5)
            dlg = SettingsWindow(win.devices, ws, parent=win)
            dlg._save_profile()
            assert list(us.load_profiles()) == ["Mine"], us.load_profiles()
            ws.bands_spin.setValue(7)
            ws.pref_spins["tilt"].setValue(0.0)
            dlg.profile_list.setCurrentRow(0)
            dlg._load_profile()
            assert ws.bands_spin.value() == 15, ws.bands_spin.value()
            assert ws.pref_spins["tilt"].value() == 1.5, ws.pref_spins["tilt"].value()
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Renamed", True))
            dlg._rename_profile()
            assert list(us.load_profiles()) == ["Renamed"], us.load_profiles()
            assert dlg._selected_name() == "Renamed"
            QMessageBox.question = staticmethod(lambda *a, **k: QMessageBox.StandardButton.Yes)
            dlg._delete_profile()
            assert us.load_profiles() == {}
            dlg.close()
            win.close()
            print("OK")
        """)

    def test_defaults_saved_from_the_dialog_and_applied_at_start(self):
        self._check("""
            from squigmatch import devices
            dev = next(d for d in devices.load_devices() if d.max_bands >= 20)
            us.save_defaults({"tab": "headphone", "device": dev.name, "bands": 20, "max_out": True,
                              "shelves": False, "smooth": False})
            win = MainWindow()
            assert win.tabs.currentIndex() == 1
            for kind in ("iem", "headphone"):
                ws = win.workspaces[kind]
                assert ws.device_combo.currentData().name == dev.name, kind
                assert ws.bands_spin.value() == 20, kind
                assert ws.max_out_chk.isChecked() and not ws.shelves_chk.isChecked() and not ws.smooth_chk.isChecked()
            win.close()
            dlg = SettingsWindow(win.devices, win.workspaces["iem"])
            dlg.def_bands.setValue(30)
            assert us.load_defaults()["bands"] == 30 and us.load_defaults()["tab"] == "headphone"
            assert us.clean_defaults({"bands": 0, "tab": "x", "max_out": "yes"}) == \\
                {"tab": "iem", "device": "", "bands": 10, "max_out": False, "shelves": True, "smooth": True}
            print("OK")
        """)

    def test_update_check_shows_the_update(self):
        self._check("""
            updates.fetch_releases = lambda timeout=15.0: RELEASES
            win = MainWindow()
            assert wait_for(lambda: not win.update_btn.isHidden()), "no update button"
            assert win.update_btn.text() == "Update to 99.0.0", win.update_btn.text()
            dlg = SettingsWindow(win.devices, win.workspaces["iem"], pending_update=win.pending_update, parent=win)
            assert not dlg.update_box.isHidden() and "99.0.0" in dlg.update_lbl.text()
            dlg.close()
            win.close()
            print("OK")
        """, pre=NEWER)

    def test_check_now_in_the_dialog_and_off_switch(self):
        self._check("""
            us.set_setting("check_updates", False)
            updates.fetch_releases = lambda timeout=15.0: RELEASES
            win = MainWindow()
            time.sleep(0.3); app.processEvents()
            assert win.update_btn.isHidden()                       # switched off: no check at start
            dlg = SettingsWindow(win.devices, win.workspaces["iem"], parent=win)
            dlg._check_now()
            assert wait_for(lambda: not dlg._busy), "check did not finish"
            assert "99.0.0" in dlg.update_lbl.text() and not dlg.update_box.isHidden()
            updates.fetch_releases = lambda timeout=15.0: []
            dlg._check_now()
            assert wait_for(lambda: not dlg._busy)
            assert "newest" in dlg.check_lbl.text(), dlg.check_lbl.text()
            dlg.close()
            win.close()
            print("OK")
        """, pre=NEWER)


if __name__ == "__main__":
    unittest.main()
