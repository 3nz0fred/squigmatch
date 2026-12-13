"""A hint of depth (Flat and Glass): soft card shadows, a top edge-light, a gentle sheen on the primary button, inputs
that look sunk in and a small shadow under the switch thumb. Values are the approved mockup's (style.DEPTH).

Pixels are sampled from real renders; the shadow cache is counted, so a card repainting under a dragged ball is shown
to build and draw no shadow; the primary button label is checked for contrast over the lightest point of the sheen for
every preset theme in every mode."""
import os
import re
import unittest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtCore import QRect
from PyQt6.QtGui import QColor
from PyQt6.QtWidgets import QApplication, QLineEdit, QPushButton, QVBoxLayout, QWidget

from squigmatch.ui import style, themes, ui_settings, widgets
from squigmatch.ui.widgets import Card, Switch

app = QApplication.instance() or QApplication([])
BG = "#808080"


def tearDownModule():
    """apply_look restyles the shared QApplication: put it back as other tests in this process expect it."""
    from PyQt6.QtGui import QPalette
    from squigmatch.ui import glass_paint
    glass_paint.uninstall_app_backdrops(app)
    app.setStyleSheet("")
    app.setPalette(QPalette())
    app.setStyle(_STYLE0)
    app.setFont(_FONT0)
    style.set_theme("dark")
    style.set_style("flat")


_STYLE0 = app.style().objectName()
_FONT0 = app.font()


def _look(mode: str, material: str = "flat", theme_id: str = "") -> None:
    style.apply_look(app, material, mode, theme_id)


def _px(img, x, y):
    c = img.pixelColor(x, y)
    return c.red(), c.green(), c.blue()


def _stage(card_size=(200, 100)):
    """A grey backdrop holding a transparent parent with one Card at (40, 40): the shape of a card in the app."""
    outer = QWidget()
    outer.setObjectName("bgd")
    outer.setStyleSheet(f"#bgd {{ background: {BG}; }}")
    outer.resize(card_size[0] + 80, card_size[1] + 80)
    parent = QWidget(outer)
    parent.resize(outer.size())
    card = Card("", "", parent)
    card.setGeometry(40, 40, *card_size)
    outer.show()
    app.processEvents()
    return outer, parent, card


