"""Schema-2 device entries: what a v2 catalogue entry says about a DAC, and how drivers and the fitter use it.

A v2 entry carries the schema-1 fields of its family (walkplay `scheme`, fiio `report_id`/`users`/..., ktmicro
`base`/`regs`) plus a device description that is the same for every family:

    name, vid, pid, tokens, family, status ("supported" | "planned"), reason (planned only)
    bands, filters ("PK" "LSC" "HSC" "LPQ" "HPQ" "BP" "AP"), gain [lo, hi], shelf_gain [lo, hi],
    q [lo, hi], shelf_q [lo, hi], freq [lo, hi], preamp [lo, hi], preamp_step, preamp_writable, slots,
    tested (["developer", "test rig", "community"] or ["untested"]), verified, note, quirks {name: value}

and is turned into a `Spec`. `apply(info, spec)` then overrides the limits of the DeviceInfo the family built, so the
fit path (DeviceProfile, service.fit_for_device, plan_fit) and the drivers see the same numbers.

Quirks are named, opt-in corrections for what a DAC really does (see QUIRKS). Drivers apply them to the values they
put on the wire (`encode_band`) and undo them on what they read (`decode_band`), so everything above the driver
(fitting, comparing a read-back with what was written) works in the user's terms: the shelf Q the user set, the
frequency the user set. Everything here is hostile input: unknown quirk names and out-of-range values raise ValueError.
"""
from __future__ import annotations

import dataclasses
import math
from dataclasses import dataclass, field, replace

from ..devices import DeviceProfile
from . import catalogue
from .model import DeviceInfo, HwBand

FILTERS = ("PK", "LSC", "HSC", "LPQ", "HPQ", "BP", "AP")
SHELF_TYPES = ("LSC", "HSC")
TESTED = ("developer", "test rig", "community", "untested")
STATUSES = ("supported", "planned")
PLANNED_FAMILIES = ("moondrop_freedsp1",)
SUPPORTED_FAMILIES = ("walkplay", "fiio", "ktmicro", "moondrop", "qudelix")
PREAMP_STEPS = (0.1, 0.5, 1.0)

_ALL = frozenset(SUPPORTED_FAMILIES)


@dataclass(frozen=True)
class Quirk:
    kind: str                 # "scale" | "bool" | "int" | "num"
    lo: float = 0.0
    hi: float = 0.0
    families: frozenset = _ALL
    what: str = ""


QUIRKS = {
    "shelf_q_scale": Quirk("scale", families=_ALL, what="write a shelf's Q times this, so the shelf plays as set"),
    "peak_q_scale": Quirk("scale", families=_ALL, what="write a PEAK's Q times this, so the peak plays as set"),
    "shelf_gain_scale": Quirk("scale", families=_ALL, what="write a shelf's gain times this (0.5: the DAC plays "
                                                          "shelves at twice the stored gain)"),
    "freq_scale": Quirk("scale", families=_ALL, what="write every frequency times this (0.5: the DAC works out its "
                                                    "filters as if the stream ran at 24 kHz, we assume 48 kHz)"),
    "fill_bands": Quirk("bool", families=frozenset({"fiio", "walkplay", "ktmicro", "moondrop"}),
                        what="the DAC always holds `bands` bands: pad a shorter profile with flat 0 dB bands "
                             "(walkplay, ktmicro and moondrop drivers always do)"),
    "write_pacing_ms": Quirk("int", 0, 2000, _ALL, "wait this long after every band write"),
    "fs_hz": Quirk("int", 8000, 384000, frozenset({"walkplay"}), "design the filters for this sample rate"),
    "preamp_read_only": Quirk("bool", families=frozenset({"walkplay"}),
                              what="the pre-gain can't be written: a profile is sent only when its pre-gain "
                                   "equals the one the DAC reports"),
    "preamp_must_equal": Quirk("num", -30.0, 30.0, _ALL, "the pre-gain is fixed at this value and can't be written"),
    "no_preamp": Quirk("bool", families=_ALL, what="the DAC has no pre-gain: it is 0 dB and is never written"),
    "preamp_offset_db": Quirk("num", -30.0, 30.0, frozenset({"fiio"}),
                              "the pre-gain register holds the pre-gain plus this many dB (JA11: +12): added on "
                              "write, taken off again on read"),
    "hs_via_ls_preamp": Quirk("bool", families=frozenset({"walkplay"}),
                              what="the DSP has no high shelf: a high shelf is written as a low shelf with the gain "
                                   "negated, and its gain (whole dB) is added to the pre-gain"),
}
SCALE_RANGE = (0.25, 4.0)


