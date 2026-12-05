"""Compare references, squig tilt and the rig converter (engine): the tilt is checked against a line-by-line port of
squig's own JavaScript (HarutoHiroki/PublicGraphTool, assets/js/tool_components/equalizer.js L49-130 and
assets/js/graphtool.js updateDF L1506-1527), written here independently of dsp.py."""
import base64
import json
import math
import tempfile
import unittest
import zlib
from pathlib import Path
from unittest import mock

import numpy as np

from squigmatch import compare, dsp, measurements, rigs
from squigmatch.compare import CompareSet, CurveRef
from squigmatch.dsp import FREQ_GRID

N = FREQ_GRID.size


# ---- squig's JavaScript, ported literally (equalizer.js) ----
def _js_coeffs(kind, freq, q, gain, fs=48000.0):
    freq = max(1e-6, min(freq / fs, 1))
    q = max(1e-4, min(q, 1000))
    gain = max(-40, min(gain, 40))
    w0 = 2 * math.pi * freq
    sin, cos = math.sin(w0), math.cos(w0)
    a = 10 ** (gain / 40)
    alpha = sin / (2 * q)
    if kind == "PK":
        a0, a1, a2 = 1 + alpha / a, -2 * cos, 1 - alpha / a
        b0, b1, b2 = 1 + alpha * a, -2 * cos, 1 - alpha * a
    else:
        am = 2 * math.sqrt(a) * alpha
        if kind == "LSQ":
            a0 = (a + 1) + (a - 1) * cos + am
            a1 = -2 * ((a - 1) + (a + 1) * cos)
            a2 = (a + 1) + (a - 1) * cos - am
            b0 = a * ((a + 1) - (a - 1) * cos + am)
            b1 = 2 * a * ((a - 1) - (a + 1) * cos)
            b2 = a * ((a + 1) - (a - 1) * cos - am)
        else:
            a0 = (a + 1) - (a - 1) * cos + am
            a1 = 2 * ((a - 1) - (a + 1) * cos)
            a2 = (a + 1) - (a - 1) * cos - am
            b0 = a * ((a + 1) + (a - 1) * cos + am)
            b1 = -2 * a * ((a - 1) + (a + 1) * cos)
            b2 = a * ((a + 1) + (a - 1) * cos - am)
    return 1.0, a1 / a0, a2 / a0, b0 / a0, b1 / a0, b2 / a0


def _js_gains(freqs, coeffs, fs=48000.0):
    g = np.zeros(len(freqs))
    for a0, a1, a2, b0, b1, b2 in coeffs:
        for j, f in enumerate(freqs):
            w = 2 * math.pi * f / fs
            phi = 4 * math.sin(w / 2) ** 2
            g[j] += (10 * math.log10((b0 + b1 + b2) ** 2 + (b0 * b2 * phi - (b1 * (b0 + b2) + 4 * b0 * b2)) * phi)
                     - 10 * math.log10((a0 + a1 + a2) ** 2 + (a0 * a2 * phi - (a1 * (a0 + a2) + 4 * a0 * a2)) * phi))
    return g


def js_update_df(freqs, boost, tilt, ear, treble):
    """graphtool.js updateDF L1513-1528 on a flat 0 dB target."""
    filters = [("LSQ", 105, 0.707, boost), ("PK", 2750, 1, ear), ("HSQ", 2500, 0.42, treble)]
    coeffs = [_js_coeffs(k, f, q, g) for k, f, q, g in filters if g]     # equalizer.js L205: `!f.gain` is dropped
    return _js_gains(freqs, coeffs) + np.array([tilt * math.log2(f) for f in freqs])


def meas(db, label="m", rig="711", base="https://rev.test/data/", file=""):
    db = np.asarray(db, float) * np.ones(N)
    return measurements.Measurement(spl=db, valid=np.ones(N, bool), label=label, model=label, rig=rig, base_url=base,
                                    file=file or label)


def tref(i, **kw):
    return CurveRef(id=f"t{i}", kind="target", label=kw.pop("label", f"Target {i}"), name=kw.pop("name", f"Target {i}"),
                    base_url="https://rev.test/data/", rig=kw.pop("rig", "711"), **kw)


def mref(i, **kw):
    return CurveRef(id=f"c{i}", kind="measurement", label=f"Curve {i}", base_url="https://rev.test/data/",
                    model=f"Model {i}", file=f"Model {i}", rig=kw.pop("rig", "711"), **kw)


