"""Compare: many curves on one graph, squig.link style (plan: docs/plans/squig-compare.md). Pure functions and small
dataclasses; no Qt, no network. The Windows tab and the Android bridge both build on this module.

What follows CrinGraph (github.com/mlochbaum/CrinGraph, graphtool.js, master as read 2026-12-05) is marked with the
line numbers of the source it was ported from:
  * channel average in linear amplitude          avgCurves L732-737, getAvg L738-742
  * channel imbalance "!"                         hasImbalance L743-755 (threshold: config.js max_channel_imbalance = 5)
  * phon normalisation                            loudness.py (find_offset L667-697)
  * baseline = every curve minus the baseline's   getBaseline L992-995
  * share link: names joined by "," with " " -> "_"   addPhonesToUrl L1037, reading it back L1522-1529
SquigMatch's own conventions: the default level match is the 300-3000 Hz band mean (what Match uses), and the
"Hz" mode puts every curve at 0 dB around that frequency (CrinGraph sets 60 dB at one point).
"""
from __future__ import annotations

import base64
import csv
import io
import json
import math
import re
import time
import urllib.parse
import uuid
import zlib
from contextlib import contextmanager
from dataclasses import dataclass, field, fields
from pathlib import Path

import numpy as np

from . import dsp, loudness, rigs, safe_file
from .dsp import FREQ_GRID

KINDS = ("measurement", "target", "local")
NORM_MODES = ("band", "hz", "phon")
CHANNELS = ("avg", "L", "R")
SMOOTHINGS = (0.0, 1 / 24, 1 / 12, 1 / 6, 1 / 3)     # octaves; 0 = off
NORM_BAND = (300.0, 3000.0)
NORM_HZ_RANGE = (20.0, 20000.0)
NORM_PHON_RANGE = (10.0, 100.0)
OFFSET_RANGE = 60.0
MAX_IMBALANCE_DB = 5.0       # config.js max_channel_imbalance
IMBALANCE_REF_POINTS = 480   # CrinGraph's grid (1/48 octave); its weights assume this many points
SHARE_PREFIX = "sm2:"        # sm2 adds references and tilt; sm1 codes still decode (no references, no tilt)
SHARE_VERSION = 2
SHARE_PREFIXES = {"sm1:": 1, "sm2:": 2}
MAX_REFERENCES = 4           # reference curves are a separate list: they do not count toward a curve cap
SHARE_MAX_BYTES = 1_000_000
SHARE_CURVES = 10            # most curves a share code or link brings in (the phone's Compare limit)

# Ten colours that stay apart from each other and readable on both a white and a near-black graph.
PALETTE = ("#E4572E", "#2E86DE", "#2BA84A", "#9B59B6", "#E0A100",
           "#17A2B8", "#E84393", "#8D6E3F", "#6C7A89", "#9AB800")
# Muted, so a reference reads as a ruler behind the real curves (always drawn dashed).
REF_PALETTE = ("#8A8F98", "#B08968", "#7F9C96", "#A78BA5")
_HEX = re.compile(r"^#[0-9a-fA-F]{6}$")

# ------------------------------------------------------------------------------------------
# Tilt: squig.link's "Preference Adjustments" for a target (tilt dB/oct, bass, treble, ear gain)
# ------------------------------------------------------------------------------------------
# Source: HarutoHiroki/PublicGraphTool, branch "squiglink-(main)" (the graph tool squig.link sites run), read 2026-12-05.
#   assets/js/graphtool.js  updateDF()  L1506-1527:
#     filters = [ LSQ 105 Hz  Q 0.707 gain=bass,   PK 2750 Hz Q 1 gain=ear,   HSQ 2500 Hz Q 0.42 gain=treble ]  (L1513-1517)
#     curve   = Equalizer.apply(raw target, filters)                                                          (L1518)
#     tilt    = + tilt * log2(f)  for every point (no pivot: the level is set afterwards by normalisation)   (L1520-1528)
#   assets/js/config.js L60-64: default bass shelf 8, tilt -0.8, ear 0, treble 0 (for "KEMAR DF"); the inputs have no
#     limits (steps 0.1 / 1 / 0.1 / 0.1, graphtool.js L103-115), the filter gain is clamped to +-40 dB (equalizer.js L52-54).
#   assets/js/tool_components/equalizer.js L49-93 (lowshelf / highshelf / peaking): the RBJ cookbook biquads with
#     alpha = sin(w0) / (2 Q), shelf term 2 sqrt(A) alpha, 48 kHz: identical to dsp.biquad_coeffs, so dsp.cascade_db is
#     used for the shelf / peak part. Filters whose gain is 0 are skipped (equalizer.js L205: `!f.gain`).
# SquigMatch's Match layer (prefs.py) differs on purpose: its tilt is four exportable shelves pivoting at 1 kHz,
# ear gain is Q 1.5 and treble a 4.5 kHz Q 0.707 shelf, because Match must export real PEQ filters. Compare only draws
# a curve, so it uses squig's exact formulas.
TILT_RANGES = {"tilt_db_oct": (-4.0, 4.0), "bass_db": (-15.0, 15.0), "treble_db": (-15.0, 15.0), "ear_db": (-10.0, 10.0)}
TILT_FILTERS = (("bass_db", "LSC", 105.0, 0.707), ("ear_db", "PK", 2750.0, 1.0), ("treble_db", "HSC", 2500.0, 0.42))


def default_tilt() -> dict:
    return {k: 0.0 for k in TILT_RANGES}


def clean_tilt(raw) -> dict:
    """A valid tilt dict from anything: unknown keys dropped, bad numbers 0, numbers clamped to TILT_RANGES."""
    out = default_tilt()
    if isinstance(raw, dict):
        for k, (lo, hi) in TILT_RANGES.items():
            v = _num(raw.get(k))
            if v is not None:
                out[k] = max(lo, min(hi, v))
    return out


def tilt_active(tilt: dict) -> bool:
    return any(abs(tilt.get(k, 0.0)) >= 0.005 for k in TILT_RANGES)


