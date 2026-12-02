"""What the desktop tab and the Android bridge call. The safety rules of docs/device-peq.md live here, not in the
drivers, so every device family gets them: fit before writing, back up before writing, verify after writing, one
operation at a time per device.

Protocol knowledge ported from devicePEQ by Jerome O'Flaherty (0BSD).
"""
from __future__ import annotations

import json
import math
import re
import threading
from datetime import datetime
from pathlib import Path

from .. import dsp
from ..manual_eq import BAND_TYPES, Band, ManualEq, strongest_filters
from .model import DeviceInfo, DeviceUnsupported, HwBand, HwEq

TYPE_WORDS = {"PK": "peaking", "LSC": "low shelf", "HSC": "high shelf", "BP": "band-pass", "LPQ": "low-pass",
              "HPQ": "high-pass", "AP": "all-pass"}
PREGAIN_STEP = 0.1  # dB; a no-clip pregain is rounded down to this so the rounding can't bring clipping back


def pregain_step(info: DeviceInfo) -> float:
    """The device's pre-gain resolution: 0.1 dB (FiiO), whole dB where it is stored as an int8 (WalkPlay, KT Micro)."""
    return float(info.params.get("pregain_step", PREGAIN_STEP))

_locks: dict[str, threading.Lock] = {}
_locks_guard = threading.Lock()


def device_lock(key: str) -> threading.Lock:
    """The lock of one device. write_with_backup and restore_last_backup hold it for their whole run; take it
    yourself (`with device_lock(info.key):`) around any other multi-step operation on that device."""
    with _locks_guard:
        return _locks.setdefault(key, threading.Lock())


# ---------------------------------------------------------------------------------------------- fitting
def fit_for_device(eq, info: DeviceInfo) -> tuple[HwEq, list[str]]:
    """A ManualEq or list of PEQFilters as something this device can store, plus warnings for what changed.

    Too many bands keeps the strongest. Values are clamped and rounded to the device's limits and steps. A filter
    type the device can't store is refused (DeviceUnsupported, naming the band), never relabelled: a shelf entered
    as a peak sounds several dB different. The pregain removes clipping (dsp.preamp_for) inside the device's range.
    """
    if not info.supported:
        raise DeviceUnsupported(info.note or f"{info.model} isn't supported.")
    if isinstance(eq, ManualEq):
        filters, wanted_pre = eq.to_filters(), eq.preamp
    else:
        filters, wanted_pre = list(eq), None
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
            lo, hi = {"gain": (p.gain_min, p.gain_max), "Q": (p.q_min, p.q_max),
                      "frequency": (p.fc_min, p.fc_max)}[what]
            if not lo - 1e-9 <= x <= hi + 1e-9:
                warnings.append(f"Band {i}: {what} {x:g}{unit} is outside {info.model}'s {lo:g}..{hi:g}{unit}; "
                                f"using {y:g}{unit}.")

    step = pregain_step(info)
    needed = math.floor(dsp.preamp_for(fitted) / step + 1e-9) * step if fitted else 0.0
    pre = needed if wanted_pre is None else min(needed, wanted_pre)
    pre = math.floor(pre / step + 1e-9) * step  # down, never up: rounding up could bring clipping back
    lo, hi = info.pregain_range
    if pre < lo:
        warnings.append(f"Avoiding clipping needs {pre:.1f} dB of pre-gain but {info.model} only goes down to "
                        f"{lo:g} dB; it may clip on loud music.")
    pre = round(min(max(pre, lo), hi), 1) + 0.0  # + 0.0 turns -0.0 into 0.0
    return HwEq(tuple(HwBand(f.type, f.fc, f.gain, f.q) for f in fitted), pre), warnings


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
    path = folder / f"{now.strftime('%Y%m%d-%H%M%S-%f')}-{slot}.json"  # sorts by time, newest last
    data = {"version": 1, "device": info.key, "model": info.model, "slot": slot, "active_before": active,
            "saved": now.isoformat(timespec="seconds"), "eq": eq_to_dict(eq)}
    path.write_text(json.dumps(data, indent=2), encoding="utf-8")
    return path


