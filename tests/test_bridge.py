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
from types import SimpleNamespace
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
CHILD = "SQUIGMATCH_BRIDGE_TEST_CHILD"


class BridgeInSubprocess(unittest.TestCase):
    def test_bridge_in_a_fresh_interpreter(self):
        env = {**os.environ, CHILD: "1", "PYTHONIOENCODING": "utf-8"}
        r = subprocess.run([sys.executable, "-m", "unittest", "-v", "tests.test_bridge.BridgeTests", "tests.test_bridge.BridgeDeviceTests"], cwd=ROOT,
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
        from squigmatch import online_presets as op
        from tests import test_online_presets as TO
        op.download_opra_lines = lambda: list(TO.OPRA_LINES)  # no network in the child
        op.download_autoeq_index_text = lambda: TO.AUTOEQ_MD
        op.download_text = lambda url: TO.EQ_FILE

    def setUp(self):
        b = self.bridge
        b.load_index("iem")
        k = b._kind("iem")
        b.cmp_clear(False)
        k.curve_index = []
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

    def test_band_colours_share_the_pc_apps_file(self):
        from squigmatch import band_colours as bc
        b, path = self.bridge, bc.state_path()
        path.unlink(missing_ok=True)
        got = json.loads(b.band_colours_get())
        self.assertEqual((got["scheme"], got["names"]), ("Sunrise", [*bc.BUILTIN_SCHEMES, "Custom"]))
        self.assertEqual(got["stops"]["Ocean"], list(bc.BUILTIN_SCHEMES["Ocean"]))
        self.assertEqual(got["editing"], bc.stops_for_editing(bc.load_state()))

        qt = bc.load_state()                                  # a file the PC app wrote
        bc.save_scheme(qt, "Qt pair", ["#112233", "#445566"])
        qt["custom"] = ["#000000", "#FFFFFF"]
        self.assertTrue(bc.save_state(qt))
        got = json.loads(b.band_colours_get())
        self.assertEqual((got["scheme"], got["stops"]["Qt pair"], got["stops"]["Custom"]),
                         ("Qt pair", ["#112233", "#445566"], ["#000000", "#FFFFFF"]))

        got = json.loads(b.band_colours_save("  Mine  ", json.dumps(["#abcdef", "#123456", "#654321"])))
        self.assertEqual((got["scheme"], got["stops"]["Mine"]), ("Mine", ["#ABCDEF", "#123456", "#654321"]))
        self.assertEqual(json.loads(b.band_colours_choose("Ocean"))["scheme"], "Ocean")
        qt = bc.load_state()                                  # and the PC app reads what was written
        self.assertEqual((qt["scheme"], list(qt["saved"]), qt["custom"]),
                         ("Ocean", ["Qt pair", "Mine"], ["#000000", "#FFFFFF"]))

        before = path.read_bytes()
        for bad in (["#123456"], ["red", "#123456"], ["#123456"] * 6, "#123456", [1, 2]):
            with self.assertRaises(ValueError, msg=bad):
                b.band_colours_save("Bad", json.dumps(bad))
        for name in ("", "Ocean", "custom"):
            with self.assertRaises(ValueError, msg=name):
                b.band_colours_save(name, json.dumps(["#111111", "#222222"]))
        with self.assertRaises(ValueError):
            b.band_colours_choose("Nothing of the sort")
        with self.assertRaises(ValueError):
            b.band_colours_delete("Ocean")
        self.assertEqual(path.read_bytes(), before)

        b.band_colours_choose("Mine")
        got = json.loads(b.band_colours_delete("Mine"))       # the one in use: back to the default
        self.assertEqual(got["scheme"], "Sunrise")
        self.assertNotIn("Mine", got["names"])
        self.assertEqual(json.loads(b.band_colours_delete("Mine"))["scheme"], "Sunrise")   # gone already: no error

    def test_band_colours_preview_is_the_engines_ramp(self):
        from squigmatch import band_colours as bc
        stops = ["#1D4ED8", "#6EE7B7"]
        for light in (False, True):
            got = json.loads(self.bridge.band_colours_preview(json.dumps(stops), 4, light))["colours"]
            self.assertEqual(got, bc.gradient_colours(stops, 4, light))
        self.assertEqual(json.loads(self.bridge.band_colours_preview(json.dumps(stops), 0, False)), {"colours": []})
        self.assertEqual(len(json.loads(self.bridge.band_colours_preview(json.dumps(stops), 10_000, False))["colours"]), 100)
        with self.assertRaises(ValueError):
            self.bridge.band_colours_preview('["nope"]', 3, False)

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
                         (s["band_cap"], True, False, False, dev))      # a 10-band device: 20 asked, 10 shown
        self.assertEqual((s["n_bands"], s["wish"]["n_bands"]), (10, 20))
        self.bridge.set_settings("iem", json.dumps({"device": json.loads(self.bridge.state("iem"))["devices"][0]}))
        self.assertEqual(s["prefs"], {"tilt": 0.2, "bass": 3.5, "treble": 0.0, "eargain": 0.0})
        self.assertIn("Placebo", json.loads(self.bridge.set_settings("iem", '{"n_bands": 31}'))["placebo"])
        self.assertEqual(json.loads(self.bridge.set_settings("iem", '{"n_bands": 999}'))["settings"]["n_bands"], 100)
        before = json.loads(self.bridge.state("iem"))["settings"]["device"]
        s = json.loads(self.bridge.set_settings("iem", '{"device": "nope", "n_bands": 12}'))["settings"]
        self.assertEqual((s["device"], s["n_bands"]), (before, 12))      # an unknown device keeps the current one, no error

    def test_edit_fit_rows(self):
        self.load_pair(1)
        b = self.bridge
        b.set_settings("iem", json.dumps({"n_bands": 4, "prefs": {"bass": 3.0}}))
        before = json.loads(b.fit("iem"))["state"]["curves"]
        rev = before["fit_revision"]
        for field, val in [("type", "LP"), ("fc", "9"), ("q", "0"), ("gain", "nan"), ("gain", "31")]:
            with self.assertRaisesRegex(ValueError, "Edit ignored"):
                b.fit_edit("iem", 0, field, val, rev)
        with self.assertRaisesRegex(ValueError, "only fitted"):
            b.fit_edit("iem", len(before["filters"]) - 1, "q", "1", rev)
        k = b._kind("iem")
        k.fit_info["running"] = True
        try:
            with self.assertRaisesRegex(ValueError, "wait"):
                b.fit_edit("iem", 0, "gain", "20", rev)
        finally:
            k.fit_info["running"] = False
        after = json.loads(b.fit_edit("iem", 0, "gain", "20", rev))["curves"]
        self.assertNotEqual(before["eq"], after["eq"])
        self.assertNotEqual(before["preamp"], after["preamp"])
        self.assertIn("20.00", b.export("iem", "apo"))
        with self.assertRaisesRegex(ValueError, "changed"):
            b.fit_edit("iem", 0, "gain", "0", rev)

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
        self.assertEqual(set(fp), {"running", "bands", "total", "rmse", "elapsed", "stage", "eq", "history"})
        self.assertEqual(len(fp["eq"]), 256)
        self.assertEqual([h[0] for h in fp["history"]], [h[0] for h in res["state"]["curves"]["history"]])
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

    def test_after_resume_leaves_active_leases_alone(self):
        from squigmatch.hwpeq import bt_windows
        pool = bt_windows._Pool(idle_s=3600)
        self.addCleanup(pool.close_all)
        idle, busy = mock.Mock(closed=False), mock.Mock(closed=False)
        pool.acquire("idle", lambda: idle).close()
        lease = pool.acquire("busy", lambda: busy)
        player = mock.Mock(is_playing=True)
        with mock.patch.object(bt_windows, "POOL", pool), mock.patch.object(self.bridge, "_ab_player", player):
            result = json.loads(self.bridge.after_resume())
        self.assertEqual(result, {"audio_stopped": True, "devices_skipped": 1})
        player.stop.assert_called_once()
        idle.close.assert_called_once()
        busy.close.assert_not_called()
        lease.close()

    def test_toggle_row_keeps_loaded_measurements(self):
        self.load_pair(1)
        b = self.bridge
        key = {"id": self.hit("monarch")["id"], "variant": 1}
        before = json.loads(b.state("iem"))["sides"]
        self.assertTrue(json.loads(b.list_toggle_entry("iem", json.dumps(key), "favourites"))["in_list"])
        with self.assertRaisesRegex(ValueError, "saved list changed"):
            b.list_toggle_entry("iem", {"id": -1, "label": "stale"}, "owned")
        b.list_toggle_entry("iem", {"id": -1}, "owned")
        sides = json.loads(b.state("iem"))["sides"]
        self.assertTrue(sides["target"]["mine"] and sides["target"]["favourite"])
        self.assertEqual([v["describe"] for v in before.values()], [v["describe"] for v in sides.values()])
        self.assertFalse(json.loads(b.list_toggle_entry("iem", dict(key, variant=0, whole=True), "owned"))["in_list"])
        self.assertFalse(json.loads(b.list_toggle_entry("iem", {"id": -1}, "favourites"))["in_list"])
        self.assertEqual(json.loads(b.state("iem"))["saved"], [])
        with self.assertRaises(ValueError):
            b.list_toggle_entry("iem", key, "bad")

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
        # Compare takes a saved item too, by the same negative id as load(): -(saved id + 1)
        self.bridge.cmp_clear(False)
        cs = json.loads(self.bridge.cmp_add("iem", json.dumps({"id": -2}), 1))
        self.assertEqual(cs["count"], 1)
        self.assertIn("Monarch", cs["curves"][0]["label"])
        self.bridge.cmp_clear(False)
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

    def test_local_file_stack_and_remove(self):
        b = self.bridge
        text = "* REW\n" + "\n".join(f"{f:.2f}, {90 + 3 * (i % 5)}, 0" for i, f in enumerate(
            b._ctx["np"].geomspace(20, 20000, 50)))
        st = json.loads(b.load_local("iem", "source", "Left ear.txt", "﻿" + text))
        s = st["sides"]["source"]
        self.assertEqual((s["loaded"], s["describe"], s["variants"], s["stack"][0]["local"]),
                         (True, "Left ear by Local file (unknown)", [], True))
        with self.assertRaises(ValueError):           # the same file again is not added twice
            b.load_local("iem", "source", "Left ear.txt", text, "stack")
        st = json.loads(b.stack_add("iem", "source", self.hit("performer")["id"]))
        self.assertEqual([m["name"] for m in st["sides"]["source"]["stack"]], ["Left ear", "Kiwi Ears Performer 8s"])
        self.assertIn("median of 2 measurements", st["sides"]["source"]["describe"])
        self.assertEqual(st["sides"]["source"]["rig"], "711")   # the file takes the rig of the others
        st = json.loads(b.stack_remove("iem", "source", 0))
        self.assertEqual([m["name"] for m in st["sides"]["source"]["stack"]], ["Kiwi Ears Performer 8s"])
        with self.assertRaises(ValueError):
            b.load_local("iem", "source", "bad.txt", "just words")
        with self.assertRaises(ValueError):
            b.load_local("iem", "source", "x.txt", text, "merge")
        st = json.loads(b.stack_clear("iem", "source"))
        self.assertFalse(st["sides"]["source"]["loaded"])
        self.assertEqual(st["sides"]["source"]["stack"], [])

    def test_stack_all_and_add_a_variant(self):
        b = self.bridge
        with self.assertRaises(ValueError):           # nothing loaded yet
            b.stack_all("iem", "source")
        monarch = self.hit("monarch")
        b.stack_add("iem", "target", monarch["id"], 0)
        st = json.loads(b.stack_add("iem", "target", monarch["id"], 1))
        self.assertEqual([m["variant"] for m in st["sides"]["target"]["stack"]], ["mode: standard", "mode: rumble"])
        b.load("iem", "source", self.hit("hexa")["id"])
        st = json.loads(b.stack_all("iem", "source"))
        self.assertEqual((st["sides"]["source"]["every"], len(st["sides"]["source"]["stack"])), (True, 4))
        with self.assertRaises(ValueError):
            b.stack_remove("iem", "source", 9)

    def test_browse_filters_and_picks_through_the_bridge(self):
        b = self.bridge
        out = json.loads(b.browse("iem", json.dumps({"brand": "ThieAudio"})))
        self.assertEqual((out["total"], out["matched"], out["rows"][0]["variant_label"]), (len(self.T.INDEX), 1, "2 variants"))
        row = out["rows"][0]
        st = json.loads(b.load("iem", "target", row["id"], row["variant"]))   # what picking a row does
        self.assertTrue(st["sides"]["target"]["loaded"])
        self.assertEqual(json.loads(b.browse_brands("iem", "all"))[:2], ["Kiwi Ears", "Sony"])
        self.assertEqual(json.loads(b.browse("iem", json.dumps({"scope": "owned"})))["rows"], [])
        self.assertEqual(json.loads(b.browse("iem", "{\"rig\": \"5128\"}"))["matched"], 1)

    def test_browse_pages_keep_sorted_ids(self):
        def page(**options):
            return json.loads(self.bridge.browse("iem", json.dumps(dict(sort="brand", desc=True, **options))))
        full = page()
        self.assertGreater(full["matched"], 2)
        for start in range(0, full["matched"] + 2, 2):
            result = page(limit=2, offset=start)
            self.assertEqual(result, {**full, "rows": full["rows"][start:start + 2]})
        self.assertEqual(page(offset=-1), full)

    def test_manual_eq_from_text(self):
        text = "Preamp: -5.8 dB\r\nFilter 1: ON LS Fc 105 Hz Gain 4.1 dB Q 0.70\r\nFilter 2: OFF PK Fc 2795 Hz Gain -2.3 dB Q 1.4\r\nFilter 3: ON LP Fc 9000 Hz Gain 0 dB Q 0.7\r\n"
        out = json.loads(self.bridge.eq_from_text(text))
        self.assertEqual(set(out), {"preamp", "bands", "warnings"})
        self.assertAlmostEqual(out["preamp"], -5.8)
        self.assertEqual(out["bands"], [
            {"type": "LSC", "fc": 105.0, "gain": 4.1, "q": 0.7, "enabled": True},
            {"type": "PK", "fc": 2795.0, "gain": -2.3, "q": 1.4, "enabled": False}])
        self.assertEqual(len(out["warnings"]), 1)
        self.assertIn("'LP'", out["warnings"][0])
        empty = json.loads(self.bridge.eq_from_text(""))
        self.assertEqual((empty["bands"], empty["preamp"]), ([], 0.0))
        self.assertTrue(empty["warnings"])

    def test_manual_eq_export_formats(self):
        eq = {"preamp": -4.0, "bands": [
            {"type": "PK", "fc": 1000.0, "gain": 3.0, "q": 1.5, "enabled": True},
            {"type": "HSC", "fc": 8000.0, "gain": -2.0, "q": 0.7, "enabled": False}]}
        apo = json.loads(self.bridge.eq_export(json.dumps(eq), "apo"))
        self.assertEqual(apo["name"], "Manual EQ.txt")
        self.assertIn("Preamp: -4.00 dB", apo["text"])
        self.assertIn("Filter 2: OFF HSC Fc 8000 Hz Gain -2.00 dB Q 0.700", apo["text"])
        auto = json.loads(self.bridge.eq_export(eq, "autoeq"))
        self.assertEqual(auto["name"], "Manual EQ.txt")
        self.assertIn("Filter 1: ON PK Fc 1000 Hz Gain 3.00 dB Q 1.50", auto["text"])
        wav = json.loads(self.bridge.eq_export(json.dumps(eq), "wavelet"))
        self.assertEqual(wav["name"], "Manual EQ (Wavelet).txt")
        self.assertTrue(wav["text"].startswith("GraphicEQ: "))
        # the Wavelet export uses only the enabled band and matches the fitted-EQ exporter
        from squigmatch import export
        from squigmatch.dsp import PEQFilter
        self.assertEqual(wav["text"], export.wavelet_from_filters([PEQFilter("PK", 1000.0, 3.0, 1.5)]))
        with self.assertRaisesRegex(ValueError, "unknown format"):
            self.bridge.eq_export(json.dumps(eq), "csv")
        with self.assertRaises(ValueError):
            self.bridge.eq_export(json.dumps({"bands": [{"type": "LP", "fc": 1, "gain": 0, "q": 1}]}), "apo")

    def test_manual_eq_round_trip_through_text(self):
        text = "Preamp: -3.2 dB\nFilter 1: ON PK Fc 500 Hz Gain -1.5 dB Q 2.00\nFilter 2: OFF HSC Fc 9000 Hz Gain 2.0 dB Q 0.70\n"
        eq = json.loads(self.bridge.eq_from_text(text))
        eq.pop("warnings")
        out = json.loads(self.bridge.eq_export(json.dumps(eq), "apo"))
        again = json.loads(self.bridge.eq_from_text(out["text"]))
        self.assertEqual(again["warnings"], [])
        self.assertEqual(again["bands"], eq["bands"])
        self.assertAlmostEqual(again["preamp"], -3.2)

    def test_manual_eq_from_fit(self):
        self.assertEqual(json.loads(self.bridge.eq_from_fit("iem")), {"preamp": 0.0, "bands": [], "warnings": [], "filters": 0})
        self.load_pair(1)
        self.bridge.set_settings("iem", json.dumps({"n_bands": 6, "prefs": {"bass": 3.0}}))
        res = json.loads(self.bridge.fit("iem"))
        self.assertTrue(res["ok"], res["message"])
        eq = json.loads(self.bridge.eq_from_fit("iem"))
        c = res["state"]["curves"]
        self.assertEqual(set(eq), {"preamp", "bands", "warnings", "filters"})
        self.assertAlmostEqual(eq["preamp"], c["preamp"], places=2)
        self.assertEqual([(b["type"], round(b["fc"], 1)) for b in eq["bands"]],
                         [(f["type"], round(f["fc"], 1)) for f in c["filters"]])
        self.assertTrue(all(b["enabled"] for b in eq["bands"]))
        # the fit comes back as an editable EQ whose APO text reads back to the same bands
        text = json.loads(self.bridge.eq_export(json.dumps(eq), "apo"))["text"]
        back = json.loads(self.bridge.eq_from_text(text))
        self.assertEqual(back["warnings"], [])
        self.assertEqual([(b["type"], round(b["gain"], 2)) for b in back["bands"]],
                         [(b["type"], round(b["gain"], 2)) for b in eq["bands"]])

    def clear_presets(self):
        lib = self.bridge._library()
        for p in lib.list():
            lib.delete(p.id)

    def test_presets_crud_and_export_through_bridge(self):
        self.clear_presets()
        eq = {"preamp": -4.0, "bands": [
            {"type": "PK", "fc": 1000.0, "gain": 3.0, "q": 1.5, "enabled": True},
            {"type": "HSC", "fc": 8000.0, "gain": -2.0, "q": 0.7, "enabled": False}]}
        p = json.loads(self.bridge.presets_save("My EQ", json.dumps(eq), "headphone"))
        self.assertEqual((p["name"], p["kind"], p["source"]), ("My EQ", "headphone", "mine"))
        self.assertEqual(p["stats"], {"preamp": -4.0, "filters": 1, "fits": True, "source_label": "My Library"})
        pid = p["id"]
        self.assertEqual(json.loads(self.bridge.presets_rename(pid, "Renamed"))["name"], "Renamed")
        self.assertTrue(json.loads(self.bridge.presets_favourite(pid, True))["favourite"])
        self.assertEqual([x["id"] for x in json.loads(self.bridge.presets_list("favourites", ""))], [pid])
        self.assertEqual([x["id"] for x in json.loads(self.bridge.presets_list("all", "renamed"))], [pid])
        dup = json.loads(self.bridge.presets_duplicate(pid))
        self.assertEqual(dup["name"], "Renamed (copy)")
        apo = json.loads(self.bridge.presets_export(pid, "apo"))
        self.assertEqual(apo["name"], "Renamed.txt")
        self.assertIn("Filter 2: OFF HSC Fc 8000 Hz Gain -2.00 dB Q 0.700", apo["text"])
        wav = json.loads(self.bridge.presets_export(pid, "wavelet"))
        self.assertTrue(wav["text"].startswith("GraphicEQ: "))
        with self.assertRaisesRegex(ValueError, "unknown filter"):
            self.bridge.presets_list("mine", "")
        self.bridge.presets_delete(dup["id"])
        self.assertEqual([x["id"] for x in json.loads(self.bridge.presets_list("all", ""))], [pid])

    def test_presets_import_and_library_file_through_bridge(self):
        self.clear_presets()
        text = ("Preamp: -5.8 dB\nFilter 1: ON LS Fc 105 Hz Gain 4.1 dB Q 0.70\n"
                "Filter 2: ON LP Fc 9000 Hz Gain 0 dB Q 0.7\n")
        imp = json.loads(self.bridge.presets_import_text("Performer", text))
        self.assertEqual(imp["preset"]["name"], "Performer")
        self.assertEqual(len(imp["warnings"]), 1)
        with self.assertRaises(ValueError):
            self.bridge.presets_import_text("nothing", "hello")
        lib_file = json.loads(self.bridge.presets_export_all("all"))
        self.assertEqual(lib_file["name"], "SquigMatch presets.json")
        res = json.loads(self.bridge.presets_import_all(lib_file["text"]))
        self.assertEqual((res["added"], res["skipped"]), (0, 1))
        self.assertEqual(json.loads(self.bridge.presets_export_all("favourites"))["text"].count('"id"'), 0)

    def test_online_search_and_open_through_bridge(self):
        self.clear_presets()
        hits = json.loads(self.bridge.online_search("hd 650", "opra", None))
        self.assertEqual([h["label"] for h in hits], ["Sennheiser HD 650"])
        self.assertNotIn("eq", hits[0])
        # looking at a result does not touch My Library; opening it saves one copy
        seen = json.loads(self.bridge.online_preview(json.dumps(hits[0])))
        self.assertEqual((seen["source"], seen["name"]), ("opra", "Sennheiser HD 650"))
        self.assertEqual(seen["stats"]["source_label"], "OPRA · oratory1990")
        self.assertEqual(json.loads(self.bridge.presets_list("all", "")), [])
        opened = json.loads(self.bridge.online_open(json.dumps(hits[0])))
        self.assertEqual((opened["source"], opened["name"], opened["kind"]), ("opra", "Sennheiser HD 650", "headphone"))
        self.assertEqual(opened["stats"]["source_label"], "OPRA · oratory1990")
        again = json.loads(self.bridge.online_open(json.dumps(hits[0])))
        self.assertEqual(again["id"], opened["id"])
        self.assertEqual(len(json.loads(self.bridge.presets_list("all", ""))), 1)
        auto = json.loads(self.bridge.online_search("sundara", "autoeq", "headphone"))
        self.assertEqual(len(auto), 1)
        p = json.loads(self.bridge.online_open(json.dumps(auto[0])))
        self.assertEqual((p["source"], p["author"], p["eq"]["preamp"]), ("autoeq", "crinacle", -3.2))
        self.assertIsInstance(self.bridge.online_progress(), str)

    def test_headphone_kind_is_separate(self):
        st = json.loads(self.bridge.state("headphone"))
        self.assertEqual((st["kind"], st["noun"], st["index_count"]), ("headphone", "headphone", 0))
        with self.assertRaises(ValueError):
            self.bridge.state("speaker")

    # ---------------------------------------------------------------------------------------- Compare
    def cmp_add(self, text, variant=0, cap=None):
        return json.loads(self.bridge.cmp_add("iem", json.dumps({"id": self.hit(text)["id"]}), variant, cap))

    def with_channels(self):
        """download_measurement that also keeps a left and a right file (right 3 dB lower in the mids)."""
        import numpy as np
        from squigmatch.dsp import FREQ_GRID
        T = self.T

        def download(e, variant=None, use_cache=True):
            m = T.fake_download(e, variant, use_cache)
            right = m.spl - np.where((FREQ_GRID >= 300) & (FREQ_GRID <= 3000), 3.0, 0.0)
            m.channels_db, m.channel_names = [m.spl.copy(), right], ["L", "R"]
            return m
        return mock.patch.object(self.bridge._ctx["squig"], "download_measurement", download)

    def test_stack_and_variant(self):
        b = self.bridge
        self.cmp_add("performer")
        rows = self.cmp_add("monarch")["curves"]
        ids = [r["id"] for r in rows]
        self.assertGreater(len(rows[1]["variants"]), 1)
        b.cmp_set(json.dumps({"curves": {ids[1]: {"offset_db": 2, "pinned": True}}}))
        changed = json.loads(b.cmp_set_variant(ids[1], 1))["curves"][1]
        self.assertEqual((changed["id"], changed["colour"], changed["pinned"], changed["offset_db"]),
                         (ids[1], rows[1]["colour"], True, 2))
        self.assertEqual(changed["variant"], "mode: rumble")
        with mock.patch.object(b._kind("iem").session, "download", side_effect=ValueError("offline")):
            with self.assertRaisesRegex(ValueError, "offline"):
                b.cmp_set_variant(ids[1], 0)
        self.assertEqual(json.loads(b.cmp_get())["curves"][1], changed)
        self.cmp_add("monarch", 0)
        with self.assertRaisesRegex(ValueError, "already"):
            b.cmp_set_variant(ids[1], 0)
        with self.assertRaises(ValueError):
            b.cmp_stack_to_match(json.dumps(ids), "headphone", "source")
        b.cmp_stack_to_match(json.dumps(ids), "iem", "source")
        session = b._kind("iem").session
        self.assertEqual(len(session.sides["source"].measurements), 2)
        cs = b._ctx["cmp"]
        with mock.patch.object(cs.set.get(ids[0]), "kind", "target"):
            with self.assertRaisesRegex(ValueError, "target"):
                b.cmp_stack_to_match(json.dumps(ids), "iem", "target")
        self.assertFalse(session.sides["target"].measurements)

    def test_reference_variant_and_local_stack(self):
        from squigmatch.dsp import FREQ_GRID
        from tests.util import fr_text, iem_like_curve
        b = self.bridge
        refs = json.loads(b.cmp_ref_add("iem", {"id": self.hit("monarch")["id"]}))["references"]
        ref = refs[-1]
        changed = json.loads(b.cmp_set_variant(ref["id"], 1))["references"][-1]
        self.assertEqual((changed["id"], changed["variant"]), (ref["id"], "mode: rumble"))
        for n in (1, 2):
            rows = json.loads(b.cmp_add_local(f"local{n}.txt", fr_text(FREQ_GRID, iem_like_curve(n))))["curves"]
        ids = [row["id"] for row in rows]
        b.cmp_stack_to_match(json.dumps(ids), "iem", "source")
        self.assertEqual(len(b._kind("iem").session.sides["source"].measurements), 2)
        indexed = self.cmp_add("performer")["curves"][-1]
        with self.assertRaisesRegex(ValueError, "different measurement kind"):
            b.cmp_stack_to_match(json.dumps([ids[0], indexed["id"]]), "headphone", "source")
        self.assertFalse(b._kind("headphone").session.sides["source"].measurements)

    def test_compare_add_render_set_remove(self):
        b = self.bridge
        self.assertEqual(json.loads(b.cmp_get())["count"], 0)
        st = self.cmp_add("performer")
        st = self.cmp_add("monarch", variant=1)
        self.assertEqual(st["count"], 2)
        rows = st["curves"]
        self.assertEqual(rows[1]["variant"], "mode: rumble")
        self.assertEqual(rows[0]["colour"], st["palette"][0])
        self.assertNotEqual(rows[0]["colour"], rows[1]["colour"])
        self.assertTrue(all(r["loaded"] for r in rows))
        self.assertEqual(self.cmp_add("performer")["count"], 2)              # the same curve is not added twice
        r = json.loads(b.cmp_render(64))
        self.assertEqual((len(r["freqs"]), [len(s["db"]) for s in r["series"]]), (64, [64, 64]))
        self.assertEqual({s["id"] for s in r["series"]}, {x["id"] for x in rows})
        self.assertIsNone(r["series"][0]["imbalance"])
        self.assertEqual((r["rig_warning"], r["missing"], r["truncated"]), ("", [], 0))
        first, second = rows[0]["id"], rows[1]["id"]
        st = json.loads(b.cmp_set(json.dumps({"baseline_id": first, "smoothing_oct": 1 / 6, "channel": "L",
                                              "norm": {"mode": "hz", "hz": 1000},
                                              "curves": {second: {"offset_db": 2, "hidden": True, "colour": "#102030"}}})))
        self.assertEqual((st["baseline_id"], st["norm"]["mode"], st["channel"]), (first, "hz", "L"))
        self.assertEqual(st["curves"][1]["colour"], "#102030")
        r = json.loads(b.cmp_render(32))
        self.assertTrue(all(abs(v) < 1e-9 for v in r["series"][0]["db"]))     # the baseline is the 0 dB line
        self.assertTrue(r["series"][1]["hidden"])
        with self.assertRaises(ValueError):
            b.cmp_set(json.dumps({"channel": "mono"}))
        with self.assertRaises(ValueError):
            b.cmp_set(json.dumps({"baseline_id": "nope"}))
        self.assertEqual(json.loads(b.cmp_remove(first))["baseline_id"], None)
        self.assertEqual(json.loads(b.cmp_clear(False))["count"], 0)

    def test_compare_cap_is_enforced_only_when_given(self):
        b = self.bridge
        self.cmp_add("performer", cap=2)
        self.cmp_add("monarch", cap=2)
        with self.assertRaisesRegex(ValueError, "up to 2 curves"):
            self.cmp_add("hexa", cap=2)
        self.assertEqual(self.cmp_add("hexa")["count"], 3)                    # no cap given: no limit
        self.assertEqual(self.cmp_add("performer", cap=2)["count"], 3)         # already there: nothing to refuse
        r = json.loads(b.cmp_render(16, 2))
        self.assertEqual((len(r["series"]), r["truncated"]), (2, 1))
        self.assertEqual(len(json.loads(b.cmp_render(16))["series"]), 3)
        self.assertEqual(json.loads(b.cmp_get(10))["cap"], 10)

    def test_compare_pinned_curves_survive_a_clear(self):
        b = self.bridge
        a = self.cmp_add("performer")["curves"][0]["id"]
        self.cmp_add("monarch")
        b.cmp_set(json.dumps({"curves": {a: {"pinned": True}}}))
        st = json.loads(b.cmp_clear(True))
        self.assertEqual([c["id"] for c in st["curves"]], [a])

    def test_compare_channels_and_imbalance(self):
        b = self.bridge
        with self.with_channels():
            st = self.cmp_add("performer")
        self.assertTrue(st["channels_available"])
        self.assertEqual(st["curves"][0]["channels"], 2)
        s0 = json.loads(b.cmp_render(64))["series"][0]
        self.assertTrue(s0["channels_available"])
        self.assertTrue(s0["imbalance"]["flag"])                                # 3 dB over 300-3000 Hz
        b.cmp_set(json.dumps({"channel": "L"}))
        left = json.loads(b.cmp_render(64))["series"][0]["db"]
        b.cmp_set(json.dumps({"channel": "R"}))
        right = json.loads(b.cmp_render(64))["series"][0]["db"]
        self.assertGreater(max(abs(x - y) for x, y in zip(left, right)), 0.5)

    def test_compare_share_code_and_squig_link_round_trip(self):
        b = self.bridge
        self.cmp_add("performer")
        self.cmp_add("monarch", variant=1)
        before = json.loads(b.cmp_get())
        b.cmp_set(json.dumps({"curves": {before["curves"][0]["id"]: {"offset_db": 1.5, "pinned": True}},
                              "norm": {"mode": "phon", "phon": 65}}))
        before = json.loads(b.cmp_get())
        share = json.loads(b.cmp_share())
        self.assertTrue(share["code"].startswith("sm2:"))
        self.assertEqual(share["squig_link"], "https://rev.test/?share=Kiwi_Ears_Performer_8s_Default,"
                                              "ThieAudio_Monarch_MkIV_mode:_rumble")
        b.cmp_clear(False)
        out = json.loads(b.cmp_import_share(share["code"]))
        self.assertEqual(out["notes"], [])
        after = out["state"]
        strip = lambda st: [{k: v for k, v in c.items() if k != "label"} for c in st["curves"]]
        self.assertEqual(strip(after), strip(before))
        self.assertEqual((after["norm"], after["baseline_id"]), (before["norm"], before["baseline_id"]))
        # a squig link finds the same curves through the loaded index (new ids, defaults for everything else)
        b.cmp_clear(False)
        out = json.loads(b.cmp_import_share(share["squig_link"]))
        self.assertEqual([c["model"] for c in out["state"]["curves"]], ["Kiwi Ears Performer 8s", "ThieAudio Monarch MkIV"])
        self.assertEqual(out["state"]["curves"][1]["variant"], "mode: rumble")
        # "add" keeps what is there; unknown names are reported, not fatal
        out = json.loads(b.cmp_import_share(share["squig_link"] + ",Nothing_Like_This", mode="add"))
        self.assertEqual(out["state"]["count"], 2)
        self.assertEqual(len(out["notes"]), 1)
        self.assertIn("Nothing Like This", out["notes"][0])
        for bad in ("hello", "sm1:@@@", "https://rev.test/?share=Nothing"):
            with self.assertRaises(ValueError):
                b.cmp_import_share(bad)

    def test_compare_no_squig_link_across_sites(self):
        self.cmp_add("performer")
        self.cmp_add("hexa")                                                   # another reviewer's site
        share = json.loads(self.bridge.cmp_share())
        self.assertIsNone(share["squig_link"])
        self.assertTrue(share["code"].startswith("sm2:"))

    def test_compare_cross_rig_warning(self):
        self.cmp_add("performer")
        self.cmp_add("z1r")
        r = json.loads(self.bridge.cmp_render(32))
        self.assertIn("5128", r["rig_warning"])
        self.assertIn("711", r["rig_warning"])

    def _ref_target(self, name="JM-1 DF", rig="5128"):
        import numpy as np
        from squigmatch import measurements, target_curves as tc
        from squigmatch.dsp import FREQ_GRID
        from tests.util import iem_like_curve
        curve = {"name": name, "reviewer": "Rev", "rig": rig, "category": "standard",
                 "base_url": "https://rev.test/data/", "url": "https://rev.test/data/x.txt"}
        m = measurements.Measurement(spl=iem_like_curve(9), valid=np.ones(FREQ_GRID.size, bool), label=f"{name} - Rev",
                                     model=name, reviewer="Rev", rig=rig, base_url=curve["base_url"], file="x.txt")
        self.bridge._kind("iem").curve_index = [curve]
        return mock.patch.object(tc, "download_curve", lambda c, use_cache=True: m)

    def test_compare_references_tilt_and_clear(self):
        b = self.bridge
        for r in json.loads(b.cmp_get())["references"]:
            b.cmp_ref_remove(r["id"])
        self.cmp_add("performer")
        with self._ref_target():
            st = json.loads(b.cmp_ref_add_target(0, "iem"))
        self.assertEqual((st["count"], len(st["references"]), st["ref_cap"]), (1, 1, 4))
        ref = st["references"][0]
        self.assertEqual(ref["kind"], "target")
        self.assertTrue(ref["loaded"])
        st = json.loads(b.cmp_ref_set(json.dumps({"tilt": {"tilt_db_oct": -0.8}, "references": {ref["id"]: {"hidden": False}}})))
        self.assertEqual(st["tilt"]["tilt_db_oct"], -0.8)
        self.assertEqual(st["tilt_ranges"]["tilt_db_oct"], [-4.0, 4.0])
        r = json.loads(b.cmp_render(64))
        series = {x["id"]: x for x in r["series"]}
        self.assertTrue(series[ref["id"]]["reference"] and series[ref["id"]]["dashed"])
        self.assertIn("tilt \u22120.8", series[ref["id"]]["label"])
        self.assertEqual(r["rig_warning"], "")                                   # a 5128 target on a 711 IEM: just a note
        self.assertEqual(len(r["notes"]), 1)
        b.cmp_clear(False)
        self.assertEqual(len(json.loads(b.cmp_get())["references"]), 1)          # Clear leaves references alone
        with self.assertRaises(ValueError):
            b.cmp_ref_set(json.dumps({"tilt": {"bass_db": 99}}))
        code = json.loads(b.cmp_share())["code"]
        self.assertTrue(code.startswith("sm2:"))
        b.cmp_ref_set(json.dumps({"tilt": {"reset": True}}))
        b.cmp_ref_remove(ref["id"])
        self.assertEqual(json.loads(b.cmp_get())["references"], [])
        with self.assertRaises(ValueError):
            b.cmp_ref_remove("nope")

    def test_compare_reference_refuses_a_conversion_curve(self):
        with self._ref_target("711 to 5128", "711"):
            with self.assertRaisesRegex(ValueError, "Load converter"):
                self.bridge.cmp_ref_add_target(0, "iem")

    def test_rig_converter_through_the_bridge(self):
        b = self.bridge
        b.rig_converter_remove()
        self.assertFalse(json.loads(b.rig_converter())["installed"])
        good = json.dumps({"source": "t", "freqs": [20, 50, 100, 200, 500, 1000, 5000, 10000, 20000], "db": [0, 0, 0, 0, 0, 1, 4, 5, 3]})
        with self.assertRaisesRegex(ValueError, "confirm"):
            b.rig_converter_import(good, False)
        with self.assertRaises(ValueError):
            b.rig_converter_import("[1]", True)
        info = json.loads(b.rig_converter_import(good, True))
        self.assertEqual((info["installed"], info["acknowledged"]), (True, True))
        self.cmp_add("performer")
        self.cmp_add("z1r")
        r = json.loads(b.cmp_render(32))
        self.assertIn("converted", r["rig_warning"])
        self.assertTrue(any(x["converted"] for x in r["series"]))
        self.assertFalse(json.loads(b.rig_converter_remove())["installed"])

    def test_compare_csv(self):
        self.cmp_add("performer")
        self.cmp_add("monarch")
        out = json.loads(self.bridge.cmp_csv())
        lines = out["text"].splitlines()
        self.assertTrue(out["name"].endswith(".csv"))
        self.assertEqual(lines[0].split(",")[0], "frequency_hz")
        self.assertEqual(len(lines), 480)

    def test_compare_saved_sets(self):
        b = self.bridge
        self.cmp_add("performer")
        self.cmp_add("monarch")
        b.cmp_set(json.dumps({"smoothing_oct": 1 / 12}))
        row = json.loads(b.cmp_sets_save("Two IEMs"))
        self.assertEqual((row["name"], row["curves"]), ("Two IEMs", 2))
        self.assertEqual([r["name"] for r in json.loads(b.cmp_sets_list())], ["Two IEMs"])
        b.cmp_clear(False)
        out = json.loads(b.cmp_sets_load(row["id"]))
        self.assertEqual((out["state"]["count"], out["state"]["smoothing_oct"], out["notes"]), (2, 1 / 12, []))
        self.assertTrue(all(c["loaded"] for c in out["state"]["curves"]))
        with self.assertRaises(ValueError):
            b.cmp_sets_load("missing")
        self.assertEqual(json.loads(b.cmp_sets_delete(row["id"])), [])

    def test_compare_an_empty_comparison_never_replaces_the_last_one(self):
        """A save that was waiting while the engine restarted must not write its empty list over the saved one."""
        b = self.bridge
        self.cmp_add("performer")
        row = json.loads(b.cmp_sets_save("Last comparison"))
        b.cmp_clear(False)
        with self.assertRaises(ValueError):
            b.cmp_sets_save("last comparison")
        self.assertEqual([(r["id"], r["curves"]) for r in json.loads(b.cmp_sets_list())], [(row["id"], 1)])
        b.cmp_sets_save("Empty on purpose")     # any other name is the user's own
        for r in json.loads(b.cmp_sets_list()):
            b.cmp_sets_delete(r["id"])

    def test_compare_failed_download_is_kept_as_missing(self):
        b = self.bridge
        self.cmp_add("performer")
        code = json.loads(b.cmp_share())["code"]
        b.cmp_clear(False)

        def broken(e, variant=None, use_cache=True):
            raise FileNotFoundError("gone")
        with mock.patch.object(b._ctx["squig"], "download_measurement", broken):
            out = json.loads(b.cmp_import_share(code))
        self.assertEqual(len(out["notes"]), 1)
        self.assertIn("gone", out["notes"][0])
        self.assertFalse(out["state"]["curves"][0]["loaded"])
        r = json.loads(b.cmp_render(16))
        self.assertEqual((r["series"], len(r["missing"])), ([], 1))

    def test_compare_local_file_and_target_curve(self):
        import numpy as np
        from squigmatch import measurements, target_curves as tc
        from squigmatch.dsp import FREQ_GRID
        from tests.util import fr_text, iem_like_curve
        b, k = self.bridge, self.bridge._kind("iem")
        st = json.loads(b.cmp_add_local("my file.txt", fr_text(FREQ_GRID, iem_like_curve(5))))
        self.assertEqual((st["curves"][0]["kind"], st["curves"][0]["name"], st["curves"][0]["rig"]), ("local", "my file", "unknown"))
        with self.assertRaises(ValueError):
            b.cmp_add_local("bad.txt", "not a frequency response")
        curve = {"name": "Harman IE 2019v2", "reviewer": "Rev", "rig": "711", "category": "standard",
                 "base_url": "https://rev.test/data/", "url": "https://rev.test/data/Harman.txt"}
        target = measurements.Measurement(spl=iem_like_curve(9), valid=np.ones(FREQ_GRID.size, bool), label="Harman target — Rev",
                                          model=curve["name"], reviewer="Rev", rig="711", base_url=curve["base_url"], file="Harman.txt")
        k.curve_index = [curve]
        with mock.patch.object(tc, "download_curve", lambda c, use_cache=True: target):
            st = json.loads(b.cmp_add_target(0, "iem"))
            with self.assertRaises(ValueError):
                b.cmp_add_target(5, "iem")
            self.assertEqual(json.loads(b.cmp_add_target(json.dumps({"name": "Harman IE 2019v2", "reviewer": "Rev", "rig": "711",
                                                                    "base_url": "https://rev.test/data/", "url": ""})))["count"], 2)
        tgt = next(c for c in st["curves"] if c["kind"] == "target")
        r = json.loads(b.cmp_render(32))
        self.assertEqual([s["dashed"] for s in r["series"]], [False, True])
        self.assertNotEqual(tgt["colour"], st["curves"][0]["colour"])
        with self.assertRaisesRegex(ValueError, "only be the target"):
            b.cmp_to_match(tgt["id"], "iem", "source")
        out = json.loads(b.cmp_to_match(tgt["id"], "iem", "target"))
        self.assertTrue(out["sides"]["target"]["loaded"])
        self.assertIn("Harman", out["sides"]["target"]["describe"])
        self.assertIsNotNone(out["settings"]["target_curve"])

    def test_compare_to_match_fills_the_side_like_a_normal_load(self):
        b = self.bridge
        a = self.cmp_add("performer")["curves"][0]["id"]
        m = self.cmp_add("monarch", variant=1)["curves"][1]["id"]
        st = json.loads(b.cmp_to_match(a, "iem", "source"))
        self.assertTrue(st["sides"]["source"]["loaded"])
        self.assertEqual(st["sides"]["source"]["describe"], "Kiwi Ears Performer 8s by Rev (711)")
        self.assertEqual(st["sides"]["source"]["variants"], ["Default"])
        st = json.loads(b.cmp_to_match(m, "iem", "target"))
        self.assertEqual(st["sides"]["target"]["variants"], ["mode: standard", "mode: rumble"])
        self.assertEqual(st["sides"]["target"]["variant"], 1)
        self.assertIn("rumble", st["sides"]["target"]["describe"])
        self.assertEqual(json.loads(b.cmp_get())["count"], 2)                   # the comparison is untouched
        with self.assertRaises(ValueError):
            b.cmp_to_match("nope", "iem", "source")
        with self.assertRaises(ValueError):
            b.cmp_to_match(a, "iem", "middle")

    def test_eq_history_bridge_and_fit_auto_record(self):
        b = self.bridge
        self.assertEqual(json.loads(b.eq_history_clear()), [])
        self.assertEqual(json.loads(b.eq_history_list()), [])
        self.load_pair(1)
        b.set_settings("iem", json.dumps({"n_bands": 6, "prefs": {"bass": 2.0}}))
        res = json.loads(b.fit("iem"))
        self.assertTrue(res["ok"], res["message"])
        entries = json.loads(b.eq_history_list())
        self.assertEqual(len(entries), 1)
        e0 = entries[0]
        self.assertEqual(set(e0), {"id", "label", "kind", "source", "created", "band_count", "preamp", "eq"})
        self.assertEqual((e0["source"], e0["kind"]), ("match", "iem"))
        self.assertEqual(e0["band_count"], len(res["state"]["curves"]["filters"]))
        self.assertAlmostEqual(e0["preamp"], e0["eq"]["preamp"])
        # eq_history_record accepts lossless device shapes (LPQ + positive pregain)
        hw_eq = {"pregain": 2.5, "bands": [
            {"type": "LPQ", "fc": 9000.0, "gain": 0.0, "q": 0.707, "enabled": True},
            {"type": "PK", "fc": 200.0, "gain": 3.0, "q": 1.2, "enabled": True},
        ]}
        rec = json.loads(b.eq_history_record("Custom Device EQ", json.dumps(hw_eq), "editor"))
        self.assertEqual((rec["label"], rec["source"], rec["band_count"], rec["preamp"]),
                         ("Custom Device EQ", "editor", 2, 2.5))
        self.assertEqual(rec["eq"]["bands"][0]["type"], "LPQ")
        self.assertEqual([e["label"] for e in json.loads(b.eq_history_list())], ["Custom Device EQ", e0["label"]])
        self.assertEqual(json.loads(b.eq_history_clear()), [])
        self.assertEqual(json.loads(b.eq_history_list()), [])

    def curve_ids(self, *ids):
        """The next new Compare curves get exactly these ids."""
        from squigmatch import compare
        return mock.patch.object(compare, "uuid", SimpleNamespace(
            uuid4=mock.Mock(side_effect=[SimpleNamespace(hex=i) for i in ids])))

    def test_find_similar_takes_a_loaded_all_digit_curve_id_as_the_curve(self):
        # "00000001" is also a valid index position: the loaded curve must win
        for cid in ("36025642", "00000001"):
            with self.subTest(cid=cid):
                self.bridge.cmp_clear(False)
                with self.curve_ids(cid):
                    self.assertEqual(self.cmp_add("performer")["curves"][0]["id"], cid)
                out = json.loads(self.bridge.find_similar("iem", cid, fetch_online=False))
                self.assertEqual(out["base"]["id"], cid)
                self.assertIn("Performer", out["base"]["model"])

    def test_find_similar_takes_an_index_id_as_int_or_digit_string(self):
        hit = self.hit("monarch")
        for arg in (hit["id"], str(hit["id"])):
            with self.subTest(arg=arg):
                out = json.loads(self.bridge.find_similar("iem", arg, fetch_online=False))
                self.assertEqual(out["base"]["id"], hit["id"])
                self.assertIn("Monarch", out["base"]["model"])

    def test_find_similar_says_an_all_digit_curve_is_not_loaded(self):
        with self.curve_ids("36025642"):
            self.cmp_add("performer")
        cs, lock = self.bridge._cmp()
        with lock:
            cs.loaded.pop("36025642")   # a saved set whose download failed keeps the curve without data
        with self.assertRaisesRegex(ValueError, "not loaded in Compare"):
            self.bridge.find_similar("iem", "36025642", fetch_online=False)

    def test_find_similar_compare_curve_id_progress_and_stop(self):
        b = self.bridge
        # Add an IEM curve to Compare and search using its Compare curve ID string
        with self.curve_ids("c0ffee01"):
            cid = self.cmp_add("performer")["curves"][0]["id"]
        out = json.loads(b.find_similar("iem", cid, n=5, range_key="bass", rig_policy="same",
                                        treble_half=True, lo_hz=30, hi_hz=180, fetch_online=False))
        self.assertEqual(out["base"]["id"], cid)
        self.assertEqual(out["range_key"], "custom")
        self.assertEqual((out["lo_hz"], out["hi_hz"]), (30.0, 180.0))
        self.assertFalse(out["stopped"])

        prog = json.loads(b.find_similar_progress())
        self.assertEqual(set(prog), {"running", "fraction", "stage", "log", "checked", "total"})
        self.assertFalse(prog["running"])
        self.assertTrue(len(prog["log"]) >= 1)

        stopped = json.loads(b.find_similar_stop())
        self.assertTrue(stopped["stopped"])
        self.assertTrue(b._similar_stop.is_set())

        # Auto-detect headphone curve kind even when caller passes "iem"
        hp_entry = {
            "model": "HD 650", "short": "HD 650", "brand": "Sennheiser", "reviewer": "HpRev", "rig": "711",
            "base_url": "https://hp.test/data/", "label": "Sennheiser HD 650 — HpRev",
            "variants": [{"name": "Default", "file": "hd650"}],
        }
        hp_k = b._kind("headphone")
        hp_k.session.index = [hp_entry]
        try:
            with self.curve_ids("c0ffee02"):
                hp_cs = json.loads(b.cmp_add("headphone", json.dumps({"id": 0})))
            hp_cid = next(c["id"] for c in hp_cs["curves"] if c["model"] == "HD 650")
            captured = {}

            def fake_find_similar(**kwargs):
                captured["index"] = kwargs["index"]
                return {"freqs": [], "base": {"id": kwargs["base_id"], "model": "HD 650", "reviewer": "HpRev", "rig": "711", "curve": []},
                        "range_key": "10k", "lo_hz": 20.0, "hi_hz": 10000.0, "rig_policy": "same",
                        "treble_half": True, "checked": 0, "stopped": False, "fetched_online": 0, "note": "", "similar": []}

            with mock.patch("squigmatch.similar.find_similar", side_effect=fake_find_similar):
                b.find_similar("iem", hp_cid, fetch_online=False)
            self.assertEqual(captured["index"], [hp_entry])
        finally:
            hp_k.session.index = []


