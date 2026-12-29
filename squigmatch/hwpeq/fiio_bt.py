"""FiiO Bluetooth multi-slot PEQ driver (33 FiiO / JadeAudio models).

The formats are those FiiO's own apps use; reading was checked on a real BTR17 and Retro Nano.

Transport framing (Classic SPP or BLE GATT):
  - Classic SPP (`bt="spp"`): wraps GAIA PDU in `FF <ver> 00 <len> <pdu>` (`ver=0x03` for feature 0x66/0x30,
    `ver=0x01` for legacy vendor `0x000A`).
  - BLE GATT (`bt="ble"`): sends the raw GAIA PDU directly with NO `FF <ver> 00 <len>` RFCOMM header.

Protocol families (some models wrap them differently: WIRE_OF):
  1. `f66_3` (BTR17, BTR19, BTR25, BR15 R2R, UTWS17, SP5, K13/K13 R2R, EH11, EH13,
     SA1, Retro Box, PeaClip Ns, Trustblu, BT11, Air Link):
       PDU: `00 1D CC <cmd24_be> <payload>` (RX `00 1D CD <cmd24_be> <payload>`)
       Commands (act on active slot): `0x030101`/`0x130101` enable, `0x030401`/`0x130401` slot,
       `0x030D01` get bands `[0, n-1]` (1 frame/band: `[idx, idx, 7B]`), `0x130D01` set band `[idx, idx, 7B]`,
       `0x030E01`/`0x130E01` pregain (`s16_be * 10`).
  2. `f66_2` (Retro Nano, BTR15, BTR13, BTR7, K7, Q15, SP3 BT, FW3):
       PDU: `00 0A 04 <cmd16_be> <payload>` (RX `00 0A 84 <cmd_hi> <status> <cmd_lo> <payload>`); FW3: see WIRE_OF
       Commands (slot-addressed, `batch=False`): `0x0301`/`0x1301` enable, `0x0304`/`0x1304` slot,
       `0x0302` get band `[slot, idx]` (1 band/request), `0x1302` set band `[slot, idx, 7B]`,
       `0x0308`/`0x1308` pregain `[slot]` / `[slot, s16_be * 10]`.
  3. `legacy` (K9*, Q7; the older models with these commands only have a graphic EQ, see NOT_OFFERED):
       PDU: `00 0A <cmd16_be> <payload>` (SPP `FF 01 00 <len> ...`, RX `00 0A <cmd|0x8000>` or `00 0A 84 ...`)
       Commands: `0x0419`/`0x0408` enable, `0x0435`/`0x0423` slot (`0x041B`/`0x040A` EH3 NC),
       `0x041A`/`0x0409` band, `0x0451`/`0x0452` pregain (K9*/Q7).
  4. `tws1` (UTWS5, UTWS5 2025, FW5):
       PDU: `00 1D 30 <cmd8> <payload>` (RX `00 1D 31 <cmd8> <payload>`)
       Commands: `0x17`/`0x16` enable, `0x1B`/`0x1A` slot, `0x19`/`0x18` band, `0x2C`/`0x2B` pregain.
  5. `gaia3_ble` (BR13, not offered: band format unknown):
       PDU: `00 1D <cmd16_be> <payload>` over BLE (`0x0A02`/`0x0A03` slot, `0x0A05`/`0x0A06` bands,
       `0x0A07`/`0x0A08` pregain).

Note: `0x1309` / `0x130F01` / `0x0453` / `0x2D` reset the EQ and are never sent on write.
Filter types match FiiO USB (`0=PK, 1=LSC, 2=HSC, 3=BP, 4=LPQ, 5=HPQ, 6=AP`).
"""
from __future__ import annotations

import struct
import time

from ..devices import DeviceProfile
from . import devspec, fiio
from .driver import Driver
from .model import (DeviceInfo, DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq, Slot)

FAMILY = "fiio_bt"
VENDOR = 0x001D
VENDOR_LEGACY = 0x000A
VERSION = 3
FEATURE_FIIO = 0x66
FEATURE_BYTE = FEATURE_FIIO << 1  # 0xCC
FEATURE_TWS_BYTE = 0x30

# 2-byte feature 0x66 commands (`f66_2`)
CMD_GET_ENABLE = 0x0301
CMD_GET_BANDS = 0x0302
CMD_GET_SLOT = 0x0304
CMD_GET_SLOTS = 0x0305
CMD_GET_PREGAIN = 0x0308
CMD_GET_NAME = 0x030B

CMD_SET_ENABLE = 0x1301
CMD_SET_BAND = 0x1302
CMD_SET_SLOT = 0x1304
CMD_SET_PREGAIN = 0x1308
CMD_RESET_SLOT = 0x1309
CMD_SET_NAME = 0x130B

# 3-byte feature 0x66 commands (`f66_3`)
CMD3_GET_ENABLE = 0x030101
CMD3_GET_SLOT = 0x030401
CMD3_GET_NAME = 0x030C01
CMD3_GET_BANDS = 0x030D01
CMD3_GET_PREGAIN = 0x030E01

CMD3_SET_ENABLE = 0x130101
CMD3_SET_SLOT = 0x130401
CMD3_SET_NAME = 0x130C01
CMD3_SET_BAND = 0x130D01
CMD3_SET_PREGAIN = 0x130E01
CMD3_RESET_SLOT = 0x130F01

# Legacy vendor 0x000A commands (`legacy`)
LEG_GET_ENABLE, LEG_SET_ENABLE = 0x0419, 0x0408
LEG_GET_SLOT, LEG_SET_SLOT = 0x0435, 0x0423
LEG_EH3_GET_SLOT, LEG_EH3_SET_SLOT = 0x041B, 0x040A
LEG_GET_BAND, LEG_SET_BAND = 0x041A, 0x0409
LEG_GET_PREGAIN, LEG_SET_PREGAIN = 0x0451, 0x0452

