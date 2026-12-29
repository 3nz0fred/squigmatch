"""Manual parametric EQ: the model behind the EQ editor on PC and Android (spec: docs/manual-eq.md, Model).

No Qt and no UI. A ManualEq is an ordered list of up to MAX_BANDS Bands plus a preamp. Bypassed bands
(enabled=False) stay in the list and in the text exports (as OFF lines) but are left out of every curve and
of to_filters(). Each change is an undo step: a snapshot of (preamp, bands) taken before the change.
"""
from __future__ import annotations

import math
import re
from dataclasses import dataclass, replace

from . import dsp

MAX_BANDS = 12
MAX_UNDO = 100
FC_RANGE = (20.0, 20000.0)  # Hz
GAIN_RANGE = (-30.0, 30.0)  # dB
Q_RANGE = (0.1, 30.0)
PREAMP_RANGE = (-30.0, 0.0)  # dB; the preamp slider's range
BAND_TYPES = ("PK", "LSC", "HSC")
_FIELD_LIMITS = {"fc": FC_RANGE, "gain": GAIN_RANGE, "q": Q_RANGE}
_BAND_FIELDS = ("type", "fc", "gain", "q", "enabled")

# Spelling accepted on input -> the three types the model and the DSP know.
TYPE_ALIASES = {"PK": "PK", "PEQ": "PK", "LS": "LSC", "LSC": "LSC", "LSQ": "LSC",
                "HS": "HSC", "HSC": "HSC", "HSQ": "HSC"}

_NUM = r"[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?"
_PREAMP_RE = re.compile(rf"^preamp\s*:\s*({_NUM})\s*(?:db)?$", re.IGNORECASE)
_FILTER_RE = re.compile(r"^filter\s*\d*\s*:\s*(.*)$", re.IGNORECASE)


TOP_HZ = 16000.0      # above this a peak is mostly chasing the measuring rig (see optimizer.MAX_OUT_MAX_FREQ_HZ)
TOP_WEIGHT = 0.1      # ...so it ranks as a tenth of its size when bands have to be dropped


def audible_strength(f) -> float:
    """How much a filter matters when bands must be dropped: |gain|, with a peak above TOP_HZ counted at a tenth
    (a -25 dB notch at 19.6 kHz used to outrank every audible band and fill a device with ±12 dB cuts)."""
    weak = getattr(f, "type", "PK") == "PK" and float(f.fc) > TOP_HZ
    return abs(float(f.gain)) * (TOP_WEIGHT if weak else 1.0)


def strongest_filters(filters, limit: int = MAX_BANDS) -> list:
    """At most `limit` filters: the ones that matter most (audible_strength), back in their original order."""
    filters = list(filters)
    if len(filters) <= limit:
        return filters
    keep = set(sorted(range(len(filters)), key=lambda i: -audible_strength(filters[i]))[:limit])
    return [f for i, f in enumerate(filters) if i in keep]


@dataclass
class Band:
    type: str
    fc: float
    gain: float
    q: float
    enabled: bool = True


def q_for_octaves(octaves: float) -> float:
    """The Q of a peak whose bandwidth is `octaves` wide (clamped to Q_RANGE): 1 octave -> 1.41."""
    k = 2.0 ** max(1e-6, float(octaves))
    return min(Q_RANGE[1], max(Q_RANGE[0], math.sqrt(k) / (k - 1.0)))


# The 12 fixed set points "Add band" fills, band 1 to band 12 (Hz), and how close another band may be before a
# set point counts as taken (1/6 octave).
SET_POINTS = (20.0, 32.0, 63.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 12000.0, 16000.0)
COLLIDE_OCTAVES = 1.0 / 6.0


def next_set_point(fcs) -> float | None:
    """The lowest set point with no band within COLLIDE_OCTAVES of it, or None when every one is taken."""
    fcs = [float(f) for f in fcs if float(f) > 0]
    for sp in SET_POINTS:
        if all(abs(math.log2(sp / f)) >= COLLIDE_OCTAVES for f in fcs):
            return sp
    return None


def _round_sig(x: float, digits: int) -> float:
    return float(f"{x:.{digits}g}")


