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
    # The files `spl` was averaged from, one dB curve each on dsp.FREQ_GRID in the order fetched, with their
    # names ("L", "R", or "L1", "L2", ..., "R1"; "" for a single combined file). Only the Compare view reads
    # them; None for local files, target curves and anything built by hand.
    channels_db: list | None = None
    channel_names: list | None = None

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


def _nan_stats(a):
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", RuntimeWarning)  # all-NaN columns outside coverage
        return np.nanmedian(a, axis=0), np.nanmin(a, axis=0), np.nanmax(a, axis=0), np.nanstd(a, axis=0)


def common_rig(rigs) -> str:
    """The stack's rig. A local file ("unknown") takes on the rig of the measurements it is averaged with."""
    known = set(rigs) - {"unknown"}
    if len(known) > 1:
        return "mixed"
    return known.pop() if known else "unknown"


def summarize(stack: list[Measurement]) -> StackSummary | None:
    if not stack:
        return None
    a = np.vstack([np.where(m.valid, m.aligned(), np.nan) for m in stack])
    covered = np.isfinite(a)
    valid = covered.any(axis=0)
    if len(stack) > 1 and not covered.all():
        # Curves that cover less than the others would make the median jump where they end, and a curve
        # missing part of 300 Hz - 3 kHz is levelled on fewer points than the rest. So: level each partial
        # curve to the median of the others where they overlap, and continue it past its own edges
        # following the shape of the others, anchored to its last measured value.
        mid = dsp.band_mask(*ALIGN_BAND)
        for i in np.flatnonzero(~covered.all(axis=1)):
            others = np.delete(a, i, axis=0)
            ref = _nan_stats(others)[0] if np.isfinite(others).any() else None
            if ref is None:
                continue
            row = a[i]
            both = np.isfinite(row) & np.isfinite(ref)
            band = both & mid
            if band.any() or both.any():
                row = row - float(np.mean((row - ref)[band if band.any() else both]))
            have = np.flatnonzero(np.isfinite(row))
            ref_ok = np.isfinite(ref)
            if have.size:
                first, last = have[0], have[-1]
                lo_fill = (np.arange(row.size) < first) & ref_ok
                hi_fill = (np.arange(row.size) > last) & ref_ok
                if np.isfinite(ref[first]):
                    row[lo_fill] = row[first] + ref[lo_fill] - ref[first]
                if np.isfinite(ref[last]):
                    row[hi_fill] = row[last] + ref[hi_fill] - ref[last]
                gaps = ~np.isfinite(row) & ref_ok  # holes inside the coverage
                good = np.flatnonzero(np.isfinite(row) & ref_ok)
                if gaps.any() and good.size:
                    row[gaps] = np.interp(np.flatnonzero(gaps), good, (row - ref)[good]) + ref[gaps]
            a[i] = row
    med, lo, hi, std = _nan_stats(a)
    med, lo, hi = (_hold_edges(np.nan_to_num(v), valid) for v in (med, lo, hi))
    if len(stack) > 1:
        # Agreement only means something where at least two curves were really measured.
        measured_twice = covered.sum(axis=0) >= 2
        std_real = np.where(measured_twice, std, np.nan)
        std = _hold_edges(np.nan_to_num(std_real), measured_twice) if measured_twice.any() else np.nan_to_num(std)
    else:
        std = np.zeros(a.shape[1])
    return StackSummary(spl=med, valid=valid, lo=lo, hi=hi, std=std, n=len(stack),
                        rig=common_rig(m.rig for m in stack), labels=[m.label for m in stack])


def agreement_weights(src: StackSummary | None, tgt: StackSummary | None, sigma0_db=1.5) -> np.ndarray:
    """Down-weight frequencies where reviewers disagree (only meaningful with stacked measurements)."""
    var = np.zeros_like(dsp.FREQ_GRID)
    for s in (src, tgt):
        if s is not None and s.n > 1:
            var = var + dsp.smooth_octave(s.std, 1 / 6) ** 2
    return 1.0 / (1.0 + var / sigma0_db ** 2)
