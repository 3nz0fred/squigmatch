"""Real-time A/B audition engine.

Thread-safety: the GUI only ever *replaces* `self._state` (one tuple, one assignment), and the
filter memory `_zi` is owned by the audio callback. The old version mutated `sos` and `zi` in two
steps from the GUI thread, so a band-count change could crash the stream.
"""
from __future__ import annotations

from fractions import Fraction

import numpy as np
from scipy.signal import resample_poly, sosfilt, welch

from . import dsp

try:
    import sounddevice as sd
    import soundfile as sf
    AUDIO_AVAILABLE = True
    AUDIO_ERROR = ""
except Exception as e:  # noqa: BLE001 - missing package, missing PortAudio library, or PortAudio failing to start
    sd = sf = None
    AUDIO_AVAILABLE = False
    AUDIO_ERROR = f"{type(e).__name__}: {e}"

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


class AudioEngine:
    def __init__(self, fs: int = int(dsp.FS_DEFAULT)):
        self.fs = fs
        self.available = AUDIO_AVAILABLE
        self.stream = None
        self.mode = "eq"              # "eq" | "bypass" | "delta"
        self.loudness_match = True
        self.source = "pink_noise"
        self.custom_audio = None
        # (sos, eq_gain, bypass_gain) - replaced atomically by _publish()
        self._state = (_IDENTITY_SOS, 1.0, 1.0)
        self._filters: list = []
        self._preamp_db: float | None = None   # None: the preamp that keeps the EQ from clipping
        self._buffers: dict[str, np.ndarray] = {}
        self._band_power: dict[str, np.ndarray] = {}
        # callback-owned
        self._zi = None
        self._pos = 0
        self._cb_source = None

    @property
    def is_playing(self) -> bool:
        return self.stream is not None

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
        self.source = name
        self._publish()  # the loudness match depends on what is playing

    def band_power(self, name: str) -> np.ndarray:
        """The signal's power in each band of the analysis grid (cached per source)."""
        if name not in self._band_power:
            buf = self.buffer_for(name).astype(np.float64)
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
        filters = self._filters
        sos = dsp.filters_to_sos(filters, self.fs)
        preamp_db = dsp.preamp_for(filters, fs=self.fs) if self._preamp_db is None else self._preamp_db
        eq_db = dsp.cascade_db(filters, fs=self.fs)
        # K-weighted loudness of the EQ path relative to the raw signal, for the signal that is playing
        eq_path_loudness_db = dsp.loudness_gain_db(eq_db, self.band_power(self.source)) + preamp_db
        self._state = (sos, 10 ** (preamp_db / 20), 10 ** (eq_path_loudness_db / 20))

    def bypass_gain(self) -> float:
        return self._state[2] if self.loudness_match else 1.0

    def load_file(self, path):
        if not self.available:
            raise RuntimeError(f"Audio playback unavailable: {AUDIO_ERROR}")
        data, sr = sf.read(path, dtype="float32", always_2d=True)
        if data.shape[0] == 0:
            raise ValueError("The audio file is empty.")
        data = np.column_stack([data[:, 0], data[:, 0]]) if data.shape[1] == 1 else data[:, :2]
        if sr != self.fs:
            ratio = Fraction(self.fs, int(sr)).limit_denominator(1000)
            data = resample_poly(data, ratio.numerator, ratio.denominator, axis=0).astype(np.float32)
        self.custom_audio = data
        self._band_power.pop("custom_file", None)
        self.source = "custom_file"
        self._publish()

    def render(self, frames: int) -> np.ndarray:
        """Produce the next block (the audio callback calls this; tests call it directly)."""
        sos, eq_gain, loud_gain = self._state
        if self._cb_source != self.source:
            self._cb_source, self._pos = self.source, 0
        buf = self.buffer_for(self.source)
        if self._zi is None or self._zi.shape[0] != sos.shape[0]:
            self._zi = np.zeros((sos.shape[0], 2, 2))
        idx = (self._pos + np.arange(frames)) % len(buf)  # wraps, and copes with buffers shorter than a block
        self._pos = int((self._pos + frames) % len(buf))
        x = buf[idx].astype(np.float64)
        y, self._zi = sosfilt(sos, x, axis=0, zi=self._zi)
        bypass = loud_gain if self.loudness_match else 1.0
        if self.mode == "eq":
            out = y * eq_gain
        elif self.mode == "delta":
            out = (y - x) * eq_gain   # only what the EQ adds or removes: silent wherever the EQ is flat
        else:
            out = x * bypass
        return np.clip(out, -0.99, 0.99).astype(np.float32)

    def _callback(self, outdata, frames, time_info, status):  # noqa: ARG002
        try:
            outdata[:] = self.render(frames)
        except Exception:  # never let an exception kill the audio thread
            outdata.fill(0)

    def start(self):
        if not self.available:
            raise RuntimeError(f"Audio playback unavailable: {AUDIO_ERROR}")
        if self.stream is None:
            self.buffer_for(self.source)
            self._zi = None
            self.stream = sd.OutputStream(samplerate=self.fs, channels=2, dtype="float32", blocksize=1024,
                                          callback=self._callback)
            self.stream.start()

    def stop(self):
        if self.stream is not None:
            try:
                self.stream.stop()
                self.stream.close()
            finally:
                self.stream = None