# 1-byte commands (`tws1`: UTWS5, FW5)
TWS_GET_ENABLE, TWS_SET_ENABLE = 0x17, 0x16
TWS_GET_SLOT, TWS_SET_SLOT = 0x1B, 0x1A
TWS_GET_BAND, TWS_SET_BAND = 0x19, 0x18
TWS_GET_PREGAIN, TWS_SET_PREGAIN = 0x2C, 0x2B
TWS_GET_NAME, TWS_SET_NAME = 0x2F, 0x30

# Models whose slots can be named in FiiO's own app
SLOT_NAME_TOKENS = frozenset({
    "BTR17", "BTR19", "BTR25", "BR15R2R", "FIIOEH11", "FIIOEH13", "UTWS17",
    "RETROBOX", "PEACLIPNS", "TRUSTBLU",
    "RETRONANO", "BTR15", "BTR13", "BTR7", "FIIOQ15",
    "UTWS52025", "FIIOFW5",
})
SLOT_NAME_WRITE_ONLY_TOKENS = frozenset({"FIIOQ15"})
SLOT_NAME_MAX = 8

# BR13 BLE GAIA v3 commands (`gaia3_ble`)
BR13_GET_SLOT, BR13_SET_SLOT = 0x0A02, 0x0A03
BR13_GET_BAND, BR13_SET_BAND = 0x0A05, 0x0A06
BR13_GET_PREGAIN, BR13_SET_PREGAIN = 0x0A07, 0x0A08

# Which header a model puts around its commands when that isn't the usual one for its command length, as
# FiiO's own app does it:
#   v3  `FF 03 00 <len> 00 1D CC <cmd16>`   FW3
#   v1  `FF 01 00 <len> 00 0A 04 <cmd24>`   SP5
#   f1  `F1 10 00 <whole length> <cmd24> <data> FF` on a BLE channel of its own. Confirmed in the app for EH11, EH13,
#       SA1 and K13 R2R; its model list puts K13, Trustblu, Retro Box and PeaClip Ns in the same group.
# UTWS5, UTWS5 2025 and FW5 (tws1) use feature CC on the serial port and 30 over BLE.
WIRE_OF = {"FIIOFW3": "v3", "FIIOSP5": "v1",
           **dict.fromkeys(("FIIOEH11", "FIIOEH13", "FIIOSA1", "K13R2R", "FIIOK13", "TRUSTBLU", "RETROBOX", "PEACLIPNS"), "f1")}
F1_WRITE_UUID = "00001101-04a5-1000-1000-40ed981a04a5"
F1_NOTIFY_UUID = "00001102-04a5-1000-1000-40ed981a04a5"
F1_HEAD = b"\xF1\x10\x00"

READ_TIMEOUT_MS = 2000
MAX_PUMPS = 60
STEP_WAIT_S = 0.05

NOTE = ("FiiO Bluetooth multi-slot PEQ (as FiiO's own app does it; reading was checked on a BTR17, "
        "other models and writes not yet hardware-verified).")

_SLOTS_160_10 = tuple(range(160, 170))
_SLOTS_160_3 = (160, 161, 162)
_SLOTS_160_2 = (160, 161)
_SLOTS_4_8_9 = (4, 8, 9)
_SLOTS_7_8_9 = (7, 8, 9)
_SLOTS_3_4_5 = (3, 4, 5)

# What each model's app offers (FiiO's own filterList); an empty list there means peaks only.
TYPES_PK = ("PK",)
TYPES_NO_HPQ = ("PK", "LSC", "HSC", "BP", "LPQ", "AP")
TYPES_NO_BP = ("PK", "LSC", "HSC", "LPQ", "HPQ", "AP")
TYPES_NO_BP_AP = ("PK", "LSC", "HSC", "LPQ", "HPQ")

# Known models we don't offer, because we'd have to guess how they work. They show up as "not supported yet".
NOT_OFFERED: dict[str, str] = {
    **dict.fromkeys(("BTR52021", "BTR5", "BTR3K", "BTR3", "EH3NC", "LCBT2", "LCBT1", "Q5STC", "FIIOQ5S"),
                    "graphic EQ only: FiiO's data says it has no advanced PEQ"),
    **dict.fromkeys(("K17R2R", "FIIOK17", "FIIOK15"), "no Bluetooth EQ protocol known"),
    "JADEAUDIOLEVEL1": "uses another band command (0x15) with an unknown format",
    "FIIOBR13": "band format unknown",
    # Its bands are positions in tables, and FiiO's 5.0.0 app has a save command (0x1305) whose data we can't read.
    "FIIOK19": "how it saves an EQ is unknown",
}

