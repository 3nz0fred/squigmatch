"""FiiO USB HID PEQ (KA15, KA17, BTR13/17, Retro Nano, K-series, QX-series, JA11 ...).

Ported from devicePEQ by Jerome O'Flaherty (0BSD) and checked against fiio-k13-control (MIT); see
docs/device-protocols-research.md section 1. Nothing from FiiO's own web app is copied.

Wire format (payload after the HID report id, all numbers big-endian):

    SET  AA 0A 00 00 <cmd> <len> <data..> 00 EE
    GET  BB 0B 00 00 <cmd> <len> <data..> 00 EE
    reply  BB 0B 00 <seq> <cmd> <len> <data..> <crc> EE   command at [4], data from [6]

<seq> counts the requests the device has handled. <crc> is CRC-8/MAXIM (reflected poly 0x8C, init 0) over every
byte before it, confirmed on KA15 and SnowSky Melody captures (tests/test_hwpeq_fiio.py has them as golden vectors).
Replies are matched by command (and band index), never by order: devices answer GETs in any order. A GET that gets
no answer is sent once more (GETs change nothing on the device), then the read fails.

SnowSky Melody quirks (measured on hardware, 2026-12-04): GET 0x16 doesn't report the active slot, it repeats the
first data byte of the device's previous reply (10 after a count GET, n after band n, 0xFF after a pre-gain of
-9 dB); it is only true straight after a slot select. Pre-gain is stored in whole dB, the fraction dropped
(-9.5 -> -9), and a Q comes back about 0.3 % higher than written.
Only commands listed in the research doc are ever sent: 0x15 0x16 0x17 0x18 0x19 0x1A. 0x1B (reset), 0x1C
(reset all) and 0x21 (RESET_TO_FACTORY in FiiO's web app) are never sent.
"""
from __future__ import annotations

import math
import re
import time
from dataclasses import dataclass

from ..devices import DeviceProfile
from . import catalogue, devspec
from .discovery import UsbCandidate
from .driver import Driver
from .model import (DeviceInfo, DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq, Slot,
                    device_key)
from .registry import unsupported

# The slot SquigMatch last selected on each device (key -> slot id), for models whose slot query can't be trusted
# (Model.slot_echo). Process-wide because every operation opens a new transport and driver.
_last_selected: dict[str, int] = {}

FAMILY = "fiio"
FIIO_VIDS = (0x2972, 0x0A12)  # 0x0A12 is the CSR/Qualcomm id some FiiO Bluetooth parts use: matched by name only
FIIO_VID = 0x2972

CMD_BAND, CMD_SLOT, CMD_PREGAIN, CMD_COUNT = 0x15, 0x16, 0x17, 0x18
CMD_SAVE, CMD_FACTORY_RESET, CMD_SWITCH, CMD_NAME = 0x19, 0x21, 0x1A, 0x30

# USB models whose slots can be named (0x30) in FiiO's own apps
_USB_SLOT_NAME_TOKENS = (
    "KA15", "MELODY", "ROO", "KORA", "JIEZI", "TRUSTBLU", "TINY A", "TINY B", "MAGE",
    "K15", "BR15 R2R", "FG3", "JD1 GAMING", "JK13", "TS13", "KG13",
    "GAME ENGINE", "AIR AMP", "BT11", "AIR LINK", "QX11", "QX13",
)

SET_HEAD = bytes([0xAA, 0x0A, 0x00, 0x00])
GET_HEAD = bytes([0xBB, 0x0B, 0x00, 0x00])
REPLY_HEADER = 0xBB

# dsp/APO name <-> FiiO type byte. Codes 3-6 come from the K13 README; only models listed as supporting
# them get the types.
TYPE_CODES = {"PK": 0, "LSC": 1, "HSC": 2, "BP": 3, "LPQ": 4, "HPQ": 5, "AP": 6}
CODE_TYPES = {v: k for k, v in TYPE_CODES.items()}
TYPES_3 = ("PK", "LSC", "HSC")
TYPES_7 = tuple(TYPE_CODES)
TYPES_NO_BP = tuple(t for t in TYPES_7 if t != "BP")
TYPES_NO_HSC = tuple(t for t in TYPES_7 if t != "HSC")
TYPES_NO_AP = tuple(t for t in TYPES_7 if t != "AP")

WAIT_BANDS = 0.1   # devicePEQ pauses 100 ms around the band writes
WAIT_SAVE = 0.2    # fiio-k13-control pauses 200 ms after a save
WAIT_SLOT = 1.0    # after a slot change. A BTR17 sends the old slot's EQ for another 0.55 s (measured 2026-12-26), longer
                   # if it is asked meanwhile. FiiO's web app waits 1 s on the BTR15/19/25, else for a report, up to 2 s
WAIT_SLOT_QUICK = 0.1   # models seen on real devices to give each slot's own EQ this soon
READ_TIMEOUT_MS = 1000
MAX_PUMPS = 300    # reports read while waiting for one reply, so a chatty device can't hold us forever
GET_RETRIES = 1    # extra sends of an unanswered GET
END_BYTE = 0xEE


# ---------------------------------------------------------------------------------------------- packets
def _clamp_int(v: float, lo: int, hi: int) -> int:
    return max(lo, min(hi, int(round(v))))


def set_packet(cmd: int, data: bytes = b"") -> bytes:
    return SET_HEAD + bytes([cmd, len(data)]) + bytes(data) + b"\x00\xEE"


def get_packet(cmd: int, data: bytes = b"") -> bytes:
    return GET_HEAD + bytes([cmd, len(data)]) + bytes(data) + b"\x00\xEE"


def encode_gain(db: float) -> bytes:
    """Signed 16-bit, dB x 10: -2.5 dB -> FF E7."""
    return _clamp_int(db * 10, -32768, 32767).to_bytes(2, "big", signed=True)


def decode_gain(b: bytes) -> float:
    return int.from_bytes(b[:2], "big", signed=True) / 10


def encode_freq(hz: float) -> bytes:
    return _clamp_int(hz, 0, 65535).to_bytes(2, "big")


