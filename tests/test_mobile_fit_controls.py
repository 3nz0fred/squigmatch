"""The Android Fit page's controls on the engine side (squigmatch_mobile/session.py): limits, level match,
rig compensation, target curves, the numbers and hints under the graph. No interface, no network."""
import os
import tempfile
import unittest
from unittest import mock

import numpy as np

from squigmatch import devices, library, measurements, optimizer, prefs, squig, target_curves
from squigmatch.dsp import FREQ_GRID
from squigmatch_mobile import session as sm
from tests import test_mobile as T


def curve_entry(name="Harman IE 2019v2", rig="711", category=target_curves.STANDARD):
    return {"name": name, "group": "", "category": category, "reviewer": "Squig", "rig": rig, "kind": "iem",
            "base_url": "https://sq.test/data/", "url": f"https://sq.test/data/{name} Target.txt",
            "label": f"{name}  ·  Squig | {rig}"}


def curve_measurement(c):
    return measurements.Measurement(spl=T.iem_like_curve(2), valid=np.ones(FREQ_GRID.size, bool),
                                    label=f"{c['name']} target", model=c["name"], reviewer=c["reviewer"], rig=c["rig"],
                                    variant="Default", short=c["name"], base_url=c["base_url"],
                                    file=f"{c['name']} Target.txt")