def spread_bands(n: int) -> list:
    """n flat, enabled peaks spread evenly on a log scale across 20 Hz..20 kHz, low to high: the centres of n equal
    log segments, rounded to 2 significant figures (3 when that would make two the same), each with the Q of a
    filter one segment wide."""
    n = int(n)
    if n <= 0:
        return []
    lo, hi = math.log10(FC_RANGE[0]), math.log10(FC_RANGE[1])
    seg = (hi - lo) / n
    centres = [10.0 ** (lo + seg * (k + 0.5)) for k in range(n)]
    for digits in (2, 3, 4, 6):
        fcs = [_clamp(_round_sig(f, digits), FC_RANGE, "fc") for f in centres]
        if len(set(fcs)) == n:
            break
    q = round(q_for_octaves(seg * math.log2(10.0)), 2)
    return [Band("PK", fc, 0.0, q, True) for fc in fcs]


def canonical_type(name) -> str:
    """'PEQ' -> 'PK', 'LSQ' -> 'LSC', 'hs' -> 'HSC'. Anything else raises ValueError."""
    key = str(name).strip().upper()
    if key not in TYPE_ALIASES:
        raise ValueError(f"unknown filter type {name!r}")
    return TYPE_ALIASES[key]


def _number(value, name: str) -> float:
    try:
        v = float(value)
    except (TypeError, ValueError):
        raise ValueError(f"{name} must be a number, got {value!r}") from None
    if not math.isfinite(v):
        raise ValueError(f"{name} must be a finite number, got {value!r}")
    return v


def _clamp(value, limits, name: str) -> float:
    lo, hi = limits
    return min(hi, max(lo, _number(value, name)))


def _clean_field(name: str, value):
    if name == "type":
        return canonical_type(value)
    if name == "enabled":
        return bool(value)
    if name in _FIELD_LIMITS:
        return _clamp(value, _FIELD_LIMITS[name], name)
    raise ValueError(f"unknown band field {name!r} (use one of {', '.join(_BAND_FIELDS)})")


def _clean(band: Band) -> Band:
    return Band(canonical_type(band.type), _clamp(band.fc, FC_RANGE, "fc"), _clamp(band.gain, GAIN_RANGE, "gain"),
                _clamp(band.q, Q_RANGE, "q"), bool(band.enabled))


