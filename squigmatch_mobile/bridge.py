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
    """Load index entry `id`. A negative id means saved item -(id + 1): lets variant / every-reviewer changes act
    on a saved item (whose entry may be its own snapshot, not in the index)."""
    k = _kind(kind)
    _check_side(side)
    id = int(id)
    with k.lock:
        if id < 0:
            entry, _saved_variant = _saved_entry(k, -id - 1)
        else:
            index = k.session.index
            if not 0 <= id < len(index):
                raise ValueError(f"no {k.session.noun} with id {id} (the index may have been rebuilt; search again)")
            entry = index[id]
    return _download_into(k, side, entry, int(variant), bool(every))


def _saved_entry(k: _Kind, saved_id: int):
    """(entry, saved variant position) for saved item `saved_id`. Call with k.lock held."""
    items = k.saved or [it for _t, it in k.session.saved_items()]
    if not 0 <= int(saved_id) < len(items):
        raise ValueError(f"no saved item with id {saved_id}")
    item = items[int(saved_id)]
    if item.is_local:
        raise ValueError("Local measurement files can only be used in the PC app.")
    return k.session.entry_for_item(item)


def load_saved(kind: str, side: str, saved_id: int) -> str:
    k = _kind(kind)
    _check_side(side)
    with k.lock:
        entry, variant = _saved_entry(k, saved_id)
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
            return _dump({"ok": False, "message": str(e), "state": _state(k)})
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
    with k.lock:
        snapshot = _state(k)
    return _dump({"ok": bool(kept), "message": msg, "state": snapshot})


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


# ---------------------------------------------------------------------------------------------- presets
# The preset library (squigmatch/presets.py) and online search (squigmatch/online_presets.py). Not per kind:
# one library for both. Results are JSON text; a preset's JSON carries "stats" (preamp, filters, fits, source_label).
_presets_lock = threading.Lock()


def _library():
    if _ctx is None:
        raise RuntimeError("bridge.start(home) must be called first")
    with _presets_lock:
        if _ctx.get("presets") is None:
            from squigmatch import presets
            _ctx["presets"] = presets.Library()
        return _ctx["presets"]


def _preset_json(lib, p) -> dict:
    return {**p.to_dict(), "stats": lib.stats(p)}


def _filter_arg(filter: str) -> str:
    if filter not in ("all", "favourites"):
        raise ValueError(f"unknown filter {filter!r} (use 'all' or 'favourites')")
    return filter


def presets_list(filter: str, query: str) -> str:
    """JSON list of presets (sorted by name) for filter "all" / "favourites" and a text query."""
    lib = _library()
    return _dump([_preset_json(lib, p) for p in lib.list(_filter_arg(filter), query or "")])


def presets_save(name: str, eq_json: str, kind: str) -> str:
    """Save an EQ (JSON, see the Manual EQ section) as a new preset in My Library. kind: "iem", "headphone" or ""."""
    lib = _library()
    p = lib.save(name, _eq_arg(eq_json).to_dict(), kind=kind or "")
    return _dump(_preset_json(lib, p))


def presets_rename(id: str, name: str) -> str:
    lib = _library()
    return _dump(_preset_json(lib, lib.rename(id, name)))


def presets_delete(id: str) -> None:
    _library().delete(id)


def presets_favourite(id: str, on: bool) -> str:
    lib = _library()
    return _dump(_preset_json(lib, lib.set_favourite(id, bool(on))))


def presets_duplicate(id: str) -> str:
    lib = _library()
    return _dump(_preset_json(lib, lib.duplicate(id)))


def presets_export(id: str, fmt: str) -> str:
    """JSON {"name", "text"} for one preset. fmt: "apo", "autoeq" or "wavelet"."""
    name, text = _library().export_preset(id, fmt)
    return _dump({"name": name, "text": text})


def presets_import_text(name: str, text: str) -> str:
    """Import an APO / AutoEq text as one preset named `name`. JSON {"preset", "warnings"}. Raises when the text has
    no EQ in it."""
    lib = _library()
    p, warnings = lib.import_text(name, text)
    return _dump({"preset": _preset_json(lib, p), "warnings": warnings})


def presets_export_all(which: str) -> str:
    """JSON {"name", "text"}: the whole library ("all") or the favourites ("favourites") as a .json file."""
    name, text = _library().export_library(which)
    return _dump({"name": name, "text": text})


def presets_import_all(text: str) -> str:
    """Merge a SquigMatch library .json. JSON {"added", "skipped", "warnings"}."""
    return _dump(_library().import_library(text))


def _result_arg(result_json) -> dict:
    if not isinstance(result_json, str):
        return dict(result_json)
    try:
        result = json.loads(result_json)
    except ValueError:
        raise ValueError("not an online result (bad JSON)") from None
    if not isinstance(result, dict):
        raise ValueError("not an online result")
    return result


def online_search(query: str, source: str, kind) -> str:
    """JSON list of online results (see online_presets.search). Blocking the first time: downloads the indexes."""
    from squigmatch import online_presets
    return _dump(online_presets.search(query or "", source or "all", kind or None))


def online_preview(result_json: str) -> str:
    """Fetch an online result to look at, WITHOUT saving it: JSON preset (with "stats"). Use online_open when the
    user opens it in the editor or saves it. Blocking for AutoEq (downloads its file)."""
    from squigmatch import online_presets
    preset = online_presets.fetch(_result_arg(result_json))
    return _dump(_preset_json(_library(), preset))


def online_open(result_json: str) -> str:
    """Fetch an online result and save a copy to My Library (an identical copy already there is reused). JSON
    preset. Blocking for AutoEq (downloads its file)."""
    from squigmatch import online_presets
    lib = _library()
    preset = online_presets.fetch(_result_arg(result_json))
    return _dump(_preset_json(lib, lib.save_copy(preset)))


def online_progress() -> str:
    from squigmatch import online_presets
    return online_presets.progress()
