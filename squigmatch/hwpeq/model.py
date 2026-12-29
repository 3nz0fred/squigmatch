"""Plain data for hardware PEQ: one band, one EQ, one slot, one identified device, and the errors.

Protocol knowledge ported from devicePEQ by Jerome O'Flaherty (0BSD).
"""
from __future__ import annotations

from dataclasses import dataclass, field

from ..devices import DeviceProfile


class DeviceError(Exception):
    """Base for everything a device can do wrong. str(e) is plain words, safe to show to the user."""


class DeviceTimeout(DeviceError):
    """The device didn't answer in time (unplugged, busy, or the wrong HID interface)."""


class DeviceProtocolError(DeviceError):
    """The device answered with something this driver can't make sense of."""


class DeviceRestarting(DeviceError):
    """The device stored what was sent, restarts because of that, and isn't back yet: nothing went wrong, but
    the stored EQ hasn't been read back."""


class DeviceUnsupported(DeviceError):
    """The device, a slot or a filter type can't be used for this. The message says why."""


class BackupStale(DeviceUnsupported):
    """Refused with nothing written because the slot changed after it was read: the backup just made isn't to be
    trusted."""


@dataclass(frozen=True)
class HwBand:
    """One band as stored on the device. Types use the dsp/APO names: PK, LSC, HSC, plus LPQ/HPQ/BP/AP where a
    device supports them."""
    type: str
    fc: float
    gain: float
    q: float
    enabled: bool = True
    code: int | None = None   # the device's own type code when this app has no name for it; only a restore sends it


@dataclass(frozen=True)
class HwEq:
    bands: tuple[HwBand, ...]
    pregain: float = 0.0  # dB (FiiO "global gain", WalkPlay 0x03, KT 0x66)


@dataclass(frozen=True)
class Slot:
    id: int        # the device's own id
    name: str      # "USER1", "Custom", "Jazz" ...
    writable: bool  # factory presets are read-only


@dataclass(frozen=True)
class DeviceInfo:
    key: str       # stable id for backups and settings: "vid:pid:serial-or-product"
    vid: int
    pid: int
    product: str
    family: str    # "fiio" | "walkplay" | "ktmicro" | "unsupported"
    model: str
    profile: DeviceProfile
    types: tuple[str, ...]
    slots: tuple[Slot, ...]
    disabled_slot: int | None
    pregain_range: tuple[float, float]
    note: str = ""
    # Family-private settings the driver needs (FiiO: report_id, save_cmd). Not in the written spec; added last
    # with a default so everything in the spec still holds.
    params: dict = field(default_factory=dict, compare=False)

    @property
    def supported(self) -> bool:
        return self.family != "unsupported"

    def slot(self, slot_id: int) -> Slot | None:
        return next((s for s in self.slots if s.id == slot_id), None)


def device_key(vid: int, pid: int, serial: str, product: str) -> str:
    return f"{vid:04x}:{pid:04x}:{serial or product}"
