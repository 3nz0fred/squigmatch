"""Compare engine (squigmatch/compare.py, loudness.py): golden vectors worked out by hand or by running CrinGraph's own
JavaScript (see the provenance comments), plus the share codes, CSV and saved sets."""
import base64
import csv
import io
import json
import tempfile
import unittest
import zlib
from pathlib import Path
from unittest import mock

import numpy as np

from squigmatch import compare, dsp, loudness, measurements, rigs
from squigmatch.compare import CompareSet, CurveRef
from squigmatch.dsp import FREQ_GRID

N = FREQ_GRID.size
AMP2_DB = 20 * np.log10(2.0)   # 6.0206 dB: an amplitude of exactly 2


def meas(db, label="m", rig="711", channels=None, names=None, base="https://rev.test/data/", file="", model=""):
    db = np.asarray(db, float) * np.ones(N)
    return measurements.Measurement(spl=db, valid=np.ones(N, bool), label=label, model=model or label, rig=rig,
                                    base_url=base, file=file or label, channels_db=channels, channel_names=names)


def ref(i, **kw):
    return CurveRef(id=f"c{i}", kind=kw.pop("kind", "measurement"), label=kw.pop("label", f"Curve {i}"),
                    base_url=kw.pop("base_url", "https://rev.test/data/"), model=f"Model {i}", file=f"Model {i}", **kw)


class Channels(unittest.TestCase):
    def test_average_is_in_linear_amplitude_not_db(self):
        # 20*log10((1 + 2) / 2) = 3.5218; the dB mean (3.0103) is what the old averaging gave
        got = compare.linear_mean_db([np.zeros(3), np.full(3, AMP2_DB)])
        np.testing.assert_allclose(got, 20 * np.log10(1.5), atol=1e-9)
        self.assertAlmostEqual(float(got[0]), 3.521825, places=5)

    def test_left_right_and_average_views(self):
        chans = [np.zeros(N), np.full(N, AMP2_DB)]
        avg, ok = compare.channel_view(chans, ["L", "R"], "avg")
        self.assertTrue(ok)
        self.assertAlmostEqual(float(avg[0]), 3.521825, places=5)
        self.assertAlmostEqual(float(compare.channel_view(chans, ["L", "R"], "L")[0][0]), 0.0, places=9)
        self.assertAlmostEqual(float(compare.channel_view(chans, ["L", "R"], "R")[0][0]), AMP2_DB, places=9)

    def test_seatings_average_per_side_and_overall(self):
        chans = [np.zeros(N), np.zeros(N), np.full(N, AMP2_DB)]       # L1, L2, R1
        names = ["L1", "L2", "R1"]
        # all three: 20*log10((1 + 1 + 2) / 3); left alone: 0 dB
        self.assertAlmostEqual(float(compare.channel_view(chans, names, "avg")[0][0]), 20 * np.log10(4 / 3), places=9)
        self.assertAlmostEqual(float(compare.channel_view(chans, names, "L")[0][0]), 0.0, places=9)

    def test_one_file_falls_back_and_says_so(self):
        db, ok = compare.channel_view([np.full(N, 3.0)], [""], "L")
        self.assertFalse(ok)
        self.assertEqual(float(db[0]), 3.0)
        db, ok = compare.channel_view(None, None, "R", spl=np.full(N, 7.0))
        self.assertFalse(ok)
        self.assertEqual(float(db[0]), 7.0)
        # only a left file exists: asking for R gives what there is, and the switch stays disabled
        db, ok = compare.channel_view([np.zeros(N), np.zeros(N)], ["L1", "L2"], "R")
        self.assertFalse(ok)


