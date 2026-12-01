"""The one module the native Android app (Kotlin/Compose via Chaquopy) calls. Contract: android/ENGINE_API.md.

Every function takes plain values and returns JSON text (or str/int/bool/None). It wraps session.Session, the
same engine the Toga app drives, so nothing here knows about widgets. Slow calls (load_index, load, load_saved,
fit) block; Kotlin runs them on a background thread and polls progress() / fit_progress() / state() meanwhile,
so each kind has a lock around changes to its Session and progress lives in small dicts.

Importing this module is cheap and has no side effects: the engine is imported inside start() after
SQUIGMATCH_HOME is set (the engine reads it at import time).
"""
from __future__ import annotations

import json
import math
import os
import threading

N_POINTS = 256            # every curve sent to the app is resampled to this many log-spaced frequencies
F_LO, F_HI = 20.0, 20000.0
MAX_HITS = 40
LISTS = ("favourites", "owned")
_LIST_ORDER = ("owned", "favourites")  # the order session.saved_items() uses (My IEMs first)

_ctx: dict | None = None  # set by start(): {"sessions": {kind: _Kind}, "lib", "np", "sm", "squig", ...}


class _Kind:
    """One kind's Session plus everything that is shared between the calling threads."""

    def __init__(self, session):
        self.session = session
        self.lock = threading.RLock()
        self.message = ""
        self.fit_info = {"running": False, "bands": 0, "total": 0, "rmse": 0.0, "elapsed": 0.0, "stage": ""}
        self.stop = threading.Event()
        self.index_ids: dict[int, int] = {}   # id(entry) -> position in session.index
        self.saved: list = []                 # LibraryItems behind state()["saved"] ids


# ---------------------------------------------------------------------------------------------- lifecycle
def start(home: str) -> None:
    """Call once, first. Safe to call again (no-op)."""
    global _ctx
    if _ctx is not None:
        return
    os.environ["SQUIGMATCH_HOME"] = str(home)
    import numpy as np
    from squigmatch import __version__, devices, dsp, library, optimizer, squig

    from . import session as sm
    lib = library.Library(squig.CONFIG_DIR / "library.json")
    device_list = devices.load_devices()
    kinds = {k: _Kind(sm.Session(k, lib, device_list)) for k in squig.KINDS}
    freqs = np.geomspace(F_LO, F_HI, N_POINTS)
    _ctx = {"kinds": kinds, "np": np, "sm": sm, "squig": squig, "dsp": dsp, "optimizer": optimizer,
            "version": __version__, "devices": device_list, "freqs": freqs, "log_grid": np.log2(dsp.FREQ_GRID),
            "log_freqs": np.log2(freqs)}


def _kind(kind: str) -> _Kind:
    if _ctx is None:
        raise RuntimeError("bridge.start(home) must be called first")
    try:
        return _ctx["kinds"][kind]
    except KeyError:
        raise ValueError(f"unknown kind {kind!r}") from None


def _dump(obj) -> str:
    return json.dumps(obj, ensure_ascii=False)


def load_index(kind: str, force: bool = False) -> str:
    k = _kind(kind)
    k.message = "Loading the index (the first time takes about a minute)…"
    k.session.load_index(bool(force), progress=lambda msg: setattr(k, "message", str(msg)))
    with k.lock:
        k.index_ids = {id(e): i for i, e in enumerate(k.session.index)}
    k.message = f"{len(k.session.index):,} {k.session.noun_plural} ready."
    return _dump({"count": len(k.session.index)})


def progress(kind: str) -> str:
    return _kind(kind).message


# ---------------------------------------------------------------------------------------------- find & load
def search(kind: str, text: str) -> str:
    k = _kind(kind)
    with k.lock:
        hits = k.session.search(text, limit=MAX_HITS)
        if len(k.index_ids) != len(k.session.index):  # index set without load_index (or rebuilt)
            k.index_ids = {id(e): i for i, e in enumerate(k.session.index)}
        return _dump([{"id": k.index_ids[id(e)], "label": e.get("label") or e["model"], "model": e["model"],
                       "brand": e.get("brand", ""), "reviewer": e.get("reviewer", ""), "rig": e.get("rig", ""),
                       "variants": [v["name"] for v in e["variants"]]} for e in hits])


def _download_into(k: _Kind, side: str, entry: dict, variant: int, every: bool) -> str:
    what = "every reviewer's measurement of " if every else ""
    k.message = f"Downloading {what}{entry['model']}…"
    ms, skipped = k.session.download(entry, variant, every)   # blocking, no lock held
    with k.lock:
        cleared = k.session.set_side(side, entry, variant, every, ms, skipped)
    k.message = f"{side.title()} loaded." + ("\nThe previous EQ was for another pair: fit again." if cleared else "")
    return state(k.session.kind)


def load(kind: str, side: str, id: int, variant: int = 0, every: bool = False) -> str:
    k = _kind(kind)
    _check_side(side)
    index = k.session.index
    if not 0 <= int(id) < len(index):
        raise ValueError(f"no {k.session.noun} with id {id} (the index may have been rebuilt; search again)")
    return _download_into(k, side, index[int(id)], int(variant), bool(every))


