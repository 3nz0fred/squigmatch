"""The interface every device family implements, and the lookup from DeviceInfo to the right one."""
from __future__ import annotations

from abc import ABC, abstractmethod

from .model import DeviceInfo, DeviceUnsupported, HwEq
from .transport import Transport


class Driver(ABC):
    """One per family. Built with (DeviceInfo, Transport). No backups or verification here: those live in
    service.py so every family gets them."""

    restoring = False   # set by service while a backup is written back: the wire format's ranges apply, not ours

    def __init__(self, info: DeviceInfo, transport: Transport):
        self.info = info
        self.transport = transport

    @abstractmethod
    def read_slot(self) -> int | None:
        """The active slot id."""

    @abstractmethod
    def read_eq(self) -> HwEq:
        """The active slot's EQ."""

    @abstractmethod
    def write_eq(self, eq: HwEq, slot: int) -> None:
        """Write, save to flash in `slot`, then make it active."""

    @abstractmethod
    def select_slot(self, slot: int) -> None: ...

    @abstractmethod
    def set_enabled(self, on: bool) -> None: ...

    def check_current(self, current: HwEq) -> None:
        """Refuse (DeviceUnsupported) to overwrite `current`, the EQ the target slot holds now."""

    def check_write(self, eq: HwEq, slot: int) -> None:
        """Refuse (DeviceUnsupported) a write before anything is switched or backed up."""

    def exact_diffs(self) -> list[str]:
        """After write_eq and the read-back: what differs from the exact values sent, for models that must not lean on
        service.compare_eq's tolerances."""
        return []

    def check_restorable(self, eq: HwEq) -> None:
        """Refuse (DeviceUnsupported) when a restore could not write `eq`, as read from this device, back."""

    def put_back(self, slot: int) -> None:
        """Select the slot that was playing before a refused write."""
        self.select_slot(slot)

    def dac_settings(self) -> dict:
        return {}

    def set_dac_setting(self, name: str, value) -> None:
        raise DeviceUnsupported(f"{self.info.model} has no DAC setting '{name}'.")

    def slot_name_limit(self) -> int:
        """Max hardware slot name length in chars/bytes, or 0 if this device keeps slot names local only."""
        return 0

    def read_slot_names(self) -> dict[int, str]:
        """Custom slot names currently stored on the device ({slot_id: name}), or {} if unsupported."""
        return {}

    def write_slot_name(self, slot: int, name: str) -> str:
        """Write a custom slot name to hardware `slot` and return the stored (sanitized) name."""
        raise DeviceUnsupported(f"{self.info.model} doesn't store slot names on the device.")


def driver_for(info: DeviceInfo, transport: Transport) -> Driver:
    """The driver of info.family. Checks the modular plugin registry first, then falls back to registry.py."""
    from . import modules, registry
    if not info.supported:
        raise DeviceUnsupported(info.note or f"{info.model} isn't supported.")
    mod_drv = modules.driver_for_module(info, transport)
    if mod_drv is not None:
        return mod_drv
    module = registry.family_module(info.family)
    if module is None:
        raise DeviceUnsupported(f"No driver for the '{info.family}' family.")
    return module.DRIVER(info, transport)
