"""What the desktop tab and the Android bridge call. The safety rules of docs/device-peq.md live here, not in the
drivers, so every device family gets them: fit before writing, back up before writing, verify after writing, one
operation at a time per device.

Protocol knowledge ported from devicePEQ by Jerome O'Flaherty (0BSD).
"""
from __future__ import annotations

import contextlib
import json
import math
import os
import re
import tempfile
import threading
import time
from dataclasses import dataclass, replace
from datetime import datetime
from pathlib import Path

import numpy as np

from .. import dsp, file_lock, safe_file
from ..problems import Problem
from ..manual_eq import BAND_TYPES, Band, ManualEq, strongest_filters
from . import devspec, walkplay
from .model import (BackupStale, DeviceError, DeviceInfo, DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq,
                    Slot)

TYPE_WORDS = {"PK": "peaking", "LSC": "low shelf", "HSC": "high shelf", "BP": "band-pass", "LPQ": "low-pass",
              "HPQ": "high-pass", "AP": "all-pass"}
Q_TOLERANCE = 0.01  # relative difference in Q a read-back may show and still count as written
PREGAIN_STEP = 0.1  # dB; a no-clip pregain is rounded down to this so the rounding can't bring clipping back


def pregain_step(info: DeviceInfo) -> float:
    """The device's pre-gain resolution: 0.1 dB (FiiO), whole dB where it is stored as an int8 (WalkPlay, KT Micro)."""
    return float(info.params.get("pregain_step", PREGAIN_STEP))

DEVICE_LOCK_WAIT_S = 30.0   # how long to wait for another SquigMatch window to finish with a device


class DeviceBusy(Problem, DeviceError):
    def __init__(self):
        super().__init__("Another SquigMatch window is using this device. Try again when it has finished.",
                         "device_busy")


class WriteIncomplete(Problem, DeviceError):
    """A write or restore failed after the slot's EQ was saved: the slot may hold part of the new one."""


class BadBackup(Problem, DeviceUnsupported):
    def __init__(self, message: str, path):
        super().__init__(message, "bad_backup", backup=str(path))


class DeviceLock:
    """One device's lock: reentrant between threads, and held against other SquigMatch processes (two windows, or
    the Qt and Compose apps) through a lock file that the system frees if the process dies."""

    def __init__(self, key: str):
        self.key = key
        self._thread = threading.RLock()
        self._depth = 0
        self._fd = None

    def acquire(self, blocking: bool = True, timeout: float = -1) -> bool:
        if not self._thread.acquire(blocking, timeout):
            return False
        if self._depth == 0:
            try:
                self._fd = file_lock.acquire(_lock_path(self.key), DEVICE_LOCK_WAIT_S if blocking else 0.0)
            except file_lock.LockTimeout:
                self._thread.release()
                if not blocking:
                    return False
                raise DeviceBusy() from None
            except OSError:
                self._fd = None     # no writable temp folder: the in-process lock still applies
        self._depth += 1
        return True

    def release(self) -> None:
        self._depth -= 1
        if self._depth == 0 and self._fd is not None:
            fd, self._fd = self._fd, None
            file_lock.release(fd)
        self._thread.release()

    def __enter__(self):
        self.acquire()
        return self

    def __exit__(self, *exc):
        self.release()


def _lock_path(key: str) -> Path:
    # per user, not per data folder: the Qt and Compose apps have different homes but the same devices
    return Path(tempfile.gettempdir()) / "squigmatch-device-locks" / f"{safe_name(key)}.lock"


_locks: dict[str, DeviceLock] = {}
class _WriteGate:
    """For an app that is closing: a write or restore that has begun is waited for, one that hasn't is refused, and
    a read that is switching slots is waited for while it puts the playing one back. Both sides go through one
    condition, so nothing can slip between the check and the registration.
    "Begun" is per thread, from begin_sending() or begin_switching() until call_finished()."""

    def __init__(self):
        self._changed = threading.Condition()
        self._closing = False
        self._senders: set[int] = set()

    def begin(self) -> None:
        with self._changed:
            if self._closing and threading.get_ident() not in self._senders:
                self.refuse_if_closing()
            self._senders.add(threading.get_ident())

    def begin_switching(self) -> bool:
        with self._changed:
            if self._closing and threading.get_ident() not in self._senders:
                return False
            self._senders.add(threading.get_ident())
            return True

    @property
    def closing(self) -> bool:
        return self._closing

    def refuse_if_closing(self) -> None:
        if self._closing:
            raise DeviceError("SquigMatch is closing. Nothing was written.")

    def finished(self) -> None:
        with self._changed:
            self._senders.discard(threading.get_ident())
            self._changed.notify_all()

    def close(self) -> None:
        with self._changed:
            self._closing = True

    def wait(self, timeout_s: float) -> bool:
        with self._changed:
            return self._changed.wait_for(lambda: not self._senders, timeout_s)


_writes = _WriteGate()


def begin_sending() -> None:
    """Call before a write or restore first touches the device. DeviceError once close_for_writes() was called."""
    _writes.begin()


def _switching_stop(should_stop):
    """For a read about to switch slots: the stop test to use while it does. The end of input then makes it stop
    early and waits for it to select the playing slot again; a read begun after that switches nothing."""
    if not _writes.begin_switching():
        return lambda: True
    return lambda: _writes.closing or bool(should_stop and should_stop())


def call_finished() -> None:
    """The request this thread was serving has returned (needed only by a process that uses wait_for_writes)."""
    _writes.finished()


def close_for_writes() -> None:
    _writes.close()


def wait_for_writes(timeout_s: float) -> bool:
    """Wait for the writes and restores that have started sending; False if some are still running."""
    return _writes.wait(timeout_s)


_locks_guard = threading.Lock()
_resume_slots: dict[str, int] = {}


def device_lock(key: str) -> DeviceLock:
    """The lock of one device. write_with_backup and restore_backup_file hold it for their whole run; take it
    yourself (`with device_lock(info.key):`) around any other multi-step operation on that device."""
    with _locks_guard:
        lock = _locks.get(key)
        if lock is None:
            lock = _locks[key] = DeviceLock(key)
        return lock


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
    """What the file remembers. On models with "slot_memory" 2, copies without that mark are left out: versions up to
    9.1.3 read them too soon after the slot change, so they may hold another slot's EQ."""
    slots = _load_file(info).get("slots")
    need = info.params.get("slot_memory", 1)
    return {k: v for k, v in slots.items() if isinstance(v, dict) and v.get("memory", 1) == need} \
        if isinstance(slots, dict) else {}