def tilt_response_db(tilt: dict, freqs=FREQ_GRID) -> np.ndarray:
    """What squig's updateDF adds to a target: bass / ear / treble filters, then tilt * log2(f)."""
    f = np.asarray(freqs, dtype=np.float64)
    flt = [dsp.PEQFilter(t, fc, float(tilt.get(k, 0.0)), q) for k, t, fc, q in TILT_FILTERS
           if abs(float(tilt.get(k, 0.0))) > 0.0]
    return dsp.cascade_db(flt, f) + float(tilt.get("tilt_db_oct", 0.0)) * np.log2(f)


def _signed(v: float) -> str:
    t = f"{abs(v):.1f}".rstrip("0").rstrip(".") or "0"
    return ("\u2212" if v < 0 else "+" if v > 0 else "") + t


def tilt_label(tilt: dict) -> str:
    """'tilt \u22120.8, bass +8' for the legend ('' when nothing is set)."""
    parts = []
    for key, name in (("tilt_db_oct", "tilt"), ("bass_db", "bass"), ("treble_db", "treble"), ("ear_db", "ear")):
        v = float(tilt.get(key, 0.0))
        if abs(v) >= 0.005:
            parts.append(f"{name} {_signed(v)}")
    return ", ".join(parts)



# ------------------------------------------------------------------------------------------
# The set
# ------------------------------------------------------------------------------------------

@dataclass
class CurveRef:
    """One curve in the list, with everything needed to find it again (a share code, a saved set).

    measurement: base_url + model (+ rig) find the index entry, `file` the variant, `variant` its name.
    target:      name + base_url (+ rig, reviewer, url) find the target curve.
    local:       name only (a local file cannot be found again on another device: it shows as missing)."""
    id: str
    kind: str = "measurement"
    label: str = ""
    colour: str = ""
    offset_db: float = 0.0
    hidden: bool = False
    pinned: bool = False
    rig: str = ""
    base_url: str = ""
    model: str = ""
    variant: str = ""
    file: str = ""
    name: str = ""
    reviewer: str = ""
    url: str = ""

    def identity(self):
        """What makes two refs the same curve (adding it twice is refused)."""
        if self.kind == "measurement":
            return ("measurement", self.base_url, self.file or self.model)
        if self.kind == "target":
            return ("target", self.base_url, self.name.casefold(), self.rig)
        return ("local", self.name)

    def to_dict(self) -> dict:
        return {f.name: getattr(self, f.name) for f in fields(self)}

    @staticmethod
    def from_dict(d) -> "CurveRef":
        """Lenient: bad values become defaults; a dict that is not a curve raises ValueError."""
        if not isinstance(d, dict) or not isinstance(d.get("id"), str) or not d["id"]:
            raise ValueError("a curve needs an id")
        kind = d.get("kind")
        if kind not in KINDS:
            raise ValueError(f"unknown curve kind {kind!r}")
        ref = CurveRef(id=d["id"][:64], kind=kind)
        for name in ("label", "rig", "base_url", "model", "variant", "file", "name", "reviewer", "url"):
            v = d.get(name, "")
            setattr(ref, name, v if isinstance(v, str) else "")
        ref.colour = d["colour"] if isinstance(d.get("colour"), str) and _HEX.match(d["colour"]) else ""
        ref.offset_db = _clamp_offset(d.get("offset_db"))
        ref.hidden = d.get("hidden") is True
        ref.pinned = d.get("pinned") is True
        return ref


def _num(v, default=None):
    if isinstance(v, bool) or not isinstance(v, (int, float)) or not math.isfinite(v):
        return default
    return float(v)


def _clamp_offset(v) -> float:
    v = _num(v, 0.0)
    return max(-OFFSET_RANGE, min(OFFSET_RANGE, v))


def default_norm() -> dict:
    return {"mode": "band", "hz": 500.0, "phon": loudness.DEFAULT_PHON}


def clean_norm(raw) -> dict:
    """A valid norm dict from anything (unknown mode or out-of-range numbers fall back / clamp)."""
    out = default_norm()
    if isinstance(raw, dict):
        if raw.get("mode") in NORM_MODES:
            out["mode"] = raw["mode"]
        for key, (lo, hi) in (("hz", NORM_HZ_RANGE), ("phon", NORM_PHON_RANGE)):
            v = _num(raw.get(key))
            if v is not None:
                out[key] = max(lo, min(hi, v))
    return out


def clean_smoothing(v) -> float:
    v = _num(v)
    if v is None:
        return 0.0
    return min(SMOOTHINGS, key=lambda s: abs(s - v)) if abs(v) <= 1 / 3 + 1e-9 else 0.0


