"""What the desktop tab and the Android bridge call. The safety rules of docs/device-peq.md live here, not in the
drivers, so every device family gets them: fit before writing, back up before writing, verify after writing, one
operation at a time per device.

Protocol knowledge ported from devicePEQ by Jerome O'Flaherty (0BSD).
"""
from __future__ import annotations

import json
import math
import os
import re
import tempfile
import threading
from dataclasses import dataclass, replace
from datetime import datetime
from pathlib import Path

import numpy as np

from .. import dsp
from ..manual_eq import BAND_TYPES, Band, ManualEq, strongest_filters
from . import devspec, walkplay
from .model import DeviceInfo, DeviceUnsupported, HwBand, HwEq, Slot

TYPE_WORDS = {"PK": "peaking", "LSC": "low shelf", "HSC": "high shelf", "BP": "band-pass", "LPQ": "low-pass",
              "HPQ": "high-pass", "AP": "all-pass"}
Q_TOLERANCE = 0.01  # relative difference in Q a read-back may show and still count as written
PREGAIN_STEP = 0.1  # dB; a no-clip pregain is rounded down to this so the rounding can't bring clipping back


def pregain_step(info: DeviceInfo) -> float:
    """The device's pre-gain resolution: 0.1 dB (FiiO), whole dB where it is stored as an int8 (WalkPlay, KT Micro)."""
    return float(info.params.get("pregain_step", PREGAIN_STEP))

_locks: dict[str, threading.RLock] = {}
_locks_guard = threading.Lock()
_resume_slots: dict[str, int] = {}


def device_lock(key: str) -> threading.RLock:
    """The lock of one device. write_with_backup and restore_last_backup hold it for their whole run; take it
    yourself (`with device_lock(info.key):`) around any other multi-step operation on that device."""
    with _locks_guard:
        return _locks.setdefault(key, threading.RLock())


def resume_slot(info: DeviceInfo) -> int | None:
    """The last active non-disabled slot remembered before EQ was switched off for `info`."""
    with _locks_guard:
        return _resume_slots.get(info.key)


def set_resume_slot(info: DeviceInfo, slot: int | None) -> None:
    with _locks_guard:
        if slot is None or slot == info.disabled_slot:
            _resume_slots.pop(info.key, None)
        else:
            _resume_slots[info.key] = int(slot)


def set_enabled(driver, info: DeviceInfo, on: bool) -> None:
    """Turn EQ on or off, persisting the user's prior slot in `_resume_slots` across ephemeral drivers."""
    if not on:
        driver.set_enabled(False)
        resumed = getattr(driver, "_resume_slot", None)
        if resumed is not None and resumed != info.disabled_slot:
            with _locks_guard:
                _resume_slots[info.key] = int(resumed)
        return
    with _locks_guard:
        target = _resume_slots.get(info.key)
    try:
        driver.set_enabled(True, resume_slot=target)
    except TypeError:
        driver.set_enabled(True)


# ---------------------------------------------------------------------------------------------- fitting
def _pregain_for(fitted, wanted_pre, info: DeviceInfo, warnings: list) -> float:
    """The no-clip pre-gain for these (already quantized) filters, inside the device's range; appends a
    warning when the range stops it avoiding clipping."""
    step = pregain_step(info)
    needed = math.floor(dsp.preamp_for(fitted) / step + 1e-9) * step if fitted else 0.0
    pre = needed if wanted_pre is None else min(needed, wanted_pre)
    pre = math.floor(pre / step + 1e-9) * step  # down, never up: rounding up could bring clipping back
    lo, hi = info.pregain_range
    # A device with no high shelf stores one as a low shelf plus whole dB of pre-gain (devspec.to_device_eq), so the
    # register then holds pre + shift: the range left for our own pre-gain moves down by that shift.
    shift = 0.0
    if devspec.hs_via_ls(info):
        shift = sum(devspec._round_whole(f.gain) for f in fitted
                    if f.type == "HSC" and getattr(f, "enabled", True))
    lo, hi = lo - shift, hi - shift
    if pre < lo:
        warnings.append(f"Avoiding clipping needs {pre:.1f} dB of pre-gain but {info.model} only goes down to "
                        f"{lo:g} dB here; it may clip on loud music.")
    if shift and pre > hi:
        warnings.append(f"{info.model} makes its high shelf from a low shelf plus {shift:g} dB of pre-gain, which "
                        f"leaves room for at most {hi:g} dB of pre-gain; using {hi:g} dB.")
    pre = round(min(max(pre, lo), hi), 1) + 0.0  # + 0.0 turns -0.0 into 0.0
    return pre


