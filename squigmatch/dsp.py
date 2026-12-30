"""Pure DSP: the analysis grid, RBJ biquads, cascade responses, smoothing and FR-file parsing.

Everything here is side-effect free and unit tested (tests/test_dsp.py).
"""
from __future__ import annotations

import math
import re
from dataclasses import dataclass, asdict, replace

import numpy as np
from scipy.interpolate import PchipInterpolator
from scipy.ndimage import gaussian_filter1d

FS_DEFAULT = 48000.0
N_FREQ_POINTS = 500
FREQ_GRID = np.geomspace(20.0, 20000.0, N_FREQ_POINTS)
LOG2_GRID = np.log2(FREQ_GRID)
GRID_OCT_STEP = float(LOG2_GRID[1] - LOG2_GRID[0])  # ~1/50 octave

TYPE_CODE = {"PK": 0, "LSC": 1, "HSC": 2}
CODE_TYPE = {v: k for k, v in TYPE_CODE.items()}
DB_PER_LN_POWER = 10.0 / math.log(10.0)  # 10*log10(x) == DB_PER_LN_POWER * ln(x)


@dataclass(frozen=True)
class PEQFilter:
    type: str   # "PK" | "LSC" | "HSC"
    fc: float   # Hz
    gain: float  # dB
    q: float

    def as_dict(self) -> dict:
        return asdict(self)

    @staticmethod
    def from_dict(d: dict) -> "PEQFilter":
        return PEQFilter(str(d["type"]).upper(), float(d["fc"]), float(d["gain"]), float(d["q"]))


def edit_filter(f: PEQFilter, field: str, text: str) -> PEQFilter:
    """One fitted row, shared by Qt and the bridge."""
    if field == "type":
        value = text.strip().upper()
        if value not in TYPE_CODE:
            raise ValueError("type must be PK, LSC or HSC")
        return replace(f, type=value)
    limits = {"fc": (10, 22000, "frequency must be 10–22000 Hz"),
              "gain": (-30, 30, "gain must be within ±30 dB"),
              "q": (0.05, 50, "Q must be 0.05–50")}
    if field not in limits:
        raise ValueError("unknown filter field")
    lo, hi, message = limits[field]
    x = float(text)
    if not lo <= x <= hi:
        raise ValueError(message)
    return replace(f, **{field: x})


def _z_terms(freqs, fs):
    w = 2.0 * np.pi * np.asarray(freqs, dtype=np.float64) / fs
    return np.exp(-1j * w), np.exp(-2j * w)


Z1, Z2 = _z_terms(FREQ_GRID, FS_DEFAULT)


def z_terms(freqs=FREQ_GRID, fs=FS_DEFAULT):
    if freqs is FREQ_GRID and fs == FS_DEFAULT:
        return Z1, Z2
    return _z_terms(freqs, fs)


def biquad_coeffs(fc, gain, q, codes, fs=FS_DEFAULT):
    """RBJ Audio-EQ-Cookbook coefficients (b0, b1, b2, a0, a1, a2), vectorised over bands.

    Accepts complex inputs so the optimizer can take exact complex-step derivatives.
    """
    fc, gain, q = np.asarray(fc), np.asarray(gain), np.asarray(q)
    codes = np.asarray(codes)
    w0 = (2.0 * np.pi / fs) * fc
    cw, sw = np.cos(w0), np.sin(w0)
    A = 10.0 ** (gain / 40.0)
    alpha = sw / (2.0 * q)

    pk = (1.0 + alpha * A, -2.0 * cw, 1.0 - alpha * A, 1.0 + alpha / A, -2.0 * cw, 1.0 - alpha / A)
    # A single peak code applies to the whole bank, including batched derivatives.
    # Keep the general path for parameter broadcasting and dtype promotion.
    if (codes.shape == (1,) and codes[0] == TYPE_CODE["PK"]
            and fc.shape == gain.shape == q.shape
            and (fc.ndim == 1 or (fc.ndim == 2 and fc.shape[0] == 3))
            and fc.dtype == gain.dtype == q.dtype
            and fc.dtype in (np.float64, np.complex128)):
        return pk

    s = 2.0 * np.sqrt(A) * alpha
    ap1, am1 = A + 1.0, A - 1.0
    ls = (A * (ap1 - am1 * cw + s), 2.0 * A * (am1 - ap1 * cw), A * (ap1 - am1 * cw - s),
          ap1 + am1 * cw + s, -2.0 * (am1 + ap1 * cw), ap1 + am1 * cw - s)
    hs = (A * (ap1 + am1 * cw + s), -2.0 * A * (am1 + ap1 * cw), A * (ap1 + am1 * cw - s),
          ap1 - am1 * cw + s, 2.0 * (am1 - ap1 * cw), ap1 - am1 * cw - s)
    is_ls, is_hs = codes == 1, codes == 2
    return tuple(np.where(is_ls, l, np.where(is_hs, h, p)) for p, l, h in zip(pk, ls, hs))