class DepthLooks(unittest.TestCase):
    def tearDown(self):
        _look("dark")

    # ---- shadow ----
    def test_card_shadow_falls_below_and_is_stronger_in_dark(self):
        darkening = {}
        for mode in ("dark", "light"):
            _look(mode)
            outer, parent, card = _stage()
            img = outer.grab().toImage()
            near = _px(img, 140, 40 + 100 + 3)          # 3 px below the card, inside the shadow
            far = _px(img, 140, 40 + 100 + 38)          # well clear of it
            above = _px(img, 140, 40 - 3)               # above: the offset keeps the shadow thin there
            self.assertEqual(far, (128, 128, 128), mode)
            self.assertLess(near[0], far[0], mode)
            self.assertGreater(above[0], near[0], mode)
            darkening[mode] = (far[0] - near[0]) / far[0]
            a = style.DEPTH["shadow_alpha"][mode]
            self.assertAlmostEqual(darkening[mode], a * 0.67, delta=0.04, msg=mode)     # the ramp 3 px inside its edge
            outer.close()
        self.assertGreater(darkening["dark"], 2.5 * darkening["light"])

    def test_shadow_shows_in_glass_with_its_own_values(self):
        _look("dark", "glass")
        outer, parent, card = _stage()
        img = outer.grab().toImage()
        near = _px(img, 140, 40 + 100 + 3)
        self.assertLess(near[0], 128 - 8)
        a, blur, off = widgets.shadow_params()
        self.assertEqual((a, blur), (0.25, 24.0))
        outer.close()

    def test_shadow_does_not_show_through_the_card(self):
        _look("dark", "glass")
        outer, parent, card = _stage()
        with_shadow = outer.grab().toImage()
        parent.removeEventFilter(widgets._shadow_host)
        without = outer.grab().toImage()
        # the centre of the (translucent) card is identical with and without the shadow: the shadow is cleared under it
        self.assertEqual(_px(with_shadow, 140, 90), _px(without, 140, 90))
        outer.close()

    def test_card_geometry_is_unchanged_by_the_shadow(self):
        _look("dark")
        outer, parent, card = _stage()
        self.assertEqual(card.geometry(), QRect(40, 40, 200, 100))
        sizes = [(c.geometry().width(), c.geometry().height()) for c in (card,)]
        parent.removeEventFilter(widgets._shadow_host)
        self.assertEqual(sizes, [(card.width(), card.height())])
        lay_parent = QWidget()
        lay = QVBoxLayout(lay_parent)
        a, b = Card("A"), Card("B")
        lay.addWidget(a)
        lay.addWidget(b)
        lay_parent.resize(300, 300)
        lay_parent.show()
        app.processEvents()
        before = (a.geometry(), b.geometry())
        a.hide()
        a.show()
        app.processEvents()
        self.assertEqual((a.geometry(), b.geometry()), before)
        outer.close()
        lay_parent.close()

    # ---- cache counters ----
    def test_shadow_is_built_once_across_50_repaints(self):
        _look("dark")
        outer, parent, card = _stage()
        outer.grab()
        builds = widgets.SHADOW_STATS["builds"]
        for _ in range(50):
            parent.update()
            app.processEvents()
            outer.grab()
        self.assertEqual(widgets.SHADOW_STATS["builds"], builds)
        outer.close()

    def test_a_look_change_rebuilds_the_shadow(self):
        _look("dark")
        outer, parent, card = _stage()
        outer.grab()
        builds = widgets.SHADOW_STATS["builds"]
        _look("light")
        outer.grab()
        self.assertGreater(widgets.SHADOW_STATS["builds"], builds)
        outer.close()

    def test_dragging_inside_a_card_builds_and_draws_no_shadow(self):
        _look("dark")
        outer, parent, card = _stage((300, 200))
        plot = QWidget(card)
        plot.setGeometry(10, 30, 280, 160)
        plot.show()
        outer.grab()
        app.processEvents()
        before = dict(widgets.SHADOW_STATS)
        for i in range(60):             # a ball dragged: the plot (inside the card) repaints every frame
            plot.update(QRect(10 + i, 20 + i, 40, 40))
            plot.repaint()
            app.processEvents()
        self.assertEqual(widgets.SHADOW_STATS, before)
        outer.close()

    # ---- edge-light ----
    def test_edge_light_is_a_top_inner_line(self):
        for mode in ("dark", "light"):
            _look(mode)
            c = Card("")
            c.resize(200, 100)
            img = c.grab().toImage()
            body = QColor(style.CARD)
            a = style.DEPTH["edge_light"][mode]
            want = [round(v * (1 - a) + 255 * a) for v in (body.red(), body.green(), body.blue())]
            self.assertTrue(all(abs(g - w) <= 2 for g, w in zip(_px(img, 100, 1), want)), (mode, _px(img, 100, 1), want))
            self.assertEqual(_px(img, 100, 6), (body.red(), body.green(), body.blue()), mode)       # below it: plain card
            self.assertEqual(_px(img, 100, 98), (body.red(), body.green(), body.blue()), mode)      # none on the bottom

    # ---- sheen ----
    def test_primary_button_has_a_sheen_that_fades_by_55_percent(self):
        for mode in ("dark", "light"):
            _look(mode)
            b = QPushButton("")
            b.setObjectName("primary")
            b.resize(120, 100)
            img = b.grab().toImage()
            accent = QColor(style.ACCENT)
            plain = (accent.red(), accent.green(), accent.blue())
            self.assertEqual(_px(img, 60, 70), plain, mode)                 # past 55%: the plain accent
            top, mid = _px(img, 60, 3), _px(img, 60, 28)
            self.assertGreater(sum(top), sum(plain), mode)
            self.assertGreater(sum(top), sum(mid), mode)
            self.assertGreater(sum(mid), sum(plain), mode)

    def test_label_reads_over_the_sheen_for_every_preset_in_every_mode(self):
        reduced = []
        count = 0
        for preset in [""] + [p["id"] for p in themes.load_presets()]:
            for mode in ("dark", "black", "light"):
                tid = ui_settings.resolve_theme(mode, preset)
                p = style.palette(tid)
                qss = style.stylesheet(p, "flat")
                for sel in ("QPushButton#primary, QPushButton#start {",
                            "QPushButton#primary:hover, QPushButton#start:hover {",
                            "QPushButton#primary:pressed, QPushButton#start:pressed {"):
                    rule = qss.split(sel, 1)[1].split("}", 1)[0]
                    stops = re.findall(r"stop: ([\d.]+) (#[0-9A-Fa-f]{6})", rule)
                    colours = [c for _, c in stops] or [re.search(r"background: (#[0-9A-Fa-f]{6})", rule).group(1)]
                    base = colours[-1]
                    floor = min(themes.contrast_ratio(base, p["ON_ACCENT"]), style.MIN_TEXT_CONTRAST)
                    for c in colours:
                        count += 1
                        self.assertGreaterEqual(themes.contrast_ratio(c, p["ON_ACCENT"]) + 1e-9, floor,
                                                (preset, mode, sel, c))
                    if stops and style.sheen_alpha(base, p["ON_ACCENT"], style.depth_family(p["BG"])) < \
                            style.DEPTH["sheen"][style.depth_family(p["BG"])]:
                        reduced.append((preset or "default", mode, sel.split(",")[0]))
                    if not stops:
                        reduced.append((preset or "default", mode, sel.split(",")[0] + " (no sheen)"))
        self.assertGreater(count, 100)
        print("sheen reduced or dropped:", len(reduced), reduced[:12])

    # ---- sunk inputs ----
    def test_inputs_have_a_darker_top_edge(self):
        for mode in ("dark", "light"):
            _look(mode)
            e = QLineEdit()
            e.resize(160, 32)
            img = e.grab().toImage()
            fill = QColor(style.FILL)
            a = style.DEPTH["input_top"][mode]
            want = [round(v * (1 - a)) for v in (fill.red(), fill.green(), fill.blue())]
            got = _px(img, 80, 0)
            self.assertTrue(all(abs(g - w) <= 3 for g, w in zip(got, want)), (mode, got, want))
            self.assertEqual(_px(img, 80, 16), (fill.red(), fill.green(), fill.blue()), mode)
            self.assertEqual(_px(img, 80, 31), (fill.red(), fill.green(), fill.blue()), mode)       # no edge below

    # ---- switch thumb ----
    def test_switch_thumb_has_a_one_pixel_shadow(self):
        for mode in ("dark", "light"):
            _look(mode)
            s = Switch("")
            s.blockSignals(True)
            s.setChecked(True)
            s.blockSignals(False)
            s.resize(60, 30)
            img = s.grab().toImage()
            above, below = _px(img, 28, 5), _px(img, 28, 24)          # on the track above and below the thumb
            self.assertLess(sum(below), sum(above) * 0.85, mode)
            a = style.DEPTH["thumb_shadow"]
            self.assertAlmostEqual(below[0], above[0] * (1 - a), delta=above[0] * 0.12 + 3, msg=mode)


if __name__ == "__main__":
    unittest.main()