def encode_q(q: float) -> bytes:
    """Unsigned 16-bit, Q x 100: 0.71 -> 00 47."""
    return _clamp_int(q * 100, 0, 65535).to_bytes(2, "big")


def band_data(idx: int, band: HwBand) -> bytes:
    """The 8 data bytes of a 0x15 SET. A disabled band is sent as 0 dB: the old gain would stay active otherwise."""
    gain = band.gain if band.enabled else 0.0
    return bytes([idx]) + encode_gain(gain) + encode_freq(band.fc) + encode_q(band.q) + bytes([TYPE_CODES[band.type]])


GRAPHIC_FREQS = (31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)


def flat_band(idx: int) -> HwBand:
    """A 0 dB peak used to fill a fixed-count device's unused bands (spread like a 10-band graphic EQ)."""
    return HwBand("PK", GRAPHIC_FREQS[idx % len(GRAPHIC_FREQS)], 0.0, 1.0)


def band_packet(idx: int, band: HwBand) -> bytes:
    return set_packet(CMD_BAND, band_data(idx, band))


def parse_reply(payload: bytes) -> tuple[int, bytes]:
    """(command, data) of a reply. Raises DeviceProtocolError for something too short to be one."""
    if len(payload) < 6:
        raise DeviceProtocolError(f"The device sent a {len(payload)}-byte reply, too short to be a FiiO reply.")
    length = payload[5]
    if len(payload) < 6 + length:
        raise DeviceProtocolError(f"The device sent a {len(payload)}-byte reply, expected at least {6 + length} bytes.")
    return payload[4], bytes(payload[6:6 + length])


def crc8_maxim(data: bytes) -> int:
    """CRC-8/MAXIM (Dallas 1-Wire): reflected poly 0x8C, init 0, no final xor."""
    crc = 0
    for byte in data:
        crc ^= byte
        for _ in range(8):
            crc = (crc >> 1) ^ 0x8C if crc & 1 else crc >> 1
    return crc


def reply_check(payload: bytes) -> bool | None:
    """Does a reply's check byte match? None when the frame doesn't have the <len> <data> <crc> EE layout, so
    there is nothing to check (a model with another framing is never rejected for it)."""
    if len(payload) < 6:
        return None
    end = 6 + payload[5]   # index of the check byte
    if len(payload) < end + 2 or payload[end + 1] != END_BYTE:
        return None
    return crc8_maxim(payload[:end]) == payload[end]


def decode_band(data: bytes) -> tuple[int, HwBand]:
    """(index, band) from a 0x15 reply's data. A Q of 0 means 1."""
    if len(data) < 8:
        raise DeviceProtocolError(f"A band reply had {len(data)} data bytes, expected 8.")
    code = data[7]
    if code not in CODE_TYPES:
        raise DeviceProtocolError(f"The device reported an unknown filter type code {code}.")
    q = int.from_bytes(data[5:7], "big") / 100
    return data[0], HwBand(CODE_TYPES[code], float(int.from_bytes(data[3:5], "big")), decode_gain(data[1:3]),
                           q if q > 0 else 1.0)


# ---------------------------------------------------------------------------------------------- models
FACTORY_NAMES = ("Jazz", "Pop", "Rock", "Dance", "R&B", "Classic", "Hip-hop")


def _users(ids, first=1):
    return tuple((i, f"USER{n}") for n, i in enumerate(ids, first))


USERS_A = _users((7, 8, 9))                  # KA15, BTR13, BT11 ...
USERS_B = _users(range(160, 170))            # QX13, Retro Nano, Melody, BTR17, K13, Oak Nano
USERS_JA11 = _users((3,))                    # JA11: one user slot, id 3 ("EQ off" is 4)
USERS_K = _users(range(7, 17))               # a slot set the published device lists may name
FACTORY = tuple(enumerate(FACTORY_NAMES))
FACTORY_KA17 = ((0, "Jazz"), (1, "Pop"), (2, "Rock"), (3, "Dance"), (5, "R&B"), (6, "Classic"), (7, "Hip-hop"))


@dataclass(frozen=True)
class Model:
    name: str
    pids: tuple = ()          # exact USB PIDs (VID 0x2972)
    tokens: tuple = ()        # product-name words, upper case, matched as whole words
    report_id: int = 7
    bands: int = 10
    gain: tuple = (-12.0, 12.0)
    types: tuple = TYPES_3
    users: tuple = USERS_A
    factory: tuple = FACTORY
    off: int | None = None    # selecting this slot turns the EQ off
    save_cmd: int = CMD_SAVE
    switch_cmd: int | None = None  # explicit on/off command (K13 only)
    verified: bool = False    # real capture exists in devicePEQ
    note: str = ""
    blocked: str = ""         # non-empty: listed but not written to, with this reason
    q: tuple = (0.25, 8.0)    # FiiO's web app sends nothing outside this
    pregain_step: float = 0.1  # dB the device stores pre-gain in; it drops the rest, so writes round down to it
    preamp: tuple | None = None   # pre-gain range when it isn't the gain range (JA11: -24..0)
    preamp_offset: float = 0.0    # dB the device's pre-gain register holds on top of the pre-gain (JA11: 12)
    pregain: bool = True      # False: the device never answers the pre-gain GET (Retro Nano), so it is neither read nor written
    slot_echo: bool = False   # GET 0x16 echoes the previous reply instead of the active slot (see module doc)
    post_save_wait_s: float = WAIT_SAVE  # pause after save_cmd (JA11 drops off USB for ~2 s after save)
    spec: object = None       # schema 2: the devspec.Spec (limits, filter types, quirks)
    alt_users: tuple[tuple[int, str], ...] = ()  # alternate firmware user slot bank (e.g. KA15 USERS_B 160..162)
    alt_off: int | None = None                   # alternate firmware EQ-off slot id (e.g. KA15 newer fw: 240)
    write_pacing_s: float = 0.1  # pause between HID writes: 100 ms in FiiO's web app, longer for some models
    slot_wait_s: float = WAIT_SLOT               # quiet pause after a slot change