def _parse_memory(raw: bytes) -> dict:
    data = safe_file.parse_json(raw)
    if not isinstance(data, dict):
        raise ValueError("not a slot-memory file")
    return data


def _save_file(info: DeviceInfo, slots: dict | None = None, missing: list | None = None,
               bank: str | None = None) -> None:
    """Change the slot-memory file: `slots` are added to what it holds, `missing` and `bank` replace theirs, and
    whatever isn't given stays. Never raises; a file that can't be read is left as it is."""
    try:
        path = _slots_path(info)
        with safe_file.editing(path, "what the device's slots held", _parse_memory) as (old, _raw):
            old = old or {}
            held = old.get("slots")
            data = {"version": 1, "device": info.key,
                    "slots": {**(held if isinstance(held, dict) else {}), **(slots or {})},
                    "missing": missing if missing is not None else old.get("missing", [])}
            kept_bank = bank if bank is not None else old.get("bank")
            if kept_bank:
                data["bank"] = kept_bank
            safe_file.save(path, "what the device's slots held", json.dumps(data, indent=2).encode("utf-8"))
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
    data = {}
    saved = datetime.now().isoformat(timespec="seconds")
    mark = {"memory": info.params["slot_memory"]} if "slot_memory" in info.params else {}
    for slot, eq in eqs.items():
        data[str(int(slot))] = {"eq": eq_to_dict(eq), "saved": saved, "source": source, **mark}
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


def alt_bank_info(info: DeviceInfo) -> DeviceInfo:
    """`info` with the alternate user slot bank, to try it: nothing is remembered."""
    alt = info.params.get("alt_user_slots") or ()
    alt_off = info.params.get("alt_disabled_slot")
    return replace(
        info,
        slots=tuple(s for s in info.slots if not s.writable) + tuple(alt),
        disabled_slot=alt_off if alt_off is not None else info.disabled_slot,
        params={**info.params, "alt_user_slots": ()},
    )


def trial_bank_info(info: DeviceInfo) -> DeviceInfo:
    """alt_bank_info plus the older bank's user and EQ-off slots, so that what an older unit was playing can be
    selected again when it turns out not to have the alternate slot."""
    work = alt_bank_info(info)
    older = tuple(s for s in info.slots if s.writable)
    if info.disabled_slot not in (None, work.disabled_slot):
        older += (Slot(info.disabled_slot, "EQ off", False),)
    return replace(work, slots=work.slots + older)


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


def _read_hw_slot_names(driver, info: DeviceInfo) -> dict[int, str]:
    """Pull custom slot names from hardware when supported; sync custom names into local store. Never raises."""
    if not hasattr(driver, "slot_name_limit") or driver.slot_name_limit() <= 0:
        return {}
    try:
        hw_names = driver.read_slot_names() or {}
    except Exception:  # noqa: BLE001 - optional metadata must never block an EQ read
        return {}
    if hw_names:
        sync_hardware_slot_names(info, hw_names)
    return hw_names


def read_active_slot(driver, info: DeviceInfo) -> dict:
    """Read only the currently active slot (non-disruptive initial connect read: never switches audio through
    other slots). Returns {"slot", "eq", "eqs", "dac", "info", "slot_names"}."""
    slot = driver.read_slot()
    info = resolve_info(driver, info, active=slot)
    eq = HwEq((), 0.0) if slot is not None and slot == info.disabled_slot else driver.read_eq()
    eqs = {slot: eq} if slot is not None and info.slot(slot) is not None else {}
    hw_names = _read_hw_slot_names(driver, info)
    return {"slot": slot, "eq": eq, "eqs": eqs, "dac": driver.dac_settings(), "info": info, "slot_names": hw_names}


def read_slot_eq(driver, info: DeviceInfo, slot_id: int) -> dict:
    """Lazily read a single slot by selecting it, reading its EQ, and restoring the playing slot."""
    with device_lock(info.key):
        active = driver.read_slot()
        info = resolve_info(driver, info, active=active)
        if active == slot_id:
            eq = HwEq((), 0.0) if active == info.disabled_slot else driver.read_eq()
            eqs = {slot_id: eq} if info.slot(slot_id) is not None else {}
            return {"slot": active, "eq": eq, "eqs": eqs, "missing": [], "dac": driver.dac_settings(), "info": info}
        if info.params.get("no_select_back"):
            # what is playing couldn't be selected again, so nothing is switched just to read a slot
            return {"slot": active, "eq": driver.read_eq(), "eqs": {}, "missing": [], "dac": driver.dac_settings(),
                    "info": info}
        if not _writes.begin_switching():
            raise DeviceError("SquigMatch is closing. The slot wasn't read.")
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
    should_stop = _switching_stop(should_stop)
    todo = [s for s in real if s.id != active and (s.writable or s.id not in known)]
    probed = False
    try:
        for n, s in enumerate(todo, 1):
            if should_stop():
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
        if alt and cur_writable and cur_writable.issubset(set(missing)) and not should_stop():
            info = _apply_alt_users(driver, info, alt)
            for n, s in enumerate(alt, 1):
                if should_stop():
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
    hw_names = _read_hw_slot_names(driver, info)
    return {"slot": end_slot, "eq": eq, "eqs": eqs, "missing": sorted(set(missing)),
            "dac": driver.dac_settings(), "info": info, "slot_names": hw_names}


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
    should_stop = _switching_stop(should_stop)
    switched = False
    for n, s in enumerate(real, 1):
        # once switched, only stop when it is known what to select again
        if should_stop() and (not switched or (not playing.bands and info.disabled_slot is not None)
                              or any(_eq_distance(playing, e) == 0 for e in eqs.values())):
            break
        if report:
            report(f"Reading {s.name} ({n} of {len(real)})…")
        driver.select_slot(s.id)
        switched = True
        got = driver.read_slot()
        if got is not None and got != s.id:
            missing.append(s.id)
            continue
        eqs[s.id] = driver.read_eq()
    if switched and info.disabled_slot is not None and not playing.bands and all(eq.bands for eq in eqs.values()):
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
    hw_names = _read_hw_slot_names(driver, info)
    return {"slot": end_slot, "eq": eq, "eqs": eqs, "missing": sorted(set(missing)),
            "dac": driver.dac_settings(), "info": info, "slot_names": hw_names}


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
                                              "enabled": b.enabled,
                                              **({} if b.code is None else {"code": b.code})} for b in eq.bands]}


