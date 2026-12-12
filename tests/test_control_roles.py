"""The painted controls (switch, checkbox, slider, preamp, knob, EQ balls) take their colours from Material roles, as
Android's do: switch ACCENT/ON_ACCENT, checkbox ACCENT with an ON_ACCENT tick, slider ACCENT over SECONDARY_CONTAINER,
knob arcs in the band colour, the selected ball's halo at 0.28 x 1.7. Disabled follows Material's 0.38 / 0.12 and reads
at 2.0:1 or more, dimmer than enabled. Pixels are sampled from offscreen renders, as test_glass_widgets does."""
import math
import os
import unittest
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtCore import Qt
from PyQt6.QtGui import QColor, QImage, QPalette
from PyQt6.QtWidgets import QApplication, QCheckBox, QHBoxLayout, QWidget

from squigmatch.manual_eq import Band, ManualEq
from squigmatch.ui import style, themes
from squigmatch.ui.eq_editor import EqGraph, Knob
from squigmatch.ui.widgets import GrabSlider, Switch

app = QApplication.instance() or QApplication([])
THEMES = ("dark", "light")
UI = Path(__file__).resolve().parent.parent / "squigmatch" / "ui"


def _hex(c: QColor) -> str:
    return "#%02X%02X%02X" % (c.red(), c.green(), c.blue())


def _near(c: QColor, hex_colour: str, tol: int = 6) -> bool:
    t = QColor(hex_colour)
    return max(abs(c.red() - t.red()), abs(c.green() - t.green()), abs(c.blue() - t.blue())) <= tol


def _cr(a, b) -> float:
    a = a if isinstance(a, str) else _hex(a)
    b = b if isinstance(b, str) else _hex(b)
    return themes.contrast_ratio(a, b)


def _on_card(widget: QWidget, margin: int = 6) -> QImage:
    """`widget` laid on a CARD-coloured parent (the surface the controls sit on), rendered."""
    host = QWidget()
    host.setObjectName("cardHost")
    host.setStyleSheet(f"QWidget#cardHost {{ background: {style.CARD}; }}")
    host.setAutoFillBackground(True)
    pal = host.palette()
    pal.setColor(QPalette.ColorRole.Window, QColor(style.CARD))
    host.setPalette(pal)
    lay = QHBoxLayout(host)
    lay.setContentsMargins(margin, margin, margin, margin)
    lay.addWidget(widget)
    host.show()
    app.processEvents()
    img = host.grab().toImage().convertToFormat(QImage.Format.Format_ARGB32)
    host.close()
    host.deleteLater()
    return img


class _Themed(unittest.TestCase):
    def setUp(self):
        self._theme, self._style = style.THEME_ID, style.STYLE_ID
        style.set_style("current")

    def tearDown(self):
        style.set_theme(self._theme)
        style.set_style(self._style)


def _switch(on: bool, enabled: bool = True):
    s = Switch()
    s.blockSignals(True)
    s.setChecked(on)
    s.blockSignals(False)
    s.setEnabled(enabled)
    s.resize(s.sizeHint())
    return s


def _switch_image(on: bool, enabled: bool = True):
    s = _switch(on, enabled)
    img = _on_card(s)
    # the switch sits at the host's margin; the track is TRACK_W x TRACK_H starting 1 px in
    ox, oy = 6, 6 + (s.height() - s.TRACK_H) // 2
    return img, s, ox, oy


