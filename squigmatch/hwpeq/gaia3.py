"""FiiO BTR17 over classic Bluetooth serial (SPP "GAIA"): Qualcomm GAIA v3, vendor 0x001D (no USB involved).

Measured on a real BTR17 on 2026-12-05 (docs/plans/fiio-bluetooth-peq.md section 10d). The transport carries one
complete frame per write() and per read():

    FF 03 <flags> <len> <vendor hi> <vendor lo> <cmd hi> <cmd lo> <payload..>   (+1 check byte when flags & 1)

total length = 8 + len (+1). The command is feature << 9 | type << 7 | pdu. A response has type 2 (cmd | 0x0100);
an error has type 3 (cmd | 0x0180) and a status byte as its payload.

Music processing (feature 5): get_eq_state 0x0A00, get_available_presets 0x0A01, get_eq_set 0x0A02 (0x3F is the
user set), set_eq_set 0x0A03 [id], get_user_set_number_of_bands 0x0A04, get_user_eq_set_configuration 0x0A05
[start, end] (0-based; replies start, end, then per band: freq u16 Hz x 3, Q u16 x 4096, type u8, gain s16 dB x 60),
set_user_eq_set_configuration 0x0A06 [start, end, gain s16 x n].

The stock command sets GAINS ONLY, so over Bluetooth the BTR17 is a ten-band graphic EQ (32 Hz ... 16 kHz,
Q 0.71, peaking). Full PEQ for it is available over USB. No audio has to be playing, and there is no pre-gain.
"""
from __future__ import annotations

import struct
import time

from ..devices import DeviceProfile
from .driver import Driver
from .model import (DeviceError, DeviceInfo, DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq,
                    Slot)

FAMILY = "gaia3"
VENDOR = 0x001D
VERSION = 3
VERSION_V4 = 4
VERSIONS = (VERSION, VERSION_V4)

FEATURE_MUSIC = 5
USER_SET = 0x3F


def cmd_id(feature: int, pdu: int, type_: int = 0) -> int:
    return (feature << 9) | (type_ << 7) | pdu


CMD_GET_EQ_STATE = cmd_id(FEATURE_MUSIC, 0)
CMD_GET_PRESETS = cmd_id(FEATURE_MUSIC, 1)
CMD_GET_EQ_SET = cmd_id(FEATURE_MUSIC, 2)
CMD_SET_EQ_SET = cmd_id(FEATURE_MUSIC, 3)
CMD_GET_BAND_COUNT = cmd_id(FEATURE_MUSIC, 4)
CMD_GET_CONFIG = cmd_id(FEATURE_MUSIC, 5)
CMD_SET_CONFIG = cmd_id(FEATURE_MUSIC, 6)

BANDS = 10
FIXED_BANDS = tuple((f, 0.71) for f in (32.0, 64.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0))
GAIN_SCALE, FREQ_SCALE, Q_SCALE = 60.0, 3.0, 4096.0
TYPE_PEAKING = 13
CODE_TYPES = {13: "PK", 10: "LSC", 11: "HSC", 7: "LPQ", 8: "HPQ", 9: "AP"}
SLOT_USER, SLOT_OFF = USER_SET, 0
FACTORY_PRESETS = frozenset({1, 2, 3, 8, 9})

READ_TIMEOUT_MS = 2000
MAX_PUMPS = 40
RETRIES = 1
FC_MATCH = 0.02       # a band's frequency may differ this much (relative) from the fixed one and still be that band

NOTE = ("Over Bluetooth the BTR17 only takes gains: ten fixed bands (32 Hz to 16 kHz), no pre-gain. "
        "Full PEQ for the BTR17 is available over USB.")


def make_profile(name: str = "FiiO BTR17") -> DeviceProfile:
    return DeviceProfile(name, max_bands=BANDS, gain_min=-12.0, gain_max=12.0, q_min=0.71, q_max=0.71, fc_min=32.0,
                         fc_max=16000.0, shelves=False, fc_step=1 / 3, gain_step=1 / 60, q_step=0.0, verified=True,
                         note=NOTE)