# Official FiiO / JadeAudio Bluetooth PEQ models
# Tuple: (squashed_token, display_name, bands, types, gain_range, custom_slot_ids, bt_mode, proto, has_pregain)
BT_MODELS: tuple[tuple[str, str, int, tuple[str, ...], tuple[float, float], tuple[int, ...], str, str, bool], ...] = (
    # --- 10-slot USER1..USER10 ---
    ("BTR17", "FiiO BTR17", 10, fiio.TYPES_3, (-12.0, 12.0), _SLOTS_160_10, "spp", "f66_3", True),
    ("BTR19", "FiiO BTR19", 10, fiio.TYPES_7, (-12.0, 12.0), _SLOTS_160_10, "spp", "f66_3", True),
    ("BTR25", "FiiO BTR25", 10, fiio.TYPES_7, (-12.0, 12.0), _SLOTS_160_10, "spp", "f66_3", True),
    ("BR15R2R", "FiiO BR15 R2R", 10, TYPES_NO_HPQ, (-24.0, 12.0), _SLOTS_160_10, "ble", "f66_3", True),
    ("K13R2R", "FiiO K13 R2R", 10, fiio.TYPES_7, (-24.0, 12.0), _SLOTS_160_10, "ble", "f66_3", True),
    ("FIIOK13", "FiiO K13", 10, fiio.TYPES_7, (-24.0, 12.0), _SLOTS_160_10, "ble", "f66_3", True),
    ("BT11", "FiiO BT11", 10, TYPES_NO_BP, (-12.0, 12.0), _SLOTS_160_10, "ble", "f66_3", True),
    ("AIRLINK", "FiiO Air Link", 10, TYPES_NO_BP, (-12.0, 12.0), _SLOTS_160_10, "ble", "f66_3", True),
    ("TRUSTBLU", "JadeAudio Trustblu", 31, fiio.TYPES_7, (-12.0, 12.0), _SLOTS_160_10, "ble", "f66_3", True),
    # --- 3-slot USER1..USER3 ---
    ("RETRONANO", "FiiO Retro Nano", 10, fiio.TYPES_7, (-12.0, 12.0), _SLOTS_160_3, "ble", "f66_2", True),
    ("BTR13", "FiiO BTR13", 10, fiio.TYPES_7, (-12.0, 12.0), _SLOTS_7_8_9, "spp", "f66_2", True),
    ("BTR15", "FiiO BTR15", 10, fiio.TYPES_3, (-12.0, 12.0), _SLOTS_4_8_9, "spp", "f66_2", True),
    ("BTR7", "FiiO BTR7", 10, fiio.TYPES_3, (-12.0, 12.0), _SLOTS_4_8_9, "spp", "f66_2", True),
    ("FIIOQ15", "FiiO Q15", 10, TYPES_PK, (-12.0, 12.0), _SLOTS_4_8_9, "ble", "f66_2", True),
    ("FIIOQ7", "FiiO Q7", 10, TYPES_PK, (-12.0, 12.0), _SLOTS_4_8_9, "ble", "legacy", True),
    ("FIIOK7", "FiiO K7", 10, TYPES_PK, (-12.0, 12.0), _SLOTS_4_8_9, "spp", "f66_2", True),
    ("K9PROESS", "FiiO K9 Pro ESS", 10, TYPES_PK, (-12.0, 12.0), _SLOTS_4_8_9, "ble", "legacy", True),
    ("K9PRO", "FiiO K9 Pro", 10, TYPES_PK, (-12.0, 12.0), _SLOTS_4_8_9, "ble", "legacy", True),
    ("K9AKM", "FiiO K9 AKM", 10, TYPES_PK, (-12.0, 12.0), _SLOTS_4_8_9, "ble", "legacy", True),
    ("FIIOK9", "FiiO K9", 10, TYPES_PK, (-12.0, 12.0), _SLOTS_4_8_9, "ble", "legacy", True),
    ("SP3BT", "FiiO SP3 BT", 10, TYPES_PK, (-12.0, 12.0), _SLOTS_4_8_9, "spp", "f66_2", True),
    ("FIIOSP5", "FiiO SP5", 10, fiio.TYPES_3, (-12.0, 12.0), _SLOTS_160_3, "spp", "f66_3", True),
    ("UTWS17", "FiiO UTWS17", 10, fiio.TYPES_3, (-24.0, 12.0), _SLOTS_160_3, "spp", "f66_3", True),
    ("UTWS52025", "FiiO UTWS5 2025", 10, fiio.TYPES_3, (-12.0, 12.0), _SLOTS_7_8_9, "spp", "tws1", True),
    ("UTWS5", "FiiO UTWS5", 10, TYPES_PK, (-12.0, 12.0), _SLOTS_4_8_9, "spp", "tws1", True),
    ("FIIOFW5", "FiiO FW5", 10, fiio.TYPES_3, (-12.0, 12.0), _SLOTS_3_4_5, "spp", "tws1", True),
    ("FIIOFW3", "FiiO FW3", 10, TYPES_PK, (-12.0, 12.0), _SLOTS_3_4_5, "spp", "f66_2", True),
    ("FIIOEH11", "FiiO EH11", 10, fiio.TYPES_3, (-12.0, 12.0), _SLOTS_160_3, "ble", "f66_3", True),
    ("FIIOEH13", "FiiO EH13", 10, fiio.TYPES_7, (-12.0, 12.0), _SLOTS_160_3, "ble", "f66_3", True),
    ("FIIOSA1", "FiiO SA1", 31, fiio.TYPES_7, (-12.0, 12.0), _SLOTS_160_3, "ble", "f66_3", True),
    ("PEACLIPNS", "FiiO PeaClip Ns", 10, fiio.TYPES_7, (-12.0, 12.0), _SLOTS_160_3, "ble", "f66_3", True),
    # --- 2-slot USER1..USER2 ---
    ("RETROBOX", "FiiO Retro Box", 10, TYPES_NO_BP_AP, (-12.0, 12.0), _SLOTS_160_2, "ble", "f66_3", True),
)


def match(c) -> DeviceInfo | None:
    return None  # Bluetooth-only family (matched in bluetooth.py)


# Which model an address belongs to: FiiO's own (40:ED:98), then the first and last value of its last 5 digits.
# The name can be changed by the user, the address can't. Not every unit is in these ranges, so others go by name.
FIIO_ADDRESSES = "40ED98"
ADDRESS_RANGES = (("BTR17", 0xD28B5, 0xD36C4), ("RETRONANO", 0xD4601, 0xD49E8), ("BTR13", 0xC7311, 0xC7C70),
                  ("BTR15", 0xC1C59, 0xC24F0), ("FIIOQ15", 0xC4689, 0xC48E0))


def token_of_address(address: str) -> str | None:
    """The BT_MODELS token of the model this address belongs to, or None when the address doesn't say."""
    digits = "".join(ch for ch in str(address).upper() if ch in "0123456789ABCDEF")
    if len(digits) != 12 or not digits.startswith(FIIO_ADDRESSES):
        return None
    n = int(digits[7:], 16)
    return next((tok for tok, first, last in ADDRESS_RANGES if first <= n <= last), None)


def match_address(key: str, product: str, address: str) -> DeviceInfo | None:
    """The device by its address alone, whatever it is called; None when the address doesn't say."""
    tok = token_of_address(address)
    return match_bluetooth(tok, key, product, address) if tok else None