_UNCONFIRMED = "Slot ids on this model haven't been confirmed on hardware yet. Every write is read back and checked."
_OTHER_PROTOCOL = "This model uses another protocol than the other FiiO DACs, so SquigMatch can't change its EQ yet."

# Order matters for name matching: first hit wins, so specific words come before generic ones.
MODELS = (
    Model("FiiO KA15", pids=(0x0104,), tokens=("KA15",), types=TYPES_7, off=10, verified=True, pregain_step=1.0,
          alt_users=USERS_B[:3], alt_off=240, slot_wait_s=WAIT_SLOT_QUICK),
    Model("FiiO KA17", pids=(0x0093,), tokens=("KA17",), report_id=1, types=TYPES_7, users=_users((4, 8, 9)),
          factory=FACTORY_KA17, off=10, verified=True, write_pacing_s=0.2,
          note="KA17's slot map is unusual (USER1 = 4, EQ off = 10)."),
    Model("FiiO QX13", pids=(0x0128,), tokens=("QX13",), gain=(-24.0, 12.0), types=TYPES_7, users=USERS_B, off=240, verified=True),
    Model("SnowSky Melody", pids=(0x0126,), tokens=("MELODY",), users=USERS_B, off=240, verified=True,
          pregain_step=1.0, slot_echo=True, slot_wait_s=WAIT_SLOT_QUICK),
    # JA11: USER1 is slot 3 and "EQ off" is slot 4 (register reads from the Contour protocol notes). Its pre-gain
    # register holds the pre-gain plus 12 dB, in 0.1 dB steps.
    Model("JadeAudio JA11", pids=(0x0102,), tokens=("JA11",), report_id=2, bands=5, users=USERS_JA11, factory=(),
          off=4, preamp=(-24.0, 0.0), preamp_offset=12.0, post_save_wait_s=2.2,
          note="JA11's slots come from the vendor protocol notes, not from a capture here. Every write is read "
               "back and checked."),
    # JIEZI: report 7, USER1-3 are slots 160-162, EQ off is 240; whole-dB pre-gain written as is.
    Model("JadeAudio JIEZI", pids=(0x0151,), tokens=("JIEZI",), types=TYPES_7, users=USERS_B[:3], off=240,
          preamp=(-12.0, 12.0), pregain_step=1.0, note=_UNCONFIRMED),
    Model("FiiO Oak Nano", pids=(0x4016,), tokens=("OAK NANO",), gain=(-24.0, 12.0), users=USERS_B[:1], bands=8, verified=True),
    Model("FiiO Retro Nano", pids=(0x4007,), tokens=("RETRO NANO",), types=TYPES_7, users=USERS_B, off=11, verified=True,
          pregain=False, slot_wait_s=WAIT_SLOT_QUICK,
          note="Works over USB when the Retro Nano is in a USB mode: bands read and write and read back exactly. "
               "It has no pre-gain over USB. Its 'EQ off' slot (11) isn't confirmed."),
    Model("FiiO BTR17", pids=(0x0088,), tokens=("BTR17",), gain=(-24.0, 12.0), types=TYPES_7, users=USERS_B, off=240,
          verified=True),
    Model("FiiO BTR19", tokens=("BTR19",), gain=(-24.0, 12.0), types=TYPES_7, users=USERS_B,
          note=_UNCONFIRMED),
    Model("FiiO BTR25", tokens=("BTR25",), gain=(-24.0, 12.0), types=TYPES_7, users=USERS_B, off=240,
          note=_UNCONFIRMED),
    Model("FiiO BTR13", tokens=("BTR13",), types=TYPES_7, off=11, note=_UNCONFIRMED),
    Model("FiiO BTR15", tokens=("BTR15",), types=TYPES_3, users=USERS_A, off=11, note=_UNCONFIRMED),
    # FiiO's web app talks to these over a USB serial port; the K17s and K19 in frames and band tables of their own.
    Model("FiiO K19", tokens=("K19",), blocked=_OTHER_PROTOCOL),
    Model("FiiO K17 R2R", tokens=("K17 R2R",), blocked=_OTHER_PROTOCOL),
    Model("FiiO K17", tokens=("K17",), blocked=_OTHER_PROTOCOL),
    Model("FiiO K15", tokens=("K15",), blocked=_OTHER_PROTOCOL),
    Model("FiiO K13 R2R", tokens=("K13 R2R", "K13"), gain=(-24.0, 12.0), types=TYPES_7, users=USERS_B, off=240,
          switch_cmd=CMD_SWITCH, write_pacing_s=0.2, note=_UNCONFIRMED),
    Model("FiiO BR15 R2R", tokens=("BR15 R2R",), gain=(-24.0, 12.0), types=TYPES_NO_BP, users=USERS_B, off=240,
          write_pacing_s=0.2, note=_UNCONFIRMED),
    Model("FiiO QX11", pids=(0x0130, 0x4014), tokens=("QX11",), gain=(-24.0, 12.0), types=TYPES_7, users=USERS_B,
          note=_UNCONFIRMED),
    Model("FiiO BT11", pids=(0x4032,), tokens=("BT11",), gain=(-12.0, 12.0), types=TYPES_NO_BP, users=USERS_B[:3],
          write_pacing_s=0.3, note=_UNCONFIRMED),
    Model("FiiO Air Link", pids=(0x4033,), tokens=("AIR LINK",), gain=(-12.0, 12.0), types=TYPES_NO_BP, users=USERS_B[:3],
          write_pacing_s=0.3, note=_UNCONFIRMED),
    Model("SnowSky Kora", tokens=("KORA",), gain=(-12.0, 12.0), types=TYPES_3, users=USERS_B[:3], off=240, note=_UNCONFIRMED),
    Model("SnowSky Mage", tokens=("MAGE",), gain=(-24.0, 12.0), types=TYPES_NO_HSC, users=USERS_B[:3], off=240, note=_UNCONFIRMED),
    Model("SnowSky Tiny B", tokens=("TINY B",), gain=(-12.0, 12.0), types=TYPES_7, users=USERS_B[:3], off=240, note=_UNCONFIRMED),
    Model("JadeAudio ROO", tokens=("ROO",), gain=(-12.0, 12.0), types=TYPES_3, users=USERS_B[:3], off=240, note=_UNCONFIRMED),
    Model("JadeAudio Trustblu", tokens=("TRUSTBLU",), gain=(-12.0, 12.0), types=TYPES_7, users=USERS_B, note=_UNCONFIRMED),
    Model("FiiO LS-TC2", tokens=("LS-TC2", "FIIO DSP AUDIO"), gain=(-12.0, 12.0), types=TYPES_3, users=USERS_B[:1], bands=8, note=_UNCONFIRMED),
    Model("FiiO FG3", tokens=("FG3",), gain=(-12.0, 12.0), types=TYPES_NO_AP, users=USERS_B[:3], factory=(), note=_UNCONFIRMED),
    Model("FiiO AIR AMP", tokens=("AIR AMP",), gain=(-24.0, 12.0), types=TYPES_7, users=USERS_B, off=240,
          write_pacing_s=0.2, note=_UNCONFIRMED),
    Model("FiiO FP3", tokens=("FP3",), gain=(-24.0, 12.0), types=TYPES_3, users=USERS_B[:1], bands=8, note=_UNCONFIRMED),
    Model("FiiO FX17", tokens=("FX17",), gain=(-24.0, 12.0), types=TYPES_7, users=USERS_B[:1], bands=8, note=_UNCONFIRMED),
    Model("FiiO FX25", tokens=("FX25",), gain=(-12.0, 12.0), types=TYPES_3, users=USERS_B[:1], bands=8, note=_UNCONFIRMED),
    Model("FiiO GAME ENGINE MINI", tokens=("GAME ENGINE MINI",), gain=(-24.0, 12.0), types=TYPES_NO_AP, users=USERS_B[:3],
          factory=(), note=_UNCONFIRMED),
    Model("FiiO GAME ENGINE", tokens=("GAME ENGINE",), gain=(-24.0, 12.0), types=TYPES_NO_AP, users=USERS_B[:3],
          factory=(), note=_UNCONFIRMED),
    Model("FiiO JD1 GAMING", tokens=("JD1 GAMING",), gain=(-12.0, 12.0), types=TYPES_NO_AP, users=USERS_B[:3],
          factory=(), note=_UNCONFIRMED),
    Model("FiiO JK13", tokens=("JK13",), gain=(-24.0, 12.0), types=TYPES_7, users=USERS_B, off=240, note=_UNCONFIRMED),
    Model("FiiO KG13", tokens=("KG13",), blocked=_OTHER_PROTOCOL),     # reads and writes whole presets (0x60-0x62)
    Model("FiiO TS13", tokens=("TS13",), gain=(-24.0, 12.0), types=TYPES_7, users=USERS_B, off=240, note=_UNCONFIRMED),
    Model("FiiO Q7", tokens=("Q7",), off=11, note=_UNCONFIRMED),
)

