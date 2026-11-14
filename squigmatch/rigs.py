"""711 vs 5128 rig handling.

The two couplers disagree by several dB in the treble, so matching across rigs without a
correction is meaningless. The app therefore blocks cross-rig matches unless a compensation
curve (median of 5128 - 711 over IEMs measured on both rigs by the same reviewer) is available.

No curve ships with the app: the two public sources checked on 2026-11-07 are unusable
(Hangout.Audio returns HTTP 403 for measurement files; listener's files 404 at the path their
config declares). Build one from any reviewer who publishes both rigs openly with:
    python -m squigmatch derive-rig-comp --db711 <base url> --db5128 <base url>
or drop a JSON file {"source": ..., "freqs": [...], "db": [...]} at ~/.squigmatch/rig_comp_5128_minus_711.json
"""
from __future__ import annotations

import json
import math
from concurrent.futures import ThreadPoolExecutor

import numpy as np

from . import dsp

USER_FILE_NAME = "rig_comp_5128_minus_711.json"


def _user_file():
    from .squig import CONFIG_DIR
    return CONFIG_DIR / USER_FILE_NAME


def _load_curve():
    """The user's compensation curve, or (None, None, "unavailable") if there is none or it doesn't make sense."""
    try:
        p = _user_file()
        if p.exists():
            d = json.loads(p.read_text(encoding="utf-8"))
            if isinstance(d, dict) and isinstance(d.get("freqs"), list) and isinstance(d.get("db"), list):
                f = np.asarray(d["freqs"], float)
                db = np.asarray(d["db"], float)
                ok = (f.ndim == 1 and f.shape == db.shape and f.size >= 2 and np.all(np.isfinite(f))
                      and np.all(np.isfinite(db)) and np.all(f > 0))
                if ok:
                    order = np.argsort(f)
                    f, db = f[order], db[order]
                    if np.all(np.diff(f) > 0):
                        return f, db, str(d.get("source", p))
    except (OSError, ValueError, TypeError):
        pass
    return None, None, "unavailable"


def compensation_available() -> bool:
    return _load_curve()[0] is not None


def comp_5128_minus_711() -> np.ndarray:
    f, db, _ = _load_curve()
    if f is None:
        return np.zeros_like(dsp.FREQ_GRID)
    return np.interp(dsp.LOG2_GRID, np.log2(f), db)


def compensation_db(from_rig: str, to_rig: str) -> np.ndarray:
    """Curve to ADD to a measurement made on `from_rig` so it approximates `to_rig`."""
    if from_rig == to_rig or "unknown" in (from_rig, to_rig) or "mixed" in (from_rig, to_rig):
        return np.zeros_like(dsp.FREQ_GRID)
    c = comp_5128_minus_711()
    return c if (from_rig, to_rig) == ("711", "5128") else -c


def rigs_compatible(a: str, b: str) -> bool:
    return a == b or "unknown" in (a, b)


def derive_rig_compensation(base_url_711: str, base_url_5128: str, max_pairs=60, progress=None):
    """Median (5128 - 711) over IEMs one reviewer measured on both rigs -> (freqs, db, n_pairs)."""
    from . import squig
    say = progress or (lambda _m: None)
    db711 = squig.DBTarget("rig 711", "711", base_url_711)
    db5128 = squig.DBTarget("rig 5128", "5128", base_url_5128)
    pb711 = {e["model"].lower(): e for e in squig.fetch_phonebook(db711)}
    pb5128 = {e["model"].lower(): e for e in squig.fetch_phonebook(db5128)}
    common = sorted(set(pb711) & set(pb5128))[:max_pairs]
    say(f"{len(common)} IEMs measured on both rigs; downloading...")

    def pair(key):
        try:
            a = squig.download_measurement(pb711[key])
            b = squig.download_measurement(pb5128[key])
        except Exception:  # noqa: BLE001 - a missing file just drops this pair
            return None
        v = a.valid & b.valid
        return np.where(v, b.aligned() - a.aligned(), np.nan)

    with ThreadPoolExecutor(max_workers=4) as pool:
        diffs = [d for d in pool.map(pair, common) if d is not None]
    if not diffs:
        raise RuntimeError(f"None of the {len(common)} paired IEMs could be downloaded from both databases.")
    med = np.nanmedian(np.vstack(diffs), axis=0)
    med = dsp.smooth_octave(np.nan_to_num(med), 1 / 6)
    med -= dsp.band_mean(med, 300.0, 3000.0)
    # store at 1/12-octave resolution
    freqs = 20.0 * 2.0 ** (np.arange(0, int(12 * math.log2(1000)) + 1) / 12.0)
    db = np.interp(np.log2(freqs), dsp.LOG2_GRID, med)
    return freqs, db, len(diffs)


def save_user_curve(freqs, db, source: str):
    p = _user_file()
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps({"source": source, "freqs": [round(float(f), 2) for f in freqs],
                             "db": [round(float(v), 2) for v in db]}), encoding="utf-8")
    return p