@dataclass
class CompareSet:
    curves: list = field(default_factory=list)
    norm: dict = field(default_factory=default_norm)
    baseline_id: str | None = None
    smoothing_oct: float = 0.0
    channel: str = "avg"
    references: list = field(default_factory=list)   # target curves (or a measurement added "as reference"), drawn dashed
    tilt: dict = field(default_factory=default_tilt)  # squig-style tilt, applied to references and to target curves

    # -- access
    def get(self, cid: str) -> CurveRef | None:
        return next((c for c in self.curves if c.id == cid), None)

    def get_ref(self, cid: str) -> CurveRef | None:
        return next((c for c in self.references if c.id == cid), None)

    def get_any(self, cid) -> CurveRef | None:
        return self.get(cid) or self.get_ref(cid)

    def all_refs(self) -> list:
        """Compared curves, then references (the order series are drawn in)."""
        return list(self.curves) + list(self.references)

    def next_ref_colour(self) -> str:
        used = {c.colour.upper() for c in self.references}
        free = [c for c in REF_PALETTE if c.upper() not in used]
        return free[0] if free else REF_PALETTE[len(self.references) % len(REF_PALETTE)]

    def add_reference(self, ref: CurveRef) -> CurveRef:
        """Append a reference (only target curves or measurements; at most MAX_REFERENCES). One already there is
        returned instead. References have their own list, colours and cap, and `clear` leaves them alone."""
        if ref.kind not in ("target", "measurement"):
            raise ValueError("A reference must be a target curve or a measurement.")
        existing = next((c for c in self.references if c.identity() == ref.identity()), None)
        if existing is not None:
            return existing
        if len(self.references) >= MAX_REFERENCES:
            raise ValueError(f"Up to {MAX_REFERENCES} references: remove one first.")
        if not ref.id or self.get_any(ref.id) is not None:
            ref.id = uuid.uuid4().hex[:8]
        if not ref.colour:
            ref.colour = self.next_ref_colour()
        self.references.append(ref)
        return ref

    def remove_reference(self, cid: str) -> CurveRef:
        ref = self.get_ref(cid)
        if ref is None:
            raise ValueError(f"no reference {cid!r} in the comparison")
        self.references.remove(ref)
        if self.baseline_id == cid:
            self.baseline_id = None
        return ref

    def find(self, ref: CurveRef) -> CurveRef | None:
        return next((c for c in self.curves if c.identity() == ref.identity()), None)

    def next_colour(self) -> str:
        used = {c.colour.upper() for c in self.curves}
        free = [c for c in PALETTE if c.upper() not in used]
        return free[0] if free else PALETTE[len(self.curves) % len(PALETTE)]

    # -- editing
    def add(self, ref: CurveRef) -> CurveRef:
        """Append `ref` (a fresh id and the first unused colour are given when it has none). A curve that is
        already in the set is returned instead (ValueError would be rude: tapping a result twice is normal)."""
        existing = self.find(ref)
        if existing is not None:
            return existing
        if not ref.id or self.get_any(ref.id) is not None:
            ref.id = uuid.uuid4().hex[:8]
        if not ref.colour:
            ref.colour = self.next_colour()
        self.curves.append(ref)
        return ref

    def remove(self, cid: str) -> CurveRef:
        ref = self.get(cid)
        if ref is None:
            raise ValueError(f"no curve {cid!r} in the comparison")
        self.curves.remove(ref)
        if self.baseline_id == cid:
            self.baseline_id = None
        return ref

    def clear(self, keep_pinned: bool = True) -> int:
        """Remove every curve (pinned ones stay when `keep_pinned`). Returns how many were removed."""
        before = len(self.curves)
        self.curves = [c for c in self.curves if keep_pinned and c.pinned]
        if self.baseline_id is not None and self.get(self.baseline_id) is None:
            self.baseline_id = None
        return before - len(self.curves)

    def apply_patch(self, patch: dict) -> None:
        """Change settings and/or per-curve fields. Raises ValueError (nothing is changed) on anything invalid.
        Keys: norm {mode, hz, phon}, baseline_id (id of a curve or a reference, or null), smoothing_oct, channel,
        tilt {tilt_db_oct, bass_db, treble_db, ear_db} (any subset; "reset": true zeroes it) and
        curves / references: {id: {colour, offset_db, hidden, pinned, label}}."""
        if not isinstance(patch, dict):
            raise ValueError("the change must be an object")
        new = {}
        if "norm" in patch:
            n = patch["norm"]
            if not isinstance(n, dict):
                raise ValueError("norm must be an object")
            if "mode" in n and n["mode"] not in NORM_MODES:
                raise ValueError(f"unknown normalisation {n['mode']!r}")
            for key, (lo, hi) in (("hz", NORM_HZ_RANGE), ("phon", NORM_PHON_RANGE)):
                if key in n and (_num(n[key]) is None or not lo <= n[key] <= hi):
                    raise ValueError(f"norm {key} must be a number from {lo:g} to {hi:g}")
            new["norm"] = {**self.norm, **{k: (float(v) if k != "mode" else v) for k, v in n.items()
                                           if k in ("mode", "hz", "phon")}}
        if "baseline_id" in patch:
            b = patch["baseline_id"]
            if b is not None and self.get_any(b) is None:
                raise ValueError(f"baseline: no curve {b!r} in the comparison")
            new["baseline_id"] = b
        if "smoothing_oct" in patch:
            v = _num(patch["smoothing_oct"])
            if v is None or not any(abs(v - s) < 1e-6 for s in SMOOTHINGS):
                raise ValueError("smoothing must be 0, 1/24, 1/12, 1/6 or 1/3 octave")
            new["smoothing_oct"] = min(SMOOTHINGS, key=lambda s: abs(s - v))
        if "channel" in patch:
            if patch["channel"] not in CHANNELS:
                raise ValueError(f"channel must be one of {', '.join(CHANNELS)}")
            new["channel"] = patch["channel"]
        if "tilt" in patch:
            t = patch["tilt"]
            if not isinstance(t, dict):
                raise ValueError("tilt must be an object")
            cur = dict(self.tilt)
            if t.get("reset") is True:
                cur = default_tilt()
            for k, (lo, hi) in TILT_RANGES.items():
                if k in t:
                    v = _num(t[k])
                    if v is None or not lo <= v <= hi:
                        raise ValueError(f"{k} must be a number from {lo:g} to {hi:g}")
                    cur[k] = v
            new["tilt"] = cur
        edits = {}
        for group, lookup in (("curves", self.get), ("references", self.get_ref)):
            for cid, ch in (patch.get(group) or {}).items():
                if lookup(cid) is None:
                    raise ValueError(f"no {'reference' if group == 'references' else 'curve'} {cid!r} in the comparison")
                if not isinstance(ch, dict):
                    raise ValueError("a curve change must be an object")
                edits[cid] = self._clean_curve_edit(ch)
        for key, v in new.items():
            setattr(self, key, v)
        for cid, e in edits.items():
            for key, v in e.items():
                setattr(self.get_any(cid), key, v)

    @staticmethod
    def _clean_curve_edit(ch: dict) -> dict:
        e = {}
        if "colour" in ch:
            if not (isinstance(ch["colour"], str) and _HEX.match(ch["colour"])):
                raise ValueError("colour must look like #RRGGBB")
            e["colour"] = ch["colour"]
        if "offset_db" in ch:
            v = _num(ch["offset_db"])
            if v is None or abs(v) > OFFSET_RANGE:
                raise ValueError(f"offset must be a number within \u00b1{OFFSET_RANGE:g} dB")
            e["offset_db"] = v
        for key in ("hidden", "pinned"):
            if key in ch:
                if not isinstance(ch[key], bool):
                    raise ValueError(f"{key} must be true or false")
                e[key] = ch[key]
        if "label" in ch:
            if not isinstance(ch["label"], str):
                raise ValueError("label must be text")
            e["label"] = ch["label"][:200]
        return e

    # -- (de)serialisation
    def to_dict(self) -> dict:
        return {"curves": [c.to_dict() for c in self.curves], "norm": dict(self.norm), "baseline_id": self.baseline_id,
                "smoothing_oct": self.smoothing_oct, "channel": self.channel,
                "references": [c.to_dict() for c in self.references], "tilt": dict(self.tilt)}

    @staticmethod
    def from_dict(d) -> "CompareSet":
        """Lenient reader for saved sets and share codes: bad curves are dropped, bad settings defaulted.
        Raises ValueError only when `d` is not an object."""
        if not isinstance(d, dict):
            raise ValueError("a comparison must be an object")
        s = CompareSet(norm=clean_norm(d.get("norm")), smoothing_oct=clean_smoothing(d.get("smoothing_oct")),
                       channel=d.get("channel") if d.get("channel") in CHANNELS else "avg", tilt=clean_tilt(d.get("tilt")))
        seen = set()
        for raw in d.get("curves") if isinstance(d.get("curves"), list) else []:
            try:
                ref = CurveRef.from_dict(raw)
            except ValueError:
                continue
            if ref.id in seen:
                continue
            seen.add(ref.id)
            s.curves.append(ref)
            if not ref.colour:
                ref.colour = s.next_colour()    # "" is not in the palette, so this ref does not count itself
        for raw in d.get("references") if isinstance(d.get("references"), list) else []:
            try:
                ref = CurveRef.from_dict(raw)
            except ValueError:
                continue
            if ref.kind == "local" or ref.id in seen or len(s.references) >= MAX_REFERENCES:
                continue
            seen.add(ref.id)
            s.references.append(ref)
            if not ref.colour:
                ref.colour = s.next_ref_colour()
        b = d.get("baseline_id")
        s.baseline_id = b if isinstance(b, str) and s.get_any(b) is not None else None
        return s


