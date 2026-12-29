import unittest

import numpy as np
from scipy.signal import sosfreqz

from squigmatch import dsp
from squigmatch.dsp import FREQ_GRID, PEQFilter
from tests.util import fr_text, iem_like_curve


class BiquadTests(unittest.TestCase):
    def test_peak_code_broadcast_matches_explicit_bank(self):
        rng = np.random.default_rng(32)
        for n in (3, 8, 20, 100):
            p = rng.uniform([25, -12, 0.3], [19000, 12, 10], (n, 3))
            for values in (p, p + 1e-30j * np.eye(3)[:, None, :]):
                args = tuple(values[..., j] for j in range(3))
                actual = dsp.biquad_coeffs(*args, [0])
                expected = dsp.biquad_coeffs(*args, [0] * n)
                for a, b in zip(actual, expected):
                    self.assertEqual(a.dtype, b.dtype)
                    np.testing.assert_array_equal(a, b)

    def test_single_peak_matches_general_path_including_complex_steps(self):
        for fs in (44100, 48000, 96000):
            for band in ((25, -12, 0.3), (1000, 0, 1), (19000, 8, 10)):
                for axis in (None, 0, 1, 2):
                    values = np.array(band, dtype=float if axis is None else complex)[:, None]
                    if axis is not None:
                        values[axis] += 1e-30j
                    peak = dsp.biquad_coeffs(*values, [0], fs)
                    # Broadcast the same input over a mixed bank to exercise the general path.
                    bank = dsp.biquad_coeffs(*values, [0, 1, 2], fs)
                    for actual, expected in zip(peak, bank):
                        self.assertEqual(actual.dtype, expected.dtype)
                        np.testing.assert_array_equal(actual, expected[:1])

    def test_peak_keeps_broadcast_and_complex_type_promotion(self):
        for gain in (np.array([3 + 1e-30j]), np.array([-6., 6.])):
            coeffs = dsp.biquad_coeffs([1000.], gain, [0.7], [0])
            for coeff in coeffs:
                self.assertEqual(coeff.shape, gain.shape)
                self.assertEqual(coeff.dtype, gain.dtype)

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


class PreampTests(unittest.TestCase):
    def test_preamp_covers_boost_outside_20hz_to_20khz(self):
        """A shelf's full gain can sit below 20 Hz or above 20 kHz; the signal still clips there."""
        for flt in ([PEQFilter("LSC", 25, 10, 0.5)], [PEQFilter("LSC", 40, 8, 0.4)], [PEQFilter("HSC", 16000, 10, 0.4)],
                    [PEQFilter("LSC", 25, 6, 0.5), PEQFilter("PK", 3000, 4, 2), PEQFilter("HSC", 15000, 5, 0.5)]):
            w, h = sosfreqz(dsp.filters_to_sos(flt), worN=1 << 16, fs=dsp.FS_DEFAULT)
            true_peak = float(np.max(20 * np.log10(np.abs(h))))
            self.assertAlmostEqual(dsp.peak_gain_db(flt), true_peak, delta=0.02)
            self.assertLessEqual(true_peak + dsp.preamp_for(flt), 0.0)
        self.assertAlmostEqual(dsp.preamp_for([PEQFilter("PK", 1000, -6, 1)]), -0.1, places=6)  # cuts: headroom only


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

    def test_decimal_comma_with_spaces_or_tabs(self):
        """'20,000 85,376' used to be read as 20 Hz / 0 dB (four numbers) without any error."""
        truth = iem_like_curve(5)
        want, _ = dsp.parse_fr_text(fr_text(FREQ_GRID, truth))
        for sep in (" ", "\t", "   "):
            comma = "\n".join(f"{f:.3f}{sep}{s:.3f}{sep}0.0".replace(".", ",") for f, s in zip(FREQ_GRID, truth))
            spl, valid = dsp.parse_fr_text(comma)
            self.assertTrue(valid.all())
            self.assertLess(np.max(np.abs(spl - want)), 1e-9, repr(sep))
        mixed = "\n".join(f"{f:.3f}".replace(".", ",") + f"\t{s:.3f}\t0.0" for f, s in zip(FREQ_GRID, truth))
        self.assertLess(np.max(np.abs(dsp.parse_fr_text(mixed)[0] - want)), 1e-9)

    def test_comma_separated_columns_still_work(self):
        truth = iem_like_curve(6)
        want, _ = dsp.parse_fr_text(fr_text(FREQ_GRID, truth))
        for sep in (",", ", ", " , "):
            self.assertLess(np.max(np.abs(dsp.parse_fr_text(fr_text(FREQ_GRID, truth, sep=sep))[0] - want)), 1e-9, repr(sep))
        ints = "\n".join(f"{int(f)},{int(s)}" for f, s in zip(np.geomspace(20, 20000, 80), np.linspace(80, 95, 80)))
        self.assertAlmostEqual(float(dsp.parse_fr_text(ints)[0][0]), 80.0, delta=0.6)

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

    def test_loudness_gain_follows_where_the_signal_has_its_energy(self):
        eq = dsp.cascade_db([PEQFilter("LSC", 105, 8, 0.707)])
        freqs = np.linspace(0, 24000, 4097)
        bass = dsp.grid_band_power(freqs, np.where((freqs > 30) & (freqs < 70), 1.0, 0.0))
        treble = dsp.grid_band_power(freqs, np.where((freqs > 3000) & (freqs < 6000), 1.0, 0.0))
        self.assertAlmostEqual(float(bass.sum()), 40.0, delta=6.0)        # power is conserved by the re-binning
        self.assertAlmostEqual(float(treble.sum()), 3000.0, delta=6.0)
        self.assertGreater(dsp.loudness_gain_db(eq, bass), 7.0)           # a kick drum gets nearly the whole +8 dB
        self.assertLess(abs(dsp.loudness_gain_db(eq, treble)), 0.1)       # a hi-hat gets none of it
        self.assertEqual(dsp.loudness_gain_db(eq, np.zeros_like(FREQ_GRID)), 0.0)


if __name__ == "__main__":
    unittest.main()