def fit_for_device(eq, info: DeviceInfo) -> tuple[HwEq, list[str]]:
    """A ManualEq, HwEq, or list of PEQFilters as something this device can store, plus warnings for what changed.

    Too many bands keeps the strongest. Values are clamped and rounded to the device's limits and steps. A filter
    type the device can't store is refused (DeviceUnsupported, naming the band), never relabelled: a shelf entered
    as a peak sounds several dB different. The pregain removes clipping (dsp.preamp_for) inside the device's range.
    """
    if not info.supported:
        raise DeviceUnsupported(info.note or f"{info.model} isn't supported.")
    if isinstance(eq, ManualEq):
        filters, wanted_pre = eq.to_filters(), eq.preamp
    elif isinstance(eq, HwEq):
        filters, wanted_pre = _hw_filters(eq), eq.pregain
    else:
        filters, wanted_pre = list(eq), None
    if info.params.get("fixed_bands"):
        return fit_fixed(filters, info)
    p, warnings = info.profile, []

    if len(filters) > p.max_bands:
        warnings.append(f"{len(filters)} filters but {info.model} stores {p.max_bands}: kept the {p.max_bands} "
                        "strongest and dropped the rest.")
        filters = strongest_filters(filters, p.max_bands)

    for i, f in enumerate(filters, 1):
        if f.type not in info.types:
            can = ", ".join(TYPE_WORDS.get(t, t) for t in info.types)
            raise DeviceUnsupported(f"Band {i} is a {TYPE_WORDS.get(f.type, f.type)} filter, but {info.model} can "
                                    f"only store {can} filters. Change that band or use a device that has it.")

    fitted = p.quantize(filters)
    for i, (a, b) in enumerate(zip(filters, fitted), 1):
        for what, x, y, unit in (("gain", a.gain, b.gain, " dB"), ("Q", a.q, b.q, ""), ("frequency", a.fc, b.fc, " Hz")):
            glo, ghi, qlo, qhi = p.limits(a.type)   # shelves may have their own gain / Q range
            lo, hi = {"gain": (glo, ghi), "Q": (qlo, qhi), "frequency": (p.fc_min, p.fc_max)}[what]
            if not lo - 1e-9 <= x <= hi + 1e-9:
                warnings.append(f"Band {i}: {what} {x:g}{unit} is outside {info.model}'s {lo:g}..{hi:g}{unit}; "
                                f"using {y:g}{unit}.")

    if devspec.hs_via_ls(info):
        for i, f in enumerate(fitted, 1):
            whole = devspec._round_whole(f.gain)
            if f.type == "HSC" and abs(f.gain - whole) > 1e-9:
                warnings.append(f"Band {i}: {info.model} makes its high shelf from a low shelf plus pre-gain, in whole "
                                f"dB, so {f.gain:g} dB is sent as {whole:g} dB"
                                + (" (no shelf at all)." if whole == 0 else "."))
    pre = _pregain_for(fitted, wanted_pre, info, warnings)
    return HwEq(tuple(HwBand(f.type, f.fc, f.gain, f.q) for f in fitted), pre), warnings


# ---------------------------------------------------------------------------------------------- fixed bands
FIXED_FIT_ITERATIONS = 4
FIXED_FIT_RIDGE = 1e-3      # keeps neighbouring bands from fighting (large opposite gains) on a noisy target


def fixed_band_list(info: DeviceInfo) -> list[tuple[float, float]]:
    """[(fc, q)] of a device whose frequencies and Q can't be changed (info.params["fixed_bands"]); [] otherwise."""
    return [(float(fc), float(q)) for fc, q in info.params.get("fixed_bands") or []]


def fit_fixed(filters, info: DeviceInfo) -> tuple[HwEq, list[str]]:
    """The gains of a device's fixed peaking bands (a graphic EQ over Bluetooth) that best reproduce the response of
    `filters`: a regularised least-squares fit of the dB curve on the dsp grid, 20 Hz - 16 kHz, a few Gauss-Newton
    steps because a peaking filter's dB response is only nearly linear in its gain. Gains are clamped to the device's
    range and rounded to its step; there is no pre-gain, so a warning says when the result boosts."""
    bands = fixed_band_list(info)
    p, warnings = info.profile, []
    if not bands:
        raise DeviceUnsupported(f"{info.model} has no bands to fit.")
    mask = dsp.band_mask(20.0, COMPARE_MAX_HZ)
    target = dsp.cascade_db(list(filters))[mask]
    unit = np.stack([dsp.cascade_db([dsp.PEQFilter("PK", fc, 1.0, q)])[mask] for fc, q in bands], axis=1)
    gains = np.zeros(len(bands))
    ata = unit.T @ unit + FIXED_FIT_RIDGE * len(target) * np.eye(len(bands))
    for _ in range(FIXED_FIT_ITERATIONS):
        current = dsp.cascade_db([dsp.PEQFilter("PK", fc, float(g), q) for (fc, q), g in zip(bands, gains)])[mask]
        gains = np.clip(gains + np.linalg.solve(ata, unit.T @ (target - current)), p.gain_min, p.gain_max)
    step = p.gain_step if p.gain_step > 0 else 0.1
    fitted = [dsp.PEQFilter("PK", fc, round(math.floor(float(g) / step + 0.5) * step, 6) + 0.0, q)
              for (fc, q), g in zip(bands, gains)]
    peak = dsp.peak_gain_db(fitted)
    if peak > 0.5:
        warnings.append(f"{info.model} has no pre-gain over Bluetooth and this EQ boosts by up to {peak:.1f} dB: "
                        "lower the volume if loud music distorts.")
    return HwEq(tuple(HwBand(f.type, f.fc, f.gain, f.q) for f in fitted), 0.0), warnings


# ---------------------------------------------------------------------------------------------- fit preview
@dataclass
class FitPlan:
    """What would really be written for an EQ, and how far it is from the one that was asked for."""
    original: list
    original_pregain: float | None
    device: HwEq
    method: str          # "direct" (only rounding) | "trimmed" (strongest N / clamped) | "refit" (re-fitted)
    reasons: list
    rms_db: float        # RMS difference between the curves (mean offset removed), 20 Hz - 16 kHz
    max_db: float        # worst absolute difference (same offset removed)
    max_at_hz: float
    original_db: "np.ndarray"
    device_db: "np.ndarray"

    @property
    def exact(self) -> bool:
        return self.rms_db < 0.05 and not self.reasons


def _hw_filters(eq: HwEq) -> list:
    return [dsp.PEQFilter(b.type, b.fc, b.gain, b.q) for b in eq.bands if b.enabled]