class SwitchTests(_Themed):
    def _marks(self, on, enabled=True):
        img, s, ox, oy = _switch_image(on, enabled)
        mid = oy + s.TRACK_H // 2
        d = s.TRACK_H - 4
        thumb_x = ox + 1 + 2 + (s.TRACK_W - d - 4 if on else 0) + d // 2
        track_x = ox + 1 + (s.TRACK_W - 8 if not on else 8)   # a track pixel clear of the thumb
        return img, mid, thumb_x, track_x, ox

    def test_on_is_an_accent_track_with_an_on_accent_thumb(self):
        for theme in THEMES:
            style.set_theme(theme)
            img, mid, tx, kx, _ = self._marks(True)
            with self.subTest(theme=theme):
                self.assertTrue(_near(img.pixelColor(tx, mid), style.ON_ACCENT), _hex(img.pixelColor(tx, mid)))
                self.assertTrue(_near(img.pixelColor(kx, mid), style.ACCENT), _hex(img.pixelColor(kx, mid)))
                self.assertGreaterEqual(_cr(style.ON_ACCENT, style.ACCENT), 4.5)

    def test_off_is_a_fill_hover_track_with_an_outline_border_and_thumb(self):
        for theme in THEMES:
            style.set_theme(theme)
            img, mid, tx, kx, ox = self._marks(False)
            with self.subTest(theme=theme):
                self.assertTrue(_near(img.pixelColor(tx, mid), style.OUTLINE), _hex(img.pixelColor(tx, mid)))
                self.assertTrue(_near(img.pixelColor(kx, mid), style.FILL_HOVER), _hex(img.pixelColor(kx, mid)))
                edge = [img.pixelColor(x, mid) for x in range(ox, ox + 4)]
                self.assertTrue(any(_near(c, style.OUTLINE, 24) for c in edge), [_hex(c) for c in edge])

    def test_disabled_reads_at_two_to_one_and_is_dimmer_than_enabled(self):
        for theme in THEMES:
            style.set_theme(theme)
            for on in (True, False):
                with self.subTest(theme=theme, on=on):
                    en, mid, tx, kx, ox = self._marks(on, True)
                    dis, _m, _t, _k, _o = self._marks(on, False)
                    track, thumb = dis.pixelColor(kx, mid), dis.pixelColor(tx, mid)
                    self.assertGreaterEqual(_cr(thumb, track), 2.0, (_hex(thumb), _hex(track)))
                    if on:
                        self.assertGreaterEqual(_cr(track, style.CARD), 2.0, _hex(track))
                        self.assertLess(_cr(track, style.CARD), _cr(en.pixelColor(kx, mid), style.CARD))
                    else:
                        edge = max((dis.pixelColor(x, mid) for x in range(ox, ox + 4)), key=lambda c: _cr(c, style.CARD))
                        self.assertGreaterEqual(_cr(edge, style.CARD), 2.0, _hex(edge))
                        self.assertLess(_cr(thumb, style.CARD), _cr(en.pixelColor(tx, mid), style.CARD))


def _slider(horizontal=True, enabled=True, colour=None):
    s = GrabSlider(Qt.Orientation.Horizontal if horizontal else Qt.Orientation.Vertical, home=0)
    s.setRange(-120, 120)
    s.setValue(45)
    s.set_colour(colour)
    s.setEnabled(enabled)
    s.setFixedSize(180, 30) if horizontal else s.setFixedSize(30, 180)
    return s


