"""The one module the native Android app (Kotlin/Compose via Chaquopy) calls. Contract: android/ENGINE_API.md.

Every function takes plain values and returns JSON text (or str/int/bool/None). It wraps session.Session, the
same engine the Toga app drives, so nothing here knows about widgets. Slow calls (load_index, load, load_saved,
fit) block; Kotlin runs them on a background thread and polls progress() / fit_progress() / state() meanwhile,
so each kind has a lock around changes to its Session and progress lives in small dicts.

Importing this module is cheap and has no side effects: the engine is imported inside start() after
SQUIGMATCH_HOME is set (the engine reads it at import time).
"""
from __future__ import annotations

import contextlib
import json
import math
import os
import re
import sys
import threading
import urllib.parse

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
        self.curve_index: list = []           # the target curves (squigmatch.target_curves), once listed
        self.stop = threading.Event()
        self.index_ids: dict[int, int] = {}   # id(entry) -> position in session.index
        self.saved: list = []                 # LibraryItems behind state()["saved"] ids
        self.after_connected: str | None = None   # the Device entry that was selected before the connected one
        self.shelves_saved: bool | None = None    # the shelves wish, kept while a no-shelf connected device forces them off


# ---------------------------------------------------------------------------------------------- lifecycle
def start(home: str) -> None:
    """Call once, first. Safe to call again (no-op)."""
    global _ctx
    if _ctx is not None:
        return
    os.environ["SQUIGMATCH_HOME"] = str(home)
    import numpy as np
    from squigmatch import __version__, devices, dsp, library, optimizer, rigs, squig

    from . import session as sm
    lib = library.Library(squig.CONFIG_DIR / "library.json")
    device_list = devices.load_devices()
    kinds = {k: _Kind(sm.Session(k, lib, device_list)) for k in squig.KINDS}
    freqs = np.geomspace(F_LO, F_HI, N_POINTS)
    cmp_session = sm.CompareSession({k: v.session for k, v in kinds.items()})
    _ctx = {"cmp": cmp_session, "cmp_lock": threading.RLock(), "kinds": kinds, "np": np, "sm": sm, "squig": squig, "dsp": dsp, "optimizer": optimizer, "rigs": rigs,
            "version": __version__, "devices": device_list, "connected": None, "freqs": freqs, "log_grid": np.log2(dsp.FREQ_GRID),
            "log_freqs": np.log2(freqs), "urlquote": urllib.parse.quote}


_qt_message: str | None = None


def import_from_qt(qt_home: str, home: str) -> None:
    """Desktop only, before start(): copy the Qt app's lists, presets, recent EQs and comparisons, once. It never
    stops the engine from starting."""
    global _qt_message
    os.environ["SQUIGMATCH_HOME"] = str(home)
    from squigmatch import qt_import
    try:
        _qt_message = qt_import.run(qt_home, home)
    except Exception as e:  # noqa: BLE001 - the app works without the copy, and the next start tries again
        print(f"import from the Qt app failed: {type(e).__name__}", file=sys.stderr)


def qt_import_message() -> str:
    """JSON text about what import_from_qt() did, or null. Given once."""
    global _qt_message
    message, _qt_message = _qt_message, None
    return _dump(message)


def problem_details(message: str) -> str:
    """JSON {"code", "data"} for an error message an earlier call raised with a machine-readable problem (a half
    finished write, a file that would be replaced ...), or null for any other message."""
    from squigmatch import problems
    return _dump(problems.details(message))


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


def _saved_item(k: _Kind, saved_id: int):
    items = k.saved or [it for _t, it in k.session.saved_items()]
    if not 0 <= int(saved_id) < len(items):
        raise ValueError(f"no saved item with id {saved_id}")
    return items[int(saved_id)]


def _saved_entry(k: _Kind, saved_id: int):
    """(entry, saved variant position) for saved item `saved_id`. Call with k.lock held."""
    item = _saved_item(k, saved_id)
    if item.is_curve:
        raise ValueError("A target curve can only be the target.")
    if item.is_local:
        raise ValueError("Local measurement files can only be used in the PC app.")
    return k.session.entry_for_item(item)


def load_saved(kind: str, side: str, saved_id: int) -> str:
    k = _kind(kind)
    _check_side(side)
    with k.lock:
        item = _saved_item(k, saved_id)
        if item.is_curve:
            if side != "target":
                raise ValueError(f"A target curve can only be the target: load a {k.session.noun} as the source.")
            ref = {"name": item.model, "reviewer": item.reviewer, "rig": item.rig, "base_url": item.base_url,
                   "url": item.base_url + _ctx["urlquote"](item.file) if item.file else ""}
        else:
            entry, variant = _saved_entry(k, saved_id)
    return _load_curve(k, ref) if item.is_curve else _download_into(k, side, entry, variant, False)


def swap(kind: str) -> str:
    k = _kind(kind)
    with k.lock:
        k.session.swap()
    return state(kind)


# ---------------------------------------------------------------------------------------------- local files & stacks
def _done(k: _Kind, text: str) -> str:
    k.message = text
    return state(k.session.kind)


def load_local(kind: str, side: str, name: str, text: str, mode: str = "replace") -> str:
    """Use the text of a REW / squig style .txt or .csv file as (part of) a side. `name` is the file's name (its
    extension is dropped). mode "replace" makes it the whole side; "stack" adds it to the side's stack (the PC app's
    Import file). Raises ValueError (the file isn't a frequency response; nothing added). Returns the state."""
    import hashlib
    k = _kind(kind)
    _check_side(side)
    if mode not in ("replace", "stack"):
        raise ValueError(f"unknown mode {mode!r}")
    stem = os.path.splitext(os.path.basename(str(name).strip()))[0] or "Imported file"
    text = str(text).lstrip("﻿")
    tag = f"imported:{stem}:{hashlib.sha1(text.encode('utf-8', 'ignore')).hexdigest()[:12]}"
    m = _ctx["squig"].local_measurement_from_text(text, stem, tag)   # ValueError: too few points
    with k.lock:
        s = k.session
        out = s.add_measurements(side, [m], replace=mode == "replace" or not s.loaded(side))
    if not out["added"]:
        raise ValueError(" ".join(out["notes"]) or f"Nothing was added to the {side}.")
    return _done(k, _added_message(side, out, m.label))


def _added_message(side: str, out: dict, label: str) -> str:
    msg = f"{side.title()}: {label}"
    if out["replaced_curve"]:
        msg += " (it replaces the target curve: a curve isn't averaged with measurements)"
    if out["cleared"]:
        msg += "\nThe previous EQ was for another pair: fit again."
    return msg


def stack_add(kind: str, side: str, id: int, variant: int = 0) -> str:
    """Add index entry `id` (one variant) to the side's stack (+ Stack). On an empty side it just loads it.
    *Blocking* (downloads). Raises ValueError if nothing was added (another rig, already in the stack)."""
    k = _kind(kind)
    _check_side(side)
    id = int(id)
    with k.lock:
        index = k.session.index
        if not 0 <= id < len(index):
            raise ValueError(f"no {k.session.noun} with id {id} (the index may have been rebuilt; search again)")
        entry = index[id]
    k.message = f"Downloading {entry['model']}…"
    out = k.session.stack_download(side, entry, int(variant), lock=k.lock)   # blocking; the lock only for the change
    if not out["added"]:
        raise ValueError(" ".join(out["notes"]) or f"Nothing was added to the {side}.")
    return _done(k, _added_message(side, out, out["label"]))


def stack_all(kind: str, side: str) -> str:
    """Stack all: replace the side with every reviewer's measurement of the loaded model, one per database, as
    `load(..., every=True)` does for the loaded entry. *Blocking*. Needs a side loaded from the index."""
    k = _kind(kind)
    _check_side(side)
    with k.lock:
        sd = k.session.sides[side]
        if sd.entry is None:
            raise ValueError(f"Load a {k.session.noun} from the index first: Stack all needs a model to look up.")
        entry, variant = sd.entry, sd.variant
    return _download_into(k, side, entry, variant, True)


def stack_remove(kind: str, side: str, index: int) -> str:
    """Remove member `index` (state.sides[side].stack[i].index) from the side's stack."""
    k = _kind(kind)
    _check_side(side)
    with k.lock:
        removed = k.session.remove_member(side, int(index))
    return _done(k, f"Removed {removed.label}.")


def stack_clear(kind: str, side: str) -> str:
    """Empty the side (Clear stack)."""
    k = _kind(kind)
    _check_side(side)
    with k.lock:
        n = k.session.clear_stack(side)
    return _done(k, f"Cleared the {side}." if n else f"The {side} was already empty.")


# ---------------------------------------------------------------------------------------------- library browser
def browse(kind: str, filters: str) -> str:
    """The library browser's rows, from the index already loaded (nothing is downloaded). `filters` is JSON:
    {"scope": "all"|"owned"|"favourites", "text", "brand", "tips", "nozzle", "rig": ""|"711"|"5128"|…,
     "variants_only", "sort": "model"|"brand"|"reviewer"|"rig"|"variant"|"fav"|"mine", "desc", "limit", "offset"}.
    Returns {"total", "matched", "rows": [...]}; see ENGINE_API.md."""
    k = _kind(kind)
    flt = json.loads(filters) if isinstance(filters, str) else dict(filters)
    with k.lock:
        return _dump(k.session.browse(flt))


def browse_brands(kind: str, scope: str = "all") -> str:
    """JSON list of the brands of the browser's scope ("all", "owned" or "favourites")."""
    k = _kind(kind)
    with k.lock:
        return _dump(k.session.browse_brands(scope or "all"))


def list_toggle_entry(kind: str, entry_key, name: str) -> str:
    """Toggle a Browse row without downloading it or replacing a loaded side."""
    from squigmatch import compare, library
    if name not in LISTS:
        raise ValueError(f"unknown list {name!r}")
    k = _kind(kind)
    key = json.loads(entry_key) if isinstance(entry_key, str) else dict(entry_key)
    with k.lock:
        s = k.session
        pos = int(key["id"]) if "id" in key else None
        if pos is not None and pos < 0:
            item = _saved_item(k, -pos - 1)
            if key.get("label", item.display()) != item.display():
                raise ValueError("The saved list changed. Reopen the library and try again.")
        else:
            if pos is None:
                found = compare.find_entry(s.index, compare.CurveRef(
                    id="x", base_url=key.get("base_url", ""), model=key.get("model", ""), rig=key.get("rig", "")))
                if not found:
                    raise ValueError("That item is not in the loaded index.")
                entry = found[0]
            elif pos >= len(s.index):
                raise ValueError("Search again after rebuilding the index.")
            else:
                entry = s.index[pos]
            variants = entry.get("variants") or [{"name": _ctx["squig"].DEFAULT_VARIANT, "file": ""}]
            variant = int(key.get("variant", 0))
            if not 0 <= variant < len(variants):
                raise ValueError("That variant is unavailable.")
            item = library.item_from_entry(entry, variants[variant])
            if key.get("whole"):
                item = next((i for i in s.library.get(kind, name) if s._entry_key(i) == s._entry_key(item)), item)
        if item.is_local or (item.is_curve and name == library.OWNED):
            raise ValueError("This item cannot be added to that list.")
        present = s.library.toggle(kind, name, item)
        k.saved = [it for _, it in s.saved_items()]
        return _dump({"in_list": present})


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
def _num(v) -> float:
    """A finite number from a JSON value (bool, text, NaN and infinity are refused)."""
    if isinstance(v, bool) or not isinstance(v, (int, float)) or not math.isfinite(v):
        raise ValueError(f"not a number: {v!r}")
    return float(v)


def set_settings(kind: str, settings: str) -> str:
    """Any subset of the settings (see ENGINE_API.md). Numbers are clamped to the PC app's ranges."""
    k = _kind(kind)
    new = json.loads(settings) if isinstance(settings, str) else dict(settings)
    s, sm = k.session, _ctx["sm"]
    with k.lock:
        if "n_bands" in new:
            s.set_bands(_num(new["n_bands"]))      # kept as asked; a device that takes fewer overrides it
        if "device" in new:
            found = _find_device(new["device"])        # a name that isn't there (a device no longer plugged in): keep the current one
            if found is not None:
                s.device = found
                s.clamp_to_device()
        _sync_shelves(k)
        if "use_shelves" in new:
            if _shelves_locked(s):
                k.shelves_saved = bool(new["use_shelves"])   # a device without both shelf types keeps them off; the wish is kept
            else:
                s.use_shelves = bool(new["use_shelves"])
        if "max_out" in new:
            s.max_out = bool(new["max_out"])
        if "layer_prefs" in new:
            s.layer_prefs = bool(new["layer_prefs"])
        if "smoothing" in new:
            s.smoothing = bool(new["smoothing"])
        if "agreement" in new:
            s.agreement = bool(new["agreement"])
        if "rig_comp" in new:
            s.rig_comp = bool(new["rig_comp"])
        if "norm_mode" in new:
            if new["norm_mode"] not in (sm.NORM_AVERAGE, sm.NORM_FREQUENCY):
                raise ValueError(f"unknown level match {new['norm_mode']!r}")
            s.norm_mode = new["norm_mode"]
        if "norm_hz" in new:
            lo, hi = sm.NORM_HZ_RANGE
            s.norm_hz = int(max(lo, min(round(_num(new["norm_hz"])), hi)))
        if "limits" in new:
            for key, value in dict(new["limits"]).items():
                s.set_limit(key, _num(value))
        if "prefs" in new:
            p = s.prefs
            from squigmatch import prefs
            cur = {"tilt": p.tilt_db_oct, "bass": p.bass_db, "treble": p.treble_db, "eargain": p.eargain_db}
            cur.update({key: sm.clamp_pref(key, _num(v)) for key, v in dict(new["prefs"]).items() if key in cur})
            s.prefs = prefs.Preferences(cur["tilt"], cur["bass"], cur["treble"], cur["eargain"])
    return state(kind)


# ---------------------------------------------------------------------------------------------- the connected device
# The Device EQ tab's selected supported, writable device is offered in the Fit device list as "<name> (connected)",
# at the top (same as the desktop's Fit EQ). Kotlin passes the device's hw_identify JSON; None clears it.
CONNECTED_SUFFIX = " (connected)"   # Kotlin's label for the connected entry; the engine's own names never carry it


def _find_device(name):
    """The device entry called `name` (a trailing " (connected)" is ignored), or None. The connected device is a
    plain-named entry at the top of the list, so a saved profile or default that named it finds it while it is there."""
    name = str(name)
    if name.endswith(CONNECTED_SUFFIX):
        name = name[:-len(CONNECTED_SUFFIX)]
    return next((d for d in _ctx["devices"] if d.name == name), None)