def _is_num(v) -> bool:
    return catalogue._is_num(v)


def parse_quirks(raw, family: str, planned: bool = False) -> dict:
    """{name: value} of the quirks that are switched on. ValueError for an unknown name, a wrong type, a value out
    of range, or a quirk the family's drivers don't implement (planned devices have no driver: any known name)."""
    if raw is None:
        return {}
    if not isinstance(raw, dict) or len(raw) > 16:
        raise ValueError("'quirks' must be an object of quirk names")
    out = {}
    for name, v in raw.items():
        q = QUIRKS.get(name)
        if q is None:
            raise ValueError(f"unknown quirk {str(name)[:40]!r}")
        if not planned and family not in q.families:
            raise ValueError(f"quirk '{name}' isn't implemented for {family}")
        if q.kind == "bool":
            if not isinstance(v, bool):
                raise ValueError(f"quirk '{name}' must be true or false")
            if v:
                out[name] = True
            continue
        if q.kind == "scale":
            if not _is_num(v) or not SCALE_RANGE[0] <= v <= SCALE_RANGE[1] or v <= 0:
                raise ValueError(f"quirk '{name}' must be a number from {SCALE_RANGE[0]:g} to {SCALE_RANGE[1]:g}")
            if v != 1.0:
                out[name] = float(v)
            continue
        if q.kind == "int":
            if not catalogue._is_int(v) or not q.lo <= v <= q.hi:
                raise ValueError(f"quirk '{name}' must be a whole number from {q.lo:g} to {q.hi:g}")
            out[name] = int(v)
            continue
        if not _is_num(v) or not q.lo <= v <= q.hi:
            raise ValueError(f"quirk '{name}' must be a number from {q.lo:g} to {q.hi:g}")
        out[name] = float(v)
    return out


@dataclass(frozen=True)
class Spec:
    name: str
    family: str
    status: str
    reason: str
    vid: int
    pid: int
    tokens: tuple
    bands: int
    filters: tuple
    gain: tuple
    shelf_gain: tuple | None
    q: tuple
    shelf_q: tuple | None
    freq: tuple
    preamp: tuple
    preamp_step: float
    preamp_writable: bool
    slots: int
    tested: tuple
    verified: bool
    note: str
    quirks: dict = field(default_factory=dict, compare=False)

    @property
    def planned(self) -> bool:
        return self.status == "planned"


def _opt_range(entry: dict, key: str, lo: float, hi: float):
    if entry.get(key) is None:
        return None
    return catalogue.get_range(entry, key, lo, hi, None)


