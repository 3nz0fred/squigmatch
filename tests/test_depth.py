"""A hint of depth (Flat and Glass): soft card shadows, a top edge-light, a gentle sheen on the primary button, inputs
that look sunk in and a small shadow under the switch thumb. Values are the approved mockup's (style.DEPTH).

Pixels are sampled from real renders; the shadow cache is counted, so a card repainting under a dragged ball is shown
to build and draw no shadow; the primary button label is checked for contrast over the lightest point of the sheen for
every preset theme in every mode."""
import os
import re
import textwrap
import unittest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtCore import QRect, QRectF, Qt
from PyQt6.QtGui import QColor, QImage, QPainter, QPixmap
from PyQt6.QtWidgets import QApplication, QLineEdit, QPushButton, QVBoxLayout, QWidget

from squigmatch.ui import depth, style, themes, ui_settings, widgets
from tests.test_audio_and_ui import _run_qt_script
from tests.test_settings_ui import HEADER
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

    def test_a_frame_that_repaints_inside_two_cards_draws_no_shadow(self):
        _look("dark")
        outer = QWidget()
        outer.setObjectName("bgd")
        outer.setStyleSheet(f"#bgd {{ background: {BG}; }}")
        outer.resize(700, 300)
        parent = QWidget(outer)
        parent.resize(700, 300)
        cards = []
        for i in range(3):
            c = Card("", "", parent)
            c.setGeometry(20 + i * 225, 20, 200, 260)
            w = QWidget(c)
            w.setGeometry(10, 30, 180, 220)
            cards.append((c, w))
        outer.show()
        outer.grab()
        app.processEvents()
        before = dict(widgets.SHADOW_STATS)
        for i in range(60):             # a drag: the insides of every card repaint each frame (several cards at once)
            for _c, w in cards:
                w.update(QRect(10 + i % 100, 20 + i % 100, 40, 40))
            app.processEvents()
        self.assertEqual(widgets.SHADOW_STATS, before)
        outer.close()

    # ---- the nine-slice ----
    def test_a_resize_builds_nothing_and_holds_a_few_kib(self):
        _look("dark")
        outer, parent, card = _stage()
        outer.grab()
        builds, held = widgets.SHADOW_STATS["builds"], depth.cache_bytes()
        for i in range(60):
            card.resize(120 + i * 9, 70 + i * 4)
            parent.resize(card.width() + 90, card.height() + 90)
            outer.resize(parent.size())
            outer.grab()
        self.assertEqual(widgets.SHADOW_STATS["builds"], builds)
        self.assertEqual(depth.cache_bytes(), held)
        self.assertLess(held, 100 * 1024, held)

    def test_cache_bytes_do_not_depend_on_card_size(self):
        _look("dark")
        sizes = []
        for w, h in ((90, 70), (700, 400), (2400, 1500)):
            depth._tiles.clear()
            img = QImage(w + 60, h + 60, QImage.Format.Format_ARGB32_Premultiplied)
            img.fill(0)
            p = QPainter(img)
            depth.paint_shadow(p, 30, 30, w, h, 20.0, 1.0)
            p.end()
            sizes.append(depth.cache_bytes())
        self.assertEqual(len(set(sizes)), 1, sizes)
        self.assertGreater(sizes[0], 0)

    def _reference(self, w, h, radius, dpr):
        """The old full-card-sized shadow pixmap (the layered ramp with the body cleared), for comparison."""
        pr = depth.params()
        m = pr.margin
        pm = QPixmap(round((w + 2 * m) * dpr), round((h + 2 * m) * dpr))
        pm.setDevicePixelRatio(dpr)
        pm.fill(Qt.GlobalColor.transparent)
        q = QPainter(pm)
        q.setRenderHint(QPainter.RenderHint.Antialiasing)
        body = QRectF(m, m, w, h)
        layers, total = 14, int(round(255 * pr.alpha))
        q.setCompositionMode(QPainter.CompositionMode.CompositionMode_Plus)
        q.setPen(Qt.PenStyle.NoPen)
        for k in range(layers):
            q.setBrush(QColor(0, 0, 0, round(total * (k + 1) / layers) - round(total * k / layers)))
            g = -pr.blur / 2 + pr.blur * (k + 0.5) / layers
            q.drawRoundedRect(body.translated(0, pr.offset).adjusted(-g, -g, g, g), max(0.0, radius + g), max(0.0, radius + g))
        q.setCompositionMode(QPainter.CompositionMode.CompositionMode_Clear)
        q.setBrush(QColor("black"))
        q.drawRoundedRect(body, radius, radius)
        q.end()
        return pm

    def test_nine_slice_matches_the_full_pixmap_shadow(self):
        for mode, material in (("dark", "flat"), ("light", "flat"), ("dark", "glass")):
            _look(mode, material)
            pr = depth.params()
            cases = [((200, 100), (1.0, 1.5, 2.0)), ((640, 332), (1.0, 1.5, 2.0)), ((640, 333), (1.0, 2.0))]
            for (w, h), dprs in cases:
                for dpr in dprs:
                    m = pr.margin
                    ref_pm = self._reference(w, h, pr.radius_card, dpr)
                    imgs = []
                    for how in ("ref", "slices"):
                        img = QImage(round((w + 2 * m + 20) * dpr), round((h + 2 * m + 20) * dpr), QImage.Format.Format_ARGB32_Premultiplied)
                        img.setDevicePixelRatio(dpr)
                        img.fill(QColor(BG))
                        p = QPainter(img)
                        if how == "ref":
                            p.drawPixmap(10, 10, ref_pm)
                        else:
                            depth.paint_shadow(p, 10 + m, 10 + m, w, h, pr.radius_card, dpr)
                        p.end()
                        imgs.append(img)
                    worst = 0
                    for y in range(imgs[0].height()):
                        for x in range(imgs[0].width()):
                            a, b = imgs[0].pixelColor(x, y), imgs[1].pixelColor(x, y)
                            worst = max(worst, abs(a.red() - b.red()), abs(a.green() - b.green()), abs(a.blue() - b.blue()))
                    self.assertLessEqual(worst, 2, (mode, material, w, h, dpr, worst))

    def test_nine_slice_tile_dimensions_and_sub_2t_cropping(self):
        for mode, material in (("dark", "flat"), ("dark", "glass")):
            _look(mode, material)
            pr = depth.params()
            m = pr.margin
            c = int(pr.radius_card + pr.blur / 2) + 2
            t_logical = c + m
            for dpr in (1.0, 1.5, 2.0):
                depth._tiles.clear()
                ts = depth._tile_set(pr.radius_card, dpr)
                tp = round(t_logical * dpr)
                sp = max(1, round(dpr))
                self.assertEqual(ts["tp"], tp)
                self.assertEqual(ts["sp"], sp)
                self.assertAlmostEqual(ts["t"], tp / dpr)
                for key in ("tl", "tr", "bl", "br"):
                    self.assertEqual((ts["pix"][key].width(), ts["pix"][key].height()), (tp, tp), (key, dpr))
                for key in ("top", "bottom"):
                    self.assertEqual((ts["pix"][key].width(), ts["pix"][key].height()), (sp, tp), (key, dpr))
                for key in ("left", "right"):
                    self.assertEqual((ts["pix"][key].width(), ts["pix"][key].height()), (tp, sp), (key, dpr))

                # Sub-2*t panels (< 70 px) crop inner edges rather than squashing corners:
                # verify zero shadow bleed inside the panel body and un-squashed outer ramp below it.
                ref_img = self._reference(200, 100, pr.radius_card, dpr).toImage()
                for w, h in ((36, 36), (32, 20), (200, 20), (20, 200)):
                    img = QImage(round((w + 2 * m + 20) * dpr), round((h + 2 * m + 20) * dpr), QImage.Format.Format_ARGB32_Premultiplied)
                    img.setDevicePixelRatio(dpr)
                    img.fill(Qt.GlobalColor.transparent)
                    p = QPainter(img)
                    depth.paint_shadow(p, 10 + m, 10 + m, w, h, pr.radius_card, dpr)
                    p.end()
                    cx = round((10 + m + w / 2) * dpr)
                    cy = round((10 + m + h / 2) * dpr)
                    self.assertEqual(img.pixelColor(cx, cy).alpha(), 0, (mode, material, w, h, dpr))
                    below = img.pixelColor(cx, round((10 + m + h + 4) * dpr)).alpha()
                    ref_alpha = ref_img.pixelColor(round((m + min(w / 2, 100)) * dpr), round((m + 100 + 4) * dpr)).alpha()
                    self.assertLessEqual(abs(below - ref_alpha), 3, (mode, material, w, h, dpr, below, ref_alpha))

    def test_peak_shadow_alpha_is_the_design_value(self):
        for mode in ("dark", "light"):
            _look(mode)
            pr = depth.params()
            pm = self._reference(200, 100, pr.radius_card, 1.0)
            m = pr.margin
            img = pm.toImage()
            # the first row below the card is (offset - 0.5) px inside the shadow's edge: the linear ramp is at
            # alpha * (0.5 + that / blur) there, so a quantised peak (0.329 for 0.35) shows
            a = img.pixelColor(m + 100, m + 100).alphaF()
            self.assertAlmostEqual(a, pr.alpha * (0.5 + (pr.offset - 0.5) / pr.blur), delta=0.008, msg=mode)

    # ---- real drags in the EQ editor (own process: the main window must not leak style state) ----
    def test_real_ball_knob_and_preamp_drags_draw_no_shadow_after_the_first_frame(self):
        r = _run_qt_script(HEADER + textwrap.dedent("""
            from PyQt6.QtCore import Qt, QPoint
            from PyQt6.QtTest import QTest
            from squigmatch.ui import widgets
            from squigmatch.manual_eq import Band, ManualEq
            from squigmatch.ui.eq_editor import BandCard
            win = MainWindow(); win.resize(1720, 1040); win.show()
            def settle(n=30):
                for _ in range(n):
                    app.processEvents(); time.sleep(0.005)
            settle()
            ed = win.eq_editor
            ed.model = ManualEq([Band("PK", 80, 3.0, 1.0), Band("PK", 250, -2.5, 1.0), Band("PK", 1000, -4.5, 1.41),
                                 Band("PK", 3000, 5.0, 2.0), Band("PK", 6000, -3.0, 2.0), Band("PK", 10000, 2.0, 1.0)])
            ed.refresh(); win.tabs.setCurrentIndex(3); settle(40)
            ed.view_seg.set_current(0); ed._show_view(0); settle(30)
            win.grab()
            S = widgets.SHADOW_STATS
            def run(name, step):
                later = later_passes = 0
                builds0 = S["builds"]
                for i in range(60):
                    d0, p0 = S["draws"], S["passes"]
                    step(i); app.processEvents()
                    if i:                       # frame 0 may repaint panels whole (the selection moves to the dragged band)
                        later += S["draws"] - d0
                        later_passes += S["passes"] - p0
                print(name, "draws after frame 0:", later, "paint passes after frame 0:", later_passes, "builds", S["builds"] - builds0)
                assert later == 0 and later_passes == 0 and S["builds"] == builds0, (name, later, later_passes)
            run("ball", lambda i: ed.graph.band_dragged.emit(2, 800 + i * 10, -4 + 0.05 * i))
            knob = win.findChildren(BandCard)[0].gain_knob
            c = QPoint(knob.width() // 2, knob.height() // 2)
            QTest.mousePress(knob, Qt.MouseButton.LeftButton, Qt.KeyboardModifier.NoModifier, c)
            run("knob", lambda i: QTest.mouseMove(knob, QPoint(c.x(), c.y() - i)))
            QTest.mouseRelease(knob, Qt.MouseButton.LeftButton, Qt.KeyboardModifier.NoModifier, QPoint(c.x(), c.y() - 60))
            sl = ed.preamp_slider
            run("preamp", lambda i: sl.setValue(sl.minimum() + i * 5))
            print("OK")
        """))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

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
        self.assertEqual([r for r in reduced if "(no sheen)" in r[2]], [], "the sheen must never be dropped")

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