def _filter_arrays(filters):
    fc = np.array([f.fc for f in filters], dtype=np.float64)
    gain = np.array([f.gain for f in filters], dtype=np.float64)
    q = np.array([f.q for f in filters], dtype=np.float64)
    codes = np.array([TYPE_CODE.get(f.type, 0) for f in filters], dtype=np.int32)
    return fc, gain, q, codes


def abs2(z):
    return z.real * z.real + z.imag * z.imag


def cascade_db(filters, freqs=FREQ_GRID, fs=FS_DEFAULT) -> np.ndarray:
    """Magnitude response (dB) of a cascade of PEQ filters."""
    freqs_arr = np.asarray(freqs, dtype=np.float64)
    if not filters:
        return np.zeros_like(freqs_arr)
    b0, b1, b2, a0, a1, a2 = biquad_coeffs(*_filter_arrays(filters), fs=fs)
    z1, z2 = z_terms(freqs, fs)
    num = b0[:, None] + b1[:, None] * z1 + b2[:, None] * z2
    den = a0[:, None] + a1[:, None] * z1 + a2[:, None] * z2
    band = np.log(np.maximum(abs2(num), 1e-300)) - np.log(np.maximum(abs2(den), 1e-300))
    return DB_PER_LN_POWER * band.sum(axis=0)


def _peak_grid(fs):
    """DC to Nyquist, densely: a shelf's full boost can sit below 20 Hz or above 20 kHz, and it still clips."""
    return np.concatenate(([0.0], np.geomspace(2.0, fs / 2.0, 5000)))


FINE_GRID = _peak_grid(FS_DEFAULT)


def peak_gain_db(filters, fs=FS_DEFAULT) -> float:
    """Max boost of the cascade anywhere from DC to Nyquist.

    A dense grid finds every broad maximum; each filter's centre frequency is added because a high-Q peak
    near Nyquist can be narrower than the grid spacing; the best few candidates are then refined locally.
    """
    if not filters:
        return 0.0
    grid = FINE_GRID if fs == FS_DEFAULT else _peak_grid(fs)
    nyq = fs / 2.0
    fcs = np.clip([f.fc for f in filters], 1.0, nyq)
    freqs = np.unique(np.concatenate([grid, fcs]))
    resp = cascade_db(filters, freqs, fs)
    best = float(np.max(resp))
    for i in np.argsort(resp)[-8:]:  # refine around the highest candidates
        lo, hi = freqs[max(i - 1, 0)], freqs[min(i + 1, freqs.size - 1)]
        if hi > lo:
            best = max(best, float(np.max(cascade_db(filters, np.linspace(lo, hi, 129), fs))))
    return best


def preamp_for(filters, headroom_db=0.1, fs=FS_DEFAULT) -> float:
    return min(0.0, -(peak_gain_db(filters, fs) + headroom_db))


def filters_to_sos(filters, fs=FS_DEFAULT) -> np.ndarray:
    if not filters:
        return np.array([[1.0, 0.0, 0.0, 1.0, 0.0, 0.0]])
    b0, b1, b2, a0, a1, a2 = biquad_coeffs(*_filter_arrays(filters), fs=fs)
    return np.column_stack([b0 / a0, b1 / a0, b2 / a0, np.ones_like(a0), a1 / a0, a2 / a0])


# ------------------------------------------------------------------------------------------
# Smoothing & level helpers
# ------------------------------------------------------------------------------------------

