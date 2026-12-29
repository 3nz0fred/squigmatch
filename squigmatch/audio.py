"""Real-time A/B audition engine.

Thread-safety: the GUI only ever *replaces* `self._state` (one immutable tuple: filter, gains, source, mode and
loudness-match flag; one assignment), and the filter memory `_zi` is owned by the audio callback, which
reads the tuple once per block. The old version mutated `sos` and `zi` in two
steps from the GUI thread, so a band-count change could crash the stream.
"""
from __future__ import annotations

import re
from fractions import Fraction

import numpy as np

from . import dsp
from .hwpeq.discovery import SD_LOCK, restart_portaudio

try:
    import sounddevice as sd
    import soundfile as sf
    AUDIO_AVAILABLE = True
    AUDIO_ERROR = ""
except Exception as e:  # noqa: BLE001 - missing package, missing PortAudio library, or PortAudio failing to start
    sd = sf = None
    AUDIO_AVAILABLE = False
    AUDIO_ERROR = f"{type(e).__name__}: {e}"

sosfilt = None   # scipy.signal.sosfilt, set by load_signal(): scipy.signal takes over a second to import


WARM_SAMPLES = 16384   # a new filter first runs over this much of the loop (0.34 s), so it starts already settled


def load_signal():
    """Import scipy.signal's filter on demand (never inside the audio callback). The main window calls this in
    the background after start-up, and start() calls it before the stream opens."""
    global sosfilt
    if sosfilt is None:
        from scipy.signal import sosfilt as _sosfilt
        sosfilt = _sosfilt
    return sosfilt


SOURCES = ("pink_noise", "bass_transient", "harmonic_pad", "sine_sweep", "custom_file")
_IDENTITY_SOS = np.array([[1.0, 0.0, 0.0, 1.0, 0.0, 0.0]])