class SliderTests(_Themed):
    def _px(self, horizontal, enabled=True, colour=None):
        s = _slider(horizontal, enabled, colour)
        img = _on_card(s)
        m = 6

        def at(value, across=0):
            a = s._pos_of(value)
            mid = (s.height() if horizontal else s.width()) / 2.0
            return (int(m + a), int(m + mid + across)) if horizontal else (int(m + mid + across), int(m + a))
        return img, at

    def test_active_track_and_thumb_are_accent_and_inactive_is_secondary_container(self):
        for theme in THEMES:
            style.set_theme(theme)
            for horizontal in (True, False):
                with self.subTest(theme=theme, horizontal=horizontal):
                    img, at = self._px(horizontal)
                    active = img.pixelColor(*at(25))
                    thumb = img.pixelColor(*at(45))
                    inactive = img.pixelColor(*at(-80))
                    inactive_hi = img.pixelColor(*at(100))
                    self.assertTrue(_near(active, style.ACCENT), _hex(active))
                    self.assertTrue(_near(thumb, style.ACCENT), _hex(thumb))
                    self.assertTrue(_near(inactive, style.SECONDARY_CONTAINER), _hex(inactive))
                    self.assertTrue(_near(inactive_hi, style.SECONDARY_CONTAINER), _hex(inactive_hi))

    def test_a_fader_colour_still_wins_for_the_active_track_and_thumb(self):
        style.set_theme("dark")
        img, at = self._px(True, colour="#FF9F43")
        self.assertTrue(_near(img.pixelColor(*at(25)), "#FF9F43"))
        self.assertTrue(_near(img.pixelColor(*at(45)), "#FF9F43"))
        self.assertTrue(_near(img.pixelColor(*at(-80)), style.SECONDARY_CONTAINER))

    def test_disabled_reads_at_two_to_one_and_is_dimmer_than_enabled(self):
        for theme in THEMES:
            style.set_theme(theme)
            en, at = self._px(True, True)
            dis, _ = self._px(True, False)
            with self.subTest(theme=theme):
                thumb, active = dis.pixelColor(*at(45)), dis.pixelColor(*at(25))
                self.assertGreaterEqual(_cr(thumb, style.CARD), 2.0, _hex(thumb))
                self.assertGreaterEqual(_cr(active, style.CARD), 2.0, _hex(active))
                self.assertLess(_cr(thumb, style.CARD), _cr(en.pixelColor(*at(45)), style.CARD))
                self.assertLess(_cr(active, style.CARD), _cr(en.pixelColor(*at(25)), style.CARD))

    @unittest.skipUnless((UI / "eq_editor.py").exists(), "the UI sources are only present in a repository checkout")
    def test_the_preamp_is_a_grab_slider(self):
        src = (UI / "eq_editor.py").read_text(encoding="utf-8")
        self.assertIn("self.preamp_slider = GrabSlider(Qt.Orientation.Horizontal)", src)


def _checkbox(checked: bool, enabled: bool = True):
    app.setStyleSheet(style.fill_assets(style.stylesheet(style.palette(style.THEME_ID), "current")))
    box = QCheckBox("x")
    box.setChecked(checked)
    box.setEnabled(enabled)
    return box


class CheckboxTests(_Themed):
    def tearDown(self):
        app.setStyleSheet("")
        super().tearDown()

    def _indicator(self, checked, enabled=True):
        box = _checkbox(checked, enabled)
        img = _on_card(box)
        return img, [img.pixelColor(x, y) for y in range(6, 26) for x in range(6, 26)]

    def test_checked_is_an_accent_box_with_an_on_accent_tick(self):
        for theme in THEMES:
            style.set_theme(theme)
            with self.subTest(theme=theme):
                img, px = self._indicator(True)
                self.assertGreater(sum(_near(c, style.ACCENT, 4) for c in px), 100)
                # the tick is ON_ACCENT pixels inside the ACCENT box (CARD may be close to white in Light, so stay inside)
                xs = [x for x in range(img.width()) for y in range(img.height()) if _near(img.pixelColor(x, y), style.ACCENT, 4)]
                ys = [y for x in range(img.width()) for y in range(img.height()) if _near(img.pixelColor(x, y), style.ACCENT, 4)]
                x0, x1, y0, y1 = min(xs) + 3, max(xs) - 3, min(ys) + 3, max(ys) - 3
                tick = sum(_near(img.pixelColor(x, y), style.ON_ACCENT, 20) for x in range(x0, x1 + 1) for y in range(y0, y1 + 1))
                self.assertGreater(tick, 6, "no tick drawn")

    def test_unchecked_has_no_accent_and_an_outline_border(self):
        for theme in THEMES:
            style.set_theme(theme)
            with self.subTest(theme=theme):
                _img, px = self._indicator(False)
                self.assertEqual(sum(_near(c, style.ACCENT, 4) for c in px), 0)
                self.assertGreater(sum(_near(c, style.OUTLINE, 12) for c in px), 20)

    def test_disabled_is_dimmer_and_reads_at_two_to_one(self):
        for theme in THEMES:
            style.set_theme(theme)
            with self.subTest(theme=theme):
                _i, en = self._indicator(True)
                _i, dis = self._indicator(True, False)
                self.assertEqual(sum(_near(c, style.ACCENT, 4) for c in dis), 0)
                box = max(dis, key=lambda c: _cr(c, style.CARD))
                self.assertGreaterEqual(_cr(box, style.CARD), 2.0, _hex(box))
                self.assertLess(_cr(box, style.CARD), max(_cr(c, style.CARD) for c in en))
                _i, off = self._indicator(False, False)
                edge = max(off, key=lambda c: _cr(c, style.CARD))
                self.assertGreaterEqual(_cr(edge, style.CARD), 2.0, _hex(edge))

    def test_the_tick_file_is_in_the_role_colour(self):
        style.set_theme("dark")
        path = Path(style.tick_file(style.ON_ACCENT))
        self.assertIn(style.ON_ACCENT.lower(), path.read_text(encoding="utf-8").lower())