# ------------------------------------------------------------------------------------------
# Building refs and finding them again
# ------------------------------------------------------------------------------------------

def ref_from_measurement(m, entry: dict | None = None, new_id: str = "") -> CurveRef:
    """A ref for a downloaded Measurement (and the index entry it came from, when known)."""
    return CurveRef(id=new_id, kind="measurement", label=m.label, rig=m.rig, base_url=m.base_url,
                    model=m.model or (entry or {}).get("model", ""), variant=m.variant, file=m.file,
                    reviewer=m.reviewer)


def ref_from_target(curve: dict, m=None) -> CurveRef:
    """A ref for a target-curve index entry (target_curves.py dict) and, when downloaded, its Measurement."""
    ref = CurveRef(id="", kind="target", label=curve.get("label") or curve["name"], rig=curve.get("rig", ""),
                   base_url=curve.get("base_url", ""), name=curve["name"], reviewer=curve.get("reviewer", ""),
                   url=curve.get("url", ""))
    if m is not None:   # the site it was actually downloaded from can differ from the index entry's main one
        ref.label, ref.rig, ref.base_url, ref.reviewer, ref.file = m.label, m.rig, m.base_url, m.reviewer, m.file
    return ref


def ref_from_local(m) -> CurveRef:
    return CurveRef(id="", kind="local", label=m.label, rig=m.rig or "unknown", name=m.model)


def entry_from_ref(ref: CurveRef) -> dict:
    """An index entry rebuilt from a measurement ref: enough for squig.download_measurement, so a saved set or a share
    code loads without the index being loaded."""
    return {"model": ref.model, "brand": "", "short": ref.model, "reviewer": ref.reviewer, "rig": ref.rig,
            "base_url": ref.base_url, "variants": [{"name": ref.variant or "Default", "file": ref.file or ref.model}],
            "label": ref.label}


def find_entry(index, ref: CurveRef):
    """(index entry, variant position) for a measurement ref, or None when the index lacks it. Matches the same
    site and model (and rig), then the variant by its file, then by its name."""
    from . import squig
    key = squig.model_key(ref.model)
    cands = [e for e in index if e.get("base_url") == ref.base_url and squig.model_key(e["model"]) == key
             and (not ref.rig or e.get("rig") == ref.rig)]
    for e in cands:
        for i, v in enumerate(e["variants"]):
            if ref.file and str(v["file"]).strip() == ref.file:
                return e, i
    for e in cands:
        for i, v in enumerate(e["variants"]):
            if v.get("name") == ref.variant:
                return e, i
    return (cands[0], 0) if cands else None


# ------------------------------------------------------------------------------------------
# Channels, level, smoothing, baseline
# ------------------------------------------------------------------------------------------

def linear_mean_db(curves) -> np.ndarray:
    """CrinGraph avgCurves (graphtool.js L732-737): 20*log10(mean(10^(dB/20))), the average in amplitude."""
    a = np.asarray([np.asarray(c, dtype=np.float64) for c in curves])
    return 20.0 * np.log10(np.mean(10.0 ** (a / 20.0), axis=0))


def _side(name) -> str:
    return name[0] if isinstance(name, str) and name[:1] in ("L", "R") else ""


def channel_view(channels_db, names, which: str = "avg", spl=None):
    """(dB curve, channels_available) for the L / R / average view of one measurement.

    "avg": the linear-amplitude mean over every file (left, right and all seatings), CrinGraph's average.
    "L" / "R": the linear mean of that side's files. channels_available is True only when both a left and a right
    file exist; otherwise the one curve there is (or `spl`, the stored dB mean, when the files were not kept) is
    returned for every `which`."""
    if which not in CHANNELS:
        raise ValueError(f"unknown channel view {which!r}")
    if not channels_db:
        if spl is None:
            raise ValueError("no curve")
        return np.asarray(spl, dtype=np.float64), False
    names = list(names) if names and len(names) == len(channels_db) else [""] * len(channels_db)
    sides = [_side(n) for n in names]
    available = "L" in sides and "R" in sides
    if len(channels_db) == 1:
        return np.asarray(channels_db[0], dtype=np.float64), False
    if which == "avg" or not available:
        return linear_mean_db(channels_db), available
    return linear_mean_db([c for c, s in zip(channels_db, sides) if s == which]), True


