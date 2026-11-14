import unittest

import numpy as np
from scipy.signal import sosfreqz

from squigmatch import dsp
from squigmatch.dsp import FREQ_GRID, PEQFilter
from tests.util import fr_text, iem_like_curve


class BiquadTests(unittest.TestCase):
    def test_cascade_matches_scipy_freqz(self):
        filters = [PEQFilter("PK", 1000, 6, 2), PEQFilter("PK", 150, -8, 0.7), PEQFilter("LSC", 90, 5, 0.7),
                   PEQFilter("HSC", 7000, -4, 0.6), PEQFilter("PK", 15000, 3, 8)]
        ours = dsp.cascade_db(filters)
        _, h = sosfreqz(dsp.filters_to_sos(filters), worN=FREQ_GRID, fs=dsp.FS_DEFAULT)
        ref = 20 * np.log10(np.abs(h))
        self.assertLess(np.max(np.abs(ours - ref)), 1e-9)

    def test_peaking_filter_hits_its_gain_at_fc(self):
        resp = dsp.cascade_db([PEQFilter("PK", 1000, 6, 2)], freqs=np.array([1000.0]))
        self.assertAlmostEqual(float(resp[0]), 6.0, places=6)

    def test_preamp_catches_peak_between_grid_points(self):
        i = 300
        f_between = float(np.sqrt(FREQ_GRID[i] * FREQ_GRID[i + 1]))
        flt = [PEQFilter("PK", f_between, 10.0, 25.0)]
        self.assertLess(np.max(dsp.cascade_db(flt)), 9.9)  # the coarse grid misses part of the peak...
        self.assertAlmostEqual(dsp.preamp_for(flt, headroom_db=0.0), -10.0, delta=0.05)  # ...the preamp doesn't


class ParsingTests(unittest.TestCase):
    def test_truncated_file_holds_edges_instead_of_exploding(self):
        truth = iem_like_curve()
        keep = (FREQ_GRID >= 40) & (FREQ_GRID <= 14000)
        spl, valid = dsp.parse_fr_text(fr_text(FREQ_GRID[keep], truth[keep]))
        self.assertFalse(valid[0])
        self.assertFalse(valid[-1])
        self.assertTrue(valid[keep][2:-2].all())
        first, last = np.flatnonzero(keep)[[0, -1]]
        self.assertAlmostEqual(spl[0], truth[first], delta=0.2)   # held, not extrapolated to -150 dB
        self.assertAlmostEqual(spl[-1], truth[last], delta=0.2)
        self.assertLess(np.max(np.abs(spl[keep] - truth[keep])), 0.05)

    def test_dense_file_is_bin_averaged_not_aliased(self):
        f = np.arange(20.0, 20001.0, 1.0)
        y = 90.0 + 3.0 * np.where(np.arange(f.size) % 2 == 0, 1.0, -1.0)  # +-3 dB alternating every point
        spl, _ = dsp.parse_fr_text(fr_text(f, y))
        hi = FREQ_GRID > 2000
        self.assertLess(np.max(np.abs(spl[hi] - 90.0)), 0.5)

    def test_decimal_comma_files(self):
        text = "\n".join(f"{f:.2f};{80 + 0.001 * f:.2f}".replace(".", ",") for f in np.geomspace(20, 20000, 60))
        spl, valid = dsp.parse_fr_text(text)
        self.assertTrue(valid.all())
        self.assertAlmostEqual(dsp.level_at(spl, 1000.0), 81.0, delta=0.1)

    def test_rejects_garbage(self):
        with self.assertRaises(ValueError):
            dsp.parse_fr_text("<html>404 not found</html>")


class LevelAndSmoothingTests(unittest.TestCase):
    def test_smoothing_preserves_constants(self):
        self.assertTrue(np.allclose(dsp.smooth_variable(np.full(FREQ_GRID.size, 3.0)), 3.0))

    def test_match_rmse_ignores_offset(self):
        r = np.sin(np.linspace(0, 10, FREQ_GRID.size))
        self.assertAlmostEqual(dsp.match_rmse(r), dsp.match_rmse(r + 7.0))
        w = np.linspace(0.1, 1, r.size)
        self.assertAlmostEqual(dsp.weighted_match_rmse(r, w), dsp.weighted_match_rmse(r - 4.0, w))

    def test_loudness_gain_of_flat_eq(self):
        self.assertAlmostEqual(dsp.loudness_gain_db(np.zeros_like(FREQ_GRID)), 0.0, places=9)
        self.assertAlmostEqual(dsp.loudness_gain_db(np.full_like(FREQ_GRID, 6.0)), 6.0, places=9)


if __name__ == "__main__":
    unittest.main()