class KnobTests(_Themed):
    """Android's Current knob (EqBandViews.kt drawKnob*): the arc is the band colour, never ACCENT."""

    BAND = "#FF9F43"

    def _knob(self, value=6.0):
        k = Knob(-12.0, 12.0, 0.0, self.BAND, 92)
        k.set_value(value)
        return k

    def _arc_pixel(self, k, t):
        s, w, r_arc, _rb = k._geometry()
        ang = math.radians(225 - 270 * t)
        return (int(round(s / 2 + r_arc * math.cos(ang))), int(round(s / 2 - r_arc * math.sin(ang))))

    def test_the_arc_is_the_band_colour_not_accent(self):
        for theme in THEMES:
            style.set_theme(theme)
            k = self._knob(6.0)
            k.show()
            app.processEvents()
            img = k.grab().toImage().convertToFormat(QImage.Format.Format_ARGB32)
            with self.subTest(theme=theme):
                x, y = self._arc_pixel(k, 0.5 + 0.5 * 6 / 12 * 0.5)   # a quarter-way into the lit part of the arc
                self.assertTrue(_near(img.pixelColor(x, y), self.BAND, 4), _hex(img.pixelColor(x, y)))
                self.assertFalse(_near(img.pixelColor(x, y), style.ACCENT, 4))
            k.close()

    @staticmethod
    def _lerp(a, b, f):
        a, b = QColor(a), QColor(b)
        return QColor(*(int(round(x + (y - x) * f)) for x, y in zip(a.getRgb()[:3], b.getRgb()[:3])))

    def _body_expected_and_actual(self, stops):
        """The body gradient (centre (c-.38rb, c-.5rb), radius 1.75rb, stops 0 / .45 / 1) at the point (.62rb, .62rb) from the
        centre: clear of the gloss, the face ring and the rim, so it is the body alone."""
        k = self._knob(0.0)
        k.show()
        app.processEvents()
        img = k.grab().toImage().convertToFormat(QImage.Format.Format_ARGB32)
        s, _w, _ra, rb = k._geometry()
        c = s / 2
        x, y = c + 0.62 * rb, c + 0.62 * rb
        t = math.hypot(x - (c - 0.38 * rb), y - (c - 0.5 * rb)) / (1.75 * rb)
        expected = self._lerp(stops[1], stops[2], (t - 0.45) / 0.55)
        actual = img.pixelColor(int(x), int(y))
        k.close()
        return expected, actual

    def test_the_dark_body_is_android_s_oklab_mix_of_surface_container_highest(self):
        style.set_theme("dark")
        self.assertEqual(style.FILL_HOVER.upper(), "#33353A")
        # Android (Compose lerp, Oklab) on #33353A: white .30, white .08, black .70
        expected, actual = self._body_expected_and_actual(["#6A6C70", "#414348", "#030304"])
        self.assertTrue(_near(actual, _hex(expected), 4), (_hex(actual), _hex(expected)))

    def test_the_light_body_is_android_s_exact_greys(self):
        style.set_theme("light")
        expected, actual = self._body_expected_and_actual(["#FFFFFF", "#F1F1F5", "#C9C9D0"])
        self.assertTrue(_near(actual, _hex(expected), 4), (_hex(actual), _hex(expected)))

    def test_the_oklab_mix_matches_android_s_compose_lerp(self):
        from squigmatch.ui.eq_editor import _oklab_mix
        for base, white30, white08, black70 in (("#33353A", "#6A6C70", "#414348", "#030304"),
                                                ("#1C1C1C", "#575757", "#2B2B2B", "#010101")):
            for got, want in ((_oklab_mix(base, "#FFFFFF", 0.30), white30), (_oklab_mix(base, "#FFFFFF", 0.08), white08),
                              (_oklab_mix(base, "#000000", 0.70), black70)):
                self.assertTrue(_near(got, want, 1), (base, _hex(got), want))

    def test_the_glow_widens_and_strengthens_while_turning(self):
        """Android: glow strokes w*2.6 at .10 (.20 turning) and w*1.6 at .22 (.40); sampled just outside the arc."""
        style.set_theme("dark")
        results = []
        for dragging in (False, True):
            k = self._knob(6.0)
            k._dragging = dragging
            k.show()
            app.processEvents()
            img = k.grab().toImage().convertToFormat(QImage.Format.Format_ARGB32)
            s, w, r_arc, _rb = k._geometry()
            ang = math.radians(225 - 270 * 0.75)
            rr = r_arc + w * 1.15            # outside the arc (w/2) and the w*1.6 glow (.8w), inside the w*2.6 glow (1.3w)
            x, y = int(round(s / 2 + rr * math.cos(ang))), int(round(s / 2 - rr * math.sin(ang)))
            results.append(img.pixelColor(x, y))
            k.close()
        band = QColor(self.BAND)
        idle, drag = results
        dist = lambda c: abs(c.red() - band.red()) + abs(c.green() - band.green()) + abs(c.blue() - band.blue())
        self.assertLess(dist(drag), dist(idle))      # the stronger glow pulls the pixel nearer the band colour

    def test_the_arc_starts_at_the_beginning_except_for_the_bipolar_gain_knob(self):
        style.set_theme("dark")
        freq = Knob(20.0, 20000.0, 1000.0, self.BAND, 92, log=True)
        freq.set_value(1000.0)                           # at its default: Android still draws from the start
        gain = Knob(-12.0, 12.0, 0.0, self.BAND, 92, bipolar=True)
        gain.set_value(0.0)                              # bipolar at the centre: no arc
        for k in (freq, gain):
            k.show()
        app.processEvents()
        fimg = freq.grab().toImage().convertToFormat(QImage.Format.Format_ARGB32)
        gimg = gain.grab().toImage().convertToFormat(QImage.Format.Format_ARGB32)
        x, y = self._arc_pixel(freq, 0.3)
        self.assertTrue(_near(fimg.pixelColor(x, y), self.BAND, 4), _hex(fimg.pixelColor(x, y)))
        x, y = self._arc_pixel(gain, 0.3)
        self.assertFalse(_near(gimg.pixelColor(x, y), self.BAND, 20))
        for k in (freq, gain):
            k.close()