class Normalise(unittest.TestCase):
    CURVE = 80.0 + 3.0 * np.log2(FREQ_GRID / 1000.0)

    def test_band_mean_is_zero(self):
        out = compare.normalise(self.CURVE, None, "band")
        self.assertAlmostEqual(dsp.band_mean(out, 300, 3000), 0.0, places=9)
        np.testing.assert_allclose(out - self.CURVE, (out - self.CURVE)[0], atol=1e-9)   # shape untouched

    def test_band_mean_uses_only_valid_points(self):
        valid = np.ones(N, bool)
        valid[FREQ_GRID > 1000] = False
        y = np.where(FREQ_GRID > 1000, 500.0, 10.0)
        self.assertAlmostEqual(dsp.band_mean(compare.normalise(y, valid, "band"), 300, 1000), 0.0, places=9)

    def test_hz_mode_puts_that_frequency_at_zero(self):
        out = compare.normalise(self.CURVE, None, "hz", hz=2000.0)
        self.assertAlmostEqual(dsp.level_at(out, 2000.0), 0.0, places=9)
        self.assertGreater(dsp.level_at(out, 10000.0), 5.0)    # +3 dB/oct tilt: 2.3 octaves above is ~ +7

    def test_phon_matches_cringraph_find_offset(self):
        # Provenance: the numbers below were produced by running CrinGraph's own code (graphtool.js, master as of
        # 2026-12-05, lines 628-697: iso223_params, free_field, init_normalize, find_offset) under node, with
        # f_values = 20 * 1000^(i/499) (= dsp.FREQ_GRID) and the curve given in each comment, target as stated.
        f = FREQ_GRID
        cases = [
            (np.zeros(N), 60, 62.20389425795453),                                   # flat 0 dB, 60 phon
            (np.zeros(N), 40, 42.935673305562126),                                  # flat 0 dB, 40 phon
            (-3 * np.log2(f / 1000), 60, 59.38832119047157),                         # -3 dB/oct tilt about 1 kHz
            (8 * np.exp(-(np.log2(f / 3000) / 0.5) ** 2), 70, 71.15500574734602),    # 8 dB bump at 3 kHz
        ]
        for db, target, expected in cases:
            self.assertAlmostEqual(loudness.find_offset(f, db, target), expected, places=6)
        out = compare.normalise(np.zeros(N), None, "phon", phon=60.0)
        self.assertAlmostEqual(float(out[0]), 62.20389425795453, places=6)

    def test_phon_offset_is_level_invariant_in_the_result(self):
        a = compare.normalise(self.CURVE, None, "phon", phon=60)
        b = compare.normalise(self.CURVE + 17.0, None, "phon", phon=60)
        np.testing.assert_allclose(a, b, atol=0.02)

    def test_unknown_mode_is_refused(self):
        with self.assertRaises(ValueError):
            compare.normalise(self.CURVE, None, "sone")


class Baseline(unittest.TestCase):
    def test_baseline_becomes_zero_and_others_are_the_difference(self):
        series = [{"id": "a", "db": np.full(N, 5.0)}, {"id": "b", "db": np.full(N, 8.0)}, {"id": "c", "db": np.full(N, 1.0)}]
        out = compare.apply_baseline(series, "a")
        self.assertTrue(np.all(out[0]["db"] == 0))
        np.testing.assert_allclose(out[1]["db"], 3.0)
        np.testing.assert_allclose(out[2]["db"], -4.0)
        self.assertEqual(series[0]["db"][0], 5.0)     # the input is not changed
        self.assertEqual(compare.apply_baseline(series, None)[1]["db"][0], 8.0)


class Imbalance(unittest.TestCase):
    def pair(self, bump_db, lo=300.0, hi=3000.0):
        left = np.zeros(N)
        right = np.where((FREQ_GRID >= lo) & (FREQ_GRID <= hi), -bump_db, 0.0)
        return left, right

    def test_a_big_midrange_difference_is_flagged(self):
        # 3 dB over 300-3000 Hz = about 167 grid points: score = 3 * 167 * (480 / 500) / 50 = 9.6 > 5
        res = compare.imbalance(*self.pair(3.0))
        self.assertTrue(res["flag"])
        self.assertAlmostEqual(res["worst_db"], 3.0, places=6)
        self.assertGreaterEqual(res["lo_hz"], 295.0)
        self.assertLessEqual(res["hi_hz"], 3050.0)
        self.assertAlmostEqual(res["score"], 3.0 * np.sum((FREQ_GRID >= 300) & (FREQ_GRID <= 3000)) * 0.96 / 50, delta=0.05)

    def test_a_small_difference_is_not(self):
        res = compare.imbalance(*self.pair(1.0))      # score 3.2 < 5
        self.assertFalse(res["flag"])
        self.assertAlmostEqual(res["worst_db"], 1.0, places=6)

    def test_either_channel_louder_counts(self):
        left, right = self.pair(3.0)
        self.assertEqual(compare.imbalance(left, right)["flag"], compare.imbalance(right, left)["flag"])

    def test_the_same_difference_above_10_khz_counts_for_less(self):
        # the weight falls as 1/sqrt(1 + (f/10k)^6): the same 3 dB over 12-20 kHz stays below the threshold
        self.assertFalse(compare.imbalance(*self.pair(3.0, 12000.0, 20000.0))["flag"])

    def test_identical_channels_have_no_region(self):
        res = compare.imbalance(np.zeros(N), np.zeros(N))
        self.assertEqual((res["flag"], res["worst_db"], res["lo_hz"], res["hi_hz"]), (False, 0.0, None, None))


