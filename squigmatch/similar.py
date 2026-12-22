"""Find similar IEMs / headphones by level-matched frequency-response closeness.

Pure engine logic: no Qt, no network spam. Scans measurements already cached on disk (or supplied via a custom
`loader` in tests), ranks them by weighted RMS difference to the base curve, keeps the best entry per model, and
computes a fast 8-band PEQ fit turning the base curve into each of the top N matches.
"""
from __future__ import annotations

import math
from concurrent.futures import ThreadPoolExecutor, as_completed
from typing import Callable

import numpy as np

from . import dsp, optimizer, rigs, squig

DISPLAY_POINTS = 256
DISPLAY_FREQS = np.geomspace(20.0, 20000.0, DISPLAY_POINTS)
LOG_GRID = np.log2(dsp.FREQ_GRID)
LOG_DISPLAY = np.log2(DISPLAY_FREQS)

RANGES: dict[str, tuple[float, float]] = {
    "full": (20.0, 20000.0),
    "10k": (20.0, 10000.0),
    "sub_bass": (20.0, 60.0),
    "bass": (60.0, 250.0),
    "low_mids": (250.0, 500.0),
    "mids": (500.0, 2000.0),
    "presence": (2000.0, 4000.0),
    "treble": (4000.0, 10000.0),
    "air": (10000.0, 20000.0),
}

DEFAULT_MAX_SCAN = 2000
FIT_BANDS = 8
MIN_CACHE_BEFORE_ONLINE = 15
ONLINE_FETCH_WORKERS = 6


def _resolve_range(
    range_key: str,
    lo_hz: float | None = None,
    hi_hz: float | None = None,
) -> tuple[str, float, float]:
    if lo_hz is not None and hi_hz is not None:
        try:
            lo = float(lo_hz)
            hi = float(hi_hz)
        except (TypeError, ValueError):
            lo, hi = math.nan, math.nan
        if math.isfinite(lo) and math.isfinite(hi) and lo < hi:
            lo_c = max(20.0, min(20000.0, lo))
            hi_c = max(20.0, min(20000.0, hi))
            if lo_c < hi_c:
                return "custom", lo_c, hi_c
    key = range_key if range_key in RANGES else "10k"
    lo_r, hi_r = RANGES[key]
    return key, lo_r, hi_r


def _align_mid(db: np.ndarray, valid: np.ndarray | None = None) -> np.ndarray:
    """Level-match by subtracting the 300 Hz - 3 kHz mean (band mean)."""
    y = np.asarray(db, dtype=np.float64)
    if valid is not None and np.any(valid):
        mask = (dsp.FREQ_GRID >= 300.0) & (dsp.FREQ_GRID <= 3000.0) & valid
        if np.any(mask):
            return y - float(np.mean(y[mask]))
    return y - dsp.band_mean(y, 300.0, 3000.0)