def _shelves_locked(s) -> bool:
    c = _ctx["connected"]
    return c is not None and s.device is c["profile"] and not c["shelves_ok"]


def _sync_shelves(k: _Kind) -> None:
    """Keep the shelf switch off while a connected device without both LSC and HSC is selected, and give the
    remembered wish back once another device is."""
    s = k.session
    if _shelves_locked(s):
        if k.shelves_saved is None:
            k.shelves_saved = s.use_shelves
        s.use_shelves = False
    elif k.shelves_saved is not None:
        s.use_shelves = k.shelves_saved
        k.shelves_saved = None


def _json_flag(info_json, name):
    """`name` from the device JSON when it is a true/false there, else None (absent or unreadable)."""
    try:
        d = json.loads(info_json) if isinstance(info_json, (str, bytes)) else dict(info_json)
        v = d.get(name)
        return v if isinstance(v, bool) else None
    except (ValueError, TypeError, AttributeError):
        return None


def set_connected_device(info_json=None) -> str:
    """Offer the device `info_json` (hw_identify's JSON; empty or null clears it) at the top of both kinds' Device
    lists (state "connected" names it; Kotlin labels it "(connected)") and select it. Unsupported, read-only or
    unreadable devices count as none. Clearing removes the entry and, if it was still selected, goes back to the entry
    selected before. Pushing the device that is already offered changes nobody's selection. Returns the entry's name
    or JSON null."""
    if _ctx is None:
        raise RuntimeError("bridge.start(home) must be called first")
    from dataclasses import replace
    info = None
    if info_json and str(info_json).strip() not in ("", "null"):
        try:
            info = _hw_info(info_json)
        except Exception:
            info = None
        if info is not None and not (info.supported and any(sl.writable for sl in info.slots)):
            info = None
        if info is not None and _json_flag(info_json, "connected") is False:
            info = None           # a paired Bluetooth device that is switched off or out of range is not here
    old = _ctx["connected"]
    devices = _ctx["devices"]
    profile = replace(info.profile) if info is not None else None      # its own object: "selected" is told by identity
    new = None if info is None else {"profile": profile, "plain": info.profile.name, "key": info.key,
                                     "shelves_ok": "LSC" in info.types and "HSC" in info.types}
    same = old is not None and new is not None and old["key"] == new["key"]
    if old is not None:
        i = devices.index(old["profile"])
        devices.remove(old["profile"])
    if new is not None:
        devices.insert(i if same else 0, profile)
    _ctx["connected"] = new
    for k in _ctx["kinds"].values():
        with k.lock:
            s = k.session
            if same:
                if s.device is old["profile"]:        # the user's own choice elsewhere is left alone
                    s.device = profile
                    s.clamp_to_device()
                    _sync_shelves(k)
                continue
            if new is None:
                if old is not None and s.device is old["profile"]:     # a user who moved on keeps their choice
                    back = next((d for d in devices if d.name == k.after_connected), None)
                    s.device = back or devices[0]
                    s.clamp_to_device()
                k.after_connected = None
            else:
                if old is None:
                    k.after_connected = s.device.name
                s.device = profile
                s.clamp_to_device()
            _sync_shelves(k)
    return _dump(new["plain"] if new is not None else None)


# ---------------------------------------------------------------------------------------------- target curves
def target_curves(kind: str, force: bool = False) -> str:
    """The target curves (standard targets and reviewers' own), starred ones first, as JSON. *Blocking* the first
    time (it asks the squig.link sites; then cached). [] when offline and nothing is cached."""
    from squigmatch import target_curves as tc
    k = _kind(kind)
    k.message = "Loading target curves…"
    curves = tc.build_index(k.session.kind, bool(force), progress=lambda msg: setattr(k, "message", str(msg)))
    with k.lock:
        k.curve_index = list(curves)
        return _dump(_curve_list(k))


def target_curve_list(kind: str) -> str:
    """The list from the last target_curves() again, ordered by the current stars. Fast: no network."""
    k = _kind(kind)
    with k.lock:
        return _dump(_curve_list(k))


def _curve_list(k: _Kind) -> list:
    from squigmatch import library, target_curves as tc
    s = k.session
    starred = {(tc.curve_key(it.model), it.rig) for it in s.library.get(s.kind, library.FAVOURITES) if it.is_curve}
    rows = []
    for i, c in enumerate(k.curve_index):
        rows.append({"id": i, "label": c.get("label") or tc.curve_label(c), "name": c["name"],
                     "category": c.get("category", ""), "reviewer": c.get("reviewer", ""), "rig": c.get("rig", ""),
                     "starred": (tc.curve_key(c["name"]), c.get("rig", "")) in starred,
                     "sources": len(c.get("sources") or ()) or 1})
    order = {tc.STANDARD: 0, tc.REVIEWER: 1}
    rows.sort(key=lambda r: (not r["starred"], order.get(r["category"], 1)))  # stable: the index order otherwise
    return rows


def load_curve(kind: str, curve_id: int) -> str:
    """Make index curve `curve_id` (from target_curves) the target. *Blocking*. Returns the state."""
    k = _kind(kind)
    with k.lock:
        if not 0 <= int(curve_id) < len(k.curve_index):
            raise ValueError("That target curve is no longer in the list; open the list again.")
        curve = k.curve_index[int(curve_id)]
    return _load_curve(k, None, curve)


def load_curve_ref(kind: str, ref: str) -> str:
    """Make a saved target curve ({"name", "reviewer", "rig", "base_url", "url"}, as in a profile) the target.
    *Blocking*. Uses the cached list when it has the curve, else rebuilds it from what was saved."""
    k = _kind(kind)
    clean = _ctx["sm"].clean_curve_ref(json.loads(ref) if isinstance(ref, str) else ref)
    if clean is None:
        raise ValueError("The saved target curve is damaged.")
    return _load_curve(k, clean)


def _load_curve(k: _Kind, ref=None, curve=None) -> str:
    from squigmatch import target_curves as tc
    if curve is None:
        with k.lock:
            if not k.curve_index:
                k.curve_index = tc.load_cached(k.session.kind, max_age_s=float("inf")) or []
            curve = (tc.find_curve(k.curve_index, ref["name"], ref["rig"] or None, ref["base_url"] or None)
                     or tc.curve_from_saved(ref["name"], ref["reviewer"], ref["rig"], ref["base_url"],
                                            k.session.kind, ref["url"]))
    k.message = f"Downloading target curve {curve['name']}…"
    m = tc.download_curve(curve)   # blocking, no lock held
    with k.lock:
        cleared = k.session.set_target_curve(curve, m)
    k.message = f"Target loaded: {curve['name']}." + ("\nThe previous EQ was for another pair: fit again." if cleared else "")
    return state(k.session.kind)


# ---------------------------------------------------------------------------------------------- compare
# One comparison for the whole app (not per kind): squigmatch/compare.py does the maths, session.CompareSession holds
# the list. Errors are raised (ValueError / FileNotFoundError) with a message for people, like everywhere else.
def _cmp():
    if _ctx is None:
        raise RuntimeError("bridge.start(home) must be called first")
    return _ctx["cmp"], _ctx["cmp_lock"]


def _cmp_state(cap=None) -> str:
    cs, lock = _cmp()
    with lock:
        return _dump(cs.state(None if cap is None else int(cap)))


def cmp_get(cap=None) -> str:
    """The comparison: JSON `{"curves": [...], "norm", "baseline_id", "smoothing_oct", "channel", "count", "cap", ...}`."""
    return _cmp_state(cap)


def cmp_add(kind: str, entry_key, variant: int = 0, cap=None) -> str:
    """Add one variant of an index entry. `entry_key` is JSON `{"id": n}` (a search / browse id; negative = saved item -(n + 1), as in load()) or
    `{"base_url", "model", "rig"}`. *Blocking* (downloads, cached 30 days). Raises ValueError at the cap. Returns cmp_get()."""
    k = _kind(kind)
    key = json.loads(entry_key) if isinstance(entry_key, str) else dict(entry_key)
    saved_id = -int(key["id"]) - 1 if "id" in key and int(key["id"]) < 0 else None
    target_ref = None
    with k.lock:
        index = k.session.index
        if saved_id is not None:                   # a saved item (My IEMs / Favourites), as load() takes it
            item = _saved_item(k, saved_id)
            if item.is_curve:
                target_ref = {"name": item.model, "reviewer": item.reviewer, "rig": item.rig,
                              "base_url": item.base_url,
                              "url": item.base_url + _ctx["urlquote"](item.file) if item.file else ""}
            else:
                entry, _saved_variant = _saved_entry(k, saved_id)
                variant = int(variant)
        elif "id" in key:
            if not 0 <= int(key["id"]) < len(index):
                raise ValueError(f"no {k.session.noun} with id {key['id']} (the index may have been rebuilt; search again)")
            entry, variant = index[int(key["id"])], int(variant)
        else:
            from squigmatch import compare
            found = compare.find_entry(index, compare.CurveRef(id="x", base_url=str(key.get("base_url", "")),
                                                              model=str(key.get("model", "")), rig=str(key.get("rig", ""))))
            if found is None:
                raise ValueError(f"{key.get('model', 'That item')} is not in the loaded index.")
            entry, variant = found[0], int(variant)
    if target_ref is not None:                     # a saved target curve: drawn dashed like any target
        return cmp_add_target(json.dumps(target_ref), kind, cap)
    variant = max(0, min(variant, len(entry["variants"]) - 1))
    k.message = f"Downloading {entry['model']}…"
    m = k.session.download(entry, variant)[0][0]   # blocking, no lock held
    cs, lock = _cmp()
    with lock:
        cs.add_measurement(m, entry, cap)
    k.message = f"Added {m.label}."
    return _cmp_state(cap)


def _target_curve_arg(k, target_id) -> dict:
    """The target-curve index entry for an id from target_curves(kind) or a saved reference (JSON)."""
    from squigmatch import target_curves as tc
    if isinstance(target_id, str) and target_id.strip().startswith("{"):
        ref = _ctx["sm"].clean_curve_ref(json.loads(target_id))
        if ref is None:
            raise ValueError("The target curve reference is damaged.")
        with k.lock:
            if not k.curve_index:
                k.curve_index = tc.load_cached(k.session.kind, max_age_s=float("inf")) or []
            return (tc.find_curve(k.curve_index, ref["name"], ref["rig"] or None, ref["base_url"] or None)
                    or tc.curve_from_saved(ref["name"], ref["reviewer"], ref["rig"], ref["base_url"], k.session.kind, ref["url"]))
    with k.lock:
        if not 0 <= int(target_id) < len(k.curve_index):
            raise ValueError("That target curve is no longer in the list; open the list again.")
        return k.curve_index[int(target_id)]


def cmp_add_target(target_id, kind: str = "iem", cap=None) -> str:
    """Add a target curve: `target_id` is an id from `target_curves(kind)` or JSON `{"name", "reviewer", "rig",
    "base_url", "url"}` (a saved reference). *Blocking*. Returns cmp_get(). Drawn dashed."""
    from squigmatch import target_curves as tc
    k = _kind(kind)
    curve = _target_curve_arg(k, target_id)
    k.message = f"Downloading target curve {curve['name']}…"
    m = tc.download_curve(curve)   # blocking, no lock held
    cs, lock = _cmp()
    with lock:
        cs.add_target(curve, m, cap)
    return _cmp_state(cap)


def cmp_add_local(name: str, text: str, cap=None) -> str:
    """Add the text of a REW / squig style `.txt` / `.csv` file (the same text `load_local` takes). Raises ValueError
    when it is not a frequency response. Local curves cannot be shared and are lost when a saved set is loaded elsewhere."""
    import hashlib
    stem = os.path.splitext(os.path.basename(str(name).strip()))[0] or "Imported file"
    text = str(text).lstrip("﻿")
    tag = f"imported:{stem}:{hashlib.sha1(text.encode('utf-8', 'ignore')).hexdigest()[:12]}"
    m = _ctx["squig"].local_measurement_from_text(text, stem, tag)
    cs, lock = _cmp()
    with lock:
        cs.add_local(m, cap)
    return _cmp_state(cap)


def cmp_set(patch_json, cap=None) -> str:
    """Change settings and/or curves: `{"norm": {"mode": "band"|"hz"|"phon", "hz", "phon"}, "baseline_id": id|null,
    "smoothing_oct": 0|1/24|1/12|1/6|1/3, "channel": "avg"|"L"|"R", "curves": {id: {"colour": "#RRGGBB",
    "offset_db", "hidden", "pinned", "label"}}}`. Any subset; nothing changes if any part is invalid (ValueError)."""
    cs, lock = _cmp()
    patch = json.loads(patch_json) if isinstance(patch_json, str) else dict(patch_json)
    with lock:
        cs.patch(patch)
    return _cmp_state(cap)


def cmp_ref_add_target(target_id, kind: str = "iem", cap=None) -> str:
    """Add a target curve as a REFERENCE (dashed, muted colour, own list, at most 4, not counted toward the curve cap,
    kept by cmp_clear). `target_id` as in cmp_add_target. *Blocking*. Raises ValueError for a rig-conversion or delta
    curve and at the cap. Returns cmp_get()."""
    from squigmatch import target_curves as tc
    k = _kind(kind)
    curve = _target_curve_arg(k, target_id)
    k.message = f"Downloading target curve {curve['name']}\u2026"
    m = tc.download_curve(curve)   # blocking, no lock held
    cs, lock = _cmp()
    with lock:
        cs.add_reference_target(curve, m)
    return _cmp_state(cap)


def cmp_ref_add(kind: str, entry_key, variant: int = 0, cap=None) -> str:
    """Add a measurement explicitly "as reference" (same keys as cmp_add). *Blocking*. Returns cmp_get()."""
    k = _kind(kind)
    key = json.loads(entry_key) if isinstance(entry_key, str) else dict(entry_key)
    with k.lock:
        index = k.session.index
        if "id" in key and int(key["id"]) >= 0:
            if not 0 <= int(key["id"]) < len(index):
                raise ValueError(f"no {k.session.noun} with id {key['id']} (search again)")
            entry, variant = index[int(key["id"])], int(variant)
        elif "id" in key:
            entry, variant = _saved_entry(k, -int(key["id"]) - 1)
        else:
            from squigmatch import compare
            found = compare.find_entry(index, compare.CurveRef(id="x", base_url=str(key.get("base_url", "")),
                                                              model=str(key.get("model", "")), rig=str(key.get("rig", ""))))
            if found is None:
                raise ValueError(f"{key.get('model', 'That item')} is not in the loaded index.")
            entry, variant = found[0], int(variant)
    variant = max(0, min(int(variant), len(entry["variants"]) - 1))
    m = k.session.download(entry, variant)[0][0]
    cs, lock = _cmp()
    with lock:
        cs.add_reference_measurement(m, entry)
    return _cmp_state(cap)