# Bluetooth-only EQ: matched before the table so a "BTR5" never falls through to a guess.
BT_ONLY_TOKENS = ("BTR5", "BTR11")
BT_ONLY_NOTE = "EQ on this model is Bluetooth-only (FiiO Control app); no USB PEQ is known."
# FiiO's own app shows an EQ on these in one of their USB modes only, which has its own USB ids.
ONE_MODE_TOKENS, ONE_MODE_PIDS = ("BT11", "AIR LINK"), (0x4032, 0x4033)
ONE_MODE_NOTE = "This device has no EQ in the USB mode it is in now; FiiO's own app offers none here either."


def _has_word(upper_product: str, token: str) -> bool:
    return re.search(rf"(?<![A-Z0-9]){re.escape(token)}(?![A-Z0-9])", upper_product) is not None


def _find_model(c: UsbCandidate) -> Model | None:
    up = c.product.upper()
    # VID 0x0A12 is Qualcomm's shared vendor id (also used by Qudelix-5K on PID 0x4007): never claim Qudelix.
    if "QUDELIX" in up:
        return None
    if c.vid in FIIO_VIDS:
        for m in MODELS:
            if c.pid in m.pids:
                return m
    return next((m for m in MODELS if any(_has_word(up, t) for t in m.tokens)), None)


def _info(c: UsbCandidate, m: Model) -> DeviceInfo:
    profile = DeviceProfile(m.name, max_bands=m.bands, gain_min=m.gain[0], gain_max=m.gain[1], q_min=m.q[0], q_max=m.q[1],
                            fc_min=20.0, fc_max=20000.0, shelves=True, fc_step=1.0, gain_step=0.1, q_step=0.01,
                            verified=m.verified, note=m.note)
    slots = tuple(Slot(i, n, False) for i, n in m.factory) + tuple(Slot(i, n, True) for i, n in m.users)
    up_name = m.name.upper()
    name_limit = 5 if "AIR AMP" in up_name else (8 if any(t in up_name for t in _USB_SLOT_NAME_TOKENS) else 0)
    info = DeviceInfo(key=device_key(c.vid, c.pid, c.serial, c.product), vid=c.vid, pid=c.pid, product=c.product,
                      family=FAMILY, model=m.name, profile=profile, types=m.types, slots=slots,
                      disabled_slot=m.off, pregain_range=(m.preamp or m.gain) if m.pregain else (0.0, 0.0), note=m.note,
                      params={"report_id": m.report_id, "save_cmd": m.save_cmd, "switch_cmd": m.switch_cmd,
                              "pregain_step": m.pregain_step, "slot_echo": m.slot_echo,
                              "preamp_offset": m.preamp_offset, "post_save_wait_s": m.post_save_wait_s,
                              "hw_slot_name_limit": name_limit,
                              "hw_slot_name_charset": "word" if name_limit > 0 else "",
                              **({"alt_user_slots": tuple(Slot(i, n, True) for i, n in m.alt_users)}
                                 if m.alt_users else {}),
                              **({"alt_disabled_slot": m.alt_off} if m.alt_off is not None else {}),
                              **({"write_pacing_s": m.write_pacing_s} if m.write_pacing_s > 0 else {}),
                              "slot_wait_s": m.slot_wait_s,
                              **({"slot_memory": 2} if m.slot_wait_s > WAIT_SLOT_QUICK else {}),   # see service._load_slots
                              **({} if m.pregain else {"has_preamp": False, "preamp_writable": False,
                                                       "preamp_fixed": 0.0})})
    return devspec.apply(info, m.spec) if m.spec is not None else info


