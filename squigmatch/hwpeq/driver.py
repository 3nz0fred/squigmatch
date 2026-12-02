"""The interface every device family implements, and the lookup from DeviceInfo to the right one."""
from __future__ import annotations

from abc import ABC, abstractmethod

from .model import DeviceInfo, DeviceUnsupported, HwEq
from .transport import Transport


class Driver(ABC):
    """One per family. Built with (DeviceInfo, Transport). No backups or verification here: those live in
    service.py so every family gets them."""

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

    def dac_settings(self) -> dict:
        return {}

    def set_dac_setting(self, name: str, value) -> None:
        raise DeviceUnsupported(f"{self.info.model} has no DAC setting '{name}'.")


def driver_for(info: DeviceInfo, transport: Transport) -> Driver:
    """The driver of info.family. Each family module exposes DRIVER (see registry.py)."""
    from . import registry
    if not info.supported:
        raise DeviceUnsupported(info.note or f"{info.model} isn't supported.")
    module = registry.family_module(info.family)
    if module is None:
        raise DeviceUnsupported(f"No driver for the '{info.family}' family.")
    return module.DRIVER(info, transport)