def cmp_ref_remove(ref_id: str, cap=None) -> str:
    cs, lock = _cmp()
    with lock:
        cs.remove_reference(str(ref_id))
    return _cmp_state(cap)


def cmp_ref_set(patch_json, cap=None) -> str:
    """Change references and/or the tilt: `{"references": {id: {"colour", "offset_db", "hidden", "label"}},
    "tilt": {"tilt_db_oct", "bass_db", "treble_db", "ear_db"} (any subset; "reset": true zeroes it)}`. It is cmp_set
    restricted to these keys. ValueError (nothing changes) on anything invalid."""
    cs, lock = _cmp()
    patch = json.loads(patch_json) if isinstance(patch_json, str) else dict(patch_json)
    patch = {k: v for k, v in patch.items() if k in ("references", "tilt", "baseline_id")}
    with lock:
        cs.patch(patch)
    return _cmp_state(cap)


def cmp_remove(curve_id: str, cap=None) -> str:
    cs, lock = _cmp()
    with lock:
        cs.remove(str(curve_id))
    return _cmp_state(cap)


def cmp_clear(keep_pinned: bool = True, cap=None) -> str:
    cs, lock = _cmp()
    with lock:
        cs.clear(bool(keep_pinned))
    return _cmp_state(cap)


def cmp_render(points: int = 256, cap=None) -> str:
    """The graph data: `{"freqs", "series": [{"id", "label", "colour", "dashed", "kind", "db", "hidden", "pinned",
    "rig", "offset_db", "channels_available", "imbalance"}], "y_range", "y_center", "baseline_id", "rig_warning",
    "rig_target", "missing", "truncated"}`; every curve on `points` log-spaced frequencies (20 Hz - 20 kHz)."""
    cs, lock = _cmp()
    with lock:
        return _dump(cs.render(max(2, int(points)), None if cap is None else int(cap)))


def cmp_share() -> str:
    """JSON `{"code": "sm2:...", "squig_link": url | null}`: the code always works in SquigMatch; the link only
    when every measurement is from one squig site."""
    cs, lock = _cmp()
    with lock:
        return _dump(cs.share())


def cmp_import_share(text: str, mode: str = "replace", cap=None) -> str:
    """Open a SquigMatch code or a squig.link `?share=` link. *Blocking* (downloads every curve). `mode` "replace"
    makes it the comparison, "add" adds its curves to the current one. Returns JSON `{"notes": [...], "state": cmp_get()}`;
    curves that could not be found or downloaded are listed in notes. Raises ValueError for text that is neither."""
    if mode not in ("replace", "add"):
        raise ValueError(f"unknown mode {mode!r}")
    cs, lock = _cmp()
    with lock:
        cset, notes = cs.parse_share(text, cap)
    got, failed = cs.fetch_all(cset.all_refs())   # blocking, no lock held
    with lock:
        notes += cs.install(cset, got, failed, None if cap is None else int(cap), mode == "replace")
        return _dump({"notes": notes, "state": cs.state(None if cap is None else int(cap))})


# ---- the rig converter (711 <-> 5128): shared by Match and Compare
_derive_lock = threading.Lock()
_derive_message = ""


def rig_converter_derive_progress() -> str:
    return _dump({"message": _derive_message})


def rig_converter_derive(url_711: str, url_5128: str) -> str:
    """Build a candidate only. Installation still requires rig_converter_import and consent."""
    def report(message):
        global _derive_message
        _derive_message = message

    if not _derive_lock.acquire(blocking=False):
        raise ValueError("A converter is already being built.")
    try:
        report("Reading both databases…")
        a, b = url_711.strip(), url_5128.strip()
        for url in (a, b):
            parts = urllib.parse.urlsplit(url)
            if parts.scheme != "https" or not parts.hostname or parts.username or parts.query or parts.fragment:
                raise ValueError("Enter two public HTTPS database folders.")
        rigs = _ctx["rigs"]
        freqs, db, pairs = rigs.derive_rig_compensation(a, b, progress=report)
        result = dict(source=f"median of {pairs} pairs: {a} vs {b}"[:200], pairs=pairs,
                      freqs=freqs.tolist(), db=db.tolist())
        rigs.validate_compensation(result)
        return _dump(result)
    finally:
        report("")
        _derive_lock.release()


def rig_converter() -> str:
    """JSON `{"installed", "source", "points", "acknowledged", "ack_text"}`."""
    return _dump(_ctx["rigs"].converter_info())


def rig_converter_import(text: str, acknowledged: bool = False) -> str:
    """Install a compensation curve from the TEXT of a JSON file `{"source", "freqs": [Hz], "db": [5128 minus 711]}`.
    `acknowledged` must be true: the screen shows `ack_text` first and the user confirms. ValueError (message for people)
    for a file that is not a plausible converter, or without the acknowledgement. Returns rig_converter()."""
    _ctx["rigs"].install_converter_text(text, acknowledged is True)
    return rig_converter()


def rig_converter_remove() -> str:
    """Delete the installed converter and the remembered acknowledgement. Returns rig_converter()."""
    _ctx["rigs"].remove_converter()
    return rig_converter()


def cmp_csv() -> str:
    """JSON `{"name", "text"}`: the visible curves as the graph shows them, on a 1/48-octave grid (479 rows)."""
    cs, lock = _cmp()
    with lock:
        return _dump({"name": "SquigMatch comparison.csv", "text": cs.csv()})


def cmp_sets_list() -> str:
    cs, lock = _cmp()
    with lock:
        return _dump(cs.sets_list())


def cmp_sets_save(name: str) -> str:
    """Save the current comparison under `name` (the same name replaces it). Returns the list row."""
    cs, lock = _cmp()
    with lock:
        return _dump(cs.sets_save(name))


def cmp_sets_load(set_id: str, cap=None) -> str:
    """Replace the comparison with a saved set. *Blocking* (downloads). Returns like cmp_import_share."""
    cs, lock = _cmp()
    with lock:
        cset = cs.store.load(str(set_id))
        notes = [f"'{c.label or c.name}' was a local file and is not in the saved set." for c in cset.curves if c.kind == "local"]
        cset.curves = [c for c in cset.curves if c.kind != "local"]
        if cset.baseline_id is not None and cset.get_any(cset.baseline_id) is None:
            cset.baseline_id = None
    if cap is not None:
        from squigmatch import compare
        notes += compare.limit_curves(cset, cap)     # before any download
    got, failed = cs.fetch_all(cset.all_refs())
    with lock:
        notes += cs.install(cset, got, failed, None if cap is None else int(cap), True)
        return _dump({"notes": notes, "state": cs.state(None if cap is None else int(cap))})


def cmp_sets_delete(set_id: str) -> str:
    cs, lock = _cmp()
    with lock:
        cs.sets_delete(str(set_id))
        return _dump(cs.sets_list())


_similar_lock = threading.Lock()
_similar_stop = threading.Event()
_SIMILAR_LOG_CAP = 60
_similar_state: dict = {
    "running": False,
    "fraction": 0.0,
    "stage": "",
    "log": [],
    "checked": 0,
    "total": 0,
}


def _similar_snapshot() -> dict:
    with _similar_lock:
        return {
            "running": bool(_similar_state["running"]),
            "fraction": float(_similar_state["fraction"]),
            "stage": str(_similar_state["stage"]),
            "log": list(_similar_state["log"]),
            "checked": int(_similar_state["checked"]),
            "total": int(_similar_state["total"]),
        }


def _similar_log(stage: str, fraction: float | None = None, checked: int | None = None, total: int | None = None) -> None:
    text = str(stage or "").strip()
    with _similar_lock:
        if fraction is not None:
            _similar_state["fraction"] = max(0.0, min(1.0, float(fraction)))
        if checked is not None:
            _similar_state["checked"] = max(0, int(checked))
        if total is not None:
            _similar_state["total"] = max(0, int(total))
        if text:
            _similar_state["stage"] = text
            log = _similar_state["log"]
            if not log or log[-1] != text:
                log.append(text)
                if len(log) > _SIMILAR_LOG_CAP:
                    del log[:-_SIMILAR_LOG_CAP]


def _detect_compare_curve_kind(cs, ref, fallback_kind: str) -> str:
    """Detect whether a Compare curve belongs to 'iem' or 'headphone' from loaded session indices."""
    from squigmatch import compare
    if ref is None or getattr(ref, "kind", "") != "measurement":
        return fallback_kind
    for kname, sess in cs.sessions.items():
        if sess.index and compare.find_entry(sess.index, ref) is not None:
            return kname
    ref_url = (getattr(ref, "base_url", "") or "").rstrip("/").casefold()
    if ref_url:
        for kname, sess in cs.sessions.items():
            if sess.index and any((e.get("base_url") or "").rstrip("/").casefold() == ref_url for e in sess.index):
                return kname
    return fallback_kind


def find_similar_progress() -> str:
    """Live progress snapshot for a running (or just finished) find_similar call."""
    return _dump(_similar_snapshot())


def find_similar_stop() -> str:
    """Request cooperative cancellation of a running find_similar call."""
    _similar_stop.set()
    _similar_log("Stopping…")
    return _dump({"stopped": True})


def find_similar(
    kind: str,
    curve_id,
    n: int = 25,
    range_key: str = "10k",
    rig_policy: str = "same",
    treble_half: bool = True,
    lo_hz=None,
    hi_hz=None,
    fetch_online: bool = True,
) -> str:
    """Rank cached (and optionally bounded online) measurements in `kind`'s index by level-matched RMS closeness.

    `curve_id` may be a Compare curve id string, a non-negative index id or a negative saved id -(saved_id + 1).
    A string that names a curve in Compare is that curve, even when it is all digits; other digit strings are ids.
    Returns JSON `{freqs, base, range_key, lo_hz, hi_hz, rig_policy, treble_half, checked, stopped, fetched_online, note, similar: [...]}`.
    """
    import re
    from squigmatch import similar as sim

    _similar_stop.clear()
    with _similar_lock:
        _similar_state.update({
            "running": True,
            "fraction": 0.0,
            "stage": "Starting…",
            "log": ["Starting similarity search…"],
            "checked": 0,
            "total": 0,
        })

    try:
        k = _kind(kind)
        base_m = None
        base_id = -1

        # A Compare curve id (8 hex characters, so it can be all digits) or an index / saved id (int or digit string)
        cs, lock = _cmp()
        cid = curve_id.strip() if isinstance(curve_id, str) else None
        with lock:
            is_curve = cid is not None and (cs.set.get_any(cid) is not None or not cid.lstrip("-").isdigit())
        if is_curve:
            with lock:
                base_m = cs.loaded.get(cid)
                if base_m is None:
                    raise ValueError(f"Curve {cid!r} is not loaded in Compare.")
                ref = cs.set.get_any(cid)
                detected_kind = _detect_compare_curve_kind(cs, ref, k.session.kind)
                if detected_kind != k.session.kind:
                    k = _kind(detected_kind)
                base_id = cid
        else:
            idx = int(curve_id)
            with k.lock:
                if idx < 0:
                    entry, variant = _saved_entry(k, -idx - 1)
                    base_id = idx
                else:
                    if not 0 <= idx < len(k.session.index):
                        raise ValueError(f"no {k.session.noun} with id {idx} (search again)")
                    entry, variant = k.session.index[idx], 0
                    base_id = idx
            base_m = k.session.download(entry, variant)[0][0]

        with k.lock:
            index_copy = list(k.session.index)

        _similar_log(f"Loaded base: {base_m.model}", 0.02, checked=0, total=len(index_copy))

        def _on_progress(stage: str, frac: float) -> None:
            checked_val = None
            total_val = None
            m_pair = re.search(r"\((\d+)/(\d+)\)", stage)
            if m_pair:
                checked_val = int(m_pair.group(1))
                total_val = int(m_pair.group(2))
            else:
                m_found = re.search(r"\((\d+)\s+(?:found|same-rig entries|entries)\)", stage)
                if m_found:
                    if "entries" in stage:
                        total_val = int(m_found.group(1))
                    else:
                        checked_val = int(m_found.group(1))
            _similar_log(stage, frac, checked=checked_val, total=total_val)

        lo_val = None if lo_hz is None or str(lo_hz).strip() == "" else float(lo_hz)
        hi_val = None if hi_hz is None or str(hi_hz).strip() == "" else float(hi_hz)

        out = sim.find_similar(
            base_curve=base_m,
            index=index_copy,
            n=int(n),
            range_key=str(range_key or "10k"),
            rig_policy=str(rig_policy or "same"),
            treble_half=bool(treble_half),
            base_id=base_id,
            lo_hz=lo_val,
            hi_hz=hi_val,
            progress=_on_progress,
            should_stop=_similar_stop.is_set,
            fetch_online=bool(fetch_online),
        )
        _similar_log(
            "Stopped." if out.get("stopped") else f"Found {len(out.get('similar', []))} similar ({out.get('checked', 0)} checked).",
            1.0 if not out.get("stopped") else None,
            checked=int(out.get("checked", 0)),
        )
        return _dump(out)
    except Exception as exc:
        _similar_log(f"Error: {exc}")
        raise
    finally:
        with _similar_lock:
            _similar_state["running"] = False


def shape_bands(shapes_json, amount: float = 4.0, reverse: bool = False, device_json=None) -> str:
    """Build parametric EQ bands for the given shape IDs (JSON list) with optional device limits."""
    from squigmatch import eq_shapes as es

    shapes = json.loads(shapes_json) if isinstance(shapes_json, str) else list(shapes_json)
    dev = json.loads(device_json) if isinstance(device_json, str) and device_json.strip() not in ("", "null") else (device_json if isinstance(device_json, dict) else None)
    return _dump(es.shape_bands(shapes, amount=float(amount), reverse=bool(reverse), device=dev))


def cmp_stack_to_match(curve_ids_json: str, kind: str, side: str) -> str:
    k = _kind(kind)
    _check_side(side)
    cs, lock = _cmp()
    with lock, k.lock:
        result = cs.stack_to_match(json.loads(curve_ids_json), kind, side)
        return _done(k, f"Stacked {result['added']} measurements.")


