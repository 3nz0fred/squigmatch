"""Device-aware PEQ limits. Limits constrain the optimizer, and results are quantized to the device's steps.

Only Equalizer APO's limits are verified. Device apps rarely publish their PEQ ranges, so the named
profiles use conservative values that should be accepted (Qudelix-5K's 10-band count is confirmed
by its retail listing; its gain/Q ranges are not). Add or correct devices in ~/.squigmatch/devices.json.
"""
from __future__ import annotations

import json
import math
from dataclasses import dataclass, replace, fields

from .dsp import PEQFilter
from .optimizer import OptimizerConfig


@dataclass(frozen=True)
class DeviceProfile:
    name: str
    max_bands: int
    gain_min: float = -12.0
    gain_max: float = 12.0
    q_min: float = 0.3
    q_max: float = 10.0
    fc_min: float = 20.0
    fc_max: float = 20000.0
    shelves: bool = True
    fc_step: float = 1.0
    gain_step: float = 0.1
    q_step: float = 0.01
    verified: bool = False
    note: str = ""
    # Shelves with their own limits (CHU II: shelves -6..+6 dB, Q 0.7..1.0). None = the same as a peaking filter.
    shelf_gain_min: float | None = None
    shelf_gain_max: float | None = None
    shelf_q_min: float | None = None
    shelf_q_max: float | None = None

    def limits(self, type_: str) -> tuple[float, float, float, float]:
        """(gain_min, gain_max, q_min, q_max) a filter of this type may have on this device."""
        if type_ in ("LSC", "HSC"):
            return (self.gain_min if self.shelf_gain_min is None else self.shelf_gain_min,
                    self.gain_max if self.shelf_gain_max is None else self.shelf_gain_max,
                    self.q_min if self.shelf_q_min is None else self.shelf_q_min,
                    self.q_max if self.shelf_q_max is None else self.shelf_q_max)
        return self.gain_min, self.gain_max, self.q_min, self.q_max

    def shape_limits(self) -> dict:
        """What the ready-made EQ shapes must stay inside (the `device` argument of `eq_shapes.shape_bands`)."""
        cut, boost, q_lo, q_hi = self.limits("PK")
        s_cut, s_boost, s_q_lo, s_q_hi = self.limits("LSC")
        return {"shelves": self.shelves, "max_boost_db": boost, "max_cut_db": cut, "min_q": q_lo, "max_q": q_hi,
                "shelf_max_boost_db": s_boost, "shelf_max_cut_db": s_cut, "shelf_min_q": s_q_lo,
                "shelf_max_q": s_q_hi}

    def apply(self, cfg: OptimizerConfig) -> OptimizerConfig:
        """Clamp an optimizer config to what this device can do.

        Where the user's setting and the device's range don't overlap (Max Q 1.0 on a device whose lowest Q
        is 1.4), the device wins: its limit is the nearest value it can actually store.
        """
        def inside(lo, hi, dev_lo, dev_hi):
            lo, hi = max(lo, dev_lo), min(hi, dev_hi)
            return (lo, hi) if lo <= hi else ((dev_lo, dev_lo) if lo > dev_hi or hi < dev_lo else (hi, lo))

        min_q, max_q = inside(cfg.min_q, cfg.max_q, self.q_min, self.q_max)
        min_f, max_f = inside(cfg.min_freq, cfg.max_freq, self.fc_min, self.fc_max)
        cut, boost = inside(cfg.max_cut_db, cfg.max_boost_db, self.gain_min, self.gain_max)
        shelf_gain = shelf_q = None
        if self.shelves and (self.shelf_gain_min is not None or self.shelf_gain_max is not None):
            shelf_gain = (max(cut, self.limits("LSC")[0]), min(boost, self.limits("LSC")[1]))
        if self.shelves and (self.shelf_q_min is not None or self.shelf_q_max is not None):
            shelf_q = (max(min_q, self.limits("LSC")[2]), min(max_q, self.limits("LSC")[3]))
        return replace(cfg, n_bands=min(cfg.n_bands, self.max_bands), max_boost_db=boost, max_cut_db=cut,
                       min_q=min_q, max_q=max_q, min_freq=min_f, max_freq=max_f,
                       use_shelves=cfg.use_shelves and self.shelves, shelf_gain_limit=shelf_gain,
                       shelf_q_limit=shelf_q)

    def quantize(self, filters) -> list:
        """Round every value to the device's steps, inside its limits.

        Filter types are kept as they are: a shelf this device can't do is reported by problems(), never
        quietly relabelled as a peaking filter (which would sound several dB different).
        """
        def step(v, s, lo, hi):
            v = min(max(v, lo), hi)
            if s <= 0:
                return v
            # half-up rounding (Python's round() is half-to-even: 105 Hz on a 10 Hz step would give 100)
            q = math.floor(v / s + 0.5) * s
            if q < lo - 1e-9:  # a limit that isn't a multiple of the step: stay on the inside of it
                q = math.ceil(lo / s - 1e-9) * s
            elif q > hi + 1e-9:
                q = math.floor(hi / s + 1e-9) * s
            return round(q, 6)
        out = []
        for f in filters:
            glo, ghi, qlo, qhi = self.limits(f.type)
            out.append(PEQFilter(f.type, step(f.fc, self.fc_step, self.fc_min, self.fc_max),
                                 step(f.gain, self.gain_step, glo, ghi), step(f.q, self.q_step, qlo, qhi)))
        return out

    def problems(self, filters) -> list[str]:
        """Human-readable reasons a filter list doesn't fit this device (empty if it fits)."""
        msgs = []
        if len(filters) > self.max_bands:
            msgs.append(f"{len(filters)} filters but {self.name} has {self.max_bands} bands")
        shelves = sum(f.type != "PK" for f in filters)
        if shelves and not self.shelves:
            msgs.append(f"{self.name} has no shelf filters, but {shelves} of these filters are shelves "
                        "(LSC/HSC) - entering them as peaking filters would sound different")
        # Values outside the device's range get clamped by quantize(), and then the table no longer
        # matches the EQ that was fitted and shown.
        for what, idx, unit in (("gain", 0, " dB"), ("Q", 2, ""), ("frequency", None, " Hz")):
            out, lo, hi = 0, None, None
            for f in filters:
                if idx is None:
                    v, flo, fhi = f.fc, self.fc_min, self.fc_max
                else:
                    lim = self.limits(f.type)
                    v, flo, fhi = (f.gain if what == "gain" else f.q), lim[idx], lim[idx + 1]
                if not (flo - 1e-9 <= v <= fhi + 1e-9):
                    out, lo, hi = out + 1, flo, fhi
            if out:
                msgs.append(f"{out} filter{'s' if out > 1 else ''} with a {what} outside {self.name}'s "
                            f"{lo:g}..{hi:g}{unit} range - the table shows the nearest value it allows, "
                            "which doesn't match the fitted EQ")
        return msgs


