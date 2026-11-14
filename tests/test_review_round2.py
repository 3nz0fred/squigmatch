"""Regression tests for the second batch of code-review findings (7.1.1): optimizer limits, device files,
preamp accuracy, partial-coverage stacking, rig-compensation files and the audio difference signal."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import numpy as np
from scipy.signal import sosfilt, sosfreqz

from squigmatch import audio, devices, dsp, export, measurements, optimizer, rigs
from squigmatch.dsp import FREQ_GRID, PEQFilter
from squigmatch.measurements import Measurement
from tests.util import fr_text, iem_like_curve


class OptimizerLimitTests(unittest.TestCase):
    def setUp(self):
        self.src = iem_like_curve(1)
        self.tgt = iem_like_curve(4) + dsp.cascade_db([PEQFilter("LSC", 90, 4, 0.7), PEQFilter("HSC", 6000, 3, 0.7)])

    def test_shelves_respect_the_q_limits(self):
        for lo, hi in ((0.35, 1.0), (0.7, 0.7), (1.0, 6.0), (2.0, 8.0)):
            res = optimizer.fit(self.src, self.tgt, optimizer.OptimizerConfig(n_bands=8, min_q=lo, max_q=hi))
            for f in res.filters:
                self.assertTrue(lo - 1e-3 <= f.q <= hi + 1e-3, f"{f} outside Q {lo}..{hi}")

    def test_device_and_user_limits_that_do_not_overlap(self):
        """Max Q 1.0 on a device whose lowest Q is 1.4 used to crash the fit ('upper bound < lower bound')."""
        dev = devices.DeviceProfile("Picky", max_bands=8, q_min=1.4, q_max=8.0)
        cfg = dev.apply(optimizer.OptimizerConfig(n_bands=6, max_q=1.0))
        self.assertLessEqual(cfg.min_q, cfg.max_q)
        res = optimizer.fit(self.src, self.tgt, cfg)
        self.assertTrue(all(1.4 - 1e-3 <= f.q <= 8.0 + 1e-3 for f in res.filters))
        self.assertEqual(dev.problems(res.filters), [])

    def test_an_exactly_solvable_mid_difference_is_recovered(self):
        """The mid-level penalty used to bend a one-band answer (+8 dB came out as +7.6 dB, error 0.20 dB)."""
        tgt = self.src + dsp.cascade_db([PEQFilter("PK", 1000, 8, 0.7)])
        res = optimizer.fit(self.src, tgt, optimizer.OptimizerConfig(n_bands=1, use_shelves=False, smoothing=False))
        self.assertAlmostEqual(res.filters[0].gain, 8.0, delta=0.2)
        self.assertLess(res.rmse_db, 0.08)

    def test_missing_data_does_not_bleed_into_the_measured_range(self):
        truth = [PEQFilter("PK", 3000, 4, 1.0), PEQFilter("HSC", 7000, -6, 0.7)]
        tgt = self.src + dsp.cascade_db(truth)
        valid = FREQ_GRID <= 10000
        held = np.where(valid, tgt, tgt[valid][-1])  # what a file ending at 10 kHz looks like after parsing
        cfg = optimizer.OptimizerConfig(n_bands=8)
        with_held = optimizer.fit(self.src, held, cfg, valid=valid)
        with_real = optimizer.fit(self.src, tgt, cfg, valid=valid)
        diff = with_held.eq_db - with_real.eq_db
        inside = valid & (FREQ_GRID >= 20)
        self.assertLess(dsp.match_rmse(diff, inside), 0.05)


class DeviceFileTests(unittest.TestCase):
    def load(self, text):
        home = Path(tempfile.mkdtemp(prefix="squigmatch-devices-"))
        (home / "devices.json").write_text(text, encoding="utf-8")
        with mock.patch.object(devices, "user_devices_path", return_value=home / "devices.json"):
            return [d for d in devices.load_devices() if d not in devices.BUILTIN_DEVICES]

    def test_any_shape_of_devices_json_loads_without_crashing(self):
        for text in ("[]", "null", '"x"', "42", '{"devices": null}', '{"devices": {"a": 1}}', "{not json"):
            self.assertEqual(self.load(text), [], text)

    def test_bad_entries_are_skipped_and_good_ones_kept(self):
        good = {"name": "My DAC", "max_bands": 8, "gain_min": -10, "gain_max": 10, "q_step": 0.1}
        bad = [{"name": "Strings", "max_bands": "eight"}, {"name": "Null Q", "max_bands": 8, "q_max": None},
               {"name": "Upside down", "max_bands": 8, "q_min": 2, "q_max": 1}, {"name": "No bands"},
               {"name": "Half a band", "max_bands": 2.5}, {"name": "Negative step", "max_bands": 5, "gain_step": -1},
               {"name": 7, "max_bands": 5}, {"name": "Yes-ish", "max_bands": 5, "shelves": "no"},
               {"name": "Off", "max_bands": 5, "enabled": False}, "not a dict"]
        got = self.load(json.dumps({"devices": [good, *bad, {"name": "Numbers as text", "max_bands": "6", "gain_max": "9"}]}))
        self.assertEqual([(d.name, d.max_bands, d.gain_max) for d in got], [("My DAC", 8, 10.0), ("Numbers as text", 6, 9.0)])
        self.assertEqual(self.load(json.dumps([good]))[0].name, "My DAC")  # a bare list of devices works too

    def test_values_the_device_cannot_store_are_reported(self):
        dev = devices.DeviceProfile("Small", max_bands=10, gain_min=-10, gain_max=10, q_min=0.5, q_max=8)
        filters = [PEQFilter("LSC", 105, 12, 0.7), PEQFilter("HSC", 4500, -12, 0.4), PEQFilter("PK", 3000, 2, 1)]
        problems = " | ".join(dev.problems(filters))
        self.assertIn("2 filters with a gain outside Small's -10..10 dB range", problems)
        self.assertIn("1 filter with a Q outside", problems)
        self.assertIn("# WARNING: 2 filters with a gain outside", export.device_table_text(filters, dev, -12.0))
        self.assertEqual(dev.problems([PEQFilter("PK", 3000, 2, 1)]), [])


class PreampTests(unittest.TestCase):
    def test_narrow_peaks_near_nyquist_are_found(self):
        for fs in (48000.0, 44100.0):
            for fc in np.linspace(15000, 20000, 41):
                flt = [PEQFilter("PK", float(fc), 12.0, 30.0)]
                self.assertAlmostEqual(dsp.peak_gain_db(flt, fs=fs), 12.0, delta=0.02, msg=f"{fc} Hz at {fs}")
        cascade = [PEQFilter("PK", 17987, 6, 30), PEQFilter("PK", 9000, 5, 8), PEQFilter("LSC", 30, 4, 0.6),
                   PEQFilter("PK", 12500, 3, 12)]
        _, h = sosfreqz(dsp.filters_to_sos(cascade), worN=400000, fs=dsp.FS_DEFAULT)
        self.assertAlmostEqual(dsp.peak_gain_db(cascade), float(np.max(20 * np.log10(np.abs(h)))), delta=0.01)


class ParsingGapTests(unittest.TestCase):
    def test_a_hole_in_a_file_is_not_marked_as_measured(self):
        truth = iem_like_curve(2)
        keep = (FREQ_GRID < 1000) | (FREQ_GRID > 6000)
        spl, valid = dsp.parse_fr_text(fr_text(FREQ_GRID[keep], truth[keep]))
        hole = (FREQ_GRID > 1100) & (FREQ_GRID < 5500)
        self.assertFalse(valid[hole].any())
        self.assertTrue(valid[(FREQ_GRID < 950) | (FREQ_GRID > 6300)].all())
        sparse = np.geomspace(20, 20000, 40)  # 1/4-octave points are coarse, but not a hole
        self.assertTrue(dsp.parse_fr_text(fr_text(sparse, np.interp(np.log2(sparse), dsp.LOG2_GRID, truth)))[1].all())


class StackCoverageTests(unittest.TestCase):
    def m(self, spl, valid=None, rig="711"):
        return Measurement(spl=spl, valid=np.ones(spl.size, bool) if valid is None else valid, label="m", rig=rig)

    def test_no_step_where_one_reviewer_s_file_ends(self):
        a = iem_like_curve(3)
        b = a + np.clip((dsp.LOG2_GRID - np.log2(5000)) * 2.0, 0, 4)  # up to +4 dB treble
        s = measurements.summarize([self.m(a), self.m(b, FREQ_GRID <= 10000)])
        i = int(np.searchsorted(FREQ_GRID, 10000))
        rel = s.spl - (a - dsp.band_mean(a, 300, 3000))  # the stack relative to the full-range curve
        self.assertLess(float(np.abs(np.diff(rel[i - 3:i + 4])).max()), 0.05)  # used to jump 2 dB at the edge
        w = measurements.agreement_weights(s, None)
        # The disagreement just before the edge is held past it (it used to jump to full trust there)
        self.assertAlmostEqual(float(w[i + 3]), float(w[i - 3]), delta=0.05)
        self.assertLess(float(w[i + 3]), 0.8)

    def test_a_partial_curve_is_levelled_on_the_overlap(self):
        a = iem_like_curve(5)
        partial = self.m(a + 2.0, FREQ_GRID >= 500)
        s = measurements.summarize([self.m(a), self.m(a), partial])
        self.assertLess(float(np.max(np.abs(s.spl - a.__sub__(dsp.band_mean(a, 300, 3000))))), 0.05)

    def test_a_local_file_joins_a_stack_without_making_it_mixed(self):
        a = iem_like_curve(6)
        self.assertEqual(measurements.summarize([self.m(a, rig="711"), self.m(a, rig="unknown")]).rig, "711")
        self.assertEqual(measurements.summarize([self.m(a, rig="unknown")]).rig, "unknown")
        self.assertEqual(measurements.summarize([self.m(a, rig="711"), self.m(a, rig="5128")]).rig, "mixed")


class RigFileTests(unittest.TestCase):
    def test_broken_compensation_files_count_as_no_curve(self):
        home = Path(tempfile.mkdtemp(prefix="squigmatch-rig-"))
        path = home / rigs.USER_FILE_NAME
        with mock.patch.object(rigs, "_user_file", return_value=path):
            for text in ("[]", "null", '{"freqs": [20, 20000], "db": [1]}', '{"freqs": [0, 20000], "db": [1, 2]}',
                         '{"freqs": "x", "db": [1]}', '{"freqs": [20, 20], "db": [1, 2]}'):
                path.write_text(text, encoding="utf-8")
                self.assertFalse(rigs.compensation_available(), text)
                self.assertEqual(float(np.abs(rigs.comp_5128_minus_711()).max()), 0.0)
            path.write_text('{"freqs": [20000, 20], "db": [3, 1]}', encoding="utf-8")  # unsorted is sorted
            self.assertTrue(rigs.compensation_available())
            c = rigs.comp_5128_minus_711()
            self.assertAlmostEqual(float(c[0]), 1.0)
            self.assertAlmostEqual(float(c[-1]), 3.0)


class DifferenceSignalTests(unittest.TestCase):
    def test_difference_is_silent_where_the_eq_does_nothing(self):
        eng = audio.AudioEngine()
        eng.set_source("pink_noise")
        eng.set_filters([PEQFilter("PK", 1000, 6, 1.4)])
        for match in (False, True):
            eng.loudness_match = match
            eng.mode, eng._pos, eng._zi = "delta", 0, None
            delta = np.vstack([eng.render(4096) for _ in range(40)])[8192:, 0].astype(np.float64)
            eng.mode, eng._pos, eng._zi = "bypass", 0, None
            dry = np.vstack([eng.render(4096) for _ in range(40)])[8192:, 0].astype(np.float64)
            dry = dry / (eng.bypass_gain() or 1.0)

            def band_db(x, lo, hi):
                spec = np.abs(np.fft.rfft(x)) ** 2
                f = np.fft.rfftfreq(x.size, 1 / eng.fs)
                return 10 * np.log10(spec[(f > lo) & (f < hi)].sum())

            # Where the EQ is flat only its small phase shift remains (was -6 dB: the whole signal)
            self.assertLess(band_db(delta, 80, 125) - band_db(dry, 80, 125), -25, match)
            self.assertLess(band_db(delta, 7000, 9000) - band_db(dry, 7000, 9000), -25, match)
            self.assertGreater(band_db(delta, 900, 1100) - band_db(dry, 900, 1100), -10, match)  # EQ acts here


if __name__ == "__main__":
    unittest.main()
