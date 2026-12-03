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

    def test_splash_image_size(self):
        self._check("""
            from PyQt6.QtGui import QGuiApplication
            app = QGuiApplication(sys.argv)
            from squigmatch.ui import loading
            img = loading.splash_image("1.2.3")
            assert (img.width(), img.height()) == (loading.WIDTH, loading.HEIGHT)
            print("OK")
        """)