def match_bluetooth(squashed: str, key: str, product: str, address: str) -> DeviceInfo | None:
    if any(tok in squashed for tok in NOT_OFFERED):
        return None
    for tok, display, bands, types, gain_range, slot_ids, bt_mode, proto, has_pregain in BT_MODELS:
        if tok in squashed:
            slots = tuple(Slot(sid, f"USER{i + 1}", True) for i, sid in enumerate(slot_ids))
            wire = WIRE_OF.get(tok)
            cmd_bytes = 3 if proto == "f66_3" else (1 if proto == "tws1" else 2)
            profile = DeviceProfile(display, max_bands=bands, gain_min=gain_range[0], gain_max=gain_range[1],
                                    q_min=0.25, q_max=10.0, fc_min=20.0, fc_max=20000.0, shelves="LSC" in types,
                                    fc_step=1.0, gain_step=0.1, q_step=0.01, verified=False, note=NOTE)
            return DeviceInfo(
                key=key, vid=0, pid=0, product=product, family=FAMILY, model=f"{display} (Bluetooth)",
                profile=profile, types=types, slots=slots, disabled_slot=240,
                pregain_range=gain_range if has_pregain else (0.0, 0.0),
                note=NOTE,
                params={"bt": bt_mode, "address": address, "needs_audio": False,
                        # 1: `FF 01` frames on the serial port
                        "gaia": 1 if wire == "v1" or (wire is None and proto in ("legacy", "f66_2")) else 3,
                        "wire": wire,
                        **({"ble_write_uuid": F1_WRITE_UUID, "ble_notify_uuid": F1_NOTIFY_UUID} if wire == "f1" else {}),
                        "fiio_feature": FEATURE_FIIO, "proto": proto, "cmd_bytes": cmd_bytes,
                        "eh3_slot_cmd": (tok == "EH3NC"), "has_pregain": has_pregain,
                        "has_slot_cmd": (tok not in ("Q5STC", "FIIOQ5S")),
                        "hw_slot_name_limit": SLOT_NAME_MAX if tok in SLOT_NAME_TOKENS else 0,
                        "hw_slot_name_charset": "ascii" if tok in SLOT_NAME_TOKENS else "",
                        "hw_slot_name_read": (tok in SLOT_NAME_TOKENS and tok not in SLOT_NAME_WRITE_ONLY_TOKENS),
                        "pregain_step": 0.1},
            )
    return None


def encode_frame(cmd: int, payload: bytes = b"", *, cmd_bytes: int = 2,
                 proto: str | None = None, ble: bool = False, wire: str | None = None) -> bytes:
    """Build one FiiO BT packet (SPP with RFCOMM header, or raw GAIA PDU for BLE GATT). `wire`: see WIRE_OF."""
    payload = bytes(payload)
    if proto is None:
        proto = "f66_3" if cmd_bytes == 3 else ("tws1" if cmd_bytes == 1 else "f66_2")

    if wire == "f1":
        size = 8 + len(payload)
        if size > 255:
            raise DeviceProtocolError("FiiO BT frame payload is too long.")
        return F1_HEAD + bytes([size]) + cmd.to_bytes(3, "big") + payload + b"\xFF"
    if wire == "v3" and not ble:
        pdu = bytes([0x00, 0x1D, FEATURE_BYTE, (cmd >> 8) & 0xFF, cmd & 0xFF]) + payload
        rfcomm_ver, rfcomm_len = VERSION, 1 + len(payload)
    elif wire == "v1" and not ble:
        pdu = bytes([0x00, VENDOR_LEGACY, 0x04]) + cmd.to_bytes(3, "big") + payload
        rfcomm_ver, rfcomm_len = 1, 2 + len(payload)
    elif proto == "f66_3":
        pdu = bytes([0x00, 0x1D, FEATURE_BYTE, (cmd >> 16) & 0xFF, (cmd >> 8) & 0xFF, cmd & 0xFF]) + payload
        rfcomm_ver, rfcomm_len = VERSION, 2 + len(payload)
    elif proto == "f66_2":
        # GAIA v1 FiiO custom prefix `00 0A 04 <cmd16_be> <payload>` (checked on a Retro Nano)
        pdu = bytes([0x00, VENDOR_LEGACY, 0x04, (cmd >> 8) & 0xFF, cmd & 0xFF]) + payload
        rfcomm_ver, rfcomm_len = 1, 1 + len(payload)
    elif proto == "legacy":
        pdu = bytes([0x00, VENDOR_LEGACY, (cmd >> 8) & 0xFF, cmd & 0xFF]) + payload
        rfcomm_ver, rfcomm_len = 1, len(payload)
    elif proto == "tws1":
        pdu = bytes([0x00, 0x1D, FEATURE_TWS_BYTE if ble else FEATURE_BYTE, cmd & 0xFF]) + payload
        rfcomm_ver, rfcomm_len = VERSION, len(payload)
    elif proto == "gaia3_ble":
        pdu = bytes([0x00, 0x1D, (cmd >> 8) & 0xFF, cmd & 0xFF]) + payload
        rfcomm_ver, rfcomm_len = VERSION, len(payload)
    else:
        raise DeviceProtocolError(f"Unknown FiiO BT protocol {proto!r}.")

    if ble:
        return pdu
    if rfcomm_len > 254:
        raise DeviceProtocolError("FiiO BT frame payload exceeds 254 bytes.")
    return bytes([0xFF, rfcomm_ver, 0x00, rfcomm_len]) + pdu