class Set(unittest.TestCase):
    def test_colours_are_assigned_from_the_palette_and_reused_when_freed(self):
        s = CompareSet()
        for i in range(3):
            s.add(ref(i))
        self.assertEqual([c.colour for c in s.curves], list(compare.PALETTE[:3]))
        s.remove("c0")
        s.add(ref(9))
        self.assertEqual(s.get("c9").colour, compare.PALETTE[0])
        self.assertEqual(len(set(compare.PALETTE)), 10)

    def test_adding_the_same_curve_twice_returns_the_first(self):
        s = CompareSet()
        a = s.add(ref(1))
        self.assertIs(s.add(ref(1, label="again")), a)
        self.assertEqual(len(s.curves), 1)

    def test_clear_keeps_pinned_and_forgets_a_baseline_that_went(self):
        s = CompareSet()
        for i in range(3):
            s.add(ref(i))
        s.apply_patch({"curves": {"c1": {"pinned": True}}, "baseline_id": "c0"})
        self.assertEqual(s.clear(keep_pinned=True), 2)
        self.assertEqual([c.id for c in s.curves], ["c1"])
        self.assertIsNone(s.baseline_id)
        self.assertEqual(s.clear(keep_pinned=False), 1)

    def test_a_bad_patch_changes_nothing(self):
        s = CompareSet()
        s.add(ref(1))
        for bad in ({"channel": "mid"}, {"norm": {"mode": "sone"}}, {"smoothing_oct": 0.5}, {"baseline_id": "nope"},
                    {"curves": {"c1": {"offset_db": 1e9}}}, {"curves": {"zz": {"hidden": True}}},
                    {"curves": {"c1": {"colour": "red"}}}):
            with self.subTest(bad=bad):
                with self.assertRaises(ValueError):
                    s.apply_patch({"smoothing_oct": 1 / 6, **bad})
                self.assertEqual((s.smoothing_oct, s.channel), (0.0, "avg"))
        s.apply_patch({"smoothing_oct": 1 / 6, "channel": "L", "norm": {"mode": "hz", "hz": 1000},
                       "curves": {"c1": {"offset_db": -2.5, "hidden": True, "colour": "#112233"}}})
        self.assertEqual((s.smoothing_oct, s.channel, s.norm["mode"], s.norm["hz"]), (1 / 6, "L", "hz", 1000.0))
        self.assertEqual((s.get("c1").offset_db, s.get("c1").hidden, s.get("c1").colour), (-2.5, True, "#112233"))

    def test_from_dict_drops_junk_and_defaults_bad_settings(self):
        s = CompareSet.from_dict({"curves": [{"id": "a", "kind": "measurement", "offset_db": "x", "colour": "nope"},
                                             {"id": "a", "kind": "measurement"}, {"kind": "target"}, "junk",
                                             {"id": "b", "kind": "weird"}],
                                  "norm": {"mode": "x", "hz": 1e9}, "smoothing_oct": "?", "channel": "?", "baseline_id": "zz"})
        self.assertEqual([c.id for c in s.curves], ["a"])
        self.assertEqual(s.curves[0].offset_db, 0.0)
        self.assertEqual(s.curves[0].colour, compare.PALETTE[0])
        self.assertEqual((s.norm["mode"], s.channel, s.smoothing_oct, s.baseline_id), ("band", "avg", 0.0, None))
        with self.assertRaises(ValueError):
            CompareSet.from_dict([])