def parse_spec(entry: dict) -> Spec:
    """The family-independent part of a v2 entry, validated. ValueError with the reason when it isn't valid."""
    c = catalogue.common(entry)
    family = entry.get("family")
    status = catalogue.get_choice(entry, "status", STATUSES, "supported")
    planned = status == "planned"
    if planned:
        if family not in PLANNED_FAMILIES:
            raise ValueError(f"a planned device needs a family from {', '.join(PLANNED_FAMILIES)}")
    elif family not in SUPPORTED_FAMILIES:
        raise ValueError(f"unknown family {family!r}" if isinstance(family, str) else "missing 'family'")
    reason = entry.get("reason", "")
    if planned and (not isinstance(reason, str) or not 1 <= len(reason.strip()) <= 300 or not reason.isprintable()):
        raise ValueError("a planned device needs a 'reason' of 1 to 300 characters")
    if not planned:
        reason = ""
    filters = entry.get("filters", ["PK", "LSC", "HSC"])
    if (not isinstance(filters, list) or not 1 <= len(filters) <= len(FILTERS) or len(set(map(str, filters))) != len(filters)
            or not all(f in FILTERS for f in filters)):
        raise ValueError(f"'filters' must be a list of {', '.join(FILTERS)}")
    tested = entry.get("tested", ["untested"])
    if (not isinstance(tested, list) or not 1 <= len(tested) <= len(TESTED) or len(set(map(str, tested))) != len(tested)
            or not all(t in TESTED for t in tested) or ("untested" in tested and len(tested) > 1)):
        raise ValueError(f"'tested' must be a list from {', '.join(TESTED)} ('untested' stands alone)")
    gain = catalogue.get_range(entry, "gain", -30.0, 30.0, (-12.0, 12.0))
    q = catalogue.get_range(entry, "q", 0.05, 128.0, (0.1, 10.0))
    freq = catalogue.get_range(entry, "freq", 1.0, 24000.0, (20.0, 20000.0))
    shelf_gain = _opt_range(entry, "shelf_gain", -30.0, 30.0)
    shelf_q = _opt_range(entry, "shelf_q", 0.05, 128.0)
    preamp = catalogue.get_range(entry, "preamp", -80.0, 30.0, (0.0, 0.0), allow_equal=True)
    step = entry.get("preamp_step", 0.1)
    if not _is_num(step) or step not in PREAMP_STEPS:
        raise ValueError("'preamp_step' must be 0.1, 0.5 or 1.0")
    quirks = parse_quirks(entry.get("quirks"), family, planned)
    slots = catalogue.get_int(entry, "slots", 1, 20, 1)
    return Spec(name=c["name"], family=family, status=status, reason=reason.strip() if planned else "",
                vid=c["vid"], pid=c["pid"], tokens=c["tokens"], bands=catalogue.get_int(entry, "bands", 1, 32, 10),
                filters=tuple(filters), gain=gain, shelf_gain=shelf_gain, q=q, shelf_q=shelf_q, freq=freq,
                preamp=preamp, preamp_step=float(step), preamp_writable=catalogue.get_bool(entry, "preamp_writable", True),
                slots=slots, tested=tuple(tested), verified=c["verified"], note=c["note"], quirks=quirks)


def require_types(spec: Spec, allowed) -> None:
    bad = [t for t in spec.filters if t not in allowed]
    if bad:
        raise ValueError(f"{spec.family} can't store {', '.join(bad)} filters")


# ---------------------------------------------------------------------------------------------- applying a spec
def _preamp(spec: Spec) -> tuple[tuple, bool, float | None]:
    """(range, writable, fixed value or None) once the preamp quirks are taken into account."""
    q = spec.quirks
    if "preamp_must_equal" in q:
        v = q["preamp_must_equal"]
        return (v, v), False, v
    if q.get("no_preamp"):
        return (0.0, 0.0), False, 0.0
    if q.get("preamp_read_only"):
        return spec.preamp, False, None
    return spec.preamp, spec.preamp_writable, None


def apply(info: DeviceInfo, spec: Spec) -> DeviceInfo:
    """`info` (built by a family from the entry's own fields) with the limits, filter types, pre-gain and quirks of
    the v2 `spec`."""
    pre, writable, fixed = _preamp(spec)
    p = info.profile
    note = info.note
    if spec.note and spec.note not in note:
        note = (note + " " if note else "") + spec.note
    profile = DeviceProfile(spec.name, max_bands=spec.bands, gain_min=spec.gain[0], gain_max=spec.gain[1],
                            q_min=spec.q[0], q_max=spec.q[1], fc_min=spec.freq[0], fc_max=spec.freq[1],
                            shelves=any(t in SHELF_TYPES for t in spec.filters), fc_step=p.fc_step,
                            gain_step=p.gain_step, q_step=p.q_step, verified=spec.verified, note=note,
                            shelf_gain_min=None if spec.shelf_gain is None else spec.shelf_gain[0],
                            shelf_gain_max=None if spec.shelf_gain is None else spec.shelf_gain[1],
                            shelf_q_min=None if spec.shelf_q is None else spec.shelf_q[0],
                            shelf_q_max=None if spec.shelf_q is None else spec.shelf_q[1])
    params = dict(info.params)
    params.update({"quirks": dict(spec.quirks), "pregain_step": spec.preamp_step, "preamp_writable": writable,
                   "preamp_fixed": fixed, "tested": spec.tested, "catalogue_schema": 2})
    if info.family == "walkplay":
        params["probe_max"] = None          # the entry states the band count
    return replace(info, model=spec.name, profile=profile, types=tuple(spec.filters), pregain_range=pre, note=note,
                   params=params)