def load_saved(kind: str, side: str, saved_id: int) -> str:
    k = _kind(kind)
    _check_side(side)
    with k.lock:
        items = k.saved or [it for _t, it in k.session.saved_items()]
        if not 0 <= int(saved_id) < len(items):
            raise ValueError(f"no saved item with id {saved_id}")
        item = items[int(saved_id)]
        if item.is_local:
            raise ValueError("Local measurement files can only be used in the PC app.")
        entry, variant = k.session.entry_for_item(item)
    return _download_into(k, side, entry, variant, False)


def swap(kind: str) -> str:
    k = _kind(kind)
    with k.lock:
        k.session.swap()
    return state(kind)


def toggle_list(kind: str, side: str, name: str) -> str:
    k = _kind(kind)
    _check_side(side)
    if name not in LISTS:
        raise ValueError(f"unknown list {name!r}")
    with k.lock:
        if k.session.toggle_list(side, name) is None:
            raise ValueError(f"Load a {side} {k.session.noun} first.")
    return state(kind)


def _check_side(side: str) -> None:
    if side not in ("source", "target"):
        raise ValueError(f"unknown side {side!r}")


# ---------------------------------------------------------------------------------------------- settings
def set_settings(kind: str, settings: str) -> str:
    k = _kind(kind)
    new = json.loads(settings) if isinstance(settings, str) else dict(settings)
    s = k.session
    with k.lock:
        if "n_bands" in new:
            s.n_bands = max(1, min(int(new["n_bands"]), _ctx["sm"].MAX_BANDS))
        if "device" in new:
            s.device = next((d for d in _ctx["devices"] if d.name == new["device"]), None) or _unknown_device(new)
        if "use_shelves" in new:
            s.use_shelves = bool(new["use_shelves"])
        if "max_out" in new:
            s.max_out = bool(new["max_out"])
        if "layer_prefs" in new:
            s.layer_prefs = bool(new["layer_prefs"])
        if "prefs" in new:
            p = s.prefs
            q = new["prefs"]
            from squigmatch import prefs
            s.prefs = prefs.Preferences(float(q.get("tilt", p.tilt_db_oct)), float(q.get("bass", p.bass_db)),
                                        float(q.get("treble", p.treble_db)), float(q.get("eargain", p.eargain_db)))
    return state(kind)


def _unknown_device(new):
    raise ValueError(f"unknown device {new['device']!r}")


# ---------------------------------------------------------------------------------------------- fitting
def fit(kind: str) -> str:
    k = _kind(kind)
    s, sm = k.session, _ctx["sm"]
    with k.lock:
        try:
            job = s.prepare_fit()
        except sm.NotReady as e:
            return _dump({"ok": False, "message": str(e), "state": json.loads(state(kind))})
        k.stop.clear()
        k.fit_info = {"running": True, "bands": 0, "total": job["cfg"].n_bands, "rmse": 0.0, "elapsed": 0.0,
                      "stage": "starting"}

    def on_progress(info):
        k.fit_info = {"running": True, "bands": int(info["bands"]), "total": k.fit_info["total"],
                      "rmse": float(info["rmse"]), "elapsed": float(info["elapsed"]), "stage": str(info["stage"])}
    try:
        result = s.run_fit(job, on_progress, k.stop.is_set)
    finally:
        k.fit_info = {**k.fit_info, "running": False}
    with k.lock:
        kept = s.apply_fit(job, result)
    if not kept:
        msg = "Fit discarded: the source or target changed while it ran. Fit again."
    else:
        extra = f", {result.dropped_bands} under 0.1 dB dropped" if result.dropped_bands else ""
        msg = (f"{'Stopped early (kept the best so far)' if result.stopped else 'Done'}: "
               f"{len(result.filters)} filters in {result.seconds:.1f} s{extra}.")
    k.message = msg
    return _dump({"ok": bool(kept), "message": msg, "state": json.loads(state(kind))})


def fit_progress(kind: str) -> str:
    return _dump(_kind(kind).fit_info)


def stop(kind: str) -> None:
    _kind(kind).stop.set()


def export(kind: str, fmt: str) -> str:
    k = _kind(kind)
    with k.lock:
        name, text = k.session.export(fmt)
    return _dump({"name": name, "text": text})


# ---------------------------------------------------------------------------------------------- state
def state(kind: str) -> str:
    k = _kind(kind)
    with k.lock:
        return _dump(_state(k))