def decode_frame(data: bytes, *, cmd_bytes: int = 2, proto: str | None = None,
                 wire: str | None = None) -> tuple[int, bytes] | None:
    """Decode one FiiO BT packet (either RFCOMM-framed `FF <ver> ...` or raw BLE GATT PDU) -> (cmd, payload)."""
    data = bytes(data)
    if wire == "f1":    # only a whole frame counts as an answer
        if len(data) < 8 or data[:3] != F1_HEAD or data[3] != len(data) or data[-1] != 0xFF:
            return None
        return int.from_bytes(data[4:7], "big"), data[7:-1]
    if proto is None:
        proto = "f66_3" if cmd_bytes == 3 else ("tws1" if cmd_bytes == 1 else "f66_2")

    # Strip RFCOMM header if present
    if len(data) >= 8 and data[0] == 0xFF and data[1] in (1, 3, 4):
        body_len = data[3]
        pdu = data[4:min(len(data), 8 + body_len)]
    else:
        pdu = data

    if proto == "f66_3":
        known = pdu[:2] == b"\x00\x1D" and (pdu[2:3] or b"\0")[0] & 0xFE == FEATURE_BYTE
        if len(pdu) < 6 or not (known or (wire == "v1" and pdu[:3] in (b"\x00\x0A\x84", b"\x00\x0A\x04"))):
            return None
        return (pdu[3] << 16) | (pdu[4] << 8) | pdu[5], pdu[6:]
    if proto == "f66_2":
        # Reply: `00 0A 84 <cmd_hi> <status> <cmd_lo> <payload>`; after `00 1D CD` on the FW3
        if len(pdu) >= 6 and pdu[:3] in ((b"\x00\x1D\xCD",) if wire == "v3" else (b"\x00\x0A\x84",)):
            cmd = (pdu[3] << 8) | pdu[5]
            return (cmd, pdu[6:]) if pdu[4] == 0 else (cmd, b"")
        # GAIA v1 FiiO request: `00 0A 04 <cmd16_be> <payload>`
        if len(pdu) >= 5 and pdu[0] == 0x00 and pdu[1] == VENDOR_LEGACY and pdu[2] == 0x04:
            return (pdu[3] << 8) | pdu[4], pdu[5:]
        # Fallback: GAIA v3 2-byte feature 0x66 (`00 1D CC/CD <cmd16_be> <payload>`)
        if len(pdu) >= 5 and pdu[0] == 0x00 and pdu[1] == 0x1D and (pdu[2] & 0xFE) == FEATURE_BYTE:
            return (pdu[3] << 8) | pdu[4], pdu[5:]
        return None
    if proto == "legacy":
        if len(pdu) < 4 or pdu[0] != 0x00 or pdu[1] != VENDOR_LEGACY:
            return None
        raw_cmd = (pdu[2] << 8) | pdu[3]
        # GAIA v1 ACK replies set bit 15 (0x8000) and prepend a 1-byte status
        if raw_cmd & 0x8000:
            pl = pdu[5:] if len(pdu) >= 5 else b""
            return raw_cmd & 0x7FFF, pl
        return raw_cmd, pdu[4:]
    if proto == "tws1":
        if len(pdu) < 4 or pdu[0] != 0x00 or pdu[1] != 0x1D or (
                pdu[2] & 0xFE) not in (FEATURE_TWS_BYTE, FEATURE_BYTE):
            return None
        return pdu[3], pdu[4:]
    if proto == "gaia3_ble":
        if len(pdu) < 4 or pdu[0] != 0x00 or pdu[1] != 0x1D:
            return None
        raw_cmd = (pdu[2] << 8) | pdu[3]
        return raw_cmd & ~0x0100, pdu[4:]
    return None


UNTYPED_REPLY = 8   # [slot, idx, gain s16, freq u16, q u16]: a band without a filter type


def encode_band_payload(slot: int, idx: int, band: HwBand, *, cmd_bytes: int = 2, typed: bool = True) -> bytes:
    """Encode one band payload: 9 bytes, or 8 without the filter type (`typed=False`: K7, K9, Q7, Q15, and FW3, FW5 and
    UTWS5 with older firmware):
    - 3-byte models (`0x130D01`): `[idx, idx, gain*10 s16, freq u16, q*100 u16, type]`
    - 2-byte / legacy / tws1 models: `[slot, idx, gain*10 s16, freq u16, q*100 u16, type]`
    """
    # The ranges are the wire format's: write_eq has checked the device's own, and a restore may be outside those.
    g_raw = max(-32768, min(32767, int(round(band.gain * 10))))
    fc_raw = max(0, min(65535, int(round(band.fc))))
    q_raw = max(0, min(65535, int(round(band.q * 100))))
    t_code = band.code if band.code is not None else fiio.TYPE_CODES.get(band.type, 0)
    b0 = idx & 0xFF if cmd_bytes == 3 else slot & 0xFF
    data = struct.pack(">BBhHHB", b0, idx & 0xFF, g_raw, fc_raw, q_raw, t_code)
    return data if typed else data[:-1]


def decode_bands_payload(payload: bytes) -> tuple[HwBand, ...]:
    """Decode bands from a band reply payload (7 bytes per band after 2- or 3-byte header)."""
    if len(payload) == UNTYPED_REPLY:
        g_raw, fc_raw, q_raw = struct.unpack_from(">hHH", payload, 2)
        return (HwBand("PK", float(fc_raw), round(g_raw / 10.0, 2), round(q_raw / 100.0, 2), True),)
    if len(payload) < 7:
        return ()
    if len(payload) >= 10 and (len(payload) - 3) % 7 == 0:
        body = payload[3:]
    elif len(payload) >= 9 and (len(payload) - 2) % 7 == 0:
        body = payload[2:]
    elif len(payload) % 7 == 0:
        body = payload
    else:
        return ()   # a length we don't know: the caller says so, rather than showing made-up bands
    bands: list[HwBand] = []
    for off in range(0, len(body) - 6, 7):
        g_raw, fc_raw, q_raw, t_code = struct.unpack_from(">hHHB", body, off)
        known = t_code in fiio.CODE_TYPES
        bands.append(HwBand(fiio.CODE_TYPES.get(t_code, "PK"), float(fc_raw), round(g_raw / 10.0, 2),
                            round(q_raw / 100.0, 2), True, None if known else t_code))
    return tuple(bands)