def generate_source(name: str, fs: int, seconds: float = 10.0) -> np.ndarray:
    n = int(fs * seconds)
    t = np.arange(n) / fs
    rng = np.random.default_rng(101)
    if name == "sine_sweep":
        k = np.log(20000.0 / 20.0) / seconds
        s = 0.35 * np.sin(2 * np.pi * 20.0 * (np.exp(k * t) - 1.0) / k)
        return np.column_stack([s, s]).astype(np.float32)
    if name == "bass_transient":
        beat = np.zeros(n)
        blen = int(60.0 / 108.0 * fs)
        lt = np.arange(blen) / fs
        for s0 in range(0, n - blen, blen):
            kick = 0.55 * np.sin(2 * np.pi * np.cumsum(42.0 + 110.0 * np.exp(-lt * 32.0)) / fs) * np.exp(-lt * 6.5)
            ht = np.roll(lt, blen // 2)
            hat = 0.18 * rng.standard_normal(blen) * np.exp(-ht * 45.0) * (ht < 0.15)
            beat[s0:s0 + blen] = np.clip(kick + hat, -0.8, 0.8)
        return np.column_stack([beat, beat]).astype(np.float32)
    if name == "harmonic_pad":
        left, right = np.zeros(n), np.zeros(n)
        for i, cf in enumerate((130.81, 196.00, 246.94, 293.66, 329.63, 369.99, 587.33)):
            for h in range(1, 10):
                if cf * h < 18000.0:
                    amp = (0.12 / h ** 1.15) * (1.0 + 0.15 * np.sin(2 * np.pi * 0.4 * t + i))
                    left += amp * np.sin(2 * np.pi * cf * h * t)
                    right += amp * np.sin(2 * np.pi * cf * (1.0 + (i - 3) * 0.0008) * h * t + 0.4)
        pad = np.column_stack([left, right])
        return (pad / (np.max(np.abs(pad)) + 1e-9) * 0.4).astype(np.float32)
    # pink noise (default): 1/sqrt(f) amplitude shaping
    freqs = np.fft.rfftfreq(n, d=1.0 / fs)
    scale = np.where(freqs > 0, 1.0 / np.sqrt(np.maximum(freqs, 20.0)), 0.0)
    pink = np.column_stack([np.fft.irfft(np.fft.rfft(rng.standard_normal(n)) * scale, n=n) for _ in range(2)])
    return (pink / (np.max(np.abs(pink)) + 1e-9) * 0.35).astype(np.float32)


FADE_SECONDS = 0.025   # crossfade length for A/B, source and filter-structure changes


class AudioEngine:
    def __init__(self, fs: int = int(dsp.FS_DEFAULT)):
        self.fs = fs
        self.available = AUDIO_AVAILABLE
        self.stream = None
        self.custom_audio = None
        self.custom_name = ""     # the loaded file's name, "" when none is loaded
        self._source = "pink_noise"
        # (sos, eq_gain, loudness_gain, source, mode, loudness_match) - one immutable snapshot, replaced
        # atomically; render() reads it once per block so a block never mixes old and new settings.
        # mode is "eq" | "bypass" | "delta".
        self._state = (_IDENTITY_SOS, 1.0, 1.0, "pink_noise", "eq", True)
        self._filters: list = []
        self._preamp_db: float | None = None   # None: the preamp that keeps the EQ from clipping
        self._buffers: dict[str, np.ndarray] = {}
        self._band_power: dict[str, np.ndarray] = {}
        # callback-owned
        self._zi = None
        self._pos = 0
        self._cb_buf = None       # buffer / filter / settings the previous block was rendered with
        self._cb_sos = None
        self._cb_cfg = None
        self._cb_key = None
        self._fade_left = 0       # frames of crossfade still to play
        self._fade_old = None     # (sos, zi, buf, pos) of the outgoing voice, or None for a settings-only fade
        self._fade_cfg = None
        self._fade_len = max(1, int(FADE_SECONDS * fs))
        self._warm_back = np.arange(-WARM_SAMPLES, 0)
        self._warm_x32 = np.empty((WARM_SAMPLES, 2), np.float32)
        self._warm_x = np.empty((WARM_SAMPLES, 2))
        self._cap = 0
        self._ensure_scratch(4096)

    # --- settings the GUI flips; each is one atomic replacement of the state snapshot -------------
    @property
    def mode(self) -> str:
        return self._state[4]

    @mode.setter
    def mode(self, value: str):
        self._state = self._state[:4] + (value,) + self._state[5:]

    @property
    def loudness_match(self) -> bool:
        return self._state[5]

    @loudness_match.setter
    def loudness_match(self, value: bool):
        self._state = self._state[:5] + (bool(value),)

    @property
    def source(self) -> str:
        return self._state[3]

    @source.setter
    def source(self, name: str):
        self._source = name
        self._publish()

    @property
    def is_playing(self) -> bool:
        """Whether sound is really going out: a stream whose device was lost stays behind, inactive."""
        stream = self.stream
        if stream is None:
            return False
        try:
            return bool(getattr(stream, "active", True))
        except Exception:  # noqa: BLE001 - PortAudio can't say: then it isn't playing
            return False

    def buffer_for(self, name: str) -> np.ndarray:
        if name == "custom_file" and self.custom_audio is not None:
            return self.custom_audio
        if name not in self._buffers:
            self._buffers[name] = generate_source(name if name in SOURCES else "pink_noise", self.fs)
        return self._buffers[name]

    def set_source(self, name: str):
        """Switch test signal. Buffers are generated here (GUI thread), never inside the audio callback."""
        if name == "custom_file" and self.custom_audio is None:
            raise ValueError("Load an audio file first.")
        self.buffer_for(name)
        self.source = name   # publishes: the loudness match depends on what is playing

    def band_power(self, name: str) -> np.ndarray:
        """The signal's power in each band of the analysis grid (cached per source)."""
        if name not in self._band_power:
            buf = self.buffer_for(name).astype(np.float64)
            from scipy.signal import welch   # loaded on first use: scipy.signal is slow to import
            freqs, psd = welch(buf, fs=self.fs, nperseg=min(len(buf), 32768), axis=0)
            self._band_power[name] = dsp.grid_band_power(freqs, psd.sum(axis=1))
        return self._band_power[name]

    def set_filters(self, filters, preamp_db: float | None = None):
        """The EQ to play. `preamp_db` (optional) replaces the automatic clip-free preamp, e.g. a manual EQ's."""
        self._filters = list(filters)
        self._preamp_db = preamp_db
        self._publish()

    def _publish(self):
        """Compute the new DSP state, then publish it with one assignment."""
        filters, source = self._filters, self._source
        sos = dsp.filters_to_sos(filters, self.fs)
        preamp_db = dsp.preamp_for(filters, fs=self.fs) if self._preamp_db is None else self._preamp_db
        eq_db = dsp.cascade_db(filters, fs=self.fs)
        # K-weighted loudness of the EQ path relative to the raw signal, for the signal that is playing.
        # band_power() also creates the source's buffer, so a published source always has one.
        eq_path_loudness_db = dsp.loudness_gain_db(eq_db, self.band_power(source)) + preamp_db
        mode, loudness_match = self._state[4], self._state[5]
        self._state = (sos, 10 ** (preamp_db / 20), 10 ** (eq_path_loudness_db / 20), source, mode, loudness_match)

    def bypass_gain(self) -> float:
        return self._state[2] if self._state[5] else 1.0

    def load_file(self, path):
        if not self.available:
            raise RuntimeError(f"Audio playback unavailable: {AUDIO_ERROR}")
        data, sr = sf.read(path, dtype="float32", always_2d=True)
        if data.shape[0] == 0:
            raise ValueError("The audio file is empty.")
        data = np.column_stack([data[:, 0], data[:, 0]]) if data.shape[1] == 1 else data[:, :2]
        if sr != self.fs:
            ratio = Fraction(self.fs, int(sr)).limit_denominator(1000)
            from scipy.signal import resample_poly
            data = resample_poly(data, ratio.numerator, ratio.denominator, axis=0).astype(np.float32)
        self.custom_audio = data
        self.custom_name = re.split(r"[\\/]", str(path))[-1]
        self._band_power.pop("custom_file", None)
        self.source = "custom_file"

    # --- audio thread ---------------------------------------------------------------------------
    def _ensure_scratch(self, frames: int):
        """Per-block work arrays, sized to the largest block seen and reused (they grow only on a bigger block)."""
        if frames <= self._cap:
            return
        self._cap = frames
        self._ramp = np.arange(frames)
        self._idx = np.empty(frames, np.intp)
        self._x32 = np.empty((frames, 2), np.float32)
        self._x = np.empty((frames, 2))
        self._xo = np.empty((frames, 2))

    def _read(self, buf, pos: int, frames: int, out: np.ndarray) -> int:
        """Copy `frames` samples of `buf` from `pos` into `out`; returns the new position."""
        idx = self._idx[:frames]
        np.add(self._ramp[:frames], pos, out=idx)
        # mode="wrap" loops the buffer, and copes with buffers shorter than a block
        np.take(buf, idx, axis=0, out=self._x32[:frames], mode="wrap")
        out[:frames] = self._x32[:frames]
        return int((pos + frames) % len(buf))

    def _settled(self, sos, buf, pos: int) -> np.ndarray:
        """Filter memory as if `sos` had been playing `buf` up to `pos`. Memory left by other coefficients, or
        none at all, comes out as a thump."""
        np.take(buf, pos + self._warm_back, axis=0, out=self._warm_x32, mode="wrap")
        self._warm_x[:] = self._warm_x32
        filt = sosfilt or load_signal()
        return filt(sos, self._warm_x, axis=0, zi=np.zeros((sos.shape[0], 2, 2)))[1]

    @staticmethod
    def _mix(x, y, cfg):
        mode, eq_gain, bypass_gain = cfg
        if mode == "eq":
            return y * eq_gain
        if mode == "delta":
            # (y - x) is what the EQ adds or removes *including its phase shift*, so it is NOT silent where
            # the magnitude is flat (about -14 dB residual 1.5 octaves from a +6 dB peak). It shows how much
            # the EQ changes the waveform, not only its magnitude response.
            return (y - x) * eq_gain
        return x * bypass_gain

    def render(self, frames: int) -> np.ndarray:
        """Produce the next block (the audio callback calls this; tests call it directly)."""
        sos, eq_gain, loud_gain, source, mode, loudness_match = self._state   # one snapshot per block
        cfg = (mode, eq_gain, loud_gain if loudness_match else 1.0)
        key = (mode, loudness_match)
        buf = self.buffer_for(source)   # always a cache hit: set_source()/_publish() made it on the GUI thread
        self._ensure_scratch(frames)
        if self._fade_left > 0 and self._zi is not None:
            # a change that arrives during a fade waits for it to end: cutting a fade short clicks
            sos, cfg, key, buf = self._cb_sos, self._cb_cfg, self._cb_key, self._cb_buf

        if self._zi is None or self._cb_buf is None:      # fresh start (or reset): nothing to fade from
            self._zi = np.zeros((sos.shape[0], 2, 2))
            self._fade_left, self._fade_old = 0, None
        elif buf is not self._cb_buf or not np.array_equal(sos, self._cb_sos):
            # new source or new filters: the old voice plays out while the new one fades in
            self._fade_old = (self._cb_sos, self._zi, self._cb_buf, self._pos)
            self._fade_cfg, self._fade_left = self._cb_cfg, self._fade_len
            if buf is not self._cb_buf:
                self._pos, self._zi = 0, np.zeros((sos.shape[0], 2, 2))
            else:
                self._zi = self._settled(sos, buf, self._pos)
        elif key != self._cb_key or cfg != self._cb_cfg:   # A/B, mode or level change: fade between the two
            self._fade_old, self._fade_cfg, self._fade_left = None, self._cb_cfg, self._fade_len

        x = self._x[:frames]
        self._pos = self._read(buf, self._pos, frames, x)
        filt = sosfilt or load_signal()   # start() loads it first; this only covers direct callers (tests)
        y, self._zi = filt(sos, x, axis=0, zi=self._zi)
        out = self._mix(x, y, cfg)

        if self._fade_left > 0:
            n = min(frames, self._fade_left)
            if self._fade_old is not None:
                osos, ozi, obuf, opos = self._fade_old
                xo = self._xo[:n]
                opos = self._read(obuf, opos, n, xo)
                yo, ozi = filt(osos, xo, axis=0, zi=ozi)
                self._fade_old = (osos, ozi, obuf, opos)
                old = self._mix(xo, yo, self._fade_cfg)
            else:
                old = self._mix(x[:n], y[:n], self._fade_cfg)
            w = ((self._fade_len - self._fade_left + 1 + self._ramp[:n]) / self._fade_len)[:, None]
            out[:n] = old * (1.0 - w) + out[:n] * w
            self._fade_left -= n
            if self._fade_left == 0:
                self._fade_old = None
        self._cb_buf, self._cb_sos, self._cb_cfg, self._cb_key = buf, sos, cfg, key
        np.clip(out, -0.99, 0.99, out=out)
        return out.astype(np.float32)

    def _callback(self, outdata, frames, time_info, status):  # noqa: ARG002
        try:
            outdata[:] = self.render(frames)
        except Exception:  # never let an exception kill the audio thread
            outdata.fill(0)

    def start(self):
        if not self.available:
            raise RuntimeError(f"Audio playback unavailable: {AUDIO_ERROR}")
        if self.stream is not None and not self.is_playing:
            self.stop()     # the device was lost: put the old stream away and open a new one
        if self.stream is None:
            load_signal()
            self.buffer_for(self.source)
            self._zi = None
            with SD_LOCK:
                if self.stream is None:
                    try:
                        self.stream = self._open_stream()
                    except Exception as failed:
                        # after a device comes or goes, PortAudio has to be started again to see it
                        if not hasattr(sd, "_initialize"):
                            raise
                        try:
                            restarted = restart_portaudio(sd)
                        except Exception:  # noqa: BLE001 - e.g. the audio service is restarting: next Play tries again
                            restarted = False
                        if not restarted:
                            raise failed
                        self.stream = self._open_stream()

    def _open_stream(self):
        stream = sd.OutputStream(samplerate=self.fs, channels=2, dtype="float32", blocksize=1024,
                                 callback=self._callback)
        try:
            stream.start()
        except Exception:
            try:
                stream.close()
            except Exception:  # noqa: BLE001
                pass
            raise
        return stream

    def stop(self):
        if self.stream is not None:
            with SD_LOCK:
                if self.stream is not None:
                    stream, self.stream = self.stream, None
                    for end in (stream.stop, stream.close):
                        try:
                            end()
                        except Exception:  # noqa: BLE001 - a lost device fails both; the stream is gone anyway
                            pass