def normalise(db, valid=None, mode: str = "band", hz: float = 500.0, phon: float = loudness.DEFAULT_PHON) -> np.ndarray:
    """The curve with its level set by `mode`:
    "band": the 300-3000 Hz mean is 0 dB (what Match does; `valid` limits the mean to measured points);
    "hz":   the level around `hz` (1/3 octave) is 0 dB;
    "phon": CrinGraph's loudness mode: the curve is shifted until its ISO 226 loudness is `phon` (so levels stay
            near the phon value, e.g. 60), see loudness.find_offset."""
    y = np.asarray(db, dtype=np.float64)
    if mode == "band":
        return y - dsp.band_mean(y, *NORM_BAND, valid=valid)
    if mode == "hz":
        return y - dsp.level_at(y, float(hz))
    if mode == "phon":
        return y + loudness.find_offset(FREQ_GRID, y, float(phon))
    raise ValueError(f"unknown normalisation {mode!r}")


def apply_baseline(series: list, baseline_id) -> list:
    """Every series minus the baseline's curve (graphtool.js getBaseline L992-995), so the baseline is 0 dB.
    Returns new dicts; an id that is not in `series` (or None) returns copies unchanged."""
    base = next((s for s in series if s["id"] == baseline_id), None)
    out = []
    for s in series:
        s = dict(s)
        if base is not None:
            s["db"] = np.asarray(s["db"], dtype=np.float64) - np.asarray(base["db"], dtype=np.float64)
        out.append(s)
    return out


def imbalance(left, right, freqs=FREQ_GRID, threshold: float = MAX_IMBALANCE_DB) -> dict:
    """CrinGraph's channel-imbalance check (graphtool.js hasImbalance L743-755): the difference L - R is weighted by
    1 / (50 * sqrt(1 + (f / 10 kHz)^6)) (it matters less above 10 kHz), accumulated with the best-run rule (Kadane:
    the running sum restarts at 0, for left-louder and right-louder separately), and flagged when a run exceeds
    `threshold` (config.js max_channel_imbalance, 5).

    CrinGraph's 1/50 assumes its 480-point grid; the weights here are scaled by 480 / len(freqs) so the answer
    does not depend on how many points the grid has.

    Returns {"flag", "worst_db" (mean |L - R| over the worst run), "lo_hz", "hi_hz" (that run), "score"}."""
    f = np.asarray(freqs, dtype=np.float64)
    diff = np.asarray(left, dtype=np.float64) - np.asarray(right, dtype=np.float64)
    w = (IMBALANCE_REF_POINTS / f.size) / (50.0 * np.sqrt(1.0 + (f / 1e4) ** 6))
    d = diff * w
    s = [0.0, 0.0]
    start = [0, 0]
    best, best_lo, best_hi, best_sign = 0.0, 0, 0, 0
    for i, di in enumerate(d):
        for j, step in ((0, di), (1, -di)):
            if s[j] <= 0.0:
                start[j] = i
            s[j] = max(s[j] + step, 0.0)
            if s[j] > best:
                best, best_lo, best_hi, best_sign = s[j], start[j], i, j
    if best <= 0.0:
        return {"flag": False, "worst_db": 0.0, "lo_hz": None, "hi_hz": None, "score": 0.0}
    region = np.abs(diff[best_lo:best_hi + 1])
    return {"flag": bool(best > threshold), "worst_db": float(np.mean(region)), "lo_hz": float(f[best_lo]),
            "hi_hz": float(f[best_hi]), "score": float(best)}


# ------------------------------------------------------------------------------------------
# Rendering
# ------------------------------------------------------------------------------------------

def _round(a) -> list:
    return [round(float(v), 3) if math.isfinite(v) else None for v in a]


def _spread(v: np.ndarray) -> tuple[float, float]:
    """(low, high) of one curve, ignoring the outermost 1 % of points on each side when there are enough of them:
    a stray point (some squig files end on a bogus value, e.g. 48 dB below the rest at 20 kHz) must not squash
    the whole graph. The curve is still drawn there; it just runs off the edge."""
    if v.size >= 100:
        lo, hi = np.percentile(v, [1.0, 99.0])
        return float(lo), float(hi)
    return float(v.min()), float(v.max())


def _nice_range(arrays, pad=3.0, step=5.0, min_span=30.0):
    vals = [np.asarray(a)[np.isfinite(a)] for a in arrays]
    vals = [v for v in vals if v.size]
    if not vals:
        return -15.0, 15.0
    spreads = [_spread(v) for v in vals]
    lo, hi = min(a for a, _b in spreads) - pad, max(b for _a, b in spreads) + pad
    if hi - lo < min_span:
        mid = (hi + lo) / 2
        lo, hi = mid - min_span / 2, mid + min_span / 2
    return math.floor(lo / step) * step, math.ceil(hi / step) * step


def _symmetric_range(arrays, step=3.0, min_lim=6.0):
    m = max([max(abs(x) for x in _spread(np.asarray(a)[np.isfinite(a)])) for a in arrays if np.isfinite(a).any()] + [0.0])
    lim = max(min_lim, math.ceil((m + 1.0) / step) * step)
    return -lim, lim


def _loaded_parts(item):
    """(spl, valid, channels_db, channel_names, rig) of a Measurement or a bare dB array on FREQ_GRID."""
    if isinstance(item, np.ndarray) or isinstance(item, (list, tuple)):
        spl = np.asarray(item, dtype=np.float64)
        return spl, np.ones(spl.size, bool), None, None, ""
    return (np.asarray(item.spl, dtype=np.float64), np.asarray(item.valid), getattr(item, "channels_db", None),
            getattr(item, "channel_names", None), item.rig)


_CONVERTIBLE = {"711", "5128"}


