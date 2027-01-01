"""What the phone app is doing, with no interface code: picking IEMs, fitting, and building export files.

The Toga interface (app.py) only displays this and forwards taps to it, so everything here runs and is tested
on a PC (tests/test_mobile.py). Slow calls (index, download, fit) are plain blocking functions; the interface
runs them on a worker thread.
"""
from __future__ import annotations

import math
import urllib.parse
from contextlib import nullcontext
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field, replace

import numpy as np

from squigmatch import __version__, devices, dsp, export, library, measurements, optimizer, prefs, rigs, squig
from squigmatch import compare, target_curves
from squigmatch.dsp import FREQ_GRID

SIDES = ("source", "target")
TRUSTED_MAX_HZ = 8000.0
MAX_BANDS = 100
BAND_PRESETS = (5, 8, 10, 15, 20, 30, 50, 100)
NOUNS = {squig.KIND_IEM: ("IEM", "IEMs"), squig.KIND_HEADPHONE: ("headphone", "headphones")}

# id -> (menu label, file-name suffix)
FORMATS = {
    "wavelet": ("Wavelet (GraphicEQ)", "Wavelet"),
    "wavelet-clone": ("Wavelet, smoothed clone", "Wavelet clone"),
    "apo": ("ParametricEQ: Poweramp, Equalizer APO, Peace", ""),
    "device": ("Device PEQ table (Qudelix, dongle apps)", "device"),
}

# The Advanced limits: same keys, defaults and ranges as the PC app's Fit EQ card.
LIMIT_DEFAULTS = {"min": 20, "max": 16000, "boost": 12.0, "cut": -18.0, "q": 10.0, "rolloff": 8000, "cap": 6.0}
INT_LIMITS = ("min", "max", "rolloff")
NORM_AVERAGE, NORM_FREQUENCY = "average", "frequency"
NORM_HZ_RANGE = (100, 5000)
ACOUSTIC_RANGES = [
    ("Sub-bass", 20.0, 60.0), ("Bass", 60.0, 250.0), ("Low mids", 250.0, 500.0), ("Mids", 500.0, 2000.0),
    ("Presence", 2000.0, 4000.0), ("Treble", 4000.0, 10000.0), ("Air", 10000.0, 20000.0),
]
BROWSE_ALL = "all"
BROWSE_SORTS = ("model", "brand", "reviewer", "rig", "variant", "fav", "mine")
BROWSE_LIMIT = 300   # rows sent to the phone per call (the match count says how many more there are)
CURVE_KEYS = ("name", "reviewer", "rig", "base_url", "url")
PREF_RANGES = {"tilt": (-3.0, 3.0), "bass": (-12.0, 12.0), "treble": (-12.0, 12.0), "eargain": (-8.0, 8.0)}


STATIC_LIMIT_BOUNDS = {"min": (20, 1000), "max": (2000, 20000), "boost": (1.0, optimizer.MAX_OUT_GAIN_DB),
                       "cut": (-optimizer.MAX_OUT_GAIN_DB, -1.0), "q": (1.0, optimizer.MAX_OUT_Q),
                       "rolloff": (4000, 20000), "cap": (0.0, optimizer.MAX_OUT_GAIN_DB)}
DEVICE_LIMIT_KEYS = ("min", "max", "boost", "cut", "q")     # the limits a device can narrow (plus the band count)


def limit_bounds(device=None) -> dict:
    """(low, high) of every limit: the PC app's spin-box ranges, narrowed to the device's when one is given."""
    if device is None:
        return dict(STATIC_LIMIT_BOUNDS)
    fc_lo, fc_hi = math.ceil(device.fc_min), math.floor(device.fc_max)

    def inside(key, lo, hi):
        slo, shi = STATIC_LIMIT_BOUNDS[key]
        lo, hi = max(slo, lo), min(shi, hi)
        return (lo, hi) if lo <= hi else (hi, hi)

    out = dict(STATIC_LIMIT_BOUNDS)
    out.update({"min": inside("min", fc_lo, fc_hi), "max": inside("max", fc_lo, fc_hi),
                "boost": inside("boost", 1.0, device.gain_max), "cut": inside("cut", device.gain_min, -1.0),
                "q": inside("q", 1.0, device.q_max)})
    return out


def band_cap(device) -> int:
    """The most bands the device takes (and the app allows)."""
    return max(1, min(MAX_BANDS, device.max_bands))


def clamp_limit(key: str, value, device=None):
    lo, hi = limit_bounds(device)[key]
    v = max(lo, min(float(value), hi))
    return int(round(v)) if key in INT_LIMITS else v


def clamp_pref(key: str, value) -> float:
    lo, hi = PREF_RANGES[key]
    return max(lo, min(float(value), hi))


def clean_curve_ref(raw) -> dict | None:
    """A saved target-curve reference ({name, reviewer, rig, base_url, url}) or None when it isn't one."""
    if not isinstance(raw, dict) or not raw.get("name"):
        return None
    ref = {k: raw.get(k, "") for k in CURVE_KEYS}
    return ref if all(isinstance(v, str) for v in ref.values()) else None


PLACEBO_LINES = [
    (80, "🧪🧪🧪 Maximum placebo: {n} bands. Audiophile-grade confidence, homeopathic-grade effect."),
    (50, "🧪🧪 Extra-strength placebo: each band now corrects about a tenth of an octave of microphone noise."),
    (optimizer.PLACEBO_BANDS, "🧪 Placebo mode: past 30 bands you're EQing the measurement rig, not the {noun}."),
]


def placebo_line(n: int, noun: str) -> str:
    return next((t for lim, t in PLACEBO_LINES if n > lim), "").format(n=n, noun=noun)


@dataclass
class Side:
    entry: dict | None = None
    variant: int = 0
    every_reviewer: bool = False
    measurements: list = field(default_factory=list)
    summary: measurements.StackSummary | None = None
    skipped: int = 0  # reviewers whose files couldn't be downloaded when stacking
    stacked: bool = False  # built by hand (+ Stack / Import file), not by Every reviewer


class NotReady(Exception):
    """The user has to do something first; the message says what."""