def _state(k: _Kind) -> dict:
    s, sm = k.session, _ctx["sm"]
    saved = [(name, it) for name in _LIST_ORDER for it in s.library.get(s.kind, name)]  # = s.saved_items() order
    k.saved = [it for _name, it in saved]
    return {
        "kind": s.kind, "noun": s.noun, "noun_plural": s.noun_plural, "index_count": len(s.index),
        "version": _ctx["version"],
        "sides": {side: _side(s, side) for side in sm.SIDES},
        "settings": {"n_bands": s.n_bands, "device": s.device.name, "use_shelves": s.use_shelves,
                     "max_out": s.max_out, "layer_prefs": s.layer_prefs,
                     "prefs": {"tilt": s.prefs.tilt_db_oct, "bass": s.prefs.bass_db, "treble": s.prefs.treble_db,
                               "eargain": s.prefs.eargain_db}, "max_bands": sm.MAX_BANDS},
        "devices": [d.name for d in _ctx["devices"]],
        "presets": list(sm.BAND_PRESETS), "placebo_bands": _ctx["optimizer"].PLACEBO_BANDS,
        "placebo": sm.placebo_line(s.n_bands, s.noun),
        "formats": [{"key": key, "label": label} for key, (label, _suffix) in sm.FORMATS.items()],
        "saved": [{"id": i, "label": it.display(), "list": name} for i, (name, it) in enumerate(saved)],
        "curves": _curves(s), "summary": s.summary_text(), "filter_lines": s.filter_lines(),
        "problems": s.device.problems(s.all_filters()),
    }


def _side(s, side: str) -> dict:
    sd = s.sides[side]
    loaded = s.loaded(side)
    return {"loaded": loaded, "describe": s.describe(side), "short": s.short(side) if loaded else "",
            "variants": [v["name"] for v in sd.entry["variants"]] if sd.entry else [], "variant": sd.variant,
            "every": sd.every_reviewer, "favourite": s.in_list(side, "favourites"), "mine": s.in_list(side, "owned"),
            "rig": sd.summary.rig if sd.summary else "", "reviewers": len(sd.measurements)}


def _resample(arr):
    """One curve on the 256-point grid, rounded, NaN/inf as None (None stays None)."""
    if arr is None:
        return None
    np = _ctx["np"]
    out = np.interp(_ctx["log_freqs"], _ctx["log_grid"], np.asarray(arr, dtype=float))
    return [round(float(v), 3) if math.isfinite(v) else None for v in out]


def _number(v):
    return round(float(v), 3) if v is not None and math.isfinite(v) else None


def _curves(s) -> dict:
    c = s.curves()
    both = "err" in c
    filters = c["filters"]
    n_fit = len(s.filters)
    return {
        "freqs": [round(float(f), 3) for f in _ctx["freqs"]],
        "src": _resample(c.get("src")), "tgt": _resample(c.get("tgt")), "tgt_raw": _resample(c.get("tgt_raw")),
        "post": _resample(c.get("post")), "eq": _resample(c["eq"]) if filters else None,
        "err": _resample(c.get("err")),
        "filters": [{"type": f.type, "fc": round(float(f.fc), 1), "gain": round(float(f.gain), 2),
                     "q": round(float(f.q), 2), "role": "fitted" if i < n_fit else "preference"}
                    for i, f in enumerate(filters)],
        "preamp": round(float(_ctx["dsp"].preamp_for(filters)), 2) if filters else 0.0,
        "error_before": _number(c["error_before"]) if both else None,
        "error_after": _number(c["error_after"]) if both and filters else None,
        "warn": c["warn"], "fit_ok": bool(c["fit_ok"]),
    }


# ---------------------------------------------------------------------------------------------- manual EQ
def _eq_arg(json_eq):
    """A manual EQ from its JSON text (or dict): {"preamp", "bands": [{"type", "fc", "gain", "q", "enabled"}]}."""
    from squigmatch import manual_eq
    return manual_eq.ManualEq.from_dict(json.loads(json_eq) if isinstance(json_eq, str) else dict(json_eq))


def eq_from_text(text: str) -> str:
    """APO / AutoEq ParametricEQ text -> JSON {"preamp", "bands", "warnings"}. Never raises on bad lines."""
    from squigmatch import manual_eq
    eq, warnings = manual_eq.ManualEq.from_text(text)
    return _dump({**eq.to_dict(), "warnings": warnings})


def eq_export(json_eq, fmt: str) -> str:
    """JSON {"name", "text"}. fmt: "apo", "autoeq" or "wavelet" (Wavelet GraphicEQ, no preamp)."""
    from squigmatch import export
    eq = _eq_arg(json_eq)
    if fmt == "apo":
        name, text = "Manual EQ.txt", eq.to_apo_text()
    elif fmt == "autoeq":
        name, text = "Manual EQ.txt", eq.to_autoeq_text()
    elif fmt == "wavelet":
        name, text = "Manual EQ (Wavelet).txt", export.wavelet_from_filters(eq.to_filters())
    else:
        raise ValueError(f"unknown format {fmt!r}")
    return _dump({"name": name, "text": text})


def eq_from_fit(kind: str) -> str:
    """The current session's fitted filters (fit plus preferences) as a manual EQ JSON {"preamp", "bands"}."""
    from squigmatch import dsp, manual_eq
    k = _kind(kind)
    with k.lock:
        filters = k.session.all_filters()
    kept = manual_eq.strongest_filters(filters)
    preamp = dsp.preamp_for(kept) if kept else 0.0
    out = manual_eq.ManualEq.from_filters(kept, preamp).to_dict()
    out["warnings"] = ([f"The fit has {len(filters)} filters; the editor kept the {len(kept)} strongest."]
                       if len(kept) < len(filters) else [])
    return _dump(out)
