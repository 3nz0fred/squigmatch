import itertools
import unittest
from unittest import mock

import numpy as np

from squigmatch import audio, dsp, eq_shapes
from squigmatch.dsp import PEQFilter

BLOCK = 512


def _engine(freq=100.0, filters=None):
    """An engine playing a steady sine (small natural sample-to-sample step) through a strong bass boost."""
    eng = audio.AudioEngine()
    t = np.arange(48000) / 48000.0
    eng.custom_audio = (0.2 * np.sin(2 * np.pi * freq * t))[:, None].repeat(2, axis=1).astype(np.float32)
    eng.set_source("custom_file")
    eng.loudness_match = False   # so bypass and EQ differ in level and a hard switch is clearly audible
    eng.set_filters(filters if filters is not None else [PEQFilter("PK", 1000, 10, 1.0)])
    return eng


def _blocks(eng, n):
    return np.vstack([eng.render(BLOCK) for _ in range(n)]).astype(np.float64)


def _layer(shape="flat", strength=100.0, tones=None):
    return [PEQFilter(b["type"], b["fc"], b["gain"], b["q"]) for b in eq_shapes.layer_bands(shape, strength, tones)["bands"]]


def _max_step(x):
    return float(np.max(np.abs(np.diff(x, axis=0))))


class FadeTests(unittest.TestCase):
    def _toggle_step(self, mode_from, mode_to, fade_len=None):
        eng = _engine()
        if fade_len is not None:
            eng._fade_len = fade_len
        eng.mode = mode_from
        before = _blocks(eng, 20)[-BLOCK:]
        eng.mode = mode_to
        return _max_step(np.vstack([before, _blocks(eng, 6)]))   # includes the step across the switch

    def test_ab_toggle_is_crossfaded(self):
        natural = 0.2 * 2 * np.pi * 100 / 48000 * 4   # generous bound for the signal's own step (EQ boosts it)
        for a, b in (("eq", "bypass"), ("bypass", "eq"), ("eq", "delta")):
            hard = self._toggle_step(a, b, fade_len=1)
            soft = self._toggle_step(a, b)
            self.assertGreater(hard, 5 * natural, f"{a}->{b}: control should click")
            self.assertLess(soft, natural * 1.5, f"{a}->{b}")

    def test_section_count_change_has_no_discontinuity(self):
        def step(fade_len=None):
            eng = _engine(filters=[PEQFilter("PK", 1000, 10, 1.0)])
            if fade_len is not None:
                eng._fade_len = fade_len
            before = _blocks(eng, 20)[-BLOCK:]
            eng.set_filters([PEQFilter("PK", 100, 10, 1.0)] + [PEQFilter("PK", 100 * (i + 2), 6, 1.0) for i in range(4)])
            return _max_step(np.vstack([before, _blocks(eng, 6)]))

        self.assertGreater(step(fade_len=1), 0.02)    # control: a hard switch to a zeroed filter clicks
        self.assertLess(step(), 0.02)

    def test_source_change_is_crossfaded_and_finite(self):
        eng = _engine()
        before = _blocks(eng, 10)[-BLOCK:]
        eng.set_source("pink_noise")
        out = np.vstack([before, _blocks(eng, 6)])
        self.assertTrue(np.all(np.isfinite(out)))
        self.assertLess(abs(out[BLOCK, 0] - out[BLOCK - 1, 0]), 0.01)   # the switch itself starts silent (a hard cut would jump)
        self.assertLess(abs(out[BLOCK + 40, 0] - out[BLOCK - 1, 0]), 0.05)

    def test_a_new_preamp_while_playing_is_crossfaded(self):
        natural = 0.2 * 2 * np.pi * 100 / 48000 * 4

        def step(fade_len=None):
            eng = _engine()
            if fade_len is not None:
                eng._fade_len = fade_len
            eng.set_filters([PEQFilter("PK", 1000, 10, 1.0)], 0.0)
            before = _blocks(eng, 20)[-BLOCK:]
            eng.set_filters([PEQFilter("PK", 1000, 10, 1.0)], -12.0)   # only the level changes
            return _max_step(np.vstack([before, _blocks(eng, 6)]))

        self.assertGreater(step(fade_len=1), 3 * natural)   # control: a jump in level clicks
        self.assertLess(step(), natural * 1.5)

    def test_fade_spans_blocks_shorter_than_the_fade(self):
        eng = _engine()
        eng.mode = "eq"
        before = _blocks(eng, 10)[-BLOCK:]
        eng.mode = "bypass"
        out = np.vstack([before] + [eng.render(64) for _ in range(60)]).astype(np.float64)
        self.assertLess(_max_step(out), 0.02)
        self.assertEqual(eng._fade_left, 0)


def _db(ratio):
    return 20 * np.log10(ratio)