class Tilt(unittest.TestCase):
    CASES = [(8, -0.8, 0, 0), (0, -0.8, 0, 0), (0, 0, 3, 0), (0, 0, 0, 5), (2.5, 1.2, -1.5, 4), (-6, 3.5, 4.0, -10)]

    def test_matches_squig_javascript_port(self):
        for boost, tilt, ear, treble in self.CASES:
            with self.subTest(boost=boost, tilt=tilt, ear=ear, treble=treble):
                t = {"tilt_db_oct": tilt, "bass_db": boost, "treble_db": treble, "ear_db": ear}
                want = js_update_df(FREQ_GRID, boost, tilt, ear, treble)
                np.testing.assert_allclose(compare.tilt_response_db(t), want, atol=1e-6)

    def test_pure_tilt_is_tilt_times_log2_f(self):
        got = compare.tilt_response_db({"tilt_db_oct": -0.8})
        np.testing.assert_allclose(got, -0.8 * np.log2(FREQ_GRID), atol=1e-12)
        self.assertAlmostEqual(float(got[-1] - got[0]), -0.8 * math.log2(1000), places=9)

    def test_flat_tilt_is_zero_and_inactive(self):
        self.assertFalse(compare.tilt_active(compare.default_tilt()))
        np.testing.assert_allclose(compare.tilt_response_db(compare.default_tilt()), 0.0, atol=1e-12)

    def test_it_differs_from_matchs_preference_layer(self):
        """prefs.py (Match) builds exportable shelves pivoting at 1 kHz: not the same curve, on purpose."""
        from squigmatch import prefs
        mine = compare.tilt_response_db({"tilt_db_oct": -0.8, "ear_db": 3.0, "treble_db": 4.0})
        match = prefs.preference_contour_db(prefs.Preferences(-0.8, 0.0, 4.0, 3.0))
        mine = mine - dsp.level_at(mine, 1000.0)
        self.assertGreater(float(np.max(np.abs(mine - match))), 0.5)

    def test_ranges_clean_and_patch(self):
        self.assertEqual(compare.clean_tilt({"tilt_db_oct": 99, "bass_db": "x", "bogus": 1})["tilt_db_oct"], 4.0)
        self.assertEqual(compare.clean_tilt({"bass_db": "x"})["bass_db"], 0.0)
        s = CompareSet()
        s.apply_patch({"tilt": {"tilt_db_oct": -0.8, "bass_db": 6}})
        self.assertEqual((s.tilt["tilt_db_oct"], s.tilt["bass_db"], s.tilt["ear_db"]), (-0.8, 6.0, 0.0))
        with self.assertRaises(ValueError):
            s.apply_patch({"tilt": {"treble_db": 40}})
        self.assertEqual(s.tilt["bass_db"], 6.0)                                      # nothing changed by the bad patch
        s.apply_patch({"tilt": {"reset": True}})
        self.assertFalse(compare.tilt_active(s.tilt))

    def test_label(self):
        self.assertEqual(compare.tilt_label({"tilt_db_oct": -0.8}), "tilt −0.8")
        self.assertEqual(compare.tilt_label({"tilt_db_oct": -0.8, "bass_db": 8, "ear_db": 1}), "tilt −0.8, bass +8, ear +1")
        self.assertEqual(compare.tilt_label(compare.default_tilt()), "")