COMPARE_MAX_HZ = 16000.0   # curves are compared up to here: above it differences are inaudible rig noise


def _compare_curves(a: np.ndarray, b: np.ndarray) -> tuple[float, float, float]:
    """(rms, max, where) of the difference between two curves, 20 Hz - COMPARE_MAX_HZ, mean offset removed."""
    m = dsp.FREQ_GRID <= COMPARE_MAX_HZ
    d = (np.asarray(b, dtype=float) - np.asarray(a, dtype=float))[m]
    d = d - float(np.mean(d))
    i = int(np.argmax(np.abs(d)))
    return float(math.sqrt(float(np.mean(d * d)))), float(abs(d[i])), float(dsp.FREQ_GRID[m][i])


def _problems(filters, info: DeviceInfo) -> list[str]:
    """Plain-English reasons these filters can't be stored as they are (empty if they can)."""
    p, model, out = info.profile, info.model, []
    if len(filters) > p.max_bands:
        out.append(f"Your EQ has {len(filters)} bands; the {model} stores {p.max_bands}.")
    for i, f in enumerate(filters, 1):
        if f.type not in info.types:
            out.append(f"Band {i} is a {TYPE_WORDS.get(f.type, f.type)} filter, which the {model} can't store.")
            continue
        glo, ghi, qlo, qhi = p.limits(f.type)
        for what, v, lo, hi, unit in (("gain", f.gain, glo, ghi, " dB"), ("Q", f.q, qlo, qhi, ""),
                                      ("frequency", f.fc, p.fc_min, p.fc_max, " Hz")):
            fmt = "+g" if what == "gain" else "g"
            if v > hi + 1e-9:
                out.append(f"Band {i}'s {what} {format(v, fmt)}{unit} is above the {model}'s "
                           f"{format(hi, fmt)}{unit} limit.")
            elif v < lo - 1e-9:
                out.append(f"Band {i}'s {what} {format(v, fmt)}{unit} is below the {model}'s "
                           f"{format(lo, fmt)}{unit} limit.")
    return out


def _refit(original_db: np.ndarray, wanted_pre, info: DeviceInfo, should_stop,
           shelves: bool = True) -> tuple[HwEq, list[str]]:
    """Fit the device's own bands to the curve of the original EQ (the optimizer, within the device's limits)."""
    from .. import optimizer
    p = info.profile
    shelves = shelves and "LSC" in info.types and "HSC" in info.types
    # The optimizer treats overall level as free. Left unchecked the bands drift into a broadband cut (seen:
    # -9 dB bands on a +/-2.5 dB curve), which wastes bands and makes the device quieter. So: fit the curve
    # centred on its mid level, hold the bands' mid level at 0 dB, and give that level back through the pregain.
    mid_level = float(np.mean(original_db[dsp.band_mask(300.0, 3000.0)]))
    cfg = p.apply(optimizer.OptimizerConfig(
        n_bands=p.max_bands, min_freq=20.0, max_freq=optimizer.MAX_OUT_MAX_FREQ_HZ, max_boost_db=optimizer.MAX_OUT_GAIN_DB,
        max_cut_db=-optimizer.MAX_OUT_GAIN_DB, min_q=0.1, max_q=optimizer.MAX_OUT_Q, smoothing=False,
        treble_rolloff_hz=20000.0, treble_boost_cap_db=99.0, level_penalty=1.0, gain_penalty=2e-4,
        use_shelves=shelves))
    res = optimizer.fit(np.zeros_like(original_db), original_db - mid_level, cfg, should_stop=should_stop)
    filters = [f for f in res.filters if f.type in info.types][:p.max_bands]
    fitted = p.quantize(filters)
    warnings: list[str] = []
    pre = _pregain_for(fitted, None if wanted_pre is None else wanted_pre + mid_level, info, warnings)
    return HwEq(tuple(HwBand(f.type, f.fc, f.gain, f.q) for f in fitted), pre), warnings


def check_preamp_read_only(info: DeviceInfo, eq: HwEq, current_pregain: float) -> None:
    """Refuse a write when the device's pre-gain is read-only and doesn't match the target EQ's register value."""
    if not devspec.quirks_of(info).get("preamp_read_only"):
        return
    target = devspec.to_device_eq(info, eq).pregain
    if abs(current_pregain - target) > 0.5 + 1e-9:
        raise DeviceUnsupported(
            f"{info.model}'s pre-gain can't be changed (it is {current_pregain:g} dB), so a "
            f"profile with a pre-gain of {target:g} dB can't be sent. Set the "
            f"pre-gain to {current_pregain:g} dB, or use cuts instead of boosts."
        )