class BallTests(_Themed):
    def _graph(self, selected=0):
        g = EqGraph()
        g.resize(520, 320)
        model = ManualEq([Band("PK", 1000, 4.5, 1.41), Band("PK", 250, -3.0, 1.0), Band("PK", 6000, 2.0, 2.0, False)])
        g.redraw(model, selected, None, ["#FF9F43", "#4FB3FF", "#8F6BFF"])
        return g

    def test_the_selected_halo_is_the_band_colour_at_028_and_1_7_times_the_ball(self):
        for name in ("current", "glass"):
            style.set_style(name)
            g = self._graph(0)
            with self.subTest(style=name):
                data = g.halo.getData()
                self.assertEqual(len(data[0]), 1)
                self.assertAlmostEqual(g.halo.data["size"][0], 22 * 1.7, places=3)
                brush = g.halo.data["brush"][0]
                colour = brush.color() if hasattr(brush, "color") else QColor(brush)
                self.assertAlmostEqual(colour.alphaF(), 0.28, places=2)
                self.assertEqual(colour.rgb() & 0xFFFFFF, QColor("#FF9F43").rgb() & 0xFFFFFF)
                self.assertEqual(g.halo.data["pen"][0].style(), Qt.PenStyle.NoPen)

    def test_no_selection_no_halo(self):
        g = self._graph(-1)
        self.assertEqual(len(g.halo.getData()[0]), 0)

    def test_current_balls_are_filled_when_on_and_hollow_when_bypassed(self):
        style.set_style("current")
        g = self._graph(0)
        brushes = [b.color() for b in g.nodes.data["brush"]]
        pens = [p for p in g.nodes.data["pen"]]
        self.assertEqual(_hex(brushes[0]), "#FF9F43")
        self.assertEqual(pens[0].style(), Qt.PenStyle.NoPen)                  # filled: no outline
        self.assertEqual(_hex(brushes[2]), style.CARD.upper())                # hollow: the graph's own background
        self.assertEqual(_hex(pens[2].color()), "#8F6BFF")
        self.assertAlmostEqual(pens[2].color().alphaF(), 0.7, places=2)

    def test_the_selected_ball_has_no_accent_ring(self):
        style.set_style("current")
        g = self._graph(0)
        self.assertNotEqual(_hex(g.halo.data["pen"][0].color()), style.ACCENT.upper())