def make_info(key: str, product: str, address: str) -> DeviceInfo:
    return DeviceInfo(key=key, vid=0, pid=0, product=product, family=FAMILY, model="FiiO BTR17 (Bluetooth)",
                      profile=make_profile(), types=("PK",), slots=(Slot(SLOT_USER, "Custom", True),),
                      disabled_slot=SLOT_OFF, pregain_range=(0.0, 0.0), note=NOTE,
                      params={"bt": "spp", "address": address, "needs_audio": False, "gaia": 3,
                              "fixed_bands": [list(b) for b in FIXED_BANDS], "pregain_step": 0.1,
                              "can_disable": False})


# ---------------------------------------------------------------------------------------------- frames
def frame(cmd: int, payload: bytes = b"", vendor: int = VENDOR, version: int = VERSION) -> bytes:
    """One complete GAIA v3/v4 RFCOMM frame (no check byte)."""
    payload = bytes(payload)
    if len(payload) > 254:
        if version >= VERSION_V4 and len(payload) <= 65535:
            return (bytes([0xFF, version, 0x02, len(payload) >> 8, len(payload) & 0xFF,
                           vendor >> 8, vendor & 0xFF, cmd >> 8, cmd & 0xFF]) + payload)
        raise DeviceProtocolError("A GAIA frame can't carry more than 254 payload bytes.")
    return bytes([0xFF, version, 0, len(payload), vendor >> 8, vendor & 0xFF, cmd >> 8, cmd & 0xFF]) + payload


def frame_check(data: bytes) -> int:
    """GAIA check byte: XOR of every preceding byte in the frame."""
    c = 0
    for b in data:
        c ^= b
    return c


def parse_frame(data: bytes) -> tuple[int, int, bytes]:
    """(vendor, command, payload) of one complete GAIA v3/v4 frame. DeviceProtocolError if it isn't one."""
    data = bytes(data)
    if len(data) < 8 or data[0] != 0xFF or data[1] not in VERSIONS:
        raise DeviceProtocolError("The device sent something that isn't a GAIA frame.")
    ver, flags = data[1], data[2]
    has_len_ext = ver >= VERSION_V4 and bool(flags & 2)
    if has_len_ext:
        if len(data) < 9:
            raise DeviceProtocolError("The device sent a cut-off GAIA frame.")
        n = (data[3] << 8) | data[4]
        pdu_off = 5
    else:
        n = data[3]
        pdu_off = 4
    body_end = pdu_off + 4 + n
    if len(data) < body_end + (1 if flags & 1 else 0):
        raise DeviceProtocolError("The device sent a cut-off GAIA frame.")
    if (flags & 1) and data[body_end] != frame_check(data[:body_end]):
        raise DeviceProtocolError("The device sent a GAIA frame with a bad check byte.")
    return (data[pdu_off] << 8) | data[pdu_off + 1], (data[pdu_off + 2] << 8) | data[pdu_off + 3], data[pdu_off + 4:body_end]


def frame_length(header: bytes) -> int:
    """Total length of the frame whose first 4-5 bytes are `header`: 8 + len (+1 with check byte), or
    9 + len16 (+1 with check byte) for GAIA v4 with length-extension flag 0x02."""
    if len(header) >= 5 and header[1] >= VERSION_V4 and (header[2] & 2):
        return 9 + ((header[3] << 8) | header[4]) + (1 if header[2] & 1 else 0)
    return 8 + header[3] + (1 if header[2] & 1 else 0)