_USER_SETS = {"USERS_A": USERS_A, "USERS_B": USERS_B, "USERS_K": USERS_K, "USERS_JA11": USERS_JA11}
_FACTORY_SETS = {"FACTORY": FACTORY, "FACTORY_KA17": FACTORY_KA17}
_TYPE_SETS = {"TYPES_3": TYPES_3, "TYPES_7": TYPES_7}
# "v2" was 0x21, which is FiiO's factory reset. Device lists published before 9.1.4 still name it for the BTR17.
_SAVE_CMDS = {"v1": CMD_SAVE, "v2": CMD_SAVE}


def _slot_list(value, key: str, names: dict, default: tuple, most: int, least: int) -> tuple:
    """A named slot set, or an explicit [[id, name], ...] list."""
    if value is None:
        return default
    if isinstance(value, str):
        if value not in names:
            raise ValueError(f"'{key}' must be {' or '.join(names)} or a list of [id, name]")
        return names[value]
    if not isinstance(value, list) or not least <= len(value) <= most:
        raise ValueError(f"'{key}' must be a list of {least} to {most} [id, name] pairs")
    out = []
    for item in value:
        if (not isinstance(item, list) or len(item) != 2 or not catalogue._is_int(item[0]) or not 0 <= item[0] <= 255
                or not isinstance(item[1], str) or not 1 <= len(item[1]) <= 20 or not item[1].isprintable()):
            raise ValueError(f"'{key}' entries must be [id 0-255, name up to 20 characters]")
        out.append((item[0], item[1]))
    return tuple(out)


def _post_save_wait(entry: dict) -> float:
    wait = entry.get("post_save_wait_s", WAIT_SAVE)
    if not catalogue._is_num(wait) or not 0.0 <= wait <= 10.0:
        raise ValueError("'post_save_wait_s' must be a number from 0 to 10")
    return float(wait)


def from_catalogue(entry: dict) -> Model:
    """A catalogue entry as a Model. ValueError with the reason when it isn't valid."""
    c = catalogue.common(entry)
    users = _slot_list(entry.get("users"), "users", _USER_SETS, USERS_A, 16, 1)
    factory = _slot_list(entry.get("factory"), "factory", _FACTORY_SETS, FACTORY, 16, 0)
    ids = [i for i, _n in users + factory]
    if len(set(ids)) != len(ids):
        raise ValueError("slot ids must be different")
    off = entry.get("off")
    if off is not None:
        off = catalogue.get_int(entry, "off", 0, 255)
    save = catalogue.get_choice(entry, "save", tuple(_SAVE_CMDS), "v1")
    switch = CMD_SWITCH if catalogue.get_bool(entry, "switch", False) else None
    note = c["note"] or ("" if c["verified"] else _UNCONFIRMED)
    step = entry.get("pregain_step", 0.1)
    if not catalogue._is_num(step) or step not in (0.1, 0.5, 1.0):
        raise ValueError("'pregain_step' must be 0.1, 0.5 or 1.0")
    preamp = (catalogue.get_range(entry, "preamp", -30.0, 30.0, None, allow_equal=True)
              if entry.get("preamp") is not None else None)
    offset = entry.get("preamp_offset", 0.0)
    if not catalogue._is_num(offset) or not -30.0 <= offset <= 30.0:
        raise ValueError("'preamp_offset' must be a number from -30 to 30")
    builtin = next((m for m in MODELS if c["pid"] in m.pids), None)
    alt_users = (_slot_list(entry.get("alt_users"), "alt_users", _USER_SETS, (), 16, 1)
                 if entry.get("alt_users") is not None
                 else (builtin.alt_users if builtin is not None else ()))
    alt_off = (catalogue.get_int(entry, "alt_off", 0, 255) if entry.get("alt_off") is not None
               else (builtin.alt_off if builtin is not None and entry.get("alt_users") is None else None))
    post_wait = (_post_save_wait(entry) if "post_save_wait_s" in entry
                 else (builtin.post_save_wait_s if builtin is not None else WAIT_SAVE))
    return Model(c["name"], pids=(c["pid"],), tokens=c["tokens"],
                 report_id=catalogue.get_int(entry, "report_id", 0, 255, 7),
                 bands=catalogue.get_int(entry, "bands", 1, 31, 10),
                 gain=catalogue.get_range(entry, "gain", -24.0, 24.0, (-12.0, 12.0)),
                 types=_TYPE_SETS[catalogue.get_choice(entry, "types", tuple(_TYPE_SETS), "TYPES_3")],
                 users=users, factory=factory, off=off, save_cmd=_SAVE_CMDS[save], switch_cmd=switch,
                 verified=c["verified"], note=note, pregain_step=step, preamp=preamp, preamp_offset=float(offset),
                 pregain=catalogue.get_bool(entry, "pregain", True),
                 slot_echo=catalogue.get_bool(entry, "slot_echo", False),
                 post_save_wait_s=post_wait, alt_users=alt_users, alt_off=alt_off,
                 write_pacing_s=builtin.write_pacing_s if builtin is not None else Model.write_pacing_s,
                 slot_wait_s=builtin.slot_wait_s if builtin is not None else WAIT_SLOT)