class References(unittest.TestCase):
    def sets(self):
        s = CompareSet()
        s.add(mref(1))
        s.add_reference(tref(1, label="JM-1 DF", name="JM-1 DF"))
        return s

    def test_references_are_a_separate_list_with_their_own_colours(self):
        s = self.sets()
        self.assertEqual([c.id for c in s.curves], ["c1"])
        self.assertEqual([c.id for c in s.references], ["t1"])
        self.assertIn(s.references[0].colour, compare.REF_PALETTE)
        self.assertNotIn(s.curves[0].colour, compare.REF_PALETTE)

    def test_cap_of_four_and_no_duplicates(self):
        s = CompareSet()
        for i in range(4):
            s.add_reference(tref(i))
        self.assertIs(s.add_reference(tref(2)), s.references[2])       # the same curve again is not a fifth
        with self.assertRaisesRegex(ValueError, "Up to 4"):
            s.add_reference(tref(9))
        self.assertEqual(len({r.colour for r in s.references}), 4)

    def test_clear_leaves_references_and_baseline_is_never_a_reference_unless_chosen(self):
        s = self.sets()
        self.assertIsNone(s.baseline_id)
        s.clear(keep_pinned=False)
        self.assertEqual(len(s.references), 1)
        s.apply_patch({"baseline_id": "t1"})
        self.assertEqual(s.baseline_id, "t1")
        s.remove_reference("t1")
        self.assertIsNone(s.baseline_id)
        with self.assertRaises(ValueError):
            s.remove_reference("t1")

    def test_ids_never_collide_across_the_two_lists(self):
        s = CompareSet()
        s.add_reference(tref(1))
        s.add(CurveRef(id="t1", kind="measurement", model="x", file="x", base_url="b"))
        self.assertNotEqual(s.curves[0].id, "t1")

    def test_a_local_file_cannot_be_a_reference(self):
        with self.assertRaises(ValueError):
            CompareSet().add_reference(CurveRef(id="l", kind="local", name="f"))

    def test_patch_edits_reference_fields(self):
        s = self.sets()
        s.apply_patch({"references": {"t1": {"hidden": True, "colour": "#112233", "offset_db": 2}}})
        self.assertTrue(s.references[0].hidden)
        self.assertEqual(s.references[0].colour, "#112233")
        with self.assertRaises(ValueError):
            s.apply_patch({"references": {"nope": {"hidden": True}}})

    def test_render_draws_references_dashed_normalised_and_tilted(self):
        s = self.sets()
        s.apply_patch({"tilt": {"tilt_db_oct": -0.8}})
        loaded = {"c1": meas(5.0), "t1": meas(0.0, rig="711")}
        r = compare.render(s, loaded)
        by = {x["id"]: x for x in r["series"]}
        self.assertFalse(by["c1"]["dashed"])
        self.assertTrue(by["t1"]["dashed"] and by["t1"]["reference"])
        self.assertEqual(by["t1"]["label"], "Target 1 (tilt −0.8)".replace("Target 1", "JM-1 DF"))
        self.assertEqual(by["t1"]["tilt"], "tilt −0.8")
        self.assertEqual(by["c1"]["tilt"], "")                                  # a measurement is never tilted
        db = np.array(by["t1"]["db"], float)
        self.assertAlmostEqual(float(dsp.band_mean(db, 300.0, 3000.0)), 0.0, places=1)       # normalised like the others
        want = -0.8 * (np.log2(FREQ_GRID) - np.log2(FREQ_GRID[(FREQ_GRID >= 300) & (FREQ_GRID <= 3000)]).mean())
        np.testing.assert_allclose(db, want, atol=0.01)
        self.assertEqual(by["c1"]["db"][0], by["c1"]["db"][-1])

    def test_references_do_not_change_the_range_when_hidden(self):
        s = self.sets()
        s.apply_patch({"tilt": {"tilt_db_oct": -4}, "references": {"t1": {"hidden": True}}})
        r = compare.render(s, {"c1": meas(0.0), "t1": meas(0.0)})
        self.assertLess(r["y_range"][1] - r["y_range"][0], 40)

    def test_missing_reference_is_listed(self):
        r = compare.render(self.sets(), {"c1": meas(0.0)})
        self.assertEqual(r["missing"], ["t1"])

    def test_tilt_applies_to_compared_target_curves_too(self):
        s = CompareSet()
        s.add(tref(1))
        s.apply_patch({"tilt": {"bass_db": 8}})
        db = np.array(compare.render(s, {"t1": meas(0.0)})["series"][0]["db"], float)
        self.assertGreater(db[0] - db[-1], 5)