def cmp_set_variant(curve_id: str, variant: int, cap=None) -> str:
    from squigmatch import compare
    cs, lock = _cmp()
    with lock:
        ref = cs.set.get_any(curve_id)
        found = cs.indexed(ref) if ref else None
        if not found or not 0 <= variant < len(found[1]["variants"]):
            raise ValueError("That variant is unavailable.")
        kind, entry, old = found
        if old == variant:
            return _cmp_state(cap)
        identity = ref.identity()
    measurement = _kind(kind).session.download(entry, variant)[0][0]
    new = compare.ref_from_measurement(measurement, entry)
    with lock:
        if cs.set.get_any(curve_id) is not ref or ref.identity() != identity:
            raise ValueError("That curve changed during the download.")
        rows = cs.set.curves if cs.set.get(curve_id) else cs.set.references
        if any(c is not ref and c.identity() == new.identity() for c in rows):
            raise ValueError(f"{new.label} is already in the list.")
        ref.variant, ref.file, ref.label = new.variant, new.file, new.label
        cs.loaded[curve_id] = measurement
        return _cmp_state(cap)


def cmp_to_match(curve_id: str, kind: str, side: str) -> str:
    """Put curve `curve_id` on `side` of the `kind` Match session (a target curve only as the target). Returns
    `state(kind)`; ValueError if it cannot go there."""
    k = _kind(kind)
    _check_side(side)
    cs, lock = _cmp()
    with lock, k.lock:
        out = cs.to_match(str(curve_id), kind, side)
    return _done(k, f"{side.title()} loaded." + ("\nThe previous EQ was for another pair: fit again." if out["cleared"] else ""))


# ---------------------------------------------------------------------------------------------- fitting
def fit_edit(kind: str, row: int, field: str, value: str, revision: int) -> str:
    k = _kind(kind)
    with k.lock:
        s = k.session
        try:
            if k.fit_info["running"]:
                raise ValueError("wait until fitting finishes")
            if revision != s.fit_revision:
                raise ValueError("the fit changed, reopen the row")
            if not 0 <= row < len(s.filters):
                raise ValueError("only fitted rows can be edited")
            s.filters[row] = _ctx["dsp"].edit_filter(s.filters[row], field, value)
        except ValueError as exc:
            raise ValueError(f"Edit ignored: {exc}") from None
        s.fit_revision += 1
        s.result = None
        k.message = ""
        return _dump(_state(k))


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
        # "eq" (the EQ so far, on the 256-point grid) and "history" (error after each band) feed the live preview
        k.fit_info = {"running": True, "bands": int(info["bands"]), "total": k.fit_info["total"],
                      "rmse": float(info["rmse"]), "elapsed": float(info["elapsed"]), "stage": str(info["stage"]),
                      "eq": _resample(info["eq_db"]) if info["bands"] else None,
                      "history": [[int(n), float(r)] for n, r in info["history"]]}
    try:
        result = s.run_fit(job, on_progress, k.stop.is_set)
    except BaseException:
        with k.lock:
            k.fit_info = {**k.fit_info, "running": False}
        raise
    with k.lock:
        # Final polishing and removing inaudible bands can change the last reported
        # point. Publish the finished curve and history together for the last poll.
        kept = s.apply_fit(job, result)
        finished = {**k.fit_info, "running": False}
        if kept:
            finished.update(rmse=float(result.rmse_db), elapsed=float(result.seconds),
                            eq=_resample(result.eq_db) if result.filters else None,
                            history=[[int(n), float(r)] for n, r in result.history])
        k.fit_info = finished
        fit_filters = s.all_filters() if kept else []
        fit_label = s.profile_name() if kept else ""
        fit_kind = s.kind
    if not kept:
        msg = "Fit discarded: the source or target changed while it ran. Fit again."
    else:
        msg = s.fit_message(result)
        if fit_filters:
            from squigmatch import eq_history
            dsp = _ctx["dsp"]
            try:
                eq_history.record_eq(
                    fit_label,
                    {
                        "preamp": round(float(dsp.preamp_for(fit_filters)), 2),
                        "bands": [
                            {"type": f.type, "fc": float(f.fc), "gain": float(f.gain),
                             "q": float(f.q), "enabled": True}
                            for f in fit_filters
                        ],
                    },
                    source="match",
                    kind=fit_kind,
                )
            except OSError:
                pass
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
                     "device_connected": _ctx["connected"] is not None and s.device is _ctx["connected"]["profile"],
                     "shelves_wish": s.use_shelves if k.shelves_saved is None else k.shelves_saved,
                     "shelves_locked": _shelves_locked(s),
                     # What the chosen device fixes (greyed out: the value shown is the device's) and the user's own values
                     # (what a profile or default keeps) for every setting it overrides. Bands are capped, not locked.
                     "locked": {**s.locked_limits(), **({"shelves": s.device.name} if _shelves_locked(s) else {})},
                     "wish": {**s.wish_settings(), "use_shelves": s.use_shelves if k.shelves_saved is None else k.shelves_saved},
                     "band_cap": sm.band_cap(s.device),
                     "shape_limits": {**s.device.shape_limits(), "shelves": s.device.shelves and not _shelves_locked(s)},
                     "prefs": {"tilt": s.prefs.tilt_db_oct, "bass": s.prefs.bass_db, "treble": s.prefs.treble_db,
                               "eargain": s.prefs.eargain_db}, "max_bands": sm.MAX_BANDS,
                     "smoothing": s.smoothing, "agreement": s.agreement, "rig_comp": s.rig_comp,
                     "norm_mode": s.norm_mode, "norm_hz": s.norm_hz, "norm_hz_range": list(sm.NORM_HZ_RANGE),
                     "limits": dict(s.limits), "effective_limits": s.effective_limits(),
                     "limit_bounds": {key: list(b) for key, b in sm.limit_bounds(s.device).items()},
                     "limit_defaults": dict(sm.LIMIT_DEFAULTS), "target_curve": s.curve_ref()},
        "devices": [d.name for d in _ctx["devices"]],
        "connected": _ctx["connected"]["plain"] if _ctx["connected"] is not None else None,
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
            "rig": sd.summary.rig if sd.summary else "", "reviewers": len(sd.measurements),
            "stack": s.members(side), "stacked": sd.stacked}


def _resample(arr):
    """One curve on the 256-point grid, rounded, NaN/inf as None (None stays None)."""
    if arr is None:
        return None
    np = _ctx["np"]
    out = np.interp(_ctx["log_freqs"], _ctx["log_grid"], np.asarray(arr, dtype=float))
    return [round(float(v), 3) if math.isfinite(v) else None for v in out]


def _number(v):
    # Keep the original precision until the UI colours and formats the fit statistics.
    return float(v) if v is not None and math.isfinite(v) else None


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
        "fit_revision": s.fit_revision,
        "filters": [{"type": f.type, "fc": round(float(f.fc), 1), "gain": round(float(f.gain), 2),
                     "q": round(float(f.q), 2), "role": "fitted" if i < n_fit else "preference"}
                    for i, f in enumerate(filters)],
        "preamp": round(float(_ctx["dsp"].preamp_for(filters)), 2) if filters else 0.0,
        "error_before": _number(c["error_before"]) if both else None,
        "error_after": _number(c["error_after"]) if both and filters else None,
        "error_full_before": _number(c["error_full_before"]) if both else None,
        "error_full_after": _number(c["error_full_after"]) if both and filters else None,
        "range_hz": [c["range_hz"][0], c["range_hz"][1]],
        "spread": {side: {"lo": _resample(lo), "hi": _resample(hi)} for side, (lo, hi) in s.spread(c).items()},
        "ranges": [{"name": r["name"], "lo": r["lo"], "hi": r["hi"], "src": _number(r.get("src")),
                    "tgt": _number(r.get("tgt")), "needed": _number(r.get("needed")), "err": _number(r.get("err"))}
                   for r in s.range_rows(c)] if both else [],
        "history": [[int(n), float(r)] for n, r in s.result.history] if s.result is not None else [],
        "notes": s.notes(c),
        "warn": c["warn"], "fit_ok": bool(c["fit_ok"]), "converted": c.get("converted", ""),
    }


# ---------------------------------------------------------------------------------------------- manual EQ
def _eq_arg(json_eq, capped: bool = True):
    """A manual EQ from its JSON text (or dict): {"preamp", "bands": [{"type", "fc", "gain", "q", "enabled"}]}."""
    from squigmatch import manual_eq
    return manual_eq.ManualEq.from_dict(json.loads(json_eq) if isinstance(json_eq, str) else dict(json_eq), capped)


# ---------------------------------------------------------------------------------------------- band colours
# The same band-colours.json as the PC app's editor. Every change answers like band_colours_get().
def _band_colours(state: dict) -> str:
    """{"scheme", "names", "stops": {name: [hex]}, "editing": the current colours as a scheme editor starts}."""
    from squigmatch import band_colours as bc
    names = bc.scheme_names(state)
    return _dump({"scheme": state["scheme"], "names": names,
                  "stops": {name: list(bc.stops_for(state, name)) for name in names},
                  "editing": bc.stops_for_editing(state)})


def band_colours_get() -> str:
    from squigmatch import band_colours as bc
    return _band_colours(bc.load_state())


def band_colours_save(name: str, stops_json: str) -> str:
    """Keep 2 to 5 "#RRGGBB" colours under `name` (replacing one of that name) and use them."""
    from squigmatch import band_colours as bc
    stops = json.loads(stops_json)
    return _band_colours(bc.change_state(lambda state: bc.save_scheme(state, name, stops)))


def band_colours_choose(name: str) -> str:
    from squigmatch import band_colours as bc

    def choose(state):
        if name not in bc.scheme_names(state):
            raise ValueError(f"There are no colours called “{name}” any more.")
        state["scheme"] = name
    return _band_colours(bc.change_state(choose))


def band_colours_delete(name: str) -> str:
    """Forget a saved scheme (one already gone is fine); the one in use falls back to the default."""
    from squigmatch import band_colours as bc
    if name in bc.BUILTIN_SCHEMES or name == bc.CUSTOM:
        raise ValueError(f"“{name}” is built in and stays.")
    return _band_colours(bc.change_state(lambda state: bc.delete_scheme(state, name)))


def band_colours_preview(stops_json: str, n: int, light: bool = False) -> str:
    """{"colours"}: the engine's ramp of `n` band colours (lowest frequency first) for these stops."""
    from squigmatch import band_colours as bc
    return _dump({"colours": bc.gradient_colours(json.loads(stops_json), max(0, min(int(n), 100)), bool(light))})


def eq_from_text(text: str) -> str:
    """APO / AutoEq ParametricEQ or Wavelet (GraphicEQ) text -> JSON {"preamp", "bands", "warnings"}. A GraphicEQ
    curve is fitted to bands (takes a few seconds: call it off the UI thread). Never raises on bad lines."""
    from squigmatch import graphic_eq
    eq, warnings = graphic_eq.eq_from_text(text)
    return _dump({**eq.to_dict(), "warnings": warnings})


def eq_fit_stop() -> str:
    """Give up on a GraphicEQ fit that eq_from_text is running (a newer one does the same by itself)."""
    from squigmatch import graphic_eq
    graphic_eq.stop()
    return "{}"


def eq_export(json_eq, fmt: str) -> str:
    """JSON {"name", "text"}. fmt: "apo", "autoeq" or "wavelet" (Wavelet GraphicEQ, no preamp). Every band is
    written: a preset may hold more than the editor's 12."""
    from squigmatch import export
    eq = _eq_arg(json_eq, capped=False)
    if fmt == "apo":
        name, text = "Manual EQ.txt", eq.to_apo_text()
    elif fmt == "autoeq":
        name, text = "Manual EQ.txt", eq.to_autoeq_text()
    elif fmt == "wavelet":
        name, text = "Manual EQ (Wavelet).txt", export.wavelet_from_filters(eq.to_filters())
    else:
        raise ValueError(f"unknown format {fmt!r}")
    return _dump({"name": name, "text": text})


def eq_export_named(json_eq, name: str, fmt: str) -> str:
    """JSON {"name", "text"} like eq_export, but the file is named after `name` the way the PC app names a preset
    export: "<name>.txt" ("apo", "autoeq") or "<name> (Wavelet).txt" ("wavelet"); characters a file name cannot hold
    are dropped."""
    from squigmatch import export
    done = json.loads(eq_export(json_eq, fmt))
    stem = export.safe_filename(str(name or ""))
    done["name"] = f"{stem} (Wavelet).txt" if fmt == "wavelet" else f"{stem}.txt"
    return _dump(done)


def eq_from_fit(kind: str, full: bool = False) -> str:
    """The current session's fitted filters (fit plus preferences) as an EQ JSON {"preamp", "bands", "warnings",
    "filters"}; "filters" is how many the fit has. By default it is a manual EQ for the editor and presets: the 12
    strongest, with a warning when some were left out. `full` keeps every filter, for Equalizer APO, Listen and
    device writes (a device applies its own band limit); the editor and presets_save don't take more than 12."""
    from squigmatch import dsp, manual_eq
    k = _kind(kind)
    with k.lock:
        filters = k.session.all_filters()
    kept = list(filters) if full else manual_eq.strongest_filters(filters)
    preamp = dsp.preamp_for(kept) if kept else 0.0
    if len(kept) > manual_eq.MAX_BANDS:
        out = {"preamp": min(preamp, 0.0),
               "bands": [b for f in kept for b in manual_eq.ManualEq.from_filters([f]).to_dict()["bands"]]}
    else:
        out = manual_eq.ManualEq.from_filters(kept, preamp).to_dict()
    out["warnings"] = ([f"The fit has {len(filters)} filters; the editor kept the {len(kept)} strongest."]
                       if len(kept) < len(filters) else [])
    out["filters"] = len(filters)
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


# ---------------------------------------------------------------------------------------------- EQ history
def _history_entry_json(entry) -> dict:
    return {
        "id": entry.id,
        "label": entry.label,
        "kind": entry.kind,
        "source": entry.source,
        "created": entry.created,
        "band_count": entry.band_count,
        "preamp": float(entry.eq.get("preamp", 0.0)),
        "eq": dict(entry.eq),
    }


def eq_history_list() -> str:
    """JSON array of recent EQ history entries (newest first): id, label, source, created, band_count, preamp, eq."""
    from squigmatch import eq_history
    return _dump([_history_entry_json(e) for e in eq_history.load_history()])


def eq_history_record(label: str, eq_json: str, source: str, kind: str = "") -> str:
    """Record an EQ in recent history and return the saved entry JSON."""
    from squigmatch import eq_history
    entry = eq_history.record_eq(label, _hw_eq_from_any(eq_json), source=source, kind=kind or "")
    return _dump(_history_entry_json(entry))


def eq_history_clear() -> str:
    """Clear all stored EQ history entries and return "[]"."""
    from squigmatch import eq_history
    eq_history.clear_history()
    return "[]"