def from_spec(spec, entry: dict) -> Model:
    """A schema-2 entry as a Model: the fields only this family needs (report id, slots ...) come from the entry,
    the limits and filter types from `spec`. ValueError with the reason when it isn't valid."""
    devspec.require_types(spec, TYPE_CODES)
    users = _slot_list(entry.get("users"), "users", _USER_SETS, USERS_A, 16, 1)
    if spec.slots > len(users):
        raise ValueError(f"'slots' is {spec.slots} but 'users' lists {len(users)}")
    users = users[:spec.slots]
    builtin = next((m for m in MODELS if spec.pid in m.pids), None)
    alt_users = ()
    alt_off = None
    if entry.get("alt_users") is not None:
        alt_users = _slot_list(entry.get("alt_users"), "alt_users", _USER_SETS, (), 16, 1)
        if spec.slots > len(alt_users):
            raise ValueError(f"'slots' is {spec.slots} but 'alt_users' lists {len(alt_users)}")
        alt_users = alt_users[:spec.slots]
    elif builtin is not None and builtin.alt_users and len(builtin.alt_users) >= spec.slots:
        alt_users = builtin.alt_users[:spec.slots]
        alt_off = builtin.alt_off
    if entry.get("alt_off") is not None:
        alt_off = catalogue.get_int(entry, "alt_off", 0, 255)
    factory = _slot_list(entry.get("factory"), "factory", _FACTORY_SETS, FACTORY, 16, 0)
    ids = [i for i, _n in users + factory]
    if len(set(ids)) != len(ids):
        raise ValueError("slot ids must be different")
    off = entry.get("off")
    if off is not None:
        off = catalogue.get_int(entry, "off", 0, 255)
    if alt_users:
        alt_ids = [i for i, _n in alt_users]
        if len(set(alt_ids)) != len(alt_ids):
            raise ValueError("alt_users slot ids must be different")
        factory_ids = {i for i, _n in factory}
        if any(i in factory_ids or (off is not None and i == off) for i in alt_ids):
            raise ValueError("alt_users slot ids must not collide with factory or off slots")
        if alt_off is not None and (alt_off in alt_ids or alt_off in factory_ids):
            raise ValueError("'alt_off' must not collide with alt_users or factory slots")
    save = catalogue.get_choice(entry, "save", tuple(_SAVE_CMDS), "v1")
    switch = CMD_SWITCH if catalogue.get_bool(entry, "switch", False) else None
    note = spec.note or ("" if spec.verified else _UNCONFIRMED)
    post_wait = (_post_save_wait(entry) if "post_save_wait_s" in entry
                 else (builtin.post_save_wait_s if builtin is not None else WAIT_SAVE))
    write_pace = (0.0 if (getattr(spec, "quirks", None) or {}).get("write_pacing_ms") is not None
                  else (builtin.write_pacing_s if builtin is not None else Model.write_pacing_s))
    return Model(spec.name, pids=(spec.pid,), tokens=spec.tokens,
                 report_id=catalogue.get_int(entry, "report_id", 0, 255, 7), bands=spec.bands, gain=spec.gain,
                 types=tuple(spec.filters), users=users, factory=factory, off=off, save_cmd=_SAVE_CMDS[save],
                 switch_cmd=switch, verified=spec.verified, note=note, pregain_step=spec.preamp_step,
                 slot_echo=catalogue.get_bool(entry, "slot_echo", False),
                 post_save_wait_s=post_wait, spec=spec, alt_users=alt_users, alt_off=alt_off,
                 write_pacing_s=write_pace, slot_wait_s=builtin.slot_wait_s if builtin is not None else WAIT_SLOT)


def match(c: UsbCandidate) -> DeviceInfo | None:
    """Registry hook: a FiiO device, an unsupported FiiO model, or None when it isn't FiiO's."""
    if c.vid in FIIO_VIDS and c.pid not in ONE_MODE_PIDS and any(_has_word(c.product.upper(), t) for t in ONE_MODE_TOKENS):
        return unsupported(c, c.product, ONE_MODE_NOTE, audio=True)
    cat = catalogue.match(FAMILY, c)
    if cat is not None:
        return _info(c, cat)
    if c.vid not in FIIO_VIDS:
        return None
    up = c.product.upper()
    if any(_has_word(up, t) for t in BT_ONLY_TOKENS):
        return unsupported(c, c.product, BT_ONLY_NOTE, audio=True)
    m = _find_model(c)
    if m is not None and m.blocked:
        return unsupported(c, m.name, m.blocked, audio=True)
    return _info(c, m) if m else None


