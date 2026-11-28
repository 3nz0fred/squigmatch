"""The Android app: its engine layer (no interface), its graph geometry, and the whole interface driven tap by
tap on Toga's dummy backend (no phone or emulator needed)."""
import importlib.util
import os
import subprocess
import sys
import tempfile
import textwrap
import unittest
from pathlib import Path
from unittest import mock

import numpy as np

from squigmatch import devices, dsp, export, library, measurements, squig
from squigmatch.dsp import FREQ_GRID, PEQFilter
from squigmatch_mobile import plot, session as sm
from tests.util import iem_like_curve

ROOT = Path(__file__).resolve().parents[1]
HAVE_TOGA_DUMMY = importlib.util.find_spec("toga") is not None and importlib.util.find_spec("toga_dummy") is not None


def entry(model, brand, variants=("Default",), reviewer="Rev", rig="711"):
    return {"model": model, "brand": brand, "short": model[len(brand):].strip(), "reviewer": reviewer, "rig": rig,
            "kind": "iem", "base_url": f"https://{reviewer.lower()}.test/data/",
            "variants": [{"name": v, "file": f"{model} {v}"} for v in variants],
            "label": f"{model}  —  [{reviewer} | {rig}]"}


P8 = entry("Kiwi Ears Performer 8s", "Kiwi Ears")
MK4 = entry("ThieAudio Monarch MkIV", "ThieAudio", ("mode: standard", "mode: rumble"))
HEXA = [entry("Truthear Hexa", "Truthear", reviewer=f"R{i}") for i in range(5)]
Z1R_5128 = entry("Sony IER-Z1R", "Sony", rig="5128")
INDEX = [P8, MK4, *HEXA, Z1R_5128]
TRUE_EQ = [PEQFilter("LSC", 100, 4, 0.7), PEQFilter("PK", 2500, -3, 1.2), PEQFilter("PK", 5000, 2, 3)]


def fake_download(e, variant=None, use_cache=True):
    variant = variant or e["variants"][0]
    if e["reviewer"] == "R3":
        raise FileNotFoundError("blocked")
    spl = iem_like_curve(1)
    if e is MK4:
        spl = spl + dsp.cascade_db(TRUE_EQ) + (1.0 if variant["name"] == "mode: rumble" else 0.0)
    return measurements.Measurement(spl=spl, valid=np.ones(FREQ_GRID.size, bool), label=f"{e['model']} — {e['reviewer']}",
                                    model=e["model"], reviewer=e["reviewer"], rig=e["rig"], variant=variant["name"],
                                    brand=e["brand"], short=e["short"], base_url=e["base_url"], file=variant["file"])


