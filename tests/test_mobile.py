"""The Android app: its engine layer (no interface), its graph geometry, and the whole interface driven tap by
tap on Toga's dummy backend (no phone or emulator needed)."""
import os
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import numpy as np

from squigmatch import devices, dsp, export, library, measurements, squig
from squigmatch.dsp import FREQ_GRID, PEQFilter
from squigmatch_mobile import session as sm
from tests.util import iem_like_curve

ROOT = Path(__file__).resolve().parents[1]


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

    def test_a_target_curve_on_another_rig_never_blocks_a_fit(self):
        from squigmatch import rigs
        self.load("source", P8)
        m = fake_download(Z1R_5128)
        self.s.set_target_curve({"name": "JM-1 DF", "category": "standard"}, m)
        with mock.patch.object(rigs, "compensation_available", lambda: False):
            job = self.s.prepare_fit()                                  # no NotReady
            c = self.s.curves()
        self.assertTrue(c["fit_ok"])
        self.assertIn("5128 target; shown as-is on 711", c["warn"])
        self.assertEqual(c["converted"], "")
        self.assertIsNotNone(job)

    def test_a_target_curve_is_converted_when_a_converter_is_installed(self):
        from squigmatch import rigs
        self.load("source", P8)
        self.s.set_target_curve({"name": "JM-1 DF", "category": "standard"}, fake_download(Z1R_5128))
        flat = np.full(FREQ_GRID.size, 2.0)
        with mock.patch.object(rigs, "compensation_available", lambda: True), \
                mock.patch.object(rigs, "compensation_db", lambda a, b: flat):
            c = self.s.curves()
        self.assertEqual(c["converted"], "converted 5128\u2192711")
        self.assertTrue(c["fit_ok"])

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