class FakeJavaTransport:
    """What Kotlin hands to Python: write(int, bytes), read(int) -> bytes or None, close(). Drives a hwpeq_sim device."""

    def __init__(self, sim):
        self.sim, self.inbox, self.closed = sim, [], False

    def write(self, report_id, payload):
        for rid, data in self.sim(report_id, bytes(payload[:])) or []:
            self.inbox.append(bytes([rid]) + bytes(data))

    def read(self, timeout_ms):
        return self.inbox.pop(0) if self.inbox else None

    def close(self):
        self.closed = True

    def test_update_check_takes_only_the_release_key(self):
        import base64
        from squigmatch import ed25519, updates
        sums = f"{'c' * 64}  SquigMatch.apk\n".encode()
        b64 = base64.b64encode(sums).decode()
        seed = bytes(range(32))
        sig = base64.b64encode(ed25519.sign(seed, sums)).decode()
        with mock.patch.object(updates, "UPDATE_PUBLIC_KEY", base64.b64encode(ed25519.public_key(seed)).decode()):
            self.assertEqual(self.bridge.update_expected_sha256(b64, sig, "SquigMatch.apk"), "c" * 64)
        with self.assertRaises(updates.UpdateVerificationError):  # signed by another key than the shipped one
            self.bridge.update_expected_sha256(b64, sig, "SquigMatch.apk")
        with self.assertRaises(updates.UpdateVerificationError):
            self.bridge.update_expected_sha256("not base64!", sig, "SquigMatch.apk")


