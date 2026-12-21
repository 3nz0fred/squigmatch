"""Shared EQ shapes library (range shapes, overall shapes, ready-made presets).

Loads `squigmatch/data/eq_shapes.json` (shared with Kotlin/Compose) and produces parametric `PEQFilter` lists
respecting `amount`, `reverse` (for range shapes), and optional device constraints (converting shelves to peak
approximations when a device does not support shelves, clamping frequencies/gains/Q).
"""
from __future__ import annotations

import json
from pathlib import Path

from . import dsp

DATA_FILE = Path(__file__).resolve().parent / "data" / "eq_shapes.json"

_CACHE: dict | None = None


def load_library() -> dict:
    global _CACHE
    if _CACHE is None:
        _CACHE = json.loads(DATA_FILE.read_text(encoding="utf-8"))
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
      - `max_bands` (int)
    """
    lib = all_shapes()
    amount = max(0.5, min(float(amount), 15.0))
    dev = device or {}
    allow_shelves = bool(dev.get("shelves", True))
    f_lo = float(dev.get("min_freq", 20.0))
    f_hi = float(dev.get("max_freq", 20000.0))
    g_hi = float(dev.get("max_boost_db", 30.0))
    g_lo = float(dev.get("max_cut_db", -30.0))
    q_lo = float(dev.get("min_q", 0.1))
    q_hi = float(dev.get("max_q", 30.0))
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
            if not allow_shelves and ftype in ("LSC", "HSC"):
                f = _peak_approx_for_shelf(ftype, fc, gain)
            else:
                f = dsp.PEQFilter(ftype, fc, gain, q)
            filters.append(dsp.PEQFilter(
                type=f.type,
                fc=round(max(f_lo, min(f.fc, f_hi)), 1),
                gain=round(max(g_lo, min(f.gain, g_hi)), 2),
                q=round(max(q_lo, min(f.q, q_hi)), 3),
            ))

    if max_bands > 0:
        filters = filters[:max_bands]
    return [f.as_dict() for f in filters]