def plan_fit(eq, info: DeviceInfo, should_stop=None, current_eq: HwEq | None = None, driver=None) -> FitPlan:
    """The best this device can do for `eq` (a ManualEq, HwEq, or list of PEQFilters): stored as asked when it fits,
    otherwise the better of "strongest N bands, clamped" and "re-fitted to the same curve". Raises
    DeviceUnsupported only for a device that isn't supported at all (or when a read-only pre-gain conflicts
    with `current_eq`/`driver`)."""
    if not info.supported:
        raise DeviceUnsupported(info.note or f"{info.model} isn't supported.")
    cur_pre = None
    if devspec.quirks_of(info).get("preamp_read_only"):
        if current_eq is not None:
            cur_pre = current_eq.pregain
        elif driver is not None:
            cur_pre = driver.read_eq().pregain

    def finish(plan: FitPlan) -> FitPlan:
        if cur_pre is not None:
            check_preamp_read_only(info, plan.device, cur_pre)
        return plan

    if isinstance(eq, ManualEq):
        filters, wanted_pre = eq.to_filters(), eq.preamp
    elif isinstance(eq, HwEq):
        filters, wanted_pre = _hw_filters(eq), eq.pregain
    else:
        filters, wanted_pre = list(eq), None
    original_db = dsp.cascade_db(filters)
    if info.params.get("fixed_bands"):
        device, warnings = fit_fixed(filters, info)
        bands = fixed_band_list(info)
        reasons = [f"The {info.model} has {len(bands)} fixed bands ({bands[0][0]:g} Hz to {bands[-1][0]:g} Hz) "
                   "and only their gain can be set, so SquigMatch matched the curve of your EQ with those gains."]
        rms, mx, at = _compare_curves(original_db, dsp.cascade_db(_hw_filters(device)))
        return finish(FitPlan(filters, wanted_pre, device, "refit", reasons + warnings, rms, mx, at, original_db,
                              dsp.cascade_db(_hw_filters(device))))
    problems = _problems(filters, info)

    def make(device: HwEq, method: str, reasons: list) -> FitPlan:
        rms, mx, at = _compare_curves(original_db, dsp.cascade_db(_hw_filters(device)))
        return FitPlan(filters, wanted_pre, device, method, reasons, rms, mx, at, original_db,
                       dsp.cascade_db(_hw_filters(device)))

    if not problems:
        device, warnings = fit_for_device(eq, info)
        return finish(make(device, "direct", warnings))  # only a pre-gain limit warning can be left here

    candidates = []
    try:
        device, warnings = fit_for_device(eq, info)
    except DeviceUnsupported:
        pass
    else:
        p = info.profile
        reasons = list(problems)
        if len(filters) > p.max_bands:
            reasons.append(f"SquigMatch kept the {p.max_bands} strongest bands and dropped the rest.")
        if any(w.startswith("Band ") for w in warnings):
            reasons.append("Values outside the device's limits were moved to the nearest one it allows.")
        reasons += [w for w in warnings if not w.startswith("Band ") and "strongest" not in w]
        candidates.append(make(device, "trimmed", reasons))

    def add_refit(shelves: bool) -> None:
        refit, warnings = _refit(original_db, wanted_pre, info, should_stop, shelves)
        n = len(refit.bands)
        reasons = list(problems) + [f"SquigMatch re-fitted it with {n} band{'s' if n != 1 else ''} that the "
                                    f"{info.model} can store, matching the same curve."] + warnings
        candidates.append(make(refit, "refit", reasons))

    add_refit(True)
    # A shelf can lift the curve above 20 kHz, outside what the fit looks at; the no-clip pre-gain still has to
    # make room for it, which turns the whole EQ down for nothing audible. Try once without shelves then.
    original_peak = dsp.peak_gain_db(filters)
    if _excess_db(candidates[-1], original_peak) > 1.0 and not (should_stop and should_stop()):
        add_refit(False)
    # Closest curve wins; each dB of volume lost to headroom the original didn't need counts as 0.25 dB of error.
    return finish(min(candidates, key=lambda c: c.rms_db + 0.25 * _excess_db(c, original_peak)))


def _excess_db(plan: "FitPlan", original_peak: float) -> float:
    """How much higher the device version peaks than the original (dB of volume its pre-gain gives away)."""
    return max(0.0, dsp.peak_gain_db(_hw_filters(plan.device)) - original_peak)


# ---------------------------------------------------------------------------------------------- slot memory
def _slots_path(info: DeviceInfo) -> Path:
    return _config_dir() / "device-slots" / f"{safe_name(info.key)}.json"


