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

    def apply(self, cfg: OptimizerConfig) -> OptimizerConfig:
        """Clamp an optimizer config to what this device can do."""
        return replace(
            cfg,
            n_bands=min(cfg.n_bands, self.max_bands),
            max_boost_db=min(cfg.max_boost_db, self.gain_max),
            max_cut_db=max(cfg.max_cut_db, self.gain_min),
            min_q=max(cfg.min_q, self.q_min),
            max_q=min(cfg.max_q, self.q_max),
            min_freq=max(cfg.min_freq, self.fc_min),
            max_freq=min(cfg.max_freq, self.fc_max),
            use_shelves=cfg.use_shelves and self.shelves,
        )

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
        return [PEQFilter(f.type, step(f.fc, self.fc_step, self.fc_min, self.fc_max),
                          step(f.gain, self.gain_step, self.gain_min, self.gain_max),
                          step(f.q, self.q_step, self.q_min, self.q_max)) for f in filters]

    def problems(self, filters) -> list[str]:
        """Human-readable reasons a filter list doesn't fit this device (empty if it fits)."""
        msgs = []
        if len(filters) > self.max_bands:
            msgs.append(f"{len(filters)} filters but {self.name} has {self.max_bands} bands")
        shelves = sum(f.type != "PK" for f in filters)
        if shelves and not self.shelves:
            msgs.append(f"{self.name} has no shelf filters, but {shelves} of these filters are shelves "
                        "(LSC/HSC) - entering them as peaking filters would sound different")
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


def load_devices(create_example=True) -> list[DeviceProfile]:
    devices = list(BUILTIN_DEVICES)
    p = user_devices_path()
    try:
        if not p.exists():
            if create_example:
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(json.dumps(EXAMPLE_USER_FILE, indent=2), encoding="utf-8")
            return devices
        data = json.loads(p.read_text(encoding="utf-8"))
        allowed = {f.name for f in fields(DeviceProfile)}
        for d in data.get("devices", []):
            if isinstance(d, dict) and d.get("enabled", True) and d.get("name") and d.get("max_bands"):
                devices.append(DeviceProfile(**{k: v for k, v in d.items() if k in allowed}))
    except (OSError, ValueError, TypeError):
        pass  # a broken user file must never stop the app
    return devices

