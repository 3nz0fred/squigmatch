"""Phon (loudness) normalisation: a port of CrinGraph's `find_offset`, the default level match on squig.link.

Source: https://github.com/mlochbaum/CrinGraph, graphtool.js (master, read 2026-12-05), `iso223_params` L628-633,
`free_field` L634, `init_normalize` L636-664, `find_offset` L667-697, `normalizePhone` L1375-1383.
CrinGraph labels the table "iso223" in its source; the values are ISO 226:2003 Table 1 (equal-loudness contours).

Method (the same as CrinGraph, kept line for line so offsets agree with squig.link): the response is treated as the
spectrum of pink noise on a log-spaced grid, and each frequency contributes the ISO 226:2003 loudness term
    c_i * (k_i + (10^((L_i + offset - free_field_i) / 10))^a_i)^4
to a sum; Newton's method finds the `offset` (dB) at which the sum equals the target phon. `free_field` is
CrinGraph's free-field correction on a 1/48-octave grid starting at 19.4806 Hz (480 values, minus 7 dB).
"""
from __future__ import annotations

import math

import numpy as np

# ISO 226:2003 Table 1, at the 29 standard frequencies: a_f exponent, L_U magnitude of the linear transfer function
# normalised at 1 kHz (dB), T_f threshold of hearing (dB). (CrinGraph graphtool.js L628-633.)
ISO226_F = [20, 25, 31.5, 40, 50, 63, 80, 100, 125, 160, 200, 250, 315, 400, 500, 630, 800, 1000, 1250, 1600, 2000,
            2500, 3150, 4000, 5000, 6300, 8000, 10000, 12500]
ISO226_AF = [0.532, 0.506, 0.48, 0.455, 0.432, 0.409, 0.387, 0.367, 0.349, 0.33, 0.315, 0.301, 0.288, 0.276, 0.267,
             0.259, 0.253, 0.25, 0.246, 0.244, 0.243, 0.243, 0.243, 0.242, 0.242, 0.245, 0.254, 0.271, 0.301]
ISO226_LU = [-31.6, -27.2, -23, -19.1, -15.9, -13, -10.3, -8.1, -6.2, -4.5, -3.1, -2, -1.1, -0.4, 0, 0.3, 0.5, 0,
             -2.7, -4.1, -1, 1.7, 2.5, 1.2, -2.1, -7.1, -11.2, -10.7, -3.1]
ISO226_TF = [78.5, 68.7, 59.5, 51.1, 44, 37.5, 31.5, 26.5, 22.1, 17.9, 14.4, 11.4, 8.6, 6.2, 4.4, 3, 2.2, 2.4, 3.5,
             1.7, -1.3, -4.2, -6, -5.4, -1.5, 6, 12.6, 13.9, 12.3]