# ---------------------------------------------------------------------------------------------- device EQ (hw_*)
# Hardware PEQ over USB (squigmatch/hwpeq, docs/device-peq.md). Kotlin owns the USB connection and hands in an
# object with write(int, byte[]), read(int): byte[]? and close(); it opens one per operation and closes it after.
# Every call re-identifies the device from the stored fields in `info_json` (what hw_identify returned), so the
# limits and slots always come from the registry, never from client-supplied JSON.
_hw_logs: dict = {}  # device key -> (sent, received) packet logs, so "Copy device report" outlives one transport
_hw_lock = threading.Lock()


class _KotlinTransport:
    """The hwpeq Transport protocol on a Kotlin/Java transport object (or any object with the same three methods).
    Java reports are [report id] + payload; Python sees (id, payload)."""

    def __init__(self, java, key: str = ""):
        from squigmatch.hwpeq.transport import PacketLog
        self._java = java
        self._log = PacketLog()
        if key:
            with _hw_lock:
                sent, received = _hw_logs.setdefault(key, (self._log.sent, self._log.received))
            self._log.sent, self._log.received = sent, received

    @staticmethod
    def _to_java(payload: bytes):
        try:
            from java import jarray, jbyte  # Chaquopy only
        except ImportError:
            return bytes(payload)
        return jarray(jbyte)([b - 256 if b > 127 else b for b in bytes(payload)])

    @staticmethod
    @contextlib.contextmanager
    def _as_oserror():
        """A Java IOException is neither an OSError nor a DeviceError: make it one the device code expects."""
        from squigmatch.hwpeq.model import DeviceError
        try:
            yield
        except (DeviceError, OSError):
            raise
        except Exception as e:
            raise OSError(str(e) or type(e).__name__) from e

    def write(self, report_id: int, payload: bytes) -> None:
        self._log._log_tx(report_id, payload)
        with self._as_oserror():
            self._java.write(int(report_id), self._to_java(payload))

    def read(self, timeout_ms: int):
        with self._as_oserror():
            data = self._java.read(int(timeout_ms))
        if data is None:
            return None
        raw = bytes(b & 0xFF for b in data)
        if not raw:
            return None
        self._log._log_rx(raw[0], raw[1:])
        return raw[0], raw[1:]

    def reopen(self, timeout_ms: int) -> bool:
        """Open the same device again after it restarted (USB only). False when it isn't back in time."""
        fn = getattr(self._java, "reopen", None)
        return bool(fn(int(timeout_ms))) if fn is not None else False

    def close(self) -> None:
        self._java.close()


def _hw_info_fields(info_json) -> dict:
    d = json.loads(info_json) if isinstance(info_json, str) else dict(info_json)
    if not isinstance(d, dict) or "vid" not in d or "pid" not in d:
        raise ValueError("not a device (bad JSON)")
    return d


def _hw_is_bt(d: dict) -> bool:
    return bool(d.get("bt")) or bool(d.get("address"))


def _hw_info(info_json):
    from squigmatch.hwpeq import registry, service
    from squigmatch.hwpeq.discovery import UsbCandidate
    d = _hw_info_fields(info_json)
    if _hw_is_bt(d):
        # A Bluetooth device (vid 0): identified by name and address, never by the USB registry.
        from squigmatch.hwpeq.bluetooth import identify_bluetooth
        info = identify_bluetooth(str(d.get("product") or ""), str(d.get("address") or ""))
        if info is None:
            raise ValueError("not a supported Bluetooth device")
        return service.resolve_info(None, info) if info.supported else info
    info = registry.identify(UsbCandidate(
        int(d["vid"]), int(d["pid"]), str(d.get("product") or ""), str(d.get("manufacturer") or ""),
        str(d.get("serial") or ""), "android", int(d.get("interface", 0)), int(d.get("usage_page", 0xFF00))))
    return service.resolve_info(None, info) if info.supported else info


def _slots_json(info) -> list[dict]:
    return [{"id": s.id, "name": s.name, "writable": s.writable} for s in info.slots]


def _hw_info_json(info, d: dict) -> dict:
    p = info.profile
    params = info.params or {}
    can_disable = bool(params.get("can_disable",
                                  info.disabled_slot is not None or params.get("switch_cmd") is not None))
    return {
        "key": info.key, "vid": info.vid, "pid": info.pid, "product": info.product,
        "manufacturer": d.get("manufacturer") or "", "serial": d.get("serial") or "",
        "interface": d.get("interface", 0), "usage_page": d.get("usage_page", 0xFF00),
        "family": info.family, "model": info.model, "supported": info.supported, "note": info.note,
        "types": list(info.types), "disabled_slot": info.disabled_slot, "can_disable": can_disable,
        "max_bands": p.max_bands,
        "slots": _slots_json(info),
        "pregain_min": info.pregain_range[0], "pregain_max": info.pregain_range[1],
        "gain_min": p.gain_min, "gain_max": p.gain_max, "q_min": p.q_min, "q_max": p.q_max,
        "fc_min": p.fc_min, "fc_max": p.fc_max,
    }


def _hw_driver(transport, info_json):
    from squigmatch.hwpeq.driver import driver_for
    info = _hw_info(info_json)
    wrapped = transport if getattr(transport, "_is_python_transport", False) else _KotlinTransport(transport, info.key)
    return info, driver_for(info, wrapped)


class _DesktopTransport:
    """Adapts a Python hwpeq Transport (HidapiTransport, BT lease, FakeTransport) for bridge.py's hw_* calls,
    recording the last 20 packets each way in _hw_logs so hw_report works identically on desktop."""
    _is_python_transport = True

    def __init__(self, inner, key: str = ""):
        from squigmatch.hwpeq.transport import PacketLog
        self._inner = inner
        self._log = PacketLog()
        if key:
            with _hw_lock:
                sent, received = _hw_logs.setdefault(key, (self._log.sent, self._log.received))
            self._log.sent, self._log.received = sent, received

    def write(self, report_id: int, payload: bytes) -> None:
        self._log._log_tx(report_id, payload)
        self._inner.write(int(report_id), bytes(payload))

    def read(self, timeout_ms: int):
        res = self._inner.read(int(timeout_ms))
        if res is None:
            return None
        rid, payload = res
        data = bytes(payload)
        self._log._log_rx(rid, data)
        return int(rid), data

    def close(self) -> None:
        self._inner.close()


def _desk_open(path: str, info_json):
    """Opens the desktop transport for `path` (USB HID or pooled Windows Bluetooth). Returned object supports
    write/read/close and logs packets under the device key."""
    from squigmatch.hwpeq import bt_windows
    from squigmatch.hwpeq.discovery import UsbCandidate
    from squigmatch.hwpeq.transport import HidapiTransport
    d = _hw_info_fields(info_json)
    info = _hw_info(d)
    if str(path).startswith(bt_windows.PATH_PREFIX):
        cand = UsbCandidate(
            0, 0, str(d.get("product") or info.model), str(d.get("manufacturer") or ""),
            str(d.get("serial") or ""), str(path), -1, 0, 0,
        )
        raw_t = bt_windows.open_transport(cand)
    else:
        raw_t = HidapiTransport(path)
    return _DesktopTransport(raw_t, info.key)


def _desk_entry_json(cand, info, audio_names, audio_ids) -> dict:
    from squigmatch.hwpeq import discovery
    params = info.params or {}
    is_bt = str(cand.path).startswith("bt:") or bool(params.get("bt"))
    d = {
        "vid": int(cand.vid), "pid": int(cand.pid),
        "product": str(cand.product or info.product or ""),
        "manufacturer": str(cand.manufacturer or ""),
        "serial": str(cand.serial or ""),
        "interface": int(cand.interface), "usage_page": int(cand.usage_page),
    }
    raw_info = _hw_info_json(info, d)
    if is_bt:
        raw_info["bt"] = str(params.get("bt") or "")
        raw_info["address"] = str(params.get("address") or "")
        raw_info["needs_audio"] = bool(params.get("needs_audio", False))
    connected = params.get("connected") if is_bt else True
    return {
        "name": str(cand.path),
        "path": str(cand.path),
        "vid": int(cand.vid),
        "pid": int(cand.pid),
        "product": str(cand.product or info.product or ""),
        "manufacturer": str(cand.manufacturer or ""),
        "serial": str(cand.serial or ""),
        "audio": bool(discovery.looks_like_audio(cand, info, audio_names, audio_ids)) if not is_bt else True,
        "bluetooth": is_bt,
        "connected": None if connected is None else bool(connected),
        "raw": _dump(raw_info),
        "info": raw_info,
    }


def _no_device_scan() -> bool:
    """Set by the tests and the packaged self-test: nothing may look for a device, or even load the code that could."""
    return bool(os.environ.get("SQUIGMATCH_NO_DEVICE_SCAN"))


def hw_desk_list(read_descriptors: bool = True) -> str:
    """Desktop discovery: USB HID + paired Bluetooth devices via discovery.list_all_desktop. Never opens a device
    when read_descriptors is False."""
    if _no_device_scan():
        return "[]"
    from squigmatch.hwpeq import discovery
    found = discovery.list_all_desktop(read_descriptors=bool(read_descriptors))
    audio_names = discovery.audio_output_names()
    audio_ids = discovery.audio_usb_ids()
    return _dump([_desk_entry_json(c, info, audio_names, audio_ids) for c, info in found])


def hw_desk_presence() -> str:
    """Quiet desktop discovery: enumeration and fresh Bluetooth connection status only. Never opens any HID device."""
    if _no_device_scan():
        return "[]"
    from squigmatch.hwpeq import discovery
    found = discovery.list_presence_desktop()
    audio_names = discovery.audio_output_names()
    audio_ids = discovery.audio_usb_ids()
    return _dump([_desk_entry_json(c, info, audio_names, audio_ids) for c, info in found])


def _with_desk_transport(path: str, info_json, fn):
    """Acquires service.device_lock(info.key) BEFORE opening the desktop transport, runs fn(transport), and closes."""
    from squigmatch.hwpeq import service
    key = _hw_info(info_json).key
    with service.device_lock(key):
        t = _desk_open(path, info_json)
        try:
            return fn(t)
        finally:
            try:
                t.close()
            except Exception:  # noqa: BLE001 - closing must not turn a finished write into a failure
                pass


def hw_desk_read(path: str, info_json) -> str:
    return _with_desk_transport(path, info_json, lambda t: hw_read(t, info_json))


def hw_desk_read_all(path: str, info_json) -> str:
    return _with_desk_transport(path, info_json, lambda t: hw_read_all(t, info_json))


def hw_desk_read_slot(path: str, info_json, slot_id: int) -> str:
    return _with_desk_transport(path, info_json, lambda t: hw_read_slot(t, info_json, slot_id))


def hw_desk_write(path: str, info_json, eq_json, slot: int, label: str = "", name: str = "", name_kind: str = "") -> str:
    extra = (name, name_kind) if name else ()
    return _with_desk_transport(path, info_json, lambda t: hw_write(t, info_json, eq_json, slot, label, *extra))


def hw_desk_select(path: str, info_json, slot: int) -> str:
    return _with_desk_transport(path, info_json, lambda t: hw_select(t, info_json, slot))


def hw_desk_enable(path: str, info_json, on: bool) -> str:
    return _with_desk_transport(path, info_json, lambda t: hw_enable(t, info_json, on))


def hw_desk_restore(path: str, info_json, then_slot=None, backup_path=None) -> str:
    return _with_desk_transport(path, info_json, lambda t: hw_restore(t, info_json, then_slot, backup_path))


def hw_desk_dac(path: str, info_json) -> str:
    return _with_desk_transport(path, info_json, lambda t: hw_dac(t, info_json))


def hw_desk_set_dac(path: str, info_json, name: str, value_json: str) -> str:
    return _with_desk_transport(path, info_json, lambda t: hw_set_dac(t, info_json, name, value_json))


def _read_raw_descriptor(path: str) -> bytes | None:
    """Best-effort raw HID report descriptor bytes for probe.dump (never parsed dicts)."""
    try:
        import hid
        dev = hid.device()
        try:
            dev.open_path(path if isinstance(path, bytes) else str(path).encode())
            raw = dev.get_report_descriptor()
            return bytes(raw) if raw else None
        finally:
            try:
                dev.close()
            except OSError:
                pass
    except Exception:  # noqa: BLE001
        return None


def hw_desk_probe(path: str, info_json) -> str:
    """Read-only support dump for a desktop USB HID or Bluetooth device."""
    from squigmatch.hwpeq import bt_windows, probe, service
    d = _hw_info_fields(info_json)
    key = _hw_info(d).key
    with service.device_lock(key):
        desc = None if str(path).startswith(bt_windows.PATH_PREFIX) else _read_raw_descriptor(path)
        t = _desk_open(path, info_json)
        try:
            cand = {k: d.get(k) for k in ("vid", "pid", "product", "manufacturer", "serial", "interface", "usage_page")
                    if d.get(k) is not None}
            out = probe.dump(cand, desc, t)
            return _dump({"text": out["text"], "suggestion": out["suggestion"]})
        finally:
            t.close()


def hw_identify(vid: int, pid: int, product: str, manufacturer: str, serial: str) -> str:
    """JSON device description for one attached USB device; never raises for unknown devices ("supported": false
    with a "note" saying why). Pass the whole JSON back as `info_json` to every other hw_* call."""
    d = {"vid": int(vid), "pid": int(pid), "product": product or "", "manufacturer": manufacturer or "",
         "serial": serial or ""}
    return _dump(_hw_info_json(_hw_info(d), d))


def hw_identify_bt(name: str, address: str) -> str:
    """JSON device description for one bonded Bluetooth device, or JSON `null` when it isn't a FiiO device. Like
    hw_identify's JSON plus "bt" ("ble" or "spp": which transport Kotlin must open), "address" and "needs_audio"
    (the device only answers EQ commands while audio plays: Kotlin streams silence during the operation). An
    unsupported FiiO device (no control channel) comes back with "supported": false and a "note"."""
    from squigmatch.hwpeq import service
    from squigmatch.hwpeq.bluetooth import identify_bluetooth
    info = identify_bluetooth(name or "", address or "")
    if info is None:
        return _dump(None)
    if info.supported:
        info = service.resolve_info(None, info)
    out = _hw_info_json(info, {})
    params = info.params or {}
    out["bt"] = str(params.get("bt") or "")
    out["address"] = str(params.get("address") or address or "")
    out["needs_audio"] = bool(params.get("needs_audio", False))
    out["ble_write_uuid"] = str(params.get("ble_write_uuid") or "")
    return _dump(out)