class ShareAndStore(unittest.TestCase):
    def test_sm2_round_trips_references_and_tilt(self):
        s = CompareSet()
        s.add(mref(1))
        s.add_reference(tref(1, label="JM-1 DF", name="JM-1 DF"))
        s.apply_patch({"tilt": {"tilt_db_oct": -0.8, "bass_db": 8}, "baseline_id": "t1"})
        code = compare.encode_share(s)
        self.assertTrue(code.startswith("sm2:"))
        back = compare.decode_share(code)
        self.assertEqual(back.to_dict(), s.to_dict())
        self.assertEqual(back.baseline_id, "t1")

    def test_sm1_codes_still_decode(self):
        d = CompareSet()
        d.add(mref(1))
        old = d.to_dict()
        del old["references"], old["tilt"]
        raw = json.dumps({"v": 1, "set": old}, separators=(",", ":"))
        code = "sm1:" + base64.urlsafe_b64encode(zlib.compress(raw.encode(), 9)).decode().rstrip("=")
        got = compare.decode_share(code)
        self.assertEqual([c.id for c in got.curves], ["c1"])
        self.assertEqual(got.references, [])
        self.assertFalse(compare.tilt_active(got.tilt))

    def test_a_version_that_does_not_match_its_prefix_is_refused(self):
        raw = json.dumps({"v": 2, "set": {}})
        with self.assertRaises(ValueError):
            compare.decode_share("sm1:" + base64.urlsafe_b64encode(zlib.compress(raw.encode())).decode().rstrip("="))

    def test_saved_sets_keep_references_and_tilt(self):
        with tempfile.TemporaryDirectory() as d:
            store = compare.SetStore(Path(d) / "sets.json")
            s = CompareSet()
            s.add_reference(tref(1))
            s.apply_patch({"tilt": {"ear_db": 2}})
            row = store.save("x", s)
            got = store.load(row["id"])
            self.assertEqual(len(got.references), 1)
            self.assertEqual(got.tilt["ear_db"], 2.0)

    def test_hostile_references_are_dropped(self):
        d = CompareSet().to_dict()
        d["references"] = [tref(i).to_dict() for i in range(9)] + [{"id": "x", "kind": "local"}, 5, None]
        d["tilt"] = {"tilt_db_oct": "NaN", "bass_db": 1e9}
        s = CompareSet.from_dict(d)
        self.assertEqual(len(s.references), compare.MAX_REFERENCES)
        self.assertEqual(s.tilt["bass_db"], 15.0)
        self.assertEqual(s.tilt["tilt_db_oct"], 0.0)


class RigsInCompare(unittest.TestCase):
    """A target curve's rig never warns or blocks; only IEM measurement vs measurement does."""

    def setUp(self):
        self._d = tempfile.TemporaryDirectory()
        base = Path(self._d.name)
        self._p = [mock.patch.object(rigs, "_user_file", lambda: base / rigs.USER_FILE_NAME),
                   mock.patch.object(rigs, "_ack_file", lambda: base / rigs.ACK_FILE_NAME)]
        for p in self._p:
            p.start()

    def tearDown(self):
        for p in self._p:
            p.stop()
        self._d.cleanup()

    def install(self, db=3.0):
        freqs = [20 * 2 ** (i / 2) for i in range(21)]
        rigs.install_converter({"source": "test", "freqs": freqs, "db": [db] * len(freqs)}, True)

    def test_target_on_another_rig_without_a_converter_is_used_as_is_with_a_note(self):
        s = CompareSet()
        s.add(mref(1, rig="711"))
        s.add_reference(tref(1, rig="5128", label="JM-1 DF", name="JM-1 DF"))
        r = compare.render(s, {"c1": meas(0.0, rig="711"), "t1": meas(0.0, rig="5128")})
        self.assertEqual(r["rig_warning"], "")
        self.assertEqual(r["notes"], ["JM-1 DF is a 5128 target; shown as-is on 711 measurements."])
        self.assertEqual(r["series"][1]["converted"], "")

    def test_target_is_converted_when_a_converter_is_installed(self):
        self.install(3.0)
        s = CompareSet()
        s.add(mref(1, rig="711"))
        s.add_reference(tref(1, rig="5128"))
        r = compare.render(s, {"c1": meas(0.0, rig="711"), "t1": meas([0.0] * 250 + [10.0] * 250, rig="5128")})
        t = r["series"][1]
        self.assertEqual(t["converted"], "5128→711")
        self.assertEqual(r["notes"], [])
        self.assertEqual(r["rig_warning"], "")

    def test_two_iem_measurements_still_warn(self):
        s = CompareSet()
        s.add(mref(1, rig="711"))
        s.add(mref(2, rig="5128"))
        r = compare.render(s, {"c1": meas(0.0, rig="711"), "c2": meas(0.0, rig="5128")})
        self.assertIn("different rigs", r["rig_warning"])
        self.install()
        r = compare.render(s, {"c1": meas(0.0, rig="711"), "c2": meas(0.0, rig="5128")})
        self.assertEqual({x["converted"] for x in r["series"]}, {"", "5128→711"})

    def test_a_headphone_rig_is_never_converted_with_the_711_curve(self):
        self.install()
        s = CompareSet()
        s.add(mref(1, rig="711"))
        s.add(mref(2, rig="GRAS"))
        r = compare.render(s, {"c1": meas(0.0, rig="711"), "c2": meas(0.0, rig="GRAS")})
        self.assertEqual({x["converted"] for x in r["series"]}, {""})

    def test_target_curve_state_never_blocks(self):
        comp, note, badge = rigs.target_curve_state("711", "5128")
        self.assertTrue(note and not badge and not comp.any())
        self.assertEqual(rigs.target_curve_state("711", "unknown")[1:], ("", ""))
        self.install(2.0)
        comp, note, badge = rigs.target_curve_state("711", "5128")
        self.assertEqual((note, badge), ("", "converted 5128→711"))
        self.assertAlmostEqual(float(comp[0]), -2.0)                                  # 5128 target to 711: minus the curve
        self.assertEqual(rigs.target_curve_state("711", "GRAS")[2], "")