class Render(unittest.TestCase):
    def two(self, **kw):
        s = CompareSet()
        s.add(ref(1))
        s.add(ref(2))
        loaded = {"c1": meas(80.0, "one", **kw), "c2": meas(70.0 + 2 * np.log2(FREQ_GRID / 1000), "two", **kw)}
        return s, loaded

    def test_band_normalisation_and_offset(self):
        s, loaded = self.two()
        s.apply_patch({"curves": {"c2": {"offset_db": 2.0}}})
        r = compare.render(s, loaded)
        self.assertEqual([x["id"] for x in r["series"]], ["c1", "c2"])
        self.assertEqual(len(r["freqs"]), N)
        a, b = (np.asarray(x["db"]) for x in r["series"])
        np.testing.assert_allclose(a, 0.0, atol=1e-3)
        self.assertAlmostEqual(dsp.band_mean(b, 300, 3000), 2.0, places=2)     # normalised to 0, then +2 dB

    def test_unmeasured_points_are_not_drawn_and_a_stray_point_does_not_set_the_range(self):
        s, loaded = self.two()
        loaded["c1"].valid[-10:] = False                 # the file stops short of 20 kHz
        loaded["c2"].spl[-1] -= 48.0                     # a bogus last point, as some squig files have (EA500)
        r = compare.render(s, loaded)
        a, b = (x["db"] for x in r["series"])
        self.assertTrue(all(v is None for v in a[-10:]))
        self.assertIsNotNone(a[-11])
        self.assertIsNotNone(b[-1])                      # still drawn: it runs off the bottom edge
        lo, hi = r["y_range"]
        self.assertEqual((lo, hi), compare._nice_range([np.asarray(b[:-1], float), np.zeros(N - 10)]))
        self.assertGreater(lo, b[-1])

    def test_baseline_makes_it_flat_and_the_others_the_difference(self):
        s, loaded = self.two()
        s.apply_patch({"baseline_id": "c2"})
        r = compare.render(s, loaded)
        a, b = (np.asarray(x["db"]) for x in r["series"])
        np.testing.assert_allclose(b, 0.0, atol=1e-3)
        flat = compare.normalise(loaded["c1"].spl, None, "band") - compare.normalise(loaded["c2"].spl, None, "band")
        np.testing.assert_allclose(a, flat, atol=1e-3)
        self.assertEqual(r["baseline_id"], "c2")
        self.assertEqual(r["y_center"], 0.0)

    def test_phon_centres_the_axis_on_the_phon_value(self):
        s, loaded = self.two()
        s.apply_patch({"norm": {"mode": "phon", "phon": 60}})
        r = compare.render(s, loaded)
        self.assertEqual(r["y_center"], 60.0)
        lo, hi = r["y_range"]
        self.assertTrue(lo < 60 < hi)
        self.assertGreater(np.mean(r["series"][0]["db"]), 55)

    def test_smoothing_is_display_only_and_missing_curves_are_listed(self):
        s, loaded = self.two()
        ripple = loaded["c1"].spl + np.where(np.arange(N) % 2 == 0, 1.0, -1.0)
        loaded["c1"] = meas(ripple, "one")
        raw = np.asarray(compare.render(s, loaded)["series"][0]["db"])
        s.apply_patch({"smoothing_oct": 1 / 3})
        smooth = np.asarray(compare.render(s, loaded)["series"][0]["db"])
        self.assertLess(np.std(smooth), np.std(raw) * 0.2)
        del loaded["c2"]
        r = compare.render(s, loaded)
        self.assertEqual((len(r["series"]), r["missing"]), (1, ["c2"]))

    def test_targets_are_dashed_and_accept_a_bare_array(self):
        s = CompareSet()
        s.add(ref(1))
        s.add(CurveRef(id="t", kind="target", name="Harman", label="Harman", rig="711"))
        r = compare.render(s, {"c1": meas(80.0), "t": np.linspace(70, 60, N)})
        self.assertEqual([x["dashed"] for x in r["series"]], [False, True])

    def test_hidden_curves_do_not_set_the_range(self):
        s, loaded = self.two()
        loaded["c2"] = meas(np.where(FREQ_GRID > 8000, 200.0, 80.0), "loud")
        s.apply_patch({"curves": {"c2": {"hidden": True}}})
        r = compare.render(s, loaded)
        self.assertLess(r["y_range"][1], 30)
        self.assertTrue(r["series"][1]["hidden"])

    def test_left_and_right_files_give_a_channel_view_and_an_imbalance(self):
        left = np.zeros(N)
        right = np.where((FREQ_GRID >= 300) & (FREQ_GRID <= 3000), -3.0, 0.0)
        s = CompareSet()
        s.add(ref(1))
        loaded = {"c1": meas(-1.5, "x", channels=[left, right], names=["L", "R"])}
        r = compare.render(s, loaded)
        self.assertTrue(r["series"][0]["channels_available"])
        self.assertTrue(r["series"][0]["imbalance"]["flag"])
        s.apply_patch({"channel": "L"})
        db_l = np.asarray(compare.render(s, loaded)["series"][0]["db"])
        s.apply_patch({"channel": "R"})
        db_r = np.asarray(compare.render(s, loaded)["series"][0]["db"])
        self.assertGreater(float(np.max(np.abs(db_l - db_r))), 1.0)

    def test_rig_warning_and_conversion_only_with_a_compensation_curve(self):
        s = CompareSet()
        s.add(ref(1, rig="711"))
        s.add(ref(2, rig="5128"))
        loaded = {"c1": meas(80.0, "a", rig="711"), "c2": meas(80.0, "b", rig="5128")}
        comp = np.where(FREQ_GRID >= 8000, 4.0, 0.0)          # 5128 - 711
        with mock.patch.object(rigs, "compensation_available", return_value=False):
            r = compare.render(s, loaded)
        self.assertIn("711 and 5128", r["rig_warning"])
        self.assertIn("no compensation curve", r["rig_warning"])
        np.testing.assert_allclose(r["series"][1]["db"], 0.0, atol=1e-3)               # shown as measured
        with mock.patch.object(rigs, "compensation_available", return_value=True), \
                mock.patch.object(rigs, "comp_5128_minus_711", return_value=comp):
            r = compare.render(s, loaded)
        self.assertEqual(r["rig_target"], "711")
        self.assertIn("converted to 711", r["rig_warning"])
        db = np.asarray(r["series"][1]["db"])
        self.assertAlmostEqual(float(np.interp(10000.0, FREQ_GRID, db)), -4.0, delta=0.05)
        self.assertAlmostEqual(float(np.interp(1000.0, FREQ_GRID, db)), 0.0, delta=0.05)
        same = compare.render(CompareSet([ref(1, rig="711")]), {"c1": loaded["c1"]})
        self.assertEqual(same["rig_warning"], "")

    def test_resample_keeps_the_values_on_a_new_log_grid(self):
        s, loaded = self.two()
        r = compare.resample(compare.render(s, loaded), 64)
        self.assertEqual((len(r["freqs"]), len(r["series"][1]["db"])), (64, 64))
        self.assertAlmostEqual(r["freqs"][0], 20.0)
        self.assertAlmostEqual(r["freqs"][-1], 20000.0, places=1)
        self.assertTrue(json.dumps(r))