@unittest.skipUnless(os.environ.get(CHILD), "runs in a subprocess (see BridgeInSubprocess)")
class BridgeDeviceTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        from squigmatch_mobile import bridge
        from tests.hwpeq_sim import SimFiio
        cls.bridge, cls.Sim = bridge, SimFiio
        bridge.start(tempfile.mkdtemp(prefix="sm-bridge-hw-"))
        patcher = mock.patch("squigmatch.hwpeq.fiio.time.sleep")
        patcher.start()
        cls.addClassCleanup(patcher.stop)

    def setUp(self):
        self.sim = self.Sim(active=7)
        self.tr = FakeJavaTransport(self.sim)
        self.info = self.bridge.hw_identify(0x2972, 0x0104, "FiiO KA15", "FiiO", "")

    def test_identify(self):
        d = json.loads(self.info)
        self.assertTrue(d["supported"])
        self.assertEqual((d["vid"], d["pid"], d["family"]), (0x2972, 0x0104, "fiio"))
        self.assertTrue(d["slots"] and d["types"] and d["max_bands"] > 0)
        bad = json.loads(self.bridge.hw_identify(0x1234, 0x5678, "Mystery", "", ""))
        self.assertFalse(bad["supported"])
        self.assertTrue(bad["note"])

    # ---- the connected device in the Fit device list
    def _connected(self, **changes):
        """set_connected_device for the sim KA15, with some DeviceInfo fields changed (no real device is touched)."""
        from dataclasses import replace
        self.addCleanup(self.bridge.set_connected_device, None)
        info = replace(self.bridge._hw_info(self.info), **changes)
        with mock.patch.object(self.bridge, "_hw_info", return_value=info):
            return self.bridge.set_connected_device(self.info), info

    def _fit(self, kind="iem"):
        return json.loads(self.bridge.state(kind))

    def test_connected_device_is_listed_first_selected_and_limits_the_fit(self):
        before = self._fit()
        name, info = self._connected(types=("PK", "LSC", "HSC"))
        plain = info.profile.name
        self.assertEqual(json.loads(name), plain)
        for kind in ("iem", "headphone"):
            st = self._fit(kind)
            self.assertEqual(st["devices"][0], plain)           # plain: the "(connected)" label is Kotlin's
            self.assertEqual(st["devices"][1:], before["devices"])
            self.assertEqual(st["connected"], plain)
            self.assertEqual(st["settings"]["device"], plain)
            self.assertTrue(st["settings"]["device_connected"])
            self.assertFalse(st["settings"]["shelves_locked"])
            self.assertEqual(st["settings"]["limit_bounds"]["boost"][1], max(1.0, info.profile.gain_max))
        self.bridge.set_connected_device(None)
        after = self._fit()
        self.assertEqual(after["devices"], before["devices"])
        self.assertIsNone(after["connected"])
        self.assertEqual(after["settings"]["device"], before["settings"]["device"])    # back to the previous entry
        self.assertFalse(after["settings"]["device_connected"])

    def test_disconnect_keeps_a_choice_made_after_connecting(self):
        before, before_h = self._fit(), self._fit("headphone")
        self._connected(types=("PK", "LSC", "HSC"))
        other = before["devices"][1] if before["settings"]["device"] == before["devices"][0] else before["devices"][0]
        self.bridge.set_settings("iem", json.dumps({"device": other}))
        self.bridge.set_connected_device(None)
        self.assertEqual(self._fit()["settings"]["device"], other)
        self.assertEqual(self._fit("headphone")["settings"]["device"], before_h["settings"]["device"])  # untouched kind

    def test_names_find_the_connected_entry_and_missing_ones_keep_the_current_device(self):
        _name, info = self._connected(types=("PK", "LSC", "HSC"))
        plain = info.profile.name
        other = self._fit()["devices"][1]
        for asked in (plain, plain + " (connected)"):             # a stray label is ignored, not a different name
            self.bridge.set_settings("iem", json.dumps({"device": other}))
            self.bridge.set_settings("iem", json.dumps({"device": asked}))
            self.assertEqual(self._fit()["settings"]["device"], plain)
        self.bridge.set_connected_device(None)
        self.bridge.set_settings("iem", json.dumps({"device": other}))
        self.bridge.set_settings("iem", json.dumps({"device": plain, "n_bands": 11}))   # absent now: no error
        st = self._fit()["settings"]
        self.assertEqual((st["device"], st["n_bands"]), (other, 11))

    def test_a_profile_saved_while_connected_loads_after_disconnect(self):
        _name, info = self._connected(types=("PK", "LSC", "HSC"))
        saved = self._fit()["settings"]["device"]                  # what Kotlin stores in a profile
        self.assertNotIn("(connected)", saved)
        self.bridge.set_connected_device(None)
        other = self._fit()["devices"][1]
        self.bridge.set_settings("iem", json.dumps({"device": other}))
        st = json.loads(self.bridge.set_settings("iem", json.dumps({"device": saved, "n_bands": 14, "max_out": True})))["settings"]
        self.assertEqual((st["device"], st["n_bands"], st["max_out"]), (other, min(14, st["band_cap"]), True))
        self.assertEqual(st["wish"]["n_bands"], 14)
        self.bridge.set_settings("iem", json.dumps({"max_out": False}))

    def test_a_default_naming_the_device_before_the_push_ends_up_on_the_connected_entry(self):
        _name, info = self._connected(types=("PK", "LSC", "HSC"))
        plain = info.profile.name
        self.bridge.set_connected_device(None)
        self.bridge.set_settings("iem", json.dumps({"device": plain, "n_bands": 13}))     # start-up defaults, nothing connected yet
        self.assertEqual(self._fit()["settings"]["n_bands"], 13)
        self._connected(types=("PK", "LSC", "HSC"))
        st = self._fit()["settings"]
        self.assertEqual((st["device"], st["device_connected"]), (plain, True))

    def test_pushing_the_same_device_again_keeps_the_users_choice(self):
        _name, info = self._connected(types=("PK", "LSC", "HSC"))
        other = self._fit()["devices"][1]
        self.bridge.set_settings("iem", json.dumps({"device": other}))
        with mock.patch.object(self.bridge, "_hw_info", return_value=info):
            self.bridge.set_connected_device(self.info)
        self.assertEqual(self._fit()["settings"]["device"], other)
        self.assertEqual(self._fit()["devices"][0], info.profile.name)
        self.assertEqual(self._fit("headphone")["settings"]["device"], info.profile.name)   # still on it, on the new object
        self.assertTrue(self._fit("headphone")["settings"]["device_connected"])

    def test_an_unreadable_device_counts_as_none_without_an_error(self):
        plain = self._fit()["devices"]
        with mock.patch.object(self.bridge, "_hw_info", side_effect=ValueError("not a device (bad JSON)")):
            self.assertEqual(json.loads(self.bridge.set_connected_device("garbage")), None)
        self.assertEqual(self._fit()["devices"], plain)

    def test_the_settings_say_what_eq_shapes_must_stay_inside(self):
        _name, info = self._connected(types=("PK", "LSC"))
        limits = self._fit()["settings"]["shape_limits"]
        self.assertEqual(limits, {**info.profile.shape_limits(), "shelves": False})      # no HSC: no shelves
        other = self._fit()["devices"][1]
        self.bridge.set_settings("iem", json.dumps({"device": other}))
        device = next(d for d in self.bridge._ctx["devices"] if d.name == other)
        self.assertEqual(self._fit()["settings"]["shape_limits"], device.shape_limits())

    def test_shelves_need_both_lsc_and_hsc_and_the_wish_comes_back(self):
        self.bridge.set_settings("iem", json.dumps({"use_shelves": True}))
        self._connected(types=("PK", "LSC"))
        st = self._fit()["settings"]
        self.assertTrue(st["shelves_locked"])
        self.assertFalse(st["use_shelves"])
        self.assertTrue(st["shelves_wish"])                       # what a saved profile or default keeps
        self.bridge.set_settings("iem", json.dumps({"use_shelves": False}))      # asked while locked: remembered, not applied
        self.bridge.set_settings("iem", json.dumps({"use_shelves": True}))
        self.assertFalse(self._fit()["settings"]["use_shelves"])
        self.assertTrue(self._fit()["settings"]["shelves_wish"])
        other = self._fit()["devices"][1]
        self.bridge.set_settings("iem", json.dumps({"device": other}))
        st = self._fit()["settings"]
        self.assertTrue(st["use_shelves"] and not st["shelves_locked"])         # the wish is restored
        self.bridge.set_connected_device(None)
        self.assertTrue(self._fit()["settings"]["use_shelves"])
        self._connected(types=("PK", "LSC", "HSC"))
        self.assertTrue(self._fit()["settings"]["use_shelves"])

    def test_a_paired_bluetooth_device_that_is_not_connected_is_not_offered(self):
        plain = self._fit()["devices"]
        raw = json.loads(self.info)
        self.assertEqual(json.loads(self.bridge.set_connected_device(json.dumps({**raw, "connected": False}))), None)
        self.assertEqual(self._fit()["devices"], plain)
        name = self.bridge.set_connected_device(json.dumps({**raw, "connected": True}))     # now it is on
        self.addCleanup(self.bridge.set_connected_device, None)
        self.assertEqual(json.loads(name), self._fit()["devices"][0])
        self.bridge.set_connected_device(json.dumps({**raw, "connected": False}))          # and off again: it goes
        self.assertEqual(self._fit()["devices"], plain)
        self.assertIsNone(self._fit()["connected"])

    def test_a_device_fixes_settings_and_leaving_it_gives_the_users_values_back(self):
        from dataclasses import replace
        apo = next(d for d in self._fit()["devices"] if "Equalizer APO" in d)
        self.bridge.set_settings("iem", json.dumps({"device": apo, "n_bands": 10,
                                                    "limits": {"boost": 20.0, "cut": -8.0, "q": 10.0, "min": 20, "max": 16000}}))
        before = self._fit()["settings"]
        self.assertEqual(before["locked"], {})
        _name, info = self._connected(types=("PK", "LSC", "HSC"))
        small = replace(info.profile, max_bands=5, gain_min=-6.0, gain_max=6.0, q_max=4.0)
        info = replace(info, profile=small)
        with mock.patch.object(self.bridge, "_hw_info", return_value=info):
            self.bridge.set_connected_device(self.info)
        st = self._fit()["settings"]
        self.assertEqual((st["n_bands"], st["band_cap"]), (5, 5))
        self.assertEqual((st["limits"]["boost"], st["limits"]["cut"], st["limits"]["q"]), (6.0, -6.0, 4.0))
        self.assertEqual(set(st["locked"]), {"boost", "q", "cut"})                  # min/max: not fixed by this device
        self.assertEqual(set(st["locked"].values()), {small.name})
        self.assertEqual(st["wish"]["n_bands"], 10)                                # a profile keeps the user's values
        self.assertEqual((st["wish"]["limits"]["boost"], st["wish"]["limits"]["q"]), (20.0, 10.0))
        self.assertEqual(st["wish"]["limits"]["cut"], -8.0)
        self.bridge.set_settings("iem", json.dumps({"limits": {"boost": 3.0}}))   # asked while locked: remembered, then inside
        st = self._fit()["settings"]
        self.assertEqual((st["limits"]["boost"], "boost" in st["locked"]), (3.0, False))
        self.bridge.set_settings("iem", json.dumps({"limits": {"boost": 20.0}}))
        self.bridge.set_connected_device(None)                                     # gone: the user's values are back
        st = self._fit()["settings"]
        self.assertEqual((st["n_bands"], st["limits"]["boost"], st["limits"]["cut"], st["limits"]["q"]), (10, 20.0, -8.0, 10.0))
        self.assertEqual((st["locked"], st["device"]), ({}, before["device"]))

    def test_a_value_inside_the_devices_range_is_kept(self):
        apo = next(d for d in self._fit()["devices"] if "Equalizer APO" in d)
        self.bridge.set_settings("iem", json.dumps({"device": apo, "n_bands": 4, "limits": {"boost": 3.0}}))
        self._connected(types=("PK", "LSC", "HSC"))
        st = self._fit()["settings"]
        self.assertEqual((st["n_bands"], st["limits"]["boost"], "boost" in st["locked"]), (4, 3.0, False))

    def test_unsupported_or_read_only_devices_never_appear(self):
        plain = self._fit()["devices"]
        bad = json.loads(self.bridge.hw_identify(0x1234, 0x5678, "Mystery", "", ""))
        self.assertEqual(json.loads(self.bridge.set_connected_device(json.dumps(bad))), None)
        self.assertEqual(self._fit()["devices"], plain)
        from dataclasses import replace
        info = self.bridge._hw_info(self.info)
        ro = replace(info, slots=tuple(replace(sl, writable=False) for sl in info.slots))
        with mock.patch.object(self.bridge, "_hw_info", return_value=ro):
            self.assertEqual(json.loads(self.bridge.set_connected_device(self.info)), None)
        self.assertEqual(self._fit()["devices"], plain)

    def test_catalogue_status_and_refresh(self):
        st = json.loads(self.bridge.hw_catalogue_status())
        self.assertEqual((st["version"], st["source"], st["error"]), (0, "built-in", None))
        self.assertEqual(set(st), {"version", "source", "devices", "checked", "error", "skipped"})
        with mock.patch("squigmatch.hwpeq.catalogue._fetch", side_effect=OSError("offline")):
            st = json.loads(self.bridge.hw_catalogue_refresh(True))   # never raises, says why instead
        self.assertIn("offline", st["error"])

    def test_probe_dump_for_support(self):
        out = json.loads(self.bridge.hw_probe(self.tr, self.info, ""))
        self.assertEqual(set(out), {"text", "suggestion"})
        self.assertEqual((out["suggestion"]["family"], out["suggestion"]["pid"]), ("fiio", 0x0104))
        self.assertIn("2972:0104", out["text"])
        self.assertTrue(self.sim.log and all(not is_set for _cmd, is_set, _d in self.sim.log))   # only GETs

    def test_probe_silent_unknown_device_with_minimal_info(self):
        silent = FakeJavaTransport(lambda rid, p: [])
        out = json.loads(self.bridge.hw_probe(silent, '{"vid": 13058, "pid": 17384}', "BQwJ"))  # garbage descriptor
        self.assertIsNone(out["suggestion"])
        self.assertIn("3302:43E8", out["text"])
        bad = json.loads(self.bridge.hw_probe(silent, '{"vid": 1, "pid": 2}', "%%%"))
        self.assertIsNone(bad["suggestion"])

    def test_read(self):
        r = json.loads(self.bridge.hw_read(self.tr, self.info))
        self.assertEqual(r["slot"], 7)
        self.assertEqual(len(r["eq"]["bands"]), 1)
        self.assertEqual(r["pregain"], 0.0)

    def test_read_all_reads_every_slot_and_reports_missing_ones(self):
        from squigmatch.hwpeq.model import HwBand, HwEq
        sim = self.Sim(active=161, present={0, 1, 2, 3, 4, 5, 6, 160, 161, 162})
        for sid in (0, 1, 2, 3, 4, 5, 6, 160, 162):
            sim.saved[sid] = HwEq((HwBand("PK", 500.0 + sid, 1.0, 1.0),), 0.0)
        info = self.bridge.hw_identify(0x2972, 0x0126, "SNOWSKY Melody", "FIIO", "")
        r = json.loads(self.bridge.hw_read_all(FakeJavaTransport(sim), info))
        self.assertEqual((r["slot"], r["read"], r["missing"]), (161, 10, list(range(163, 170))))
        self.assertEqual(sim.active, 161)
        k = json.loads(self.bridge.hw_known(info))
        self.assertEqual(k["missing"], list(range(163, 170)))
        self.assertEqual({s["slot"] for s in k["slots"]}, {0, 1, 2, 3, 4, 5, 6, 160, 161, 162})

    def test_write_round_trip_and_restore(self):
        eq = {"preamp": -2.0, "bands": [{"type": "PK", "fc": 100, "gain": 3.0, "q": 1.0, "enabled": True},
                                        {"type": "HSC", "fc": 8000, "gain": -2.0, "q": 0.7, "enabled": True}]}
        w = json.loads(self.bridge.hw_write(self.tr, self.info, json.dumps(eq), 7))
        self.assertTrue(w["verified"], w["diffs"])
        self.assertTrue(Path(w["backup"]).is_file())
        r = json.loads(self.bridge.hw_read(self.tr, self.info))
        self.assertEqual([b["fc"] for b in r["eq"]["bands"]], [100, 8000])
        self.assertAlmostEqual(r["eq"]["bands"][0]["gain"], 3.0)
        back = json.loads(self.bridge.hw_restore(self.tr, self.info))
        self.assertEqual((back["slot"], back["verified"]), (7, True))
        self.assertEqual(len(json.loads(self.bridge.hw_read(self.tr, self.info))["eq"]["bands"]), 1)

    def test_slot_name_is_explicit_and_only_applied_after_verification(self):
        from unittest.mock import patch
        from squigmatch.hwpeq import service
        eq = {"preamp": 0, "bands": [{"type": "PK", "fc": 100, "gain": 1, "q": 1}]}
        rule = json.loads(self.bridge.hw_plan(eq, self.info, "Studio"))["naming"]
        self.assertTrue(rule["suggestion"])
        self.assertNotIn("naming", json.loads(self.bridge.hw_plan(eq, self.info)))

        def write(name="", kind=""):
            return json.loads(self.bridge.hw_write(self.tr, self.info, eq, 7, "Studio", name, kind))

        for name, kind in (("bad  name", rule["kind"]), ("EQ", "unexpected")):
            with self.assertRaises(ValueError):
                write(name, kind)
        self.assertEqual(self.sim.log, [])
        with patch.object(service, "hardware_slot_name_rule", return_value=(8, "word", "test")), \
                patch.object(service, "write_slot_name", return_value=("EQ", True)) as rename:
            self.assertNotIn("name_result", write())
            rename.assert_not_called()
            result = write("EQ", "word")
            self.assertTrue(result["verified"])
            self.assertIn("on the device", result["name_result"])
            self.assertEqual(rename.call_args.args[-2:], (7, "EQ"))
            rename.side_effect = OSError("no answer")
            result = write("EQ", "word")
            self.assertTrue(result["verified"])
            self.assertTrue(Path(result["backup"]).exists())
            self.assertIn("could not be confirmed", result["name_result"])
            rename.reset_mock()
            self.sim.tamper = lambda e: type(e)(tuple(b.__class__(b.type, b.fc, b.gain + 1.0, b.q) for b in e.bands), e.pregain)
            self.assertFalse(write("EQ", "word")["verified"])
            rename.assert_not_called()

    def test_write_reports_verify_mismatch(self):
        self.sim.tamper = lambda eq: type(eq)(tuple(b.__class__(b.type, b.fc, b.gain + 1.0, b.q) for b in eq.bands),
                                              eq.pregain)
        eq = {"preamp": 0.0, "bands": [{"type": "PK", "fc": 100, "gain": 3.0, "q": 1.0}]}
        w = json.loads(self.bridge.hw_write(self.tr, self.info, json.dumps(eq), 7))
        self.assertFalse(w["verified"])
        self.assertTrue(w["diffs"])

    def test_write_refuses_bad_slot_and_unsupported_filter(self):
        eq = json.dumps({"preamp": 0.0, "bands": [{"type": "PK", "fc": 100, "gain": 1.0, "q": 1.0}]})
        with self.assertRaises(Exception):
            self.bridge.hw_write(self.tr, self.info, eq, 999)
        self.assertEqual(self.sim.log, [])  # nothing was sent
        bad = json.loads(self.bridge.hw_identify(0x1234, 0x5678, "Mystery", "", ""))
        with self.assertRaises(Exception):
            self.bridge.hw_write(self.tr, json.dumps(bad), eq, 7)

    def test_fit_warns_when_too_many_bands(self):
        d = json.loads(self.info)
        bands = [{"type": "PK", "fc": 100 + 50 * i, "gain": 1.0 + i * 0.1, "q": 1.0} for i in range(d["max_bands"] + 2)]
        f = json.loads(self.bridge.hw_fit(json.dumps({"preamp": 0.0, "bands": bands}), self.info))
        self.assertEqual(len(f["eq"]["bands"]), d["max_bands"])
        self.assertTrue(f["warnings"])

    def test_select_enable_dac_and_report(self):
        d = json.loads(self.info)
        other = next(s["id"] for s in d["slots"] if s["id"] != 7)
        self.assertEqual(json.loads(self.bridge.hw_select(self.tr, self.info, other))["slot"], other)
        off = json.loads(self.bridge.hw_enable(self.tr, self.info, False))
        self.assertFalse(off["enabled"])
        self.assertEqual(json.loads(self.bridge.hw_dac(self.tr, self.info)), {})
        with self.assertRaises(Exception):
            self.bridge.hw_set_dac(self.tr, self.info, "nope", "1")
        text = self.bridge.hw_report(self.info, "Interface 3: HID, EP 0x02 out")
        self.assertIn("2972:0104", text)
        self.assertIn("EP 0x02", text)
        self.assertIn("Sent (oldest first):", text)
        self.assertRegex(text, r"07: AA 0A")

    def test_plan_exact_and_trimmed_shapes(self):
        d = json.loads(self.info)
        eq = {"preamp": 0.0, "bands": [{"type": "PK", "fc": 100, "gain": -3.0, "q": 1.0}]}
        p = json.loads(self.bridge.hw_plan(json.dumps(eq), self.info))
        for key in ("eq", "method", "reasons", "rms_db", "max_db", "max_at_hz", "exact", "freqs", "original_db",
                    "device_db"):
            self.assertIn(key, p)
        self.assertTrue(p["exact"])
        self.assertEqual(p["method"], "direct")
        self.assertEqual(len(p["freqs"]), len(p["original_db"]))
        self.assertEqual(len(p["freqs"]), len(p["device_db"]))
        self.assertTrue(200 <= len(p["freqs"]) <= 260)
        self.assertEqual(len(p["eq"]["bands"]), 1)
        many = [{"type": "PK", "fc": 100 + 40 * i, "gain": 1.0 + (i % 3), "q": 2.0} for i in range(12)]
        self.assertLess(d["max_bands"], 12)  # the editor holds 12; the KA15 stores fewer
        p = json.loads(self.bridge.hw_plan(json.dumps({"preamp": 0.0, "bands": many}), self.info))
        self.assertIn(p["method"], ("trimmed", "refit"))
        self.assertTrue(p["reasons"])
        self.assertFalse(p["exact"])
        self.assertLessEqual(len(p["eq"]["bands"]), d["max_bands"])
        self.assertEqual(self.sim.log, [])  # planning never touches the device

    def test_plan_refuses_unsupported_device(self):
        bad = self.bridge.hw_identify(0x1234, 0x5678, "Mystery", "", "")
        with self.assertRaises(Exception):
            self.bridge.hw_plan(json.dumps({"preamp": 0.0, "bands": []}), bad)

    def test_read_remembers_the_active_slot_and_known_lists_it(self):
        r = json.loads(self.bridge.hw_read(self.tr, self.info))
        self.assertEqual(len(r["freqs"]), len(r["curve_db"]))
        k = json.loads(self.bridge.hw_known(self.info))
        entry = next(s for s in k["slots"] if s["slot"] == 7)
        self.assertEqual(entry["source"], "read")
        self.assertEqual(len(entry["curve_db"]), len(k["freqs"]))
        self.assertEqual(len(entry["eq"]["bands"]), 1)
        self.assertRegex(entry["saved"], r"^\d{4}-\d\d-\d\dT")

    def test_remember_accepts_editor_and_device_shapes(self):
        editor = {"preamp": -1.0, "bands": [{"type": "PK", "fc": 250, "gain": 2.0, "q": 1.0}]}
        self.bridge.hw_remember(self.info, 3, json.dumps(editor), "written")
        device = {"pregain": -2.0, "bands": [{"type": "HSC", "fc": 8000, "gain": -1.5, "q": 0.7}]}
        self.bridge.hw_remember(self.info, 4, json.dumps(device), "restored")
        by = {s["slot"]: s for s in json.loads(self.bridge.hw_known(self.info))["slots"]}
        self.assertEqual((by[3]["source"], by[3]["pregain"]), ("written", -1.0))
        self.assertEqual((by[4]["source"], by[4]["eq"]["bands"][0]["type"]), ("restored", "HSC"))
        with self.assertRaises(Exception):
            self.bridge.hw_remember(self.info, 3, json.dumps(editor), "bogus")

    def test_write_is_remembered_for_known(self):
        eq = {"preamp": 0.0, "bands": [{"type": "PK", "fc": 100, "gain": 3.0, "q": 1.0}]}
        self.bridge.hw_write(self.tr, self.info, json.dumps(eq), 7)
        by = {s["slot"]: s for s in json.loads(self.bridge.hw_known(self.info))["slots"]}
        self.assertEqual(by[7]["source"], "written")

    def test_restore_then_slot_reactivates_the_slot_that_was_playing(self):
        d = json.loads(self.info)
        playing = next(s["id"] for s in d["slots"] if s["id"] != 7 and s["id"] != d["disabled_slot"])
        eq = json.dumps({"preamp": 0.0, "bands": [{"type": "PK", "fc": 100, "gain": 3.0, "q": 1.0}]})
        self.bridge.hw_select(self.tr, self.info, playing)
        w = json.loads(self.bridge.hw_write(self.tr, self.info, eq, 7))  # selects 7 on the way
        self.assertTrue(w["verified"], w["diffs"])
        self.assertEqual(self.sim.active, 7)
        back = json.loads(self.bridge.hw_restore(self.tr, self.info, playing))
        self.assertEqual(back["slot"], 7)
        self.assertEqual(back["active"], playing)
        self.assertTrue(back["verified"], back["diffs"])
        self.assertEqual(self.sim.active, playing)

    def test_restore_without_then_slot_keeps_the_restored_slot_active(self):
        eq = json.dumps({"preamp": 0.0, "bands": [{"type": "PK", "fc": 100, "gain": 3.0, "q": 1.0}]})
        self.bridge.hw_write(self.tr, self.info, eq, 7)
        back = json.loads(self.bridge.hw_restore(self.tr, self.info))
        self.assertEqual((back["slot"], back["active"]), (7, 7))

    def test_flat_eq_can_be_written_for_reset(self):
        flat = json.dumps({"preamp": 0.0, "bands": [{"type": "PK", "fc": 1000, "gain": 0.0, "q": 1.0}]})
        w = json.loads(self.bridge.hw_write(self.tr, self.info, flat, 7))
        self.assertTrue(w["verified"], w["diffs"])
        r = json.loads(self.bridge.hw_read(self.tr, self.info))
        self.assertEqual([(b["fc"], b["gain"]) for b in r["eq"]["bands"]], [(1000, 0.0)])

    def test_audio_check_hides_receivers_but_not_known_dongles(self):
        self.assertEqual(self.bridge.hw_audio(self.info), "true")
        mouse = self.bridge.hw_identify(0x1234, 0x5678, "USB Receiver Wireless Mouse", "", "")
        self.assertEqual(self.bridge.hw_audio(mouse), "false")
        dac = self.bridge.hw_identify(0x1234, 0x5678, "Acme USB DAC", "", "")
        self.assertEqual(self.bridge.hw_audio(dac), "true")

    def test_slot_names_are_kept_in_the_desktops_file_and_validated(self):
        from squigmatch.hwpeq import service
        self.assertEqual(json.loads(self.bridge.hw_names(self.info)), {})
        got = json.loads(self.bridge.hw_rename(self.info, 7, "  Late   night  "))
        self.assertEqual(got, {"7": "Late night"})
        key = json.loads(self.info)["key"]
        self.assertEqual(service.load_slot_names()[key], {"7": "Late night"})   # the format the desktop reads
        long = json.loads(self.bridge.hw_rename(self.info, 8, "x" * 100))
        self.assertEqual(len(long["8"]), service.SLOT_NAME_MAX)
        self.assertEqual(json.loads(self.bridge.hw_rename(self.info, 7, "   ")), {"8": "x" * service.SLOT_NAME_MAX})
        with self.assertRaises(ValueError):
            self.bridge.hw_rename(self.info, 999, "nope")
        self.bridge.hw_rename(self.info, 8, "")
        self.assertEqual(json.loads(self.bridge.hw_names(self.info)), {})

    def test_dac_labels_match_the_desktops(self):
        from squigmatch.hwpeq import walkplay
        d = json.loads(self.bridge.hw_dac_labels())
        self.assertEqual(d["filter"]["label"], "DAC filter")
        self.assertEqual([o["label"] for o in d["filter"]["options"]], list(walkplay.DAC_FILTERS.values()))
        self.assertEqual(d["gain_mode"]["options"], [{"value": 0, "label": "Mode 0"}, {"value": 1, "label": "Mode 1"}])

    def test_transport_adapter_maps_none_and_ids(self):
        t = self.bridge._KotlinTransport(self.tr)
        self.assertIsNone(t.read(10))
        self.tr.inbox.append(bytes([7, 1, 2]))
        self.assertEqual(t.read(10), (7, b""))


    def test_lossless_hw_eq_json_and_plan_fit_write(self):
        from squigmatch.hwpeq.model import HwBand, HwEq
        bands = tuple(
            [HwBand("PK", 100.0 + 50 * i, 1.0 + (i % 3), 1.0, True) for i in range(11)]
            + [HwBand("LPQ", 9000.0, 0.0, 0.707, True),
               HwBand("HPQ", 30.0, 0.0, 0.707, True),
               HwBand("BP", 1000.0, 0.0, 2.0, True),
               HwBand("AP", 2000.0, 0.0, 1.0, False)]
        )
        eq = HwEq(bands, 3.5)
        out = self.bridge._hw_eq_json(eq)
        self.assertEqual(out["preamp"], 3.5)
        self.assertEqual(len(out["bands"]), 15)
        self.assertEqual([b["type"] for b in out["bands"][11:]], ["LPQ", "HPQ", "BP", "AP"])
        self.assertFalse(out["bands"][-1]["enabled"])
        self.assertTrue(any("low-pass" in w for w in out["warnings"]))
        self.assertTrue(any("+3.5 dB" in w for w in out["warnings"]))
        # JIEZI supports positive pregain (-12..12) and TYPES_7 (LPQ/HPQ/BP/AP)
        jiezi = self.bridge.hw_identify(0x2972, 0x0151, "JadeAudio JIEZI", "FIIO", "")
        eq_doc = {"preamp": 2.0, "bands": [
            {"type": "LPQ", "fc": 9000.0, "gain": 0.0, "q": 0.7, "enabled": True},
            {"type": "HPQ", "fc": 30.0, "gain": 0.0, "q": 0.7, "enabled": True},
            {"type": "BP", "fc": 1000.0, "gain": 0.0, "q": 2.0, "enabled": True},
            {"type": "AP", "fc": 2500.0, "gain": 0.0, "q": 1.0, "enabled": True},
            {"type": "PK", "fc": 500.0, "gain": -3.0, "q": 1.0, "enabled": True},
        ]}
        plan = json.loads(self.bridge.hw_plan(json.dumps(eq_doc), jiezi))
        self.assertEqual(plan["method"], "direct")
        self.assertEqual([b["type"] for b in plan["eq"]["bands"]], ["LPQ", "HPQ", "BP", "AP", "PK"])
        fitted = json.loads(self.bridge.hw_fit(json.dumps(eq_doc), jiezi))
        self.assertEqual([b["type"] for b in fitted["eq"]["bands"]], ["LPQ", "HPQ", "BP", "AP", "PK"])
        # KA15 also supports TYPES_7 and writes LPQ/HPQ/BP/AP end-to-end
        w = json.loads(self.bridge.hw_write(self.tr, self.info, json.dumps(eq_doc), 7, "Special Filters"))
        self.assertTrue(w["verified"], w["diffs"])
        self.assertEqual([b["type"] for b in w["eq"]["bands"]], ["LPQ", "HPQ", "BP", "AP", "PK"])

    def test_read_skips_read_eq_on_disabled_slot(self):
        from squigmatch.hwpeq.fiio import FiioDriver
        sim = self.Sim(active=10)
        tr = FakeJavaTransport(sim)
        with mock.patch.object(FiioDriver, "read_eq", side_effect=AssertionError("read_eq must not run when EQ off")):
            r = json.loads(self.bridge.hw_read(tr, self.info))
        self.assertEqual(r["slot"], 10)
        self.assertEqual(r["eq"]["bands"], [])
        self.assertEqual(r["pregain"], 0.0)
        self.assertIn("dac", r)
        self.assertIn("slots", r)

    def test_single_call_ops_return_post_op_state_and_dac(self):
        from squigmatch.hwpeq.fiio import FiioDriver
        with mock.patch.object(FiioDriver, "dac_settings", return_value={"filter": 2}):
            r = json.loads(self.bridge.hw_read(self.tr, self.info))
            self.assertEqual(r["dac"], {"filter": 2})
            self.assertTrue(r["slots"])

            eq = json.dumps({"preamp": -1.0, "bands": [{"type": "PK", "fc": 250, "gain": 2.0, "q": 1.0}]})
            w = json.loads(self.bridge.hw_write(self.tr, self.info, eq, 7))
            for k in ("backup", "verified", "diffs", "warnings", "slot", "eq", "pregain", "freqs", "curve_db", "dac",
                      "slots"):
                self.assertIn(k, w)
            self.assertEqual((w["slot"], w["dac"], w["eq"]["bands"][0]["fc"]), (7, {"filter": 2}, 250))

            sel = json.loads(self.bridge.hw_select(self.tr, self.info, 8))
            self.assertEqual((sel["slot"], sel["dac"]), (8, {"filter": 2}))

            off = json.loads(self.bridge.hw_enable(self.tr, self.info, False))
            self.assertEqual((off["enabled"], off["slot"], off["dac"]), (False, 10, {"filter": 2}))

            back = json.loads(self.bridge.hw_restore(self.tr, self.info, 8))
            for k in ("restored", "slot", "restored_slot", "verified", "diffs", "active", "eq", "pregain", "freqs",
                      "curve_db", "dac", "slots"):
                self.assertIn(k, back)
            self.assertEqual((back["slot"], back["restored_slot"], back["active"], back["dac"]),
                             (7, 7, 8, {"filter": 2}))

    def test_hw_read_slot_lazy_single_slot_and_missing(self):
        from squigmatch.hwpeq.model import HwBand, HwEq
        self.sim.saved[8] = HwEq((HwBand("PK", 2200.0, 3.0, 1.0),), -2.0)
        r = json.loads(self.bridge.hw_read_slot(self.tr, self.info, 8))
        self.assertEqual(self.sim.active, 7)
        self.assertEqual((r["slot"], r["slot_id"]), (7, 8))
        self.assertEqual(r["slot_eq"]["bands"][0]["fc"], 2200.0)
        self.assertEqual(r["slot_eq"]["preamp"], -2.0)
        known = {s["slot"]: s for s in json.loads(self.bridge.hw_known(self.info))["slots"]}
        self.assertEqual(known[8]["source"], "read")

        # Missing slot on Melody (with distinct serial so shared slot_echo/missing state is isolated)
        mel_sim = self.Sim(active=160, present={0, 1, 2, 3, 4, 5, 6, 160, 161})
        mel_info = self.bridge.hw_identify(0x2972, 0x0126, "SNOWSKY Melody", "FIIO", "MEL-LAZY")
        mel_tr = FakeJavaTransport(mel_sim)
        self.bridge.hw_select(mel_tr, mel_info, 160)
        mr = json.loads(self.bridge.hw_read_slot(mel_tr, mel_info, 163))
        self.assertIsNone(mr["slot_eq"])
        self.assertIn(163, mr["missing"])
        self.assertEqual(mel_sim.active, 160)

        with self.assertRaises(ValueError):
            self.bridge.hw_read_slot(self.tr, self.info, 999)

    def test_ka15_dual_bank_resolve_info_across_read_write_select_rename(self):
        from squigmatch.hwpeq.model import HwBand, HwEq
        self.bridge.eq_history_clear()
        present = {0, 1, 2, 3, 4, 5, 6, 10, 160, 161, 162}
        sim = self.Sim(active=161, present=present, bands=[HwBand("PK", 700.0, 1.5, 1.0)])
        sim.saved[160] = HwEq((HwBand("PK", 400.0, 1.0, 1.0),), 0.0)
        alt_info = self.bridge.hw_identify(0x2972, 0x0104, "FiiO KA15", "FiiO", "KA15-ALT")
        self.assertEqual([s["id"] for s in json.loads(alt_info)["slots"] if s["writable"]], [7, 8, 9])

        # hw_read resolves bank to USERS_B and returns updated slots
        r = json.loads(self.bridge.hw_read(FakeJavaTransport(sim), alt_info))
        self.assertEqual(r["slot"], 161)
        self.assertEqual([s["id"] for s in r["slots"] if s["writable"]], [160, 161, 162])

        # Subsequent hw_identify / hw_rename / hw_select / hw_write see USERS_B even with stale alt_info
        reidentified = json.loads(self.bridge.hw_identify(0x2972, 0x0104, "FiiO KA15", "FiiO", "KA15-ALT"))
        self.assertEqual([s["id"] for s in reidentified["slots"] if s["writable"]], [160, 161, 162])
        names = json.loads(self.bridge.hw_rename(alt_info, 160, "Warm"))
        self.assertEqual(names, {"160": "Warm"})
        sel = json.loads(self.bridge.hw_select(FakeJavaTransport(sim), alt_info, 160))
        self.assertEqual(sel["slot"], 160)

        eq = json.dumps({"preamp": 0.0, "bands": [{"type": "PK", "fc": 100.0, "gain": 2.0, "q": 1.0}]})
        w = json.loads(self.bridge.hw_write(FakeJavaTransport(sim), alt_info, eq, 160, "Monarch → Old Device (USER2)"))
        self.assertTrue(w["verified"], w["diffs"])
        self.assertEqual(w["slot"], 160)
        self.assertEqual([s["id"] for s in w["slots"] if s["writable"]], [160, 161, 162])
        hist = json.loads(self.bridge.eq_history_list())
        self.assertEqual(hist[0]["label"], "Monarch → FiiO KA15 (Warm)")
        self.assertEqual(hist[0]["source"], "device_write")

        # Writing to slot 160 on a USERS_A unit fails and does NOT persist USERS_B bank
        users_a_sim = self.Sim(active=7, present={0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10})
        users_a_info = self.bridge.hw_identify(0x2972, 0x0104, "FiiO KA15", "FiiO", "KA15-USERS-A")
        with self.assertRaises(Exception):
            self.bridge.hw_write(FakeJavaTransport(users_a_sim), users_a_info, eq, 160)
        still_a = json.loads(self.bridge.hw_identify(0x2972, 0x0104, "FiiO KA15", "FiiO", "KA15-USERS-A"))
        self.assertEqual([s["id"] for s in still_a["slots"] if s["writable"]], [7, 8, 9])

    def test_write_history_ignores_failed_verify_and_reset_to_flat(self):
        self.bridge.eq_history_clear()
        eq = json.dumps({"preamp": 0.0, "bands": [{"type": "PK", "fc": 100, "gain": 0.0, "q": 1.0}]})
        self.bridge.hw_write(self.tr, self.info, eq, 7, "Reset to flat")
        self.assertEqual(json.loads(self.bridge.eq_history_list()), [])

        self.sim.tamper = lambda e: type(e)(tuple(b.__class__(b.type, b.fc, b.gain + 1.0, b.q) for b in e.bands),
                                            e.pregain)
        eq2 = json.dumps({"preamp": 0.0, "bands": [{"type": "PK", "fc": 100, "gain": 3.0, "q": 1.0}]})
        w = json.loads(self.bridge.hw_write(self.tr, self.info, eq2, 7, "Bad Write"))
        self.assertFalse(w["verified"])
        self.assertEqual(json.loads(self.bridge.eq_history_list()), [])

    def test_ka15_unpersisted_alt_bank_direct_write_select_read_slot(self):
        from squigmatch.hwpeq.model import HwBand, HwEq
        present = {0, 1, 2, 3, 4, 5, 6, 160, 161, 162, 240}
        # Fresh KA15 unit starting on factory slot 0 (no persisted alt bank yet!)
        sim_w = self.Sim(active=0, present=present, bands=[HwBand("PK", 500.0, 1.0, 1.0)])
        sim_w.saved[160] = HwEq((HwBand("PK", 400.0, 1.0, 1.0),), 0.0)
        info_w = self.bridge.hw_identify(0x2972, 0x0104, "FiiO KA15", "FiiO", "KA15-DIRECT-WRITE")
        eq = json.dumps({"preamp": -1.0, "bands": [{"type": "PK", "fc": 250.0, "gain": 2.0, "q": 1.0}]})
        w = json.loads(self.bridge.hw_write(FakeJavaTransport(sim_w), info_w, eq, 160, "Direct"))
        self.assertTrue(w["verified"], w["diffs"])
        self.assertEqual(w["disabled_slot"], 240)
        self.assertEqual([s["id"] for s in w["slots"] if s["writable"]], [160, 161, 162])

        # Fresh KA15 unit starting on factory slot 0: hw_read_slot(161) and hw_select(162) work before hw_read
        sim_r = self.Sim(active=0, present=present, bands=[HwBand("PK", 500.0, 1.0, 1.0)])
        sim_r.saved[161] = HwEq((HwBand("PK", 800.0, 2.5, 1.0),), -1.0)
        sim_r.saved[162] = HwEq((HwBand("PK", 1200.0, -1.5, 1.0),), 0.0)
        info_r = self.bridge.hw_identify(0x2972, 0x0104, "FiiO KA15", "FiiO", "KA15-DIRECT-READ")
        rs = json.loads(self.bridge.hw_read_slot(FakeJavaTransport(sim_r), info_r, 161))
        self.assertEqual(rs["slot_id"], 161)
        self.assertIsNotNone(rs["slot_eq"])
        self.assertEqual(rs["disabled_slot"], 240)

        sim_s = self.Sim(active=0, present=present, bands=[HwBand("PK", 500.0, 1.0, 1.0)])
        sim_s.saved[162] = HwEq((HwBand("PK", 1200.0, -1.5, 1.0),), 0.0)
        info_s = self.bridge.hw_identify(0x2972, 0x0104, "FiiO KA15", "FiiO", "KA15-DIRECT-SEL")
        sel = json.loads(self.bridge.hw_select(FakeJavaTransport(sim_s), info_s, 162))
        self.assertEqual(sel["slot"], 162)
        self.assertEqual(sel["disabled_slot"], 240)

        # hw_select refuses missing slot (e.g. 160 on a USERS_A unit) instead of returning stale slot
        sim_a = self.Sim(active=7, present={0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10})
        info_a = self.bridge.hw_identify(0x2972, 0x0104, "FiiO KA15", "FiiO", "KA15-REFUSE-SEL")
        with self.assertRaises(Exception):
            self.bridge.hw_select(FakeJavaTransport(sim_a), info_a, 160)


if __name__ == "__main__":
    unittest.main()