# ---------------------------------------------------------------------------------------------- driver
class FiioDriver(Driver):
    def __init__(self, info: DeviceInfo, transport, sleep=time.sleep, timeout_ms: int = READ_TIMEOUT_MS,
                 resume_slot: int | None = None):
        super().__init__(info, transport)
        self._sleep = sleep            # injectable, so tests don't wait
        self._timeout_ms = timeout_ms
        self._rid = info.params.get("report_id", 7)
        self._got: dict = {}           # replies seen so far: cmd -> data, or (0x15, idx) -> data
        self._resume_slot: int | None = resume_slot
        # Set once a reply's check byte has matched (and is non-zero, without having seen an unchecked reply): from then
        # on a reply whose check fails is dropped as damaged. Until then nothing is rejected, so a model without CRC
        # (whose 0x00 trailer hits crc8_maxim == 0 in 1/256 packets) cannot latch CRC checking on for the session.
        self._checked = False
        self._unchecked = False
        self._slot_echo = bool(info.params.get("slot_echo"))
        self._slot_fresh = False       # the last command was a slot select, so a slot_echo device's answer is true

    # -- plumbing
    def _set(self, cmd: int, data: bytes = b"") -> None:
        if cmd == CMD_FACTORY_RESET:
            raise DeviceUnsupported("Command 0x21 resets the device; SquigMatch never sends it.")
        self._slot_fresh = cmd == CMD_SLOT
        self.transport.write(self._rid, set_packet(cmd, data))

    def _get(self, cmd: int, data: bytes = b"") -> None:
        if cmd != CMD_SLOT:
            self._slot_fresh = False
        self.transport.write(self._rid, get_packet(cmd, data))

    def _drain(self) -> None:
        """Throw away input that arrived before this operation (late replies to an earlier one)."""
        for _ in range(MAX_PUMPS):
            if self.transport.read(0) is None:
                break
        self._got.clear()

    def _await(self, key, what: str, timeout_s: float | None = None) -> bytes:
        limit = (self._timeout_ms / 1000.0 if self._timeout_ms > 0 else 1.0) if timeout_s is None else float(timeout_s)
        deadline = time.monotonic() + max(limit, 0.0)
        for _ in range(MAX_PUMPS):
            if key in self._got:
                return self._got.pop(key)
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                break
            read_ms = min(self._timeout_ms, max(1, int(remaining * 1000))) if self._timeout_ms > 0 else 0
            r = self.transport.read(read_ms)
            if r is None:
                raise DeviceTimeout(f"{self.info.model} didn't answer ({what}). Is it still plugged in, and not in "
                                    "use by the FiiO app?")
            payload = r[1]
            if not payload or payload[0] != REPLY_HEADER:
                continue  # some other input report, not a FiiO reply
            ok = reply_check(payload)
            if ok and not self._unchecked and payload[6 + payload[5]] != 0:
                self._checked = True
            elif ok is False:
                if self._checked:
                    continue  # damaged: its GET is sent again if nothing better arrives
                self._unchecked = True
            cmd, data = parse_reply(payload)
            self._got[(cmd, data[0]) if cmd == CMD_BAND and data else cmd] = data
        raise DeviceTimeout(f"{self.info.model} kept sending unrelated data while waiting for {what}.")

    def _ask(self, *requests) -> list[bytes]:
        """Send GETs, given as (cmd, data, key, what), and return their replies in the same order. All are sent
        before any reply is awaited (devices may hold one answer back until the next request). The GETs still
        unanswered after a timeout are sent once more."""
        for cmd, data, _key, _what in requests:
            self._get(cmd, data)
        answers: dict = {}
        for attempt in range(GET_RETRIES + 1):
            try:
                for _cmd, _data, key, what in requests:
                    if key not in answers:
                        answers[key] = self._await(key, what)
                return [answers[key] for _cmd, _data, key, _what in requests]
            except DeviceTimeout:
                if attempt == GET_RETRIES:
                    raise
                for cmd, data, key, _what in requests:
                    if key not in answers and key not in self._got:
                        self._get(cmd, data)
        raise AssertionError("unreachable")

    @staticmethod
    def _need(data: bytes, n: int, what: str) -> bytes:
        if len(data) < n:
            raise DeviceProtocolError(f"The {what} reply was too short ({len(data)} of {n} bytes).")
        return data

    # -- reading
    def _raw_slot(self) -> int | None:
        if self._slot_echo and not self._slot_fresh:
            return _last_selected.get(self.info.key)
        self._drain()
        (slot,) = self._ask((CMD_SLOT, b"", CMD_SLOT, "active slot"))
        slot = self._need(slot, 1, "slot")[0]
        if self._slot_echo:
            _last_selected[self.info.key] = slot
        return slot

    def read_slot(self) -> int | None:
        """The active slot. On a slot_echo model only the answer straight after a select is true: otherwise this is
        the slot SquigMatch last selected on the device, or None when it hasn't selected one yet."""
        slot = self._raw_slot()
        switch = self.info.params.get("switch_cmd")
        if switch is not None and self.info.disabled_slot is not None:
            try:
                (sw,) = self._ask((switch, b"", switch, "EQ switch"))
                if self._need(sw, 1, "EQ switch")[0] == 0:
                    return self.info.disabled_slot
            except DeviceTimeout:
                pass
        return slot

    def read_eq(self) -> HwEq:
        self._drain()
        self._ask((CMD_SLOT, b"", CMD_SLOT, "active slot"))      # one question at a time: the BTR17 drops a second one
        (count,) = self._ask((CMD_COUNT, b"", CMD_COUNT, "band count"))
        count = self._need(count, 1, "band count")[0]
        if count > self.info.profile.max_bands:     # never a part of the EQ: it would be backed up as all of it
            raise DeviceProtocolError(f"The {self.info.model} says it has {count} bands; SquigMatch expected at most "
                                      f"{self.info.profile.max_bands}, so it leaves its EQ alone.")
        bands = []
        for idx in range(count):
            (data,) = self._ask((CMD_BAND, bytes([idx]), (CMD_BAND, idx), f"band {idx + 1}"))
            _idx, band = decode_band(data)
            if band.fc > 0 or band.gain != 0:  # the 'EQ off' slot reports 0 Hz / 0 dB placeholders (Melody)
                bands.append(devspec.decode_band(self.info, band))
        if not devspec.has_preamp(self.info):   # the device never answers this GET: don't wait for it
            return HwEq(tuple(bands), 0.0)
        (pregain,) = self._ask((CMD_PREGAIN, b"", CMD_PREGAIN, "pre-gain"))
        raw = decode_gain(self._need(pregain, 2, "pre-gain"))
        return HwEq(tuple(bands), round(raw - devspec.preamp_offset(self.info), 4))

    # -- writing
    def _check(self, eq: HwEq, slot: int) -> None:
        info = self.info
        s = info.slot(slot)
        if s is None or not s.writable:
            raise DeviceUnsupported(f"Slot {slot} isn't a user slot on {info.model}, so it can't be written.")
        if self.restoring:
            self.check_restorable(eq)
        else:
            devspec.check_limits(info, eq)

    def check_restorable(self, eq: HwEq) -> None:
        sent = devspec.has_preamp(self.info) and devspec.preamp_writable(self.info)
        offset = devspec.preamp_offset(self.info)
        devspec.check_wire(self.info, eq, TYPE_CODES, gain=(-3276.8, 3276.7), q=(0.0, 655.35), fc=(0.0, 65535.0),
                           pregain=(-3276.8 - offset, 3276.7 - offset) if sent else None)

    def _kept_count(self) -> int | None:
        """How many bands the device says it holds now, or None if it doesn't answer."""
        try:
            self._drain()
            (count,) = self._ask((CMD_COUNT, b"", CMD_COUNT, "band count"))
            return self._need(count, 1, "band count")[0]
        except (DeviceTimeout, DeviceProtocolError):
            return None

    def write_eq(self, eq: HwEq, slot: int) -> None:
        self._check(eq, slot)
        bands = list(eq.bands) or [HwBand("PK", 1000.0, 0.0, 1.0)]  # a device always keeps at least one band
        fill = devspec.pad_to(self.info)   # a device that always holds N bands gets N: the rest flat
        if fill:
            bands += [flat_band(i) for i in range(len(bands), fill)]
        enc = lambda b: devspec.encode_band(self.info, b)   # noqa: E731 - quirks: what goes on the wire
        packets = [band_packet(i, enc(b)) for i, b in enumerate(bands)]  # encode everything before sending anything
        step = float(self.info.params.get("pregain_step", 0.1))
        pregain = math.floor(eq.pregain / step + 1e-9) * step   # down: the device drops the rest, toward 0 dB
        pace = max(devspec.pacing_s(self.info), float(self.info.params.get("write_pacing_s", 0.0)))
        self._drain()
        if devspec.has_preamp(self.info) and devspec.preamp_writable(self.info):
            self._set(CMD_PREGAIN, encode_gain(pregain + devspec.preamp_offset(self.info)))
            if pace:
                self._sleep(pace)
        self._set(CMD_COUNT, bytes([len(bands)]))
        self._sleep(WAIT_BANDS)
        # Some models (the KA15) keep a fixed number of bands and ignore the count. Bands past the ones written
        # would keep their old boosts and cuts, so they are written flat: the EQ sounds exactly as asked.
        kept = self._kept_count()
        if kept is not None and len(bands) < kept <= self.info.profile.max_bands:
            packets += [band_packet(i, enc(flat_band(i))) for i in range(len(bands), kept)]
        self._slot_fresh = False
        for pkt in packets:
            self.transport.write(self._rid, pkt)
            if pace:
                self._sleep(pace)   # K13: faster writes read back fine but don't survive switching it off
        self._sleep(WAIT_BANDS)
        self._set(self.info.params.get("save_cmd", CMD_SAVE), bytes([slot]))
        self._sleep(float(self.info.params.get("post_save_wait_s", WAIT_SAVE)))
        self._drain()
        self.select_slot(slot)

    def select_slot(self, slot: int) -> None:
        known = self.info.slot(slot) is not None or slot == self.info.disabled_slot
        if not known:
            raise DeviceUnsupported(f"{self.info.model} has no slot {slot}.")
        switch = self.info.params.get("switch_cmd")
        if switch is not None and slot != self.info.disabled_slot:
            self._set(switch, bytes([1]))
        self._set(CMD_SLOT, bytes([slot]))
        if self._slot_echo:
            _last_selected[self.info.key] = slot
        if switch is not None and slot == self.info.disabled_slot:
            self._set(switch, bytes([0]))
        self._sleep(float(self.info.params.get("slot_wait_s", WAIT_SLOT)))

    def set_enabled(self, on: bool, resume_slot: int | None = None) -> None:
        off = self.info.disabled_slot
        switch = self.info.params.get("switch_cmd")
        if switch is not None:
            if not on:
                current = self._raw_slot()
                if current is not None and current != off:
                    self._resume_slot = current
                self._set(switch, bytes([0]))
                self._sleep(WAIT_BANDS)
                return
            raw_slot = self._raw_slot()
            if resume_slot is not None:
                target = resume_slot
            elif self._resume_slot is not None:
                target = self._resume_slot
            else:
                target = next((s.id for s in self.info.slots if s.writable), None)
            if off is not None and raw_slot == off:
                if target is None:
                    raise DeviceUnsupported(f"{self.info.model} has no slot to switch the EQ back on with.")
                self.select_slot(target)
                return
            if resume_slot is not None and raw_slot != resume_slot:
                self.select_slot(resume_slot)
                return
            self._set(switch, bytes([1]))
            self._sleep(WAIT_BANDS)
            return
        if off is None:
            raise DeviceUnsupported(f"{self.info.model}'s 'EQ off' slot isn't known, so EQ can't be switched off.")
        if not on:
            current = self.read_slot()
            if current != off:
                self._resume_slot = current
            self.select_slot(off)
            return
        if resume_slot is not None:
            target = resume_slot
        elif self._resume_slot is not None:
            target = self._resume_slot
        else:
            target = next((s.id for s in self.info.slots if s.writable), None)
        if target is None:
            raise DeviceUnsupported(f"{self.info.model} has no slot to switch the EQ back on with.")
        self.select_slot(target)

    def slot_name_limit(self) -> int:
        return int(self.info.params.get("hw_slot_name_limit", 0))

    def read_slot_names(self) -> dict[int, str]:
        if self.slot_name_limit() <= 0:
            return {}
        out: dict[int, str] = {}
        writable = [s for s in self.info.slots if s.writable]
        for s in writable:
            try:
                self._drain()
                (data,) = self._ask((CMD_NAME, bytes([s.id & 0xFF]), CMD_NAME, "slot name"))
            except (DeviceTimeout, DeviceProtocolError):
                break
            if len(data) < 2 or data[0] != (s.id & 0xFF):
                continue
            txt = data[1:].replace(b"\x00", b"").decode("utf-8", "ignore").strip()
            if txt:
                out[s.id] = txt
        return out

    def write_slot_name(self, slot: int, name: str) -> str:
        limit = self.slot_name_limit()
        if limit <= 0:
            raise DeviceUnsupported(f"{self.info.model} doesn't store slot names on the device.")
        slot_obj = self.info.slot(slot)
        if slot_obj is None or not slot_obj.writable:
            raise DeviceUnsupported(f"Slot {slot} isn't a writable user slot on {self.info.model}.")
        # FiiO Control Web strips non-word chars (`/\W/g`) and slices to model limit (5 for Air Amp, 8 otherwise)
        clean = re.sub(r"[^A-Za-z0-9_]", "", str(name or ""))[:limit]
        wire_text = clean or re.sub(r"[^A-Za-z0-9_]", "", slot_obj.name)[:limit] or "USER"
        self._set(CMD_NAME, bytes([slot & 0xFF]) + wire_text.encode("ascii"))
        self._sleep(WAIT_BANDS)
        return clean


DRIVER = FiioDriver