def hw_catalogue_status() -> str:
    """JSON `{"version", "source", "devices", "checked", "error", "skipped"}` of the signed device list: version 0
    and source "built-in" until one was downloaded; `devices` counts its valid entries, `checked` is the ISO time
    of the last completed download check (or null), `error` is plain words (or null), `skipped` the invalid entries'
    reasons. Never raises."""
    from squigmatch.hwpeq import catalogue
    return _dump(catalogue.status())


def hw_catalogue_refresh(force: bool) -> str:
    """Download, verify and cache a newer signed device list (without `force`, at most once a day), then return
    hw_catalogue_status's JSON. Blocks on the network (up to ~30 s): call it off the main thread. Never raises;
    a failure is in "error". Devices are identified from the new list on the next hw_identify."""
    from squigmatch.hwpeq import catalogue
    return _dump(catalogue.refresh(bool(force)))


def _hw_eq_json(eq) -> dict:
    """A device EQ as lossless EqDocument JSON ({"preamp", "bands", "warnings"}), plus warnings for what the
    editor can't show."""
    from squigmatch import manual_eq
    editable = [b for b in eq.bands if b.type in manual_eq.BAND_TYPES]
    warnings = []
    if len(editable) < len(eq.bands):
        warnings.append(f"{len(eq.bands) - len(editable)} low-pass, high-pass, band-pass or all-pass band(s) are "
                        "on the device but can't be shown in the editor.")
    if len(editable) > manual_eq.MAX_BANDS:
        warnings.append(f"The editor shows the {manual_eq.MAX_BANDS} strongest of {len(editable)} bands.")
    if eq.pregain > 0:
        warnings.append(f"The device's pre-gain is +{eq.pregain:g} dB; the editor only cuts, so it shows 0 dB.")
    return {
        "preamp": float(eq.pregain),
        "bands": [
            {"type": str(b.type), "fc": float(b.fc), "gain": float(b.gain), "q": float(b.q),
             "enabled": bool(b.enabled)}
            for b in eq.bands
        ],
        "warnings": warnings,
    }


CURVE_POINTS = 256  # points of every curve sent to Kotlin (the engine's 500-point grid, thinned evenly)


def _hw_freqs() -> list:
    from squigmatch import dsp
    return [round(float(dsp.FREQ_GRID[i]), 2) for i in _hw_grid_index()]


def _hw_grid_index() -> list:
    from squigmatch import dsp
    n = len(dsp.FREQ_GRID)
    return sorted({round(i * (n - 1) / (CURVE_POINTS - 1)) for i in range(CURVE_POINTS)})


def _thin(values) -> list:
    return [round(float(values[i]), 3) for i in _hw_grid_index()]


def _hw_curve_db(eq) -> list:
    """The response (dB, without pre-gain) of a device EQ's enabled bands on the shared curve grid ("freqs")."""
    from squigmatch import dsp
    from squigmatch.hwpeq import service
    return _thin(dsp.cascade_db(service._hw_filters(eq)))


def _read_state_json(r: dict, info) -> dict:
    resolved = r.get("info", info)
    eq = r["eq"]
    return {
        "slot": r["slot"],
        "eq": _hw_eq_json(eq),
        "pregain": eq.pregain,
        "freqs": _hw_freqs(),
        "curve_db": _hw_curve_db(eq),
        "dac": r.get("dac", {}),
        "slots": _slots_json(resolved),
        "disabled_slot": resolved.disabled_slot,
    }


def hw_read(transport, info_json) -> str:
    """JSON {"slot", "eq", "pregain", "freqs", "curve_db", "dac", "slots"}: the active slot id (null if unknown),
    its EQ as lossless EqDocument JSON (with editor "warnings"), the device's own pre-gain in dB, the device's curve
    (dB at "freqs"), DAC settings, and resolved slots. Skips read_eq() when slot == disabled_slot."""
    from squigmatch.hwpeq import service
    info, driver = _hw_driver(transport, info_json)
    with service.device_lock(info.key):
        r = service.read_active_slot(driver, info)
    resolved = r.get("info", info)
    service.remember_slots(resolved, r["eqs"], "read")
    return _dump(_read_state_json(r, resolved))


def hw_read_all(transport, info_json) -> str:
    """hw_read for every slot: each slot is selected in turn and read, then the slot that was playing is selected
    again (service.read_all_slots). Every slot read is remembered; slots this unit refuses (the SnowSky Melody's
    model lists USER1-10, a unit may have 3) are remembered as missing. JSON is hw_read's for the playing slot plus
    "read" (how many slots were read) and "missing" (slot ids to hide)."""
    from squigmatch.hwpeq import service
    info, driver = _hw_driver(transport, info_json)
    with service.device_lock(info.key):
        r = service.read_all_slots(driver, info, known=set(service.known_slots(info)))
    resolved = r.get("info", info)
    service.remember_slots(resolved, r["eqs"], "read", missing=r["missing"])
    return _dump({
        **_read_state_json(r, resolved),
        "read": len(r["eqs"]),
        "missing": sorted(r["missing"]),
    })


def hw_read_slot(transport, info_json, slot_id: int) -> str:
    """Lazily read a single slot via service.read_slot_eq and restore the playing slot.
    JSON is active-slot state plus "slot_id", "slot_eq" (or null if missing), "read", and "missing"."""
    from squigmatch.hwpeq import service
    info, driver = _hw_driver(transport, info_json)
    slot_id = int(slot_id)
    alt_ids = {s.id for s in (info.params.get("alt_user_slots") or ())}
    if info.slot(slot_id) is None and slot_id not in alt_ids:
        raise ValueError(f"{info.model} has no slot {slot_id}.")
    use_alt = info.slot(slot_id) is None and slot_id in alt_ids
    work_info = service.trial_bank_info(info) if use_alt else info
    if use_alt:
        driver.info = work_info
    try:
        r = service.read_slot_eq(driver, work_info, slot_id)
    except BaseException:
        if use_alt:
            driver.info = info
        raise
    if use_alt and slot_id in r["missing"]:
        driver.info = info
        resolved = info
        if r["slot"] == info.disabled_slot:     # an older unit with EQ off: its "off" isn't the newer bank's
            r["eq"] = service.HwEq((), 0.0)
    elif use_alt:
        resolved = service.resolve_info(driver, info, active=slot_id)
    else:
        resolved = r.get("info", info)
    missing = None
    if r["missing"]:
        missing = service.missing_slots(resolved) | set(r["missing"])
    service.remember_slots(resolved, r["eqs"], "read", missing=missing)
    all_missing = sorted(missing if missing is not None else service.missing_slots(resolved))
    slot_eq = r["eqs"].get(slot_id)
    return _dump({
        **_read_state_json({**r, "info": resolved}, resolved),
        "slot_id": slot_id,
        "slot_eq": _hw_eq_json(slot_eq) if slot_eq is not None else None,
        "read": len(r["eqs"]),
        "missing": all_missing,
    })


def _hw_eq_from_any(eq_json):
    """A device EQ from either the editor's JSON ({"preamp", "bands"}) or the service's ({"pregain", "bands"})."""
    from squigmatch.hwpeq.model import HwBand, HwEq
    d = json.loads(eq_json) if isinstance(eq_json, str) else dict(eq_json)
    if not isinstance(d, dict):
        raise ValueError("EQ must be a JSON object")
    raw_bands = d.get("bands", [])
    if not isinstance(raw_bands, list):
        raise ValueError("EQ 'bands' must be a list")
    try:
        bands = tuple(
            HwBand(
                str(b.get("type", "PK")),
                float(b.get("fc", 1000.0)),
                float(b.get("gain", 0.0)),
                float(b.get("q", 1.0)),
                bool(b.get("enabled", True)),
            )
            for b in raw_bands
        )
        pregain = float(d["pregain"] if "pregain" in d else d.get("preamp", 0.0))
    except (TypeError, ValueError, AttributeError) as e:
        raise ValueError(f"invalid EQ band or pregain ({e})") from None
    return HwEq(bands, pregain)


def hw_remember(info_json, slot: int, eq_json, source: str) -> str:
    """Note what `slot` holds (source "read" | "written" | "restored"); hw_read, hw_write and hw_restore already do
    this themselves. `eq_json` is an editor EQ or a device EQ ({"pregain", "bands"}). Returns "{}". Needs no
    transport."""
    from squigmatch.hwpeq import service
    info = _hw_info(info_json)
    if source not in ("read", "written", "restored"):
        raise ValueError(f"unknown source {source!r}")
    service.remember_slot(info, int(slot), _hw_eq_from_any(eq_json), source)
    return "{}"


def hw_known(info_json) -> str:
    """JSON {"freqs", "slots": [{"slot", "eq", "pregain", "saved", "source", "curve_db"}], "missing": [ids]}: what
    each slot of this device last held (FiiO devices only report the active slot), and the slots hw_read_all found
    this unit doesn't have. `saved` is ISO-8601 local time. Needs no transport; slots never seen are left out."""
    from squigmatch.hwpeq import service
    info = _hw_info(info_json)
    slots = []
    for slot, (eq, saved, source) in sorted(service.known_slots(info).items()):
        slots.append({"slot": slot, "eq": _hw_eq_json(eq), "pregain": eq.pregain, "saved": saved, "source": source,
                      "curve_db": _hw_curve_db(eq)})
    return _dump({"freqs": _hw_freqs(), "slots": slots, "missing": sorted(service.missing_slots(info))})


def hw_audio(info_json) -> str:
    """"true" or "false": does this look like a DAC, dongle or headphone amp (as opposed to a mouse or keyboard
    receiver)? Android has no sound-device list, so only the registry and the product-name rules decide; Kotlin adds
    its own USB audio-class check. Needs no transport."""
    from squigmatch.hwpeq import discovery
    d = _hw_info_fields(info_json)
    info = _hw_info(d)
    cand = discovery.UsbCandidate(int(d["vid"]), int(d["pid"]), str(d.get("product") or ""),
                                  str(d.get("manufacturer") or ""), str(d.get("serial") or ""), "android",
                                  int(d.get("interface", 0)), int(d.get("usage_page", 0xFF00)))
    return _dump(bool(discovery.looks_like_audio(cand, info, output_names=())))


def hw_plan(eq_json, info_json, label: str | None = None) -> str:
    """The fit preview (service.plan_fit; takes a few seconds when the EQ has to be re-fitted). JSON {"eq", "warnings",
    "method", "reasons", "rms_db", "max_db", "max_at_hz", "exact", "freqs", "original_db", "device_db"}: "eq" is
    what the device would store (same shape as hw_fit's), the curves are dB at "freqs" (about 256 points).
    Raises only for a device that isn't supported. Needs no transport."""
    from squigmatch.hwpeq import service
    info = _hw_info(info_json)
    plan = service.plan_fit(_hw_eq_from_any(eq_json), info)
    extra = {}
    if label is not None:
        limit, kind, advice = service.hardware_slot_name_rule(info)
        extra["naming"] = {"limit": limit, "kind": kind, "advice": advice,
                           "suggestion": service.suggest_slot_name(label, info)}
    return _dump({**extra, "eq": _hw_eq_json(plan.device), "warnings": [], "method": plan.method,
                  "reasons": list(plan.reasons), "rms_db": round(plan.rms_db, 3), "max_db": round(plan.max_db, 3),
                  "max_at_hz": round(plan.max_at_hz, 1), "exact": bool(plan.exact), "freqs": _hw_freqs(),
                  "original_db": _thin(plan.original_db), "device_db": _thin(plan.device_db)})


def hw_fit(eq_json, info_json) -> str:
    """JSON {"eq", "warnings"}: what the device would store for this EQ (strongest bands kept, values
    clamped and rounded, pre-gain without clipping). Raises with the reason when it can't be stored (a filter type
    the device lacks). Needs no transport."""
    from squigmatch.hwpeq import service
    fitted, warnings = service.fit_for_device(_hw_eq_from_any(eq_json), _hw_info(info_json))
    return _dump({"eq": _hw_eq_json(fitted), "warnings": warnings})


def _name_after_write(driver, info, slot, name, kind, out, state):
    """Optional part of a confirmed write, under the same lock. Never lose the EQ result or backup."""
    if not name:
        return
    if not out["verified"] or not state.get("state_available") or state.get("slot") != slot:
        out["name_result"] = "Slot name unchanged because the EQ or active slot could not be confirmed."
        return
    try:
        from squigmatch.hwpeq import service
        resolved = state.get("info", info)
        target = resolved.slot(slot)
        if (resolved.key != info.key or not target or not target.writable
                or service.hardware_slot_name_rule(resolved)[1] != kind
                or service.sanitize_slot_name(name, resolved) != name):
            out["name_result"] = "Slot name unchanged because the device or naming rules changed."
            return
        if kind == "local":
            service.save_slot_name(resolved.key, slot, name)
            out["name_result"] = "Named in SquigMatch only: " + name
        else:
            stored, pushed = service.write_slot_name(driver, resolved, slot, name)
            out["name_result"] = ("Named on the device: " if pushed else "Named in SquigMatch only: ") + stored
    except Exception:
        out["name_result"] = "EQ verified. The slot name could not be confirmed. Check it before retrying."


