import unittest

import numpy as np

from squigmatch import devices, dsp, optimizer as opt
from squigmatch.dsp import FREQ_GRID, PEQFilter
from tests.util import iem_like_curve

KNOWN_EQ = [PEQFilter("LSC", 100, 4, 0.7), PEQFilter("PK", 250, -3, 1.0), PEQFilter("PK", 1800, 2.5, 1.5),
            PEQFilter("PK", 4500, -4, 3.0), PEQFilter("PK", 6500, 3, 2.0)]


class GradientTests(unittest.TestCase):
    def test_exact_gradient_matches_central_differences(self):
        cfg = opt.OptimizerConfig()
        rng = np.random.default_rng(3)
        codes = [1, 0, 0, 0, 0, 2]
        x = np.zeros(18)
        x[0::3] = np.log10([90, 300, 1200, 4000, 11000, 6000])
        x[1::3] = rng.uniform(-8, 8, 6)
        x[1 + 3 * 4] = 12.0  # big boost above 10 kHz -> treble-cap penalty active
        x[2::3] = np.log10(rng.uniform(0.6, 7, 6))
        prob = opt._Problem(rng.normal(0, 3, FREQ_GRID.size), opt.default_weights(cfg), codes, cfg)
        _, g = prob(x)
        h = 1e-6
        num = np.array([(prob(x + e)[0] - prob(x - e)[0]) / (2 * h) for e in np.eye(x.size) * h])
        self.assertLess(np.linalg.norm(g - num) / np.linalg.norm(num), 1e-5)


class FrozenBandTests(unittest.TestCase):
    def test_frozen_bands_as_base_response_give_the_same_loss(self):
        """Local polishing treats far-away bands as a fixed response; the loss must not change."""
        cfg = opt.OptimizerConfig()
        rng = np.random.default_rng(5)
        codes = [1, 0, 0, 0, 2]
        x = np.zeros(15)
        x[0::3] = np.log10([90, 400, 1500, 5000, 8000])
        x[1::3] = rng.uniform(-6, 6, 5)
        x[2::3] = np.log10(rng.uniform(0.6, 4, 5))
        delta = rng.normal(0, 3, FREQ_GRID.size)
        w = opt.default_weights(cfg)
        full, g_full = opt._Problem(delta, w, codes, cfg)(x)
        base = opt._Problem(delta, w, codes[:3], cfg).eq_db(x[:9])
        part, g_part = opt._Problem(delta, w, codes[3:], cfg, base_eq=base)(x[9:])
        reg_frozen = cfg.gain_penalty * float(np.sum(x[1:9:3] ** 2))  # regularisers only count solved bands
        self.assertAlmostEqual(full, part + reg_frozen, places=9)
        self.assertTrue(np.allclose(g_full[9:], g_part, atol=1e-9))


class FitTests(unittest.TestCase):
    def setUp(self):
        self.src = iem_like_curve(1)
        self.tgt = self.src + dsp.cascade_db(KNOWN_EQ) + 4.0  # +4 dB level difference must cost no bands

    def test_recovers_a_known_eq(self):
        cfg = opt.OptimizerConfig(n_bands=6, smoothing=False)
        res = opt.fit(self.src, self.tgt, cfg)
        trusted = (FREQ_GRID >= 20) & (FREQ_GRID <= 8000)
        self.assertLess(dsp.match_rmse(self.src + res.eq_db - self.tgt, trusted), 0.15)
        self.assertLessEqual(len(res.filters), 6)
        self.assertAlmostEqual(res.level_offset_db, 4.0, delta=1.0)

    def test_level_offset_is_free(self):
        cfg = opt.OptimizerConfig(n_bands=5)
        a = opt.fit(self.src, self.tgt, cfg)
        b = opt.fit(self.src, self.tgt + 9.0, cfg)
        self.assertLess(np.max(np.abs(a.eq_db - b.eq_db)), 0.05)

    def test_history_is_monotone_enough(self):
        res = opt.fit(self.src, self.tgt, opt.OptimizerConfig(n_bands=6))
        errs = [e for _, e in res.history]
        self.assertLess(errs[-1], errs[0] * 0.25)

    def test_treble_boost_is_capped(self):
        tgt = self.src + np.where(FREQ_GRID > 10000, 15.0, 0.0)
        cfg = opt.OptimizerConfig(n_bands=6, treble_boost_cap_db=6.0, max_freq=20000)
        res = opt.fit(self.src, tgt, cfg)
        mid = res.eq_db[(FREQ_GRID > 300) & (FREQ_GRID < 3000)].mean()
        self.assertLess(np.max(res.eq_db[FREQ_GRID > 10000]) - mid, 7.5)

    def test_stop_keeps_best_so_far(self):
        calls = {"n": 0}

        def stop():
            calls["n"] += 1
            return calls["n"] > 150

        res = opt.fit(self.src, self.tgt, opt.OptimizerConfig(n_bands=10), should_stop=stop)
        self.assertTrue(res.stopped)
        self.assertTrue(np.all(np.isfinite(res.eq_db)))
        self.assertLess(res.rmse_db, res.history[0][1])

    def test_placebo_band_counts_use_local_polishing_and_finish(self):
        import time
        t = time.perf_counter()
        res = opt.fit(self.src, self.tgt, opt.OptimizerConfig(n_bands=40, max_q=15))
        self.assertLess(time.perf_counter() - t, 60)
        self.assertEqual(res.requested_bands, 40)
        self.assertEqual(len(res.filters) + res.dropped_bands, 40)
        small = opt.fit(self.src, self.tgt, opt.OptimizerConfig(n_bands=10, max_q=15))
        self.assertLessEqual(res.rmse_db, small.rmse_db + 0.02)  # more bands never makes it worse

    def test_apo_profile_allows_100_bands(self):
        apo = devices.BUILTIN_DEVICES[0]
        self.assertEqual(apo.apply(opt.OptimizerConfig(n_bands=100)).n_bands, 100)

    def test_device_limits_are_respected(self):
        dev = devices.DeviceProfile("Tiny", max_bands=4, gain_min=-6, gain_max=6, q_min=0.5, q_max=3, shelves=False)
        cfg = dev.apply(opt.OptimizerConfig(n_bands=10, max_q=8))
        res = opt.fit(self.src, self.tgt, cfg)
        q = dev.quantize(res.filters)
        self.assertLessEqual(len(q), 4)
        for f in q:
            self.assertEqual(f.type, "PK")
            self.assertTrue(-6 <= f.gain <= 6 and 0.5 <= f.q <= 3)
        self.assertEqual(dev.problems(q), [])