class SessionTests(unittest.TestCase):
    def setUp(self):
        self.lib = library.Library(os.path.join(tempfile.mkdtemp(), "library.json"))
        self.s = sm.Session(squig.KIND_IEM, self.lib, devices.BUILTIN_DEVICES)
        self.s.index = INDEX
        patcher = mock.patch.object(squig, "download_measurement", fake_download)
        patcher.start()
        self.addCleanup(patcher.stop)

    def load(self, side, e, vi=0, every=False):
        ms, skipped = self.s.download(e, vi, every)
        return self.s.set_side(side, e, vi, every, ms, skipped)

    def test_search_needs_two_letters(self):
        self.assertEqual(self.s.search("t"), [])
        self.assertEqual([e["model"] for e in self.s.search("monarch")], ["ThieAudio Monarch MkIV"])

    def test_fit_recovers_a_known_eq_and_exports_every_format(self):
        self.load("source", P8)
        self.load("target", MK4)
        self.assertEqual(self.s.describe("target"), "ThieAudio Monarch MkIV [mode: standard] by Rev (711)")
        job = self.s.prepare_fit()
        self.assertTrue(self.s.apply_fit(job, self.s.run_fit(job)))
        c = self.s.curves()
        self.assertLess(c["error_after"], 0.15)
        self.assertGreater(c["error_before"], 1.0)
        self.assertEqual(self.s.profile_name(), "Performer 8s to Monarch MkIV")
        names = {}
        for fmt in sm.FORMATS:
            name, text = self.s.export(fmt)
            names[fmt] = name
            self.assertTrue(text.strip(), fmt)
        self.assertEqual(names["apo"], "Performer 8s to Monarch MkIV.txt")
        self.assertEqual(names["wavelet"], "Performer 8s to Monarch MkIV (Wavelet).txt")
        self.assertEqual(names["device"], "Performer 8s to Monarch MkIV (Equalizer APO Peace).txt")
        _pre, filters = export.parse_apo_text(self.s.export("apo")[1])
        self.assertEqual(len(filters), len(self.s.filters))
        self.assertIn("SquigMatch", self.s.export("apo")[1].splitlines()[0])
        self.assertTrue(self.s.export("wavelet")[1].startswith("GraphicEQ: 20 "))
        self.assertIn("Preamp", self.s.filter_lines())

    def test_nothing_to_fit_or_export_says_why(self):
        with self.assertRaisesRegex(sm.NotReady, "Load a source and a target IEM first"):
            self.s.prepare_fit()
        self.load("source", P8)
        with self.assertRaisesRegex(sm.NotReady, "Load a target IEM first"):
            self.s.prepare_fit()
        self.load("target", MK4)
        with self.assertRaisesRegex(sm.NotReady, "Fit an EQ first"):
            self.s.export("apo")
        self.assertTrue(self.s.export("wavelet-clone")[1].startswith("GraphicEQ:"))  # needs no fit

    def test_different_rigs_are_refused(self):
        self.load("source", P8)
        self.load("target", Z1R_5128)
        with self.assertRaisesRegex(sm.NotReady, "711 rig and the target on a 5128 rig"):
            self.s.prepare_fit()

    def test_a_fit_for_a_pair_that_changed_meanwhile_is_dropped(self):
        self.load("source", P8)
        self.load("target", MK4)
        job = self.s.prepare_fit()
        result = self.s.run_fit(job)
        self.load("target", MK4, 1)  # the user switched variant while it was fitting
        self.assertFalse(self.s.apply_fit(job, result))
        self.assertEqual(self.s.filters, [])
        job = self.s.prepare_fit()
        self.assertTrue(self.s.apply_fit(job, self.s.run_fit(job)))
        self.assertTrue(self.load("source", P8))  # loading again clears the old EQ and says so
        self.assertEqual(self.s.filters, [])

    def test_every_reviewer_skips_the_unavailable_ones(self):
        self.load("source", HEXA[1], every=True)
        side = self.s.sides["source"]
        self.assertEqual([m.reviewer for m in side.measurements], ["R1", "R0", "R2", "R4"])
        self.assertEqual(self.s.describe("source"), "Truthear Hexa: median of 4 reviewers, 1 unavailable (711)")

    def test_lists_and_quick_pick_remember_the_variant(self):
        self.load("target", MK4, 1)
        self.assertTrue(self.s.toggle_list("target", library.FAVOURITES))
        self.assertTrue(self.s.in_list("target", library.FAVOURITES))
        (title, item), = self.s.saved_items()
        self.assertEqual((title, item.variant), ("Favourites", "mode: rumble"))
        e, vi = self.s.entry_for_item(item)
        self.assertIs(e, MK4)
        self.assertEqual(vi, 1)
        self.assertFalse(self.s.toggle_list("target", library.FAVOURITES))
        self.assertIsNone(self.s.toggle_list("source", library.OWNED))

    def test_device_and_preferences_shape_the_fit(self):
        self.load("source", P8)
        self.load("target", MK4)
        self.s.device = next(d for d in devices.BUILTIN_DEVICES if d.max_bands == 5)
        from squigmatch import prefs
        self.s.prefs = prefs.Preferences(bass_db=3.0)
        self.s.n_bands = 20
        job = self.s.prepare_fit()
        self.assertEqual(job["cfg"].n_bands, 4)  # 5 bands on the device, one taken by the bass preference
        self.assertTrue(self.s.apply_fit(job, self.s.run_fit(job)))
        self.assertLessEqual(len(self.s.all_filters()), 5)
        self.assertEqual(sm.placebo_line(10, "IEM"), "")
        self.assertIn("Placebo", sm.placebo_line(31, "IEM"))


class PlotTests(unittest.TestCase):
    def test_axes_and_polylines(self):
        lo, hi = plot.db_range([np.array([-3.2, 4.1]), np.array([0.0, 12.4])])
        self.assertEqual((lo, hi), (-5.0, 15.0))
        self.assertEqual(plot.db_range([np.array([0.0, 1.0])]), (-10.0, 15.0))
        fr = plot.Frame(400, 260, -10, 10)
        self.assertAlmostEqual(fr.x(20), fr.left)
        self.assertAlmostEqual(fr.x(20000), fr.left + fr.plot_w)
        self.assertAlmostEqual(fr.y(10), fr.top)
        self.assertAlmostEqual(fr.y(-10), fr.top + fr.plot_h)
        pts = plot.polyline(fr, np.zeros(FREQ_GRID.size))
        self.assertTrue(80 <= len(pts) <= 200)
        self.assertTrue(all(abs(y - fr.y(0)) < 1e-9 for _x, y in pts))
        self.assertEqual(plot.y_ticks(fr), [-10, -5, 0, 5, 10])
        self.assertNotIn("eq", plot.shown_curves({"src": 1, "eq": 2, "filters": []}))

    def test_two_chart_layout(self):
        class Flt:
            fc = 1000.0
        eq = np.full(FREQ_GRID.size, 4.0)
        c = {"src": np.zeros(FREQ_GRID.size), "eq": eq, "err": np.full(FREQ_GRID.size, -2.0), "filters": [Flt()]}
        top, bottom = plot.layout(c, 360, 300)
        self.assertAlmostEqual(top.height, 210)
        self.assertAlmostEqual(bottom.offset, 210)
        self.assertEqual(bottom.db_lo, -bottom.db_hi)
        self.assertGreaterEqual(bottom.db_hi, 4.0)
        (x, y), = plot.eq_nodes(bottom, eq, c["filters"])
        self.assertAlmostEqual(x, bottom.x(1000.0))
        self.assertAlmostEqual(y, bottom.y(4.0))
        full, none = plot.layout({"src": np.zeros(FREQ_GRID.size), "filters": []}, 360, 300)
        self.assertIsNone(none)
        self.assertEqual(full.height, 300)


