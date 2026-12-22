"""Find similar IEMs / headphones by level-matched frequency-response closeness.

Pure engine logic: no Qt, no network spam. Scans measurements already cached on disk (or supplied via a custom
`loader` in tests), ranks them by weighted RMS difference to the base curve, keeps the best entry per model, and
computes a fast 8-band PEQ fit turning the base curve into each of the top N matches.
"""
from __future__ import annotations

import math
from typing import Callable

import numpy as np

from . import dsp, optimizer, rigs, squig

DISPLAY_POINTS = 256
DISPLAY_FREQS = np.geomspace(20.0, 20000.0, DISPLAY_POINTS)
LOG_GRID = np.log2(dsp.FREQ_GRID)
LOG_DISPLAY = np.log2(DISPLAY_FREQS)

RANGES: dict[str, tuple[float, float]] = {
    "10k": (20.0, 10000.0),
    "full": (20.0, 20000.0),
    "bass": (20.0, 250.0),
    "mids": (250.0, 4000.0),
}

DEFAULT_MAX_SCAN = 2000
FIT_BANDS = 8


def _align_mid(db: np.ndarray, valid: np.ndarray | None = None) -> np.ndarray:
    """Level-match by subtracting the 300 Hz - 3 kHz mean (band mean)."""
    y = np.asarray(db, dtype=np.float64)
    if valid is not None and np.any(valid):
        mask = (dsp.FREQ_GRID >= 300.0) & (dsp.FREQ_GRID <= 3000.0) & valid
        if np.any(mask):
            return y - float(np.mean(y[mask]))
    return y - dsp.band_mean(y, 300.0, 3000.0)


def _weights(range_key: str, treble_half: bool, valid: np.ndarray | None = None) -> np.ndarray:
    lo, hi = RANGES.get(range_key, RANGES["10k"])
    w = np.where((dsp.FREQ_GRID >= lo) & (dsp.FREQ_GRID <= hi), 1.0, 0.0)
    if treble_half:
        w = np.where(dsp.FREQ_GRID > 6000.0, w * 0.5, w)
    if valid is not None:
        w = np.where(valid, w, 0.0)
    return w


def weighted_rms(a: np.ndarray, b: np.ndarray, w: np.ndarray) -> float:
    total = float(np.sum(w))
    if total <= 0.0:
        return math.inf
    diff = a - b
    return math.sqrt(float(np.sum(w * diff * diff) / total))


def _resample_display(y: np.ndarray) -> list[float]:
    vals = np.interp(LOG_DISPLAY, LOG_GRID, np.asarray(y, dtype=np.float64))
    return [round(float(v), 2) for v in vals]


def _cached_candidate_urls(entry: dict) -> list[str]:
    """Candidate measurement URLs (properly quoted via squig._url) for the primary variant."""
    variants = entry.get("variants") or ()
    if not variants:
        return []
    fname = str(variants[0].get("file", "")).strip()
    if not fname:
        return []
    base = entry.get("base_url", "")
    if fname.lower().endswith(".txt"):
        return [squig._url(base, fname)]
    return [squig._url(base, fname + suffix) for suffix in (" L.txt", " R.txt", " L1.txt", " R1.txt", ".txt")]


def _entry_is_cached(entry: dict) -> bool:
    """True when at least one primary-variant measurement file already exists in the local disk cache."""
    return any(squig._cache_path(u).exists() for u in _cached_candidate_urls(entry))


def _default_cached_loader(entry: dict):
    """Loads an entry strictly from disk cache — never performs network requests."""
    variants = entry.get("variants") or ()
    if not variants:
        return None
    fname = str(variants[0].get("file", "")).strip()
    if not fname:
        return None
    base = entry.get("base_url", "")

    def read_cached(name: str):
        p = squig._cache_path(squig._url(base, name))
        if not p.exists():
            return None
        try:
            text = p.read_text(encoding="utf-8", errors="ignore")
            return dsp.parse_fr_text(text)
        except Exception:
            return None

    try:
        if fname.lower().endswith(".txt"):
            named = [("", read_cached(fname))]
        else:
            l1 = read_cached(fname + " L.txt") or read_cached(fname + " L1.txt")
            r1 = read_cached(fname + " R.txt") or read_cached(fname + " R1.txt")
            named = [("L", l1), ("R", r1)] if (l1 or r1) else [("", read_cached(fname + ".txt"))]
        named = [(ch, c) for ch, c in named if c is not None]
        if not named:
            return None
        channels = [c for _ch, c in named]
        spl = np.mean([c[0] for c in channels], axis=0)
        valid = np.logical_and.reduce([c[1] for c in channels])
        vname = entry["variants"][0].get("name", squig.DEFAULT_VARIANT)
        label = entry["model"] + (f" [{vname}]" if vname != squig.DEFAULT_VARIANT else "") + f" \u2014 {entry['reviewer']}"
        return squig.Measurement(
            spl=spl, valid=valid, label=label, model=entry["model"], reviewer=entry["reviewer"],
            rig=entry["rig"], variant=vname, channels=len(channels),
            brand=entry.get("brand", ""), short=entry.get("short") or entry["model"],
            base_url=base, file=fname, channels_db=[np.array(c[0]) for c in channels],
            channel_names=[ch for ch, _c in named],
        )
    except Exception:
        return None