def eq_from_dict(d: dict) -> HwEq:
    for b in d.get("bands", []):
        if b.get("code") is not None and not 0 <= b["code"] <= 0xFFFF:     # a type code is two bytes
            raise ValueError(f"band type code {b['code']!r}")
    return HwEq(tuple(HwBand(str(b["type"]), float(b["fc"]), float(b["gain"]), float(b["q"]),
                             bool(b.get("enabled", True)), None if b.get("code") is None else int(b["code"]))
                      for b in d.get("bands", [])), float(d.get("pregain", 0.0)))


def _save_backup(info: DeviceInfo, slot: int, eq: HwEq, active: int | None, kind: str = "write") -> Path:
    """`kind` "write" is taken before a write, "restore" holds what a restore replaced."""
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
            "kind": kind,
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


def _read_backup(path: Path) -> dict:
    """A backup file as {"slot", "eq" (HwEq), "saved", "kind", "active_before", "model", "device" ("" if none)}."""
    data = json.loads(path.read_text(encoding="utf-8"))
    return {"slot": int(data["slot"]), "eq": eq_from_dict(data["eq"]), "saved": str(data.get("saved", "")),
            "kind": "restore" if data.get("kind") == "restore" else "write",
            "active_before": data.get("active_before"), "model": str(data.get("model") or ""),
            "device": str(data.get("device") or "")}


def _latest_backup(info: DeviceInfo) -> Path | None:
    """The newest backup taken before a write. Copies a restore made of what it replaced are left out, so that
    restoring "the last backup" twice gives the same result, and so are files of another device."""
    for path in sorted(backup_dir(info).glob("*.json"), reverse=True):
        try:
            data = _read_backup(path)
            if data["kind"] == "restore" or data["device"] not in ("", info.key):
                continue
        except (OSError, ValueError, KeyError, TypeError, AttributeError):
            pass    # damaged: restoring says so, rather than silently using an older one
        return path
    return None


def list_backups(info: DeviceInfo) -> list[dict]:
    """This device's readable backups, newest first: _read_backup's fields plus "path"."""
    out = []
    for path in sorted(backup_dir(info).glob("*.json"), reverse=True):
        try:
            out.append({"path": str(path), **_read_backup(path)})
        except (OSError, ValueError, KeyError, TypeError, AttributeError):
            continue
    return out


def own_backup(info: DeviceInfo, path) -> Path:
    """`path` when it is a backup file in this device's own backup folder; BadBackup otherwise."""
    p = Path(path)
    try:
        real, folder = p.resolve(), backup_dir(info).resolve()
    except OSError:
        raise BadBackup(f"There is no backup for {info.model} at {p}.", p) from None
    if os.path.normcase(str(real.parent)) != os.path.normcase(str(folder)) or real.suffix.lower() != ".json":
        raise BadBackup(f"{p} isn't one of this {info.model}'s backups, so it wasn't written.", p)
    if not real.is_file():
        raise BadBackup(f"There is no backup for {info.model} at {p}.", p)
    return real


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
        wgain = w.gain if w.enabled or w.code is not None else 0.0
        if w.code != g.code and (w.code is not None or w.enabled):
            diffs.append(f"band {i} type: wrote {w.type if w.code is None else w.code}, "
                         f"device has {g.type if g.code is None else g.code}")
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


def _settle(eq: HwEq, info: DeviceInfo) -> HwEq:
    """`eq` as read from a device, with a value that the device's rounding put just outside a limit back on it.
    Values further outside were really stored there and stay as they are."""
    p = info.profile

    def near(v, lo, hi, tol):
        if v < lo <= v + tol + 1e-9:
            return lo
        if v > hi >= v - tol - 1e-9:
            return hi
        return v

    gain_tol = max(p.gain_step, float(info.params.get("gain_tol", 0.0)))
    fc_rel = float(info.params.get("fc_rel_tol", 0.0))
    bands = []
    for b in eq.bands:
        glo, ghi, qlo, qhi = p.limits(b.type)
        bands.append(replace(b, fc=near(b.fc, p.fc_min, p.fc_max, max(p.fc_step, abs(b.fc) * fc_rel)),
                             gain=near(b.gain, glo, ghi, gain_tol),
                             q=near(b.q, qlo, qhi, max(p.q_step, abs(b.q) * Q_TOLERANCE))))
    lo, hi = info.pregain_range
    # below one step: a value a whole step outside was really stored there
    pre_tol = max(pregain_step(info) / 2, float(info.params.get("gain_tol", 0.0)))
    return HwEq(tuple(bands), near(eq.pregain, lo, hi, pre_tol))


def _check_can_go_back(driver, info: DeviceInfo, current: HwEq, slot: int) -> None:
    """Refuse a write over an EQ that Undo could not write back."""
    try:
        driver.check_restorable(_settle(current, info))
    except DeviceUnsupported as e:
        raise DeviceUnsupported(f"SquigMatch couldn't write back what slot {slot} holds now, so it hasn't been "
                                f"changed. {e} Nothing was written.") from e


def _write_and_verify(driver, info: DeviceInfo, eq: HwEq, slot: int) -> tuple[list[str], HwEq]:
    # WalkPlay writes are fire-and-forget (no ACK) and some MCUs (TTGK TE-C / Black Pearl v1) occasionally drop a
    # band or pre-gain packet; retry once automatically if read-back finds a mismatch.
    attempts = 2 if info.family == "walkplay" else 1
    diffs, got = [], HwEq((), 0.0)
    for attempt in range(attempts):
        # DeviceUnsupported means "refused, nothing sent". That is only true of the first write_eq's own checks:
        # from a retry or the read-back it becomes an ordinary device error.
        try:
            driver.write_eq(eq, slot)
        except DeviceUnsupported as e:
            if not attempt:
                raise
            raise DeviceProtocolError(str(e)) from e
        try:
            # The slot first: write_eq ends by selecting it, and some models (SnowSky Melody) only answer the slot
            # question truthfully straight after a select.
            active = driver.read_slot()
            got = driver.read_eq()
        except DeviceUnsupported as e:
            raise DeviceProtocolError(str(e)) from e
        diffs = compare_eq(eq, got, info) or getattr(driver, "exact_diffs", list)()
        if active is not None and active != slot:
            diffs.append(f"active slot: selected {slot}, device reports {active}")
        if not diffs:
            break
    return diffs, got