class Share(unittest.TestCase):
    def full_set(self):
        s = CompareSet()
        names = ["Moondrop Blessing 2", "Odd_Name_With_Underscores", "Ünï côdé 日本語 🎧", "Comma, Name"]
        for i, n in enumerate(names):
            s.add(CurveRef(id=f"id{i}", kind="measurement", label=f"{n} — Rev", rig="5128" if i else "711",
                           base_url="https://rev.test/data/", model=n, variant="Foam tips", file=f"{n} Foam", reviewer="Rev",
                           offset_db=i * 1.5 - 2, hidden=i == 1, pinned=i == 2))
        s.add(CurveRef(id="t0", kind="target", name="Harman IE 2019v2", label="Harman IE 2019v2 target", rig="711",
                       base_url="https://other.test/data/", url="https://other.test/data/Harman%20IE%202019v2%20Target.txt"))
        s.add(CurveRef(id="l0", kind="local", name="my file", label="my file [local file]", rig="unknown"))
        s.apply_patch({"norm": {"mode": "phon", "hz": 800, "phon": 72}, "baseline_id": "id1", "smoothing_oct": 1 / 12,
                       "channel": "R"})
        return s

    def test_round_trip_keeps_everything(self):
        s = self.full_set()
        code = compare.encode_share(s)
        self.assertTrue(code.startswith("sm2:"))
        self.assertRegex(code, r"^sm2:[A-Za-z0-9_-]+$")                   # URL safe
        self.assertEqual(compare.decode_share(code).to_dict(), s.to_dict())
        self.assertEqual(compare.decode_share("  " + code[:20] + "\n" + code[20:] + " ").to_dict(), s.to_dict())

    def test_a_damaged_code_is_a_plain_error(self):
        code = compare.encode_share(self.full_set())
        bad = [code[:-8], "sm1:!!!", "sm1:", "hello", "sm3:" + code[4:],
               "sm1:" + base64.urlsafe_b64encode(zlib.compress(b'{"v": 99, "set": {}}')).decode().rstrip("="),
               "sm1:" + base64.urlsafe_b64encode(zlib.compress(b"[1,2]")).decode().rstrip("=")]
        for text in bad:
            with self.subTest(text=text[:30]):
                with self.assertRaises(ValueError):
                    compare.decode_share(text)

    def test_a_decompression_bomb_is_refused(self):
        bomb = "sm1:" + base64.urlsafe_b64encode(zlib.compress(b" " * 5_000_000)).decode().rstrip("=")
        with self.assertRaises(ValueError):
            compare.decode_share(bomb)

    def test_squig_link_for_one_site_with_spaces_underscored_and_unicode_escaped(self):
        s = CompareSet()
        s.add(ref(1))
        s.add(CurveRef(id="x", kind="measurement", label="x", base_url="https://rev.test/data/", model="Ünï",
                       file="Ünï 5", reviewer="Rev"))
        s.add(CurveRef(id="t", kind="target", name="Harman", file="Harman Target", base_url="https://rev.test/data/"))
        s.add(CurveRef(id="t2", kind="target", name="Elsewhere", file="Elsewhere", base_url="https://other.test/data/"))
        s.add(CurveRef(id="l", kind="local", name="mine"))
        self.assertEqual(compare.squig_link(s), "https://rev.test/?share=Model_1,%C3%9Cn%C3%AF_5,Harman_Target")

    def test_no_squig_link_across_sites_or_without_measurements(self):
        s = CompareSet()
        s.add(ref(1))
        s.add(ref(2, base_url="https://elsewhere.test/data/"))
        self.assertIsNone(compare.squig_link(s))
        self.assertIsNone(compare.squig_link(CompareSet()))
        t = CompareSet()
        t.add(CurveRef(id="t", kind="target", name="Harman", base_url="https://rev.test/data/"))
        self.assertIsNone(compare.squig_link(t))

    def test_site_headphones_folder(self):
        s = CompareSet([ref(1, base_url="https://x.squig.link/headphones/data/")])
        self.assertEqual(compare.squig_link(s), "https://x.squig.link/headphones/?share=Model_1")

    def test_a_squig_link_is_read_the_way_cringraph_reads_it(self):
        link = "https://rev.test/?share=Model_1,%C3%9Cn%C3%AF_5,Harman_Target&embed"
        self.assertEqual(compare.parse_squig_link(link), ("https://rev.test/", ["Model 1", "Ünï 5", "Harman Target"]))
        self.assertEqual(compare.parse_squig_link("https://x.squig.link/headphones?share=A")[0], "https://x.squig.link/headphones/")
        self.assertIsNone(compare.parse_squig_link("https://rev.test/"))
        self.assertIsNone(compare.parse_squig_link("sm1:abc"))
        # round trip through our own link for a name without underscores
        s = CompareSet([ref(1), ref(2)])
        site, names = compare.parse_squig_link(compare.squig_link(s))
        self.assertEqual((site, names), ("https://rev.test/", ["Model 1", "Model 2"]))
        # the known ambiguity: a real underscore comes back as a space
        u = CompareSet([CurveRef(id="u", kind="measurement", base_url="https://rev.test/data/", file="A_B")])
        self.assertEqual(compare.parse_squig_link(compare.squig_link(u))[1], ["A B"])


