"""One set of corner sizes and text sizes on Windows (style.RADIUS, style.TYPE), and graphs drawn in the app font."""
import os
import re
import sys
import textwrap
import unittest
from pathlib import Path

from squigmatch.ui import glass_spec, style

from tests.test_audio_and_ui import _run_qt_script

RULE = re.compile(r"([^{}]+)\{([^{}]*)\}")
UI = Path(__file__).resolve().parent.parent / "squigmatch" / "ui"
FONTS = "C:/Windows/Fonts"
REAL_FONTS = sys.platform == "win32" and os.path.isdir(FONTS)

# Selectors that may use a TRACK radius, and only those.
TRACK_SELECTORS = {"track": ("QProgressBar",), "scrollbar": ("QScrollBar::handle",), "check": ("QCheckBox::indicator",)}
PILL_RADII = {h // 2 for h in style.BUTTON_HEIGHT.values()}


def _decls(body: str) -> dict:
    out = {}
    for part in body.split(";"):
        if ":" in part:
            k, v = part.split(":", 1)
            out[k.strip()] = v.strip()
    return out


def _px(v: str) -> int:
    return int(re.match(r"-?(\d+)px", v).group(1))


def _check_radii(test, qss: str, label: str, glass_ok: bool, glass_radius: int | None = None) -> int:
    """Every radius in `qss` is a RADIUS token, a TRACK radius on its own selector, a button pill (half a measured class
    height, on a QPushButton selector), or (Glass only) the strip/pill 6 and the panel radius_px on their selectors."""
    n = 0
    qss = re.sub(r"/\*.*?\*/", "", qss, flags=re.S)
    for sel, body in RULE.findall(qss):
        sel = sel.strip()
        for key, val in _decls(body).items():
            if not key.endswith("radius"):
                continue
            r = _px(val)
            n += 1
            ok = r in style.RADIUS.values()
            for name, sels in TRACK_SELECTORS.items():
                ok = ok or (r == style.TRACK_RADIUS[name] and any(sel.startswith(s) for s in sels))
            ok = ok or (r in PILL_RADII and "QPushButton" in sel)
            if glass_ok:
                ok = ok or (r == 6 and (sel.startswith("#glassStrip") or sel.startswith("QLabel[glassPill")))
                ok = ok or (r == glass_radius and sel.split(" ")[0] in ("QFrame#card", "QFrame#stat"))
            test.assertTrue(ok, f"{label}: {sel} {key}: {val}")
    return n


class RadiusTests(unittest.TestCase):
    def test_tokens(self):
        self.assertEqual(style.RADIUS, {"panel": 20, "menu": 12, "input": 12, "chip": 8})
        self.assertEqual(style.TYPE, {"heading": (22, 600), "title": (16, 600), "body": (13, 400),
                                      "label": (12, 500), "caption": (11, 400)})

    def test_qss_radii_are_tokens(self):
        radius = int(glass_spec.glass_values()["radius_px"])
        for t in style.THEMES:
            self.assertGreater(_check_radii(self, style.stylesheet(style.palette(t), "current"), f"{t}/current", False), 20)
            self.assertGreater(_check_radii(self, style.stylesheet(style.palette(t), "glass"), f"{t}/glass", True, radius), 20)

    def test_current_qss_has_no_glass_radius(self):
        """6 (Glass strip and pill) is not a Current radius, and the Current card uses the panel token."""
        qss = style.stylesheet(style.palette("dark"), "current")
        self.assertNotIn("border-radius: 6px", qss)
        card = next(l for l in qss.splitlines() if l.startswith("QFrame#card"))
        self.assertIn(f"border-radius: {style.RADIUS['panel']}px", card)

    def test_device_tab_qss_radii_are_tokens(self):
        from squigmatch.ui import device_tab
        self.assertGreater(_check_radii(self, device_tab._qss(), "device tab", False), 10)

    def test_no_literal_radii_or_sizes_in_widget_style_sheets(self):
        """A stray `border-radius: 8px` or `font-size: 13px` in a widget's own style sheet would dodge the tokens; the
        radius of a code-sized widget is computed from its size (style.pill, or `{22 // 2}px`)."""
        bad = []
        for f in sorted(UI.glob("*.py")):
            if f.name == "style.py":
                continue
            for n, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
                if re.search(r"(border-[a-z-]*radius|font-size)\s*:\s*\d+(\.\d+)?px", line):
                    bad.append(f"{f.name}:{n}: {line.strip()[:90]}")
        self.assertEqual(bad, [])

    def test_no_stray_font_sizes(self):
        sizes = {s for s, _w in style.TYPE.values()}
        for t in style.THEMES:
            qss = style.stylesheet(style.palette(t), "current")
            for m in re.finditer(r"font-size:\s*(\d+)px", qss):
                self.assertIn(int(m.group(1)), sizes, m.group(0))

    def test_current_qss_sets_no_button_height_but_the_round_button(self):
        """Code sizes some buttons (setFixedSize, setMinimumHeight): the style sheet must not fix any other height."""
        qss = re.sub(r"/\*.*?\*/", "", style.stylesheet(style.palette("dark"), "current"), flags=re.S)
        for sel, body in RULE.findall(qss):
            if "QPushButton" in sel and ("min-height" in body or "max-height" in body):
                self.assertEqual(sel.strip(), "QPushButton#round")

    @unittest.skipUnless(REAL_FONTS, "button heights need the Windows fonts")
    def test_button_height_table_matches_the_rendered_buttons(self):
        r = _run_qt_script(textwrap.dedent(r"""
            from PyQt6.QtWidgets import QApplication, QPushButton, QWidget, QVBoxLayout
            app = QApplication([])
            from squigmatch.ui import style, device_tab
            style.apply(app, "dark", "current")
            host = QWidget(); host.setStyleSheet(device_tab._qss()); lay = QVBoxLayout(host)
            names = {"default": None, "start": "start", "round": "round", "chip": "chip", "segment": "segment",
                     "showAll": "showAll", "linkBtn": "linkBtn", "legendX": "legendX"}
            for key, obj in names.items():
                b = QPushButton("HIDE" if key == "legendX" else "Hello")
                if obj:
                    b.setObjectName(obj)
                b.setCheckable(obj in ("chip", "segment", "showAll"))
                lay.addWidget(b)
            host.show()
            for _ in range(10): app.processEvents()
            for key, i in zip(names, range(lay.count())):
                h = lay.itemAt(i).widget().sizeHint().height()
                assert h == style.BUTTON_HEIGHT[key], (key, h, style.BUTTON_HEIGHT[key])
            print("OK")
        """), QT_QPA_FONTDIR=FONTS)
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])