def _put_back(driver, info: DeviceInfo, active: int | None, slot: int, error: BaseException) -> None:
    """After a refusal with nothing written to `slot`: select what was playing again (left alone when that isn't
    known). If that fails, the refusal is raised again saying so."""
    if active is None or active == slot:
        return
    try:
        if active == info.disabled_slot:
            # the slot EQ on returns to stays what it was, not the one selected for this write
            before, own = resume_slot(info), getattr(driver, "_resume_slot", None)
            set_enabled(driver, info, False)
            set_resume_slot(info, before)
            if hasattr(driver, "_resume_slot"):
                driver._resume_slot = own
        else:
            driver.put_back(active)
    except Exception as e:  # noqa: BLE001
        # the same kind of error, so that the advice shown for it stays
        kinds = (DeviceTimeout, DeviceProtocolError, DeviceUnsupported, DeviceError, OSError)
        kind = next((k for k in kinds if isinstance(error, k)), DeviceError)

        def sentence(err):
            text = str(err).strip() or type(err).__name__
            return text if text.endswith((".", "!", "?")) else f"{text}."
        second = sentence(e) if kind is not OSError else str(e).strip() or type(e).__name__  # shown in brackets
        raise kind(f"{sentence(error)} SquigMatch also couldn't put back what was playing: {second}") from error


def _select_and_read(driver, info: DeviceInfo, slot: int, check=None,
                     kind: str = "write") -> tuple[int | None, HwEq, Path]:
    """(the slot that was playing, what `slot` holds now, its backup), with `slot` selected and confirmed, so that
    what is read is what is about to be overwritten. `check(current_eq)` may refuse. On any failure nothing has
    been written and the playing slot is put back."""
    begin_sending()     # before the first select: refused without touching the device, or waited for
    active = driver.read_slot()
    # A slot_echo model can't say what plays: read_slot() is only what SquigMatch last selected (or None),
    # and the user may have changed slots on the device since. Never trust it for what read_eq() will return.
    select = active is None or active != slot or bool(info.params.get("slot_echo"))
    path = None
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
        driver.check_current(current)
        if check:
            check(current)
        if kind == "write":
            _check_can_go_back(driver, info, current, slot)
        path = _save_backup(info, slot, current, active, kind=kind)
        _writes.refuse_if_closing()     # the last moment before the first EQ packet
    except BaseException as e:
        if path is not None:
            with contextlib.suppress(OSError):
                path.unlink(missing_ok=True)    # it must not pass for the backup of an earlier write
        if select:
            _put_back(driver, info, active, slot, e)
        raise
    return active, current, path


def _write_after_backup(driver, info: DeviceInfo, eq: HwEq, slot: int, active: int | None, backup: Path, code: str,
                        **data) -> tuple[list[str], HwEq]:
    """_write_and_verify once the slot's EQ is in `backup`: any failure says the slot may be partly written."""
    try:
        return _write_and_verify(driver, info, eq, slot)
    except DeviceUnsupported as e:
        if isinstance(e, BackupStale):
            with contextlib.suppress(OSError):
                backup.unlink(missing_ok=True)      # it may hold another preset: Undo must not write it
        _put_back(driver, info, active, slot, e)
        raise   # refused before anything was sent
    except Exception as e:
        raise WriteIncomplete(
            f"{str(e).strip() or type(e).__name__} Slot {slot} may be partly written. The EQ it held before is "
            f"saved in {backup}.", code, backup=str(backup), slot=slot, device=info.key, **data) from e


def _check_write(driver, eq: HwEq, slot: int) -> None:
    check = getattr(driver, "check_write", None)
    if check is not None:
        check(eq, slot)


def write_with_backup(driver, info: DeviceInfo, eq: HwEq, slot: int) -> dict:
    """Back up the slot's current EQ, write `eq` to it, read it back and compare.

    Returns {"backup": path, "verified": bool, "diffs": [text, ...], "read_back": eq_to_dict of what was read}.
    Until the backup exists, errors from the device (DeviceTimeout ...) propagate and nothing has been written;
    after it, they raise WriteIncomplete with the backup and slot. The target slot is selected and confirmed
    first, so that what is backed up is what is about to be overwritten.
    """
    eq = HwEq(tuple(replace(b, code=None) for b in eq.bands), eq.pregain)   # a raw code is only ever restored
    with device_lock(info.key):
        _check_write(driver, eq, slot)
        active, _current, path = _select_and_read(driver, info, slot,
                                                  lambda now: check_preamp_read_only(info, eq, now.pregain))
        diffs, got = _write_after_backup(driver, info, eq, slot, active, path, "write_incomplete")
        if not diffs:
            remember_slot(info, slot, got, "written")
    return {"backup": str(path), "verified": not diffs, "diffs": diffs, "read_back": eq_to_dict(got)}


def state_after_write(driver, info: DeviceInfo, slot: int | None, read_back: dict) -> dict:
    """read_active_slot for after a write or restore. That has already happened, so a failure here never raises:
    the result then has "state_available" False, and `slot` / `read_back` (what was read straight after writing)
    in place of the current state."""
    try:
        return {**read_active_slot(driver, info), "state_available": True}
    except Exception as e:  # noqa: BLE001
        return {"slot": slot, "eq": eq_from_dict(read_back), "eqs": {}, "dac": {}, "info": info,
                "state_available": False, "state_error": str(e).strip() or type(e).__name__}