class Converter(unittest.TestCase):
    def setUp(self):
        self._d = tempfile.TemporaryDirectory()
        base = Path(self._d.name)
        self._p = [mock.patch.object(rigs, "_user_file", lambda: base / rigs.USER_FILE_NAME),
                   mock.patch.object(rigs, "_ack_file", lambda: base / rigs.ACK_FILE_NAME)]
        for p in self._p:
            p.start()

    def tearDown(self):
        for p in self._p:
            p.stop()
        self._d.cleanup()

    GOOD = {"source": "x", "freqs": [20, 50, 100, 200, 500, 1000, 5000, 10000, 20000], "db": [0, 0, 0, 0, 0, 1, 4, 5, 3]}

    def test_validation_messages(self):
        bad = [([1, 2], "JSON object"), ({"freqs": [1]}, "lists"), ({"freqs": [1, 2], "db": [1]}, "must match"),
               ({"freqs": [20, 50], "db": [0, 0]}, "between"),
               ({**self.GOOD, "db": [0] * 8 + [float("nan")]}, "finite"),
               ({**self.GOOD, "freqs": [20, 50, 50, 200, 500, 1000, 5000, 10000, 20000]}, "increasing"),
               ({**self.GOOD, "freqs": [200, 500, 1000, 2000, 3000, 4000, 5000, 6000, 8000]}, "cover"),
               ({**self.GOOD, "db": [0, 0, 0, 0, 0, 1, 4, 90, 3]}, "realistic"),
               ({**self.GOOD, "db": ["a"] * 9}, "finite")]
        for data, msg in bad:
            with self.subTest(msg=msg):
                with self.assertRaisesRegex(ValueError, msg):
                    rigs.validate_compensation(data)

    def test_import_needs_the_acknowledgement_then_works_and_is_remembered(self):
        self.assertFalse(rigs.compensation_available())
        with self.assertRaisesRegex(ValueError, "confirm"):
            rigs.install_converter(self.GOOD, False)
        self.assertFalse(rigs.compensation_available())                              # nothing was saved
        rigs.install_converter_text(json.dumps(self.GOOD), True)
        self.assertTrue(rigs.compensation_available())
        info = rigs.converter_info()
        self.assertEqual((info["installed"], info["acknowledged"], info["points"]), (True, True, 9))
        self.assertIn("rough matching", info["ack_text"])
        c = rigs.compensation_db("711", "5128")
        self.assertAlmostEqual(float(np.interp(math.log2(5000), dsp.LOG2_GRID, c)), 4.0, places=1)
        np.testing.assert_allclose(rigs.compensation_db("5128", "711"), -c)

    def test_invalid_json_and_remove(self):
        with self.assertRaisesRegex(ValueError, "valid JSON"):
            rigs.install_converter_text("{nope", True)
        rigs.install_converter(self.GOOD, True)
        self.assertTrue(rigs.remove_converter())
        self.assertFalse(rigs.compensation_available())
        self.assertFalse(rigs.acknowledged())
        self.assertFalse(rigs.remove_converter())
        self.assertFalse(rigs.converter_info()["installed"])

    def test_the_saved_file_is_what_the_old_loader_reads(self):
        p = rigs.install_converter(self.GOOD, True)
        d = json.loads(Path(p).read_text(encoding="utf-8"))
        self.assertEqual(d["freqs"][0], 20)
        self.assertEqual(len(d["db"]), 9)


class Segregation(unittest.TestCase):
    def test_rig_conversion_and_delta_curves_are_not_targets(self):
        from squigmatch import target_curves as tc
        for name in ("711 to 5128", "5128 to 711 (DD Bass)"):
            self.assertTrue(tc.is_rig_conversion(name), name)
        groups = [("Targets", ["JM-1 DF", "711 to 5128", "Harman IE 2019v2"]), ("Δ Deltas", ["JM-1 minus Harman"])]
        names = [n for _g, n in tc.usable_targets(groups)]
        self.assertEqual(names, ["JM-1 DF", "Harman IE 2019v2"])


if __name__ == "__main__":
    unittest.main()
