"""Modular device driver plugin registry for SquigMatch hwpeq.

Allows adding or upgrading any vendor or single-device protocol as an independent module under
`squigmatch/hwpeq/modules/` without touching monolithic dispatch tables. Each module declares:
  - `family`: protocol family key (e.g. `"fiio"`, `"fiio_bt"`, `"moondrop"`, `"moondrop_bt"`,
              `"qudelix"`, `"tanchjim_bt"`, `"walkplay"`, `"ktmicro"`)
  - `vendor`: human vendor display label
  - `transports`: tuple of supported transports (`"usb"`, `"bluetooth"`)
  - `match_usb`: optional `UsbCandidate -> DeviceInfo | None`
  - `match_bluetooth`: optional `(squashed, key, product, address) -> DeviceInfo | None`
  - `driver_cls`: Driver subclass (or factory)
  - `settings_supported`: tuple of device setting categories supported by the protocol family
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Callable

from ..model import DeviceInfo


@dataclass(frozen=True)
class DeviceModule:
    family: str
    vendor: str
    transports: tuple[str, ...]
    driver_cls: Any
    match_usb: Callable[..., DeviceInfo | None] | None = None
    match_bluetooth: Callable[..., DeviceInfo | None] | None = None
    settings_supported: tuple[str, ...] = ()
    priority: int = 50


_MODULES: dict[str, DeviceModule] = {}
_BOOTSTRAPPED = False


def register_module(mod: DeviceModule) -> DeviceModule:
    """Register (or replace) a modular device protocol plugin by family key."""
    _MODULES[mod.family] = mod
    return mod


def ensure_loaded() -> None:
    """Load all built-in vendor modules once (lazy, idempotent)."""
    global _BOOTSTRAPPED
    if _BOOTSTRAPPED:
        return
    _BOOTSTRAPPED = True
    from . import fiio_mod, moondrop_mod, qudelix_mod, tanchjim_mod, walkplay_mod  # noqa: F401


def all_modules() -> list[DeviceModule]:
    """All registered modules sorted by (priority, family)."""
    ensure_loaded()
    return sorted(_MODULES.values(), key=lambda m: (m.priority, m.family))


def get_module(family: str) -> DeviceModule | None:
    ensure_loaded()
    return _MODULES.get(family)


def identify_usb(candidate) -> DeviceInfo | None:
    """Match a USB candidate across registered modular plugins in priority order."""
    for mod in all_modules():
        if mod.match_usb is not None:
            info = mod.match_usb(candidate)
            if info is not None:
                return info
    return None


def identify_bluetooth(squashed: str, key: str, product: str, address: str) -> DeviceInfo | None:
    """Match a Bluetooth device across registered modular plugins in priority order."""
    for mod in all_modules():
        if mod.match_bluetooth is not None:
            info = mod.match_bluetooth(squashed, key, product, address)
            if info is not None:
                return info
    return None


def driver_for_module(info: DeviceInfo, transport, **kw):
    """Instantiate the registered modular driver for `info`, or return None if unregistered."""
    mod = get_module(info.family)
    if mod is None:
        return None
    return mod.driver_cls(info, transport, **kw)
