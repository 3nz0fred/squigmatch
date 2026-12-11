"""The Glass style's hand-painted controls (knob, badge, switch, slider, graph balls): both styles render, Glass
differs from Current, and Current is pixel-identical to the pictures taken before Glass existed
(tests/data/glass_current/*.png; regenerate only deliberately: GLASS_WRITE_REFS=1)."""
import os
import unittest
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtCore import Qt
from PyQt6.QtGui import QImage
from PyQt6.QtWidgets import QApplication

from squigmatch.manual_eq import Band, ManualEq
from squigmatch.ui import style
from squigmatch.ui.eq_editor import Badge, EqGraph, Knob
from squigmatch.ui.widgets import GrabSlider, Switch

app = QApplication.instance() or QApplication([])
REFS = Path(__file__).parent / "data" / "glass_current"


def _knob():
    k = Knob(-12.0, 12.0, 0.0, "#FF9F43", 84)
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


# every widget part A paints by hand; part B adds its own to this list
WIDGETS = {
    "knob": _knob, "badge": _badge, "badge_empty": _badge_empty,
    "switch_on": _switch(True), "switch_off": _switch(False),
    "slider_h": _slider(Qt.Orientation.Horizontal, "#FF9F43"), "slider_v": _slider(Qt.Orientation.Vertical, None),
    "graph": _graph,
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
                self.assertEqual(img, QImage(str(ref)).convertToFormat(QImage.Format.Format_ARGB32))


if __name__ == "__main__":
    unittest.main()