def decode_bands(payload: bytes) -> list[HwBand]:
    """The bands of a get_user_eq_set_configuration reply payload: start, end, then 7 bytes per band."""
    if len(payload) < 2:
        raise DeviceProtocolError("The BTR17's band list is empty.")
    start, end = payload[0], payload[1]
    n = end - start + 1
    if n < 1 or len(payload) < 2 + 7 * n:
        raise DeviceProtocolError("The BTR17's band list is shorter than it says.")
    bands = []
    for i in range(n):
        fc, q, t, g = struct.unpack(">HHBh", payload[2 + 7 * i:9 + 7 * i])
        if t in CODE_TYPES:
            bands.append(HwBand(CODE_TYPES[t], fc / FREQ_SCALE, g / GAIN_SCALE, q / Q_SCALE))
        else:
            bands.append(HwBand("PK", fc / FREQ_SCALE, g / GAIN_SCALE, q / Q_SCALE, enabled=False))
    return bands


def gains_payload(gains_db, start: int = 0) -> bytes:
    """The payload of set_user_eq_set_configuration: start, end, then one s16 gain (dB x 60) per band."""
    raws = [max(-32768, min(32767, int(round(g * GAIN_SCALE)))) for g in gains_db]
    return bytes([start, start + len(raws) - 1]) + b"".join(struct.pack(">h", r) for r in raws)