def smooth_octave(y, width_oct: float) -> np.ndarray:
    """Gaussian smoothing in log-frequency whose FWHM is `width_oct` octaves (e.g. 1/3)."""
    if width_oct <= 0:
        return np.asarray(y, dtype=np.float64).copy()
    sigma_pts = (width_oct / 2.3548) / GRID_OCT_STEP
    return gaussian_filter1d(np.asarray(y, dtype=np.float64), sigma_pts, mode="nearest")


def smooth_variable(y, base_oct=1 / 12, treble_oct=1 / 3, start_hz=5000.0, full_hz=10000.0) -> np.ndarray:
    """Light smoothing in the bass/mids, heavier in the treble where couplers stop being trustworthy."""
    lo, hi = smooth_octave(y, base_oct), smooth_octave(y, treble_oct)
    t = np.clip((LOG2_GRID - math.log2(start_hz)) / (math.log2(full_hz) - math.log2(start_hz)), 0.0, 1.0)
    return lo * (1.0 - t) + hi * t


def band_mask(lo_hz, hi_hz, freqs=FREQ_GRID) -> np.ndarray:
    return (freqs >= lo_hz) & (freqs <= hi_hz)


def band_mean(y, lo_hz=300.0, hi_hz=3000.0, valid=None) -> float:
    m = band_mask(lo_hz, hi_hz)
    if valid is not None and np.any(m & valid):
        m = m & valid
    return float(np.mean(np.asarray(y)[m]))


def level_at(y, freq_hz: float, width_oct: float = 1 / 3) -> float:
    """Level around one frequency (mean over +-width/2 octave) - far less noisy than one grid point."""
    lo, hi = freq_hz * 2 ** (-width_oct / 2), freq_hz * 2 ** (width_oct / 2)
    return band_mean(y, lo, hi)


def match_rmse(residual, mask=None) -> float:
    """Level-invariant RMS error (the volume knob removes any constant offset)."""
    r = np.asarray(residual, dtype=np.float64)
    if mask is not None:
        r = r[mask]
    if r.size == 0:
        return 0.0
    return float(np.sqrt(np.mean((r - r.mean()) ** 2)))


# ------------------------------------------------------------------------------------------
# Loudness (for level-matched A/B)
# ------------------------------------------------------------------------------------------

# ITU-R BS.1770 K-weighting at 48 kHz (pre-filter shelf + RLB high-pass)
K_WEIGHT_SOS_48K = np.array([
    [1.53512485958697, -2.69169618940638, 1.19839281085285, 1.0, -1.69065929318241, 0.73248077421585],
    [1.0, -2.0, 1.0, 1.0, -1.99004745483398, 0.99007225036621],
])
def sos_response(sos, freqs, fs: float) -> np.ndarray:
    """Complex response of second-order sections at `freqs` (Hz): scipy.signal.sosfreqz without importing
    scipy.signal, which on its own adds over a second to start-up."""
    z = np.exp(-2j * np.pi * np.asarray(freqs, dtype=float) / fs)
    h = np.ones_like(z)
    for b0, b1, b2, a0, a1, a2 in np.asarray(sos, dtype=float):
        h *= (b0 + b1 * z + b2 * z * z) / (a0 + a1 * z + a2 * z * z)
    return h


_kh = sos_response(K_WEIGHT_SOS_48K, FREQ_GRID, 48000.0)
K_WEIGHT_POWER = abs2(_kh)


def loudness_gain_db(eq_db, signal_power=None) -> float:
    """K-weighted loudness change (dB) an EQ curve causes on a signal.

    `signal_power` is the signal's power in each band of the log grid (see `grid_band_power`). The default
    is pink noise: equal power per octave, i.e. equal power per point on the log grid.
    """
    w = K_WEIGHT_POWER if signal_power is None else K_WEIGHT_POWER * np.asarray(signal_power, dtype=np.float64)
    total = float(np.sum(w))
    if total <= 0.0:
        return 0.0
    return float(10.0 * np.log10(np.sum(w * 10.0 ** (np.asarray(eq_db) / 10.0)) / total))


def grid_band_power(freqs, psd) -> np.ndarray:
    """Power of a signal in each band of the log grid, from its power spectral density on linear `freqs`."""
    freqs, psd = np.asarray(freqs, dtype=np.float64), np.asarray(psd, dtype=np.float64)
    cumulative = np.concatenate(([0.0], np.cumsum((psd[1:] + psd[:-1]) / 2.0 * np.diff(freqs))))
    half = GRID_OCT_STEP / 2.0
    edges = 2.0 ** np.concatenate(([LOG2_GRID[0] - half], (LOG2_GRID[1:] + LOG2_GRID[:-1]) / 2.0, [LOG2_GRID[-1] + half]))
    return np.diff(np.interp(edges, freqs, cumulative))