if __name__ == "__main__":
    unittest.main()


class MaxOutTests(unittest.TestCase):
    """Max out: the widest limits, so even extreme differences are followed closely."""

    def test_max_out_follows_an_extreme_v_shape_closely(self):
        f = FREQ_GRID
        lf = np.log2(f / 1000)
        target = 20 * np.tanh(-lf * 1.2) * (lf < 0) + 16 * np.tanh(lf * 1.5) * (lf > 0)
        source = np.zeros_like(f)
        normal = opt.fit(source, target, opt.OptimizerConfig(n_bands=10))
        maxed = opt.fit(source, target, opt.max_out(opt.OptimizerConfig(n_bands=10)))
        m = f <= 8000

        def worst(r):
            return float(np.max(np.abs((r.eq_db + r.level_offset_db - target)[m])))
        self.assertLess(worst(maxed), 0.5)
        self.assertLessEqual(worst(maxed), worst(normal))

    def test_max_out_reaches_a_deep_narrow_notch(self):
        f = FREQ_GRID
        target = -20 * np.exp(-0.5 * (np.log2(f / 3000) / 0.08) ** 2)
        r = opt.fit(np.zeros_like(f), target, opt.max_out(opt.OptimizerConfig(n_bands=10)))
        at = np.argmin(np.abs(f - 3000))
        self.assertLess(abs(r.eq_db[at] + r.level_offset_db - target[at]), 2.5)

    def test_a_device_still_limits_max_out(self):
        d = devices.BUILTIN_DEVICES[1]  # a ±12 dB, 10-band PEQ
        cfg = d.apply(opt.max_out(opt.OptimizerConfig(n_bands=30)))
        self.assertEqual((cfg.max_boost_db, cfg.max_cut_db, cfg.n_bands), (d.gain_max, d.gain_min, d.max_bands))
        self.assertEqual((cfg.min_freq, cfg.max_freq), (20.0, opt.MAX_OUT_MAX_FREQ_HZ))
        self.assertLessEqual(cfg.max_q, d.q_max)



class MaxOutTrebleTests(unittest.TestCase):
    """Max out used to fit up to 20 kHz with every frequency trusted, so coupler resonances near 20 kHz drew
    several of a 10-band device's filters to ±12 dB swings there (four stacked at 19.6 kHz on a SnowSky Melody)."""

    def test_max_out_fits_to_16_khz(self):
        self.assertEqual(opt.max_out(opt.OptimizerConfig()).max_freq, opt.MAX_OUT_MAX_FREQ_HZ)
        self.assertEqual(opt.MAX_OUT_MAX_FREQ_HZ, 16000.0)

    def test_a_coupler_spike_at_19_khz_gets_no_bands(self):
        src = iem_like_curve()
        tgt = src + dsp.cascade_db(KNOWN_EQ)
        spike = dsp.cascade_db([PEQFilter("PK", 19000, 15.0, 8.0), PEQFilter("PK", 17500, -12.0, 6.0)])
        cfg = devices.DeviceProfile("ten bands", max_bands=10, gain_min=-12, gain_max=12, q_min=0.1, q_max=10,
                                    fc_min=20, fc_max=20000, shelves=True).apply(
            opt.max_out(opt.OptimizerConfig(n_bands=10, use_shelves=True)))
        res = opt.fit(src + spike, tgt, cfg)
        self.assertEqual([f for f in res.filters if f.fc > 16000 and f.type == "PK"], [])
        trusted = (FREQ_GRID >= 20) & (FREQ_GRID <= 12000)
        self.assertLess(dsp.match_rmse(src + res.eq_db - tgt, trusted), 0.5)
