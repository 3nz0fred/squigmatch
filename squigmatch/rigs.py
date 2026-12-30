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

from . import dsp, safe_file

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
    base_url_711, base_url_5128 = (u.strip().rstrip("/") + "/" for u in (base_url_711, base_url_5128))
    if base_url_711.casefold() == base_url_5128.casefold():
        raise RuntimeError("Both addresses are the same database: give one measured on a 711 and one on a 5128.")
    db711 = squig.DBTarget("rig 711", "711", base_url_711)
    db5128 = squig.DBTarget("rig 5128", "5128", base_url_5128)
    with squig.untrusted():
        pb711 = {e["model"].lower(): e for e in squig.fetch_phonebook(db711)}
        pb5128 = {e["model"].lower(): e for e in squig.fetch_phonebook(db5128)}
    common = sorted(set(pb711) & set(pb5128))[:max_pairs]
    if not common:
        raise RuntimeError(f"No IEM is in both databases ({len(pb711)} in the 711 one, {len(pb5128)} in the 5128 one).")
    say(f"{len(common)} IEMs measured on both rigs; downloading...")

    def pair(key):
        try:
            with squig.untrusted():  # address checks are thread-local
                a = squig.download_measurement(pb711[key])
                b = squig.download_measurement(pb5128[key])
        except Exception:  # noqa: BLE001 - a missing file just drops this pair
            return None
        v = a.valid & b.valid
        return np.where(v, b.aligned() - a.aligned(), np.nan)

    with ThreadPoolExecutor(max_workers=4) as pool:
        diffs = []
        for i, diff in enumerate(pool.map(pair, common), 1):
            if diff is not None:
                diffs.append(diff)
            say(f"Checked {i} of {len(common)} pairs")
    if not diffs:
        raise RuntimeError(f"None of the {len(common)} paired IEMs could be downloaded from both databases.")
    stack = np.vstack(diffs)
    covered = np.isfinite(stack).any(axis=0)
    lo, hi = (dsp.FREQ_GRID[covered][[0, -1]] if covered.any() else (0.0, 0.0))
    if not covered.any() or lo > 100.0 or hi < 10000.0:
        raise RuntimeError(f"The pairs only share measurements from {lo:.0f} to {hi:.0f} Hz: the converter needs at "
                           "least 100 Hz to 10 kHz.")
    # frequencies no pair covers hold the nearest measured value: 0 dB there would be a step in the curve
    med = np.interp(dsp.LOG2_GRID, dsp.LOG2_GRID[covered], np.nanmedian(stack[:, covered], axis=0))
    med = dsp.smooth_octave(med, 1 / 6)
    med -= dsp.band_mean(med, 300.0, 3000.0)
    # store at 1/12-octave resolution
    freqs = 20.0 * 2.0 ** (np.arange(0, int(12 * math.log2(1000)) + 1) / 12.0)
    db = np.interp(np.log2(freqs), dsp.LOG2_GRID, med)
    return freqs, db, len(diffs)


CONVERTER_WHAT = "the rig converter"
ACK_WHAT = "your answer about rig conversion"


def _parse_curve(raw: bytes) -> dict:
    data = safe_file.parse_json(raw)
    if not isinstance(data, dict) or not isinstance(data.get("freqs"), list) or not isinstance(data.get("db"), list):
        raise ValueError("not a converter file")
    return data


def previous_converter_file():
    """Where the one copy of a replaced converter is kept."""
    p = _user_file()
    return p.with_name(p.stem + ".previous.json")


def save_user_curve(freqs, db, source: str):
    """Install the curve, keeping the one it replaces. OSError (a message for people) when it can't be saved."""
    p = _user_file()
    data = json.dumps({"source": source, "freqs": [round(float(f), 2) for f in freqs],
                       "db": [round(float(v), 2) for v in db]}).encode("utf-8")
    with safe_file.editing(p, CONVERTER_WHAT, _parse_curve) as (_old, raw):
        if raw is not None and raw != data:
            safe_file.save(previous_converter_file(), "a copy of the old rig converter", raw)
        safe_file.save(p, CONVERTER_WHAT, data)
    return p


# ------------------------------------------------------------------------------------------
# The converter: load / remove a compensation curve, and the acknowledgement that goes with it
# ------------------------------------------------------------------------------------------
# A 711 -> 5128 conversion is an average difference between two rigs. It can be several dB off for a particular IEM
# (above ~5 kHz, and with deep insertion), so it is for rough matching, not a measurement. Nothing is converted for
# the user's IEM measurements until they have read that and said so; the acknowledgement is remembered next to the curve.
ACK_FILE_NAME = "rig_comp_ack.json"
ACK_TEXT = ("A 711 → 5128 conversion is an average difference between two rigs. It can be several dB off for a "
            "particular IEM, especially above about 5 kHz and with deep insertion. Use it for rough matching, not as a "
            "measurement.")
BADGE = "converted {a}→{b}"
MIN_POINTS, MAX_POINTS = 8, 5000
MAX_ABS_DB = 30.0          # a real 711 / 5128 difference is a few dB; anything past this is not one


def _ack_file():
    from .squig import CONFIG_DIR
    return CONFIG_DIR / ACK_FILE_NAME