def render(cset: CompareSet, loaded: dict, rig_target: str | None = None) -> dict:
    """Everything a graph needs, JSON-ready.

    `loaded` maps curve id -> Measurement (or a dB array on dsp.FREQ_GRID, for targets); references are looked up the
    same way. Curves with no entry are listed in "missing" and not drawn. Per curve: the channel view, rig conversion
    (only between 711 and 5128 and only with a compensation curve installed, as in Match), the tilt (target curves and
    references only), level normalisation, smoothing (display only), then the per-curve offset; then, if a baseline is
    set, every curve minus the baseline's.

    Rigs: a *target* curve never raises a warning and is never refused: converted when it is 711 / 5128 and a converter
    is installed, otherwise shown as it is with a one-line "note". Only measurement-vs-measurement across rigs warns.

    Result: {"freqs": [500 Hz values], "series": [{"id","label","colour","dashed","kind","db","hidden","pinned",
    "rig","offset_db","channels_available","imbalance","reference","tilt","converted","note"}], "y_range": [lo, hi],
    "y_center", "baseline_id", "rig_warning", "rig_target", "notes", "missing": [ids]}. `imbalance` is None unless both
    channels exist; `tilt` is the label of the tilt applied to that curve ("" when none); `converted` is e.g.
    "711\u21925128" when the rig converter was applied."""
    parts, missing = {}, []
    for ref in cset.all_refs():
        item = loaded.get(ref.id)
        if item is None:
            missing.append(ref.id)
        else:
            parts[ref.id] = _loaded_parts(item)
    rig_of = {cid: (p[4] or next(c.rig for c in cset.all_refs() if c.id == cid)) for cid, p in parts.items()}
    shown = [c for c in cset.all_refs() if c.id in parts]
    is_target = {c.id: c.kind == "target" for c in shown}
    known = [rig_of[c.id] for c in shown if not is_target[c.id] and rig_of[c.id] and rig_of[c.id] != "unknown"]
    if rig_target is None:
        base_rig = rig_of.get(cset.baseline_id) if cset.baseline_id in parts else None
        if base_rig and base_rig != "unknown":
            rig_target = base_rig
        elif known:
            rig_target = known[0]
        else:       # nothing but targets: the first target's rig is as good as any
            tr = [rig_of[c.id] for c in shown if rig_of[c.id] and rig_of[c.id] != "unknown"]
            rig_target = tr[0] if tr else None
    comp_ok = rigs.compensation_available()
    norm = cset.norm
    tilt_on = tilt_active(cset.tilt)
    tilt_curve = tilt_response_db(cset.tilt) if tilt_on else None
    tilt_text = tilt_label(cset.tilt) if tilt_on else ""
    ref_ids = {c.id for c in cset.references}
    notes: list[str] = []
    series = []
    for ref in shown:
        spl, valid, chans, names, _rig = parts[ref.id]
        if ref.kind == "measurement" and ref.id not in ref_ids:
            db, avail = channel_view(chans, names, cset.channel, spl)
        elif ref.kind == "measurement":
            db, avail = (channel_view(chans, names, cset.channel, spl) if chans else (spl, False))
            avail = False
        else:
            db, avail = spl, False
        converted, note = "", ""
        r = rig_of[ref.id]
        if rig_target and r not in ("", "unknown", rig_target):
            if comp_ok and {r, rig_target} <= _CONVERTIBLE:
                db = db + rigs.compensation_db(r, rig_target)
                converted = f"{r}\u2192{rig_target}"
            elif is_target[ref.id]:
                note = f"{ref.name or ref.label} is a {r} target; shown as-is on {rig_target} measurements."
                notes.append(note)
        legend = ref.label
        if is_target[ref.id] and tilt_curve is not None:
            db = db + tilt_curve
            legend = f"{ref.name or ref.label} ({tilt_text})"
        db = normalise(db, valid, norm["mode"], norm["hz"], norm["phon"])
        if cset.smoothing_oct > 0:
            db = dsp.smooth_octave(db, cset.smoothing_oct)
        db = db + ref.offset_db
        if valid is not None and np.shape(valid) == np.shape(db):
            db = np.where(valid, db, np.nan)       # unmeasured points are not drawn (as in Match)
        imb = None
        if ref.kind == "measurement" and avail:
            sides = [_side(n) for n in names]
            imb = imbalance(linear_mean_db([c for c, s in zip(chans, sides) if s == "L"]),
                            linear_mean_db([c for c, s in zip(chans, sides) if s == "R"]))
        is_ref = ref.id in ref_ids
        series.append({"id": ref.id, "label": legend, "colour": ref.colour, "dashed": is_ref or ref.kind == "target",
                       "kind": ref.kind, "db": db, "hidden": ref.hidden, "pinned": ref.pinned, "rig": r,
                       "offset_db": ref.offset_db, "channels_available": bool(avail), "imbalance": imb,
                       "reference": is_ref, "tilt": tilt_text if (is_target[ref.id] and tilt_curve is not None) else "",
                       "converted": converted, "note": note})
    if cset.baseline_id is not None and any(s["id"] == cset.baseline_id for s in series):
        series = apply_baseline(series, cset.baseline_id)
        baseline = cset.baseline_id
    else:
        baseline = None
    visible = [s["db"] for s in series if not s["hidden"]] or [s["db"] for s in series]
    if baseline is not None:
        lo, hi = _symmetric_range(visible) if visible else (-6.0, 6.0)
        centre = 0.0
    else:
        centre = float(norm["phon"]) if norm["mode"] == "phon" else 0.0
        lo, hi = _nice_range(visible) if visible else (centre - 15.0, centre + 15.0)
    return {"freqs": _round(FREQ_GRID), "series": [{**s, "db": _round(s["db"])} for s in series],
            "y_range": [lo, hi], "y_center": centre, "baseline_id": baseline,
            "rig_warning": _rig_warning(list(dict.fromkeys(known)), rig_target, comp_ok), "rig_target": rig_target,
            "notes": list(dict.fromkeys(notes)), "missing": missing}


def resample(result: dict, points: int) -> dict:
    """The render result with every curve on `points` log-spaced frequencies from 20 Hz to 20 kHz."""
    points = max(2, int(points))
    freqs = np.geomspace(FREQ_GRID[0], FREQ_GRID[-1], points)
    lg_new, lg_old = np.log2(freqs), np.log2(np.asarray(result["freqs"], dtype=np.float64))
    out = dict(result, freqs=_round(freqs))
    out["series"] = [dict(s, db=_round(np.interp(lg_new, lg_old, np.asarray([np.nan if v is None else v for v in s["db"]]))))
                     for s in result["series"]]
    return out


def _rig_warning(rig_list, target, comp_ok) -> str:
    if len(rig_list) < 2:
        return ""
    names = " and ".join(rig_list)
    if comp_ok and set(rig_list) <= {"711", "5128"}:
        return f"Curves from different rigs ({names}): converted to {target} with the approximate rig compensation."
    why = ("no compensation curve is installed" if set(rig_list) <= {"711", "5128"}
           else "there is no correction between these rigs")
    return f"Curves from different rigs ({names}) are shown as measured: {why}. Treat differences above 2 kHz with care."