class FitControlTests(unittest.TestCase):
    def setUp(self):
        self.lib = library.Library(os.path.join(tempfile.mkdtemp(), "library.json"))
        self.s = sm.Session(squig.KIND_IEM, self.lib, devices.BUILTIN_DEVICES)
        self.s.index = T.INDEX
        patcher = mock.patch.object(squig, "download_measurement", T.fake_download)
        patcher.start()
        self.addCleanup(patcher.stop)

    def load(self, side, e, vi=0, every=False):
        ms, skipped = self.s.download(e, vi, every)
        return self.s.set_side(side, e, vi, every, ms, skipped)

    def pair(self):
        self.load("source", T.P8)
        self.load("target", T.MK4)

    # ---- limits
    def test_limits_are_clamped_to_the_pc_ranges_and_the_device(self):
        s = self.s
        s.set_limit("min", 5)
        s.set_limit("max", 99999)
        s.set_limit("boost", 99)
        s.set_limit("cut", -99)
        s.set_limit("q", 0.1)
        s.set_limit("rolloff", 100)
        s.set_limit("cap", -4)
        self.assertEqual(s.limits, {"min": 20, "max": 20000, "boost": 30.0, "cut": -30.0, "q": 1.0,
                                    "rolloff": 4000, "cap": 0.0})
        self.assertIsInstance(s.limits["min"], int)
        with self.assertRaises(ValueError):
            s.set_limit("nope", 1)
        s.device = next(d for d in devices.BUILTIN_DEVICES if d.max_bands == 10 and d.gain_max == 12)
        s.clamp_to_device()
        self.assertEqual((s.limits["boost"], s.limits["cut"]), (12.0, -12.0))

    def test_the_fit_uses_the_limits_and_max_out_overrides_them(self):
        s = self.s
        s.set_limit("min", 100)
        s.set_limit("max", 8000)
        s.set_limit("boost", 6)
        s.smoothing = False
        cfg = s.config()
        self.assertEqual((cfg.min_freq, cfg.max_freq, cfg.max_boost_db, cfg.smoothing), (100.0, 8000.0, 6.0, False))
        s.max_out = True
        cfg = s.config()
        self.assertEqual(cfg.max_boost_db, optimizer.MAX_OUT_GAIN_DB)
        eff = s.effective_limits()
        self.assertEqual((eff["boost"], eff["cut"], eff["rolloff"]), (30.0, -30.0, 20000))
        self.assertEqual(eff["max"], int(cfg.max_freq))     # what the fit really covers, whatever Max out's top is
        self.assertEqual(s.limits["boost"], 6.0)            # the stored limits are untouched

    def test_the_match_range_follows_the_limits(self):
        self.pair()
        self.s.set_limit("min", 200)
        self.s.set_limit("max", 4000)
        c = self.s.curves()
        self.assertEqual(c["range_hz"], (200.0, 4000.0))
        self.assertTrue(c["mask"].any() and FREQ_GRID[c["mask"]].min() >= 200 and FREQ_GRID[c["mask"]].max() <= 4000)
        self.assertIn("error_full_before", c)

    def test_agreement_off_sends_no_weights(self):
        self.load("source", T.HEXA[1], every=True)
        self.load("target", T.MK4)
        self.assertIsNotNone(self.s.prepare_fit()["weights"])
        self.s.agreement = False
        self.assertIsNone(self.s.prepare_fit()["weights"])

    # ---- level match and rig compensation
    def test_level_match_at_a_frequency(self):
        self.pair()
        a = self.s.curves()
        self.s.norm_mode, self.s.norm_hz = sm.NORM_FREQUENCY, 1000
        b = self.s.curves()
        self.assertAlmostEqual(float(np.mean(b["src"][(FREQ_GRID > 890) & (FREQ_GRID < 1120)])), 0.0, delta=0.2)
        self.assertFalse(np.allclose(a["src"], b["src"]))

    def test_rig_compensation_switch(self):
        self.load("source", T.P8)
        self.load("target", T.Z1R_5128)
        with mock.patch("squigmatch.rigs.compensation_available", return_value=True), \
                mock.patch("squigmatch.rigs.compensation_db", return_value=np.zeros_like(FREQ_GRID)):
            comp, warn, ok = self.s.rig_state()
            self.assertTrue(ok)
            self.assertIn("compensation applied", warn)
            self.s.rig_comp = False
            comp, warn, ok = self.s.rig_state()
            self.assertFalse(ok)
            self.assertIn("compensation is off", warn)

    # ---- the numbers under the graph
    def test_range_table_spread_and_notes(self):
        self.assertEqual(self.s.notes(self.s.curves()), [])
        self.load("source", T.HEXA[1], every=True)
        self.load("target", T.MK4)
        c = self.s.curves()
        rows = self.s.range_rows(c)
        self.assertEqual([r["name"] for r in rows][:2], ["Sub-bass", "Bass"])
        self.assertAlmostEqual(rows[0]["needed"], rows[0]["tgt"] - rows[0]["src"])
        spread = self.s.spread(c)
        self.assertEqual(set(spread), {"source"})            # only the stacked side has a band
        lo, hi = spread["source"]
        self.assertTrue(np.all(hi >= lo - 1e-9))
        self.assertEqual(self.s.notes(c), ["Press Fit EQ to match the source to the target."])

    def test_notes_when_preferences_and_the_fit_disagree(self):
        self.pair()
        self.s.layer_prefs = False
        self.s.prefs = prefs.Preferences(bass_db=2.0)
        job = self.s.prepare_fit()
        self.assertTrue(self.s.apply_fit(job, self.s.run_fit(job)))
        self.assertEqual(self.s.notes(self.s.curves()), [])
        self.s.prefs = prefs.Preferences(bass_db=4.0)
        self.assertIn("Preferences changed since the fit", self.s.notes(self.s.curves())[0])
        self.s.layer_prefs = True
        self.assertIn("already includes preferences", self.s.notes(self.s.curves())[0])

    def test_fit_message_is_worded_like_the_pc_app(self):
        self.pair()
        job = self.s.prepare_fit()
        res = self.s.run_fit(job)
        self.assertRegex(Session_msg(res), r"^Done: \d+ filters in [\d.]+ s \(\d+ evaluations\), weighted error")
        res.requested_bands = 60
        self.assertTrue(Session_msg(res).startswith("🧪 Placebo fit complete: kept"))

    # ---- target curves
    def test_a_target_curve_is_the_target_and_cannot_be_swapped(self):
        self.load("source", T.P8)
        c = curve_entry()
        self.s.set_target_curve(c, curve_measurement(c))
        self.assertEqual(self.s.curve_ref()["name"], "Harman IE 2019v2")
        self.assertEqual(set(self.s.curve_ref()), set(sm.CURVE_KEYS))
        self.assertIn("target curve by Squig", self.s.describe("target"))
        with self.assertRaisesRegex(sm.NotReady, "Not swapped"):
            self.s.swap()
        item = self.s.current_item("target")
        self.assertTrue(item.is_curve)
        self.assertTrue(self.s.toggle_list("target", library.FAVOURITES))      # a curve can be starred
        with self.assertRaisesRegex(sm.NotReady, "favourite"):
            self.s.toggle_list("target", library.OWNED)                         # but isn't one of My IEMs
        self.load("target", T.MK4)                                              # an IEM as target drops the curve
        self.assertIsNone(self.s.curve_ref())

    def test_clean_curve_ref_refuses_damage(self):
        self.assertIsNone(sm.clean_curve_ref(None))
        self.assertIsNone(sm.clean_curve_ref({"name": ""}))
        self.assertIsNone(sm.clean_curve_ref({"name": "x", "rig": 5}))
        self.assertEqual(sm.clean_curve_ref({"name": "x"})["rig"], "")

    def test_preference_ranges_match_the_pc_app(self):
        self.assertEqual((sm.clamp_pref("tilt", 9), sm.clamp_pref("tilt", -9)), (3.0, -3.0))
        self.assertEqual((sm.clamp_pref("eargain", 20), sm.clamp_pref("eargain", -20)), (8.0, -8.0))
        self.assertEqual(sm.clamp_pref("bass", 13), 12.0)


def Session_msg(res):
    return sm.Session.fit_message(res)


if __name__ == "__main__":
    unittest.main()
