import unittest

import numpy as np

from squigmatch import devices, dsp, export, measurements, prefs
from squigmatch.dsp import FREQ_GRID, PEQFilter
from squigmatch.measurements import Measurement
from tests.util import iem_like_curve


class PreferenceTests(unittest.TestCase):
    def test_tilt_filters_approximate_a_straight_tilt(self):
        for tilt in (-2.0, 1.0, 3.0):
            c = prefs.preference_contour_db(prefs.Preferences(tilt_db_oct=tilt))
            ideal = tilt * np.log2(FREQ_GRID / 1000.0)
            err = (c - ideal) - np.mean(c - ideal)
            self.assertLess(np.max(np.abs(err)), 0.3 * abs(tilt))

    def test_display_contour_is_exactly_the_exported_filters(self):
        p = prefs.Preferences(1.0, 3.0, -2.0, 1.5)
        resp = dsp.cascade_db(prefs.preference_filters(p))
        diff = prefs.preference_contour_db(p) - resp
        self.assertLess(np.ptp(diff), 1e-9)  # differs only by a constant (the 1 kHz pivot)

    def test_flat_preferences_add_nothing(self):
        self.assertEqual(prefs.preference_filters(prefs.Preferences()), [])
        self.assertTrue(prefs.Preferences().is_flat())


class ExportTests(unittest.TestCase):
    filters = [PEQFilter("LSC", 105.0, 4.5, 0.707), PEQFilter("PK", 2750.5, -3.25, 1.5), PEQFilter("HSC", 9000.0, 2.0, 0.6)]

    def test_apo_round_trip(self):
        text = export.apo_text(self.filters, -4.6, ["header"])
        pre, got = export.parse_apo_text(text)
        self.assertAlmostEqual(pre, -4.6)
        self.assertEqual(got, self.filters)

    def test_wavelet_has_127_points_and_no_positive_gain(self):
        line = export.wavelet_from_filters(self.filters)
        pts = [p.split() for p in line.split(":", 1)[1].split(";")]
        self.assertEqual(len(pts), 127)
        self.assertLessEqual(max(float(g) for _, g in pts), -0.2 + 1e-9)

    def test_clone_caps_treble_and_ignores_missing_data(self):
        src = np.zeros_like(FREQ_GRID)
        tgt = np.where(FREQ_GRID > 11000, 20.0, 0.0)
        c = export.clone_curve(src, tgt, treble_boost_cap_db=6.0)
        self.assertLessEqual(np.max(c), 6.0 + 1e-9)
        valid = FREQ_GRID < 5000
        c2 = export.clone_curve(src, np.where(valid, 0.0, 30.0), valid=valid)
        self.assertLess(np.max(np.abs(c2)), 0.5)

    def test_device_quantization(self):
        dev = devices.DeviceProfile("D", max_bands=2, gain_min=-3, gain_max=3, q_min=1, q_max=2, fc_step=10, gain_step=0.5, q_step=0.1)
        q = dev.quantize(self.filters)
        self.assertEqual(q[0], PEQFilter("LSC", 110.0, 3.0, 1.0))
        self.assertEqual(q[1], PEQFilter("PK", 2750.0, -3.0, 1.5))
        self.assertTrue(any("bands" in p for p in dev.problems(q)))
        table = export.device_table_text(self.filters, dev, -3.0)
        self.assertIn("WARNING", table)

    def test_shelves_are_never_silently_turned_into_peaking_filters(self):
        dev = devices.DeviceProfile("NoShelf DAC", max_bands=10, shelves=False)
        q = dev.quantize(self.filters)
        self.assertEqual([f.type for f in q], ["LSC", "PK", "HSC"])
        self.assertIn("no shelf filters", " ".join(dev.problems(self.filters)))
        table = export.device_table_text(self.filters, dev, -4.5)
        self.assertIn("# WARNING: NoShelf DAC has no shelf filters", table)
        self.assertIn("LSC", table)
        self.assertEqual(dev.problems([f for f in self.filters if f.type == "PK"]), [])

    def test_quantized_values_stay_inside_limits_that_are_off_the_step(self):
        dev = devices.DeviceProfile("D", max_bands=5, q_min=0.35, q_max=8.05, q_step=0.1, gain_min=-7.3, gain_max=7.3, gain_step=0.5)
        lo, hi = dev.quantize([PEQFilter("PK", 1000, -20, 0.1), PEQFilter("PK", 1000, 20, 30)])
        self.assertEqual((lo.q, hi.q), (0.4, 8.0))
        self.assertEqual((lo.gain, hi.gain), (-7.0, 7.0))
        self.assertEqual(dev.quantize([PEQFilter("PK", 105, 2.25, 1.05)])[0], PEQFilter("PK", 105.0, 2.5, 1.1))  # half rounds up


class MeasurementTests(unittest.TestCase):
    def _m(self, spl, rig="711", label="m"):
        return Measurement(spl=spl, valid=np.ones_like(spl, bool), label=label, rig=rig)

    def test_median_ignores_one_outlier(self):
        base = iem_like_curve(2)
        bump = np.where((FREQ_GRID > 4000) & (FREQ_GRID < 6000), 10.0, 0.0)
        s = measurements.summarize([self._m(base), self._m(base + 0.2), self._m(base + bump)])
        m = (FREQ_GRID > 4000) & (FREQ_GRID < 6000)
        aligned = base - dsp.band_mean(base, 300, 3000)
        self.assertLess(np.max(np.abs(s.spl[m] - aligned[m])), 0.5)
        self.assertGreater(np.max(s.std[m]), 3.0)

    def test_agreement_weights_drop_where_reviewers_disagree(self):
        base = iem_like_curve(3)
        bump = np.where(FREQ_GRID > 8000, 6.0, 0.0)
        s = measurements.summarize([self._m(base), self._m(base + bump)])
        w = measurements.agreement_weights(s, None)
        self.assertGreater(w[FREQ_GRID < 1000].min(), 0.95)
        self.assertLess(w[FREQ_GRID > 12000].max(), 0.5)

    def test_mixed_rigs_are_flagged(self):
        c = iem_like_curve(4)
        self.assertEqual(measurements.summarize([self._m(c, "711"), self._m(c, "5128")]).rig, "mixed")


if __name__ == "__main__":
    unittest.main()