def hw_write(transport, info_json, eq_json, slot: int, label: str = "", name: str = "", name_kind: str = "") -> str:
    """Fit, back up the slot, write, read back and compare, then read post-op state. JSON includes {"backup",
    "verified", "diffs", "warnings", "slot", "eq", "pregain", "freqs", "curve_db", "dac", "slots"}.
    Raises (nothing written) when the EQ can't be fitted or the slot isn't writable."""
    from dataclasses import replace
    from squigmatch import eq_history
    from squigmatch.hwpeq import service
    from squigmatch.hwpeq.model import DeviceUnsupported
    info, driver = _hw_driver(transport, info_json)
    slot = int(slot)
    alt = info.params.get("alt_user_slots") or ()
    alt_ids = {s.id for s in alt}
    target = info.slot(slot)
    if target is None and slot not in alt_ids:
        raise DeviceUnsupported(f"Slot {slot} can't be written on {info.model}.")
    if target is not None and not target.writable:
        raise DeviceUnsupported(f"Slot {slot} can't be written on {info.model}.")
    if name:
        if (_hw_info_fields(info_json).get("key") != info.key or name_kind != service.hardware_slot_name_rule(info)[1]
                or not isinstance(name, str) or not name.isprintable()
                or service.sanitize_slot_name(name, info) != name):
            raise ValueError("Check the device and the slot name in a new preview. Nothing was written.")
    parsed_eq = _hw_eq_from_any(eq_json)
    if target is None:
        cand_info = service.trial_bank_info(info)
        cand_target = cand_info.slot(slot)
        if cand_target is None or not cand_target.writable:
            raise DeviceUnsupported(f"Slot {slot} can't be written on {info.model}.")
        fitted, warnings = service.fit_for_device(parsed_eq, cand_info)
        with service.device_lock(info.key):
            driver.info = cand_info
            try:
                out = service.write_with_backup(driver, cand_info, fitted, slot)
            except BaseException:
                driver.info = info
                raise
            info = service.resolve_info(driver, info, active=slot)
            target = info.slot(slot) or cand_target
            state = service.state_after_write(driver, info, slot, out["read_back"])
            _name_after_write(driver, info, slot, name, name_kind, out, state)
    else:
        fitted, warnings = service.fit_for_device(parsed_eq, info)
        with service.device_lock(info.key):
            out = service.write_with_backup(driver, info, fitted, slot)
            state = service.state_after_write(driver, info, slot, out["read_back"])
            _name_after_write(driver, info, slot, name, name_kind, out, state)
    resolved = state.get("info", info)
    if out["verified"]:
        slot_name = service.slot_names_of(resolved.key).get(slot) or target.name
        base = str(label or "").split(" → ", 1)[0].strip()
        if base != "Reset to flat":
            hist_label = f"{base} → {resolved.model} ({slot_name})" if base else f"{resolved.model} ({slot_name})"
            try:
                eq_history.record_eq(hist_label, fitted, source="device_write")
            except OSError:
                pass
    del out["read_back"]
    return _dump({**out, **_read_state_json(state, resolved), **_state_flags(state), "warnings": warnings})


def _state_flags(state: dict) -> dict:
    return {k: state[k] for k in ("state_available", "state_error") if k in state}


def hw_select(transport, info_json, slot: int) -> str:
    """Make `slot` the active one and return post-op active-slot state (slot, eq, pregain, freqs, curve_db, dac, slots)."""
    from squigmatch.hwpeq import service
    from squigmatch.hwpeq.model import DeviceUnsupported
    info, driver = _hw_driver(transport, info_json)
    slot = int(slot)
    alt_ids = {s.id for s in (info.params.get("alt_user_slots") or ())}
    if info.slot(slot) is None and slot not in alt_ids:
        raise ValueError(f"{info.model} has no slot {slot}.")
    use_alt = info.slot(slot) is None and slot in alt_ids
    work_info = service.trial_bank_info(info) if use_alt else info
    with service.device_lock(info.key):
        active = driver.read_slot() if use_alt else None
        if use_alt:
            driver.info = work_info
        try:
            driver.select_slot(slot)
            got = driver.read_slot()
            if got is not None and got != slot:
                raise DeviceUnsupported(f"Slot {slot} isn't available on {info.model}.")
        except BaseException as e:
            if use_alt:                     # an older unit without the newer slots: back to what was playing
                driver.info = info
                service._put_back(driver, info, active, slot, e)
            raise
        if use_alt:
            info = service.resolve_info(driver, info, active=slot)
        r = service.read_active_slot(driver, info)
    resolved = r.get("info", info)
    service.remember_slots(resolved, r["eqs"], "read")
    return _dump(_read_state_json(r, resolved))


def hw_enable(transport, info_json, on: bool) -> str:
    """Turn the device's EQ on or off and return {"enabled", "slot", "eq", "pregain", "freqs", "curve_db", "dac", "slots"}."""
    from squigmatch.hwpeq import service
    info, driver = _hw_driver(transport, info_json)
    with service.device_lock(info.key):
        service.set_enabled(driver, info, bool(on))
        r = service.read_active_slot(driver, info)
    resolved = r.get("info", info)
    service.remember_slots(resolved, r["eqs"], "read")
    return _dump({"enabled": bool(on), **_read_state_json(r, resolved)})


def hw_restore(transport, info_json, then_slot=None, backup_path=None) -> str:
    """Write a backup of this device back (verified) and read post-op state: `backup_path` (from hw_write,
    hw_restore or hw_backups; must be in this device's own backup folder), or without one the newest backup taken
    before a write. What the slot holds is backed up first ("replaced_backup"). JSON {"restored", "slot",
    "restored_slot", "verified", "diffs", "replaced_backup", "warnings", "state_available", "active", "eq",
    "pregain", "freqs", "curve_db", "dac", "slots"}: "slot" is the slot the backup went into, "active" the active
    slot read back at the end. `then_slot` (optional) is made active afterwards, as the desktop's undo of a write
    does ("EQ off" for devices that have it as a slot). If the state can't be read after the restore,
    "state_available" is false. Raises when there is no backup, or (code "restore_incomplete") when the write
    failed part way."""
    from squigmatch.hwpeq import service
    info, driver = _hw_driver(transport, info_json)
    with service.device_lock(info.key):
        if backup_path:
            res = service.restore_backup_file(driver, info, backup_path)
        else:
            res = service.restore_last_backup(driver, info)
        restored_slot = res["slot"]
        read_back = res.pop("read_back")
        info = service.resolve_info(driver, info, active=restored_slot)
        current = restored_slot
        if then_slot is not None and int(then_slot) != restored_slot:
            then_slot = int(then_slot)
            alt_ids = {s.id for s in (info.params.get("alt_user_slots") or ())}
            try:
                if then_slot == info.disabled_slot:
                    service.set_enabled(driver, info, False)
                    current = then_slot
                elif info.slot(then_slot) is not None or then_slot in alt_ids:
                    driver.select_slot(then_slot)
                    current = then_slot
                else:
                    driver.put_back(then_slot)    # a factory preset (BTR17 over Bluetooth)
                    current = then_slot
            except Exception as e:  # noqa: BLE001 - the restore itself is done
                current = None
                res["warnings"].append(f"The backup was restored, but the previous slot couldn't be selected "
                                       f"again: {e}")
        state = service.state_after_write(driver, info, current, read_back)
    resolved = state.get("info", info)
    extra_eqs = {sid: eq for sid, eq in state["eqs"].items() if sid != restored_slot}
    if extra_eqs:
        service.remember_slots(resolved, extra_eqs, "read")
    state_json = _read_state_json(state, resolved)
    return _dump({
        **state_json,
        **res,
        **_state_flags(state),
        "restored_slot": restored_slot,
        "active": state_json["slot"],
    })


def hw_backups(info_json) -> str:
    """JSON {"backups": [...]}, this device's backups, newest first. Each: {"path", "slot", "slot_name", "saved",
    "kind" ("write": taken before a write; "restore": what a restore replaced), "bands" (count of enabled bands),
    "pregain", "summary", "eq", "curve_db"}, plus "freqs". Needs no transport."""
    from squigmatch.hwpeq import service
    info = service.resolve_info(None, _hw_info(info_json))
    names = service.slot_names_of(info.key)
    out = []
    for b in service.list_backups(info):
        eq, slot = b["eq"], b["slot"]
        known = info.slot(slot)
        on = [x for x in eq.bands if x.enabled]
        strongest = sorted(on, key=lambda x: -abs(x.gain))[:3]
        summary = f"{len(on)} band{'' if len(on) == 1 else 's'}, preamp {eq.pregain:g} dB"
        if strongest:
            summary += ": " + ", ".join(f"{x.fc:g} Hz {x.gain:+g}" for x in sorted(strongest, key=lambda x: x.fc))
        out.append({"path": b["path"], "slot": slot,
                    "slot_name": names.get(slot) or (known.name if known else f"Slot {slot}"),
                    "saved": b["saved"], "kind": b["kind"], "bands": len(on), "pregain": eq.pregain,
                    "summary": summary, "eq": _hw_eq_json(eq), "curve_db": _hw_curve_db(eq)})
    return _dump({"freqs": _hw_freqs(), "backups": out})


def hw_dac(transport, info_json) -> str:
    """JSON object of the device's DAC settings (name -> value); {} when it has none."""
    from squigmatch.hwpeq import service
    info, driver = _hw_driver(transport, info_json)
    with service.device_lock(info.key):
        return _dump(driver.dac_settings())


def hw_set_dac(transport, info_json, name: str, value_json: str) -> str:
    """Change one DAC setting (`value_json` is a JSON value) and return the settings as hw_dac does."""
    from squigmatch.hwpeq import service
    info, driver = _hw_driver(transport, info_json)
    with service.device_lock(info.key):
        driver.set_dac_setting(name, json.loads(value_json))
        return _dump(driver.dac_settings())


def hw_dac_labels() -> str:
    """JSON {setting: {"label", "options": [{"value", "label"}]}} for the DAC settings hw_dac can return, as the
    desktop shows them (a setting not listed is shown under its own name with its value as the only choice)."""
    from squigmatch.hwpeq import service
    return _dump({name: {"label": label,
                         "options": [{"value": v, "label": text} for v, text in service.DAC_OPTIONS.get(name, [])]}
                  for name, label in service.DAC_LABELS.items()})


def hw_names(info_json) -> str:
    """JSON {slot id: name} of the names the user gave this device's slots (kept on this phone only, in the same
    file and format as the desktop's, hwpeq.service.load_slot_names). Needs no transport."""
    from squigmatch.hwpeq import service
    info = _hw_info(info_json)
    return _dump({str(k): v for k, v in service.slot_names_of(info.key).items()})


def hw_rename(info_json, slot: int, name: str) -> str:
    """Name a slot (trimmed, cut at service.SLOT_NAME_MAX characters; empty = back to the device's own name). JSON
    is hw_names'. Raises for a slot the device doesn't have. Needs no transport."""
    from squigmatch.hwpeq import service
    info = service.resolve_info(None, _hw_info(info_json))
    if info.slot(int(slot)) is None:
        raise ValueError(f"{info.model} has no slot {slot}.")
    service.save_slot_name(info.key, int(slot), name or "")
    return hw_names(info_json)


def hw_push_slot_name(transport, info_json, slot: int, name: str) -> str:
    """Push a custom slot name to hardware when supported (FiiO BT/USB, Qudelix) and persist locally.
    Returns JSON {"name", "pushed", "names": {slot_id: name}}."""
    from squigmatch.hwpeq import service
    info, driver = _hw_driver(transport, info_json)
    stored, pushed = service.write_slot_name(driver, info, int(slot), name or "")
    names = {str(k): v for k, v in service.slot_names_of(info.key).items()}
    return _dump({"name": stored, "pushed": pushed, "names": names})


def hw_desk_push_slot_name(path: str, info_json, slot: int, name: str) -> str:
    return _with_desk_transport(path, info_json, lambda t: hw_push_slot_name(t, info_json, slot, name))


def hw_report(info_json, extra: str = "") -> str:
    """Text for "Copy device report": ids, the registry's verdict, `extra` (Kotlin's interface and endpoint
    description) and the last 20 packets each way of this device in this run. Needs no transport."""
    from squigmatch import __version__
    from squigmatch.hwpeq.transport import PacketLog
    d = _hw_info_fields(info_json)
    info = _hw_info(d)
    with _hw_lock:
        sent, received = _hw_logs.get(info.key, ((), ()))
    log = PacketLog()
    log.sent.extend(sent)
    log.received.extend(received)
    lines = [f"SquigMatch {__version__} device report",
             f"USB {info.vid:04X}:{info.pid:04X}  {info.product or '(no name)'}  by {d.get('manufacturer') or '?'}",
             f"Registry: {info.family} / {info.model}  supported: {info.supported}"]
    if info.note:
        lines.append(f"Note: {info.note}")
    if info.supported:
        lines.append(f"Bands: {info.profile.max_bands}  types: {', '.join(info.types)}  slots: "
                     + ", ".join(f"{s.id}={s.name}{'' if s.writable else ' (read-only)'}" for s in info.slots))
    if extra:
        lines += ["", extra.strip()]
    lines += ["", log.report()]
    return "\n".join(lines)


def hw_probe(transport, info_json, descriptor_b64) -> str:
    """"Dump for support": read-only probes of any plugged-in USB device, supported or not. `info_json` is what
    Kotlin passes to the other hw_* calls (only vid and pid are required, so an unknown device works);
    `descriptor_b64` is the HID report descriptor, base64, or "" when unknown. Returns JSON
    `{"text": str, "suggestion": object|null}`: the human-readable dump (USB ids, parsed descriptor, every packet
    sent and received, the registry's verdict) and a device-list entry draft (null when nothing answered). Only
    whitelisted READ packets are sent. Takes a few seconds (up to ~15 s): call it off the main thread. Never raises
    for a silent or odd device."""
    from squigmatch.hwpeq import probe
    d = _hw_info_fields(info_json)
    key = _hw_info(d).key
    cand = {k: d.get(k) for k in ("vid", "pid", "product", "manufacturer", "serial", "interface", "usage_page")
            if d.get(k) is not None}
    out = probe.dump(cand, probe.descriptor_from_b64(descriptor_b64), _KotlinTransport(transport, key))
    return _dump({"text": out["text"], "suggestion": out["suggestion"]})


def about_info() -> str:
    """JSON {"version", "licence", "repo_url", "notices"} for About; "notices" is the address of the third-party
    notices. No network."""
    from squigmatch import __version__, updates
    repo = f"https://github.com/{updates.REPO}"
    return _dump({"version": __version__, "licence": "MIT", "repo_url": repo,
                  "notices": f"{repo}/blob/main/THIRD_PARTY_NOTICES.md"})


def _project_page(url) -> str:
    """`url` when it is a page of this project on GitHub, else the project's front page."""
    from squigmatch import updates
    url = str(url or "")
    plain = re.fullmatch(re.escape(updates.RELEASE_PAGE) + r"(/[A-Za-z0-9._+-]+)*/?", url)
    return url if plain and ".." not in url else updates.RELEASE_PAGE


def update_check(channel: str, asset: str) -> str:
    """JSON {"current", "available", "failed", "version", "page_url", "message"}: whether `channel` ("stable" or "beta") has a
    newer release that carries the file `asset`. Reads GitHub's list of releases and downloads nothing else. `asset` is
    always given by the app: updates.running_asset_name() would name the engine's own file. A failed check is said in
    "message" instead of being raised, with "failed" true."""
    from squigmatch import __version__, updates
    if channel not in updates.CHANNELS or not asset:
        raise ValueError("update_check needs a channel (stable or beta) and the app's file name")
    _app_updater()      # the installer of an update that has just been done is no longer needed
    reply = {"current": __version__, "available": False, "failed": False, "version": "", "page_url": "",
             "message": f"SquigMatch {__version__} is the newest {channel} version."}
    try:
        found = updates.check_for_update(channel, asset, __version__)
    except Exception:  # noqa: BLE001 - offline, DNS, rate limit, an odd reply
        return _dump({**reply, "failed": True, "message": "Couldn't check for updates: GitHub could not be reached."})
    if found is None:
        return _dump(reply)
    version, rel, url = found
    if not url:
        return _dump({**reply, "message": "No newer version of this app has been published yet."})
    return _dump({**reply, "available": True, "version": version, "page_url": _project_page(rel.get("html_url")),
                  "message": f"SquigMatch {version} is available."})