class ManualEq:
    def __init__(self, bands=(), preamp: float = 0.0):
        cleaned = [_clean(b) for b in bands]
        if len(cleaned) > MAX_BANDS:
            raise ValueError(f"a manual EQ holds at most {MAX_BANDS} bands (got {len(cleaned)})")
        self.bands: list[Band] = cleaned
        self.preamp: float = _clamp(preamp, PREAMP_RANGE, "preamp")
        self._undo: list = []
        self._redo: list = []
        self._depth = 0
        self._txn_before = None

    # ------------------------------------------------------------------ undo / redo
    def _snapshot(self):
        return (self.preamp, tuple(replace(b) for b in self.bands))

    def _restore(self, snap) -> None:
        preamp, bands = snap
        self.preamp = preamp
        self.bands = [replace(b) for b in bands]

    def _commit(self, before) -> None:
        self._undo.append(before)
        del self._undo[:-MAX_UNDO]
        self._redo.clear()

    def _edit(self, fn, *args):
        """Run one change. Outside begin/end it is one undo step, unless it changed nothing."""
        if self._depth:
            return fn(*args)
        before = self._snapshot()
        result = fn(*args)
        if self._snapshot() != before:
            self._commit(before)
        return result

    def begin_change(self) -> None:
        """Start a change that may be many small edits (a drag). Nested calls are counted."""
        if self._depth == 0:
            self._txn_before = self._snapshot()
        self._depth += 1

    def end_change(self) -> None:
        """Finish the change started by begin_change(); it becomes one undo step if anything changed."""
        if self._depth == 0:
            raise RuntimeError("end_change() without begin_change()")
        self._depth -= 1
        if self._depth == 0:
            before, self._txn_before = self._txn_before, None
            if self._snapshot() != before:
                self._commit(before)

    def undo(self) -> bool:
        if self._depth or not self._undo:
            return False
        self._redo.append(self._snapshot())
        del self._redo[:-MAX_UNDO]
        self._restore(self._undo.pop())
        return True

    def redo(self) -> bool:
        if self._depth or not self._redo:
            return False
        self._undo.append(self._snapshot())
        del self._undo[:-MAX_UNDO]
        self._restore(self._redo.pop())
        return True

    def forget_history(self) -> None:
        """Nothing to undo or redo: the EQ as it is now is where the user starts."""
        self._undo.clear()
        self._redo.clear()

    @property
    def can_undo(self) -> bool:
        return bool(self._undo)

    @property
    def can_redo(self) -> bool:
        return bool(self._redo)

    # ------------------------------------------------------------------ editing
    def _check(self, i) -> int:
        i = int(i)
        if not 0 <= i < len(self.bands):
            raise IndexError(f"no band {i} (the EQ has {len(self.bands)})")
        return i

    def _do_add(self, band: Band) -> int:
        if len(self.bands) >= MAX_BANDS:
            raise ValueError(f"a manual EQ holds at most {MAX_BANDS} bands")
        self.bands.append(_clean(band))
        return len(self.bands) - 1

    def add(self, fc: float, type: str = "PK", gain: float = 0.0, q: float = 1.0, enabled: bool = True) -> int:
        """Append a band; returns its index. Raises ValueError when the EQ already has MAX_BANDS bands."""
        return self._edit(self._do_add, Band(type, fc, gain, q, enabled))

    def insert_sorted(self, fc: float, type: str = "PK", gain: float = 0.0, q: float = 1.0,
                      enabled: bool = True) -> int:
        """Add a band just before the first band with a higher frequency (so a list ordered by frequency stays
        ordered; the other bands keep their order). Returns its index. ValueError at MAX_BANDS bands."""
        return self._edit(self._do_insert_sorted, Band(type, fc, gain, q, enabled))

    def _do_insert_sorted(self, band: Band) -> int:
        if len(self.bands) >= MAX_BANDS:
            raise ValueError(f"a manual EQ holds at most {MAX_BANDS} bands")
        band = _clean(band)
        i = next((k for k, b in enumerate(self.bands) if b.fc > band.fc), len(self.bands))
        self.bands.insert(i, band)
        return i

    def remove(self, i) -> None:
        self._edit(self._do_remove, i)

    def _do_remove(self, i) -> None:
        del self.bands[self._check(i)]

    def duplicate(self, i) -> int:
        """Insert a copy of band i just after it; returns the copy's index."""
        return self._edit(self._do_duplicate, i)

    def _do_duplicate(self, i) -> int:
        i = self._check(i)
        if len(self.bands) >= MAX_BANDS:
            raise ValueError(f"a manual EQ holds at most {MAX_BANDS} bands")
        self.bands.insert(i + 1, replace(self.bands[i]))
        return i + 1

    def move(self, i, fc=None, gain=None) -> None:
        """Drag: set frequency and/or gain of band i (clamped). Band order is unchanged; see sort()."""
        self._edit(self._do_move, i, fc, gain)

    def _do_move(self, i, fc, gain) -> None:
        i = self._check(i)
        if fc is not None:
            self._set(i, "fc", fc)
        if gain is not None:
            self._set(i, "gain", gain)

    def set_field(self, i, name: str, value):
        """Set one of type / fc / gain / q / enabled. Numbers are clamped; returns the stored value."""
        return self._edit(self._set, i, name, value)

    def _set(self, i, name: str, value):
        i = self._check(i)
        v = _clean_field(name, value)
        setattr(self.bands[i], name, v)
        return v

    def bypass(self, i, bypassed: bool = True) -> None:
        self._edit(self._set, i, "enabled", not bypassed)

    def set_preamp(self, value: float) -> float:
        return self._edit(self._set_preamp, value)

    def _set_preamp(self, value) -> float:
        self.preamp = _clamp(value, PREAMP_RANGE, "preamp")
        return self.preamp

    def sort(self) -> None:
        """Order the bands by frequency (stable)."""
        self._edit(self._do_sort)

    def _do_sort(self) -> None:
        self.bands.sort(key=lambda b: b.fc)

    def flatten(self) -> None:
        """Every band to 0 dB (frequencies and Q kept)."""
        self._edit(self._do_flatten)

    def _do_flatten(self) -> None:
        for b in self.bands:
            b.gain = 0.0

    def reset(self) -> None:
        """No bands, preamp 0 dB."""
        self._edit(self._do_reset)

    def _do_reset(self) -> None:
        self.bands = []
        self.preamp = 0.0

    def full_reset(self) -> None:
        """Keep the number of bands but reset all of them: flat enabled peaks spread evenly across the audible range
        (spread_bands), low to high, and the preamp to 0 dB. One undo step."""
        self._edit(self._do_full_reset)

    def _do_full_reset(self) -> None:
        self.bands = spread_bands(len(self.bands))
        self.preamp = 0.0

    # ------------------------------------------------------------------ curves
    def to_filters(self) -> list:
        """The enabled bands as PEQFilters: what the rest of SquigMatch (listening, exports) consumes."""
        return [dsp.PEQFilter(b.type, b.fc, b.gain, b.q) for b in self.bands if b.enabled]

    def response_db(self, freqs=dsp.FREQ_GRID):
        """Magnitude (dB) of the enabled bands, without the preamp."""
        return dsp.cascade_db(self.to_filters(), freqs)

    def band_response_db(self, i, freqs=dsp.FREQ_GRID):
        """Magnitude (dB) of band i alone, enabled or not (for highlighting a band)."""
        b = self.bands[self._check(i)]
        return dsp.cascade_db([dsp.PEQFilter(b.type, b.fc, b.gain, b.q)], freqs)

    def curve_peak_db(self) -> float:
        """Highest point of the enabled curve from DC to Nyquist, without the preamp."""
        return dsp.peak_gain_db(self.to_filters())

    def peak_db(self) -> float:
        return self.curve_peak_db() + self.preamp

    def clipping_over_db(self) -> float:
        return max(0.0, self.peak_db())

    def avoid_clipping(self) -> float:
        """Set the preamp to minus the curve's highest point, rounded down to 0.1 dB; returns the new preamp."""
        return self._edit(self._do_avoid)

    def _do_avoid(self) -> float:
        target = -(self.curve_peak_db() - 0.001)  # +5.0 gives -5.0, not -5.1 for a hair of rounding
        rounded = math.floor(target * 10.0) / 10.0
        self.preamp = min(PREAMP_RANGE[1], max(PREAMP_RANGE[0], rounded))
        return self.preamp

    # ------------------------------------------------------------------ text
    def to_apo_text(self, header_lines=()) -> str:
        """Equalizer APO format. Bypassed bands are written as OFF lines."""
        return self._text(header_lines, q_digits=3)

    def to_autoeq_text(self) -> str:
        """AutoEq ParametricEQ.txt layout (Q with two decimals, AutoEq-style header)."""
        return self._text(("AutoEq ParametricEQ format, written by SquigMatch",), q_digits=2)

    def _text(self, header_lines, q_digits: int) -> str:
        lines = [f"# {h}" for h in header_lines]
        lines.append(f"Preamp: {self.preamp:.2f} dB")
        for i, b in enumerate(self.bands, start=1):
            state = "ON" if b.enabled else "OFF"
            lines.append(f"Filter {i}: {state} {b.type} Fc {b.fc:g} Hz Gain {b.gain:.2f} dB Q {b.q:.{q_digits}f}")
        return "\n".join(lines) + "\n"

    @classmethod
    def from_text(cls, text: str):
        """Read an Equalizer APO / AutoEq ParametricEQ text. Returns (ManualEq, warnings).

        Accepts 'Preamp: -5.8 dB', 'Filter 1: ON PK Fc 105 Hz Gain 4.1 dB Q 0.70', 'Filter: ...', the types
        LS/LSC/LSQ, HS/HSC/HSQ, PK/PEQ, OFF lines (bypassed bands), '#' comments, CRLF and extra spaces.
        Decimals must use a dot. Unknown filter types and unreadable lines are skipped and reported.
        """
        bands: list[Band] = []
        warnings: list[str] = []
        preamp = None
        for n, raw in enumerate(str(text).replace("﻿", "").splitlines(), start=1):
            line = raw.split("#", 1)[0].strip()
            if not line:
                continue
            m = _PREAMP_RE.match(line)
            if m:
                value = float(m.group(1))
                if not PREAMP_RANGE[0] <= value <= PREAMP_RANGE[1]:
                    warnings.append(f"line {n}: preamp {value:g} dB limited to {PREAMP_RANGE[0]:g}..{PREAMP_RANGE[1]:g} dB")
                preamp = _clamp(value, PREAMP_RANGE, "preamp")
                continue
            if line.lower().startswith("preamp"):
                warnings.append(f"line {n}: preamp not read (use a dot for decimals), skipped")
                continue
            m = _FILTER_RE.match(line)
            if not m:
                if line.lower().startswith("graphiceq"):
                    warnings.append(f"line {n}: GraphicEQ lines are not read here, skipped")
                else:
                    warnings.append(f"line {n}: not understood, skipped: {line[:60]}")
                continue
            band = _parse_filter(n, m.group(1), warnings)
            if band is None:
                continue
            bands.append(band)
        if len(bands) > MAX_BANDS:
            dropped = len(bands) - MAX_BANDS
            warnings.append(f"{len(bands)} bands found, more than {MAX_BANDS}: kept the {MAX_BANDS} strongest "
                            f"(largest gain) and dropped {dropped}")
            bands = strongest_filters(bands)
        if preamp is None and not bands and not warnings:
            warnings.append("no preamp or filters found")
        return cls(bands, 0.0 if preamp is None else preamp), warnings

    # ------------------------------------------------------------------ bridges
    @classmethod
    def from_filters(cls, filters, preamp: float = 0.0):
        """A fitted EQ (PEQFilters) as an editable one. A fit with more than MAX_BANDS filters (placebo mode) keeps
        the MAX_BANDS with the largest gain, in frequency order; see strongest_filters()."""
        return cls([Band(f.type, f.fc, f.gain, f.q) for f in strongest_filters(filters)], preamp)

    def to_dict(self) -> dict:
        return {"preamp": self.preamp,
                "bands": [{"type": b.type, "fc": b.fc, "gain": b.gain, "q": b.q, "enabled": b.enabled}
                          for b in self.bands]}

    @classmethod
    def from_dict(cls, d: dict, capped: bool = True):
        """`capped=False` takes more than MAX_BANDS bands: for writing out a preset that holds them, not editing."""
        # A field left out takes the Android app's default (EqBandDto): a serializer may omit default values.
        bands = [Band(str(b.get("type", "PK")), float(b.get("fc", 1000.0)), float(b.get("gain", 0.0)),
                      float(b.get("q", 1.0)), bool(b.get("enabled", True)))
                 for b in d.get("bands", [])]
        if capped:
            return cls(bands, float(d.get("preamp", 0.0)))
        eq = cls([], float(d.get("preamp", 0.0)))
        eq.bands = [_clean(b) for b in bands]
        return eq


