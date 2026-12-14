"""The Glass style's hand-painted controls (knob, badge, switch, slider, graph balls): both styles render, Glass
differs from Current, and Current is pixel-identical to the pictures taken before Glass existed
(tests/data/glass_current/*.png; regenerate only deliberately: GLASS_WRITE_REFS=1)."""
import os
import unittest
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtCore import Qt
from PyQt6.QtGui import QColor, QImage, QPainter
from PyQt6.QtWidgets import QApplication, QVBoxLayout, QWidget

from squigmatch.manual_eq import Band, ManualEq
from squigmatch.ui import style
import numpy as np

from squigmatch.ui import glass_paint
from squigmatch.ui.band_colours import RampPreview, Swatch
from squigmatch.ui.device_tab import SlotThumb
from squigmatch.ui.eq_editor import Badge, EqGraph, Knob
from squigmatch.ui import loading
from squigmatch.ui.loading import STEPS, LoadingWindow, _Bar, _Mark, peek_style
from squigmatch.ui.widgets import GrabSlider, RaisedFrame, Switch

app = QApplication.instance() or QApplication([])
DARK = loading._default_colours("dark")
REFS = Path(__file__).parent / "data" / "glass_current"


def _knob():
    k = Knob(-12.0, 12.0, 0.0, "#FF9F43", 84, bipolar=True)
    k.set_value(4.5)
    return k


def _badge():
    b = Badge(26)
    b.set_state("7", "#FF9F43")
    return b


def _badge_empty():
    b = Badge(26)
    b.set_state("–", None)
    return b


def _switch(on):
    def make():
        s = Switch("Enable")
        s.blockSignals(True)       # blocked signals skip the 160 ms animation: it lands on the final position
        s.setChecked(on)
        s.blockSignals(False)
        s.resize(s.sizeHint())
        return s
    return make


def _slider(orientation, colour):
    def make():
        s = GrabSlider(orientation, home=0)
        s.setRange(-120, 120)
        s.setValue(45)
        s.set_colour(colour)
        s.resize(180, 30) if orientation == Qt.Orientation.Horizontal else s.resize(30, 180)
        return s
    return make


def _graph():
    g = EqGraph()
    g.resize(520, 320)
    model = ManualEq([Band("PK", 1000, 4.5, 1.41), Band("PK", 250, -3.0, 1.0), Band("PK", 6000, 2.0, 2.0, False)])
    g.redraw(model, 0, None, ["#FF9F43", "#4FB3FF", "#8F6BFF"])
    return g


def _swatch():
    return Swatch("#FF9F43")


def _ramp():
    r = RampPreview()
    r.colours = ["#1E5BFF", "#14B8A6", "#A3E635", "#FFB020", "#FF4D6D"]
    r.resize(300, 26)
    return r


def _raised(accent):
    def make():
        f = RaisedFrame(12)
        f.set_accent(accent)
        f.resize(220, 130)
        return f
    return make


def _thumb(with_curve):
    def make():
        curve = None
        if with_curve:
            curve = 6 * np.sin(np.linspace(0, 6.0, 200))
        return SlotThumb(curve, "#4FB3FF")
    return make


def _bar():
    b = _Bar(DARK, style.is_glass())
    b._timer.stop()
    b._value = b._target = 0.6
    b.resize(300, 4)
    return b


def _mark(state):
    def make():
        m = _Mark(DARK, style.is_glass())
        m.set_state(state)
        return m
    return make


def _loading():
    w = LoadingWindow("9.9.9", "dark", "glass" if style.is_glass() else "current")
    w._set_t(1.0)                       # the finished card: no glide, no fades in flight
    w.bar._timer.stop()
    w.bar._value = w.bar._target = 0.5
    for i, (key, _text) in enumerate(__import__("squigmatch.ui.loading", fromlist=["STEPS"]).STEPS):
        _row, mark, _lbl, fx = w.rows[key]
        fx.setOpacity(1.0)
        mark.set_state("done" if i < 3 else "run" if i == 3 else "wait")
    return w


