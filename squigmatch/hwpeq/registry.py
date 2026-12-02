"""Which device is this? Table-driven, one table per family.

Each family module (fiio.py, walkplay.py, ktmicro.py ...) contributes its own entries and exposes:

    FAMILY = "fiio"
    def match(candidate: UsbCandidate) -> DeviceInfo | None     # None = not mine
    DRIVER = <Driver subclass>

To add a family, create the module and append its name to FAMILY_MODULES. Modules that don't exist yet are
skipped, so the list can name them ahead of time. Families are tried in order; the first match wins.
Protocol tables ported from devicePEQ by Jerome O'Flaherty (0BSD).
"""
from __future__ import annotations

import importlib

from ..devices import DeviceProfile
from .discovery import UsbCandidate
from .model import DeviceInfo, device_key

FAMILY_MODULES = ("fiio", "walkplay", "ktmicro")

TOPPING_VID = 0x152A
CONEXANT_MOONDROP = {(0x35D8, 0x1496), (0x35D8, 0x149B)}  # FreeDSP / ECHO-B

_loaded: dict = {}


def families() -> list:
    """The family modules that exist, in FAMILY_MODULES order."""
    out = []
    for name in FAMILY_MODULES:
        if name not in _loaded:
            try:
                _loaded[name] = importlib.import_module(f"{__package__}.{name}")
            except ModuleNotFoundError as e:
                if e.name != f"{__package__}.{name}":
                    raise  # the module exists but one of its own imports is broken: don't hide that
                _loaded[name] = None
        if _loaded[name] is not None:
            out.append(_loaded[name])
    return out


def family_module(family: str):
    return next((m for m in families() if m.FAMILY == family), None)


def unsupported(c: UsbCandidate, model: str, note: str) -> DeviceInfo:
    """A device we list but won't touch, with the reason to show."""
    return DeviceInfo(key=device_key(c.vid, c.pid, c.serial, c.product), vid=c.vid, pid=c.pid, product=c.product,
                      family="unsupported", model=model, profile=DeviceProfile(model, max_bands=0), types=(),
                      slots=(), disabled_slot=None, pregain_range=(0.0, 0.0), note=note)


def identify(c: UsbCandidate) -> DeviceInfo:
    """Registry lookup. Never raises: unknown devices come back as family "unsupported" with a note."""
    for module in families():
        info = module.match(c)
        if info is not None:
            return info
    name = c.product or "USB device"
    if c.vid == TOPPING_VID and "FOSI" not in c.product.upper():
        return unsupported(c, name, "Topping models like this have no PEQ.")
    if "QUDELIX" in c.product.upper():
        return unsupported(c, name, "The Qudelix 5K needs Bluetooth LE for EQ, which isn't supported.")
    if (c.vid, c.pid) in CONEXANT_MOONDROP:
        return unsupported(c, name, "This chip's EQ is write-only, so what was written can't be read back to "
                                    "verify it.")
    return unsupported(c, name, f"{c.vid:04X}:{c.pid:04X} isn't in the list yet. Please report it so it can "
                                "be looked at.")