def _restore_file(driver, info: DeviceInfo, path: Path, then_slot: int | None = None) -> dict:
    try:
        data = _read_backup(path)
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        raise BadBackup(f"The backup {path} can't be read, so nothing was written.", path) from None
    slot = data["slot"]
    if data["device"] not in ("", info.key):
        raise BadBackup(f"The backup {path} belongs to another device, so nothing was written.", path)
    # Every backup SquigMatch writes names its device. A file without one is written like any other EQ: within our
    # limits, and without raw type codes.
    ours = bool(data["device"])
    eq = data["eq"] if ours else HwEq(tuple(replace(b, code=None) for b in data["eq"].bands), data["eq"].pregain)
    # A slot of the alternate bank before that bank is known (the write to it failed part way): try that bank.
    # The select is confirmed before anything is written, and the bank is only remembered after the restore.
    unresolved = None
    if info.slot(slot) is None and any(s.id == slot for s in info.params.get("alt_user_slots") or ()):
        # keep the older bank's slots too, so that a refused restore can select again what was playing
        unresolved, info = info, trial_bank_info(info)
        if driver.read_slot() == unresolved.disabled_slot:
            info = replace(info, disabled_slot=unresolved.disabled_slot)
        if getattr(driver, "info", None) is unresolved:
            driver.info = info
    try:
        driver.restoring = ours    # the backup's own values, also outside our limits
        try:
            _check_write(driver, eq, slot)
            active, _current, replaced = _select_and_read(driver, info, slot, kind="restore")
            diffs, got = _write_after_backup(driver, info, _settle(eq, info), slot, active, replaced,
                                             "restore_incomplete", restoring=str(path))
        finally:
            driver.restoring = False
    except BaseException:
        if unresolved is not None:
            driver.info = unresolved
        raise
    if unresolved is not None:
        work, info = info, resolve_info(None, unresolved, active=slot)    # the older slots aren't on this unit
        if getattr(driver, "info", None) is work:
            driver.info = info
    if not diffs:
        remember_slot(info, slot, got, "restored")
    warnings = []
    if then_slot is not None and then_slot != slot:
        try:
            if then_slot == info.disabled_slot:
                set_enabled(driver, info, False)
            elif info.slot(then_slot) is not None:
                driver.select_slot(then_slot)
            elif unresolved is not None:
                warnings.append(f"The backup was restored, but the previous slot couldn't be selected again: "
                                f"{info.model} has no slot {then_slot}.")
            else:
                driver.put_back(then_slot)    # a factory preset that was playing (BTR17 over Bluetooth)
        except Exception as e:  # noqa: BLE001 - the restore itself is done
            warnings.append(f"The backup was restored, but the previous slot couldn't be selected again: {e}")
    return {"restored": str(path), "slot": slot, "verified": not diffs, "diffs": diffs,
            "replaced_backup": str(replaced), "read_back": eq_to_dict(got), "warnings": warnings}


def restore_backup_file(driver, info: DeviceInfo, path, then_slot: int | None = None) -> dict:
    """Write a specific backup file of this device back to the slot it came from (verified), and optionally
    restore `then_slot` afterwards. What the slot holds is backed up first ("replaced_backup")."""
    with device_lock(info.key):
        return _restore_file(driver, info, own_backup(info, path), then_slot=then_slot)


def restore_last_backup(driver, info: DeviceInfo) -> dict:
    """Write the newest before-a-write backup of this device back to the slot it came from (verified). What the
    slot holds is backed up first, without becoming the "newest", so restoring twice gives the same result."""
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
_names_cache: tuple | None = None   # ((path, what the file looked like), data)
NAMES_WHAT = "your slot names"
_names_failed: tuple | None = None  # (path, when it last could not be read)
NAMES_RETRY_S = 3.0


def slot_names_path() -> Path:
    return _config_dir() / "device-slot-names.json"


def _parse_names(raw: bytes) -> tuple[dict, bool]:
    """({device key: {slot id: name}}, whether something in the file had to be left out)."""
    data = safe_file.parse_json(raw)
    if not isinstance(data, dict):
        raise ValueError("not a slot-name file")
    good = {k: v for k, v in data.items() if isinstance(v, dict)}
    return good, len(good) != len(data)


def _file_stamp(path: Path):
    try:
        st = path.stat()
    except OSError:
        return None
    return st.st_mtime_ns, st.st_size, st.st_ino


def load_slot_names() -> dict:
    """The user's slot names {device key: {slot id: name}}, read again only when the file changed (the UI asks for
    every card on every redraw; another app may have renamed a slot). Most devices can't store names, so these live
    on this computer only."""
    global _names_cache, _names_failed
    path = slot_names_path()        # follows SQUIGMATCH_HOME, so tests on another home folder get their own names
    stamp = (str(path), _file_stamp(path))
    if _names_cache is not None and _names_cache[0] == stamp:
        return _names_cache[1]
    last = _names_cache[1] if _names_cache is not None and _names_cache[0][0] == str(path) else {}
    if _names_failed is not None and _names_failed[0] == str(path) and time.monotonic() - _names_failed[1] < NAMES_RETRY_S:
        return last
    try:
        raw = safe_file.read_bytes(path, wait_s=0)     # never wait: this runs on the window's thread
        data = {} if raw is None else _parse_names(raw)[0]
    except ValueError:
        data = {}
    except OSError:                  # busy or not allowed: ask again in a moment
        _names_failed = (str(path), time.monotonic())
        return last
    _names_failed = None
    _names_cache = (stamp, data)
    return data


def clean_slot_name(name) -> str:
    """A typed slot name as it is stored: whitespace collapsed, trimmed, at most SLOT_NAME_MAX characters."""
    return " ".join(str(name or "").split())[:SLOT_NAME_MAX].strip()


def save_slot_name(key: str, slot_id: int, name: str) -> str:
    """Give slot `slot_id` of device `key` a name (empty = back to the default). Returns the name as stored.
    OSError (a message for people) when it can't be saved; the file is then as it was."""
    global _names_cache, _names_failed
    name = clean_slot_name(name)
    path = slot_names_path()
    with safe_file.editing(path, NAMES_WHAT, _parse_names) as (found, raw):
        data, left_out = found or ({}, False)
        if left_out:
            try:
                safe_file.keep_copy(path, raw)
            except OSError as e:
                raise OSError(f"Could not save {NAMES_WHAT} ({e.strerror or e}).") from None
        names = data.setdefault(key, {})
        if name:
            names[str(int(slot_id))] = name
        else:
            names.pop(str(int(slot_id)), None)
        safe_file.save(path, NAMES_WHAT, json.dumps(data, indent=2).encode("utf-8"))
        _names_cache = ((str(path), "saved"), data)     # read again, and shown meanwhile if that fails
        _names_failed = None
    return name


def merge_slot_names(raw: bytes, path=None) -> tuple[int, int]:
    """Add another file's slot names for the slots that have none here. (how many were new, how many could not be
    read); ValueError when it isn't a slot-name file."""
    path = Path(path) if path is not None else slot_names_path()
    others = safe_file.parse_json(raw)
    if not isinstance(others, dict):
        raise ValueError("not a slot-name file")
    good, bad = [], 0
    for key, names in others.items():
        if not isinstance(names, dict):
            bad += 1
            continue
        for slot, name in names.items():
            if isinstance(name, str) and slot.isdecimal():
                if clean_slot_name(name):
                    good.append((key, str(int(slot)), clean_slot_name(name)))
            else:
                bad += 1
    if not good:
        return 0, bad
    with safe_file.editing(path, NAMES_WHAT, _parse_names) as (found, here):
        data, left_out = found or ({}, False)
        added = 0
        for key, slot, name in good:
            names = data.setdefault(key, {})
            if slot not in names:
                names[slot] = name
                added += 1
        if added:
            if left_out:
                safe_file.keep_copy(path, here)
            safe_file.save(path, NAMES_WHAT, json.dumps(data, indent=2).encode("utf-8"))
    return added, bad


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


