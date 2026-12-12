"""One set of corner sizes and text sizes on Windows (style.RADIUS, style.TYPE), and graphs drawn in the app font."""
import re
import textwrap
import unittest

from squigmatch.ui import glass_spec, style

from tests.test_audio_and_ui import _run_qt_script

RULE = re.compile(r"([^{}]+)\{([^{}]*)\}")


def _decls(body: str) -> dict:
    out = {}
    for part in body.split(";"):
        if ":" in part:
            k, v = part.split(":", 1)
            out[k.strip()] = v.strip()
    return out


def _px(v: str) -> int:
    return int(re.match(r"-?(\d+)px", v).group(1))


def _is_pill(decls: dict, radius: int) -> bool:
    """A pill radius is half the control's total height: its fixed (min = max) content height plus vertical padding
    and border, declared in the same rule."""
    if "min-height" not in decls or decls.get("min-height") != decls.get("max-height"):
        return False
    pad = decls.get("padding", "0").replace("px", "").split()
    top = int(pad[0]) if pad else 0
    bottom = int(pad[2]) if len(pad) >= 3 else top
    border = 2 if re.match(r"1px", decls.get("border", "")) else 0
    total = _px(decls["min-height"]) + top + bottom + border
    return radius == total // 2


class RadiusTests(unittest.TestCase):
    def test_tokens(self):
        self.assertEqual(style.RADIUS, {"panel": 20, "menu": 12, "input": 12, "chip": 8})
        self.assertEqual(style.TYPE, {"heading": (22, 600), "title": (16, 600), "body": (13, 400),
                                      "label": (12, 500), "caption": (11, 400)})

    def test_qss_radii_are_tokens(self):
        glass = glass_spec.glass_values()
        allowed = set(style.RADIUS.values()) | set(style.TRACK_RADIUS.values())
        if glass:
            allowed |= {int(glass["radius_px"]), 6}          # Glass: the panel radius from styles.json, strips and pills
        for t in style.THEMES:
            for family in ("current", "glass"):
                qss = style.stylesheet(style.palette(t), family)
                for sel, body in RULE.findall(qss):
                    d = _decls(body)
                    for key, val in d.items():
                        if not key.endswith("radius"):
                            continue
                        r = _px(val)
                        ok = r in allowed or _is_pill(d, r)
                        self.assertTrue(ok, f"{t}/{family}: {sel.strip()} {key}: {val}")

    def test_every_push_button_class_is_a_pill_or_the_chip_radius(self):
        qss = style.stylesheet(style.palette("dark"), "current")
        seen = 0
        for sel, body in RULE.findall(qss):
            if "QPushButton" not in sel:
                continue
            d = _decls(body)
            if "border-radius" not in d:
                continue
            seen += 1
            r = _px(d["border-radius"])
            self.assertTrue(r == style.RADIUS["chip"] or _is_pill(d, r), sel.strip())
        self.assertGreater(seen, 5)

    def test_no_stray_font_sizes(self):
        sizes = {s for s, _w in style.TYPE.values()}
        for t in style.THEMES:
            qss = style.stylesheet(style.palette(t), "current")
            for m in re.finditer(r"font-size:\s*(\d+)px", qss):
                self.assertIn(int(m.group(1)), sizes, m.group(0))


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
            os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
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