class EqChangeTests(unittest.TestCase):
    """A new EQ while playing must not thump: never more than 1 dB over the louder of the two steady sounds."""

    B = 1024   # the stream's own block size

    @classmethod
    def setUpClass(cls):
        t = np.arange(48000) / 48000.0
        tone = (0.35 * np.sin(2 * np.pi * 60 * t))[:, None].repeat(2, axis=1).astype(np.float32)
        eng = audio.AudioEngine()
        cls.sources = {"60 Hz": tone, "pink": eng.buffer_for("pink_noise"), "pad": eng.buffer_for("harmonic_pad")}
        ids = [s["id"] for s in eq_shapes.load_library()["shapes"]]
        cls.shapes = {i: _layer(i) or [PEQFilter("PK", 1000, 0.0, 0.7)] for i in ids}

    def setUp(self):
        self._steady = {}

    def _engine(self, source):
        eng = audio.AudioEngine()
        eng.custom_audio = self.sources[source]
        eng.set_source("custom_file")
        return eng

    def _steady_of(self, source, filters):
        """What this EQ sounds like once settled: one whole loop, sample for sample."""
        key = (source, tuple((f.type, f.fc, f.gain, f.q) for f in filters))
        if key not in self._steady:
            from scipy.signal import sosfilt
            buf = self.sources[source].astype(np.float64)
            sos = dsp.filters_to_sos(filters, 48000)
            y = sosfilt(sos, np.concatenate([buf, buf]), axis=0)[len(buf):]
            self._steady[key] = y * 10 ** (dsp.preamp_for(filters, fs=48000) / 20)
        return self._steady[key]

    def _worst_over(self, source, a, b, starts=(20, 23)):
        """Peak dB over the louder steady sound, switching from EQ a to EQ b while playing."""
        eng, worst = self._engine(source), -99.0
        sa, sb = self._steady_of(source, a), self._steady_of(source, b)
        for start in starts:
            eng.set_filters(a)
            eng._zi, eng._pos = None, 0
            for _ in range(start):
                eng.render(self.B)
            at = np.arange(eng._pos - 4800, eng._pos + 12 * self.B) % len(sa)
            eng.set_filters(b)
            out = np.vstack([eng.render(self.B) for _ in range(12)])
            loudest = max(np.abs(sa[at]).max(), np.abs(sb[at]).max())
            worst = max(worst, float(_db(np.abs(out).max() / loudest)))
        return worst

    def _check(self, pairs, sources=("60 Hz", "pink", "pad")):
        bad = []
        for source in sources:
            for name, a, b in pairs:
                over = self._worst_over(source, a, b)
                if over > 1.0:
                    bad.append("%s on %s: %+.1f dB" % (name, source, over))
        self.assertEqual(bad, [], "%d changes thump" % len(bad))

    def test_every_shape_to_every_other_shape(self):
        self._check([(a + " > " + b, self.shapes[a], self.shapes[b])
                     for a, b in itertools.permutations(self.shapes, 2)])

    def test_tone_slider_jumps(self):
        jumps = [("bass", -8, 8), ("bass", 8, -8), ("bass", 0.5, 8), ("tilt", -4, 4), ("low_volume", 0.5, 8)]
        pairs = [("%s %s > %s" % j, _layer(tones={j[0]: j[1]}), _layer(tones={j[0]: j[2]})) for j in jumps]
        pairs += [("Big V 5 > 150", _layer("big_v", 5.0), _layer("big_v", 150.0))]
        self._check(pairs)

    def test_undo_and_start_from(self):
        fit = [PEQFilter("PK", 40.0 * 2 ** i, 3.0 if i % 2 == 0 else -2.0, 1.2) for i in range(9)]
        preset = [PEQFilter("LSC", 105, 6, 0.7)] + [
            PEQFilter("PK", 60.0 * 2 ** i, -3.0 if i % 2 == 0 else 2.5, 2.0) for i in range(8)]
        blank = [PEQFilter("PK", f, 0.0, 0.7) for f in (20.0, 112.5, 632.5, 3556.6, 20000.0)]
        pairs = [("fit > preset", fit, preset), ("preset > fit", preset, fit), ("fit > blank", fit, blank),
                 ("blank > fit", blank, fit),
                 ("fit+bass > fit+air", fit + _layer("bass_lift"), fit + _layer("more_air")),
                 ("fit+air > fit+bass", fit + _layer("more_air"), fit + _layer("bass_lift"))]
        self._check(pairs)

    def test_bands_swapping_order(self):
        low, high = PEQFilter("PK", 30, 10, 4.0), PEQFilter("PK", 3000, -3, 1.0)
        self._check([("low, high > high, low", [low, high], [high, low]),
                     ("high, low > low, high", [high, low], [low, high])])

    def _drag(self, block, settings, source="60 Hz"):
        """A new setting before every block. Returns the sound, the samples filtered per block, and the engine."""
        eng = self._engine(source)
        eng.set_filters(settings[0])
        for _ in range(20):
            eng.render(block)
        work = []
        real = audio.load_signal()

        def counting(sos, x, **kw):
            work[-1] += len(x)
            return real(sos, x, **kw)

        out = []
        with mock.patch.object(audio, "sosfilt", counting):
            for filters in settings:
                eng.set_filters(filters)
                work.append(0)
                out.append(eng.render(block))
        return np.vstack(out).astype(np.float64), work, eng

    def _check_drag(self, block, settings):
        out, work, eng = self._drag(block, settings)
        steady = [self._steady_of("60 Hz", f) for f in settings[::4]]
        loud = max(np.abs(s).max() for s in steady)
        quiet = min(np.abs(s).max() for s in steady)
        # no dip and no thump: every 60 Hz cycle stays between the quietest and the loudest setting
        cycles = np.abs(out[:len(out) // 800 * 800, 0]).reshape(-1, 800).max(axis=1)
        self.assertGreater(_db(cycles.min() / quiet), -1.0)
        self.assertLess(_db(cycles.max() / loud), 1.0)
        # no zipper noise or clicks: next to nothing above 1 kHz (switching with no fade gives about -22 dB)
        from scipy.signal import butter, sosfilt
        high = sosfilt(butter(8, 1000, "highpass", fs=48000, output="sos"), out[:, 0])[4800:]
        self.assertLess(_db(np.abs(high).max() / loud), -60.0)
        # the same work at the end as at the start, and never more than warm-up, new voice and old voice
        half = len(work) // 2
        self.assertEqual(max(work[:half]), max(work[half:]))
        self.assertLessEqual(max(work), audio.WARM_SAMPLES + 2 * block)
        # the drag stops: the last setting is what plays
        for _ in range(4):
            eng.render(block)
        at = np.arange(eng._pos, eng._pos + block) % 48000
        np.testing.assert_allclose(eng.render(block), self._steady_of("60 Hz", settings[-1])[at], atol=2e-3)

    def test_a_continuous_drag_stays_smooth(self):
        def settings(n, period):
            return [_layer(tones={"bass": round(8 * float(np.sin(2 * np.pi * k / period)), 1)}) for k in range(n)]

        self._check_drag(1024, settings(250, 47))   # over five seconds, a change in every block
        self._check_drag(256, settings(1000, 188))  # changes arrive while a fade is still running


class SnapshotTests(unittest.TestCase):
    def test_settings_live_in_the_state_tuple(self):
        eng = _engine()
        eng.mode = "delta"
        eng.loudness_match = False
        self.assertEqual(eng._state[3:], ("custom_file", "delta", False))
        self.assertEqual((eng.mode, eng.loudness_match, eng.source), ("delta", False, "custom_file"))
        eng.set_filters([PEQFilter("PK", 500, 3, 1.0)])           # republishing keeps the flags
        self.assertEqual(eng._state[3:], ("custom_file", "delta", False))
        self.assertEqual(eng.bypass_gain(), 1.0)
        eng.loudness_match = True
        self.assertEqual(eng.bypass_gain(), eng._state[2])

    def test_render_reads_the_state_once(self):
        reads = []

        class Counting(audio.AudioEngine):
            @property
            def _state(self):
                reads.append(1)
                return self.__dict__["_st"]

            @_state.setter
            def _state(self, v):
                self.__dict__["_st"] = v

        eng = Counting()
        eng.set_filters([PEQFilter("PK", 500, 3, 1.0)])
        reads.clear()
        eng.render(BLOCK)
        self.assertEqual(len(reads), 1)

    def test_render_never_generates_a_source(self):
        eng = _engine()
        eng.set_source("pink_noise")
        with mock.patch.object(audio, "generate_source", side_effect=AssertionError("generated on the audio thread")):
            for mode in ("eq", "bypass", "delta"):
                eng.mode = mode
                self.assertEqual(eng.render(BLOCK).shape, (BLOCK, 2))


class StreamLockTests(unittest.TestCase):
    def test_audio_engine_start_and_stop_hold_sd_lock(self):
        from squigmatch.hwpeq import discovery

        calls = []

        class FakeStream:
            def __init__(self, **_kw):
                self.assert_locked("OutputStream")

            @staticmethod
            def assert_locked(name):
                assert discovery.SD_LOCK.locked(), f"{name} called without SD_LOCK"
                calls.append(name)

            def start(self):
                self.assert_locked("start")

            def stop(self):
                self.assert_locked("stop")

            def close(self):
                self.assert_locked("close")

        eng = _engine()
        fake_sd = mock.SimpleNamespace(OutputStream=FakeStream) if hasattr(mock, "SimpleNamespace") else None
        if fake_sd is None:
            import types
            fake_sd = types.SimpleNamespace(OutputStream=FakeStream)
        with mock.patch.object(audio, "sd", fake_sd), \
                mock.patch.object(audio, "AUDIO_AVAILABLE", True), \
                mock.patch.object(audio, "load_signal", lambda: None):
            eng.available = True
            eng.start()
            self.assertTrue(eng.is_playing)
            eng.stop()
            self.assertFalse(eng.is_playing)
        self.assertEqual(calls, ["OutputStream", "start", "stop", "close"])


if __name__ == "__main__":
    unittest.main()
