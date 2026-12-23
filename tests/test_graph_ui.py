"""Graph features: curve colours (ui.json), random palettes, zoom and full screen.

The Qt checks run in a subprocess (like the other GUI tests in this repo), offscreen, with SQUIGMATCH_HOME
pointed at a temp folder so the real settings file is never touched.
"""
import textwrap
import unittest

from tests.test_audio_and_ui import _run_qt_script

HEADER = r"""
import os, sys, tempfile
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp(prefix="sm-graph-ui-")
"""


class GraphUiTests(unittest.TestCase):
    def _check(self, body):
        r = _run_qt_script(HEADER + textwrap.dedent(body))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_ui_settings_roundtrip_and_corrupt_fallback(self):
        self._check("""
            from squigmatch.ui import ui_settings as us
            defaults = us.default_graph_colours()
            assert us.load_graph_colours() == defaults              # no file yet
            assert us.save_graph_colours({"target": "#ABCDEF", "source": "#123456", "error": "not a colour"})
            got = us.load_graph_colours()
            assert got["target"] == "#abcdef" and got["source"] == "#123456"
            assert got["error"] == defaults["error"]                # invalid entry -> default
            assert got["eq"] == defaults["eq"]                      # missing entry -> default
            assert sorted(p.name for p in us.ui_path().parent.iterdir() if p.name.startswith("ui") and p.suffix != ".lock") == ["ui.json"]
            us.save_ui({**us.load_ui(), "other": 7})
            us.save_graph_colours(got)
            assert us.load_ui()["other"] == 7                       # other keys survive a colour save
            us.ui_path().write_text("{not json", encoding="utf-8")  # corrupt file
            assert us.load_graph_colours() == defaults and us.load_ui() == {}
            us.ui_path().write_text("[1, 2, 3]", encoding="utf-8")  # valid JSON, wrong shape
            assert us.load_graph_colours() == defaults
            us.ui_path().write_text(\"\"\"{"graph_colours": "oops"}\"\"\", encoding="utf-8")
            assert us.load_graph_colours() == defaults
            print("OK")
        """)

    def test_random_gives_five_distinct_colours(self):
        self._check("""
            import colorsys, random, re
            from squigmatch.ui import ui_settings as us
            for seed in range(200):
                cols = us.random_graph_colours(random.Random(seed))
                assert set(cols) == set(us.GRAPH_KEYS)
                assert len(set(cols.values())) == 5, cols
                for hx in cols.values():
                    assert re.match(r"^#[0-9a-f]{6}$", hx), hx
                    r, g, b = (int(hx[i:i + 2], 16) / 255 for i in (1, 3, 5))
                    _h, light, _s = colorsys.rgb_to_hls(r, g, b)
                    assert abs(light - 0.65) < 0.02, (hx, light)
            print("OK")
        """)

    def test_colour_change_applies_to_curve_pen_and_persists(self):
        self._check("""
            from PyQt6.QtWidgets import QApplication
            app = QApplication(sys.argv)
            import random
            from squigmatch.ui import ui_settings as us
            from squigmatch.ui.graph import ResponseGraph
            g = ResponseGraph()
            g.set_colours({"target": "#112233", "eq": "#445566"})
            assert g.curves["target"].opts["pen"].color().name() == "#112233"
            assert g.curves["target_glow"].opts["pen"].color().name() == "#112233"
            assert g.curves["eq"].opts["pen"].color().name() == "#445566"
            assert g.nodes.opts["brush"].color().name() == "#445566"
            assert g.chips["target"].icon().isNull() is False
            assert us.load_graph_colours()["target"] == "#112233"   # saved to ui.json
            assert ResponseGraph().colours()["target"] == "#112233"  # and loaded on start
            g.set_colours(us.random_graph_colours(random.Random(3)))
            pens = {k: g.curves[k].opts["pen"].color().name() for k in ("target", "source", "post", "eq", "error")}
            assert len(set(pens.values())) == 5, pens
            assert pens == {k: g.colours()[k] for k in pens}
            g.set_colours(us.default_graph_colours())
            assert g.curves["post"].opts["pen"].color().name() == us.default_graph_colours()["post"]
            print("OK")
        """)

    def test_zoom_flag_stops_autoscale_and_reset_clears_it(self):
        self._check("""
            import math
            import numpy as np
            from PyQt6.QtWidgets import QApplication
            app = QApplication(sys.argv)
            from squigmatch.dsp import FREQ_GRID
            from squigmatch.ui.graph import ResponseGraph, X_MIN, X_MAX
            g = ResponseGraph()
            noise = np.random.default_rng(0).normal(0, 3, FREQ_GRID.size)
            c = {"src": noise, "tgt": noise + 1, "tgt_raw": noise, "post": noise, "err": noise * 0.1, "filters": []}
            g.set_data(c, {}, 20, 20000)
            assert not g.zoomed
            near = lambda a, b: all(abs(x - y) < 1e-6 for x, y in zip(a, b))
            assert near(g.top.viewRange()[0], (X_MIN, X_MAX))
            g.top.setXRange(math.log10(100), math.log10(1000), padding=0.0)
            g.top.vb.sigRangeChangedManually.emit([True, False])   # what a mouse wheel or drag reports
            assert g.zoomed
            g._autoscale()
            g.set_data(c, {}, 20, 20000)
            assert near(g.top.viewRange()[0], (2, 3)), g.top.viewRange()[0]
            assert near(g.bottom.viewRange()[0], (2, 3))          # the charts stay x-linked
            g.reset_view()
            assert not g.zoomed
            assert near(g.top.viewRange()[0], (X_MIN, X_MAX))
            assert near(g.bottom.viewRange()[0], (X_MIN, X_MAX))
            print("OK")
        """)

    def test_fullscreen_moves_graph_to_window_and_back(self):
        self._check("""
            from PyQt6.QtWidgets import QApplication
            app = QApplication(sys.argv)
            from squigmatch.ui.graph import ResponseGraph
            from squigmatch.ui.widgets import Card
            card = Card("Frequency response")
            g = ResponseGraph()
            card.add(g, stretch=1)
            index = card.body.indexOf(g)
            assert g.parentWidget() is card and not g.is_fullscreen()
            g.toggle_fullscreen()
            assert g.is_fullscreen()
            win = g.parentWidget()
            assert win is not card and win.isWindow(), win
            assert card.body.indexOf(g) == -1                     # no longer in the card
            g.toggle_fullscreen()
            assert not g.is_fullscreen()
            assert g.parentWidget() is card, g.parentWidget()
            assert card.body.indexOf(g) == index
            print("OK")
        """)


if __name__ == "__main__":
    unittest.main()