# CrinGraph's `free_field` (graphtool.js L634) WITHOUT its trailing `.map(v => v - 7)`; 480 values.
_FREE_FIELD_RAW = [
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    0, 0, 0, 0, 0, 0, 0, 0, 0, 0.0725, 0.1, 0.1,
    0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1,
    0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1,
    0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1,
    0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1,
    0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1,
    0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1,
    0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1,
    0.1, 0.0896, 0, 0, 0, 0, 0, 0.1, 0.1, 0.1, 0.1, 0.1,
    0.1, 0.1, 0.1, 0.1, 0.1, 0.0967, 0, 0, 0, 0, 0, 0,
    0, 0.0886, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.0656, 0, 0,
    0, 0, 0, 0.024, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1,
    0.045, 0, 0, 0, 0, 0, 0, 0.029, 0.1, 0.1, 0.1, 0.1,
    0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.1524, 0.2, 0.2, 0.2386,
    0.3395, 0.4, 0.437, 0.5, 0.5287, 0.6225, 0.7, 0.7063, 0.7962, 0.8, 0.8941, 0.9,
    0.9863, 1, 1.0729, 1.1, 1.1544, 1.2, 1.2504, 1.3, 1.3, 1.3, 1.3, 1.3163,
    1.4, 1.4, 1.4, 1.4, 1.4017, 1.4846, 1.5, 1.5, 1.5748, 1.6, 1.6, 1.653,
    1.7, 1.7, 1.7487, 1.8, 1.8341, 1.9, 1.9, 1.9229, 2, 2, 2, 2.1,
    2.1, 2.1897, 2.2, 2.2, 2.2674, 2.3, 2.3, 2.3567, 2.4, 2.4, 2.4446, 2.5,
    2.5262, 2.6, 2.6234, 2.7149, 2.8, 2.8038, 2.9011, 2.9969, 3.0913, 3.1845, 3.2762, 3.3757,
    3.4649, 3.5617, 3.657, 3.751, 3.8, 3.8432, 3.9332, 4, 4, 4, 4.0121, 4.1,
    4.1, 4.1, 4.0079, 4, 4, 4, 4, 3.9334, 3.9, 3.9, 3.9, 3.8541,
    3.8, 3.8, 3.768, 3.7, 3.6761, 3.6, 3.6, 3.5927, 3.5, 3.5, 3.5, 3.5,
    3.5, 3.5761, 3.6, 3.6, 3.6604, 3.7, 3.7514, 3.8, 3.8, 3.8349, 3.9, 3.9218,
    4.0199, 4.1123, 4.2076, 4.3016, 4.3985, 4.6816, 5.0515, 5.4222, 5.8036, 6.1097, 6.4656, 6.8461,
    7.3316, 7.9083, 8.4305, 8.9369, 9.5105, 10.0759, 10.6024, 11.0027, 11.4847, 12.0482, 12.5152, 12.8994,
    13.2776, 13.7381, 14.1303, 14.5168, 14.8858, 15.273, 15.6547, 15.9731, 16.2596, 16.542, 16.7857, 17.0111,
    17.2325, 17.3532, 17.522, 17.6, 17.6, 17.6, 17.6, 17.5044, 17.41, 17.3145, 17.2205, 17.1255,
    17.0318, 16.9373, 16.784, 16.6459, 16.4536, 16.2578, 16.1234, 15.967, 15.8736, 15.7552, 15.566, 15.3879,
    15.2881, 15.0958, 14.9064, 14.8099, 14.6287, 14.5201, 14.3477, 14.2307, 14.0709, 13.9399, 13.7916, 13.6514,
    13.5552, 13.4604, 13.367, 13.2718, 13.1766, 13.0812, 12.9743, 12.7916, 12.6975, 12.602, 12.5078, 12.3247,
    12.0547, 11.7686, 11.4154, 11.1009, 10.9385, 10.7344, 10.3998, 10.0163, 9.6382, 9.2957, 8.9799, 8.6248,
    8.3404, 8.0424, 7.674, 7.3851, 7.0061, 6.5307, 6.1484, 5.7696, 5.4662, 5.1084, 4.7302, 4.3498,
    3.971, 3.6455, 3.4075, 3.1343, 2.7917, 2.5376, 2.3484, 2.1585, 1.9849, 1.9107, 2, 2,
    2, 2.0894, 2.1844, 2.2787, 2.374, 2.6057, 2.8265, 3.0161, 3.2057, 3.3954, 3.5851, 3.8122,
    4.0967, 4.354, 4.5651, 4.8509, 5.1459, 5.5259, 5.9041, 6.1881, 6.5643, 6.8561, 7.1418, 7.4251,
    7.7093, 8.0593, 8.3192, 8.4541, 8.5493, 8.6437, 8.7, 8.7336, 8.8, 8.8, 8.8, 8.8,
    8.7926, 8.7, 8.7, 8.6079, 8.5133, 8.5, 8.4237, 8.1863, 7.968, 7.7786, 7.4219, 6.948,
    6.4299, 5.8212, 5.1563, 4.4634, 3.7042, 2.8897, 1.9005, 1.2368, 0.5651, -0.2856, -0.8593, -2.9,
]
FREE_FIELD = [v - 7.0 for v in _FREE_FIELD_RAW]
assert len(FREE_FIELD) == 480

DEFAULT_PHON = 60.0   # config.js default_norm_db


def _params(fv):
    """CrinGraph `init_normalize` (L636-664): per-frequency (a, k, c) and the free-field correction."""
    n = len(ISO226_F)
    pa, pk, pc, ff = [], [], [], []
    i = 0
    for f in fv:
        f = float(f)
        if i < n and f >= ISO226_F[i]:      # JS: `if (f >= p.f[i]) i++` (undefined compares false past the end)
            i += 1
        i0, i1 = max(0, i - 1), min(i, n - 1)
        if i0 == i1:
            def g(v):
                return v[i0]
        else:
            l0, l1 = math.log(ISO226_F[i0]), math.log(ISO226_F[i1])
            frac = (math.log(f) - l0) / (l1 - l0)

            def g(v):
                return v[i0] + frac * (v[i1] - v[i0])
        a = g(ISO226_AF)
        m = a * (math.log10(4) - 10 + g(ISO226_LU) / 10)
        k = 0.005076 / 10 ** m - 10 ** (a * g(ISO226_TF) / 10)
        c = 10 ** (9.4 + 4 * m) / len(fv)
        pa.append(a), pk.append(k), pc.append(c)
        ffi = math.floor(0.5 + 48 * math.log2(f / 19.4806))
        ff.append(FREE_FIELD[max(0, min(479, ffi))])
    return np.array(pa), np.array(pk), np.array(pc), np.array(ff)


_cache: dict = {}


def find_offset(freqs, db, target_phon: float = DEFAULT_PHON) -> float:
    """The offset (dB) to ADD to the response `db` (at `freqs`, log-spaced) so its total loudness is `target_phon`.
    CrinGraph `find_offset` (graphtool.js L667-697): the same Newton iteration and 0.01 dB stop."""
    key = (len(freqs), float(freqs[0]), float(freqs[-1]))
    if key not in _cache:
        _cache[key] = _params(freqs)
    a, k, c, ff = _cache[key]
    fr = np.asarray(db, dtype=np.float64)
    l10 = math.log(10) / 10
    x = 0.0
    for _ in range(100):                      # JS loops until |dx| <= 0.01; the cap only guards bad input
        v0 = np.exp(l10 * (fr + x - ff))
        v1 = k + v0 ** a
        v = float(np.sum(c * v1 ** 4))
        d = float(np.sum(l10 * v0 * a * v0 ** (a - 1) * c * 4 * v1 ** 3))
        dx = (math.log(v) - target_phon * l10) * (v / d)
        x -= dx
        if abs(dx) <= 0.01:
            break
    return x