# every widget painted by hand (parts A and B)
WIDGETS = {
    "knob": _knob, "badge": _badge, "badge_empty": _badge_empty,
    "switch_on": _switch(True), "switch_off": _switch(False),
    "slider_h": _slider(Qt.Orientation.Horizontal, "#FF9F43"), "slider_v": _slider(Qt.Orientation.Vertical, None),
    "graph": _graph,
    "swatch": _swatch, "ramp": _ramp, "raised": _raised(None), "raised_accent": _raised("#FF9F43"),
    "thumb": _thumb(True), "thumb_empty": _thumb(False), "bar": _bar,
    "mark_done": _mark("done"), "mark_run": _mark("run"), "mark_wait": _mark("wait"), "loading": _loading,
}


def _grab(name) -> QImage:
    w = WIDGETS[name]()
    w.show()
    app.processEvents()
    img = w.grab().toImage().convertToFormat(QImage.Format.Format_ARGB32)
    w.close()
    w.deleteLater()
    return img


class _Styled(unittest.TestCase):
    def setUp(self):
        self._theme, self._style = style.THEME_ID, style.STYLE_ID

    def tearDown(self):
        style.set_theme(self._theme)
        style.set_style(self._style)


class PaintersTests(_Styled):
    def test_every_painter_renders_in_both_styles(self):
        style.set_theme("dark")
        for name in WIDGETS:
            with self.subTest(widget=name):
                style.set_style("current")
                cur = _grab(name)
                style.set_style("glass")
                gl = _grab(name)
                self.assertEqual(cur.size(), gl.size())
                self.assertNotEqual(cur, gl)

    def test_switch_on_differs_from_off_in_both_styles(self):
        style.set_theme("dark")
        for name in ("current", "glass"):
            style.set_style(name)
            with self.subTest(style=name):
                self.assertNotEqual(_grab("switch_on"), _grab("switch_off"))

    def test_glass_renders_in_the_light_theme(self):
        style.set_theme("light")
        style.set_style("glass")
        for name in WIDGETS:
            with self.subTest(widget=name):
                img = _grab(name)
                self.assertFalse(img.isNull())

    def test_current_is_pixel_identical_to_before_glass(self):
        style.set_theme("dark")
        style.set_style("current")
        for name in WIDGETS:
            ref = REFS / f"{name}.png"
            with self.subTest(widget=name):
                img = _grab(name)
                if os.environ.get("GLASS_WRITE_REFS"):
                    img.save(str(ref))
                    continue
                ref_img = QImage(str(ref)).convertToFormat(QImage.Format.Format_ARGB32)
                if name == "loading":
                    # LoadingWindow renders system 'Segoe UI' QLabel text whose rasterization varies slightly on Windows Server CI.
                    self.assertEqual(img.size(), ref_img.size())
                    w, h = img.width(), img.height()
                    def _rgba(qimg):
                        ptr = qimg.constBits()
                        ptr.setsize(h * qimg.bytesPerLine())
                        return np.frombuffer(ptr, dtype=np.uint8).reshape(h, qimg.bytesPerLine() // 4, 4)[:, :w, :].astype(np.int16)
                    diff = np.abs(_rgba(img) - _rgba(ref_img))
                    frac = float((diff.max(axis=2) <= 4).mean())
                    mean_diff = float(diff.mean())
                    self.assertGreaterEqual(frac, 0.985, f"loading ref match {frac * 100:.2f}% (max diff {int(diff.max())})")
                    self.assertLess(mean_diff, 1.0, f"loading mean diff {mean_diff:.3f}")
                else:
                    self.assertEqual(img, ref_img)


class _Red(QWidget):
    """A plain red backdrop, to see whether a graph lets it tint through."""

    def paintEvent(self, _e):
        p = QPainter(self)
        p.fillRect(self.rect(), QColor("#FF0000"))
        p.end()


def _plot_pixel(make_view):
    """The colour of a plot area's empty corner, with a red backdrop behind it."""
    back = _Red()
    lay = QVBoxLayout(back)
    owner = make_view()
    view = owner.view
    lay.addWidget(owner)
    back.resize(700, 500)
    back.show()
    app.processEvents()
    img = back.grab().toImage()
    corner = view.mapTo(back, view.rect().bottomRight())
    colour = img.pixelColor(corner.x() - 20, corner.y() - 20)
    back.close()
    back.deleteLater()
    return colour


def _graphs():
    from squigmatch.ui.compare_graph import CompareGraph
    from squigmatch.ui.graph import ResponseGraph
    return {"match": ResponseGraph, "compare": CompareGraph, "eq": EqGraph}


class PlotAreaTests(_Styled):
    def test_current_plot_area_is_exactly_card(self):
        style.set_theme("dark")
        style.set_style("current")
        for name, make in _graphs().items():
            with self.subTest(graph=name):
                self.assertEqual(_plot_pixel(make).name().upper(), QColor(style.CARD).name().upper())

    def test_glass_plot_area_is_a_frosted_panel_that_tints_with_the_backdrop(self):
        for theme in ("dark", "light"):
            style.set_theme(theme)
            style.set_style("glass")
            card = QColor(style.CARD)
            alpha = max(0.80, style.glass_panel_alpha())
            for name, make in _graphs().items():
                with self.subTest(theme=theme, graph=name):
                    px = _plot_pixel(make)
                    self.assertNotEqual(px.name(), card.name())            # not opaque CARD: the red shows through
                    self.assertLess(px.green(), card.green())              # red has pulled green and blue down
                    want = round(card.red() * alpha + 255 * (1 - alpha))
                    self.assertAlmostEqual(px.red(), want, delta=2)
                    self.assertAlmostEqual(px.green(), round(card.green() * alpha), delta=2)

    def test_plot_background_alpha_is_at_least_080_in_glass_and_opaque_text_in_current(self):
        style.set_theme("dark")
        style.set_style("current")
        self.assertEqual(glass_paint.plot_background(), style.CARD)
        style.set_style("glass")
        self.assertGreaterEqual(glass_paint.plot_background().alphaF(), 0.80 - 1e-6)


class LoadingStartupTests(_Styled):
    """At real start-up the loading window opens before the style is applied (MainWindow does that later), so it
    must decide Glass and the theme's colours from what it was given, never from the style module."""

    def _frozen(self, theme, style_name):
        w = LoadingWindow("9.9.9", theme, style_name)
        w._set_t(1.0)
        w.bar._timer.stop()
        w.bar._value = w.bar._target = 0.5
        for i, (key, _t) in enumerate(STEPS):
            _row, mark, _lbl, fx = w.rows[key]
            fx.setOpacity(1.0)
            mark.set_state("done" if i < 3 else "run" if i == 3 else "wait")
        w.show()
        app.processEvents()
        img = w.grab().toImage().convertToFormat(QImage.Format.Format_ARGB32)
        w.close()
        w.deleteLater()
        return img

    def test_peek_style(self):
        import tempfile
        home = Path(tempfile.mkdtemp(prefix="sm-peek-"))
        old = os.environ.get("SQUIGMATCH_HOME")
        os.environ["SQUIGMATCH_HOME"] = str(home)
        try:
            self.assertEqual(peek_style(), "current")                        # no file
            for text, want in (('{"style": "glass"}', "glass"), ('{"style": "x"}', "current"), ("not json", "current"),
                               ("[]", "current")):
                (home / "ui.json").write_text(text, encoding="utf-8")
                self.assertEqual(peek_style(), want, text)
        finally:
            if old is None:
                os.environ.pop("SQUIGMATCH_HOME", None)
            else:
                os.environ["SQUIGMATCH_HOME"] = old

    def test_glass_loader_follows_its_arguments_not_the_active_style(self):
        style.set_theme("dark")
        style.set_style("current")                  # as at real start-up: nothing applied yet
        cur = self._frozen("light", "current")
        gl_light = self._frozen("light", "glass")
        gl_black = self._frozen("black", "glass")
        self.assertNotEqual(cur, gl_light)          # Glass was chosen from the argument alone
        self.assertNotEqual(gl_light, gl_black)     # and the peeked theme's palette tints it
        for later in ("glass", "current"):          # the main window applying a style later changes nothing
            style.set_style(later)
            style.set_theme("black" if later == "glass" else "dark")
            self.assertEqual(self._frozen("light", "glass"), gl_light)
            self.assertEqual(self._frozen("light", "current"), cur)


if __name__ == "__main__":
    unittest.main()


class DisabledBallRimTests(unittest.TestCase):
    def test_disabled_band_rim_uses_the_light_key_on_the_light_family(self):
        from squigmatch.ui import eq_editor, glass_spec
        ball = glass_spec.glass_values()["ball"]
        for light, key in ((False, "rim_alpha_dark"), (True, "rim_alpha_light")):
            pen = eq_editor._glass_ball_pen(light, 1.5, "#FF0000")
            self.assertAlmostEqual(pen.color().alphaF(), ball[key], places=2)
