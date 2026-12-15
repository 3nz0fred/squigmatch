"""Windows polish pass: the geometry of the tab row, the toolbar bar, the Source and Target cards, the per-side combo,
the star / Mine buttons and the Glass strip corners, measured on the real widgets (mapped to window coordinates).

Each look runs in its own process (building the real main window must not leak style state into other tests); the
script prints one JSON object and the tests read it. Dark theme; 1720 px wide, and 1280 px for the tab-centring and
no-clipping checks."""
import json
import os
import textwrap
import unittest

from tests.test_audio_and_ui import _run_qt_script
from tests.test_settings_ui import HEADER

SCRIPT = HEADER + textwrap.dedent("""
    import json, os
    from PyQt6.QtCore import QPoint
    from PyQt6.QtWidgets import QPushButton, QToolButton, QLabel, QComboBox, QFrame
    material, width = os.environ["LOOK"], int(os.environ["WIDTH"])
    us.save_style(material)
    us.set_setting("theme", "dark")
    win = MainWindow()
    win.resize(width, 1040)
    win.show()

    def settle():
        for _ in range(40):
            app.processEvents()
            time.sleep(0.01)
    settle()

    def box(w):
        p = w.mapTo(win, QPoint(0, 0))
        return [p.x(), p.y(), w.width(), w.height()]

    def px(w, x, y):
        c = win.grab().toImage().pixelColor(w.mapTo(win, QPoint(x, y)).x(), w.mapTo(win, QPoint(x, y)).y())
        return [c.red(), c.green(), c.blue()]

    probe = QComboBox()
    probe.ensurePolished()
    out = {"probe_h": probe.sizeHint().height(), "width": width, "win_w": win.width(), "glass": style.is_glass()}
    tb = win.tabs.tabBar()
    span_l = tb.mapTo(win, QPoint(tb.tabRect(0).left(), 0)).x()
    span_r = tb.mapTo(win, QPoint(tb.tabRect(tb.count() - 1).right(), 0)).x()
    out["tabbar"] = box(tb)
    out["tab_span"] = [span_l, span_r]
    out["tabbar_name"] = tb.objectName()
    out["tabbar_sheet"] = tb.styleSheet()
    out["tab_y"] = [tb.mapTo(win, QPoint(0, 0)).y(), tb.height()]
    out["presets"] = box(win.presets_btn)
    out["settings"] = box(win.settings_btn)
    if style.is_glass():
        b = box(tb)
        out["tab_corner_px"] = px(tb, 2, 2)
        out["tab_outside_px"] = [px(win, b[0] - 12, 2)]

    def chain(w):
        names = []
        while w is not None:
            names.append(w.objectName())
            w = w.parentWidget()
        return names

    def toolbar_of(ws):
        w = ws.norm_combo
        while w is not None and w.objectName() != "toolbar":
            w = w.parentWidget()
        return w

    for kind in ("iem", "headphone"):
        ws = win.workspaces[kind]
        win.tabs.setCurrentWidget(ws)
        ws.rig_warn.setText("")
        settle()
        bar = toolbar_of(ws)
        info = {"has_bar": bar is not None}
        if bar is not None:
            info["bar"] = box(bar)
            info["bar_class"] = type(bar).__name__
            kids = []
            for i in range(bar.layout().count()):
                w = bar.layout().itemAt(i).widget()
                if w is not None and w.isVisibleTo(bar):
                    kids.append({"name": type(w).__name__ + ":" + (getattr(w, "text", lambda: "")() or ""),
                                 "box": box(w), "min_w": w.minimumSizeHint().width(),
                                 "is_label": isinstance(w, QLabel)})
            info["kids"] = kids
            info["combo_h"] = ws.norm_combo.height()
            info["bar_px"] = px(bar, 8, bar.height() // 2)
            info["bar_corner_px"] = px(bar, 1, 1)
        out["toolbar_" + kind] = info
        if bar is None:
            continue
        # stress: a long rig warning, the converter button and the badge, at this width
        ws.rig_warn.setProperty("glassPill", True)
        from squigmatch.ui.widgets import repolish
        repolish(ws.rig_warn)
        ws.rig_warn.setText("The target was measured on another rig: " + "levels may differ, " * 12)
        ws.rig_badge_lbl.setText("711 to 5128")
        ws.rig_badge_lbl.setVisible(True)
        ws.converter_btn.setVisible(True)
        if width < 1720:       # the window itself cannot get narrower than its widest tab (Compare); the bar can
            bar.setFixedWidth(width - 32)
        settle()
        st = {"bar": box(bar), "kids": []}
        for i in range(bar.layout().count()):
            w = bar.layout().itemAt(i).widget()
            if w is not None and w.isVisibleTo(bar):
                st["kids"].append({"name": type(w).__name__ + ":" + (getattr(w, "text", lambda: "")() or ""),
                                   "box": box(w), "min_w": w.minimumSizeHint().width(),
                                   "is_label": isinstance(w, QLabel), "hint_h": w.sizeHint().height()})
        long_text = ws.rig_warn.text()
        ws.rig_warn.setWordWrap(False)
        ws.rig_warn.setText("Rig mismatch")
        ws.rig_warn.setMinimumWidth(0)
        settle()
        img = ws.rig_warn.grab().toImage()              # where the first glyph pixel is, from the left edge of the box
        bgc = img.pixelColor(4, img.height() // 2)
        first = next(x for x in range(2, img.width())
                     if any(abs(getattr(img.pixelColor(x, y), c)() - getattr(bgc, c)()) > 60
                            for y in range(img.height() // 2 - 3, img.height() // 2 + 4) for c in ("red", "green", "blue")))
        st["warn_inset"] = [first, 0]
        ws.rig_warn.setWordWrap(True)
        ws.rig_warn.setText(long_text)
        out["stress_" + kind] = st
        ws.rig_warn.setProperty("glassPill", False)
        repolish(ws.rig_warn)
        ws.rig_warn.setText("")
        ws.rig_badge_lbl.setVisible(False)
        ws.converter_btn.setVisible(False)
        settle()

    for kind in ("iem", "headphone"):
        ws = win.workspaces[kind]
        win.tabs.setCurrentWidget(ws)
        settle()
        sides = {}
        for side in ("source", "target"):
            card = ws.side_cards[side]
            load = next(b for b in card.findChildren(QPushButton) if b.text() == "Load")
            imp = next(b for b in card.findChildren(QPushButton) if b.text().startswith("Import"))
            sides[side] = {"card": box(card), "title": box(card.title_lbl), "search": box(ws.search[side]),
                           "load": box(load), "import": box(imp), "star": box(ws.fav_btn[side]),
                           "mine": box(ws.mine_btn[side]), "quick": box(ws.quick[side]),
                           "star_name": ws.fav_btn[side].objectName(), "mine_name": ws.mine_btn[side].objectName(),
                           "star_cls": type(ws.fav_btn[side]).__name__, "star_sheet": ws.fav_btn[side].styleSheet(),
                           "mine_sheet": ws.mine_btn[side].styleSheet(),
                           "variant_visible": ws.variant_combo[side].isVisibleTo(card),
                           "variant_count": ws.variant_combo[side].count()}
        out["cards_" + kind] = sides

    ct = win.compare_tab
    win.tabs.setCurrentWidget(ct)
    settle()
    cbar = ct.norm_combo.parentWidget()
    ckids = []
    for i in range(cbar.layout().count()):
        w = cbar.layout().itemAt(i).widget()
        if w is not None and w.isVisibleTo(cbar):
            ckids.append({"name": type(w).__name__ + ":" + (getattr(w, "text", lambda: "")() or ""), "box": box(w),
                          "is_label": isinstance(w, QLabel)})
    out["compare_bar"] = {"name": cbar.objectName(), "box": box(cbar), "kids": ckids}

    # the per-side combo: hidden while empty; with items it has the input frame (same pixels as the search field's)
    ws = win.workspaces["iem"]
    win.tabs.setCurrentWidget(ws)
    combo = ws.variant_combo["source"]
    entry = {"variants": [{"name": "Tips A"}, {"name": "Tips B"}]}
    ws._fill_variants("source", entry, 0)
    settle()
    out["variant_two_visible"] = combo.isVisibleTo(ws)
    out["variant_two_enabled"] = combo.isEnabled()
    def frame_delta(w):
        # the fill inside the field minus what lies just outside its left edge: the field's frame, as drawn
        inside, outside = px(w, 6, w.height() // 2), px(w, -6, w.height() // 2)
        return [a - b for a, b in zip(inside, outside)]
    out["variant_two_px"] = frame_delta(combo)
    out["variant_search_px"] = frame_delta(ws.search["source"])
    out["variant_two_box"] = box(combo)
    ws._fill_variants("source", {"variants": [{"name": "Only"}]}, 0)
    settle()
    out["variant_one_visible"] = combo.isVisibleTo(ws)
    out["variant_one_px"] = frame_delta(combo)
    ws._fill_variants("source", None, 0)
    settle()
    out["variant_none_visible"] = combo.isVisibleTo(ws)
    out["strip_qss"] = [l for l in app.styleSheet().splitlines() if l.startswith("#glassStrip {") or l.startswith('QLabel[glassPill')]
    print("JSON" + json.dumps(out))
""")

