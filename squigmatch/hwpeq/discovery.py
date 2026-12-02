"""Finding USB devices. UsbCandidate is what a platform reports for one HID interface; list_desktop() fills it from
hidapi."""
from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class UsbCandidate:
    vid: int
    pid: int
    product: str
    manufacturer: str
    serial: str
    path: str       # hidapi path (desktop) or an Android device name
    interface: int
    usage_page: int


def _candidate(d: dict) -> UsbCandidate:
    def text(v):
        return v.decode("utf-8", "replace") if isinstance(v, bytes) else (v or "")
    return UsbCandidate(int(d.get("vendor_id", 0)), int(d.get("product_id", 0)), text(d.get("product_string")),
                        text(d.get("manufacturer_string")), text(d.get("serial_number")),
                        text(d.get("path")), int(d.get("interface_number", -1)), int(d.get("usage_page", 0)))


def _rank(c: UsbCandidate) -> int:
    """Lower is better. A PEQ interface is a vendor-defined HID collection (usage page >= 0xFF00); the consumer
    and generic-desktop collections are what the OS already owns."""
    return 0 if c.usage_page >= 0xFF00 else 1


def pick_interfaces(candidates, identify) -> list:
    """One (candidate, info) per physical device, preferring the vendor-page interface when there are several.
    All interfaces of one device share a key."""
    best: dict = {}
    for c in candidates:
        info = identify(c)
        cur = best.get(info.key)
        if cur is None or _rank(c) < _rank(cur[0]):
            best[info.key] = (c, info)
    return list(best.values())


def list_desktop() -> list:
    """[(UsbCandidate, DeviceInfo)] for every attached USB device with a HID interface; [] if hidapi is missing."""
    try:
        import hid
    except ImportError:
        return []
    from .registry import identify
    try:
        found = [_candidate(d) for d in hid.enumerate()]
    except OSError:
        return []
    return pick_interfaces(found, identify)