class Session:
    """One tab's worth of state: the IEM session or the headphone session."""

    def __init__(self, kind: str, lib: library.Library, device_list=None):
        self.kind = kind
        self.noun, self.noun_plural = NOUNS[kind]
        self.library = lib
        self.devices = list(device_list or devices.load_devices())
        self.device = self.devices[0]
        self.index: list[dict] = []
        self.sides = {s: Side() for s in SIDES}
        self.generation = {s: 0 for s in SIDES}
        self.prefs = prefs.Preferences()
        self.layer_prefs = True
        self.n_bands = 10
        self.use_shelves = True
        self.max_out = False      # fit as closely as the device allows (optimizer.max_out)
        self.limits = dict(LIMIT_DEFAULTS)   # the Advanced limits (shown but not used while max_out is on)
        self.wish: dict = {}      # the user's own value of each setting the device overrides ("bands" or a limit key)
        self.smoothing = True     # fit a smoothed difference
        self.agreement = True     # weight by reviewer agreement
        self.norm_mode = NORM_AVERAGE         # how the curves are level-matched
        self.norm_hz = 1000
        self.rig_comp = True      # 711 <-> 5128 compensation (IEMs)
        self.target_curve: dict | None = None  # set when the target is a target curve (an index entry), not an IEM
        self.result: optimizer.OptimizeResult | None = None
        self.fit_revision = 0
        self.filters: list = []      # fitted filters (preference filters are added on top when layering)
        self.fit_prefs = prefs.Preferences()   # the preferences the fit was made with (or already includes)
        self.fit_layered = True

    # ------------------------------------------------------------------ index & search
    def load_index(self, force=False, progress=None) -> list[dict]:
        self.index = squig.build_index(force, progress=progress, kind=self.kind)
        return self.index

    def search(self, text: str, limit=40) -> list[dict]:
        return squig.search_index(self.index, text, limit=limit) if len(text.strip()) >= 2 else []

    # ------------------------------------------------------------------ the library browser
    # The PC app's library_window.py (_Rows / LibraryWindow.apply / clear_filters) on the same library.Filter.
    def browse_brands(self, scope: str = BROWSE_ALL) -> list[str]:
        return library.brands(self.index if scope == BROWSE_ALL else self.library.get(self.kind, scope))

    @staticmethod
    def _entry_key(item) -> str:
        return f"{item.base_url}|{item.model.lower()}" if not item.path else item.key

    def browse(self, flt: dict) -> dict:
        """Filtered, sorted rows of the index (scope "all") or of My IEMs / Favourites ("owned" / "favourites").

        `flt`: scope, text, brand, tips, nozzle, rig, variants_only, sort (one of BROWSE_SORTS), desc, limit, offset.
        Returns {"total": entries in scope, "matched": rows passing, "rows": up to `limit` rows after `offset`}. A row is a
        whole model ("3 variants") unless a tips / nozzle filter is on, which lists the matching variants one by
        one. Index rows carry "id" and "variant" (what `load` takes); saved rows carry "saved_id"."""
        scope = flt.get("scope") or BROWSE_ALL
        f = library.Filter(text=str(flt.get("text") or "").strip(), brand=str(flt.get("brand") or ""),
                           tips=str(flt.get("tips") or "").strip(), nozzle=str(flt.get("nozzle") or "").strip(),
                           rig=str(flt.get("rig") or ""), variants_only=bool(flt.get("variants_only")))
        fav = self.library.get(self.kind, library.FAVOURITES)
        mine = self.library.get(self.kind, library.OWNED)
        fav_keys = {i.key for i in fav} | {self._entry_key(i) for i in fav}
        mine_keys = {i.key for i in mine} | {self._entry_key(i) for i in mine}
        rows = []
        if scope == BROWSE_ALL:
            per_variant = bool(f.tips or f.nozzle)
            for pos, e in enumerate(self.index):
                keep = library.match_entry(e, f)
                if keep is None:
                    continue
                variants = e.get("variants") or [{"name": squig.DEFAULT_VARIANT, "file": ""}]
                if per_variant or len(variants) == 1:
                    for i in (keep if per_variant else [0]):
                        rows.append(self._browse_row(library.item_from_entry(e, variants[i]), variants[i]["name"],
                                                     False, fav_keys, mine_keys, id=pos, variant=i,
                                                     variants=len(variants)))
                else:
                    rows.append(self._browse_row(library.item_from_entry(e, variants[0]), f"{len(variants)} variants",
                                                 True, fav_keys, mine_keys, id=pos, variant=0, variants=len(variants)))
            total = len(self.index)
        else:
            if scope not in (library.OWNED, library.FAVOURITES):
                raise ValueError(f"unknown scope {scope!r}")
            items = self.library.get(self.kind, scope)
            base = 0 if scope == library.OWNED else len(mine)   # saved ids count My IEMs first (state()["saved"])
            for n, it in enumerate(items):
                if library.match_item(it, f):
                    label = "target curve" if it.is_curve else it.variant or squig.DEFAULT_VARIANT
                    rows.append(self._browse_row(it, label, False, fav_keys, mine_keys, saved_id=base + n))
            total = len(items)
        sort = flt.get("sort") or "model"
        if sort not in BROWSE_SORTS:
            raise ValueError(f"unknown sort {sort!r}")
        if sort in ("fav", "mine"):   # marked rows first, as clicking the ★ / Mine column does on the PC
            key = lambda r: (not r[sort], r["model"].casefold(), r["variant_label"].casefold())  # noqa: E731
        else:
            col = "variant_label" if sort == "variant" else sort
            key = lambda r: (str(r[col]).casefold(), r["model"].casefold(), r["variant_label"].casefold())  # noqa: E731
        rows.sort(key=key, reverse=bool(flt.get("desc")))
        limit = max(1, min(int(flt.get("limit") or BROWSE_LIMIT), 2000))
        offset = max(0, int(flt.get("offset") or 0))
        return {"total": total, "matched": len(rows), "rows": rows[offset:offset + limit]}

    def _browse_row(self, item, variant_label, whole, fav_keys, mine_keys, **ids) -> dict:
        key = self._entry_key(item) if whole else item.key
        return {"label": item.display(), "model": item.model, "brand": item.brand, "reviewer": item.reviewer,
                "rig": item.rig, "variant_label": variant_label, "whole": whole, "curve": item.is_curve,
                "local": item.is_local, "fav": key in fav_keys, "mine": key in mine_keys, **ids}

    # ------------------------------------------------------------------ loading
    def download(self, entry: dict, variant_index=0, every_reviewer=False):
        """Blocking: the measurement(s) for one side -> (measurements, number skipped)."""
        variant = entry["variants"][max(0, min(variant_index, len(entry["variants"]) - 1))]
        if not every_reviewer:
            return [squig.download_measurement(entry, variant)], 0
        same = squig.same_model_entries(self.index, entry)
        with ThreadPoolExecutor(max_workers=6) as pool:
            futures = [pool.submit(squig.download_measurement, e, variant if e is entry else None) for e in same]
        got = []
        for f in futures:
            try:
                got.append(f.result())
            except Exception:  # noqa: BLE001 - a reviewer whose files are missing or blocked is skipped
                pass
        if not got:
            raise FileNotFoundError(f"None of the {len(same)} reviewers' files could be downloaded.")
        return got, len(same) - len(got)

    def set_side(self, side: str, entry: dict, variant_index: int, every_reviewer: bool, ms, skipped=0) -> bool:
        """Install downloaded measurements. Returns True if an EQ fitted for the previous pair was cleared."""
        self.sides[side] = Side(entry=entry, variant=variant_index, every_reviewer=every_reviewer,
                                measurements=list(ms), summary=measurements.summarize(list(ms)), skipped=skipped)
        if side == "target":
            self.target_curve = None   # set_target_curve() sets it again right after
        self.generation[side] += 1
        had_fit = bool(self.filters)
        self.filters, self.result = [], None
        return had_fit

    # ------------------------------------------------------------------ stacking & local files
    # Mirrors the PC app's workspace.py: _add_measurements (rig and duplicate checks; a target curve is replaced,
    # not averaged), _remove_selected, _measurements_changed. The side's curve is measurements.summarize() of the
    # stack, i.e. the median of the level-aligned members, exactly as on the PC.
    @staticmethod
    def identity(m):
        """What makes two measurements the same curve (None: can't tell, so never treated as a duplicate)."""
        if m.source_path:
            return ("file", m.source_path)
        return ("squig", m.base_url, m.file) if m.base_url and m.file else None

    def _changed(self, side: str) -> bool:
        """Call after a side's measurements changed: new generation, and the EQ fitted for the old pair is dropped."""
        self.generation[side] += 1
        had_fit = bool(self.filters)
        self.filters, self.result = [], None
        return had_fit

    def add_measurements(self, side: str, ms, replace: bool, *, strict=False) -> dict:
        """Put `ms` on a side: replace the stack, or add to it. Returns {"added", "notes", "cleared",
        "replaced_curve"}; added == 0 means nothing changed (the notes say why)."""
        sd = self.sides[side]
        notes, replaced_curve = [], False
        if not replace and side == "target" and self.target_curve is not None:
            replace = replaced_curve = True   # a target curve isn't averaged with measurements
        stack = [] if replace else list(sd.measurements)
        start = len(stack)
        for m in ms:
            rigs_in = {x.rig for x in stack} - {"unknown"}
            if rigs_in and m.rig != "unknown" and m.rig not in rigs_in:
                notes.append(f"{m.label} was measured on a {m.rig} rig, but the {side} average uses "
                             f"{sorted(rigs_in)[0]}. Averaging across rigs would smear the treble, so it was not added.")
                continue
            ident = self.identity(m)
            if ident is not None and any(self.identity(x) == ident for x in stack):
                notes.append(f"{m.label} is already in the {side} average")
                continue
            stack.append(m)
        if strict and notes:
            raise ValueError(" ".join(notes))
        added = len(stack) - start
        if added == 0:
            return {"added": 0, "notes": notes, "cleared": False, "replaced_curve": False}
        if replace:
            sd.entry, sd.variant = None, 0   # a hand-made stack has no variant list of its own
            if side == "target":
                self.target_curve = None
        elif sd.entry is not None and stack[0].base_url != sd.entry.get("base_url"):
            sd.entry = None
        sd.measurements, sd.summary = stack, measurements.summarize(stack)
        sd.every_reviewer, sd.skipped, sd.stacked = False, 0, True
        return {"added": added, "notes": notes, "cleared": self._changed(side), "replaced_curve": replaced_curve}

    def stack_download(self, side: str, entry: dict, variant_index: int = 0, lock=None) -> dict:
        """Blocking: download one variant of an index entry and add it to the side's stack (on an empty side that
        is a normal load). Refused if the side changed while it downloaded. The download runs without `lock`
        (the caller's, if any); only the change to the side is made holding it."""
        started = self.generation[side]
        variant = entry["variants"][max(0, min(variant_index, len(entry["variants"]) - 1))]
        m = squig.download_measurement(entry, variant)
        with lock or nullcontext():
            if self.generation[side] != started:
                raise ValueError(f"Not added: {m.label} arrived after the {side} had changed.")
            first = not self.sides[side].measurements
            out = self.add_measurements(side, [m], replace=first)
            if first and out["added"]:
                sd = self.sides[side]   # a lone first measurement is a normal load: it keeps its variant list
                sd.entry, sd.variant, sd.stacked = entry, variant_index, False
        out["label"] = m.label
        return out

    def remove_member(self, side: str, index: int):
        """Take one measurement out of a side's stack (the last one leaves the side empty). Returns it."""
        sd = self.sides[side]
        if not 0 <= index < len(sd.measurements):
            raise ValueError(f"The {side} has no measurement number {index + 1}.")
        stack = list(sd.measurements)
        removed = stack.pop(index)
        if stack:
            sd.measurements, sd.summary = stack, measurements.summarize(stack)
            sd.every_reviewer, sd.skipped, sd.stacked = False, 0, True
            if sd.entry is not None and stack[0].base_url != sd.entry.get("base_url"):
                sd.entry = None
        else:
            self.clear_stack(side)
            return removed
        self._changed(side)
        return removed

    def clear_stack(self, side: str) -> int:
        """Empty a side. Returns how many measurements it had."""
        n = len(self.sides[side].measurements)
        if n:
            self.sides[side] = Side()
            if side == "target":
                self.target_curve = None
            self._changed(side)
        return n

    def members(self, side: str) -> list[dict]:
        """The side's stack for the screen: one row per measurement."""
        out = []
        for i, m in enumerate(self.sides[side].measurements):
            v = m.variant if m.variant and m.variant != squig.DEFAULT_VARIANT else ""
            out.append({"index": i, "name": m.model, "reviewer": m.reviewer, "variant": v, "rig": m.rig,
                        "local": bool(m.source_path)})
        return out

    def set_target_curve(self, curve: dict, m) -> bool:
        """Make a downloaded target curve the target (a single-channel response). True if an EQ was cleared."""
        cleared = self.set_side("target", None, 0, False, [m])
        self.target_curve = dict(curve, reviewer=m.reviewer, rig=m.rig, base_url=m.base_url,
                                 url=m.base_url + urllib.parse.quote(m.file))
        return cleared

    def curve_ref(self) -> dict | None:
        """The target curve a profile stores ({name, reviewer, rig, base_url, url}), or None."""
        c = self.target_curve
        return {k: c.get(k, "") for k in CURVE_KEYS} if c is not None else None

    def swap(self) -> bool:
        if self.target_curve is not None:
            raise NotReady(f"Not swapped: the target is a target curve, which can't be the source (there is no "
                           f"{self.noun} to EQ).")
        a, b = SIDES
        self.sides[a], self.sides[b] = self.sides[b], self.sides[a]
        for s in SIDES:
            self.generation[s] += 1
        had_fit = bool(self.filters)
        self.filters, self.result = [], None
        return had_fit

    def loaded(self, side) -> bool:
        return bool(self.sides[side].measurements)

    def describe(self, side) -> str:
        s = self.sides[side]
        if not s.measurements:
            return f"No {side} {self.noun} yet"
        m = s.measurements[0]
        if side == "target" and self.target_curve is not None:
            return f"{m.model}: target curve by {m.reviewer} ({m.rig})"
        name = m.model + (f" [{m.variant}]" if m.variant and m.variant != squig.DEFAULT_VARIANT and not (s.stacked and len(s.measurements) > 1) else "")
        if len(s.measurements) > 1:
            more = f", {s.skipped} unavailable" if s.skipped else ""
            what = "measurements" if s.stacked else "reviewers"
            return f"{name}: median of {len(s.measurements)} {what}{more} ({s.summary.rig})"
        return f"{name} by {m.reviewer} ({m.rig})"

    # ------------------------------------------------------------------ My IEMs / Favourites
    def current_item(self, side) -> library.LibraryItem | None:
        s = self.sides[side]
        if not s.measurements:
            return None
        m = s.measurements[0]
        if side == "target" and self.target_curve is not None:
            return library.LibraryItem(kind=self.kind, model=m.model, short=m.model, reviewer=m.reviewer, rig=m.rig,
                                       base_url=m.base_url, file=m.file,
                                       curve=self.target_curve.get("category") or target_curves.classify(m.model))
        entry = s.entry if s.entry is not None and s.entry.get("base_url") == m.base_url else None
        return library.item_from_measurement(m, self.kind, entry)

    def in_list(self, side, name) -> bool:
        item = self.current_item(side)
        return item is not None and self.library.contains(self.kind, name, item)

    def toggle_list(self, side, name) -> bool | None:
        """True if now in the list, False if removed, None if nothing is loaded."""
        item = self.current_item(side)
        if item is not None and item.is_local:
            raise NotReady("An imported file isn't saved to the lists on the phone: import it again when you need it.")
        if item is not None and item.is_curve and name == library.OWNED:
            raise NotReady(f"A target curve can be a favourite (star), not one of My {self.noun_plural}.")
        return None if item is None else self.library.toggle(self.kind, name, item)

    def saved_items(self) -> list[tuple[str, library.LibraryItem]]:
        """Quick-pick entries: (list title, item), My IEMs first."""
        titles = {library.OWNED: f"My {self.noun_plural}", library.FAVOURITES: "Favourites"}
        return [(titles[name], it) for name in (library.OWNED, library.FAVOURITES)
                for it in self.library.get(self.kind, name)]

    def entry_for_item(self, item: library.LibraryItem) -> tuple[dict, int]:
        """The live index entry for a saved item (or its own snapshot) and the saved variant's position."""
        entry = next((e for e in self.index if e.get("base_url") == item.base_url
                      and e["model"].lower() == item.model.lower()), None) or item.entry()
        return entry, item.variant_index(entry["variants"])

    # ------------------------------------------------------------------ the fit
    def rig_state(self):
        """(compensation to add to the target, warning, fit allowed?)"""
        s, t = self.sides["source"].summary, self.sides["target"].summary
        zero = np.zeros_like(FREQ_GRID)
        self.rig_badge = ""
        if s is None or t is None:
            return zero, "", True
        if "mixed" in (s.rig, t.rig):
            return zero, "The average mixes rigs.", False
        if self.target_curve is not None and "mixed" not in (s.rig, t.rig):
            # A TARGET CURVE never blocks a fit over its rig: it is a shape to aim at, not a second measurement.
            # Converted when a converter is installed (711 / 5128), otherwise used as it is with a one-line note.
            comp, note, self.rig_badge = rigs.target_curve_state(s.rig, t.rig, self.kind == squig.KIND_IEM, self.rig_comp)
            return comp, note, True
        if rigs.rigs_compatible(s.rig, t.rig):
            if self.kind == squig.KIND_HEADPHONE and s.rig == squig.HEADPHONE_RIG:
                rs = {m.reviewer for m in self.sides["source"].measurements}
                rt = {m.reviewer for m in self.sides["target"].measurements}
                if not (rs & rt) and len(rs) == 1 and len(rt) == 1:
                    return zero, ("Note: headphone rigs differ between reviewers (GRAS, EARS, …). Best results come "
                                  "from the same reviewer for both, or from stacking several reviewers."), True
            return zero, "", True
        if self.kind == squig.KIND_IEM and self.rig_comp and rigs.compensation_available():
            self.rig_badge = rigs.badge(t.rig, s.rig) if rigs.convertible(t.rig, s.rig) else ""
            return rigs.compensation_db(t.rig, s.rig), f"{s.rig} vs {t.rig} rig: approximate compensation applied.", True
        if self.kind == squig.KIND_IEM:
            why = "no compensation curve installed" if not rigs.compensation_available() else "compensation is off"
        else:
            why = "there is no correction between headphone rigs"
        return zero, (f"The source was measured on a {s.rig} rig and the target on a {t.rig} rig. They differ by "
                      f"several dB in the treble and {why}, so pick measurements from the same rig."), False

    def all_filters(self) -> list:
        return self.filters + (prefs.preference_filters(self.prefs) if self.layer_prefs else [])

    # ---- the Advanced limits
    def max_limits(self) -> dict:
        """What Max out really fits with: its own limits, narrowed to the device's."""
        cfg = self.device.apply(optimizer.max_out(optimizer.OptimizerConfig()))
        return {"min": int(cfg.min_freq), "max": int(cfg.max_freq), "boost": cfg.max_boost_db,
                "cut": cfg.max_cut_db, "q": cfg.max_q, "rolloff": 20000, "cap": optimizer.MAX_OUT_GAIN_DB}

    def effective_limits(self) -> dict:
        """The limits the fit and the graph use (Max out's while it is on)."""
        return self.max_limits() if self.max_out else dict(self.limits)

    def set_limit(self, key: str, value) -> None:
        """The user asks for a limit: kept as asked (inside the app's ranges); a device that can't do it overrides it."""
        if key not in LIMIT_DEFAULTS:
            raise ValueError(f"unknown limit {key!r}")
        self.release_locks()
        self.limits[key] = clamp_limit(key, value)
        self.clamp_to_device()

    def set_bands(self, n) -> None:
        self.release_locks()
        self.n_bands = max(1, min(int(n), MAX_BANDS))
        self.clamp_to_device()

    def release_locks(self) -> None:
        """Give the user's own values back (undo what the device overrode)."""
        for key, value in self.wish.items():
            if key == "bands":
                self.n_bands = value
            else:
                self.limits[key] = value
        self.wish.clear()

    def clamp_to_device(self) -> None:
        """After the device changed: a value inside what it can do stays; one outside is replaced by the nearest the
        device has and the user's own value is remembered (self.wish) until a device that allows it is chosen."""
        self.release_locks()
        bounds = limit_bounds(self.device)
        for key in DEVICE_LIMIT_KEYS:
            lo, hi = bounds[key]
            asked = self.limits[key]
            v = max(lo, min(float(asked), hi))
            v = int(round(v)) if key in INT_LIMITS else v
            if v != asked:
                self.wish[key] = asked
                self.limits[key] = v
        cap = band_cap(self.device)
        if self.n_bands > cap:
            self.wish["bands"] = self.n_bands
            self.n_bands = cap

    def locked_limits(self) -> dict:
        """{limit key: device name} for the limits the device fixes (shown greyed out). Bands are bounded, not locked."""
        return {k: self.device.name for k in self.wish if k != "bands"}

    def wish_settings(self) -> dict:
        """The settings as the user asked for them (what a profile or a start-up default keeps)."""
        return {"n_bands": self.wish.get("bands", self.n_bands),
                "limits": {k: self.wish.get(k, v) for k, v in self.limits.items()}}

    def display_offset(self, spl, valid) -> float:
        """The level each curve is shifted by so they line up (Level match)."""
        if self.norm_mode == NORM_FREQUENCY:
            return dsp.level_at(spl, float(self.norm_hz))
        return dsp.band_mean(spl, 300.0, 3000.0, valid)

    def curves(self) -> dict:
        """Everything the graph, the numbers and the exports need, level-matched as the Level match setting says."""
        s, t = self.sides["source"].summary, self.sides["target"].summary
        comp, warn, ok = self.rig_state()
        out = {"warn": warn, "fit_ok": ok and s is not None and t is not None, "converted": self.rig_badge}
        valid = np.ones_like(FREQ_GRID, dtype=bool)
        if s is not None:
            out["src"] = s.spl - self.display_offset(s.spl, s.valid)
            valid &= s.valid
        if t is not None:
            tb = t.spl + comp
            out["tgt_raw"] = tb - self.display_offset(tb, t.valid)
            out["tgt"] = out["tgt_raw"] + prefs.preference_contour_db(self.prefs)
            out["tgt_fit"] = out["tgt_raw"] if self.layer_prefs else out["tgt"]
            valid &= t.valid
        out["valid"] = valid
        out["filters"] = self.all_filters()
        out["eq"] = dsp.cascade_db(out["filters"])
        lim = self.effective_limits()
        out["range_hz"] = (float(lim["min"]), float(lim["max"]))
        if s is not None and t is not None:
            m = valid & (FREQ_GRID >= lim["min"]) & (FREQ_GRID <= lim["max"])
            out["mask"] = m if m.any() else valid
            out["level"] = float(np.mean((out["tgt"] - out["src"] - out["eq"])[out["mask"]]))
            out["post"] = out["src"] + out["eq"] + out["level"]
            out["err"] = out["post"] - out["tgt"]
            trusted = out["mask"] & (FREQ_GRID <= TRUSTED_MAX_HZ)
            out["error_before"] = dsp.match_rmse(out["src"] - out["tgt"], trusted)
            out["error_after"] = dsp.match_rmse(out["err"], trusted)
            out["error_full_before"] = dsp.match_rmse(out["src"] - out["tgt"], out["mask"])
            out["error_full_after"] = dsp.match_rmse(out["err"], out["mask"])
        return out

    def spread(self, c: dict) -> dict:
        """Per side with stacked measurements: the (low, high) envelope of the reviewers on the curve's level."""
        out = {}
        for side, key in (("source", "src"), ("target", "tgt_raw")):
            summary = self.sides[side].summary
            if summary is not None and summary.n > 1 and key in c:
                shift = c[key] - summary.spl
                out[side] = (summary.lo + shift, summary.hi + shift)
        return out

    def range_rows(self, c: dict) -> list[dict]:
        """The 'By frequency range' table: average level of both curves, what is needed and the error after EQ."""
        rows = []
        for name, f1, f2 in ACOUSTIC_RANGES:
            row = {"name": name, "lo": f1, "hi": f2}
            if "err" in c:
                m = (FREQ_GRID >= f1) & (FREQ_GRID <= f2)
                s_avg, t_avg = float(np.mean(c["src"][m])), float(np.mean(c["tgt"][m]))
                row.update(src=s_avg, tgt=t_avg, needed=t_avg - s_avg, err=float(np.sqrt(np.mean(c["err"][m] ** 2))))
            rows.append(row)
        return rows

    def notes(self, c: dict) -> list[str]:
        """The hints under the error tiles (what to press next, and when the fit is out of date)."""
        if "err" not in c:
            return []
        out = []
        if not c["filters"]:
            out.append("Press Fit EQ to match the source to the target.")
        if not self.layer_prefs and self.filters and self.prefs != self.fit_prefs:
            out.append("Preferences changed since the fit: press Fit EQ to apply them.")
        elif self.layer_prefs and self.filters and not self.fit_layered and not self.fit_prefs.is_flat():
            out.append("This fit already includes preferences: fit again before adding them as filters.")
        return out

    def config(self) -> optimizer.OptimizerConfig:
        lim = self.limits
        lo, hi = float(lim["min"]), float(lim["max"])
        cfg = optimizer.OptimizerConfig(
            n_bands=max(1, min(int(self.n_bands), MAX_BANDS)), min_freq=lo, max_freq=max(hi, lo + 1.0),
            max_boost_db=float(lim["boost"]), max_cut_db=float(lim["cut"]), max_q=float(lim["q"]),
            use_shelves=self.use_shelves, treble_rolloff_hz=float(lim["rolloff"]),
            treble_boost_cap_db=float(lim["cap"]), smoothing=self.smoothing)
        if self.max_out:
            cfg = optimizer.max_out(cfg)
        cfg = self.device.apply(cfg)
        if self.layer_prefs:  # leave room on the device for the preference filters
            n_pref = len(prefs.preference_filters(self.prefs))
            cfg = replace(cfg, n_bands=max(1, min(cfg.n_bands, self.device.max_bands - n_pref)))
        return cfg

    def prepare_fit(self):
        """Everything a fit needs, captured now (the user may change things while it runs)."""
        c = self.curves()
        if "err" not in c:
            missing = [s for s in SIDES if not self.loaded(s)]
            raise NotReady(f"Load a {' and a '.join(missing)} {self.noun} first.")
        if not c["fit_ok"]:
            raise NotReady(c["warn"])
        weights = (measurements.agreement_weights(self.sides["source"].summary, self.sides["target"].summary)
                   if self.agreement else None)
        return {"src": c["src"], "tgt": c["tgt_fit"], "valid": c["valid"], "weights": weights, "cfg": self.config(),
                "generation": dict(self.generation), "prefs": self.prefs, "layered": self.layer_prefs}

    @staticmethod
    def run_fit(job, progress=None, should_stop=None) -> optimizer.OptimizeResult:
        """Blocking: the fit itself (safe to run on a worker thread)."""
        return optimizer.fit(job["src"], job["tgt"], job["cfg"], valid=job["valid"], extra_weights=job["weights"],
                             progress=progress, should_stop=should_stop)

    def apply_fit(self, job, result) -> bool:
        """Keep a finished fit, unless the source or target changed while it ran. Returns whether it was kept."""
        if job["generation"] != self.generation:
            return False
        self.fit_revision += 1
        self.result, self.filters = result, list(result.filters)
        self.fit_layered = job.get("layered", self.layer_prefs)
        self.fit_prefs = prefs.Preferences() if self.fit_layered else job.get("prefs", self.prefs)
        return True

    @staticmethod
    def fit_message(res: optimizer.OptimizeResult) -> str:
        """The one-line result of a fit, worded as in the PC app."""
        if res.requested_bands > optimizer.PLACEBO_BANDS and not res.stopped:
            return (f"🧪 Placebo fit complete: kept {len(res.filters)} of {res.requested_bands} bands"
                    + (f" ({res.dropped_bands} were under 0.1 dB, too subtle even for placebo)" if res.dropped_bands else "")
                    + f", {res.seconds:.1f} s, weighted error {res.rmse_db:.2f} dB")
        state = "Stopped early (kept the best so far)" if res.stopped else "Done"
        msg = (f"{state}: {len(res.filters)} filters in {res.seconds:.1f} s ({res.evaluations} evaluations), "
               f"weighted error {res.rmse_db:.2f} dB")
        if res.dropped_bands:
            msg += f" ({res.dropped_bands} inaudible band(s) under 0.1 dB dropped)"
        return msg + "."

    # ------------------------------------------------------------------ naming & export
    def short(self, side) -> str:
        ms = self.sides[side].measurements
        return (ms[0].short or ms[0].model) if ms else side.title()

    def profile_name(self) -> str:
        return export.profile_name(self.short("source"), self.short("target"))

    def _header(self, c) -> list[str]:
        def name(side):
            ms = self.sides[side].measurements
            if not ms:
                return side.title()
            m = ms[0]
            base = m.model + (f" [{m.variant}]" if m.variant and m.variant != squig.DEFAULT_VARIANT else "")
            return base if len(ms) == 1 else f"{base} ({len(ms)}-reviewer median)"
        lines = [f"SquigMatch {__version__} (Android) — {len(c['filters'])}-filter match",
                 f"Profile: {self.profile_name()}", f"Source: {name('source')}", f"Target: {name('target')}",
                 f"Preferences: {self.prefs.summary()}"
                 + (" (as separate filters)" if self.layer_prefs else " (fitted into target)")]
        if "error_after" in c:
            lines.append(f"Level-matched error <=8 kHz: {c['error_after']:.2f} dB")
        return lines

    def export(self, fmt: str) -> tuple[str, str]:
        """(file name, text) for one of FORMATS."""
        c = self.curves()
        if fmt == "wavelet-clone":
            if "err" not in c:
                raise NotReady(f"Load a source and a target {self.noun} first.")
            text = export.wavelet_clone(c["src"], c["tgt"], c["valid"])
        else:
            if not c["filters"]:
                raise NotReady("Fit an EQ first.")
            if fmt == "wavelet":
                text = export.wavelet_from_filters(c["filters"])
            elif fmt == "apo":
                text = export.apo_text(c["filters"], dsp.preamp_for(c["filters"]), self._header(c))
            elif fmt == "device":
                q = self.device.quantize(c["filters"])
                text = export.device_table_text(c["filters"], self.device, dsp.preamp_for(q), self._header(c))
            else:
                raise ValueError(f"unknown format {fmt!r}")
        suffix = FORMATS[fmt][1] if fmt != "device" else self.device.name.split(" (")[0]
        stem = export.safe_filename(self.profile_name() + (f" ({suffix})" if suffix else ""))
        return f"{stem}.txt", text

    def summary_text(self) -> str:
        """The numbers under the graph."""
        c = self.curves()
        if "err" not in c:
            return f"Load a source and a target {self.noun} to begin."
        txt = f"Error up to 8 kHz: {c['error_before']:.2f} dB"
        if c["filters"]:
            txt += (f" → {c['error_after']:.2f} dB\n{len(c['filters'])} filters, "
                    f"preamp {dsp.preamp_for(c['filters']):.1f} dB")
        return txt

    def filter_lines(self) -> str:
        c = self.curves()
        if not c["filters"]:
            return ""
        lines = [f"Preamp {dsp.preamp_for(c['filters']):+.2f} dB"]
        n_fit = len(self.filters)
        for i, f in enumerate(c["filters"], start=1):
            tag = "" if i <= n_fit else "  (preference)"
            lines.append(f"{i:>2}. {f.type:<3} {f.fc:>8.1f} Hz {f.gain:+6.2f} dB  Q {f.q:.2f}{tag}")
        problems = self.device.problems(c["filters"])
        return "\n".join(lines + [f"⚠ {p}" for p in problems])