FONTS = "C:/Windows/Fonts"
_CACHE: dict = {}


def run(look: str, width: int = 1720) -> dict:
    key = (look, width)
    if key not in _CACHE:
        env = {"QT_QPA_FONTDIR": FONTS} if os.path.isdir(FONTS) else {}
        r = _run_qt_script(SCRIPT, LOOK=look, WIDTH=str(width), **env)
        assert r.returncode == 0, r.stderr[-3000:]
        line = next(l for l in r.stdout.splitlines() if l.startswith("JSON"))
        _CACHE[key] = json.loads(line[4:])
    return _CACHE[key]


def cy(b):
    return b[1] + b[3] / 2


def cx(b):
    return b[0] + b[2] / 2


LOOKS = ("flat", "glass")


class TabRowTests(unittest.TestCase):
    def test_tab_bar_is_centred_on_the_window(self):
        for look in LOOKS:
            for width in (1720, 1280):
                d = run(look, width)
                centre = d["win_w"] / 2
                self.assertLessEqual(abs(cx(d["tabbar"]) - centre), 2, (look, width, d["tabbar"], centre))
                span = (d["tab_span"][0] + d["tab_span"][1]) / 2
                self.assertLessEqual(abs(span - centre), 2, (look, width, d["tab_span"], centre))

    def test_presets_and_settings_stay_at_the_right_edge_and_clear_of_the_tabs(self):
        for look in LOOKS:
            for width in (1720, 1280):
                d = run(look, width)
                right = d["settings"][0] + d["settings"][2]
                self.assertGreaterEqual(right, d["win_w"] - 24, (look, width))
                self.assertLessEqual(d["settings"][0] + d["settings"][2], d["win_w"])
                self.assertLess(d["tabbar"][0] + d["tabbar"][2], d["presets"][0], (look, width))

    def test_presets_and_settings_sit_on_the_tab_row_centre_line(self):
        for look in LOOKS:
            d = run(look)
            row = d["tab_y"][0] + d["tab_y"][1] / 2
            for key in ("presets", "settings"):
                self.assertLessEqual(abs(cy(d[key]) - row), 1, (look, key, cy(d[key]), row))

    def test_glass_tab_pill_has_air_below_it(self):
        d = run("glass")
        gap = d["cards_iem"]["source"]["card"][1] - (d["tab_y"][0] + d["tab_y"][1])
        self.assertGreaterEqual(gap, 8, gap)

    def test_glass_tab_bar_is_no_square_box(self):
        d = run("glass")
        h = d["tabbar"][3]
        if d["tabbar_name"] == "glassStrip":              # a backing is allowed only as a pill, sized to the tabs
            self.assertIn(f"border-radius: {h // 2}px", d["tabbar_sheet"])
            self.assertLessEqual(d["tabbar"][2], d["tab_span"][1] - d["tab_span"][0] + 8)
        corner, outside = d["tab_corner_px"], d["tab_outside_px"][0]
        self.assertLessEqual(max(abs(a - b) for a, b in zip(corner, outside)), 14,
                             f"the tab bar's corner is painted like a square box: {corner} vs {outside}")

    def test_flat_tab_bar_has_no_box(self):
        d = run("flat")
        self.assertEqual(d["strip_qss"], [])