class SizedWidgetTests(unittest.TestCase):
    """Widgets that size themselves in code keep that size and shape under the app style sheet, Current and Glass."""

    SCRIPT = r"""
        import os, tempfile, re
        os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp(prefix="sm-sized-")
        from unittest.mock import MagicMock
        from PyQt6.QtWidgets import QApplication, QPushButton
        app = QApplication([])
        from squigmatch.ui import style
        style.apply(app, "dark", "%s")
        from squigmatch import compare
        from squigmatch.ui.main_window import MainWindow
        w = MainWindow(); w.resize(1720, 1040); w.show()
        ed = w.eq_editor
        w.tabs.setCurrentIndex(3)
        ed.add_band()
        for _ in range(30): app.processEvents()

        def radius(widget):
            sheet = widget.styleSheet()
            m = re.search(r"border-radius:\s*(\d+)px", sheet)
            return int(m.group(1)) if m else None

        def check(label, widget, want_w, want_h, pill=True):
            assert (widget.width(), widget.height()) == (want_w, want_h), (label, widget.width(), widget.height())
            if pill:
                assert radius(widget) == min(want_w, want_h) // 2, (label, radius(widget), widget.styleSheet())

        check("band reset", ed._cards[0].reset_btn, 26, 26)
        for b in (ed.undo_btn, ed.redo_btn, ed.restore_btn, ed.reset_btn):
            assert b.height() == 32 and radius(b) == 16, (b.text(), b.height(), radius(b))
        assert ed.push_btn.height() == 36 and radius(ed.push_btn) == 18, (ed.push_btn.height(), radius(ed.push_btn))

        from squigmatch.ui.theme_editor import ThemeEditor
        te = ThemeEditor(); te.show()
        seeds = [b for b in te.findChildren(QPushButton) if b.toolTip().startswith("#")]
        assert len(seeds) > 5
        for b in seeds:
            check("seed swatch", b, 22, 22)

        from squigmatch.ui.graph import ColoursDialog, ResponseGraph
        dlg = ColoursDialog(ResponseGraph()); dlg.show()
        for sw in dlg._swatches.values():
            assert (sw.width(), sw.height()) == (64, 26), (sw.width(), sw.height())

        from squigmatch.ui.compare_tab import CurveRow
        from squigmatch.ui.compare_refs import RefRow
        tab = MagicMock()
        ref = compare.CurveRef(id="a", colour="#FF9F43", model="X", label="X")
        row = CurveRow(tab, ref, "", None, 0, None); row.show()
        check("curve swatch", row.swatch, 18, 18)
        rr = RefRow(tab, ref, "", "legend", ""); rr.show()
        check("ref swatch", rr.swatch, 16, 16)
        for _ in range(10): app.processEvents()
        # round swatches stay circles in the style sheet the widget carries
        assert radius(row.swatch) == 9 and radius(rr.swatch) == 8
        print("OK")
    """

    def _run(self, family):
        r = _run_qt_script(textwrap.dedent(self.SCRIPT % family))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_sized_widgets_keep_their_size_current(self):
        self._run("current")

    def test_sized_widgets_keep_their_size_glass(self):
        self._run("glass")