# ------------------------------------------------------------------------------------------
# Frequency-response files
# ------------------------------------------------------------------------------------------

_ONE_NUMBER = re.compile(r"[+-]?\d+(?:[.,]\d+)?(?:[eE][+-]?\d+)?")


def _split_numbers(line: str):
    """Split one data line into number strings, working out whether its commas are decimal points."""
    s = line.strip()
    if ";" in s:  # "20,5;94,1"
        return s.replace(",", ".").replace(";", " ").split()
    tokens = s.split()
    if "," in s and len(tokens) >= 2 and all(_ONE_NUMBER.fullmatch(t) for t in tokens):
        return [t.replace(",", ".") for t in tokens]  # "20,5<TAB>94,1" or "20,000 85,376": space-separated numbers
    return s.replace(",", " ").split()  # "20.5,94.1" or "20.5, 94.1": commas separate the columns


def resample_to_grid(freqs, spl, grid_log2=LOG2_GRID):
    """Resample raw (f, dB) points onto the log grid without aliasing or extrapolating.

    * grid bins holding >= 2 raw points get the bin average (smooth *before* sampling)
    * sparser bins are PCHIP-interpolated
    * outside the measured range the edge value is held and `valid` is False there
    """
    f = np.asarray(freqs, dtype=np.float64)
    y = np.asarray(spl, dtype=np.float64)
    order = np.argsort(f)
    f, y = f[order], y[order]
    uf, inv = np.unique(f, return_inverse=True)
    uy = np.bincount(inv, weights=y) / np.bincount(inv)
    x = np.log2(uf)

    n = grid_log2.size
    step = grid_log2[1] - grid_log2[0]
    edges = np.concatenate(([grid_log2[0] - step / 2], (grid_log2[1:] + grid_log2[:-1]) / 2, [grid_log2[-1] + step / 2]))
    idx = np.searchsorted(edges, x, side="right") - 1
    inside = (idx >= 0) & (idx < n)
    counts = np.bincount(idx[inside], minlength=n)
    sums = np.bincount(idx[inside], weights=uy[inside], minlength=n)

    out = PchipInterpolator(x, uy, extrapolate=False)(np.clip(grid_log2, x[0], x[-1]))
    dense = counts >= 2
    out[dense] = sums[dense] / counts[dense]
    valid = (grid_log2 >= x[0] - step / 2) & (grid_log2 <= x[-1] + step / 2)
    # A hole in the file (no points for over half an octave) is guessed by the interpolation, not measured.
    for gap in np.flatnonzero(np.diff(x) > MAX_GAP_OCT):
        valid &= ~((grid_log2 > x[gap] + step) & (grid_log2 < x[gap + 1] - step))
    return out, valid


MAX_GAP_OCT = 0.5


def parse_fr_text(raw_text: str):
    """Parse a REW/squig style frequency-response text file -> (spl on FREQ_GRID, valid mask)."""
    freqs, spls = [], []
    for line in raw_text.splitlines():
        s = line.strip()
        if not s or s[0] in "*#;/\"'" or s[0].isalpha():
            continue
        parts = _split_numbers(s)
        if len(parts) < 2:
            continue
        try:
            f_v, db_v = float(parts[0]), float(parts[1])
        except ValueError:
            continue
        if 10.0 <= f_v <= 24000.0 and -100.0 <= db_v <= 200.0 and math.isfinite(db_v):
            freqs.append(f_v)
            spls.append(db_v)
    if len(freqs) < 20:
        raise ValueError("Insufficient valid frequency response points (need at least 20).")
    return resample_to_grid(freqs, spls)


def weighted_match_rmse(residual, weights) -> float:
    """Level-invariant RMS error with per-frequency trust weights (same metric the optimizer minimises)."""
    r = np.asarray(residual, dtype=np.float64)
    w = np.asarray(weights, dtype=np.float64)
    ws = float(w.sum())
    if ws <= 0:
        return 0.0
    r = r - np.sum(w * r) / ws
    return float(np.sqrt(np.sum(w * r * r) / ws))