class ToolbarTests(unittest.TestCase):
    def test_toolbar_is_one_frame_with_the_card_colour(self):
        from squigmatch.ui import style
        for kind in ("iem", "headphone"):
            d = run("flat")["toolbar_" + kind]
            self.assertTrue(d["has_bar"], kind)
            self.assertEqual(d["bar_class"], "QFrame")
            card = style.palette("dark")["CARD"].lstrip("#")
            self.assertEqual("".join(f"{v:02x}" for v in d["bar_px"]).upper(), card.upper())
            bg = style.palette("dark")["BG"].lstrip("#")
            self.assertEqual("".join(f"{v:02x}" for v in d["bar_corner_px"]).upper(), bg.upper(),
                             "the corner is rounded: it shows the window colour")
            g = run("glass")["toolbar_" + kind]
            self.assertTrue(g["has_bar"], kind)
            self.assertNotEqual(g["bar_px"], g["bar_corner_px"])

    def test_every_control_has_the_combo_height_and_one_centre_line(self):
        for look in LOOKS:
            for kind in ("iem", "headphone"):
                d = run(look)["toolbar_" + kind]
                combo_h = run(look)["probe_h"]            # an unconstrained combo box, as the style sizes it
                self.assertEqual(d["combo_h"], combo_h)
                controls = [k for k in d["kids"] if not k["is_label"]]
                self.assertGreaterEqual(len(controls), 5 if kind == "iem" else 4)
                for k in controls:
                    self.assertEqual(k["box"][3], combo_h, (look, kind, k["name"]))
                centres = [cy(k["box"]) for k in d["kids"]]
                self.assertLessEqual(max(centres) - min(centres), 1, (look, kind, [(k["name"], cy(k["box"])) for k in d["kids"]]))

    def test_nothing_clips_at_1280_wide_even_with_every_optional_part_shown(self):
        for look in LOOKS:
            for kind in ("iem", "headphone"):
                d = run(look, 1280)["stress_" + kind]
                bar = d["bar"]
                for k in d["kids"]:
                    b = k["box"]
                    self.assertGreaterEqual(b[0], bar[0], (look, kind, k["name"]))
                    self.assertLessEqual(b[0] + b[2], bar[0] + bar[2], (look, kind, k["name"]))
                    self.assertGreaterEqual(b[1], bar[1], (look, kind, k["name"]))
                    self.assertLessEqual(b[1] + b[3], bar[1] + bar[3], (look, kind, k["name"]))
                    if k["name"].startswith("QLabel:The target"):     # the warning wraps, it may not be squeezed to nothing
                        self.assertGreater(b[2], 150)
                        continue
                    self.assertGreaterEqual(b[2], k["min_w"], (look, kind, k["name"], b, k["min_w"]))
                last = max(k["box"][0] + k["box"][2] for k in d["kids"])
                self.assertLessEqual(last, bar[0] + bar[2] - 8, "the last control keeps a margin from the right edge")
                centres = [cy(k["box"]) for k in d["kids"] if not k["name"].startswith("QLabel:The target")]
                self.assertLessEqual(max(centres) - min(centres), 1.01, (look, kind, d["kids"]))