def planned_info(c, spec: Spec) -> DeviceInfo:
    """A device that is recognised but has no driver yet: family "unsupported" with a plain reason."""
    from .model import device_key
    note = (f"{spec.name} is recognised, but SquigMatch can't write to it yet: {spec.reason.rstrip('.')}. "
            "Nothing was sent to it.")
    return DeviceInfo(key=device_key(c.vid, c.pid, c.serial, c.product), vid=c.vid, pid=c.pid, product=c.product,
                      family="unsupported", model=spec.name, profile=DeviceProfile(spec.name, max_bands=0), types=(),
                      slots=(), disabled_slot=None, pregain_range=(0.0, 0.0), note=note,
                      params={"audio": True, "planned": True, "planned_family": spec.family, "reason": spec.reason,
                              "tested": spec.tested, "quirks": dict(spec.quirks), "catalogue_schema": 2})


# ---------------------------------------------------------------------------------------------- what drivers do
def quirks_of(info: DeviceInfo) -> dict:
    return info.params.get("quirks") or {}


def encode_band(info: DeviceInfo, b: HwBand) -> HwBand:
    """The band as it goes on the wire: shelf Q / shelf gain / PEAK Q / frequency scaled by the device's quirks."""
    q = quirks_of(info)
    if not q:
        return b
    fc, gain, qv = b.fc, b.gain, b.q
    if b.type in SHELF_TYPES:
        qv *= q.get("shelf_q_scale", 1.0)
        gain *= q.get("shelf_gain_scale", 1.0)
    elif b.type == "PK":
        qv *= q.get("peak_q_scale", 1.0)
    fc *= q.get("freq_scale", 1.0)
    return dataclasses.replace(b, fc=fc, gain=gain, q=qv)


def decode_band(info: DeviceInfo, b: HwBand) -> HwBand:
    """What the device reports, back in the terms the user set (the inverse of encode_band)."""
    q = quirks_of(info)
    if not q:
        return b
    fc, gain, qv = b.fc, b.gain, b.q
    if b.type in SHELF_TYPES:
        qv /= q.get("shelf_q_scale", 1.0)
        gain /= q.get("shelf_gain_scale", 1.0)
    elif b.type == "PK":
        qv /= q.get("peak_q_scale", 1.0)
    fc /= q.get("freq_scale", 1.0)
    return dataclasses.replace(b, fc=round(fc, 3), gain=round(gain, 4), q=round(qv, 4))


def pad_to(info: DeviceInfo) -> int | None:
    """The band count a fill_bands device is always written with, or None."""
    return info.profile.max_bands if quirks_of(info).get("fill_bands") else None


def pacing_s(info: DeviceInfo) -> float:
    return float(quirks_of(info).get("write_pacing_ms", 0)) / 1000.0


def has_preamp(info: DeviceInfo) -> bool:
    """False when the device has no pre-gain register to read or write (the no_preamp quirk, or a built-in model
    that never answers the pre-gain GET)."""
    return bool(info.params.get("has_preamp", True)) and not quirks_of(info).get("no_preamp")


def preamp_offset(info: DeviceInfo) -> float:
    """dB the device's pre-gain register holds on top of the pre-gain the user means (0 for nearly every model)."""
    return float(quirks_of(info).get("preamp_offset_db", info.params.get("preamp_offset", 0.0)))


def hs_via_ls(info: DeviceInfo) -> bool:
    return bool(quirks_of(info).get("hs_via_ls_preamp"))


def _round_whole(x: float) -> float:
    """Round to the nearest whole number symmetrically around zero (half away from zero)."""
    return math.copysign(math.floor(abs(x) + 0.5), x) + 0.0


def to_device_eq(info: DeviceInfo, eq):
    """`eq` in the device's own terms. Only the hs_via_ls_preamp quirk changes anything: with H_HS(A) =
    A^2 * H_LS(1/A) (RBJ), a high shelf of g dB is the same filter as a low shelf of -g dB plus g dB of pre-gain.
    g is rounded to a whole dB (the pre-gain register is whole dB) and a disabled band becomes a flat low shelf.
    The returned pre-gain is the user's plus the sum of those g."""
    from .model import HwEq
    if not hs_via_ls(info) or not any(b.type == "HSC" for b in eq.bands):
        return eq
    bands, added = [], 0.0
    for b in eq.bands:
        if b.type != "HSC":
            bands.append(b)
            continue
        g = _round_whole(b.gain) if b.enabled else 0.0
        added += g
        bands.append(dataclasses.replace(b, type="LSC", gain=-g if g else 0.0))
    return HwEq(tuple(bands), eq.pregain + added)


