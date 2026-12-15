"""Start-up: the loading window appears first, ticks every step, then hands over to the main window."""
import textwrap
import unittest

from tests.test_audio_and_ui import _run_qt_script

HEADER = r"""
import os, sys, tempfile, json
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp(prefix="sm-loading-")
"""


class LoadingWindowTests(unittest.TestCase):
    def _check(self, body):
        r = _run_qt_script(HEADER + textwrap.dedent(body))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_start_shows_loader_then_main_window(self):
        self._check("""
            from PyQt6.QtCore import QTimer
            from PyQt6.QtWidgets import QApplication
            from squigmatch.ui import app as appmod, loading
            app = QApplication(sys.argv)
            seen = {}
            orig = loading.LoadingWindow.finish
            def finish(self, w, *a):
                seen["done"] = set(self._done) | {"index"}
                seen["loader"] = self
                orig(self, w, *a)
            loading.LoadingWindow.finish = finish
            win = appmod._start_with_loading_window(app, index_wait_s=0.5)
            assert seen["done"] == {k for k, _ in loading.STEPS}, seen["done"]
            def check():
                assert win.isVisible()
                assert not seen["loader"].isVisible(), "the loading window closes after its fade"
                print("OK")
                app.quit()
            QTimer.singleShot(700, check)
            app.exec()
        """)

    def test_theme_is_read_without_heavy_imports(self):
        self._check("""
            home = os.environ["SQUIGMATCH_HOME"]
            with open(os.path.join(home, "ui.json"), "w") as f:
                json.dump({"theme": "light"}, f)
            from squigmatch.ui import loading
            assert loading.peek_theme() == "light"
            assert "scipy" not in sys.modules and "squigmatch.squig" not in sys.modules
            os.remove(os.path.join(home, "ui.json"))
            assert loading.peek_theme() is None
            print("OK")
        """)

    def test_loader_follows_the_saved_colour_theme(self):
        self._check("""
            home = os.environ["SQUIGMATCH_HOME"]
            from PyQt6.QtWidgets import QApplication
            app = QApplication(sys.argv)
            from squigmatch.ui import loading, themes, glass_paint
            ocean = next(p for p in themes.load_presets() if p["id"] == "ocean")
            def save(data):
                with open(os.path.join(home, "ui.json"), "w") as f:
                    json.dump(data, f)
            def blob(w):
                return w._palette[glass_paint.blob_colour_key("primary")]
            def build():
                return loading.LoadingWindow("1", loading.peek_theme(), loading.peek_style(),
                                             loading.peek_colour_theme())
            from squigmatch.ui import style
            save({"theme": "dark", "theme_id": "ocean", "style": "glass"})
            w = build()
            assert loading.peek_colour_theme()[2] == 1 and w._level == 1
            save({"theme": "dark", "theme_id": "mono", "style": "glass"})
            assert loading.peek_colour_theme()[2] == 0 and build()._level == 0, "the loader uses the saved theme's level"
            save({"theme": "dark", "theme_id": "ocean", "style": "glass"})
            w = build()
            want = themes.to_windows_palette(ocean, themes.resolve_family(ocean, "dark"), style.PALETTES["dark"])["ACCENT"]
            assert blob(w) == want != style.PALETTES["dark"]["ACCENT"], (blob(w), want)
            dp = themes.to_windows_palette(ocean, "dark")
            assert not w.c["light"] and w.c == loading._from_palette(dp, False)
            assert (w.c["accent"], w.c["done"], w.c["bg"]) == (want, want, dp["BG"]), "the loader reads the roles"
            assert w.c["tick"] == dp["ON_ACCENT"] and w.c["accent"] != style.PALETTES["dark"]["ACCENT"]
            save({"theme": "light", "theme_id": "ocean", "style": "glass"})
            w = build()
            lp = themes.to_windows_palette(ocean, "light")
            assert w.c["light"] and w.c == loading._from_palette(lp, True), "a light colour theme gets the light card"
            assert blob(w) == themes.to_windows_palette(ocean, "light", style.PALETTES["light"])["ACCENT"]
            forest = next(p for p in themes.load_presets() if p["id"] == "forest")
            save({"theme": "dark", "theme_id": "forest", "style": "glass"})
            w = build()
            fp = themes.to_windows_palette(forest, themes.resolve_family(forest, "dark"), style.PALETTES["dark"])
            sec, ter = (w._palette[glass_paint.blob_colour_key(r)] for r in ("secondary", "tertiary"))
            assert (sec, ter) == (fp["GLASS_SECONDARY"], fp["GLASS_TERTIARY"]), (sec, ter)
            assert sec != style.PALETTES["dark"]["GLASS_SECONDARY"] and ter != style.PALETTES["dark"]["GLASS_TERTIARY"], "own blob colours"
            # a custom theme, and every kind of damage, fall back without raising
            save({"theme": "dark", "theme_id": "custom:Mine", "style": "glass",
                  "custom_themes": {"Mine": {"seed": "#CC3300"}}})
            assert blob(build()) != style.PALETTES["dark"]["ACCENT"]
            for bad in ({"theme_id": "nope"}, {"theme_id": 7}, {"theme_id": "custom:x", "custom_themes": []},
                        {"theme_id": "default"}):
                save(dict(bad, theme="dark", style="glass"))
                assert blob(build()) == style.PALETTES["dark"]["ACCENT"], bad
            assert "scipy" not in sys.modules and "squigmatch.squig" not in sys.modules
            print("OK")
        """)

    def test_splash_image_size(self):
        self._check("""
            from PyQt6.QtGui import QGuiApplication
            app = QGuiApplication(sys.argv)
            from squigmatch.ui import loading
            img = loading.splash_image()
            assert (img.width(), img.height()) == (loading.SPLASH_ICON, loading.SPLASH_ICON)
            alphas = {img.pixelColor(x, y).alpha() for x in range(0, img.width(), 3) for y in range(img.height())}
            assert alphas <= {0, 255}, "the Windows splash keys out transparency: no half-clear pixels"
            print("OK")
        """)

    def test_no_stray_windows_flash_while_building_and_visiting_tabs(self):
        """A widget made visible before it has a parent opens as its own little window for a moment: the
        flicker seen at start-up. Only the loading window and the main window may appear."""
        self._check("""
            from PyQt6.QtCore import QEvent, QObject, QTimer
            from PyQt6.QtWidgets import QApplication
            app = QApplication(sys.argv)
            shown = []
            class Watch(QObject):
                def eventFilter(self, o, e):
                    if e.type() == QEvent.Type.Show and hasattr(o, "isWindow") and o.isWindow():
                        shown.append(f"{type(o).__name__} {o.objectName()!r}")
                    return False
            watch = Watch(); app.installEventFilter(watch)
            from squigmatch.ui import app as appmod
            win = appmod._start_with_loading_window(app, index_wait_s=0.5)
            for i in (1, 2, 3, 0):
                QTimer.singleShot(300 + 300 * i, lambda i=i: win.tabs.setCurrentIndex(i))
            def check():
                app.removeEventFilter(watch)
                stray = [s for s in shown if not s.startswith(("LoadingWindow", "MainWindow"))]
                assert not stray, stray
                print("OK")
                app.quit()
            QTimer.singleShot(1800, check)
            app.exec()
        """)