class CardTests(unittest.TestCase):
    def test_source_and_target_rows_line_up(self):
        for look in LOOKS:
            for kind in ("iem", "headphone"):
                s = run(look)["cards_" + kind]
                for row in ("title", "search", "load"):
                    a, b = cy(s["source"][row]), cy(s["target"][row])
                    self.assertLessEqual(abs(a - b), 1, (look, kind, row, a, b))
                self.assertLessEqual(abs(cy(s["source"]["import"]) - cy(s["target"]["import"])), 1)

    def test_variant_combo_is_hidden_while_empty_and_framed_like_an_input(self):
        for look in LOOKS:
            d = run(look)
            for kind in ("iem", "headphone"):
                for side in ("source", "target"):
                    c = d["cards_" + kind][side]
                    self.assertEqual(c["variant_count"], 0)
                    self.assertFalse(c["variant_visible"], (look, kind, side))
            self.assertTrue(d["variant_two_visible"])
            self.assertTrue(d["variant_two_enabled"])
            self.assertLessEqual(max(abs(a - b) for a, b in zip(d["variant_two_px"], d["variant_search_px"])), 6,
                                 f"{look}: same frame as the search field {d['variant_two_px']} {d['variant_search_px']}")
            self.assertGreater(max(abs(v) for v in d["variant_search_px"]), 1, "the frame is visible at all")
            self.assertTrue(d["variant_one_visible"])
            self.assertLessEqual(max(abs(a - b) for a, b in zip(d["variant_one_px"], d["variant_search_px"])), 6,
                                 f"{look}: a disabled one keeps the frame {d['variant_one_px']} {d['variant_search_px']}")
            self.assertFalse(d["variant_none_visible"])

    def test_star_and_mine_are_tonal_pills_at_the_row_height(self):
        for look in LOOKS:
            for kind in ("iem", "headphone"):
                for side in ("source", "target"):
                    c = run(look)["cards_" + kind][side]
                    for key in ("star", "mine"):
                        self.assertEqual(c[key + "_name"], "tonalTool")
                        self.assertEqual(c["star_cls"], "QToolButton")
                        self.assertEqual(c[key][3], c["quick"][3], (look, kind, side, key))
                        self.assertIn(f"border-radius: {c['quick'][3] // 2}px", c[key + "_sheet"])
                        self.assertLessEqual(abs(cy(c[key]) - cy(c["quick"])), 1)