class BadgeTests(_Themed):
    BAND = "#FF9F43"

    def _px(self, enabled, style_name="current"):
        from squigmatch.ui.eq_editor import Badge
        style.set_style(style_name)
        b = Badge(26)
        b.set_state("3", self.BAND, enabled)
        img = _on_card(b)
        return img

    def test_a_bypassed_badge_is_a_band_colour_ring_and_an_enabled_one_a_disc(self):
        style.set_theme("dark")
        on, off = self._px(True), self._px(False)
        self.assertTrue(_near(on.pixelColor(6 + 5, 6 + 13), self.BAND, 4))           # inside the disc, off the digit
        self.assertTrue(_near(off.pixelColor(6 + 5, 6 + 13), style.CARD, 4))         # hollow
        ring = [off.pixelColor(6 + x, 6 + 13) for x in range(0, 4)]
        self.assertTrue(any(_near(c, self.BAND, 12) for c in ring), [_hex(c) for c in ring])

    def test_the_glass_badge_has_a_bypassed_state_too(self):
        style.set_theme("dark")
        on, off = self._px(True, "glass"), self._px(False, "glass")
        a, b = on.pixelColor(6 + 5, 6 + 13), off.pixelColor(6 + 5, 6 + 13)
        self.assertNotEqual(_hex(a), _hex(b))
        self.assertLess(_cr(b, style.CARD), _cr(a, style.CARD))        # the disabled fill is fainter


class PlainSliderTests(_Themed):
    """Compare's reference ranges and the theme editor use plain QSliders: Material roles through the style sheet."""

    def tearDown(self):
        app.setStyleSheet("")
        super().tearDown()

    def _img(self, enabled=True):
        from PyQt6.QtWidgets import QSlider
        app.setStyleSheet(style.fill_assets(style.stylesheet(style.palette(style.THEME_ID), "current")))
        s = QSlider(Qt.Orientation.Horizontal)
        s.setRange(0, 100)
        s.setValue(60)
        s.setEnabled(enabled)
        s.setFixedSize(200, 30)
        return _on_card(s)

    def test_active_bar_and_handle_are_accent_and_the_rest_secondary_container(self):
        for theme in THEMES:
            style.set_theme(theme)
            img = self._img()
            with self.subTest(theme=theme):
                self.assertTrue(_near(img.pixelColor(6 + 40, 6 + 15), style.ACCENT, 4), _hex(img.pixelColor(46, 21)))
                self.assertTrue(_near(img.pixelColor(6 + 124, 6 + 15), style.ACCENT, 4))
                self.assertTrue(_near(img.pixelColor(6 + 180, 6 + 15), style.SECONDARY_CONTAINER, 4),
                                _hex(img.pixelColor(186, 21)))

    def test_disabled_reads_at_two_to_one_and_is_dimmer_than_enabled(self):
        for theme in THEMES:
            style.set_theme(theme)
            en, dis = self._img(True), self._img(False)
            with self.subTest(theme=theme):
                for x in (6 + 40, 6 + 124):
                    c = dis.pixelColor(x, 6 + 15)
                    self.assertGreaterEqual(_cr(c, style.CARD), 2.0, _hex(c))
                    self.assertLess(_cr(c, style.CARD), _cr(en.pixelColor(x, 6 + 15), style.CARD))

    @unittest.skipUnless((UI / "eq_editor.py").exists(), "the UI sources are only present in a repository checkout")
    def test_the_two_plain_sliders_exist_where_expected(self):
        for name in ("compare_refs.py", "theme_editor.py"):
            self.assertIn("QSlider(", (UI / name).read_text(encoding="utf-8"))