def hardware_slot_name_limit(info: DeviceInfo | None) -> int:
    """Max on-device slot name length (chars/bytes) for `info`, or 0 when names are local only."""
    if info is None or not info.supported:
        return 0
    return max(0, int(info.params.get("hw_slot_name_limit", 0) or 0))


def hardware_slot_name_rule(info: DeviceInfo | None) -> tuple[int, str, str]:
    """Return `(max_len, charset, advice)` for slot names on `info`.

    `charset` is one of:
    - `"word"`: ASCII `[A-Za-z0-9_]` (FiiO USB HID `0x30`, 5 or 8 chars)
    - `"ascii"`: printable ASCII `0x20..0x7E` (FiiO BT `f66_3`/`f66_2`/`tws1`, 8 chars)
    - `"utf8"`: UTF-8 capped by encoded byte length (Qudelix USB/BT, 32 bytes)
    - `"local"`: stored on this computer only (up to `SLOT_NAME_MAX` chars)
    """
    hw_limit = hardware_slot_name_limit(info)
    if hw_limit <= 0 or info is None:
        return SLOT_NAME_MAX, "local", f"Saved on this computer only (max {SLOT_NAME_MAX} chars)"
    charset = str(info.params.get("hw_slot_name_charset") or "").strip().lower()
    if not charset:
        charset = "word" if info.family == "fiio" else ("utf8" if info.family == "qudelix" else "ascii")
    if charset == "word":
        return hw_limit, "word", f"Device limit: max {hw_limit} chars (letters, numbers, _ only)"
    if charset == "utf8":
        return hw_limit, "utf8", f"Device limit: max {hw_limit} UTF-8 bytes"
    return hw_limit, "ascii", f"Device limit: max {hw_limit} ASCII chars"


def _trim_utf8(text: str, max_bytes: int) -> str:
    raw = text.encode("utf-8")
    if len(raw) <= max_bytes:
        return text
    out = []
    used = 0
    for ch in text:
        cb = ch.encode("utf-8")
        if used + len(cb) > max_bytes:
            break
        out.append(ch)
        used += len(cb)
    return "".join(out)


def sanitize_slot_name(name: str, info: DeviceInfo | None = None, *,
                       max_len: int | None = None, charset: str | None = None) -> str:
    """Clean and strictly enforce the device's slot-name length and character-set rules."""
    rule_len, rule_cs, _ = hardware_slot_name_rule(info)
    limit = rule_len if max_len is None else max(1, int(max_len))
    cs = (rule_cs if charset is None else str(charset)).lower()
    text = str(name or "")
    if cs == "word":
        return re.sub(r"[^A-Za-z0-9_]", "", text)[:limit]
    if cs == "ascii":
        ascii_only = "".join(ch for ch in text if 32 <= ord(ch) <= 126)
        return " ".join(ascii_only.split())[:limit].strip()
    collapsed = " ".join(text.split()).strip()
    if cs == "utf8":
        return _trim_utf8(collapsed, limit).strip()
    return collapsed[:limit].strip()


# ---- smart model/match slot-name shortener
_SKIP_SUGGEST_NAMES = frozenset({
    "eq editor", "reset to flat", "clipboard", "copied eq",
    "last iem fit", "last headphone fit",
})

_BRAND_PREFIXES = (
    "dan clark audio", "audio-technica", "audio technica", "campfire audio", "empire ears",
    "kiwi ears", "64 audio", "tin hifi", "dan clark", "headphones.com",
    "hifiman", "sennheiser", "moondrop", "fiio", "jadeaudio", "snowsky", "tanchjim",
    "truthear", "thieaudio", "aful", "dunu", "7hz", "letshuoer", "focal", "beyerdynamic",
    "audeze", "meze", "akg", "shure", "etymotic", "sony", "apple", "samsung", "bose",
    "beats", "jbl", "grado", "koss", "philips", "denon", "fostex", "stax", "zmf", "sivga",
    "sendy", "harmonicdyne", "neumann", "modhouse", "hedd", "simgot", "tangzu", "ziigaat",
    "xenns", "mangird", "softears", "seeaudio", "kefine", "juzear", "nicehck", "tripowin",
    "bgvp", "ikko", "final", "blon", "kz", "cca", "epz", "qkz", "drop", "massdrop",
    "technics", "anker", "soundcore", "qudelix", "walkplay", "topping", "crinacle", "crinear",
    "hangout", "hifi",
)

_FILLER_WORDS = frozenset({
    "edition", "series", "audio", "headphones", "headphone", "earphones", "earphone",
    "iem", "iems", "tws", "wireless", "in-ear", "over-ear", "open-back", "closed-back",
    "planar", "dynamic", "hybrid", "tribrid", "monitor", "monitors", "version", "ver",
    "gen", "generation", "model", "new", "the", "by", "x", "oe", "ie", "target", "curve",
})

_KNOWN_ABBREV = {
    "organic": "ORG", "stealth": "STL", "unveiled": "UNV", "harman": "HRM",
    "diffuse": "DF", "neutral": "NTR", "balanced": "BAL", "studio": "STU",
    "reference": "REF", "bass": "BAS", "warm": "WRM", "bright": "BRT",
    "vocal": "VOC", "monarch": "MNR", "blessing": "BLS", "performer": "PFM",
    "susvara": "SUS", "sundara": "SND", "ananda": "ANA", "arya": "ARY",
    "utopia": "UTP", "clear": "CLR", "dusk": "DSK", "variations": "VAR",
    "kato": "KTO", "chu": "CHU", "zero": "ZRO", "nova": "NVA", "hexa": "HXA",
    "oracle": "ORC", "prestige": "PRS", "hype": "HYP", "mega5est": "M5E",
    "meta": "MTA", "classic": "CLS", "signature": "SIG", "original": "OG",
}

_ROMAN_MK = {"i": "1", "ii": "2", "iii": "3", "iv": "4", "v": "5", "vi": "6"}


def _strip_brands(text: str) -> str:
    s = " ".join(str(text or "").split()).strip()
    changed = True
    while changed and s:
        changed = False
        low = s.lower()
        for b in _BRAND_PREFIXES:
            if low.startswith(b + " ") and len(s) > len(b) + 1:
                s = s[len(b):].strip()
                changed = True
                break
    return s


