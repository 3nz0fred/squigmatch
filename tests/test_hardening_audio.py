import unittest
from unittest import mock

import numpy as np

from squigmatch import audio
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

    def test_fade_spans_blocks_shorter_than_the_fade(self):
        eng = _engine()
        eng.mode = "eq"
        before = _blocks(eng, 10)[-BLOCK:]
        eng.mode = "bypass"
        out = np.vstack([before] + [eng.render(64) for _ in range(60)]).astype(np.float64)
        self.assertLess(_max_step(out), 0.02)
        self.assertEqual(eng._fade_left, 0)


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