def _fit_fast_8band(src_db: np.ndarray, tgt_db: np.ndarray, valid: np.ndarray) -> tuple[list[float], int, float]:
    """Fast 8-band PEQ fit turning `src_db` into `tgt_db` -> (eq_display_256, n_bands, residual_rms)."""
    cfg = optimizer.OptimizerConfig(
        n_bands=FIT_BANDS,
        refine_rounds=2,
        polish_iters=25,
        final_iters=100,
    )
    try:
        res = optimizer.fit(src_db, tgt_db, cfg, valid=valid)
        eq = _resample_display(res.eq_db)
        return eq, len(res.filters), round(float(res.rmse_unweighted_db or res.rmse_db), 3)
    except Exception:
        return [0.0] * DISPLAY_POINTS, 0, 0.0


def find_similar(
    base_curve: squig.Measurement,
    index: list[dict],
    n: int = 25,
    range_key: str = "10k",
    rig_policy: str = "same",
    treble_half: bool = True,
    base_id: int | str = -1,
    loader: Callable[[dict], squig.Measurement | None] | None = None,
    max_scan: int = DEFAULT_MAX_SCAN,
    fit_eq: bool = True,
) -> dict:
    """Rank measurements in `index` by level-matched RMS closeness to `base_curve`.

    Returns a JSON-serialisable dict with `freqs`, `base`, `checked`, `note`, and top `n` `similar` rows.
    """
    n = max(1, min(int(n), 25))
    range_key = range_key if range_key in RANGES else "10k"
    rig_policy = rig_policy if rig_policy in ("same", "compensated") else "same"
    base_rig = (base_curve.rig or "unknown").strip()
    base_valid = np.asarray(base_curve.valid, dtype=bool)
    base_aligned = _align_mid(base_curve.spl, base_valid)

    note = ""
    comp_ok = rigs.compensation_available()
    effective_policy = rig_policy
    if rig_policy == "compensated" and not comp_ok:
        effective_policy = "same"
        note = "No 711↔5128 rig compensation curve is installed; showing same-rig matches only."

    fetch = loader or _default_cached_loader
    base_model_key = (base_curve.model or "").strip().casefold()
    base_rev_key = (base_curve.reviewer or "").strip().casefold()
    base_file_key = (base_curve.base_url or "", base_curve.file or "")

    checked = 0
    best_by_model: dict[str, tuple[float, int, dict, np.ndarray, np.ndarray]] = {}

    for idx, entry in enumerate(index):
        if checked >= max_scan:
            break
        entry_model = (entry.get("model") or "").strip()
        if not entry_model:
            continue
        model_key = entry_model.casefold()
        entry_rev = (entry.get("reviewer") or "").strip().casefold()
        entry_rig = (entry.get("rig") or "unknown").strip()
        entry_file = (entry.get("base_url") or "", (entry.get("variants") or [{}])[0].get("file", ""))

        # Skip self
        if (isinstance(base_id, int) and base_id >= 0 and idx == base_id) or (
            base_file_key[0] and entry_file == base_file_key
        ) or (model_key == base_model_key and entry_rev == base_rev_key):
            continue

        # Rig policy filter
        same_rig = rigs.rigs_compatible(base_rig, entry_rig)
        if effective_policy == "same" and not same_rig:
            continue

        m = fetch(entry)
        if m is None:
            continue
        checked += 1

        cand_valid = np.asarray(m.valid, dtype=bool)
        cand_db = np.asarray(m.spl, dtype=np.float64)
        if not same_rig and effective_policy == "compensated":
            cand_db = cand_db + rigs.compensation_db(entry_rig, base_rig)

        cand_aligned = _align_mid(cand_db, cand_valid)
        pair_valid = base_valid & cand_valid
        w = _weights(range_key, treble_half, pair_valid)
        rms = weighted_rms(base_aligned, cand_aligned, w)
        if not math.isfinite(rms):
            continue

        prev = best_by_model.get(model_key)
        if prev is None or rms < prev[0]:
            best_by_model[model_key] = (rms, idx, entry, cand_aligned, pair_valid)

    ranked = sorted(best_by_model.values(), key=lambda x: x[0])[:n]
    rows = []
    for rms, idx, entry, cand_aligned, pair_valid in ranked:
        if fit_eq:
            eq_disp, bands, residual = _fit_fast_8band(base_aligned, cand_aligned, pair_valid)
        else:
            eq_disp, bands, residual = [0.0] * DISPLAY_POINTS, 0, round(float(rms), 3)
        rows.append({
            "id": idx,
            "model": entry.get("model", ""),
            "reviewer": entry.get("reviewer", ""),
            "rig": entry.get("rig", ""),
            "variant": 0,
            "rms": round(float(rms), 3),
            "curve": _resample_display(cand_aligned),
            "eq": eq_disp,
            "bands": bands,
            "residual": residual,
        })

    if checked == 0 and not note:
        note = "No cached measurements found yet. Load a few curves first to build your local comparison pool."

    return {
        "freqs": [round(float(f), 3) for f in DISPLAY_FREQS],
        "base": {
            "id": base_id,
            "model": base_curve.model,
            "reviewer": base_curve.reviewer,
            "rig": base_rig,
            "curve": _resample_display(base_aligned),
        },
        "range_key": range_key,
        "rig_policy": effective_policy,
        "treble_half": bool(treble_half),
        "checked": checked,
        "note": note,
        "similar": rows,
    }
