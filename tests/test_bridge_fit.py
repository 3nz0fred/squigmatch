"""The Fit page's bridge calls (settings, target curves, the extra curve data). Like tests/test_bridge.py, the real
tests run in a fresh interpreter: bridge.start() sets SQUIGMATCH_HOME before the engine is imported."""
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CHILD = "SQUIGMATCH_BRIDGE_FIT_TEST_CHILD"


class BridgeFitInSubprocess(unittest.TestCase):
    def test_bridge_fit_in_a_fresh_interpreter(self):
        env = {**os.environ, CHILD: "1", "PYTHONIOENCODING": "utf-8"}
        r = subprocess.run([sys.executable, "-m", "unittest", "-v", "tests.test_bridge_fit.BridgeFitTests"], cwd=ROOT,
                           capture_output=True, text=True, timeout=600, env=env, encoding="utf-8", errors="replace")
        self.assertEqual(r.returncode, 0, r.stdout[-3000:] + r.stderr[-4000:])


@unittest.skipUnless(os.environ.get(CHILD), "runs in a subprocess (see BridgeFitInSubprocess)")
class BridgeFitTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.home = tempfile.mkdtemp(prefix="sm-bridge-fit-")
        from squigmatch_mobile import bridge
        from tests import test_mobile as T
        from tests import test_mobile_fit_controls as F
        cls.bridge, cls.T, cls.F = bridge, T, F
        bridge.start(cls.home)
        from squigmatch import squig, target_curves
        squig.build_index = lambda force=False, progress=None, max_workers=16, kind="iem": T.INDEX if kind == "iem" else []
        squig.download_measurement = T.fake_download
        cls.curves = [F.curve_entry("Super 22", category=target_curves.REVIEWER),
                      F.curve_entry("Harman IE 2019v2"), F.curve_entry("Diffuse field")]
        target_curves.build_index = lambda kind="iem", force_refresh=False, progress=None, **kw: list(cls.curves)
        target_curves.download_curve = lambda c, use_cache=True: F.curve_measurement(c)

    def setUp(self):
        b = self.bridge
        b.load_index("iem")
        k = b._kind("iem")
        for side in ("source", "target"):
            k.session.sides[side] = type(k.session.sides[side])()
        k.session.filters, k.session.result, k.session.target_curve = [], None, None
        for name in ("favourites", "owned"):
            for it in list(k.session.library.get("iem", name)):
                k.session.library.remove("iem", name, it)
        b.set_settings("iem", json.dumps({
            "n_bands": 10, "max_out": False, "layer_prefs": True, "use_shelves": True, "smoothing": True,
            "agreement": True, "rig_comp": True, "norm_mode": "average", "norm_hz": 1000,
            "device": json.loads(b.state("iem"))["devices"][0],
            "limits": dict(self.T.sm.LIMIT_DEFAULTS), "prefs": {"tilt": 0, "bass": 0, "treble": 0, "eargain": 0}}))

    def settings(self, **kw):
        return json.loads(self.bridge.set_settings("iem", json.dumps(kw)))["settings"]

    def hit(self, text):
        return json.loads(self.bridge.search("iem", text))[0]

    def test_new_settings_round_trip_and_are_clamped(self):
        s = self.settings(smoothing=False, agreement=False, rig_comp=False, norm_mode="frequency", norm_hz=99999,
                          limits={"min": 5, "boost": 99, "q": 0.2, "max": 9000},
                          prefs={"tilt": 9, "eargain": -50, "bass": 2.5})
        self.assertEqual((s["smoothing"], s["agreement"], s["rig_comp"], s["norm_mode"], s["norm_hz"]),
                         (False, False, False, "frequency", 5000))
        self.assertEqual((s["limits"]["min"], s["limits"]["boost"], s["limits"]["q"], s["limits"]["max"]),
                         (20, 30.0, 1.0, 9000))
        self.assertEqual(s["prefs"], {"tilt": 3.0, "bass": 2.5, "treble": 0.0, "eargain": -8.0})
        self.assertEqual(s["limit_bounds"]["max"], [2000, 20000])
        self.assertEqual(s["effective_limits"]["max"], 9000)
        self.assertEqual(s["target_curve"], None)

    def test_bad_values_are_refused(self):
        for bad in ({"limits": {"min": "x"}}, {"limits": {"nope": 1}}, {"norm_mode": "sideways"},
                    {"n_bands": True}, {"prefs": {"bass": float("nan")}}):
            with self.assertRaises(ValueError, msg=bad):
                self.bridge.set_settings("iem", json.dumps(bad))

    def test_max_out_shows_the_effective_limits(self):
        s = self.settings(max_out=True)
        eff = s["effective_limits"]
        self.assertEqual((eff["boost"], eff["cut"], eff["min"]), (30.0, -30.0, 20))
        self.assertEqual(s["limits"]["boost"], 12.0)        # the user's own values are kept for later

    def test_curves_carry_ranges_errors_notes_and_history(self):
        self.bridge.load("iem", "source", self.hit("hexa")["id"], 0, True)
        st = json.loads(self.bridge.load("iem", "target", self.hit("monarch")["id"]))
        c = st["curves"]
        self.assertEqual(len(c["ranges"]), 7)
        self.assertIsNotNone(c["ranges"][0]["err"])
        self.assertEqual(c["range_hz"], [20.0, 16000.0])
        self.assertEqual(set(c["spread"]), {"source"})
        self.assertEqual(len(c["spread"]["source"]["lo"]), 256)
        self.assertIsNotNone(c["error_full_before"])
        self.assertIsNone(c["error_full_after"])
        self.assertEqual(c["notes"], ["Press Fit EQ to match the source to the target."])
        self.assertEqual(c["history"], [])
        res = json.loads(self.bridge.fit("iem"))
        c = res["state"]["curves"]
        self.assertTrue(res["ok"])
        self.assertIsNotNone(c["error_full_after"])
        self.assertGreater(len(c["history"]), 2)
        self.assertEqual(c["notes"], [])
        self.assertIn("weighted error", res["message"])

    def test_target_curves_list_starred_and_standard_first(self):
        listed = json.loads(self.bridge.target_curves("iem"))
        self.assertEqual([r["name"] for r in listed], ["Harman IE 2019v2", "Diffuse field", "Super 22"])
        self.assertTrue(all(not r["starred"] for r in listed))
        self.bridge.load("iem", "source", self.hit("performer")["id"])
        st = json.loads(self.bridge.load_curve("iem", listed[2]["id"]))
        self.assertEqual(st["settings"]["target_curve"]["name"], "Super 22")
        self.assertIn("target curve", st["sides"]["target"]["describe"])
        st = json.loads(self.bridge.toggle_list("iem", "target", "favourites"))
        self.assertTrue(st["sides"]["target"]["favourite"])
        again = json.loads(self.bridge.target_curves("iem"))
        self.assertEqual([r["name"] for r in again][0], "Super 22")           # starred first now
        self.assertTrue(again[0]["starred"])
        with self.assertRaisesRegex(Exception, "swapped"):
            self.bridge.swap("iem")
        with self.assertRaises(ValueError):
            self.bridge.load_curve("iem", 999)

    def test_a_saved_curve_loads_from_favourites_and_from_a_profile_reference(self):
        json.loads(self.bridge.target_curves("iem"))
        self.bridge.load("iem", "source", self.hit("performer")["id"])
        ref = {"name": "Harman IE 2019v2", "reviewer": "Squig", "rig": "711", "base_url": "https://sq.test/data/",
               "url": ""}
        st = json.loads(self.bridge.load_curve_ref("iem", json.dumps(ref)))
        self.assertEqual(st["settings"]["target_curve"]["name"], "Harman IE 2019v2")
        self.bridge.toggle_list("iem", "target", "favourites")
        self.bridge.load("iem", "target", self.hit("monarch")["id"])
        self.assertIsNone(json.loads(self.bridge.state("iem"))["settings"]["target_curve"])
        saved = json.loads(self.bridge.state("iem"))["saved"]
        curve_item = next(i for i in saved if i["label"].startswith("◎"))
        with self.assertRaisesRegex(ValueError, "only be the target"):
            self.bridge.load_saved("iem", "source", curve_item["id"])
        st = json.loads(self.bridge.load_saved("iem", "target", curve_item["id"]))
        self.assertEqual(st["settings"]["target_curve"]["name"], "Harman IE 2019v2")
        with self.assertRaisesRegex(ValueError, "damaged"):
            self.bridge.load_curve_ref("iem", json.dumps({"name": ""}))


if __name__ == "__main__":
    unittest.main()