# ------------------------------------------------------------------------------------------
# CSV
# ------------------------------------------------------------------------------------------

def csv_grid() -> np.ndarray:
    """1/48-octave frequencies from 20 Hz up to 20 kHz (479 rows)."""
    k = np.arange(0, int(math.floor(48 * math.log2(1000.0) + 1e-9)) + 1)
    return 20.0 * 2.0 ** (k / 48.0)


def to_csv(result: dict) -> str:
    """`frequency_hz,<label>...` then one row per 1/48 octave, visible curves only, as the graph shows them."""
    shown = [s for s in result["series"] if not s["hidden"]]
    grid = csv_grid()
    lg = np.log2(np.asarray(result["freqs"], dtype=np.float64))
    cols = [np.interp(np.log2(grid), lg, np.asarray([np.nan if v is None else v for v in s["db"]])) for s in shown]
    buf = io.StringIO()
    w = csv.writer(buf, lineterminator="\n")
    w.writerow(["frequency_hz"] + [s["label"] for s in shown])
    for i, f in enumerate(grid):
        w.writerow([f"{f:.2f}"] + ["" if not math.isfinite(c[i]) else f"{c[i]:.2f}" for c in cols])
    return buf.getvalue()


# ------------------------------------------------------------------------------------------
# Sharing: a SquigMatch code (self-contained, no server) and squig.link ?share= links
# ------------------------------------------------------------------------------------------

def encode_share(cset: CompareSet) -> str:
    """`sm2:` + base64url(zlib(JSON)). Round-trips every field of every CurveRef, the references, the tilt and the settings."""
    raw = json.dumps({"v": SHARE_VERSION, "set": cset.to_dict()}, ensure_ascii=False, separators=(",", ":"))
    return SHARE_PREFIX + base64.urlsafe_b64encode(zlib.compress(raw.encode("utf-8"), 9)).decode("ascii").rstrip("=")


def decode_share(text: str) -> CompareSet:
    """Inverse of encode_share. Raises ValueError (message for people) for anything that is not a SquigMatch code."""
    t = "".join(str(text).split())
    prefix = next((p for p in SHARE_PREFIXES if t.startswith(p)), None)
    if prefix is None:
        raise ValueError("That is not a SquigMatch share code (it should start with sm2:).")
    body = t[len(prefix):]
    try:
        packed = base64.urlsafe_b64decode(body + "=" * (-len(body) % 4))
        d = zlib.decompressobj()
        raw = d.decompress(packed, SHARE_MAX_BYTES)
        if d.unconsumed_tail:
            raise ValueError("too large")
        data = json.loads(raw.decode("utf-8"))
        if not isinstance(data, dict) or data.get("v") != SHARE_PREFIXES[prefix]:
            newer = True
        else:
            return CompareSet.from_dict(data.get("set"))
    except (ValueError, zlib.error, UnicodeDecodeError, OverflowError, RecursionError) as e:
        raise ValueError("The share code is damaged or incomplete.") from e
    raise ValueError("This share code is from a newer version of SquigMatch.")


def limit_curves(cset: "CompareSet", cap=None) -> list[str]:
    """Cut a shared set to the curve limit (before anything is downloaded). Returns the note to show, if any."""
    limit = SHARE_CURVES if cap is None else int(cap)
    total = len(cset.curves)
    if total <= limit:
        return []
    cset.curves = cset.curves[:limit]
    if cset.baseline_id is not None and cset.get_any(cset.baseline_id) is None:
        cset.baseline_id = None
    return [f"Only the first {limit} of {total} curves were kept."]


def site_of(base_url: str) -> str:
    """'https://x.squig.link/data/' -> 'https://x.squig.link/' (what a share link starts from)."""
    return base_url[:-len("data/")] if base_url.endswith("data/") else base_url


def squig_link(cset: CompareSet, index=None) -> str | None:
    """`<site>/?share=Name_1,Name_2`, the link a CrinGraph site opens (graphtool.js L1037: file names joined with
    commas, spaces turned into underscores, encodeURI). Only when every measurement curve is on one site; targets
    on that site go in too, targets elsewhere and local files are left out (they cannot be named on that site).
    None when the measurement curves span several sites or there are none. `index` is reserved (unused).

    Caveat: the site reads "_" back as a space (L1522-1529), so a file name that really contains an underscore
    cannot be told apart from one with a space: such a link may not find that curve. Nothing can fix it from here."""
    ms = [c for c in cset.curves if c.kind == "measurement" and c.base_url and (c.file or c.model)]
    if not ms or len({site_of(c.base_url) for c in ms}) != 1:
        return None
    site = site_of(ms[0].base_url)
    names = [c.file or c.model for c in ms]
    for c in cset.curves:
        if c.kind == "target" and c.base_url and site_of(c.base_url) == site and (c.file or c.name):
            names.append(re.sub(r"\.txt$", "", c.file, flags=re.I) if c.file else c.name)
    joined = ",".join(names).replace(" ", "_")
    return site + "?share=" + urllib.parse.quote(joined, safe=";/?:@&=+$,-_.!~*'()#")


def parse_squig_link(text: str):
    """(site, [names]) from a CrinGraph link with `?share=`, read the way graphtool.js does (L1522-1529: underscores
    to spaces, then decodeURIComponent, then split on commas). None when it is not such a link."""
    t = str(text).strip()
    if "share=" not in t or not re.match(r"^https?://", t, re.I):
        return None
    head, _q, query = t.partition("?")
    share = re.search(r"(?:^|[?&])share=([^&#]*)", "?" + query)
    if not share:
        return None
    names = [n for n in urllib.parse.unquote(share.group(1).replace("_", " ")).split(",") if n.strip()]
    return (head if head.endswith("/") else head + "/"), names


# ------------------------------------------------------------------------------------------
# Saved sets
# ------------------------------------------------------------------------------------------

STORE_VERSION = 1
NAME_MAX = 120
LAST_SET_NAME = "Last comparison"     # the new app keeps its open comparison under this name (CompareDtos.kt)
EARLIER = " (earlier app)"


def store_path():
    from . import squig
    return squig.CONFIG_DIR / "compare-sets.json"


def _parse_sets(raw: bytes) -> list:
    data = safe_file.parse_json(raw)
    if not isinstance(data, dict) or not isinstance(data.get("sets"), list):
        raise ValueError("not a compare-sets file")
    return data["sets"]