# ----------------------------------------------------------------------------------------------------------------
# Compare: one list of curves for the whole app (not per kind). All the maths is squigmatch/compare.py; this holds the
# set, the downloaded curves, the saved-set store and the hand-offs to a Match Session. The bridge locks around it.
# ----------------------------------------------------------------------------------------------------------------
class CompareSession:
    def __init__(self, sessions: dict, store: compare.SetStore | None = None):
        self.sessions = sessions            # kind -> Session (index lookups, hand-offs to Match)
        self.store = store or compare.SetStore()
        self.set = compare.CompareSet()
        self.loaded: dict = {}              # curve id -> Measurement (what render() draws)

    # -- the list
    def state(self, cap=None) -> dict:
        def row(c):
            m = self.loaded.get(c.id)
            names = getattr(m, "channel_names", None) or []
            sides = {compare._side(n) for n in names}
            found = self.indexed(c)
            variants = [v.get("name") or v["file"] for v in found[1]["variants"]] if found else []
            return {**c.to_dict(), "variants": variants, "variant_index": found[2] if found else 0, "loaded": m is not None, "channels": len(getattr(m, "channels_db", None) or []),
                    "channels_available": "L" in sides and "R" in sides}
        rows = [row(c) for c in self.set.curves]
        refs = [row(c) for c in self.set.references]
        return {"curves": rows, "references": refs, "ref_cap": compare.MAX_REFERENCES,
                "tilt": dict(self.set.tilt), "tilt_ranges": {k: list(v) for k, v in compare.TILT_RANGES.items()},
                "ref_palette": list(compare.REF_PALETTE), "converter": rigs.converter_info(),
                "norm": dict(self.set.norm), "baseline_id": self.set.baseline_id,
                "smoothing_oct": self.set.smoothing_oct, "channel": self.set.channel, "count": len(rows),
                "cap": cap, "channels_available": any(r["channels_available"] for r in rows),
                "smoothings": list(compare.SMOOTHINGS), "palette": list(compare.PALETTE),
                "norm_hz_range": list(compare.NORM_HZ_RANGE), "norm_phon_range": list(compare.NORM_PHON_RANGE),
                "offset_range": compare.OFFSET_RANGE}

    def check_cap(self, cap) -> None:
        if cap is not None and len(self.set.curves) >= int(cap):
            raise ValueError(f"Compare holds up to {int(cap)} curves: remove one first.")

    def _add(self, ref: compare.CurveRef, m, cap):
        if self.set.find(ref) is None:
            self.check_cap(cap)
        ref = self.set.add(ref)
        self.loaded[ref.id] = m
        return ref

    def add_measurement(self, m, entry=None, cap=None) -> compare.CurveRef:
        return self._add(compare.ref_from_measurement(m, entry), m, cap)

    def add_target(self, curve: dict, m, cap=None) -> compare.CurveRef:
        return self._add(compare.ref_from_target(curve, m), m, cap)

    def add_local(self, m, cap=None) -> compare.CurveRef:
        return self._add(compare.ref_from_local(m), m, cap)

    def add_reference_target(self, curve: dict, m) -> compare.CurveRef:
        """A target curve as a reference (own list and cap; not a compared curve). Rig-conversion and delta
        curves are refused: they are the difference between two rigs, not something to aim at."""
        if target_curves.is_rig_conversion(curve["name"]) or target_curves.is_delta(curve["name"]):
            raise ValueError(f"'{curve['name']}' is a conversion / difference curve, not a target: it can't be a reference. "
                             "Use Load converter for rig conversions.")
        ref = self.set.add_reference(compare.ref_from_target(curve, m))
        self.loaded[ref.id] = m
        return ref

    def add_reference_measurement(self, m, entry=None) -> compare.CurveRef:
        """A measurement explicitly added "as reference"."""
        ref = self.set.add_reference(compare.ref_from_measurement(m, entry))
        self.loaded[ref.id] = m
        return ref

    def remove_reference(self, cid: str) -> None:
        self.set.remove_reference(cid)
        self.loaded.pop(cid, None)

    def patch(self, patch: dict) -> None:
        self.set.apply_patch(patch)

    def remove(self, cid: str) -> None:
        if self.set.get(cid) is None and self.set.get_ref(cid) is not None:
            return self.remove_reference(cid)
        self.set.remove(cid)
        self.loaded.pop(cid, None)

    def clear(self, keep_pinned: bool = True) -> int:
        n = self.set.clear(keep_pinned)
        self.loaded = {k: v for k, v in self.loaded.items() if self.set.get_any(k) is not None}   # references stay
        return n

    # -- drawing, export, sharing
    def render(self, points: int | None = 256, cap=None, rig_target=None) -> dict:
        """compare.render, with every curve resampled to `points` log-spaced frequencies (None: the 500-point grid).
        With `cap`, only the first `cap` curves are drawn and "truncated" says how many were left out."""
        cset, extra = self.set, 0
        if cap is not None and len(cset.curves) > int(cap):
            extra = len(cset.curves) - int(cap)
            cset = compare.CompareSet(self.set.curves[:int(cap)], self.set.norm, self.set.baseline_id,
                                      self.set.smoothing_oct, self.set.channel, self.set.references, self.set.tilt)
            if cset.baseline_id is not None and cset.get_any(cset.baseline_id) is None:
                cset.baseline_id = None
        out = compare.render(cset, self.loaded, rig_target)
        if points:
            out = compare.resample(out, points)
        out["truncated"] = extra
        return out

    def csv(self) -> str:
        return compare.to_csv(compare.render(self.set, self.loaded))

    def share(self) -> dict:
        return {"code": compare.encode_share(self.set), "squig_link": compare.squig_link(self.set)}

    def parse_share(self, text: str, cap=None):
        """(CompareSet, notes) from a SquigMatch code or a squig.link `?share=` link. Local files cannot travel and
        are dropped with a note; a link's names are looked up in the loaded index. Nothing is downloaded."""
        t = str(text).strip()
        if t.startswith(tuple(compare.SHARE_PREFIXES)):
            cset, notes = compare.decode_share(t), []
            for c in [c for c in cset.curves if c.kind == "local"]:
                cset.curves.remove(c)
                notes.append(f"'{c.label or c.name}' was a local file, which cannot be shared.")
            notes += compare.limit_curves(cset, cap)
            if cset.baseline_id is not None and cset.get_any(cset.baseline_id) is None:
                cset.baseline_id = None
            return cset, notes
        link = compare.parse_squig_link(t)
        if link is None:
            raise ValueError("Paste a SquigMatch share code (sm2:...) or a squig.link link that has ?share= in it.")
        site, names = link
        cset, notes = compare.CompareSet(), []
        limit = compare.SHARE_CURVES if cap is None else int(cap)
        if len(names) > limit:
            notes.append(f"Only the first {limit} of {len(names)} curves were kept.")
            names = names[:limit]
        for name in names:
            ref = self._resolve_name(site, name.strip())
            if ref is None:
                notes.append(f"'{name.strip()}' was not found in the loaded index for {site}")
            else:
                cset.add(ref)
        if not cset.curves:
            raise ValueError("None of the curves in that link could be found"
                             + ("." if any(s.index for s in self.sessions.values()) else ": load the IEM / headphone index first."))
        return cset, notes

    def _resolve_name(self, site: str, name: str):
        key = name.casefold()
        for s in self.sessions.values():
            for e in s.index:
                if compare.site_of(e.get("base_url", "")) != site:
                    continue
                for i, v in enumerate(e["variants"]):
                    if str(v["file"]).strip().casefold() == key or (i == 0 and e["model"].casefold() == key):
                        return compare.CurveRef(id="", kind="measurement", label=e.get("label") or e["model"],
                                                rig=e["rig"], base_url=e["base_url"], model=e["model"],
                                                variant=v.get("name", ""), file=str(v["file"]).strip(),
                                                reviewer=e.get("reviewer", ""))
        return None

    @staticmethod
    def fetch(ref: compare.CurveRef):
        """Blocking: the Measurement for a ref (no index needed). FileNotFoundError / OSError when it cannot be had."""
        with squig.untrusted():       # the address may come from a share code
            if ref.kind == "measurement":
                entry = compare.entry_from_ref(ref)
                return squig.download_measurement(entry, entry["variants"][0])
            if ref.kind == "target":
                return target_curves.download_curve(target_curves.curve_from_saved(
                    ref.name, ref.reviewer, ref.rig, ref.base_url, squig.KIND_IEM, ref.url))
        raise FileNotFoundError(f"'{ref.label or ref.name}' is a local file: add it again on this device.")

    @classmethod
    def fetch_all(cls, refs) -> tuple[dict, dict]:
        """Blocking: ({id: Measurement}, {id: error text}) for every ref, six at a time."""
        got, failed = {}, {}
        with ThreadPoolExecutor(max_workers=6) as pool:
            futures = {r.id: pool.submit(cls.fetch, r) for r in refs}
        for rid, f in futures.items():
            try:
                got[rid] = f.result()
            except Exception as e:  # noqa: BLE001 - one missing file must not lose the rest of the set
                failed[rid] = str(e) or type(e).__name__
        return got, failed

    def install(self, cset: compare.CompareSet, got: dict, failed: dict, cap=None, replace: bool = True) -> list[str]:
        """Make `cset` (with its downloaded `got`) the comparison, or (replace=False) add its curves to the current
        one. When replacing, curves that failed to download stay in the list (shown as missing). Returns notes."""
        notes = [f"'{r.label or r.name or r.model}' could not be loaded: {failed[r.id]}"
                 for r in cset.all_refs() if r.id in failed]
        if replace:
            if cap is not None and len(cset.curves) > int(cap):
                notes.append(f"Only the first {int(cap)} of {len(cset.curves)} curves were kept.")
                cset.curves = cset.curves[:int(cap)]
                if cset.baseline_id is not None and cset.get_any(cset.baseline_id) is None:
                    cset.baseline_id = None
            self.set, self.loaded = cset, {}
            for r in cset.all_refs():
                if r.id in got:
                    self.loaded[r.id] = got[r.id]
                    r.label = got[r.id].label
            return notes
        for r in cset.curves:
            m = got.get(r.id)
            if m is None:
                continue
            if self.set.find(r) is None:
                self.check_cap(cap)
            r.label = m.label
            r = self.set.add(r)
            self.loaded[r.id] = m
        for r in cset.references:            # references join the reference list (its own cap)
            m = got.get(r.id)
            if m is None:
                continue
            r.label = m.label
            try:
                r = self.set.add_reference(r)
            except ValueError as e:
                notes.append(str(e))
                break
            self.loaded[r.id] = m
        return notes

    # -- saved sets
    def sets_list(self) -> list:
        return self.store.list()

    def sets_save(self, name: str) -> dict:
        # the app's own copy of the working comparison: a save that was waiting while the engine restarted
        # must not put an empty list in its place
        if " ".join(str(name).split()).casefold() == "last comparison" and not self.set.all_refs():
            raise ValueError("There is nothing to save.")
        return self.store.save(name, self.set)

    def sets_delete(self, set_id: str) -> None:
        self.store.delete(set_id)

    # -- hand-off to Match
    def indexed(self, ref):
        if ref.kind == "measurement":
            for kind, session in self.sessions.items():
                found = compare.find_entry(session.index, ref)
                if found:
                    return kind, *found
        return None

    def stack_to_match(self, ids, kind, side):
        if not isinstance(ids, list) or len(set(ids)) < 2 or len(set(ids)) != len(ids):
            raise ValueError("Select two or more different measurements.")
        items = []
        for cid in ids:
            ref = self.set.get(cid)
            if ref is None or cid not in self.loaded:
                raise ValueError(f"{ref.label if ref else cid} is not loaded.")
            if ref.kind == "target":
                raise ValueError(f"{ref.label} is a target and cannot be stacked.")
            found = self.indexed(ref)
            actual = found[0] if found else ("headphone" if ref.rig == squig.HEADPHONE_RIG else
                                            "iem" if ref.kind == "measurement" else kind)
            if actual != kind:
                raise ValueError(f"{ref.label} belongs to a different measurement kind.")
            items.append(self.loaded[cid])
        return self.sessions[kind].add_measurements(side, items, replace=True, strict=True)

    def to_match(self, cid: str, kind: str, side: str) -> dict:
        """Put curve `cid` on `side` of the `kind` Session as a normal load. Returns {"label", "cleared"} (cleared: an
        EQ fitted for the previous pair was dropped). ValueError when it can't go there (a target curve as the
        source, a measurement from another rig than the side's stack...)."""
        ref = self.set.get_any(cid)
        if ref is None:
            raise ValueError(f"no curve {cid!r} in the comparison")
        m = self.loaded.get(cid)
        if m is None:
            raise ValueError(f"'{ref.label}' has not been downloaded.")
        if side not in SIDES:
            raise ValueError(f"unknown side {side!r}")
        s = self.sessions[kind]
        if ref.kind == "target":
            if side != "target":
                raise ValueError(f"A target curve can only be the target: pick a {s.noun} as the source.")
            curve = {"name": ref.name, "reviewer": ref.reviewer or m.reviewer, "rig": ref.rig or m.rig,
                     "base_url": ref.base_url,
                     "url": ref.url or (ref.base_url + urllib.parse.quote(m.file) if m.file else "")}
            return {"label": m.label, "cleared": s.set_target_curve(curve, m)}
        found = compare.find_entry(s.index, ref) if ref.kind == "measurement" else None
        if found is not None:
            return {"label": m.label, "cleared": s.set_side(side, found[0], found[1], False, [m])}
        out = s.add_measurements(side, [m], replace=True)
        if not out["added"]:
            raise ValueError(" ".join(out["notes"]) or f"Nothing was put on the {side}.")
        return {"label": m.label, "cleared": out["cleared"]}