def _weights(
    range_key: str,
    treble_half: bool,
    valid: np.ndarray | None = None,
    lo_hz: float | None = None,
    hi_hz: float | None = None,
) -> np.ndarray:
    _key, lo, hi = _resolve_range(range_key, lo_hz, hi_hz)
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
    lo_hz: float | None = None,
    hi_hz: float | None = None,
    progress: Callable[[str, float], None] | None = None,
    should_stop: Callable[[], bool] | None = None,
    fetch_online: bool = False,
    online_limit: int = 40,
) -> dict:
    """Rank measurements in `index` by level-matched RMS closeness to `base_curve`.

    Returns a JSON-serialisable dict with `freqs`, `base`, `lo_hz`, `hi_hz`, `checked`, `stopped`,
    `fetched_online`, `note`, and top `n` `similar` rows.
    """
    n = max(1, min(int(n), 25))
    resolved_key, eff_lo, eff_hi = _resolve_range(range_key, lo_hz, hi_hz)
    rig_policy = rig_policy if rig_policy in ("same", "compensated") else "same"
    base_rig = (base_curve.rig or "unknown").strip()
    base_valid = np.asarray(base_curve.valid, dtype=bool)
    base_aligned = _align_mid(base_curve.spl, base_valid)

    def _emit(stage: str, fraction: float) -> None:
        if progress is not None:
            try:
                progress(stage, max(0.0, min(1.0, float(fraction))))
            except Exception:
                pass

    def _stopped() -> bool:
        return bool(should_stop is not None and should_stop())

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

    candidates: list[tuple[int, dict, bool]] = []
    for idx, entry in enumerate(index):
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

        same_rig = rigs.rigs_compatible(base_rig, entry_rig)
        if effective_policy == "same" and not same_rig:
            continue
        candidates.append((idx, entry, same_rig))

    rig_desc = "same-rig " if effective_policy == "same" else ""
    _emit(f"Checking index ({len(candidates)} {rig_desc}entries)…", 0.05)

    checked = 0
    fetched_online = 0
    stopped = False
    best_by_model: dict[str, tuple[float, int, dict, np.ndarray, np.ndarray]] = {}
    uncached: list[tuple[int, dict, bool]] = []
    seen_models_uncached: set[str] = set()

    def _score_measurement(idx: int, entry: dict, m: squig.Measurement, same_rig: bool) -> bool:
        nonlocal checked
        model_key = (entry.get("model") or "").strip().casefold()
        entry_rig = (entry.get("rig") or "unknown").strip()
        checked += 1
        cand_valid = np.asarray(m.valid, dtype=bool)
        cand_db = np.asarray(m.spl, dtype=np.float64)
        if not same_rig and effective_policy == "compensated":
            cand_db = cand_db + rigs.compensation_db(entry_rig, base_rig)

        cand_aligned = _align_mid(cand_db, cand_valid)
        pair_valid = base_valid & cand_valid
        w = _weights(resolved_key, treble_half, pair_valid, lo_hz=eff_lo, hi_hz=eff_hi)
        rms = weighted_rms(base_aligned, cand_aligned, w)
        if not math.isfinite(rms):
            return False

        prev = best_by_model.get(model_key)
        if prev is None or rms < prev[0]:
            best_by_model[model_key] = (rms, idx, entry, cand_aligned, pair_valid)
        return True

    total_cands = max(1, len(candidates))
    last_scan_emit = 0
    for pos, (idx, entry, same_rig) in enumerate(candidates):
        if checked >= max_scan:
            break
        if _stopped():
            stopped = True
            _emit("Stopped.", 0.25)
            break

        m = fetch(entry)
        if m is None:
            if loader is None and fetch_online and (entry.get("variants") or ()):
                mkey = (entry.get("model") or "").strip().casefold()
                if mkey and mkey not in seen_models_uncached:
                    seen_models_uncached.add(mkey)
                    uncached.append((idx, entry, same_rig))
            continue
        _score_measurement(idx, entry, m, same_rig)
        if checked - last_scan_emit >= 10:
            last_scan_emit = checked
            _emit(f"Scanning local cache ({checked} found)…", 0.05 + 0.15 * ((pos + 1) / total_cands))

    if not stopped:
        _emit(f"Scanning local cache ({checked} found)…", 0.20)

    # Optional bounded online fallback when local cache is small and no custom loader is supplied.
    if (
        not stopped
        and fetch_online
        and loader is None
        and checked < MIN_CACHE_BEFORE_ONLINE
        and uncached
        and online_limit > 0
    ):
        to_fetch = [c for c in uncached if (c[1].get("model") or "").strip().casefold() not in best_by_model]
        # Prefer same-rig entries first when compensated mode mixes rigs.
        to_fetch.sort(key=lambda c: (not c[2], c[0]))
        to_fetch = to_fetch[: max(0, int(online_limit))]
        total_online = len(to_fetch)
        if total_online > 0:
            _emit(f"Fetching curves (0/{total_online})…", 0.22)

            def _download_one(item: tuple[int, dict, bool]):
                if _stopped():
                    return item, None, True
                _idx, _entry, _same = item
                variants = _entry.get("variants") or ()
                if not variants:
                    return item, None, False
                try:
                    meas = squig.download_measurement(_entry, variants[0], use_cache=True)
                    return item, meas, False
                except Exception:
                    return item, None, False

            done_online = 0
            with ThreadPoolExecutor(max_workers=min(ONLINE_FETCH_WORKERS, total_online)) as pool:
                pending = [pool.submit(_download_one, item) for item in to_fetch]
                for fut in as_completed(pending):
                    if _stopped():
                        stopped = True
                        for rem in pending:
                            rem.cancel()
                        break
                    item, meas, was_stopped = fut.result()
                    done_online += 1
                    idx, entry, same_rig = item
                    model_name = entry.get("model", "")
                    if was_stopped:
                        stopped = True
                        for rem in pending:
                            rem.cancel()
                        break
                    if meas is not None:
                        fetched_online += 1
                        _score_measurement(idx, entry, meas, same_rig)
                    _emit(
                        f"Fetching curves ({done_online}/{total_online}): {model_name}…",
                        0.22 + 0.43 * (done_online / total_online),
                    )
            if stopped:
                _emit(f"Stopped after fetching {fetched_online} online curve(s).", 0.65)

    ranked = sorted(best_by_model.values(), key=lambda x: x[0])[:n]
    rows = []
    total_rank = len(ranked)
    for rank_i, (rms, idx, entry, cand_aligned, pair_valid) in enumerate(ranked):
        if _stopped():
            stopped = True
            _emit(f"Stopped after fitting {len(rows)}/{total_rank} EQ(s).", 0.65 + 0.34 * (rank_i / max(1, total_rank)))
            break
        model_name = entry.get("model", "")
        if fit_eq:
            _emit(f"Fitting EQ ({rank_i + 1}/{total_rank}): {model_name}…", 0.65 + 0.34 * ((rank_i + 1) / max(1, total_rank)))
            eq_disp, bands, residual = _fit_fast_8band(base_aligned, cand_aligned, pair_valid)
        else:
            eq_disp, bands, residual = [0.0] * DISPLAY_POINTS, 0, round(float(rms), 3)
        rows.append({
            "id": idx,
            "model": model_name,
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
        if stopped:
            note = "Search stopped before any cached measurements were ranked."
        else:
            note = "No cached measurements found yet. Turn on Fetch online or load a few curves first to build your local comparison pool."

    if not stopped:
        _emit("Done.", 1.0)

    return {
        "freqs": [round(float(f), 3) for f in DISPLAY_FREQS],
        "base": {
            "id": base_id,
            "model": base_curve.model,
            "reviewer": base_curve.reviewer,
            "rig": base_rig,
            "curve": _resample_display(base_aligned),
        },
        "range_key": resolved_key,
        "lo_hz": round(float(eff_lo), 1),
        "hi_hz": round(float(eff_hi), 1),
        "rig_policy": effective_policy,
        "treble_half": bool(treble_half),
        "checked": checked,
        "stopped": stopped,
        "fetched_online": fetched_online,
        "note": note,
        "similar": rows,
    }