def _normalize_model_tokens(text: str) -> list[str]:
    """Strip brand & filler words and merge split model codes (e.g. 'HD 650' -> 'HD650', 'Mk IV' -> 'MK4')."""
    s = _strip_brands(text)
    raw = re.findall(r"[A-Za-z0-9]+", s)
    if not raw:
        return []
    merged: list[str] = []
    i = 0
    while i < len(raw):
        tok = raw[i]
        low = tok.lower()
        # Normalize MkIV / Mk IV -> MK4
        m_mk = re.fullmatch(r"mk([ivx]+|\d+)", low)
        if m_mk:
            suf = _ROMAN_MK.get(m_mk.group(1), m_mk.group(1))
            merged.append("MK" + suf.upper())
            i += 1
            continue
        if low == "mk" and i + 1 < len(raw):
            nxt = raw[i + 1].lower()
            if nxt in _ROMAN_MK or nxt.isdigit():
                merged.append("MK" + _ROMAN_MK.get(nxt, nxt).upper())
                i += 2
                continue
        # Merge 1-3 letter prefix + number (HD 650 -> HD650, DT 1990 -> DT1990, HE 1000 -> HE1000)
        if tok.isalpha() and 1 <= len(tok) <= 3 and low not in _FILLER_WORDS and i + 1 < len(raw):
            nxt = raw[i + 1]
            if re.fullmatch(r"\d+[A-Za-z]?", nxt) and not (len(nxt) == 4 and nxt.startswith(("19", "20"))):
                merged.append((tok + nxt).upper())
                i += 2
                continue
        merged.append(tok)
        i += 1
    kept = [t for t in merged if t.lower() not in _FILLER_WORDS]
    return kept or merged


def _abbreviate_word(word: str, budget: int) -> str:
    if budget <= 0 or not word:
        return ""
    low = word.lower()
    if low in _KNOWN_ABBREV:
        return _KNOWN_ABBREV[low][:budget]
    # Compact thousands (HE1000 -> HE1K, 1000 -> 1K)
    compact = re.sub(r"000(?=$|[A-Za-z])", "K", word.upper())
    if len(compact) <= budget:
        return compact
    # Strip trailing digits' prefix letters if purely digits fit (HD650 -> 650 at budget 3)
    m_code = re.fullmatch(r"[A-Z]{1,2}(\d+[A-Z]?)", compact)
    if m_code and len(m_code.group(1)) <= budget:
        return m_code.group(1)
    # Keep first char + consonants (vowel-dropped), fallback to prefix
    if word.isalpha() and len(word) > budget:
        first = word[0].upper()
        rest_cons = "".join(ch.upper() for ch in word[1:] if ch.lower() not in "aeiou")
        if len(first + rest_cons) >= budget:
            return (first + rest_cons)[:budget]
    return compact[:budget]


def _condense_model(text: str, budget: int) -> str:
    """Condense one headphone/IEM/target name into at most `budget` clean uppercase/alnum chars."""
    if budget <= 0:
        return ""
    tokens = _normalize_model_tokens(text)
    if not tokens:
        return ""
    # Drop standalone 4-digit years (e.g. Harman 2018) when other tokens exist
    non_year = [t for t in tokens if not re.fullmatch(r"(?:19|20)\d\d", t)]
    if non_year:
        tokens = non_year

    # 1. If the joined tokens already fit, return them neatly
    joined = "".join(tokens)
    if len(joined) <= budget:
        return joined.upper() if len(joined) <= 4 else joined

    # 2. Single token -> abbreviate directly
    if len(tokens) == 1:
        return _abbreviate_word(tokens[0], budget)

    # 3. Look for a strong model-code token (has digits, e.g. HE1000, HD650, U12t, 8s)
    digit_toks = [t for t in tokens if any(c.isdigit() for c in t)]
    if digit_toks:
        first_d = digit_toks[0]
        # e.g. "Performer 8s" -> "P8S", "Blessing 3" -> "B3"
        if first_d == tokens[-1] and len(first_d) <= 2 and tokens[0][0].isalpha():
            combo = (tokens[0][0] + first_d).upper()
            if len(combo) <= budget:
                return combo
        # e.g. "HE1000 Stealth" -> "HE1K"
        if any(c.isalpha() for c in first_d) or len(first_d) >= 3:
            cand = _abbreviate_word(first_d, budget)
            if cand:
                return cand

    # 4. Short code token like "XS", "FT1", "SE"
    short_codes = [t for t in tokens if 2 <= len(t) <= 3 and t.isupper()]
    if short_codes:
        return short_codes[-1][:budget]

    # 5. Multi-word model where the last word is a distinctive variant (e.g. "Arya Organic" -> "ORG")
    last = tokens[-1]
    if last.lower() in _KNOWN_ABBREV:
        return _KNOWN_ABBREV[last.lower()][:budget]
    if len(last) >= 5 and last.isalpha():
        return _abbreviate_word(last, budget)

    # 6. Fallback: abbreviate first distinctive word
    return _abbreviate_word(tokens[0], budget)