class GlassPaddingTests(unittest.TestCase):
    def test_rig_warning_box_has_padding_in_glass(self):
        for kind in ("iem", "headphone"):
            side, _ = run("glass", 1720)["stress_" + kind]["warn_inset"]
            self.assertGreaterEqual(side, 9, (kind, side))         # the first glyph is at least the chip padding in

    def test_toolbar_text_insets_match_at_both_ends(self):
        for look in LOOKS:
            d = run(look)["toolbar_iem"]
            first, last = d["kids"][0], d["kids"][-1]
            left = first["box"][0] - d["bar"][0] + 8 + 1          # a plain button's text starts 8 px inside it
            right = d["bar"][0] + d["bar"][2] - (last["box"][0] + last["box"][2])
            self.assertLessEqual(abs(left - right - 1), 3, (look, left, right))

    def test_compare_toolbar_is_a_bar_with_inner_padding(self):
        for look in LOOKS:
            c = run(look)["compare_bar"]
            self.assertEqual(c["name"], "toolbar")
            h = run(look)["probe_h"]
            bar = c["box"]
            first, last = c["kids"][0], c["kids"][-1]
            self.assertGreaterEqual(first["box"][0] - bar[0], 12, look)
            self.assertGreaterEqual(bar[0] + bar[2] - (last["box"][0] + last["box"][2]), 12, look)
            for k in c["kids"]:
                if not k["is_label"]:
                    self.assertEqual(k["box"][3], h, (look, k["name"]))
            centres = [cy(k["box"]) for k in c["kids"]]
            self.assertLessEqual(max(centres) - min(centres), 1, (look, centres))


class StripCornerTests(unittest.TestCase):
    def test_strip_radius_is_the_chip_radius_and_pills_are_pills(self):
        from squigmatch.ui import style
        chip = style.RADIUS["chip"]
        qss = style.stylesheet(style.palette("dark"), "glass")
        rules = [l for l in qss.splitlines() if l.startswith("#glassStrip {") or l.startswith('QLabel[glassPill')]
        self.assertEqual(len(rules), 2)
        for r in rules:
            self.assertIn(f"border-radius: {chip}px", r)
        d = run("glass")
        self.assertEqual(len(d["strip_qss"]), 2)


if __name__ == "__main__":
    unittest.main()
