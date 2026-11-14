"""Measurement container and robust multi-reviewer averaging."""
from __future__ import annotations

import warnings
from dataclasses import dataclass, field

import numpy as np

from . import dsp

ALIGN_BAND = (300.0, 3000.0)  # every curve is level-aligned on this band before combining


@dataclass
class Measurement:
    spl: np.ndarray            # absolute dB on dsp.FREQ_GRID
    valid: np.ndarray          # True where the source file actually had data
    label: str
    model: str = ""
    reviewer: str = ""
    rig: str = "711"           # "711" | "5128" | "unknown"
    variant: str = ""
    channels: int = 1          # channels x seatings averaged
    brand: str = ""
    short: str = ""            # model without the brand, used in file names ("Monarch MkIV")
    source_path: str = ""      # local file this came from, if any
    base_url: str = ""         # squig database it was downloaded from, if any
    file: str = ""             # variant file stem within that database

    def aligned(self) -> np.ndarray:
        return self.spl - dsp.band_mean(self.spl, *ALIGN_BAND, valid=self.valid)


@dataclass
class StackSummary:
    spl: np.ndarray            # per-frequency median of level-aligned curves
    valid: np.ndarray          # at least one curve covers this frequency
    lo: np.ndarray             # min/max envelope (for the spread band on the plot)
    hi: np.ndarray
    std: np.ndarray            # per-frequency spread between reviewers (0 for a single curve)
    n: int
    rig: str                   # common rig, or "mixed"
    labels: list = field(default_factory=list)


def _hold_edges(y, valid):
    if valid.all() or not valid.any():
        return y
    idx = np.flatnonzero(valid)
    return np.interp(np.arange(y.size), idx, y[idx])


def summarize(stack: list[Measurement]) -> StackSummary | None:
    if not stack:
        return None
    a = np.vstack([np.where(m.valid, m.aligned(), np.nan) for m in stack])
    valid = np.any(np.isfinite(a), axis=0)
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", RuntimeWarning)  # all-NaN columns outside coverage
        med = np.nanmedian(a, axis=0)
        lo, hi = np.nanmin(a, axis=0), np.nanmax(a, axis=0)
        std = np.nanstd(a, axis=0) if len(stack) > 1 else np.zeros(a.shape[1])
    med, lo, hi = (_hold_edges(np.nan_to_num(v), valid) for v in (med, lo, hi))
    std = np.nan_to_num(std)
    rigs = {m.rig for m in stack}
    return StackSummary(spl=med, valid=valid, lo=lo, hi=hi, std=std, n=len(stack),
                        rig=rigs.pop() if len(rigs) == 1 else "mixed", labels=[m.label for m in stack])


def agreement_weights(src: StackSummary | None, tgt: StackSummary | None, sigma0_db=1.5) -> np.ndarray:
    """Down-weight frequencies where reviewers disagree (only meaningful with stacked measurements)."""
    var = np.zeros_like(dsp.FREQ_GRID)
    for s in (src, tgt):
        if s is not None and s.n > 1:
            var = var + dsp.smooth_octave(s.std, 1 / 6) ** 2
    return 1.0 / (1.0 + var / sigma0_db ** 2)
