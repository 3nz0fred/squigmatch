"""Bluetooth devices for Device EQ: which paired device is one we can talk to, and how (no Qt, no Bluetooth stack here).

Supported over Bluetooth (docs/plans/fiio-bluetooth-peq.md section 10):

    "RETRO NANO"  family "gaia1"  BLE GATT, Qualcomm GAIA v1: full 10-band PEQ, needs audio playing (silence is fine)
    "FIIO BTR17"  family "gaia3"  classic serial (SPP "GAIA"), GAIA v3: gains of ten fixed bands only
    other FiiO    family "unsupported" (the BTR11 has no Bluetooth control channel at all)

Android integration (the contract the Windows app uses too)
-----------------------------------------------------------
* Transport protocol is unchanged: `write(report_id, payload)`, `read(timeout_ms) -> (report_id, payload) | None`,
  `close()`. For Bluetooth the report id is always 0.
  - gaia1 (BLE): the payload is exactly the GATT value written to the command characteristic
    `00001101-d102-11e1-9b23-00025b00a5a5` (`00 0A` + command + params). read() returns ONE notification value of
    `00001102-d102-11e1-9b23-00025b00a5a5` per call. Subscribe to the notifications before the first write.
  - gaia3 (SPP): the payload is one COMPLETE frame including the `FF ver flags len` header (the driver builds it).
    read() returns one complete received frame: cut the byte stream by total length = 8 + len (+1 if flags & 1);
    `gaia3.frame_length(first_4_bytes)` does the arithmetic.
* `identify_bluetooth(name, address) -> DeviceInfo | None` (None = not a FiiO device). `address` is
  "AA:BB:CC:DD:EE:FF" in any case or separator. The DeviceInfo has vid = pid = 0, key "bt:aabbccddeeff", product = the
  name, and params {"bt": "ble" | "spp" | "none", "address", "needs_audio": bool, "gaia": 1 | 3 | 0}.
* The info JSON of `_hw_info_json` does not carry `params`, so a bridge call that gets the JSON back cannot rebuild
  the DeviceInfo through the USB registry. Use `info_from_key_fields(d)` instead: it takes that JSON (as dict or
  string) and returns the Bluetooth DeviceInfo, or None when `d` isn't a Bluetooth device ("key" starting "bt:").
  The address comes from `d["address"]` when present, otherwise from the key.
* When `params["needs_audio"]` is True (gaia1) keep a silent audio stream playing to the device for as long as it is
  being read or written; without it the Retro Nano answers status 6 and the driver raises the DeviceError
  "The Retro Nano only accepts EQ changes while audio is playing to it. Start playback (silence is fine) and try
  again."
* The Retro Nano forgets its band values at power-off, and it drops the LE link when asked for a band above 10:
  hold one connection per operation and never retry by reconnecting in a loop.
"""
from __future__ import annotations

import json
import re

from ..devices import DeviceProfile
from . import gaia1, gaia3
from .model import DeviceInfo

KEY_PREFIX = "bt:"

UNSUPPORTED_NOTE = ("No Bluetooth EQ channel was found for this model. Its EQ can't be changed from SquigMatch over "
                    "Bluetooth. If it has a USB connection, use that.")


def normalise_address(address) -> str:
    """The address as AA:BB:CC:DD:EE:FF, from 12 hex digits written with ':' or '-' separators, or none, in any case. ValueError
    for anything else."""
    text = str(address or "").strip()
    if not re.fullmatch(r"(?:[0-9A-Fa-f]{2}[:\-]?){5}[0-9A-Fa-f]{2}", text):
        raise ValueError(f"{address!r} is not a Bluetooth address")
    digits = re.sub(r"[:\-]", "", text).upper()
    return ":".join(digits[i:i + 2] for i in range(0, 12, 2))


def key_for(address: str) -> str:
    return KEY_PREFIX + normalise_address(address).replace(":", "").lower()


def address_from_key(key: str) -> str:
    return normalise_address(str(key)[len(KEY_PREFIX):])


def _squash(name: str) -> str:
    return re.sub(r"[\s_\-]+", "", str(name or "")).upper()


def _unsupported(name: str, address: str) -> DeviceInfo:
    return DeviceInfo(key=key_for(address), vid=0, pid=0, product=name, family="unsupported", model=name,
                      profile=DeviceProfile(name, max_bands=0), types=(), slots=(), disabled_slot=None,
                      pregain_range=(0.0, 0.0), note=UNSUPPORTED_NOTE,
                      params={"bt": "none", "address": address, "needs_audio": False, "gaia": 0, "audio": True})


def identify_bluetooth(name: str, address: str, *, connected: bool | None = None,
                       le_paired: bool | None = None, bt_name: str | None = None) -> DeviceInfo | None:
    """The DeviceInfo of a paired Bluetooth device by its name, or None if it isn't a FiiO device. Never touches the
    device. Raises ValueError for an address that isn't one."""
    address = normalise_address(address)
    squashed = _squash(name)
    name = str(name or "").strip()
    raw_name = str(bt_name if bt_name is not None else name).strip()
    key = key_for(address)
    info: DeviceInfo | None = None
    if "RETRONANO" in squashed:
        if le_paired is False:
            info = DeviceInfo(
                key=key, vid=0, pid=0, product=name, family="unsupported", model="FiiO Retro Nano",
                profile=gaia1.make_profile(), types=(), slots=(), disabled_slot=None,
                pregain_range=(0.0, 0.0),
                note="Pair the Retro Nano's Bluetooth LE side in Windows Settings > Bluetooth.",
                params={"bt": "none", "address": address, "needs_audio": False, "gaia": 0, "audio": True},
            )
        else:
            info = gaia1.make_info(key, name, address)
    elif "BTR17" in squashed:
        info = gaia3.make_info(key, name, address)
    elif "FIIO" in squashed or re.match(r"^BTR\d", squashed):
        info = _unsupported(name, address)
    if info is None:
        return None
    info.params["bt_name"] = raw_name
    if connected is not None:
        info.params["connected"] = bool(connected)
    if le_paired is not None:
        info.params["le_paired"] = bool(le_paired)
    return info


def info_from_key_fields(d) -> DeviceInfo | None:
    """Rebuild a Bluetooth DeviceInfo from the JSON the bridge sent out (dict or JSON text): it needs "key" ("bt:..."),
    "product" and optionally "address". None when it isn't a Bluetooth device or can't be recognised."""
    try:
        if isinstance(d, (str, bytes)):
            d = json.loads(d)
        key = str(d.get("key") or "")
        if not key.startswith(KEY_PREFIX):
            return None
        address = d.get("address") or address_from_key(key)
        return identify_bluetooth(str(d.get("product") or d.get("model") or ""), address)
    except (ValueError, AttributeError, TypeError):
        return None
