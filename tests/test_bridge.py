"""The engine bridge the native Android app calls (squigmatch_mobile/bridge.py, contract android/ENGINE_API.md).

bridge.start() sets SQUIGMATCH_HOME before the engine is imported, which is impossible once other tests in the
same process have imported it, so the real tests (BridgeTests) run in a fresh interpreter started by
BridgeInSubprocess."""
import json
import os
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
CHILD = "SQUIGMATCH_BRIDGE_TEST_CHILD"


class BridgeInSubprocess(unittest.TestCase):
    def test_bridge_in_a_fresh_interpreter(self):
        env = {**os.environ, CHILD: "1", "PYTHONIOENCODING": "utf-8"}
        r = subprocess.run([sys.executable, "-m", "unittest", "-v", "tests.test_bridge.BridgeTests"], cwd=ROOT,
                           capture_output=True, text=True, timeout=600, env=env, encoding="utf-8", errors="replace")
        self.assertEqual(r.returncode, 0, r.stdout[-3000:] + r.stderr[-4000:])


@unittest.skipUnless(os.environ.get(CHILD), "runs in a subprocess (see BridgeInSubprocess)")
class BridgeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.home = tempfile.mkdtemp(prefix="sm-bridge-")
        from squigmatch_mobile import bridge
        from tests import test_mobile as T
        cls.bridge, cls.T = bridge, T
        bridge.start(cls.home)
        from squigmatch import squig
        squig.build_index = lambda force=False, progress=None, max_workers=16, kind="iem": (
            (progress("indexing…") if progress else None) or (T.INDEX if kind == "iem" else []))
        squig.download_measurement = T.fake_download

    def setUp(self):
        b = self.bridge
        b.load_index("iem")
        k = b._kind("iem")
        for side in ("source", "target"):  # a clean slate for each test
            k.session.sides[side] = type(k.session.sides[side])()
        k.session.filters, k.session.result = [], None
        for name in ("favourites", "owned"):
            for it in list(k.session.library.get("iem", name)):
                k.session.library.remove("iem", name, it)
        b.set_settings("iem", json.dumps({"n_bands": 10, "max_out": False, "layer_prefs": True, "use_shelves": True,
                                          "device": json.loads(b.state("iem"))["devices"][0],
                                          "prefs": {"tilt": 0, "bass": 0, "treble": 0, "eargain": 0}}))

    def hit(self, text, n=0):
        return json.loads(self.bridge.search("iem", text))[n]

    def load_pair(self, tv=0):
        self.bridge.load("iem", "source", self.hit("performer")["id"])
        return json.loads(self.bridge.load("iem", "target", self.hit("monarch")["id"], tv))

    def test_start_is_idempotent_and_home_is_used(self):
        ctx = self.bridge._ctx
        self.bridge.start("/somewhere/else")
        self.assertIs(self.bridge._ctx, ctx)
        self.assertEqual(os.environ["SQUIGMATCH_HOME"], self.home)

    def test_load_index_and_search(self):
        self.assertEqual(json.loads(self.bridge.load_index("iem")), {"count": len(self.T.INDEX)})
        self.assertEqual(self.bridge.progress("iem"), f"{len(self.T.INDEX):,} IEMs ready.")
        self.assertEqual(self.bridge.search("iem", "p"), "[]")
        h = self.hit("monarch")
        self.assertEqual(h["model"], "ThieAudio Monarch MkIV")
        self.assertEqual(h["variants"], ["mode: standard", "mode: rumble"])
        self.assertEqual(h["id"], self.T.INDEX.index(self.T.MK4))
        self.assertEqual({"id", "label", "model", "brand", "reviewer", "rig", "variants"}, set(h))
        self.assertLessEqual(len(json.loads(self.bridge.search("iem", "truthear"))), 40)

    def test_state_before_and_after_loading(self):
        st = json.loads(self.bridge.state("iem"))
        self.assertFalse(st["sides"]["source"]["loaded"])
        self.assertEqual(st["sides"]["source"]["describe"], "No source IEM yet")
        self.assertIsNone(st["curves"]["src"])
        self.assertEqual(st["curves"]["filters"], [])
        self.assertEqual(st["noun_plural"], "IEMs")
        self.assertEqual(st["presets"][0], 5)
        self.assertEqual({f["key"] for f in st["formats"]}, {"wavelet", "wavelet-clone", "apo", "device"})
        st = self.load_pair()
        self.assertTrue(st["sides"]["source"]["loaded"] and st["sides"]["target"]["loaded"])
        self.assertEqual(st["sides"]["target"]["variants"], ["mode: standard", "mode: rumble"])
        self.assertEqual(st["sides"]["source"]["rig"], "711")
        c = st["curves"]
        self.assertEqual(len(c["freqs"]), 256)
        self.assertEqual((c["freqs"][0], c["freqs"][-1]), (20.0, 20000.0))
        for key in ("src", "tgt", "tgt_raw", "post", "err"):
            self.assertEqual(len(c[key]), 256, key)
        self.assertIsNone(c["eq"])  # nothing fitted yet
        self.assertIsNotNone(c["error_before"])
        self.assertIsNone(c["error_after"])
        self.assertTrue(c["fit_ok"])
        self.assertIn("Error up to 8 kHz", st["summary"])

    def test_nan_becomes_null_and_numbers_are_rounded(self):
        import numpy as np
        b = self.bridge
        arr = np.full(b._ctx["dsp"].FREQ_GRID.size, 1.23456789)
        arr[:5] = np.nan
        out = b._resample(arr)
        self.assertIsNone(out[0])
        self.assertEqual(out[-1], 1.235)
        self.assertIsNone(b._resample(None))

    def test_settings_show_up_in_state(self):
        dev = json.loads(self.bridge.state("iem"))["devices"][1]
        st = json.loads(self.bridge.set_settings("iem", json.dumps(
            {"n_bands": 20, "max_out": True, "use_shelves": False, "layer_prefs": False, "device": dev,
             "prefs": {"bass": 3.5, "tilt": 0.2}})))
        s = st["settings"]
        self.assertEqual((s["n_bands"], s["max_out"], s["use_shelves"], s["layer_prefs"], s["device"]),
                         (20, True, False, False, dev))
        self.assertEqual(s["prefs"], {"tilt": 0.2, "bass": 3.5, "treble": 0.0, "eargain": 0.0})
        self.assertIn("Placebo", json.loads(self.bridge.set_settings("iem", '{"n_bands": 31}'))["placebo"])
        self.assertEqual(json.loads(self.bridge.set_settings("iem", '{"n_bands": 999}'))["settings"]["n_bands"], 100)
        with self.assertRaisesRegex(ValueError, "unknown device"):
            self.bridge.set_settings("iem", '{"device": "nope"}')

    def test_fit_exports_and_filter_roles(self):
        self.load_pair(1)
        self.bridge.set_settings("iem", json.dumps({"n_bands": 6, "prefs": {"bass": 3.0}}))
        res = json.loads(self.bridge.fit("iem"))
        self.assertTrue(res["ok"], res["message"])
        self.assertTrue(res["message"].startswith("Done"))
        c = res["state"]["curves"]
        roles = [f["role"] for f in c["filters"]]
        self.assertEqual(roles.count("preference"), 1)
        self.assertEqual(roles[0], "fitted")
        self.assertEqual(roles[-1], "preference")
        self.assertEqual(len(c["eq"]), 256)
        self.assertLess(c["error_after"], c["error_before"])
        self.assertIn("Preamp", res["state"]["filter_lines"])
        self.assertEqual(res["state"]["problems"], [])
        fp = json.loads(self.bridge.fit_progress("iem"))
        self.assertEqual(set(fp), {"running", "bands", "total", "rmse", "elapsed", "stage"})
        self.assertFalse(fp["running"])
        self.assertGreater(fp["bands"], 0)
        for fmt in res["state"]["formats"]:
            out = json.loads(self.bridge.export("iem", fmt["key"]))
            self.assertTrue(out["name"].endswith(".txt"), fmt)
            self.assertTrue(out["text"].strip(), fmt)
        with self.assertRaises(ValueError):
            self.bridge.export("iem", "bogus")

    def test_stop_during_a_fit_keeps_the_best(self):
        self.load_pair()
        self.bridge.set_settings("iem", json.dumps({"n_bands": 60}))
        out = {}
        t = threading.Thread(target=lambda: out.update(json.loads(self.bridge.fit("iem"))))
        t.start()
        deadline = time.time() + 60
        while time.time() < deadline and not json.loads(self.bridge.fit_progress("iem"))["running"]:
            time.sleep(0.01)
        self.assertEqual(json.loads(self.bridge.fit_progress("iem"))["total"], 60)
        self.bridge.stop("iem")
        t.join(120)
        self.assertFalse(t.is_alive())
        self.assertTrue(out["ok"], out.get("message"))
        self.assertIn("filters", out["message"])

    def test_not_ready_and_discarded_fits_do_not_raise(self):
        res = json.loads(self.bridge.fit("iem"))
        self.assertFalse(res["ok"])
        self.assertEqual(res["message"], "Load a source and a target IEM first.")
        self.assertFalse(res["state"]["sides"]["source"]["loaded"])
        self.load_pair()
        Session = self.bridge._ctx["sm"].Session
        real = Session.run_fit

        def change_pair_while_fitting(job, progress=None, should_stop=None):
            r = real(job, progress, should_stop)
            self.bridge.load("iem", "target", self.hit("monarch")["id"], 1)
            return r
        with mock.patch.object(Session, "run_fit", staticmethod(change_pair_while_fitting)):
            res = json.loads(self.bridge.fit("iem"))
        self.assertFalse(res["ok"])
        self.assertIn("discarded", res["message"])

    def test_lists_saved_and_load_saved(self):
        self.load_pair(1)
        st = json.loads(self.bridge.toggle_list("iem", "target", "favourites"))
        self.assertTrue(st["sides"]["target"]["favourite"])
        st = json.loads(self.bridge.toggle_list("iem", "source", "owned"))
        self.assertTrue(st["sides"]["source"]["mine"])
        self.assertEqual([(s["id"], s["list"]) for s in st["saved"]], [(0, "owned"), (1, "favourites")])
        self.assertIn("Performer 8s", st["saved"][0]["label"])
        st = json.loads(self.bridge.load_saved("iem", "source", 1))  # the favourite Monarch, rumble variant
        self.assertEqual(st["sides"]["source"]["describe"], "ThieAudio Monarch MkIV [mode: rumble] by Rev (711)")
        self.assertEqual(st["sides"]["source"]["variant"], 1)
        with self.assertRaisesRegex(ValueError, "no saved item"):
            self.bridge.load_saved("iem", "source", 9)
        st = json.loads(self.bridge.toggle_list("iem", "target", "favourites"))
        self.assertFalse(st["sides"]["target"]["favourite"])
        with self.assertRaises(ValueError):
            self.bridge.toggle_list("iem", "target", "nonsense")

    def test_swap_and_every_reviewer(self):
        st = self.load_pair()
        before = (st["sides"]["source"]["describe"], st["sides"]["target"]["describe"])
        st = json.loads(self.bridge.swap("iem"))
        self.assertEqual((st["sides"]["target"]["describe"], st["sides"]["source"]["describe"]), before)
        hexa = self.hit("hexa")
        st = json.loads(self.bridge.load("iem", "source", hexa["id"], 0, True))
        self.assertTrue(st["sides"]["source"]["every"])
        self.assertEqual(st["sides"]["source"]["reviewers"], 4)  # one reviewer's files are unavailable
        self.assertIn("median of 4 reviewers", st["sides"]["source"]["describe"])

    def test_headphone_kind_is_separate(self):
        st = json.loads(self.bridge.state("headphone"))
        self.assertEqual((st["kind"], st["noun"], st["index_count"]), ("headphone", "headphone", 0))
        with self.assertRaises(ValueError):
            self.bridge.state("speaker")


if __name__ == "__main__":
    unittest.main()