def preamp_writable(info: DeviceInfo) -> bool:
    return bool(info.params.get("preamp_writable", True))


def pregain_problem(info: DeviceInfo, pregain: float) -> str | None:
    """Plain words for why `pregain` can't be sent to this device, or None when it can."""
    lo, hi = info.pregain_range
    if lo - 1e-9 <= pregain <= hi + 1e-9:
        return None
    fixed = info.params.get("preamp_fixed")
    if fixed is not None:
        if quirks_of(info).get("no_preamp"):
            return (f"{info.model} has no pre-gain, so a profile with a pre-gain of {pregain:g} dB can't be sent. "
                    "Use cuts instead of boosts, or set the pre-gain to 0 dB.")
        return (f"{info.model}'s pre-gain is fixed at {fixed:g} dB and can't be changed, so a profile with a "
                f"pre-gain of {pregain:g} dB can't be sent. Use cuts instead of boosts, or set the pre-gain to "
                f"{fixed:g} dB.")
    return f"Pre-gain {pregain:g} dB is outside {info.model}'s {lo:g}..{hi:g} dB."


def check_wire(info: DeviceInfo, eq, types, gain, q, fc, pregain=None, bands: int = 0) -> None:
    """check_limits for a restore: only what the wire format can't carry is refused. Ranges are for the encoded
    values; `pregain` is None when the device's pre-gain is never sent."""
    from .model import DeviceUnsupported
    eq = to_device_eq(info, eq)
    most = max(info.profile.max_bands, bands)
    if len(eq.bands) > most:
        raise DeviceUnsupported(f"{len(eq.bands)} bands, but {info.model} stores {most}.")
    for i, b in enumerate(eq.bands, 1):
        if b.type not in types:
            raise DeviceUnsupported(f"Band {i} is a {b.type} filter, which {info.model} can't store.")
        w = encode_band(info, b)
        for what, v, (lo, hi) in (("gain", w.gain, gain), ("Q", w.q, q), ("frequency", w.fc, fc)):
            if not lo - 1e-9 <= v <= hi + 1e-9:
                raise DeviceUnsupported(f"Band {i}'s {what} {v:g} can't be sent to {info.model}.")
    if pregain is not None and not pregain[0] - 1e-9 <= eq.pregain <= pregain[1] + 1e-9:
        raise DeviceUnsupported(f"Pre-gain {eq.pregain:g} dB can't be sent to {info.model}.")


def check_limits(info: DeviceInfo, eq) -> None:
    """DeviceUnsupported for the first band or the pre-gain that doesn't fit the device (per-type ranges)."""
    from .model import DeviceUnsupported
    p = info.profile
    if hs_via_ls(info):
        dev = to_device_eq(info, eq)
        if dev is not eq and not (info.pregain_range[0] - 1e-9 <= dev.pregain <= info.pregain_range[1] + 1e-9):
            lo, hi = info.pregain_range
            fix = ("Lower the high shelf's boost, or lower the pre-gain." if dev.pregain > hi else
                   "Make the high shelf's cut smaller, or raise the pre-gain.")
            raise DeviceUnsupported(
                f"{info.model} has no high shelf: it is made from a low shelf plus the pre-gain, which would put "
                f"the pre-gain at {dev.pregain:g} dB (the device takes {lo:g}..{hi:g} dB). {fix}")
        eq = dev
    if len(eq.bands) > p.max_bands:
        raise DeviceUnsupported(f"{len(eq.bands)} bands, but {info.model} stores {p.max_bands}.")
    for i, b in enumerate(eq.bands, 1):
        if b.type not in info.types:
            raise DeviceUnsupported(f"Band {i} is a {b.type} filter, which {info.model} can't store "
                                    f"(it takes {', '.join(info.types)}).")
        glo, ghi, qlo, qhi = p.limits(b.type)
        for what, v, lo, hi in (("gain", b.gain, glo, ghi), ("Q", b.q, qlo, qhi),
                                ("frequency", b.fc, p.fc_min, p.fc_max)):
            if not lo - 1e-9 <= v <= hi + 1e-9:
                raise DeviceUnsupported(f"Band {i}'s {what} {v:g} is outside {info.model}'s {lo:g}..{hi:g}.")
    msg = pregain_problem(info, eq.pregain)
    if msg:
        raise DeviceUnsupported(msg)