# ---------------------------------------------------------------------------------------------- driver
class GaiaV3Driver(Driver):
    def __init__(self, info: DeviceInfo, transport, sleep=time.sleep, timeout_ms: int = READ_TIMEOUT_MS):
        super().__init__(info, transport)
        self._sleep = sleep
        self._timeout_ms = timeout_ms

    def _drain(self) -> None:
        for _ in range(MAX_PUMPS):
            if self.transport.read(0) is None:
                break

    def _request(self, cmd: int, payload: bytes = b"") -> bytes:
        """Send a command and return its response payload. Frames for other commands (notifications) are skipped;
        an error frame raises."""
        want_ok, want_err = cmd | 0x0100, cmd | 0x0180
        self._drain()
        for _attempt in range(RETRIES + 1):
            self.transport.write(0, frame(cmd, payload))
            for _ in range(MAX_PUMPS):
                r = self.transport.read(self._timeout_ms)
                if r is None:
                    break
                try:
                    vendor, got, data = parse_frame(r[1])
                except DeviceProtocolError:
                    continue
                if vendor != VENDOR:
                    continue
                if got == want_ok:
                    return data
                if got == want_err:
                    status = data[0] if data else -1
                    raise DeviceProtocolError(f"The {self.info.model} refused command {cmd:04X} (status {status}).")
        raise DeviceTimeout(f"The {self.info.model} didn't answer (command {cmd:04X}). Is it still on and in range?")

    # -- reading
    def read_slot(self) -> int | None:
        data = self._request(CMD_GET_EQ_SET)
        if not data:
            raise DeviceProtocolError("The BTR17 sent an empty answer for its EQ set.")
        val = data[-1]
        if val == USER_SET:
            return SLOT_USER
        if val == SLOT_OFF:
            return SLOT_OFF
        return val

    def band_count(self) -> int:
        data = self._request(CMD_GET_BAND_COUNT)
        n = data[-1] if data else BANDS
        return n if 1 <= n <= 20 else BANDS

    def read_eq(self) -> HwEq:
        n = self.band_count()
        return HwEq(tuple(decode_bands(self._request(CMD_GET_CONFIG, bytes([0, n - 1])))), 0.0)

    # -- writing
    def _check(self, eq: HwEq, slot: int) -> list[float]:
        """The ten gains to send. Only the gains of the ten fixed bands can change over Bluetooth."""
        info, p = self.info, self.info.profile
        if slot != SLOT_USER:
            raise DeviceUnsupported(f"{info.model} has one slot (Custom); slot {slot} can't be written.")
        fixed = [tuple(b) for b in info.params.get("fixed_bands") or FIXED_BANDS]
        if len(eq.bands) > len(fixed):
            raise DeviceUnsupported(f"{len(eq.bands)} bands, but {info.model} has {len(fixed)} fixed bands.")
        if abs(eq.pregain) > 1e-9:
            raise DeviceUnsupported(f"{info.model} has no pre-gain over Bluetooth.")
        gains = [0.0] * len(fixed)
        for i, b in enumerate(eq.bands):
            fc, q = fixed[i]
            if b.type != "PK" or abs(b.fc - fc) > FC_MATCH * fc or abs(b.q - q) > 0.05:
                raise DeviceUnsupported(f"{info.model} over Bluetooth can only change the gain of its ten fixed "
                                        f"bands (band {i + 1} is {fc:g} Hz, Q {q:g}). Use the USB connection for "
                                        "a full parametric EQ.")
            lo, hi = ((-32767 / GAIN_SCALE, 32767 / GAIN_SCALE) if self.restoring else (p.gain_min, p.gain_max))
            if not lo - 1e-9 <= b.gain <= hi + 1e-9:
                raise DeviceUnsupported(f"Band {i + 1}'s gain {b.gain:g} is outside {info.model}'s "
                                        f"{p.gain_min:g}..{p.gain_max:g} dB.")
            gains[i] = b.gain if b.enabled else 0.0
        return gains

    def check_current(self, current: HwEq) -> None:
        self._check_not_parametric(current)

    def check_restorable(self, eq: HwEq) -> None:
        was, self.restoring = self.restoring, True
        try:
            self._check(eq, SLOT_USER)
        finally:
            self.restoring = was

    def _check_not_parametric(self, current: HwEq | None = None) -> None:
        """Protect USB-written parametric EQs: refuse to write gains-only if current bands have custom
        frequencies, Qs, or non-peaking filter types."""
        if current is None:
            try:
                current = self.read_eq()
            except (DeviceError, OSError) as e:     # nothing has been sent yet
                raise DeviceUnsupported(f"{e} Nothing was written.") from e
        fixed = [tuple(b) for b in self.info.params.get("fixed_bands") or FIXED_BANDS]
        for i, cur in enumerate(current.bands):
            if i >= len(fixed):
                raise DeviceUnsupported(
                    f"{self.info.model}'s Custom slot holds {len(current.bands)} bands (a parametric EQ). "
                    "Writing gains-only over Bluetooth would corrupt it; use USB or reset the slot first."
                )
            fc, q = fixed[i]
            if not cur.enabled or cur.type != "PK" or abs(cur.fc - fc) > FC_MATCH * fc or abs(cur.q - q) > 0.05:
                raise DeviceUnsupported(
                    f"{self.info.model}'s Custom slot currently holds a parametric EQ (band {i + 1} is {cur.type} "
                    f"{cur.fc:g} Hz, Q {cur.q:.2f}). Writing gains-only over Bluetooth would overwrite its gains "
                    "without matching its bands; use the USB connection or reset the slot in FiiO Control first."
                )

    def write_eq(self, eq: HwEq, slot: int) -> None:
        gains = self._check(eq, slot)
        self._check_not_parametric()
        self._request(CMD_SET_CONFIG, gains_payload(gains))
        self.select_slot(slot)

    def select_slot(self, slot: int) -> None:
        if slot != SLOT_USER:
            raise DeviceUnsupported(f"{self.info.model} has no slot {slot}.")
        data = self._request(CMD_GET_EQ_SET)
        if not data or data[-1] != USER_SET:      # read first: only change the set when it isn't already the user's
            self._request(CMD_SET_EQ_SET, bytes([USER_SET]))

    def put_back(self, slot: int) -> None:
        if slot in FACTORY_PRESETS:     # the set the device itself reported before the write switched away
            self._request(CMD_SET_EQ_SET, bytes([slot]))
        else:
            self.select_slot(slot)

    def set_enabled(self, on: bool) -> None:
        if not on:
            raise DeviceUnsupported(f"{self.info.model} can't switch its EQ off over Bluetooth. Pick a preset in "
                                    "FiiO Control instead.")
        self.select_slot(SLOT_USER)


DRIVER = GaiaV3Driver


def match(_candidate) -> DeviceInfo | None:
    """Registry hook: Bluetooth devices are found by name (bluetooth.identify_bluetooth), never from USB."""
    return None