class FiioBtDriver(Driver):
    def __init__(self, info: DeviceInfo, transport, sleep=time.sleep, timeout_ms: int = READ_TIMEOUT_MS):
        super().__init__(info, transport)
        self._sleep = sleep
        self._timeout_ms = timeout_ms
        self._cmd_bytes = int(info.params.get("cmd_bytes", 2))
        self._wire = info.params.get("wire")
        self._proto = str(info.params.get("proto") or ("f66_3" if self._cmd_bytes == 3 else "f66_2"))
        self._ble = bool(transport.is_ble) if hasattr(transport, "is_ble") else (str(info.params.get("bt", "spp")).lower() == "ble")
        self._has_pregain = bool(info.params.get("has_pregain", True))
        self._typed: bool | None = None     # does this device send a filter type with its bands? Known after a read
        self._has_slot_cmd = bool(info.params.get("has_slot_cmd", True))
        self._eh3_slot = bool(info.params.get("eh3_slot_cmd", False))
        self._resume_slot: int | None = None

    def _cmds(self) -> tuple[int | None, int | None, int | None, int | None, int, int, int | None, int | None]:
        """(get_en, set_en, get_slot, set_slot, get_band, set_band, get_pg, set_pg)."""
        if self._proto == "f66_3":
            return (CMD3_GET_ENABLE, CMD3_SET_ENABLE, CMD3_GET_SLOT, CMD3_SET_SLOT,
                    CMD3_GET_BANDS, CMD3_SET_BAND, CMD3_GET_PREGAIN, CMD3_SET_PREGAIN)
        if self._proto == "legacy":
            if not self._has_slot_cmd:
                gs, ss = (None, None)
            else:
                gs, ss = (LEG_EH3_GET_SLOT, LEG_EH3_SET_SLOT) if self._eh3_slot else (LEG_GET_SLOT, LEG_SET_SLOT)
            pg = (LEG_GET_PREGAIN, LEG_SET_PREGAIN) if self._has_pregain else (None, None)
            return (LEG_GET_ENABLE, LEG_SET_ENABLE, gs, ss, LEG_GET_BAND, LEG_SET_BAND, pg[0], pg[1])
        if self._proto == "tws1":
            return (TWS_GET_ENABLE, TWS_SET_ENABLE, TWS_GET_SLOT, TWS_SET_SLOT,
                    TWS_GET_BAND, TWS_SET_BAND, TWS_GET_PREGAIN, TWS_SET_PREGAIN)
        if self._proto == "gaia3_ble":
            return (None, None, BR13_GET_SLOT, BR13_SET_SLOT,
                    BR13_GET_BAND, BR13_SET_BAND, BR13_GET_PREGAIN, BR13_SET_PREGAIN)
        pg = (CMD_GET_PREGAIN, CMD_SET_PREGAIN) if self._has_pregain else (None, None)
        return (CMD_GET_ENABLE, CMD_SET_ENABLE, CMD_GET_SLOT, CMD_SET_SLOT,
                CMD_GET_BANDS, CMD_SET_BAND, pg[0], pg[1])

    def _drain(self) -> None:
        for _ in range(MAX_PUMPS):
            if self.transport.read(0) is None:
                break

    def _encode(self, cmd: int, payload: bytes = b"") -> bytes:
        return encode_frame(cmd, payload, cmd_bytes=self._cmd_bytes, proto=self._proto, ble=self._ble, wire=self._wire)

    def _decode(self, raw: bytes) -> tuple[int, bytes] | None:
        return decode_frame(raw, cmd_bytes=self._cmd_bytes, proto=self._proto, wire=self._wire)

    def _request(self, cmd: int, payload: bytes = b"") -> bytes:
        self._drain()
        self.transport.write(0, self._encode(cmd, payload))
        for _ in range(MAX_PUMPS):
            r = self.transport.read(self._timeout_ms)
            if r is None:
                break
            parsed = self._decode(r[1])
            if parsed is None:
                continue
            got_cmd, data = parsed
            if got_cmd == cmd:
                return data
        raise DeviceTimeout(f"The {self.info.model} didn't answer BT command 0x{cmd:X}.")

    def _request_bands_3byte(self, count: int) -> tuple[HwBand, ...]:
        """All `count` bands, asked for a second time when some didn't arrive. Never a partial list: it would be
        backed up as the whole EQ, and Undo would then write back something else."""
        by_idx: dict[int, HwBand] = {}
        for _ in range(2):
            by_idx.update(self._collect_bands_3byte(count))
            if len(by_idx) >= count:
                return tuple(by_idx[i] for i in range(count))
        if not by_idx:
            raise DeviceTimeout(f"The {self.info.model} didn't answer BT command 0x{CMD3_GET_BANDS:X}.")
        raise DeviceTimeout(f"The {self.info.model} only sent {len(by_idx)} of its {count} bands. Try again.")

    def _collect_bands_3byte(self, count: int) -> dict[int, HwBand]:
        """0x030D01 [0, count-1] returns one 19-byte frame per band (payload: [idx, idx, 7B band])."""
        self._drain()
        self.transport.write(0, self._encode(CMD3_GET_BANDS, bytes([0, max(0, count - 1)])))
        by_idx: dict[int, HwBand] = {}
        for _ in range(max(MAX_PUMPS, count * 4)):
            r = self.transport.read(self._timeout_ms)
            if r is None:
                break
            parsed = self._decode(r[1])
            if parsed is None:
                continue
            got_cmd, data = parsed
            if got_cmd != CMD3_GET_BANDS or len(data) < 9:
                continue
            idx = data[0]
            decoded = decode_bands_payload(data)
            if decoded and idx < count:
                by_idx[idx] = decoded[0]
            if len(by_idx) >= count:
                break
        return by_idx

    def _slot_index(self, slot: int) -> int:
        """0-based user slot index (0, 1, 2...) used by f66_2/tws1 band & pregain commands."""
        for idx, s in enumerate(self.info.slots):
            if s.id == slot:
                return idx
        return 0

    def _slot_addr(self, slot: int) -> int:
        """What the band and pre-gain commands call a slot: its position (4, 8, 9 -> 0, 1, 2), also on K9 and Q7."""
        return (slot if self._proto == "gaia3_ble" else self._slot_index(slot)) & 0xFF

    def _read_pregain(self, slot: int) -> float:
        get_pg = self._cmds()[6]
        if get_pg is None:
            return 0.0
        if self._proto == "f66_3":
            pl = b""
        else:
            pl = bytes([self._slot_addr(slot)])
        try:
            pg = self._request(get_pg, pl)
        except DeviceTimeout:
            pg = self._request(get_pg, pl)
        # Never a made-up 0 dB: it would be backed up, and Undo would then play the old EQ louder than it was.
        if len(pg) < 2:
            raise DeviceProtocolError(f"The {self.info.model} didn't say what its pre-gain is.")
        return round(struct.unpack_from(">h", pg, len(pg) - 2)[0] / 10.0, 2)

    def _send_set(self, cmd: int, payload: bytes = b"") -> None:
        self._drain()
        self.transport.write(0, self._encode(cmd, payload))
        if self._proto in ("f66_2", "legacy"):
            # GAIA v1 FiiO models reply with an ACK + status byte (`00 0A 84 <hi> <status> <lo>` on f66_2,
            # `00 0A <cmd|0x8000> <status>` on legacy). Wait briefly so commands stay ordered and non-zero
            # status (e.g. 0x05) is caught, while tolerating mock/older units that do not ACK writes.
            ack_ms = min(self._timeout_ms, 500)
            for _ in range(MAX_PUMPS):
                r = self.transport.read(ack_ms)
                if r is None:
                    break
                raw = bytes(r[1])
                pdu = raw[4:] if (len(raw) >= 8 and raw[0] == 0xFF and raw[1] in (1, 3, 4)) else raw
                if self._proto == "f66_2":
                    if len(pdu) >= 6 and pdu[:3] in ((b"\x00\x1D\xCD",) if self._wire == "v3" else (b"\x00\x0A\x84",)):
                        if ((pdu[3] << 8) | pdu[5]) == cmd:
                            if pdu[4] != 0:
                                raise DeviceProtocolError(
                                    f"The {self.info.model} refused BT command 0x{cmd:X} (status 0x{pdu[4]:02X})."
                                )
                            return
                elif len(pdu) >= 5 and pdu[0] == 0x00 and pdu[1] == VENDOR_LEGACY:
                    if ((pdu[2] << 8) | pdu[3]) == (cmd | 0x8000):
                        if pdu[4] != 0:
                            raise DeviceProtocolError(
                                f"The {self.info.model} refused BT command 0x{cmd:X} (status 0x{pdu[4]:02X})."
                            )
                        return
        self._sleep(STEP_WAIT_S)

    def read_slot(self) -> int | None:
        get_en, _se, get_slot = self._cmds()[:3]
        if get_en is not None:
            try:
                en = self._request(get_en)
                if en and en[0] == 0:
                    return self.info.disabled_slot
            except DeviceTimeout:
                pass
        if get_slot is None:
            return self.info.slots[0].id if self.info.slots else None
        data = self._request(get_slot)
        return data[0] if data else None

    def read_slot_eq(self, slot: int) -> HwEq:
        """Read a user slot's EQ over Bluetooth."""
        n = self.info.profile.max_bands
        get_band = self._cmds()[4]
        if self._proto == "f66_3":
            cur = self.read_slot()
            if cur != slot:
                self.select_slot(slot)
            bands = self._request_bands_3byte(n)
            return HwEq(bands, self._read_pregain(slot))

        # Non-batch protocols (f66_2, legacy, tws1, gaia3_ble): read band-by-band [slot_addr, idx]
        # (as FiiO's own app does). If band 0 returns all bands, accept them.
        slot_addr = self._slot_addr(slot)
        bands_list: list[HwBand] = []
        for i in range(n):
            pl = bytes([0, n - 1]) if self._proto == "gaia3_ble" else bytes([slot_addr & 0xFF, i & 0xFF])
            band_data = self._request(get_band, pl)
            self._typed = len(band_data) != UNTYPED_REPLY
            decoded = decode_bands_payload(band_data)
            if i == 0 and len(decoded) > 1:
                bands_list = list(decoded[:n])
                break
            if not decoded:
                raise DeviceProtocolError(f"The {self.info.model} didn't send band {i + 1}.")
            bands_list.append(decoded[0])
            if self._proto == "gaia3_ble":
                break
        return HwEq(tuple(bands_list), self._read_pregain(slot))

    def read_eq(self) -> HwEq:
        n = self.info.profile.max_bands
        if self._proto == "f66_3":
            bands = self._request_bands_3byte(n)
            return HwEq(bands, self._read_pregain(self.info.slots[0].id))
        slot = self.read_slot()
        valid = {s.id for s in self.info.slots if s.writable}
        if slot not in valid:
            slot = self.info.slots[0].id
        return self.read_slot_eq(slot)

    def check_restorable(self, eq: HwEq) -> None:
        devspec.check_wire(self.info, eq, fiio.TYPE_CODES, gain=(-3276.8, 3276.7), q=(0.0, 655.35), fc=(0.0, 65535.0),
                           pregain=(-3276.8, 3276.7) if self._has_pregain else None)

    def write_eq(self, eq: HwEq, slot: int) -> None:
        valid = {s.id for s in self.info.slots if s.writable}
        if slot not in valid:
            raise DeviceUnsupported(f"Slot {slot} isn't a writable user slot on {self.info.model}.")
        if self.restoring:
            self.check_restorable(eq)
        else:
            devspec.check_limits(self.info, eq)
        n = self.info.profile.max_bands
        pg_raw = max(-32768, min(32767, int(round(eq.pregain * 10))))
        _ge, _se, _gs, _ss, _gb, set_band, _gp, set_pg = self._cmds()

        if self._proto == "f66_3":
            self.select_slot(slot)
            self._sleep(0.15)
            if set_pg is not None:
                self._send_set(set_pg, struct.pack(">h", pg_raw))
            for i in range(n):
                b = eq.bands[i] if i < len(eq.bands) and eq.bands[i].enabled else HwBand("PK", 1000.0, 0.0, 1.0, True)
                self._send_set(set_band, encode_band_payload(slot, i, b, cmd_bytes=3))
            self._sleep(0.15)
            return

        slot_addr = self._slot_addr(slot)
        if self._typed is None:     # not read yet: ask for one band, so that we write the form this device uses
            self._typed = len(self._request(_gb, bytes([slot_addr, 0]))) != UNTYPED_REPLY
        if not self._typed and any(b.enabled and (b.type != "PK" or b.code is not None) for b in eq.bands):
            raise DeviceUnsupported(f"The {self.info.model} only takes peak filters.")
        if set_pg is not None:
            self._send_set(set_pg, struct.pack(">Bh", slot_addr & 0xFF, pg_raw))
        for i in range(n):
            b = eq.bands[i] if i < len(eq.bands) and eq.bands[i].enabled else HwBand("PK", 1000.0, 0.0, 1.0, True)
            self._send_set(set_band, encode_band_payload(slot_addr, i, b, cmd_bytes=2,
                                                                   typed=self._typed))
        if self._cmds()[3] is not None:
            self.select_slot(slot)
        else:
            self.set_enabled(True)

    def _set_enable_raw(self, on: bool) -> None:
        set_en = self._cmds()[1]
        if set_en is not None:
            self._send_set(set_en, bytes([1 if on else 0]))

    def select_slot(self, slot: int) -> None:
        if slot == self.info.disabled_slot:
            self.set_enabled(False)
            return
        # FiiO BT devices (verified on Retro Nano hardware) refuse SET_SLOT with status 0x05 while EQ is off.
        # Ensure EQ is enabled before switching presets.
        self._set_enable_raw(True)
        set_slot = self._cmds()[3]
        if set_slot is None:
            return
        self._send_set(set_slot, bytes([slot & 0xFF]))

    def set_enabled(self, on: bool, resume_slot: int | None = None) -> None:
        set_slot = self._cmds()[3]
        off = self.info.disabled_slot
        if not on:
            try:
                cur = self.read_slot()
            except (DeviceTimeout, DeviceProtocolError):
                cur = None
            if cur is not None and cur != off:
                self._resume_slot = cur
            self._set_enable_raw(False)
            if self._proto == "f66_3" and set_slot is not None and off is not None:
                self._send_set(set_slot, bytes([off & 0xFF]))
            return
        target = resume_slot if resume_slot is not None else self._resume_slot
        if self._proto == "f66_3" and target is None and self.info.slots:
            target = next((s.id for s in self.info.slots if s.writable), self.info.slots[0].id)
        self._set_enable_raw(True)
        if target is not None and target != off and set_slot is not None:
            self._send_set(set_slot, bytes([target & 0xFF]))

    def _name_cmds(self) -> tuple[int | None, int | None]:
        if not int(self.info.params.get("hw_slot_name_limit", 0)):
            return (None, None)
        can_read = bool(self.info.params.get("hw_slot_name_read", True))
        if self._proto == "f66_3":
            return (CMD3_GET_NAME if can_read else None, CMD3_SET_NAME)
        if self._proto == "f66_2":
            return (CMD_GET_NAME if can_read else None, CMD_SET_NAME)
        if self._proto == "tws1":
            return (TWS_GET_NAME if can_read else None, TWS_SET_NAME)
        return (None, None)

    def slot_name_limit(self) -> int:
        return int(self.info.params.get("hw_slot_name_limit", 0))

    @staticmethod
    def _clean_ascii_name(name: str, limit: int = SLOT_NAME_MAX) -> str:
        ascii_only = "".join(ch for ch in str(name or "") if 32 <= ord(ch) <= 126)
        return " ".join(ascii_only.split())[:limit].strip()

    def read_slot_names(self) -> dict[int, str]:
        get_name, _set_name = self._name_cmds()
        writable = [s for s in self.info.slots if s.writable]
        if get_name is None or not writable:
            return {}
        out: dict[int, str] = {}
        if self._proto == "f66_3":
            first_id, last_id = writable[0].id, writable[-1].id
            valid_ids = {s.id for s in writable}
            self._drain()
            self.transport.write(0, self._encode(get_name, bytes([first_id & 0xFF, last_id & 0xFF])))
            for _ in range(max(MAX_PUMPS, len(writable) * 4)):
                r = self.transport.read(min(self._timeout_ms, 800))
                if r is None:
                    break
                parsed = self._decode(r[1])
                if parsed is None:
                    continue
                got_cmd, data = parsed
                if got_cmd != get_name or len(data) < 3:
                    continue
                sid = data[0]
                if sid not in valid_ids:
                    continue
                raw_txt = data[2:].replace(b"\x00", b"").decode("ascii", "ignore").strip()
                if raw_txt:
                    out[sid] = raw_txt
                if len(out) >= len(writable):
                    break
            return out

        for idx, s in enumerate(writable):
            try:
                data = self._request(get_name, bytes([idx & 0xFF]))
            except DeviceTimeout:
                break
            if len(data) < 2:
                continue
            raw_txt = data[1:].replace(b"\x00", b"").decode("ascii", "ignore").strip()
            if raw_txt:
                out[s.id] = raw_txt
        return out

    def write_slot_name(self, slot: int, name: str) -> str:
        _get_name, set_name = self._name_cmds()
        if set_name is None:
            raise DeviceUnsupported(f"{self.info.model} doesn't store slot names on the device.")
        slot_obj = self.info.slot(slot)
        if slot_obj is None or not slot_obj.writable:
            raise DeviceUnsupported(f"Slot {slot} isn't a writable user slot on {self.info.model}.")
        clean = self._clean_ascii_name(name, self.slot_name_limit() or SLOT_NAME_MAX)
        # FiiO firmware ignores empty/all-null names; write default slot label when clearing back to default.
        wire_text = clean or self._clean_ascii_name(slot_obj.name, SLOT_NAME_MAX) or "USER"
        raw = wire_text.encode("ascii")[:SLOT_NAME_MAX]
        if self._proto == "f66_3":
            payload = bytes([slot & 0xFF, slot & 0xFF]) + raw.ljust(SLOT_NAME_MAX, b"\x00")
        elif self._proto == "f66_2":
            # Hardware-verified on Retro Nano: null bytes don't overwrite trailing chars in the 8B buffer,
            # so pad with ASCII spaces (0x20) to cleanly clear prior characters.
            payload = bytes([self._slot_index(slot) & 0xFF]) + raw.ljust(SLOT_NAME_MAX, b" ")
        else:
            payload = bytes([self._slot_index(slot) & 0xFF]) + raw.ljust(SLOT_NAME_MAX, b"\x00")
        self._send_set(set_name, payload)
        return clean


DRIVER = FiioBtDriver


def make_driver(info: DeviceInfo, transport, **kw) -> Driver:
    return FiioBtDriver(info, transport, **kw)
