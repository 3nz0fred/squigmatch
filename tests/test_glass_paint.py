"""The Glass style on Windows: the painted, cached backdrop behind every top-level window."""
import os
import time
import unittest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtCore import QRectF, QSize
from PyQt6.QtGui import QColor, QImage, QPainter
from PyQt6.QtWidgets import QApplication, QDialog, QMainWindow, QMessageBox

from squigmatch.ui import glass_paint, glass_spec, style

app = QApplication.instance() or QApplication([])


def _colours(theme="dark"):
    p = style.palette(theme)
    return {k: p[k] for k in ("GLASS_PRIMARY", "GLASS_SECONDARY", "GLASS_TERTIARY", "BG", "CARD", "INK")}


class _Glass(unittest.TestCase):
    def setUp(self):
        self._theme, self._style = style.THEME_ID, style.STYLE_ID
        glass_paint._cache.clear()

    def tearDown(self):
        style.set_theme(self._theme)
        style.set_style(self._style)
        glass_paint._cache.clear()


class BackdropCacheTests(_Glass):
    def test_backdrop_is_cached(self):
        v = glass_spec.glass_values()
        c = _colours()
        a = glass_paint.backdrop_pixmap(QSize(400, 300), c, v)
        b = glass_paint.backdrop_pixmap(QSize(400, 300), c, v)
        self.assertEqual(a.cacheKey(), b.cacheKey())
        self.assertEqual(a.size(), QSize(400, 300))
        d = glass_paint.backdrop_pixmap(QSize(401, 300), c, v)
        self.assertNotEqual(a.cacheKey(), d.cacheKey())
        for w in range(500, 520):
            glass_paint.backdrop_pixmap(QSize(w, 300), c, v)
        self.assertLessEqual(len(glass_paint._cache), 4)

    def test_blobs_colour_the_backdrop(self):
        v = glass_spec.glass_values()
        img = glass_paint.backdrop_pixmap(QSize(400, 300), _colours(), v).toImage()
        self.assertNotEqual(img.pixelColor(60, 60), img.pixelColor(200, 150))   # near blob 1 vs elsewhere
        self.assertEqual(img.pixelColor(60, 60).alpha(), 255)


    def test_blobs_fade_from_their_centre(self):
        """Each blob is a radial gradient (strongest at its centre, fading to nothing at its radius), so the wash
        has no flat plateau and no hard dark gaps: halfway out it is clearly weaker than at the centre."""
        c = _colours()
        v = glass_spec.glass_values()
        img = glass_paint.backdrop_pixmap(QSize(1200, 800), c, v).toImage()
        bg = QColor(c["BG"])

        def away(x, y):
            px = img.pixelColor(x, y)
            return abs(px.red() - bg.red()) + abs(px.green() - bg.green()) + abs(px.blue() - bg.blue())
        centre, half = away(180, 160), away(180 + 270, 160)
        self.assertGreater(centre, 0)
        self.assertLess(half, centre * 0.8)


class BlurTests(_Glass):
    def test_blur_px_sets_the_smoothness(self):
        c = _colours()
        base = glass_spec.glass_values()
        sharp = glass_paint.backdrop_pixmap(QSize(600, 400), c, dict(base, blur_px=2)).toImage()
        soft = glass_paint.backdrop_pixmap(QSize(600, 400), c, dict(base, blur_px=30)).toImage()

        def steepest(img):
            best = 0
            for y in (80, 120, 160):
                for x in range(1, 599):
                    a, b = img.pixelColor(x - 1, y), img.pixelColor(x, y)
                    best = max(best, abs(a.red() - b.red()) + abs(a.green() - b.green()) + abs(a.blue() - b.blue()))
            return best
        self.assertNotEqual(sharp, soft)
        self.assertLess(steepest(soft), steepest(sharp))


class InstallTests(_Glass):
    def test_noop_in_current(self):
        style.set_style("current")
        w = QMainWindow()
        glass_paint.install_backdrop(w)
        self.assertFalse(glass_paint.has_backdrop(w))
        w.close()

    def test_install_in_glass_is_idempotent(self):
        style.set_style("glass")
        w = QMainWindow()
        glass_paint.install_backdrop(w)
        glass_paint.install_backdrop(w)
        self.assertTrue(glass_paint.has_backdrop(w))
        self.assertEqual(len(w.findChildren(glass_paint._BackdropFilter)), 1)
        w.close()
        w.deleteLater()

    def test_window_paints_the_backdrop(self):
        style.set_style("glass")
        w = QMainWindow()
        w.resize(400, 300)
        glass_paint.install_backdrop(w)
        w.show()
        app.processEvents()
        img = w.grab().toImage()
        want = glass_paint.backdrop_pixmap(QSize(400, 300), glass_paint._window_colours(), glass_spec.glass_values())
        self.assertEqual(img.pixelColor(60, 60), want.toImage().pixelColor(60, 60))
        w.close()

    def test_resize_storm_renders_once(self):
        style.set_style("glass")
        calls = []
        real = glass_paint._render
        glass_paint._render = lambda *a, **k: (calls.append(1), real(*a, **k))[1]
        try:
            w = QMainWindow()
            w.resize(400, 300)
            glass_paint.install_backdrop(w)
            w.show()
            app.processEvents()
            for i in range(30):
                w.resize(400 + i * 5, 300 + i * 3)
                app.processEvents()
            end = time.time() + 0.5
            while time.time() < end:
                app.processEvents()
            self.assertLessEqual(len(calls), 2)   # first paint + the settled size
            last = next(reversed(glass_paint._cache.values()))
            self.assertEqual(last.size(), w.size())
            w.close()
        finally:
            glass_paint._render = real