def _latest_backup(info: DeviceInfo) -> Path | None:
    files = sorted(backup_dir(info).glob("*.json"))
    return files[-1] if files else None


# ---------------------------------------------------------------------------------------------- verifying
def compare_eq(wanted: HwEq, got: HwEq, info: DeviceInfo) -> list[str]:
    """Differences between what was written and what the device reports, beyond its rounding steps.
    A disabled band is written as 0 dB, so that's what it should read back as."""
    p, diffs = info.profile, []

    def tol(step):
        return step if step > 0 else 1e-6

    if len(wanted.bands) != len(got.bands):
        diffs.append(f"band count: wrote {len(wanted.bands)}, device has {len(got.bands)}")
    for i, (w, g) in enumerate(zip(wanted.bands, got.bands), 1):
        wgain = w.gain if w.enabled else 0.0
        if w.type != g.type:
            diffs.append(f"band {i} type: wrote {w.type}, device has {g.type}")
        for what, a, b, step, unit in (("frequency", w.fc, g.fc, p.fc_step, " Hz"), ("gain", wgain, g.gain, p.gain_step, " dB"),
                                       ("Q", w.q, g.q, p.q_step, "")):
            if abs(a - b) > tol(step) + 1e-9:
                diffs.append(f"band {i} {what}: wrote {a:g}{unit}, device has {b:g}{unit}")
    if abs(wanted.pregain - got.pregain) > tol(max(p.gain_step, pregain_step(info))) + 1e-9:
        diffs.append(f"pre-gain: wrote {wanted.pregain:g} dB, device has {got.pregain:g} dB")
    return diffs


def _write_and_verify(driver, info: DeviceInfo, eq: HwEq, slot: int) -> list[str]:
    driver.write_eq(eq, slot)
    diffs = compare_eq(eq, driver.read_eq(), info)
    active = driver.read_slot()
    if active is not None and active != slot:
        diffs.append(f"active slot: selected {slot}, device reports {active}")
    return diffs


def write_with_backup(driver, info: DeviceInfo, eq: HwEq, slot: int) -> dict:
    """Back up the slot's current EQ, write `eq` to it, read it back and compare.

    Returns {"backup": path, "verified": bool, "diffs": [text, ...]}. Errors from the device (DeviceTimeout ...)
    propagate; if reading the old EQ fails nothing has been written. The slot is selected first so that what is
    backed up is what is about to be overwritten.
    """
    with device_lock(info.key):
        active = driver.read_slot()
        if active is not None and active != slot:
            driver.select_slot(slot)
        path = _save_backup(info, slot, driver.read_eq(), active)
        diffs = _write_and_verify(driver, info, eq, slot)
    return {"backup": str(path), "verified": not diffs, "diffs": diffs}


def restore_last_backup(driver, info: DeviceInfo) -> dict:
    """Write the newest backup of this device back to the slot it came from (verified; no new backup is made, so
    restoring twice gives the same result)."""
    with device_lock(info.key):
        path = _latest_backup(info)
        if path is None:
            raise DeviceUnsupported(f"There is no backup for {info.model} yet.")
        data = json.loads(path.read_text(encoding="utf-8"))
        slot = int(data["slot"])
        diffs = _write_and_verify(driver, info, eq_from_dict(data["eq"]), slot)
    return {"restored": str(path), "slot": slot, "verified": not diffs, "diffs": diffs}


# ---------------------------------------------------------------------------------------------- bridges
def to_manual_eq(eq: HwEq) -> ManualEq:
    """The device's EQ as an editable one. The editor knows PK/LSC/HSC only, so low-pass, high-pass, band-pass and
    all-pass bands are left out, and more than the editor's 12 bands keeps the strongest. A positive pre-gain
    becomes 0 (the editor's preamp is a cut)."""
    bands = strongest_filters([b for b in eq.bands if b.type in BAND_TYPES])
    return ManualEq([Band(b.type, b.fc, b.gain, b.q, b.enabled) for b in bands], min(eq.pregain, 0.0))