GUI_SCRIPT = r"""
import os, sys, tempfile, time, asyncio
os.environ["TOGA_BACKEND"] = "toga_dummy"
os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp(prefix="sm-mobile-")
sys.path.insert(0, ROOT)
from tests import test_mobile as T
from squigmatch import squig
squig.build_index = lambda force=False, progress=None, max_workers=16, kind="iem": (progress("indexing…") if progress else None) or (T.INDEX if kind == "iem" else [])
squig.download_measurement = T.fake_download
from squigmatch_mobile.app import main
app = main()
loop = app.loop

def settle(sec=0.6):
    loop.run_until_complete(asyncio.sleep(sec))

settle()
print("STATUS0", app.status.text)
w = app.w
w["source"]["search"].value = "perf"; settle()
print("RESULTS", w["source"]["results"].items[1].value if len(w["source"]["results"].items) > 1 else None)
w["source"]["results"].value = T.P8["label"]; settle()
print("SOURCE", w["source"]["info"].text)
w["target"]["search"].value = "monarch"; settle()
w["target"]["results"].value = T.MK4["label"]; settle()
w["target"]["variant"].value = "mode: rumble"; settle()
print("TARGET", w["target"]["info"].text)
app.bands.value = 40; app.on_bands(app.bands)
print("PLACEBO", app.fit_btn.text, "|", app.placebo.text[:14])
app.bands.value = 6
loop.run_until_complete(app.on_fit(app.fit_btn))
print("FIT", app.status.text[:5], len(app.session.filters), app.progress.value)
print("SUMMARY", app.summary.text[:20])
from squigmatch_mobile import plot
app.on_canvas_resize(app.canvas, width=360, height=260)  # what a phone reports once the layout is done
fr = app.draw_graph()
print("GRAPH", len(app.canvas.root_state.drawing_actions) > 5, fr.db_lo < 0 < fr.db_hi)
app.on_list("target", "favourites", w["target"]["fav"])
print("FAV", w["target"]["fav"].text, len(w["source"]["quick"].items))
saved = []
from squigmatch_mobile import share
async def fake_save(_app, name, text):
    saved.append((name, text.splitlines()[0][:30]))
    return "Downloads/" + name
share.save_text = fake_save
app.fmt.value = "ParametricEQ: Poweramp, Equalizer APO, Peace"
loop.run_until_complete(app.on_save(None))
print("SAVED", saved, "|", app.status.text)
loop.run_until_complete(app.on_copy(None))
print("COPY", app.status.text)
app.set_kind("Headphones"); settle()
print("KIND", app.kind, w["source"]["info"].text)
app.set_kind("IEMs"); settle()
print("BACK", w["source"]["info"].text, len(app.session.filters))
app.on_swap(None)
print("SWAP", w["source"]["info"].text[:22], len(app.session.filters))
print("DONE")
"""


@unittest.skipUnless(HAVE_TOGA_DUMMY, "needs toga-core and toga-dummy (pip install -r requirements-lock.txt)")
class MobileInterfaceTests(unittest.TestCase):
    def test_tap_through_the_whole_app(self):
        code = GUI_SCRIPT.replace("ROOT", repr(str(ROOT)))
        r = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, timeout=300, cwd=ROOT,
                           encoding="utf-8", errors="replace", env={**os.environ, "PYTHONIOENCODING": "utf-8"})
        out = r.stdout
        self.assertEqual(r.returncode, 0, r.stderr[-4000:])
        self.assertIn("DONE", out, r.stderr[-4000:])
        self.assertIn("RESULTS Kiwi Ears Performer 8s  —  [Rev | 711]", out)
        self.assertIn("SOURCE Kiwi Ears Performer 8s\nby Rev (711)", out)
        self.assertIn("TARGET ThieAudio Monarch MkIV [mode: rumble]\nby Rev (711)", out)
        self.assertIn("PLACEBO Fit EQ · placebo strength | 🧪 Placebo mod", out)
        self.assertIn("FIT Done: 6 100", out)
        self.assertIn("SUMMARY Error up to 8 kHz: ", out)
        self.assertIn("GRAPH True True", out)
        self.assertIn("FAV ★ Favourite 2", out)
        self.assertIn("SAVED [('Performer 8s to Monarch MkIV.txt', '# SquigMatch", out)
        self.assertIn("Saved Downloads/Performer 8s to Monarch MkIV.txt.", out)
        self.assertIn("COPY Copy works on Android; use Save here.", out)
        self.assertIn("KIND headphone No source headphone yet", out)
        self.assertIn("BACK Kiwi Ears Performer 8s\nby Rev (711) 6", out)
        self.assertIn("SWAP ThieAudio Monarch MkIV 0", out)


if __name__ == "__main__":
    unittest.main()
