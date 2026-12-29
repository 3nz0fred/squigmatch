"""Shared EQ shapes library (range shapes, overall shapes, ready-made presets).

Loads `squigmatch/data/eq_shapes.json` (shared with Kotlin/Compose) and produces parametric `PEQFilter` lists
respecting `amount`, `reverse` (for range shapes), and optional device constraints (converting shelves to peak
approximations when a device does not support shelves, clamping frequencies/gains/Q).
"""
from __future__ import annotations

import json
import math

import numpy as np

from . import data_files, dsp

_CACHE: dict | None = None

# the layer (shape + tone sliders); the same numbers as EqLayer.kt
STRENGTH_MAX = 150.0
MAX_BOOST_DB = 12.0
_CAP_SLACK = 1e-6  # shelf gains can add up to exactly the cap: the same side here and in Kotlin
_CAP_FREQS = [0.0] + [10.0 * 2400.0 ** (i / 599.0) for i in range(600)]  # 10 Hz to 24 kHz, and DC


def load_library() -> dict:
    global _CACHE
    if _CACHE is None:
        _CACHE = json.loads(data_files.read_text("eq_shapes.json"))
    return _CACHE


def all_shapes() -> dict[str, dict]:
    lib = load_library()
    out: dict[str, dict] = {}
    for s in lib.get("range_shapes", []):
        out[s["id"]] = s
    for s in lib.get("overall_shapes", []):
        out[s["id"]] = s
    return out


def _peak_approx_for_shelf(ftype: str, fc: float, gain: float) -> dsp.PEQFilter:
    """Approximates a low/high shelf using a broad peaking filter for shelf-less devices."""
    if ftype == "LSC":
        return dsp.PEQFilter("PK", max(20.0, min(fc * 0.5, 120.0)), gain, 0.55)
    return dsp.PEQFilter("PK", min(18000.0, max(fc * 1.6, 8000.0)), gain, 0.55)


def _fit_filter(ftype: str, fc: float, gain: float, q: float, dev: dict) -> tuple[dsp.PEQFilter, bool]:
    """One filter as the device takes it: a peak stand-in for a shelf it can't do, then clamped. The flag says
    whether that changed it."""
    g_hi = float(dev.get("max_boost_db", 30.0))
    g_lo = float(dev.get("max_cut_db", -30.0))
    q_lo = float(dev.get("min_q", 0.1))
    q_hi = float(dev.get("max_q", 30.0))
    stand_in = not bool(dev.get("shelves", True)) and ftype in ("LSC", "HSC")
    f = _peak_approx_for_shelf(ftype, fc, gain) if stand_in else dsp.PEQFilter(ftype, fc, gain, q)
    if f.type in ("LSC", "HSC"):
        g_lo = float(dev.get("shelf_max_cut_db", g_lo))
        g_hi = float(dev.get("shelf_max_boost_db", g_hi))
        q_lo = float(dev.get("shelf_min_q", q_lo))
        q_hi = float(dev.get("shelf_max_q", q_hi))
    cfc = max(float(dev.get("min_freq", 20.0)), min(f.fc, float(dev.get("max_freq", 20000.0))))
    cgain = max(g_lo, min(f.gain, g_hi))
    cq = max(q_lo, min(f.q, q_hi))
    # round(x * n) / n, not round(x, n): the same result as Kotlin's
    out = dsp.PEQFilter(f.type, round(cfc * 10.0) / 10.0, round(cgain * 100.0) / 100.0, round(cq * 1000.0) / 1000.0)
    return out, stand_in or cfc != f.fc or cgain != f.gain or cq != f.q


def _finite(value, default: float, lo: float, hi: float) -> float:
    try:
        v = float(value)
    except (TypeError, ValueError):
        return default
    return max(lo, min(v, hi)) if math.isfinite(v) else default


def layer_bands(shape: str = "flat", strength: float = 100.0, tones: dict | None = None,
                device: dict | None = None) -> dict:
    """The bands of one shape at `strength` % plus the tone sliders, as `eqLayerBands` in EqLayer.kt builds them.

    Returns `bands` (no 0 dB filters, never cut short by the device's band count), `approximate` (the device could not
    take them as written), `limited` and `scale` (the +12 dB cap: every gain times `scale`).
    """
    lib = load_library()
    dev = device or {}
    strength = _finite(strength, 100.0, 0.0, STRENGTH_MAX)
    raw = []
    for spec in lib["shapes"]:
        if spec["id"] == shape:
            raw += [(f["type"], f["fc"], f["db"] * strength / 100.0, f["q"]) for f in spec["filters"]]
    for tone in lib["tones"]:
        value = _finite((tones or {}).get(tone["id"], 0.0), 0.0, tone["min"], tone["max"])
        raw += [(f["type"], f["fc"], f["factor"] * value, f["q"]) for f in tone["filters"]]

    def build(k: float):
        out, approx = [], False
        for ftype, fc, gain, q in raw:
            f, changed = _fit_filter(ftype, fc, round(gain * k * 100.0) / 100.0, q, dev)
            if f.gain != 0.0:
                out.append(f)
                approx = approx or changed
        return out, approx

    def peak(filters) -> float:
        if not filters:
            return 0.0
        return float(dsp.cascade_db(filters, np.array(_CAP_FREQS + [f.fc for f in filters]), 48000.0).max())

    scale = 1.0
    filters, approx = build(scale)
    limited = peak(filters) > MAX_BOOST_DB + _CAP_SLACK
    if limited:
        lo, hi = 0.0, 1.0
        for _ in range(30):
            mid = (lo + hi) / 2.0
            if peak(build(mid)[0]) <= MAX_BOOST_DB + _CAP_SLACK:
                lo = mid
            else:
                hi = mid
        scale = lo
        filters, approx = build(scale)
    return {"bands": [f.as_dict() for f in filters], "approximate": approx, "limited": limited, "scale": scale}


def shape_bands(
    shapes: list[str],
    amount: float = 4.0,
    reverse: bool = False,
    device: dict | None = None,
) -> list[dict]:
    """Build parametric EQ bands for the given shape IDs, applying `amount`, `reverse`, and optional `device` limits.

    `device` may contain:
      - `shelves` (bool, default True)
      - `min_freq`, `max_freq` (float)
      - `max_boost_db`, `max_cut_db` (float)
      - `min_q`, `max_q` (float)
      - `shelf_max_boost_db`, `shelf_max_cut_db`, `shelf_min_q`, `shelf_max_q` (float, for shelves;
        default: the four above)
      - `max_bands` (int)
    """
    lib = all_shapes()
    amount = max(0.5, min(float(amount), 15.0))
    dev = device or {}
    max_bands = int(dev.get("max_bands", 12))

    filters: list[dsp.PEQFilter] = []
    for sid in shapes:
        spec = lib.get(str(sid))
        if spec is None:
            continue
        sign = -1.0 if (reverse and spec.get("reversible", False)) else 1.0
        for rec in spec.get("filters", []):
            ftype = str(rec["type"]).upper()
            fc = float(rec["fc"])
            gain = round(amount * float(rec["factor"]) * sign, 2)
            q = float(rec["q"])
            filters.append(_fit_filter(ftype, fc, gain, q, dev)[0])

    if max_bands > 0:
        filters = filters[:max_bands]
    return [f.as_dict() for f in filters]