def _load_file(info: DeviceInfo) -> dict:
    try:
        data = json.loads(_slots_path(info).read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else {}
    except (OSError, ValueError):
        return {}


def _load_slots(info: DeviceInfo) -> dict:
    slots = _load_file(info).get("slots")
    return {k: v for k, v in slots.items() if isinstance(v, dict)} if isinstance(slots, dict) else {}


def _save_file(info: DeviceInfo, slots: dict | None = None, missing: list | None = None,
               bank: str | None = None) -> None:
    """Write the slot-memory file, keeping whichever part (slots / missing / bank) isn't given. Never raises."""
    try:
        old = _load_file(info)
        data = {"version": 1, "device": info.key,
                "slots": slots if slots is not None else _load_slots(info),
                "missing": missing if missing is not None else old.get("missing", [])}
        kept_bank = bank if bank is not None else old.get("bank")
        if kept_bank:
            data["bank"] = kept_bank
        path = _slots_path(info)
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_name(path.name + ".tmp")
        tmp.write_text(json.dumps(data, indent=2), encoding="utf-8")
        os.replace(tmp, path)
    except OSError:
        pass


def resolved_bank(info: DeviceInfo) -> str | None:
    """Remembered firmware slot bank (e.g. 'alt') for dual-bank devices, or None."""
    bank = _load_file(info).get("bank")
    return str(bank) if isinstance(bank, str) and bank else None


def remember_slot(info: DeviceInfo, slot: int, eq: HwEq, source: str) -> None:
    """Note what `slot` held when last seen (source: "read" | "written" | "restored"). Devices like the FiiO can
    only read the active slot, so this is the only way to show the others. Never raises on a disk problem."""
    remember_slots(info, {slot: eq}, source)


def remember_slots(info: DeviceInfo, eqs: dict[int, HwEq], source: str, missing=None) -> None:
    """Batch-persist remembered slots (and optionally missing slot ids) in a single atomic file write. Never raises."""
    if not eqs and missing is None:
        return
    data = _load_slots(info)
    saved = datetime.now().isoformat(timespec="seconds")
    for slot, eq in eqs.items():
        data[str(int(slot))] = {"eq": eq_to_dict(eq), "saved": saved, "source": source}
    missing_list = sorted({int(i) for i in missing}) if missing is not None else None
    _save_file(info, slots=data, missing=missing_list)


def missing_slots(info: DeviceInfo) -> set[int]:
    """Slots the device's model list names but this unit refused when asked for them (the SnowSky Melody lists
    10 USER slots and has 3). Found by read_all_slots; hidden from the slot list."""
    try:
        return {int(x) for x in _load_file(info).get("missing", [])}
    except (TypeError, ValueError):
        return set()


def set_missing_slots(info: DeviceInfo, ids) -> None:
    _save_file(info, missing=sorted({int(i) for i in ids}))


def _apply_alt_users(driver, info: DeviceInfo, alt_user_slots: tuple[Slot, ...]) -> DeviceInfo:
    slots = tuple(s for s in info.slots if not s.writable) + tuple(alt_user_slots)
    alt_off = info.params.get("alt_disabled_slot")
    disabled = alt_off if alt_off is not None else info.disabled_slot
    params = {**info.params, "alt_user_slots": ()}
    resolved = replace(info, slots=slots, disabled_slot=disabled, params=params)
    if getattr(driver, "info", None) is info:
        driver.info = resolved
    if resolved_bank(info) != "alt":
        _save_file(info, bank="alt")
    return resolved


def resolve_info(driver, info: DeviceInfo, active: int | None = None) -> DeviceInfo:
    """Resolve firmware-dependent user slot banks (e.g. KA15 older USERS_A 7..9 vs newer USERS_B 160..162)."""
    alt = info.params.get("alt_user_slots")
    if not alt:
        return info
    alt_ids = {s.id for s in alt}
    alt_off = info.params.get("alt_disabled_slot")
    cur_ids = {s.id for s in info.slots if s.writable}
    if active is not None and (active in alt_ids or (alt_off is not None and active == alt_off)):
        return _apply_alt_users(driver, info, alt)
    if resolved_bank(info) == "alt":
        return _apply_alt_users(driver, info, alt)
    if cur_ids and cur_ids.issubset(missing_slots(info)):
        return _apply_alt_users(driver, info, alt)
    return info


def read_active_slot(driver, info: DeviceInfo) -> dict:
    """Read only the currently active slot (non-disruptive initial connect read: never switches audio through
    other slots). Returns {"slot", "eq", "eqs", "dac", "info"}."""
    slot = driver.read_slot()
    info = resolve_info(driver, info, active=slot)
    eq = HwEq((), 0.0) if slot is not None and slot == info.disabled_slot else driver.read_eq()
    eqs = {slot: eq} if slot is not None and info.slot(slot) is not None else {}
    return {"slot": slot, "eq": eq, "eqs": eqs, "dac": driver.dac_settings(), "info": info}


def read_slot_eq(driver, info: DeviceInfo, slot_id: int) -> dict:
    """Lazily read a single slot by selecting it, reading its EQ, and restoring the playing slot."""
    with device_lock(info.key):
        active = driver.read_slot()
        info = resolve_info(driver, info, active=active)
        if active == slot_id:
            eq = HwEq((), 0.0) if active == info.disabled_slot else driver.read_eq()
            eqs = {slot_id: eq} if info.slot(slot_id) is not None else {}
            return {"slot": active, "eq": eq, "eqs": eqs, "missing": [], "dac": driver.dac_settings(), "info": info}
        eqs, missing = {}, []
        switched = False
        try:
            driver.select_slot(slot_id)
            switched = True
            got = driver.read_slot()
            if got is not None and got != slot_id:
                missing.append(slot_id)
            else:
                eqs[slot_id] = driver.read_eq()
        finally:
            if switched and active is not None:
                try:
                    driver.select_slot(active)
                except DeviceUnsupported:
                    driver.set_enabled(False)
        end_slot = driver.read_slot()
        eq = HwEq((), 0.0) if end_slot is not None and end_slot == info.disabled_slot else driver.read_eq()
        return {"slot": end_slot, "eq": eq, "eqs": eqs, "missing": missing, "dac": driver.dac_settings(), "info": info}


def read_all_slots(driver, info: DeviceInfo, known=(), report=None, force_all: bool = False,
                   should_stop=None) -> dict:
    """Read every slot by selecting each in turn, then select the one that was playing again.

    A slot is real when the device confirms it after being selected; one it refuses (the Melody answers an
    unknown slot with 0xF0) is listed in "missing". Previously discovered missing slots are skipped unless
    `force_all=True`. Factory presets never change, so only those not in `known` are read. Returns {"slot",
    "eq" (the playing slot and its EQ, read last), "eqs": {slot: HwEq}, "missing", "dac", "info"}."""
    missing_before = set() if force_all else missing_slots(info)
    active = driver.read_slot()
    info = resolve_info(driver, info, active=active)
    real = [s for s in info.slots if s.id != info.disabled_slot and s.id not in missing_before]
    if active is None and len(real) > 1 and info.params.get("slot_echo"):
        return _read_all_find_playing(driver, info, real, report, missing_before, should_stop=should_stop)
    if len(real) <= 1 or active is None:
        # one slot (WalkPlay, KT Micro), or a device that can't say which slot plays: nothing to switch between,
        # and selecting would have side effects (it turns a WalkPlay's EQ on), so just read what plays
        eq = HwEq((), 0.0) if active is not None and active == info.disabled_slot else driver.read_eq()
        eqs = {active: eq} if active is not None and info.slot(active) is not None else {}
        return {"slot": active, "eq": eq, "eqs": eqs, "missing": sorted(missing_before),
                "dac": driver.dac_settings(), "info": info}
    eqs, missing = {}, list(missing_before)
    if active != info.disabled_slot and info.slot(active) is not None:
        eqs[active] = driver.read_eq()          # the playing slot first, without switching
    todo = [s for s in real if s.id != active and (s.writable or s.id not in known)]
    probed = False
    try:
        for n, s in enumerate(todo, 1):
            if should_stop and should_stop():
                break
            if report:
                report(f"Reading {s.name} ({n} of {len(todo)})…")
            driver.select_slot(s.id)
            probed = True
            got = driver.read_slot()
            if got is not None and got != s.id:
                missing.append(s.id)
                continue
            eqs[s.id] = driver.read_eq()
        alt = info.params.get("alt_user_slots")
        cur_writable = {s.id for s in info.slots if s.writable}
        if alt and cur_writable and cur_writable.issubset(set(missing)) and not (should_stop and should_stop()):
            info = _apply_alt_users(driver, info, alt)
            for n, s in enumerate(alt, 1):
                if should_stop and should_stop():
                    break
                if report:
                    report(f"Reading {s.name} ({n} of {len(alt)})…")
                driver.select_slot(s.id)
                probed = True
                got = driver.read_slot()
                if got is not None and got != s.id:
                    missing.append(s.id)
                    continue
                eqs[s.id] = driver.read_eq()
    finally:
        if probed:
            try:
                driver.select_slot(active)   # put back what was playing, whatever happened above
            except DeviceUnsupported:
                driver.set_enabled(False)    # "EQ off" isn't a selectable slot on this model
    end_slot = driver.read_slot()
    eq = HwEq((), 0.0) if end_slot is not None and end_slot == info.disabled_slot else driver.read_eq()
    return {"slot": end_slot, "eq": eq, "eqs": eqs, "missing": sorted(set(missing)),
            "dac": driver.dac_settings(), "info": info}


def _eq_distance(a: HwEq, b: HwEq) -> float:
    """How far apart two EQs are (0 when identical): differences in band count, type, octaves, dB and Q."""
    d = abs(len(a.bands) - len(b.bands)) * 100.0 + abs(a.pregain - b.pregain)
    for x, y in zip(a.bands, b.bands):
        d += (x.type != y.type) * 100.0 + abs(math.log2(max(x.fc, 1.0) / max(y.fc, 1.0))) * 10.0
        d += abs(x.gain - y.gain) + abs(x.q - y.q)
    return d


def _read_all_find_playing(driver, info: DeviceInfo, real, report=None, missing_before=(),
                           should_stop=None) -> dict:
    """read_all_slots for a model that can't say which slot plays (SnowSky Melody, before SquigMatch has selected
    one): read what plays now, then every slot, and select again the slot holding that EQ (the closest one if none
    matches exactly), so the sound ends as it started."""
    playing = driver.read_eq()
    eqs, missing = {}, list(missing_before)
    for n, s in enumerate(real, 1):
        if should_stop and should_stop():
            break
        if report:
            report(f"Reading {s.name} ({n} of {len(real)})…")
        driver.select_slot(s.id)
        got = driver.read_slot()
        if got is not None and got != s.id:
            missing.append(s.id)
            continue
        eqs[s.id] = driver.read_eq()
    if info.disabled_slot is not None and not playing.bands and all(eq.bands for eq in eqs.values()):
        try:
            driver.select_slot(info.disabled_slot)
        except DeviceUnsupported:
            driver.set_enabled(False)
        return {"slot": driver.read_slot(), "eq": HwEq((), 0.0), "eqs": eqs, "missing": sorted(set(missing)),
                "dac": driver.dac_settings(), "info": info}
    if eqs:
        back = min(eqs, key=lambda sid: _eq_distance(playing, eqs[sid]))
        driver.select_slot(back)
    end_slot = driver.read_slot()
    eq = HwEq((), 0.0) if end_slot is not None and end_slot == info.disabled_slot else driver.read_eq()
    return {"slot": end_slot, "eq": eq, "eqs": eqs, "missing": sorted(set(missing)),
            "dac": driver.dac_settings(), "info": info}


def known_slots(info: DeviceInfo) -> dict[int, tuple[HwEq, str, str]]:
    """slot -> (EQ, ISO-8601 local time, source) for every slot remembered; {} if none or the file is unreadable."""
    out = {}
    for k, v in _load_slots(info).items():
        try:
            out[int(k)] = (eq_from_dict(v["eq"]), str(v["saved"]), str(v["source"]))
        except (KeyError, TypeError, ValueError, AttributeError):
            continue
    return out


# ---------------------------------------------------------------------------------------------- backups
def _config_dir() -> Path:
    from .. import squig  # looked up per call so tests (and SQUIGMATCH_HOME) can redirect it
    return squig.CONFIG_DIR


def safe_name(key: str) -> str:
    return re.sub(r"[^A-Za-z0-9._-]+", "-", key).strip("-") or "device"


def backup_dir(info: DeviceInfo) -> Path:
    return _config_dir() / "device-backups" / safe_name(info.key)


def eq_to_dict(eq: HwEq) -> dict:
    return {"pregain": eq.pregain, "bands": [{"type": b.type, "fc": b.fc, "gain": b.gain, "q": b.q,
                                              "enabled": b.enabled} for b in eq.bands]}


def eq_from_dict(d: dict) -> HwEq:
    return HwEq(tuple(HwBand(str(b["type"]), float(b["fc"]), float(b["gain"]), float(b["q"]),
                             bool(b.get("enabled", True))) for b in d.get("bands", [])), float(d.get("pregain", 0.0)))


def _save_backup(info: DeviceInfo, slot: int, eq: HwEq, active: int | None) -> Path:
    folder = backup_dir(info)
    folder.mkdir(parents=True, exist_ok=True)
    now = datetime.now()
    stem = f"{now.strftime('%Y%m%d-%H%M%S-%f')}-{slot}"
    path = folder / f"{stem}.json"  # sorts by time, newest last
    n = 1
    while path.exists():
        path = folder / f"{stem}-{n}.json"
        n += 1
    data = {"version": 1, "device": info.key, "model": info.model, "slot": slot, "active_before": active,
            "saved": now.isoformat(timespec="seconds"), "eq": eq_to_dict(eq)}
    fd, tmp = tempfile.mkstemp(dir=str(folder), prefix=f".{path.stem}-", suffix=".tmp")
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as fh:
            json.dump(data, fh, indent=2)
        os.replace(tmp, path)
    except BaseException:
        try:
            os.remove(tmp)
        except OSError:
            pass
        raise
    return path


def _latest_backup(info: DeviceInfo) -> Path | None:
    files = sorted(backup_dir(info).glob("*.json"))
    return files[-1] if files else None


# ---------------------------------------------------------------------------------------------- verifying
def compare_eq(wanted: HwEq, got: HwEq, info: DeviceInfo) -> list[str]:
    """Differences between what was written and what the device reports, beyond its rounding steps.
    A disabled band is written as 0 dB, so that's what it should read back as."""
    p, diffs = info.profile, []
    wanted = devspec.to_device_eq(info, wanted)   # what the device was really sent (hs_via_ls_preamp)

    def tol(step):
        return step if step > 0 else 1e-6

    def q_tol(q):
        # Q is a shape, not a level: 1 % is inaudible, and some models store it slightly off (Melody: +0.3 %)
        return max(tol(p.q_step), abs(q) * Q_TOLERANCE)

    # Bluetooth devices that round what they store down a little (the Retro Nano reads +3 dB back as +2.97 and
    # 150 Hz as 149.3) say how much in params.
    gain_tol = max(tol(p.gain_step), float(info.params.get("gain_tol", 0.0)))
    fc_rel = float(info.params.get("fc_rel_tol", 0.0))

    extra = got.bands[len(wanted.bands):]
    # a model with a fixed band count keeps the rest of its bands, written flat: they change nothing
    padded = len(got.bands) > len(wanted.bands) and all(abs(b.gain) <= tol(p.gain_step) / 2 for b in extra)
    if len(wanted.bands) != len(got.bands) and not padded:
        diffs.append(f"band count: wrote {len(wanted.bands)}, device has {len(got.bands)}")
    for i, (w, g) in enumerate(zip(wanted.bands, got.bands), 1):
        wgain = w.gain if w.enabled else 0.0
        bypassed = not w.enabled and (not g.enabled or abs(g.gain) < 1e-6)
        if w.type != g.type and not bypassed:
            diffs.append(f"band {i} type: wrote {w.type}, device has {g.type}")
        for what, a, b, allowed, unit in (("frequency", w.fc, g.fc, max(tol(p.fc_step), abs(w.fc) * fc_rel), " Hz"),
                                          ("gain", wgain, g.gain, gain_tol, " dB"),
                                          ("Q", w.q, g.q, q_tol(w.q), "")):
            if abs(a - b) > allowed + 1e-9:
                diffs.append(f"band {i} {what}: wrote {a:g}{unit}, device has {b:g}{unit}")
    if abs(wanted.pregain - got.pregain) > tol(max(p.gain_step, pregain_step(info))) + 1e-9:
        diffs.append(f"pre-gain: wrote {wanted.pregain:g} dB, device has {got.pregain:g} dB")
    return diffs


def _write_and_verify(driver, info: DeviceInfo, eq: HwEq, slot: int) -> tuple[list[str], HwEq]:
    # WalkPlay writes are fire-and-forget (no ACK) and some MCUs (TTGK TE-C / Black Pearl v1) occasionally drop a
    # band or pre-gain packet; retry once automatically if read-back finds a mismatch.
    attempts = 2 if info.family == "walkplay" else 1
    diffs, got = [], HwEq((), 0.0)
    for _ in range(attempts):
        driver.write_eq(eq, slot)
        # The slot first: write_eq ends by selecting it, and some models (SnowSky Melody) only answer the slot
        # question truthfully straight after a select.
        active = driver.read_slot()
        got = driver.read_eq()
        diffs = compare_eq(eq, got, info)
        if active is not None and active != slot:
            diffs.append(f"active slot: selected {slot}, device reports {active}")
        if not diffs:
            break
    return diffs, got


def write_with_backup(driver, info: DeviceInfo, eq: HwEq, slot: int) -> dict:
    """Back up the slot's current EQ, write `eq` to it, read it back and compare.

    Returns {"backup": path, "verified": bool, "diffs": [text, ...]}. Errors from the device (DeviceTimeout ...)
    propagate; if reading the old EQ fails nothing has been written. The target slot is selected and confirmed
    first, so that what is backed up is what is about to be overwritten.
    """
    with device_lock(info.key):
        active = driver.read_slot()
        # A slot_echo model can't say what plays: read_slot() is only what SquigMatch last selected (or None),
        # and the user may have changed slots on the device since. Never trust it for what read_eq() will return.
        select = active is None or active != slot or bool(info.params.get("slot_echo"))
        try:
            if select:
                driver.select_slot(slot)
                if len(info.slots) > 1:
                    got = driver.read_slot()
                    if got is None:
                        raise DeviceUnsupported(f"The device didn't confirm slot {slot}. Nothing was written.")
                    if got != slot:
                        raise DeviceUnsupported(f"Slot {slot} isn't available on this unit. Nothing was written.")
            current = driver.read_eq()
            check_preamp_read_only(info, eq, current.pregain)
        except BaseException:
            # put back what was playing; when that isn't known, leave the device where it is
            if select and active is not None and active != slot:
                try:
                    if active == info.disabled_slot:
                        set_enabled(driver, info, False)
                    else:
                        driver.select_slot(active)
                except Exception:  # noqa: BLE001 - best-effort restore of playing slot before aborting
                    pass
            raise
        path = _save_backup(info, slot, current, active)
        diffs, got = _write_and_verify(driver, info, eq, slot)
        if not diffs:
            remember_slot(info, slot, got, "written")
    return {"backup": str(path), "verified": not diffs, "diffs": diffs}


def _restore_file(driver, info: DeviceInfo, path: Path, then_slot: int | None = None) -> dict:
    data = json.loads(path.read_text(encoding="utf-8"))
    slot = int(data["slot"])
    diffs, got = _write_and_verify(driver, info, eq_from_dict(data["eq"]), slot)
    if not diffs:
        remember_slot(info, slot, got, "restored")
    if then_slot is not None and then_slot != slot:
        if then_slot == info.disabled_slot:
            set_enabled(driver, info, False)
        elif info.slot(then_slot) is not None:
            driver.select_slot(then_slot)
    return {"restored": str(path), "slot": slot, "verified": not diffs, "diffs": diffs}


def restore_backup_file(driver, info: DeviceInfo, path, then_slot: int | None = None) -> dict:
    """Write a specific backup file back to the slot it came from (verified; no new backup is made), and optionally
    restore `then_slot` afterwards."""
    with device_lock(info.key):
        p = Path(path)
        if not p.exists():
            raise DeviceUnsupported(f"There is no backup for {info.model} at {p}.")
        return _restore_file(driver, info, p, then_slot=then_slot)


def restore_last_backup(driver, info: DeviceInfo) -> dict:
    """Write the newest backup of this device back to the slot it came from (verified; no new backup is made, so
    restoring twice gives the same result)."""
    with device_lock(info.key):
        path = _latest_backup(info)
        if path is None:
            raise DeviceUnsupported(f"There is no backup for {info.model} yet.")
        return _restore_file(driver, info, path)


# ---------------------------------------------------------------------------------------------- bridges
def to_manual_eq(eq: HwEq) -> ManualEq:
    """The device's EQ as an editable one. The editor knows PK/LSC/HSC only, so low-pass, high-pass, band-pass and
    all-pass bands are left out, and more than the editor's 12 bands keeps the strongest. A positive pre-gain
    becomes 0 (the editor's preamp is a cut)."""
    bands = strongest_filters([b for b in eq.bands if b.type in BAND_TYPES])
    return ManualEq([Band(b.type, b.fc, b.gain, b.q, b.enabled) for b in bands], min(eq.pregain, 0.0))


# ---------------------------------------------------------------------------------------------- local slot names
SLOT_NAME_MAX = 40  # characters; longer names are cut (the cards and the "Write to ..." button have to fit them)
_names_cache: tuple | None = None   # (path, data): SquigMatch is the only writer, and save_slot_name clears it


def slot_names_path() -> Path:
    return _config_dir() / "device-slot-names.json"


def load_slot_names() -> dict:
    """The user's slot names {device key: {slot id: name}}, read from disk once (the UI asks for every card on every
    redraw). Most devices can't store names, so these live on this computer only."""
    global _names_cache
    path = str(slot_names_path())   # follows SQUIGMATCH_HOME, so tests on another home folder get their own names
    if _names_cache is not None and _names_cache[0] == path:
        return _names_cache[1]
    try:
        data = json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        data = {}
    data = data if isinstance(data, dict) else {}
    _names_cache = (path, data)
    return data


def clean_slot_name(name) -> str:
    """A typed slot name as it is stored: whitespace collapsed, trimmed, at most SLOT_NAME_MAX characters."""
    return " ".join(str(name or "").split())[:SLOT_NAME_MAX].strip()


def save_slot_name(key: str, slot_id: int, name: str) -> str:
    """Give slot `slot_id` of device `key` a name (empty = back to the default). Returns the name as stored."""
    global _names_cache
    name = clean_slot_name(name)
    data = json.loads(json.dumps(load_slot_names()))   # a copy: the cached dict stays as read
    _names_cache = None
    names = data.setdefault(key, {})
    if name:
        names[str(int(slot_id))] = name
    else:
        names.pop(str(int(slot_id)), None)
    path = slot_names_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, indent=2), encoding="utf-8")
    os.replace(tmp, path)
    return name


def slot_names_of(key: str) -> dict[int, str]:
    """The names given to the slots of one device, {slot id: name}."""
    out = {}
    for k, v in (load_slot_names().get(key) or {}).items():
        try:
            if str(v).strip():
                out[int(k)] = str(v)
        except (TypeError, ValueError):
            continue
    return out


# ---------------------------------------------------------------------------------------------- DAC settings
DAC_LABELS = {"filter": "DAC filter", "gain_mode": "Gain mode"}
DAC_OPTIONS = {"filter": list(walkplay.DAC_FILTERS.items()), "gain_mode": [(0, "Mode 0"), (1, "Mode 1")]}