class FontTests(unittest.TestCase):
    def test_font_helper(self):
        from PyQt6.QtWidgets import QApplication
        QApplication.instance() or QApplication([])
        for role, (size, weight) in style.TYPE.items():
            f = style.font(role)
            self.assertEqual(f.pixelSize(), size)
            self.assertEqual(int(f.weight()), weight)
            self.assertEqual(f.families(), [style.FONT, "Segoe UI"])

    def test_plot_fonts_use_the_app_font(self):
        r = _run_qt_script(textwrap.dedent(r"""
            import os, tempfile
            os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp(prefix="sm-tokens-")
            from PyQt6.QtWidgets import QApplication
            app = QApplication([])
            from squigmatch.ui import style
            from squigmatch.ui.graph import ResponseGraph
            from squigmatch.ui.compare_graph import CompareGraph
            from squigmatch.ui.eq_editor import EqGraph

            def ok(f):
                return f.families()[:2] == [style.FONT, 'Segoe UI']       # the app font, then the fallback Qt must use

            g, c, e = ResponseGraph(), CompareGraph(), EqGraph()
            fonts = []
            for plot in (g.top, g.bottom, c.plot, e.plot):
                for name in ("left", "bottom"):
                    fonts.append(plot.getAxis(name).style["tickFont"])
            for graph in (g, c):
                fonts += [t.textItem.font() for t, _x in graph.range_labels]
            fonts += [t.textItem.font() for t, _x in e._regions]
            fonts.append(e._label_font)
            assert fonts and all(f is not None and ok(f) for f in fonts), [f.family() for f in fonts if f is None or not ok(f)]
            print("OK")
        """))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_preset_window_title_is_on_the_title_token(self):
        r = _run_qt_script(textwrap.dedent(r"""
            import os, tempfile
            os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp(prefix="sm-tokens-")
            from PyQt6.QtWidgets import QApplication, QLabel
            app = QApplication([])
            from squigmatch.ui import style
            style.apply(app, "dark", "current")
            from squigmatch.ui.main_window import MainWindow
            from squigmatch.ui.preset_window import PresetWindow
            w = MainWindow(); w.show()
            pw = PresetWindow(w.eq_editor, lambda: None, w); pw.show()
            for _ in range(10): app.processEvents()
            title = next(l for l in pw.findChildren(QLabel) if l.text() == "Preset library")
            title.ensurePolished()
            size, weight = style.TYPE["title"]
            assert title.font().pixelSize() == size and int(title.font().weight()) == weight, (title.font().pixelSize(), title.font().weight())
            print("OK")
        """))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])