_updater = None
_updater_lock = threading.Lock()


def _app_updater():
    """The new Windows app's updater (squigmatch/app_update.py). What an earlier run downloaded is deleted first."""
    global _updater
    with _updater_lock:
        if _updater is None:
            from squigmatch import app_update, squig
            _updater = app_update.Updater(squig.CONFIG_DIR)
            _updater.clean()
        return _updater


def update_download(channel: str, asset: str, version: str) -> str:
    """JSON {"ready", "version"}: downloads the installer `asset` of the release `version` (what update_check offered)
    and checks it against the release's signed file list. Blocks; see update_progress and update_cancel ("ready" is then
    false). Raises (a message for people) when it can't be had or can't be trusted; it is deleted then."""
    return _dump(_app_updater().download(channel, asset, version))


def update_progress() -> str:
    """JSON {"done", "total"} in bytes for a running update_download; "total" is null while it isn't known."""
    return _dump(_app_updater().progress())


def update_cancel() -> str:
    """Stops update_download."""
    _app_updater().cancel()
    return "null"


def update_install(app_folder: str) -> str:
    """JSON {"started", "version"}: starts the downloaded installer, which waits until the app in `app_folder` has closed
    and opens it again. The app must close right after. Raises (a message for people) while something is being written to
    a device or Equalizer APO, or when the file is no longer the one that was checked."""
    return _dump(_app_updater().install(app_folder))


def update_expected_sha256(sums_b64: str, signature: str, asset_name: str) -> str:
    """The Android updater's check: `sums_b64` is the release's SHA256SUMS (base64), `signature` its .sig text.
    Returns the sha256 hex the signed list gives for `asset_name`; raises (a message for people) when the list is
    not signed by SquigMatch's release key or does not name the file. Kotlin then hashes the download and compares."""
    import base64
    from squigmatch import updates
    try:
        sums = base64.b64decode(sums_b64, validate=True)
    except ValueError:
        raise updates.UpdateVerificationError("The release's file list could not be read.") from None
    return updates.expected_sha256(sums, signature, asset_name)


# ---------------------------------------------------------------------------------------------- desktop APO push
_APO_CONFIG_DIRS = (
    r"C:\Program Files\EqualizerAPO\config",
    r"C:\Program Files\Equalizer APO\config",
)


def _find_apo_config_dir():
    from pathlib import Path
    return next((Path(p) for p in _APO_CONFIG_DIRS if Path(p).exists()), None)


def _apo_assignment_rows(asgn: dict, listed) -> list[dict]:
    """What can be removed: the default (guid "") and every output with its own profile, plugged in or not."""
    from squigmatch import apo_outputs
    outputs = asgn.get("outputs") or {}
    rows = []
    if asgn.get("default"):
        rows.append({"guid": "", "label": "All other outputs" if outputs else "All outputs",
                     "file": asgn["default"], "connected": True})
    known = {o.guid.casefold(): o for o in listed}
    shown = apo_outputs.shown_labels(listed, asgn)
    for guid, entry in outputs.items():
        o = known.get(guid.casefold())
        rows.append({"guid": guid, "label": shown[guid.casefold()], "file": entry["file"],
                     "connected": bool(o and o.active)})
    return rows


def apo_desk_status(config_dir_override=None) -> str:
    """JSON {found, config_dir, has_config, default_file, block_readable, outputs: [{guid, label, active, apo_installed,
    assigned}], assignments: [{guid, label, file, connected}]}. Assignments are read from SquigMatch's block in
    config.txt (this app's record when there is no config folder); "block_readable" false means a push would be
    refused. "default_file" is "" when no output uses the default. "assignments" is what apo_desk_remove can remove,
    including outputs that are remembered but not there (guid "" is the default, listed even while nothing uses it);
    it is empty when there is no config folder or its block can't be read. `config_dir_override` (the folder the user
    chose) is looked at instead of the installed one; if it isn't there, "found" is false: the installed folder is
    never used in its place. "has_config" says whether the folder holds a config.txt."""
    from pathlib import Path
    from squigmatch import apo_outputs, apo_push, export
    if config_dir_override:
        chosen = Path(config_dir_override)
        cfg_dir = chosen if chosen.is_dir() else None
    else:
        cfg_dir = _find_apo_config_dir()
    asgn = apo_outputs.load_assignments()
    readable, unused = True, False
    if cfg_dir is not None:
        try:
            config = cfg_dir / export.APO_MAIN_CONFIG
            asgn, others = apo_push.current_assignments(config.read_bytes() if config.exists() else b"", asgn)
            unused = not others and bool(asgn.get("outputs"))     # only remembered: written for no output
        except (OSError, ValueError):
            readable = False
    listed = apo_outputs.list_outputs()
    outs = apo_outputs.pickable(listed, asgn)
    shown = apo_outputs.shown_labels(listed, asgn)
    assigned = {g.casefold(): e for g, e in (asgn.get("outputs") or {}).items()}
    return _dump({
        "found": cfg_dir is not None,
        "config_dir": str(cfg_dir) if cfg_dir is not None else "",
        "has_config": cfg_dir is not None and (cfg_dir / export.APO_MAIN_CONFIG).is_file(),
        "default_file": "" if unused else asgn.get("default") or "",
        "block_readable": readable,
        "assignments": _apo_assignment_rows(asgn, listed) if cfg_dir is not None and readable else [],
        "outputs": [
            {
                "guid": o.guid,
                "label": shown[o.guid.casefold()],
                "active": bool(o.active),
                "apo_installed": o.apo_installed,
                "assigned": (assigned.get(o.guid.casefold()) or {}).get("file", ""),
            }
            for o in outs
        ],
    })


def _apo_dir(config_dir_override):
    from pathlib import Path
    cfg_dir = Path(config_dir_override) if config_dir_override else _find_apo_config_dir()
    if cfg_dir is None or not cfg_dir.is_dir():
        raise FileNotFoundError("Equalizer APO's config folder was not found on this PC.")
    return cfg_dir


def _apo_push_args(eq_json, config_dir_override):
    from squigmatch import dsp, export
    cfg_dir = _apo_dir(config_dir_override)
    if config_dir_override and not (cfg_dir / export.APO_MAIN_CONFIG).is_file():
        # Equalizer APO's installer puts one there: a chosen folder without it is one it never reads
        from squigmatch.problems import EngineProblem
        raise EngineProblem(
            f"There is no config.txt in {cfg_dir}, so it isn't Equalizer APO's config folder and nothing was "
            "written. Choose the right folder in Settings.", "apo_no_config", config_path=str(cfg_dir))
    eq = _hw_eq_from_any(eq_json)
    filters = [dsp.PEQFilter(b.type, b.fc, b.gain, b.q) for b in eq.bands if b.enabled]
    if not filters:
        raise ValueError("Nothing to push: fit or build an EQ first.")
    return cfg_dir, filters, float(eq.pregain)


def apo_desk_preview(eq_json, name: str, output_guid=None, config_dir_override=None) -> str:
    """What apo_desk_push with the same arguments would do; nothing is written. JSON {"file", "path",
    "config_path", "target", "message", "warnings", "outputs": [{"guid", "label", "active", "apo_installed",
    "file", "own"}], "uses_file": [labels], "keeps_own": [{"guid", "label", "file"}], "not_installed": [labels],
    "replaces": "none" | "squigmatch" | "foreign", "needs_overwrite", "config_changes", "first_time"}. Raises the
    same problems as the push, except "apo_foreign_file" (that is "needs_overwrite" here)."""
    from squigmatch import apo_push
    cfg_dir, filters, preamp = _apo_push_args(eq_json, config_dir_override)
    p = apo_push.plan(cfg_dir, filters, preamp, name, output_guid)
    return _dump({**apo_push.public(p), "message": apo_push.message(p, "Will be active", p["warnings"])})


def apo_desk_push(eq_json, name: str, output_guid=None, config_dir_override=None, overwrite: bool = False,
                  allow_admin: bool = False, seen: str | None = None) -> str:
    """Write a SquigMatch profile to Equalizer APO's config folder and point SquigMatch's block in config.txt at it,
    for `output_guid` or (None) all outputs that have no profile of their own. JSON is apo_desk_preview's plus
    {"ok", "config_backup", "profile_backup", "record_saved"}: "config_backup" is the dated copy of config.txt made
    before changing it ("" when nothing had to change). A file SquigMatch didn't write is only replaced with
    `overwrite` (and is copied first, "profile_backup"). Problem codes (problem_details): "apo_foreign_file",
    "apo_block_unreadable", "apo_reaches_nothing", "apo_encoding", "apo_write_failed", "apo_no_config" (a
    chosen folder without config.txt); nothing is changed then. Pass the preview's "seen" as `seen`: if a push would
    no longer do what was shown, nothing is written ("apo_changed_since_preview").
    Where Windows refuses the write: {"ok": false, "needs_admin": true, "message"}, nothing changed; call again with
    `allow_admin` once the user agrees. That asks Windows, and can fail with "apo_admin_declined",
    "apo_changed_meanwhile", "apo_admin_failed" or "apo_admin_timeout" (only then is the outcome unknown)."""
    from squigmatch import apo_push
    from squigmatch.hwpeq import service
    cfg_dir, filters, preamp = _apo_push_args(eq_json, config_dir_override)
    service.begin_sending()     # end of input waits for a begun push; one not begun is refused
    return _dump(apo_push.push(cfg_dir, filters, preamp, name, output_guid, bool(overwrite), bool(allow_admin),
                               seen or None))


def apo_desk_remove(output_guid, expected_file, config_dir_override=None, allow_admin: bool = False) -> str:
    """Remove the profile of `output_guid` (null or "": the default) from SquigMatch's block in config.txt. JSON
    {"ok", "message", "backup", "needs_admin", "record_saved"}; "backup" is the dated copy of config.txt made first.
    "needs_admin" and `allow_admin` work as in apo_desk_push. Refused
    ("apo_changed") when the assignment is no longer `expected_file`. Other problem codes: "apo_block_unreadable",
    "apo_encoding", "apo_write_failed"; nothing is changed then."""
    from squigmatch import apo_push
    from squigmatch.hwpeq import service
    cfg_dir = _apo_dir(config_dir_override)
    service.begin_sending()     # as a push: end of input waits for a begun one
    return _dump(apo_push.remove(cfg_dir, output_guid, str(expected_file or ""), allow_admin=bool(allow_admin)))


# ---------------------------------------------------------------------------------------------- desktop A/B Listen
_ab_lock = threading.Lock()
_ab_player = None
_AB_TO_ENGINE = {"orig": "bypass", "bypass": "bypass", "eq": "eq", "diff": "delta", "delta": "delta"}
_AB_FROM_ENGINE = {"bypass": "orig", "eq": "eq", "delta": "diff"}


def _get_ab_player_locked():
    global _ab_player
    if _ab_player is None:
        from squigmatch import audio
        _ab_player = audio.AudioEngine()
        import atexit
        atexit.register(lambda: _ab_player and _ab_player.stop())
    return _ab_player


def _ab_state_locked() -> str:
    from squigmatch import audio
    eng_mode = getattr(_ab_player, "mode", "eq") if _ab_player is not None else "eq"
    return _dump({
        "available": bool(audio.AUDIO_AVAILABLE),
        "error": str(audio.AUDIO_ERROR or ""),
        "sources": list(audio.SOURCES),
        "playing": bool(_ab_player is not None and _ab_player.is_playing),
        "mode": _AB_FROM_ENGINE.get(eng_mode, "eq"),
        "source": getattr(_ab_player, "source", "pink_noise") if _ab_player is not None else "pink_noise",
        "loudness_match": bool(getattr(_ab_player, "loudness_match", True)) if _ab_player is not None else True,
        "file": str(getattr(_ab_player, "custom_name", "") or ""),
    })


def _ab_check_source(player, source) -> None:
    if source == "custom_file" and getattr(player, "custom_audio", None) is None:
        raise ValueError("Load an audio file first.")


def ab_desk_state() -> str:
    with _ab_lock:
        return _ab_state_locked()


def ab_desk_start(eq_json, mode: str = "eq", source: str = "pink_noise", loudness_match: bool = True) -> str:
    from squigmatch import dsp
    with _ab_lock:
        player = _get_ab_player_locked()
        if not player.available:
            raise RuntimeError("Audio preview isn't available on this PC (sounddevice / soundfile missing).")
        _ab_check_source(player, source)
        eq = _hw_eq_from_any(eq_json)
        filters = [dsp.PEQFilter(b.type, b.fc, b.gain, b.q) for b in eq.bands if b.enabled]
        player.set_filters(filters, float(eq.pregain))
        player.mode = _AB_TO_ENGINE.get(mode, "eq")
        player.loudness_match = bool(loudness_match)
        if source:
            player.source = source
        player.start()
        return _ab_state_locked()


def ab_desk_set(eq_json=None, mode=None, source=None, loudness_match=None) -> str:
    from squigmatch import dsp
    with _ab_lock:
        player = _get_ab_player_locked()
        _ab_check_source(player, source)
        if eq_json is not None:
            eq = _hw_eq_from_any(eq_json)
            filters = [dsp.PEQFilter(b.type, b.fc, b.gain, b.q) for b in eq.bands if b.enabled]
            player.set_filters(filters, float(eq.pregain))
        if mode in _AB_TO_ENGINE:
            player.mode = _AB_TO_ENGINE[mode]
        if source:
            player.source = source
        if loudness_match is not None:
            player.loudness_match = bool(loudness_match)
        return _ab_state_locked()


def ab_desk_load_file(path: str) -> str:
    with _ab_lock:
        player = _get_ab_player_locked()
        player.load_file(path)
        return _ab_state_locked()


def after_resume() -> str:
    """Stop preview audio without opening an audio stream or any device."""
    import sys
    with _ab_lock:
        playing = bool(_ab_player is not None and _ab_player.is_playing)
        if _ab_player is not None:
            _ab_player.stop()
    pool = getattr(sys.modules.get("squigmatch.hwpeq.bt_windows"), "POOL", None)
    return _dump({"audio_stopped": playing, "devices_skipped": pool.drop_idle() if pool else 0})


def ab_desk_stop() -> str:
    with _ab_lock:
        if _ab_player is not None:
            _ab_player.stop()
        return _ab_state_locked()