class MarkContrastTests(unittest.TestCase):
    def test_the_marks_meet_three_to_one_in_every_theme(self):
        for theme in style.THEMES:
            p = style.palette(theme)
            for mark in ("ACCENT", "OUTLINE"):          # switch track on / off border and thumb, slider active track
                for surface in ("CARD", "BG"):
                    with self.subTest(theme=theme, mark=mark, on=surface):
                        self.assertGreaterEqual(_cr(p[mark], p[surface]), 3.0)
            with self.subTest(theme=theme, mark="thumb"):
                self.assertGreaterEqual(_cr(p["ON_ACCENT"], p["ACCENT"]), 3.0)

    def test_the_marks_meet_three_to_one_in_every_preset_in_every_family(self):
        presets = themes.load_presets()
        self.assertGreater(len(presets), 3)
        n = 0
        for spec in presets:
            if spec.get("legacy"):
                continue
            for family in style.THEMES:
                p = themes.to_windows_palette(spec, themes.resolve_family(spec, family), style.PALETTES[themes.resolve_family(spec, family)])
                for mark in ("ACCENT", "OUTLINE"):
                    for surface in ("CARD", "BG"):
                        n += 1
                        with self.subTest(preset=spec["id"], family=family, mark=mark, on=surface):
                            self.assertGreaterEqual(_cr(p[mark], p[surface]), 3.0)
                with self.subTest(preset=spec["id"], family=family, mark="thumb"):
                    self.assertGreaterEqual(_cr(p["ON_ACCENT"], p["ACCENT"]), 3.0)
        self.assertGreater(n, 20)


class MenuIndicatorTests(unittest.TestCase):
    def test_the_native_notch_is_hidden_in_current_and_glass(self):
        rule = "QToolButton::menu-indicator { image: none; width: 0; }"
        for theme in style.THEMES:
            for name in ("current", "glass"):
                with self.subTest(theme=theme, style=name):
                    self.assertIn(rule, style.stylesheet(style.palette(theme), name))


class ResetButtonTests(_Themed):
    """The band card's reset glyph (#plain, ACCENT_TEXT) sits on RaisedFrame's painted surface, not on a QSS fill."""

    def test_the_glyph_reads_at_4_5_on_the_card_surface_in_every_theme(self):
        from squigmatch.ui.widgets import RaisedFrame
        for theme in style.THEMES:
            style.set_theme(theme)
            frame = RaisedFrame(14)
            frame.resize(200, 120)
            frame.show()
            app.processEvents()
            img = frame.grab().toImage()
            body = frame.body_rect()
            glyph = style.ACCENT_TEXT
            for frac in (0.1, 0.5):         # the reset button sits in the top part of the card
                y = int(body.top() + body.height() * frac)
                surface = img.pixelColor(int(body.left()) + 14, y)
                with self.subTest(theme=theme, at=frac):
                    self.assertGreaterEqual(_cr(glyph, surface), 4.5, (_hex(surface), glyph))
            frame.close()


if __name__ == "__main__":
    unittest.main()