def _good_sets(raw_sets: list) -> list[dict]:
    out = []
    for e in raw_sets:
        if (isinstance(e, dict) and isinstance(e.get("id"), str) and isinstance(e.get("name"), str)
                and e["name"].strip() and isinstance(e.get("set"), dict)):
            try:
                CompareSet.from_dict(e["set"])
            except ValueError:
                continue
            out.append({"id": e["id"], "name": e["name"][:NAME_MAX], "created": _num(e.get("created"), 0.0),
                        "updated": _num(e.get("updated"), 0.0), "set": e["set"]})
    return out


class SetStore:
    """Named comparison sets in one JSON file (CONFIG_DIR/compare-sets.json), handled as safe_file says: each change
    locks and re-reads, a damaged file is moved to `.bak`, one that can't be read is left alone (OSError with a
    message). Entries that fail validation are skipped."""

    WHAT = "your saved comparisons"

    def __init__(self, path=None):
        self.path = Path(path) if path is not None else store_path()

    def _read(self) -> list[dict]:
        try:
            raw = safe_file.read_bytes(self.path)
        except OSError as e:
            raise OSError(f"Could not read {self.WHAT} ({e.strerror or e}).") from None
        if raw is None:
            return []
        try:
            return _good_sets(_parse_sets(raw))
        except ValueError:
            with safe_file.editing(self.path, self.WHAT, _parse_sets) as (sets, _raw):
                return _good_sets(sets or [])

    @contextmanager
    def _change(self):
        """(sets, write) on the file as it is now."""
        with safe_file.editing(self.path, self.WHAT, _parse_sets) as (found, raw):
            sets = _good_sets(found or [])

            def write(new: list[dict]):
                if found is not None and len(sets) < len(found):
                    try:
                        safe_file.keep_copy(self.path, raw)
                    except OSError as e:
                        raise OSError(f"Could not keep a copy of {self.WHAT} ({e.strerror or e}); not saving over "
                                      "them.") from None
                data = json.dumps({"version": STORE_VERSION, "sets": new}, ensure_ascii=False)
                safe_file.save(self.path, self.WHAT, data.encode("utf-8"))
            yield sets, write

    @staticmethod
    def _name(name) -> str:
        n = " ".join(str(name).split())[:NAME_MAX]
        if not n:
            raise ValueError("Give the set a name.")
        return n

    def list(self) -> list[dict]:
        """[{id, name, created, updated, curves}] newest first."""
        return [{"id": e["id"], "name": e["name"], "created": e["created"], "updated": e["updated"],
                 "curves": len(e["set"].get("curves", []))} for e in sorted(self._read(), key=lambda e: -e["updated"])]

    def save(self, name: str, cset: CompareSet) -> dict:
        """Save under `name` (a set with the same name, ignoring case, is replaced). Returns its list row."""
        name = self._name(name)
        with self._change() as (sets, write):
            now = time.time()
            old = next((e for e in sets if e["name"].casefold() == name.casefold()), None)
            entry = {"id": old["id"] if old else uuid.uuid4().hex[:10], "name": name,
                     "created": old["created"] if old else now, "updated": now, "set": cset.to_dict()}
            write([e for e in sets if e is not old] + [entry])
        return {"id": entry["id"], "name": name, "created": entry["created"], "updated": now,
                "curves": len(cset.curves)}

    def merge(self, raw: bytes) -> tuple[int, int]:
        """Add another file's sets with their dates; one whose name is taken by a different set gets a new name.
        (how many were new, how many could not be read); ValueError when it isn't a sets file."""
        entries = _parse_sets(raw)
        good = _good_sets(entries)
        return self._merge(good), len(entries) - len(good)

    def merge_last(self, cset: CompareSet) -> int:
        """Bring in the comparison that was open in the Qt app: the new app opens it, unless it has its own."""
        now = time.time()
        return self._merge([{"id": uuid.uuid4().hex[:10], "name": LAST_SET_NAME, "created": now, "updated": now,
                             "set": cset.to_dict()}], last=True)

    def _merge(self, new: list[dict], last: bool = False) -> int:
        if not new:
            return 0
        with self._change() as (sets, write):
            here = {e["name"].casefold(): CompareSet.from_dict(e["set"]).to_dict() for e in sets}
            ids = {e["id"] for e in sets}
            out = list(sets)
            for e in new:
                content = CompareSet.from_dict(e["set"]).to_dict()
                base, name, n = e["name"], e["name"], 1
                if not last and base.casefold() == LAST_SET_NAME.casefold():     # not shown under that name
                    name = base + EARLIER
                while name.casefold() in here and here[name.casefold()] != content:
                    tail = EARLIER if n == 1 else f"{EARLIER[:-1]} {n})"
                    name, n = base[:NAME_MAX - len(tail)] + tail, n + 1
                if name.casefold() in here:
                    continue
                here[name.casefold()] = content
                sid = e["id"] if e["id"] not in ids else uuid.uuid4().hex[:10]
                ids.add(sid)
                out.append({**e, "id": sid, "name": name})
            if len(out) > len(sets):
                write(out)
            return len(out) - len(sets)

    def load(self, set_id: str) -> CompareSet:
        e = next((e for e in self._read() if e["id"] == set_id), None)
        if e is None:
            raise ValueError("That saved comparison no longer exists.")
        return CompareSet.from_dict(e["set"])

    def delete(self, set_id: str) -> None:
        with self._change() as (sets, write):
            keep = [e for e in sets if e["id"] != set_id]
            if len(keep) == len(sets):
                raise ValueError("That saved comparison no longer exists.")
            write(keep)

    def rename(self, set_id: str, name: str) -> dict:
        name = self._name(name)
        with self._change() as (sets, write):
            e = next((e for e in sets if e["id"] == set_id), None)
            if e is None:
                raise ValueError("That saved comparison no longer exists.")
            if any(o is not e and o["name"].casefold() == name.casefold() for o in sets):
                raise ValueError(f"There is already a saved comparison called '{name}'.")
            e["name"], e["updated"] = name, time.time()
            write(sets)
        return {"id": e["id"], "name": name, "created": e["created"], "updated": e["updated"],
                "curves": len(e["set"].get("curves", []))}