class AppBackdropTests(_Glass):
    def test_every_top_level_window_gets_it_in_glass(self):
        style.set_style("glass")
        glass_paint.install_app_backdrops(app)
        d = QDialog()
        m = QMessageBox()
        w = QMainWindow()
        for x in (d, m, w):
            x.show()
        app.processEvents()
        for x in (d, m, w):
            self.assertTrue(glass_paint.has_backdrop(x), type(x).__name__)
            x.close()

    def test_plain_top_level_widgets_and_the_full_screen_graph_window_get_it(self):
        from PyQt6.QtCore import Qt
        from PyQt6.QtWidgets import QMenu, QWidget
        from squigmatch.ui.graph import _FullScreenWindow
        style.set_style("glass")
        glass_paint.install_app_backdrops(app)
        full, plain, menu = _FullScreenWindow(lambda: None), QWidget(), QMenu()
        tip = QWidget(None, Qt.WindowType.ToolTip)
        for x in (full, plain, menu, tip):
            x.show()
        app.processEvents()
        self.assertTrue(glass_paint.has_backdrop(full))
        self.assertTrue(glass_paint.has_backdrop(plain))
        self.assertFalse(glass_paint.has_backdrop(menu), "popups keep their own look")
        self.assertFalse(glass_paint.has_backdrop(tip))
        for x in (full, plain, menu, tip):
            x.close()

    def test_nothing_in_current(self):
        style.set_style("current")
        if hasattr(app, "_squigmatch_backdrops"):
            del app._squigmatch_backdrops
        glass_paint.install_app_backdrops(app)
        self.assertIsNone(getattr(app, "_squigmatch_backdrops", None))
        d = QDialog()
        m = QMessageBox()
        for x in (d, m):
            x.show()
        app.processEvents()
        for x in (d, m):
            self.assertFalse(glass_paint.has_backdrop(x))
            x.close()


class PeakTests(_Glass):
    def test_backdrop_uses_the_peak_it_is_given(self):
        v = glass_spec.glass_values()
        weak = dict(_colours(), PEAK=0.10)
        strong = dict(_colours(), PEAK=0.55)
        a = glass_paint.backdrop_pixmap(QSize(400, 300), weak, v).toImage()
        b = glass_paint.backdrop_pixmap(QSize(400, 300), strong, v).toImage()
        bg = QColor(weak["BG"])

        def dist(img):
            c = img.pixelColor(60, 60)
            return abs(c.red() - bg.red()) + abs(c.green() - bg.green()) + abs(c.blue() - bg.blue())
        self.assertGreater(dist(b), dist(a) * 2)

    def test_blobs_use_the_themes_own_colours(self):
        v = glass_spec.glass_values()
        c = dict(_colours(), GLASS_SECONDARY="#00FF00", PEAK=0.55)
        img = glass_paint.backdrop_pixmap(QSize(400, 300), c, v).toImage()
        px = img.pixelColor(340, 90)                         # the secondary blob's centre (0.85, 0.30)
        self.assertGreater(px.green(), px.red() + 10)

    def test_window_colours_carry_the_active_peak(self):
        style.set_style("glass")
        self.assertEqual(glass_paint._window_colours()["PEAK"], style.backdrop_peak_alpha())


class FrostedTests(_Glass):
    def test_paint_frosted_draws(self):
        style.set_style("glass")
        img = QImage(120, 80, QImage.Format.Format_ARGB32_Premultiplied)
        img.fill(0)
        p = QPainter(img)
        glass_paint.paint_frosted(p, QRectF(10, 10, 100, 60), _colours(), glass_spec.glass_values())
        p.end()
        self.assertGreater(img.pixelColor(60, 40).alpha(), 0)
        self.assertEqual(img.pixelColor(2, 2).alpha(), 0)


if __name__ == "__main__":
    unittest.main()