class Csv(unittest.TestCase):
    def test_header_rows_and_visible_series_only(self):
        s = CompareSet([ref(1, label="First, with comma"), ref(2), ref(3)])
        s.apply_patch({"curves": {"c3": {"hidden": True}}})
        loaded = {"c1": meas(80.0), "c2": meas(70.0 + np.log2(FREQ_GRID / 1000)), "c3": meas(60.0)}
        text = compare.to_csv(compare.render(s, loaded))
        rows = list(csv.reader(io.StringIO(text)))
        self.assertEqual(rows[0], ["frequency_hz", "First, with comma", "Curve 2"])
        self.assertEqual(len(rows) - 1, 479)                          # 20 Hz .. 20 kHz at 1/48 octave
        self.assertEqual(rows[1][0], "20.00")
        self.assertAlmostEqual(float(rows[-1][0]), 20 * 2 ** (478 / 48), places=2)
        self.assertLessEqual(float(rows[-1][0]), 20000.0)
        self.assertTrue(all(len(r) == 3 for r in rows))
        row_1k = next(r for r in rows[1:] if abs(float(r[0]) - 1000.0) < 8)
        self.assertAlmostEqual(float(row_1k[1]), 0.0, delta=0.01)


class SavedSets(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.store = compare.SetStore(self.dir / "compare-sets.json")

    def test_save_list_load_rename_delete(self):
        s = CompareSet()
        s.add(ref(1))
        s.add(ref(2))
        s.apply_patch({"channel": "L"})
        row = self.store.save("  My   favourites ", s)
        self.assertEqual((row["name"], row["curves"]), ("My favourites", 2))
        self.assertEqual(self.store.save("my FAVOURITES", CompareSet([ref(1)]))["id"], row["id"])    # same name: replaced
        self.assertEqual([(r["name"], r["curves"]) for r in self.store.list()], [("my FAVOURITES", 1)])
        other = self.store.save("Second", s)
        self.assertEqual(self.store.load(other["id"]).to_dict(), s.to_dict())
        self.assertEqual(self.store.rename(other["id"], "Renamed")["name"], "Renamed")
        with self.assertRaises(ValueError):
            self.store.rename(other["id"], "my favourites")
        self.store.delete(row["id"])
        self.assertEqual([r["name"] for r in self.store.list()], ["Renamed"])
        for bad in (lambda: self.store.delete("nope"), lambda: self.store.load("nope"), lambda: self.store.save("  ", s)):
            with self.assertRaises(ValueError):
                bad()

    def test_a_corrupt_file_is_set_aside_not_crashed_on(self):
        path = self.dir / "compare-sets.json"
        path.write_text("{not json", encoding="utf-8")
        self.assertEqual(self.store.list(), [])
        self.assertTrue((self.dir / "compare-sets.json.bak").exists())
        self.assertFalse(path.exists())
        self.store.save("fresh", CompareSet([ref(1)]))
        self.assertEqual(len(self.store.list()), 1)

    def test_bad_entries_are_skipped_good_ones_kept(self):
        good = {"id": "g", "name": "Good", "created": 1, "updated": 2, "set": CompareSet([ref(1)]).to_dict()}
        junk = [{"id": "a", "name": "", "set": {}}, {"id": 5, "name": "x", "set": {}}, {"id": "b", "name": "y", "set": []}, "str"]
        (self.dir / "compare-sets.json").write_text(json.dumps({"version": 1, "sets": junk + [good]}), encoding="utf-8")
        self.assertEqual([r["id"] for r in self.store.list()], ["g"])


if __name__ == "__main__":
    unittest.main()
