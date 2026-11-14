import numpy as np

from squigmatch import dsp
from squigmatch.dsp import PEQFilter


def iem_like_curve(seed=0):
    """A plausible IEM response on the analysis grid: bass shelf, ear-gain bump, treble peaks, a little ripple."""
    rng = np.random.default_rng(seed)
    f = [PEQFilter("LSC", 120, 6 + rng.uniform(-2, 2), 0.7), PEQFilter("PK", 2800, 9 + rng.uniform(-2, 2), 1.2),
         PEQFilter("PK", 6000 + rng.uniform(-800, 800), 4, 3), PEQFilter("HSC", 9000, -6, 0.7)]
    ripple = dsp.smooth_octave(rng.normal(0, 0.4, dsp.FREQ_GRID.size), 1 / 24)
    return 95.0 + dsp.cascade_db(f) + ripple


def fr_text(freqs, spl, sep="\t"):
    lines = ["* synthetic measurement", "Frequency" + sep + "SPL"]
    lines += [f"{f:.3f}{sep}{s:.3f}" for f, s in zip(freqs, spl)]
    return "\n".join(lines)