def acknowledged() -> bool:
    try:
        return bool(json.loads(_ack_file().read_text(encoding="utf-8")).get("acknowledged") is True)
    except (OSError, ValueError, AttributeError):
        return False


def _parse_ack(raw: bytes) -> dict:
    data = safe_file.parse_json(raw)
    if not isinstance(data, dict):
        raise ValueError("not an acknowledgement file")
    return data


def set_acknowledged(value: bool = True) -> None:
    p = _ack_file()
    if not value:
        safe_file.remove(p, ACK_WHAT)
        return
    with safe_file.editing(p, ACK_WHAT, _parse_ack):
        safe_file.save(p, ACK_WHAT, json.dumps({"acknowledged": True}).encode("utf-8"))


def validate_compensation(data) -> tuple[list, list, str]:
    """(freqs, db, source) from the parsed JSON of a compensation file, or ValueError with a message for people.
    Shape: {"source": text (optional), "freqs": [Hz...], "db": [dB...]} (5128 minus 711, same length)."""
    if not isinstance(data, dict):
        raise ValueError("That is not a converter file: it should be a JSON object with \"freqs\" and \"db\" lists.")
    f, db = data.get("freqs"), data.get("db")
    if not isinstance(f, list) or not isinstance(db, list):
        raise ValueError("The converter file needs \"freqs\" (Hz) and \"db\" (5128 minus 711, in dB) lists.")
    if len(f) != len(db):
        raise ValueError(f"\"freqs\" has {len(f)} values but \"db\" has {len(db)}: they must match.")
    if not MIN_POINTS <= len(f) <= MAX_POINTS:
        raise ValueError(f"The converter needs between {MIN_POINTS} and {MAX_POINTS} points (this one has {len(f)}).")
    for name, arr in (("freqs", f), ("db", db)):
        if any(isinstance(v, bool) or not isinstance(v, (int, float)) or not -1e12 < v < 1e12 for v in arr):
            raise ValueError(f"\"{name}\" must contain only finite numbers.")
    fa, da = np.asarray(f, float), np.asarray(db, float)
    if np.any(fa <= 0) or np.any(np.diff(fa) <= 0):
        raise ValueError("\"freqs\" must be positive and strictly increasing.")
    if fa[0] > 100.0 or fa[-1] < 10000.0:
        raise ValueError("The converter must cover at least 100 Hz to 10 kHz.")
    if np.max(np.abs(da)) > MAX_ABS_DB:
        raise ValueError(f"A difference of more than {MAX_ABS_DB:g} dB between rigs is not realistic: check the file "
                         "is 5128 minus 711 in dB.")
    source = data.get("source")
    return ([float(v) for v in fa], [float(v) for v in da],
            source[:200] if isinstance(source, str) and source.strip() else "imported file")


def install_converter(data, user_acknowledged: bool, source: str | None = None):
    """Validate `data` (parsed JSON) and save it where `_load_curve` reads it. Refuses without the user's
    acknowledgement (ValueError). Returns the saved path."""
    f, db, src = validate_compensation(data)
    if user_acknowledged is not True:
        raise ValueError("Read the note about rig conversion and confirm before the converter is used.")
    p = save_user_curve(f, db, source or src)
    set_acknowledged(True)
    return p


def install_converter_text(text: str, user_acknowledged: bool, source: str | None = None):
    try:
        data = json.loads(str(text).lstrip("﻿"))
    except (ValueError, RecursionError) as e:
        raise ValueError("That file is not valid JSON.") from e
    return install_converter(data, user_acknowledged, source)


def remove_converter() -> bool:
    """Delete the installed converter and the acknowledgement. True when there was one."""
    had = _user_file().exists()
    safe_file.remove(_user_file(), CONVERTER_WHAT)
    set_acknowledged(False)
    return had


def converter_info() -> dict:
    """{"installed", "source", "acknowledged", "points", "ack_text"} for the settings screens."""
    f, _db, src = _load_curve()
    return {"installed": f is not None, "source": src if f is not None else "",
            "points": int(f.size) if f is not None else 0, "acknowledged": acknowledged(), "ack_text": ACK_TEXT}


def badge(from_rig: str, to_rig: str) -> str:
    return BADGE.format(a=from_rig, b=to_rig)


def convertible(a: str, b: str) -> bool:
    return a != b and {a, b} <= {"711", "5128"}


def target_curve_state(source_rig: str, target_rig: str, is_iem: bool = True, convert_on: bool = True):
    """How a TARGET CURVE (not an IEM measurement) meets a measurement of `source_rig`:
    (compensation to add to the target, one-line note, converted badge). Never blocks anything: a target is a shape
    to aim at, not a second measurement, so it is converted when a converter is installed and both rigs are 711 / 5128,
    and otherwise used as it is."""
    zero = np.zeros_like(dsp.FREQ_GRID)
    bad = ("", "unknown", "mixed")
    if target_rig in bad or source_rig in bad or target_rig == source_rig:
        return zero, "", ""
    if is_iem and convert_on and compensation_available() and convertible(source_rig, target_rig):
        return compensation_db(target_rig, source_rig), "", badge(target_rig, source_rig)
    return zero, f"This is a {target_rig} target; shown as-is on {source_rig} measurements.", ""
