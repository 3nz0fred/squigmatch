"""Which device is this? Table-driven, one table per family.

Each family module (fiio.py, walkplay.py, ktmicro.py ...) contributes its own entries and exposes:

    FAMILY = "fiio"
    def match(candidate: UsbCandidate) -> DeviceInfo | None     # None = not mine
    DRIVER = <Driver subclass>

To add a family, create the module and add it to families(). The imports there are written out by name (not
importlib with a computed name) so PyInstaller sees them and bundles every family; a dynamic import left them out
of 8.6.0-beta.1's exe and every device showed as unsupported. Families are tried in order; the first match wins.
Protocol tables ported from devicePEQ by Jerome O'Flaherty (0BSD).
"""
from __future__ import annotations

from ..devices import DeviceProfile
from .discovery import UsbCandidate
from .model import DeviceInfo, device_key

FAMILY_MODULES = ("fiio", "moondrop", "qudelix", "walkplay", "ktmicro", "gaia1", "gaia3", "fiio_bt", "moondrop_bt", "tanchjim_bt")   # Bluetooth-only families matched in bluetooth.py

TOPPING_VID = 0x152A
CONEXANT_MOONDROP = {(0x35D8, 0x1496), (0x35D8, 0x149B)}  # FreeDSP / ECHO-B

def families() -> list:
    """The family modules, in FAMILY_MODULES order. Imported here rather than at the top because each family
    imports unsupported() from this module."""
    from . import fiio, fiio_bt, gaia1, gaia3, ktmicro, moondrop, moondrop_bt, qudelix, tanchjim_bt, walkplay
    by_name = {"fiio": fiio, "moondrop": moondrop, "qudelix": qudelix, "walkplay": walkplay, "ktmicro": ktmicro,
               "gaia1": gaia1, "gaia3": gaia3, "fiio_bt": fiio_bt, "moondrop_bt": moondrop_bt,
               "tanchjim_bt": tanchjim_bt}
    return [by_name[n] for n in FAMILY_MODULES]


def family_module(family: str):
    return next((m for m in families() if m.FAMILY == family), None)


def unsupported(c: UsbCandidate, model: str, note: str, audio: bool = False) -> DeviceInfo:
    """A device we list but won't touch, with the reason to show. audio=True marks a known audio device we can't
    drive (discovery.looks_like_audio keeps those in the list)."""
    return DeviceInfo(key=device_key(c.vid, c.pid, c.serial, c.product), vid=c.vid, pid=c.pid, product=c.product,
                      family="unsupported", model=model, profile=DeviceProfile(model, max_bands=0), types=(),
                      slots=(), disabled_slot=None, pregain_range=(0.0, 0.0), note=note,
                      params={"audio": True} if audio else {})


def identify(c: UsbCandidate) -> DeviceInfo:
    """Registry lookup. Never raises: unknown devices come back as family "unsupported" with a note.

    A downloaded catalogue entry beats the built-in tables: its family is asked first (the built-in WalkPlay table
    would otherwise claim a KT Micro DAC that has a WalkPlay vendor id), and a "planned" entry (a DAC that is
    recognised but has no driver yet) is answered right here."""
    from . import catalogue
    mods = families()
    best = catalogue.best_entry(c)
    if best is not None:
        if best.planned:
            from . import devspec
            return devspec.planned_info(c, best.spec)
        mods = sorted(mods, key=lambda m: m.FAMILY != best.family)   # stable: the entry's family first
    for module in mods:
        info = module.match(c)
        if info is not None:
            return info
    from . import modules
    mod_info = modules.identify_usb(c)
    if mod_info is not None:
        return mod_info
    name = c.product or "USB device"
    if c.vid == TOPPING_VID and "FOSI" not in c.product.upper():
        return unsupported(c, name, "Topping models like this have no PEQ.", audio=True)
    if "CX3199" in c.product.upper():
        return unsupported(c, name, "This dongle uses a Conexant CX3199x chip. The only known Conexant EQ protocol "
                                    "is Moondrop's, which is write-only, so this one isn't supported.", audio=True)
    if (c.vid, c.pid) in CONEXANT_MOONDROP:
        return unsupported(c, name, "This chip's EQ is write-only, so what was written can't be read back to "
                                    "verify it.", audio=True)
    return unsupported(c, name, f"{c.vid:04X}:{c.pid:04X} isn't in the list yet. Please report it so it can "
                                "be looked at.")