def suggest_slot_name(what: str, info: DeviceInfo | None = None, *,
                      max_len: int | None = None, charset: str | None = None) -> str:
    """Auto-generate a concise, device-safe slot name from a Fit match or preset label.

    Examples (at FiiO 8-char limit):
      'Hifiman Edition XS to hifiman arya organic' -> 'XS2ORG'
      'Edition XS to HE1000 Stealth'               -> 'XS2HE1K'
      'Sennheiser HD 650 to Harman 2018'           -> '6502HRM'
      'AFUL Performer 8s to Thieaudio Monarch MkIV'-> 'P8S2MNR'
    At 9+ chars ('XS to ORG') or 32 chars Qudelix ('Edition XS to Arya Organic'),
    preserves as much readability as the device's limit allows.
    """
    raw = " ".join(str(what or "").split()).strip()
    if not raw or raw.lower() in _SKIP_SUGGEST_NAMES:
        return ""
    # Strip history suffix like " → FiiO BTR17 (USER1)" when re-sending a recent device write
    raw = re.sub(r"\s*→\s*[^→]+\([^)]+\)\s*$", "", raw).strip()
    if not raw or raw.lower() in _SKIP_SUGGEST_NAMES:
        return ""

    rule_len, rule_cs, _ = hardware_slot_name_rule(info)
    limit = rule_len if max_len is None else max(1, int(max_len))
    cs = (rule_cs if charset is None else str(charset)).lower()
    allow_spaces = (cs != "word")

    def fits(candidate: str) -> bool:
        cleaned = sanitize_slot_name(candidate, max_len=limit + 16, charset=cs)
        if not cleaned:
            return False
        return (len(cleaned.encode("utf-8")) <= limit) if cs == "utf8" else (len(cleaned) <= limit)

    # Check if this is a "<source> to <target>" match
    parts = re.split(r"\s+(?:to|->|→)\s+", raw, maxsplit=1, flags=re.IGNORECASE)
    if len(parts) == 2 and parts[0].strip() and parts[1].strip():
        src_raw, dst_raw = parts[0].strip(), parts[1].strip()
        # 1. Full string as-is (when allow_spaces and it fits)
        if allow_spaces and fits(f"{src_raw} to {dst_raw}"):
            return sanitize_slot_name(f"{src_raw} to {dst_raw}", max_len=limit, charset=cs)
        # 2. Brand-stripped pair (e.g. "Edition XS to Arya Organic" fits Qudelix 32B)
        src_nb, dst_nb = _strip_brands(src_raw), _strip_brands(dst_raw)
        if allow_spaces and fits(f"{src_nb} to {dst_nb}"):
            return sanitize_slot_name(f"{src_nb} to {dst_nb}", max_len=limit, charset=cs)
        # 3. Filler-stripped tokens pair (e.g. "XS to Arya Organic")
        src_cl = " ".join(_normalize_model_tokens(src_raw))
        dst_cl = " ".join(_normalize_model_tokens(dst_raw))
        if allow_spaces and src_cl and dst_cl and fits(f"{src_cl} to {dst_cl}"):
            return sanitize_slot_name(f"{src_cl} to {dst_cl}", max_len=limit, charset=cs)
        # 4. Short condensed tokens with " to " if they fit (e.g. "XS to ORG" at limit >= 9, "XS to B3" at limit 8)
        if allow_spaces and limit >= 8:
            pair_avail = limit - 4  # " to "
            s_bud = max(2, pair_avail // 2)
            s_short = _condense_model(src_raw, s_bud)
            d_bud = max(2, pair_avail - len(s_short))
            d_short = _condense_model(dst_raw, d_bud)
            if s_short and d_short and fits(f"{s_short} to {d_short}"):
                # Only prefer " to " over "2" when neither side was truncated below 3 chars unnecessarily
                d_full = _condense_model(dst_raw, max(3, limit - 1 - len(s_short)))
                if len(d_short) >= min(3, len(d_full)):
                    return sanitize_slot_name(f"{s_short} to {d_short}", max_len=limit, charset=cs)
        # 5. Compact "<src>2<dst>" (e.g. "XS2ORG", "XS2HE1K", "6502HRM", "XS2OR")
        avail = max(2, limit - 1)
        s_bud = max(1, avail // 2)
        s_short = _condense_model(src_raw, s_bud)
        d_bud = max(1, avail - len(s_short))
        d_short = _condense_model(dst_raw, d_bud)
        # If dst ended up shorter than its budget, give spare chars back to src
        if len(d_short) < d_bud:
            s_short = _condense_model(src_raw, max(s_bud, avail - len(d_short)))
        cand = f"{s_short}2{d_short}" if (s_short and d_short) else (s_short or d_short)
        return sanitize_slot_name(cand, max_len=limit, charset=cs)

    # Single preset / curve name (not a pair)
    if allow_spaces and fits(raw):
        return sanitize_slot_name(raw, max_len=limit, charset=cs)
    no_brand = _strip_brands(raw)
    if allow_spaces and fits(no_brand):
        return sanitize_slot_name(no_brand, max_len=limit, charset=cs)
    tokens = _normalize_model_tokens(raw)
    if not tokens:
        return sanitize_slot_name(raw, max_len=limit, charset=cs)
    joined_sp = " ".join(tokens)
    if allow_spaces and fits(joined_sp):
        return sanitize_slot_name(joined_sp, max_len=limit, charset=cs)
    joined_ns = "".join(tokens)
    if fits(joined_ns):
        return sanitize_slot_name(joined_ns, max_len=limit, charset=cs)
    # Condense multi-word single name evenly across tokens
    if len(tokens) >= 2 and limit >= 6:
        per = max(2, limit // len(tokens))
        parts_c = [_abbreviate_word(t, per) for t in tokens[:3]]
        cand = "".join(parts_c)[:limit]
        return sanitize_slot_name(cand, max_len=limit, charset=cs)
    return sanitize_slot_name(_condense_model(raw, limit), max_len=limit, charset=cs)


def _is_default_hw_name(slot_obj: Slot | None, name: str) -> bool:
    """True when `name` is just a factory placeholder like 'USER1', 'UserEq01', or 'Custom #1'."""
    low = re.sub(r"[^a-z0-9]+", "", str(name or "").lower())
    if not low:
        return True
    if slot_obj is not None:
        base = re.sub(r"[^a-z0-9]+", "", slot_obj.name.lower())
        if low == base:
            return True
    return bool(re.fullmatch(r"(?:user|usereq|custom)\d{1,2}", low))


def sync_hardware_slot_names(info: DeviceInfo, hw_names: dict[int, str]) -> dict[int, str]:
    """Merge non-default hardware slot names into the local store so cards and Fit picker reflect the device."""
    saved: dict[int, str] = {}
    existing = slot_names_of(info.key)
    for sid, raw in hw_names.items():
        slot_obj = info.slot(sid)
        clean = clean_slot_name(raw)
        if not clean or _is_default_hw_name(slot_obj, clean):
            continue
        saved[sid] = clean
        if existing.get(sid) != clean:
            try:
                save_slot_name(info.key, sid, clean)
            except OSError:
                pass
    return saved


def write_slot_name(driver, info: DeviceInfo, slot: int, name: str) -> tuple[str, bool]:
    """Push a slot name to hardware when supported and persist it locally. Returns (stored_name, pushed_to_device)."""
    pushed = False
    if hasattr(driver, "slot_name_limit") and driver.slot_name_limit() > 0:
        with device_lock(info.key):
            stored = driver.write_slot_name(slot, name)
        pushed = True
    else:
        stored = clean_slot_name(name)
    try:
        save_slot_name(info.key, slot, stored)
    except OSError:
        pass
    return stored, pushed


# ---------------------------------------------------------------------------------------------- DAC settings
DAC_LABELS = {"filter": "DAC filter", "gain_mode": "Gain mode"}
DAC_OPTIONS = {"filter": list(walkplay.DAC_FILTERS.items()), "gain_mode": [(0, "Mode 0"), (1, "Mode 1")]}