BUILTIN_DEVICES = [
    DeviceProfile("Equalizer APO / Peace (PC)", max_bands=100, gain_min=-30, gain_max=30, q_min=0.1, q_max=30,
                  fc_step=0.1, gain_step=0.01, q_step=0.001, verified=True,
                  note="No practical limits. Also the format Poweramp and AutoEq-style importers read."),
    DeviceProfile("Generic 10-band PEQ (±12 dB)", max_bands=10,
                  note="Conservative limits most dongle/DAP PEQ apps accept."),
    DeviceProfile("Generic 5-band PEQ (±12 dB)", max_bands=5,
                  note="Conservative limits for small PEQs."),
    DeviceProfile("Qudelix-5K (10 bands)", max_bands=10,
                  note="Band count confirmed; gain/Q ranges are conservative guesses - check the Qudelix app."),
]

EXAMPLE_USER_FILE = {
    "_help": "Add your own devices here. Any field omitted uses the default shown in this example. "
             "Set 'enabled' to true to show a device in SquigMatch.",
    "devices": [
        {"enabled": False, "name": "My DAC (example)", "max_bands": 8, "gain_min": -10, "gain_max": 10,
         "q_min": 0.5, "q_max": 8, "fc_min": 20, "fc_max": 20000, "shelves": True,
         "fc_step": 1, "gain_step": 0.5, "q_step": 0.1, "note": "Edit to match your device's PEQ screen."}
    ],
}


def user_devices_path():
    from .squig import CONFIG_DIR
    return CONFIG_DIR / "devices.json"


def device_from_dict(d) -> DeviceProfile | None:
    """A device from one devices.json entry, with every field checked; None if the entry is unusable."""
    if not isinstance(d, dict) or not d.get("enabled", True):
        return None
    defaults = DeviceProfile(name="", max_bands=1)
    values = {}
    try:
        for f in fields(DeviceProfile):
            if f.name not in d:
                continue
            v = d[f.name]
            if f.name in ("name", "note"):
                if not isinstance(v, str):
                    return None
            elif f.name in ("shelves", "verified"):
                if not isinstance(v, bool):
                    return None
            elif f.name == "max_bands":
                if isinstance(v, bool) or float(v) != int(float(v)):
                    return None
                v = int(float(v))
            else:
                if isinstance(v, bool) or v is None:
                    return None
                v = float(v)
                if not math.isfinite(v):
                    return None
            values[f.name] = v
        dev = replace(defaults, **values)
    except (TypeError, ValueError, OverflowError):
        return None
    ok = (dev.name.strip() and "max_bands" in values and 1 <= dev.max_bands <= 1000
          and dev.gain_min <= dev.gain_max and 0 < dev.q_min <= dev.q_max and 0 < dev.fc_min < dev.fc_max
          and min(dev.fc_step, dev.gain_step, dev.q_step) >= 0)
    return dev if ok else None


def load_devices(create_example=True) -> list[DeviceProfile]:
    """The built-in devices plus the user's own. A broken or hand-mangled devices.json must never stop the
    app: entries that don't make sense are skipped, and the rest still load."""
    devices = list(BUILTIN_DEVICES)
    p = user_devices_path()
    try:
        if not p.exists():
            if create_example:
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(json.dumps(EXAMPLE_USER_FILE, indent=2), encoding="utf-8")
            return devices
        data = json.loads(p.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return devices
    entries = data.get("devices") if isinstance(data, dict) else data  # also accept a bare list of devices
    for d in entries if isinstance(entries, list) else ():
        dev = device_from_dict(d)
        if dev is not None:
            devices.append(dev)
    return devices