def _value_after(rest: str, key: str, default, n: int):
    """The number after a keyword ('Fc 105', 'Gain -4.1'); `default` when absent. ValueError when malformed."""
    m = re.search(rf"\b{key}\s+({_NUM})(?![\d.,])", rest, re.IGNORECASE)
    if m:
        return _number(m.group(1), key)
    if re.search(rf"\b{key}\s+\S", rest, re.IGNORECASE):
        raise ValueError(f"{key} value not read (use a dot for decimals)")
    return default


def _parse_filter(n: int, body: str, warnings: list):
    """'ON PK Fc 105 Hz Gain 4.1 dB Q 0.70' -> Band, or None (with a warning) when the line can't be used."""
    tokens = body.split()
    enabled = True
    if tokens and tokens[0].upper() in ("ON", "OFF"):
        enabled = tokens[0].upper() == "ON"
        tokens = tokens[1:]
    if not tokens:
        warnings.append(f"line {n}: no filter type, skipped")
        return None
    try:
        ftype = canonical_type(tokens[0])
    except ValueError:
        warnings.append(f"line {n}: unknown filter type {tokens[0]!r}, skipped")
        return None
    rest = " ".join(tokens[1:])
    try:
        fc = _value_after(rest, "Fc", None, n)
        gain = _value_after(rest, "Gain", 0.0, n)
        # Shelves without a Q are 0.707 in Equalizer APO's own default; peaking stays 1.0.
        q = _value_after(rest, "Q", 0.707 if ftype in ("LSC", "HSC") else 1.0, n)
    except ValueError as e:
        warnings.append(f"line {n}: {e}, skipped")
        return None
    if fc is None:
        warnings.append(f"line {n}: no Fc (frequency), skipped")
        return None
    for label, value, limits in (("Fc", fc, FC_RANGE), ("Gain", gain, GAIN_RANGE), ("Q", q, Q_RANGE)):
        if not limits[0] <= value <= limits[1]:
            warnings.append(f"line {n}: {label} {value:g} limited to {limits[0]:g}..{limits[1]:g}")
    return Band(ftype, _clamp(fc, FC_RANGE, "Fc"), _clamp(gain, GAIN_RANGE, "Gain"), _clamp(q, Q_RANGE, "Q"), enabled)
