"""FiiO Retro Nano over Bluetooth LE: Qualcomm/CSR GAIA v1, vendor 0x000A (no USB involved).

Everything here was measured on a real Retro Nano on 2026-12-05 (docs/plans/fiio-bluetooth-peq.md section 10).

The transport hands over exactly the GATT value of the command characteristic and returns one notification value
of the response characteristic per read():

    command  00 0A <cmd hi> <cmd lo> <params..>
    reply    00 0A <cmd hi | 0x80> <cmd lo> <status> <data..>

Status 0 ok, 1 not supported, 5 invalid parameter, 6 incorrect state. State 6 means the DSP isn't running: EQ reads
and writes only work while audio is playing to the device (the platform keeps a silent stream open for that).

One writable bank, "Custom" (the user EQ), 10 bands with ids 1..10 (band 0 is the master gain; band 11 and above
made the Retro Nano drop the link, so no id above 10 is ever sent). Parameter id = (band << 4) | field:

    field 0 filter type   13 peaking, 10 low shelf (2nd order), 11 high shelf (2nd order), 0 bypass
    field 1 frequency     u16, Hz x 3
    field 2 gain          s16, dB x 60
    field 3 Q             u16, Q x 4096
    band 0 field 1        the master gain (pre-gain): written in 1/60 dB but READ BACK in 1/256 dB (factory -10 dB)

The band values are lost when the Retro Nano powers off; the on/off flag of the user EQ is kept.
"""
from __future__ import annotations

import struct
import time

from ..devices import DeviceProfile
from .driver import Driver
from .model import (DeviceError, DeviceInfo, DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq,
                    Slot)

FAMILY = "gaia1"
VENDOR = 0x000A

CMD_SET_USER_EQ_PARAMETER = 0x021A
CMD_GET_USER_EQ_PARAMETER = 0x029A
CMD_SET_USER_EQ_CONTROL = 0x0220
CMD_GET_USER_EQ_CONTROL = 0x02A0
SET_COMMANDS = (CMD_SET_USER_EQ_PARAMETER, CMD_SET_USER_EQ_CONTROL)   # the two that change the device

ST_OK, ST_NOT_SUPPORTED, ST_INVALID_PARAMETER, ST_INCORRECT_STATE = 0, 1, 5, 6
STATUS_WORDS = {1: "not supported", 5: "an invalid parameter", 6: "incorrect state"}

BANDS = 10
SLOT_ON, SLOT_OFF = 1, 0        # the "Custom" bank; "off" is the EQ switch, not a slot
FIELD_TYPE, FIELD_FREQ, FIELD_GAIN, FIELD_Q = 0, 1, 2, 3
MASTER_FIELD = 1                # band 0, field 1: the master gain
RECALC = 1                      # apply the change live

TYPE_CODES = {"PK": 13, "LSC": 10, "HSC": 11}
CODE_TYPES = {13: "PK", 10: "LSC", 11: "HSC", 7: "LPQ", 8: "HPQ", 9: "AP"}
TYPE_BYPASS = 0

FREQ_SCALE, GAIN_SCALE, Q_SCALE = 3.0, 60.0, 4096.0
MASTER_READ_SCALE = 256.0        # the master gain is read in 1/256 dB
FACTORY_BANDS = (32.0, 64.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
PAD_Q = 0.71

READ_TIMEOUT_MS = 2000
MAX_PUMPS = 40          # notifications looked at while waiting for one reply
RETRIES = 1             # extra sends of a request nobody answered (every command here is safe to repeat)
DSP_WAKE_S = 6.0        # status 6 right after the silent stream starts: the DSP is still waking up, so keep asking
DSP_POLL_S = 0.5

DSP_OFF_TEXT = ("The Retro Nano only accepts EQ changes while audio is playing to it. Start playback (silence is "
                "fine) and try again.")
NOTE = "EQ resets when the Retro Nano turns off; SquigMatch can re-send it."


def make_profile(name: str = "FiiO Retro Nano") -> DeviceProfile:
    return DeviceProfile(name, max_bands=BANDS, gain_min=-12.0, gain_max=12.0, q_min=0.25, q_max=8.0, fc_min=20.0,
                         fc_max=20000.0, shelves=True, fc_step=1 / 3, gain_step=0.05, q_step=0.01, verified=True,
                         note=NOTE)


def make_info(key: str, product: str, address: str) -> DeviceInfo:
    return DeviceInfo(key=key, vid=0, pid=0, product=product, family=FAMILY, model="FiiO Retro Nano",
                      profile=make_profile(), types=("PK", "LSC", "HSC"), slots=(Slot(SLOT_ON, "Custom", True),),
                      disabled_slot=SLOT_OFF, pregain_range=(-30.0, 0.0), note=NOTE,
                      params={"bt": "ble", "address": address, "needs_audio": True, "gaia": 1,
                              # read-back rounds slightly down (+3 dB reads +2.97, 150 Hz reads 149.3)
                              "gain_tol": 0.05, "fc_rel_tol": 0.01, "pregain_step": 0.1})


# ---------------------------------------------------------------------------------------------- packets
def command(cmd: int, params: bytes = b"") -> bytes:
    """The GATT value of one command."""
    return bytes([VENDOR >> 8, VENDOR & 0xFF, cmd >> 8, cmd & 0xFF]) + bytes(params)


def param_id(band: int, field: int) -> int:
    return (band << 4) | field


def _check_band(band: int, field: int) -> None:
    """Band 0 is the master gain (field 1 only); the Retro Nano has bands 1..10 and nothing above."""
    if band == 0:
        if field != MASTER_FIELD:
            raise DeviceProtocolError("Only the master gain (field 1) of band 0 can be used.")
    elif not 1 <= band <= BANDS:
        raise DeviceProtocolError(f"The Retro Nano has bands 1 to {BANDS}, not {band}.")


def get_param_packet(band: int, field: int) -> bytes:
    _check_band(band, field)
    return command(CMD_GET_USER_EQ_PARAMETER, bytes([1, param_id(band, field)]))


def set_param_packet(band: int, field: int, raw: int) -> bytes:
    _check_band(band, field)
    return command(CMD_SET_USER_EQ_PARAMETER, bytes([1, param_id(band, field)]) + struct.pack(">H", raw & 0xFFFF)
                   + bytes([RECALC]))


def _clamp(v: float, lo: int, hi: int) -> int:
    return max(lo, min(hi, int(round(v))))


def encode_gain(db: float) -> int:
    return _clamp(db * GAIN_SCALE, -32768, 32767) & 0xFFFF


def decode_s16(raw: int) -> int:
    return raw - 0x10000 if raw >= 0x8000 else raw


def _is_pad(idx: int, b: HwBand) -> bool:
    return (b.enabled and b.type == "PK" and abs(b.fc - FACTORY_BANDS[idx]) <= 0.5
            and b.gain == 0.0 and abs(b.q - PAD_Q) <= 0.01)


# ---------------------------------------------------------------------------------------------- driver
class GaiaV1Driver(Driver):
    def __init__(self, info: DeviceInfo, transport, sleep=time.sleep, timeout_ms: int = READ_TIMEOUT_MS):
        super().__init__(info, transport)
        self._sleep = sleep
        self._timeout_ms = timeout_ms

    # -- plumbing
    def _drain(self) -> None:
        for _ in range(MAX_PUMPS):
            if self.transport.read(0) is None:
                break

    def _request(self, packet: bytes, accept=None) -> bytes:
        """Send `packet` and return the data of its reply (after the status byte). Replies are matched by command
        id (and by `accept(data)` where several can be in flight); anything else is a stray notification and is
        skipped. Raises for a non-zero status."""
        cmd = (packet[2] << 8) | packet[3]
        want = cmd | 0x8000
        self._drain()
        waited = 0.0
        attempt = 0
        unanswered = False      # a send that got no answer may still have been applied
        while attempt <= RETRIES:
            self.transport.write(0, packet)
            for _ in range(MAX_PUMPS):
                r = self.transport.read(self._timeout_ms)
                if r is None:
                    break
                v = bytes(r[1])
                if len(v) < 5 or v[0] != VENDOR >> 8 or v[1] != VENDOR & 0xFF or (v[2] << 8 | v[3]) != want:
                    continue
                status, data = v[4], v[5:]
                if status == ST_OK and accept is not None and not accept(data):
                    continue
                if status == ST_INCORRECT_STATE and waited < DSP_WAKE_S:
                    break               # the DSP is still starting on the silent stream: wait and ask again
                if status != ST_OK:
                    self._clean_refusal = not unanswered
                    self._raise_status(cmd, status)
                return data
            else:
                attempt += 1
                unanswered = True
                continue
            if r is not None and v[4] == ST_INCORRECT_STATE:
                self._sleep(DSP_POLL_S)
                waited += DSP_POLL_S
                continue                # a DSP wait doesn't use up a retry
            attempt += 1
            unanswered = True
        raise DeviceTimeout(f"The {self.info.model} didn't answer (command {cmd:04X}). Is it still on and in range?")

    def _raise_status(self, cmd: int, status: int) -> None:
        if status == ST_INCORRECT_STATE:
            err = str(getattr(self.transport, "silence_error", "") or "").strip()
            raise DeviceError(f"{DSP_OFF_TEXT} ({err})" if err else DSP_OFF_TEXT)
        what = STATUS_WORDS.get(status, f"status {status}")
        # A refused set command is a protocol error, not DeviceUnsupported: that one means "refused before anything
        # was sent", and by the time a set is refused others may already have changed the device.
        if status == ST_NOT_SUPPORTED and cmd not in SET_COMMANDS:
            raise DeviceUnsupported(f"The {self.info.model} said command {cmd:04X} is not supported.")
        raise DeviceProtocolError(f"The {self.info.model} refused command {cmd:04X} ({what}).")

    # -- parameters
    def _get_param(self, band: int, field: int) -> int:
        """The raw 16-bit value of one parameter."""
        pid = param_id(band, field)

        def echoed(data: bytes) -> bool:
            # data = id hi, id lo, value hi, value lo. Band 0 echoes 0x0103 whatever field was asked.
            if len(data) < 4:
                return False
            got = (data[0] << 8) | data[1]
            return got == (0x0100 | pid) or (band == 0 and got in (0x0101, 0x0103))

        data = self._request(get_param_packet(band, field), echoed)
        return (data[2] << 8) | data[3]

    def _set_param(self, band: int, field: int, raw: int) -> None:
        self._request(set_param_packet(band, field, raw))

    # -- reading
    def read_slot(self) -> int | None:
        data = self._request(command(CMD_GET_USER_EQ_CONTROL))
        if not data:
            raise DeviceProtocolError("The Retro Nano sent an empty answer for the EQ switch.")
        return SLOT_ON if data[0] else SLOT_OFF

    def read_band(self, band: int) -> HwBand:
        code = self._get_param(band, FIELD_TYPE)
        fc = self._get_param(band, FIELD_FREQ) / FREQ_SCALE
        gain = decode_s16(self._get_param(band, FIELD_GAIN)) / GAIN_SCALE
        q = self._get_param(band, FIELD_Q) / Q_SCALE
        if code == TYPE_BYPASS:
            return HwBand("PK", fc, gain, q, enabled=False)
        if code not in CODE_TYPES:
            return HwBand("PK", fc, gain, q, enabled=False, code=code)   # a type this driver can't show
        return HwBand(CODE_TYPES[code], fc, gain, q)

    def read_master_gain(self) -> float:
        return decode_s16(self._get_param(0, MASTER_FIELD)) / MASTER_READ_SCALE

    def read_eq(self) -> HwEq:
        bands = [self.read_band(b) for b in range(1, BANDS + 1)]
        while bands and _is_pad(len(bands) - 1, bands[-1]):
            bands.pop()
        return HwEq(tuple(bands), round(self.read_master_gain(), 3))

    # -- writing
    def _check(self, eq: HwEq, slot: int) -> None:
        info, p = self.info, self.info.profile
        if slot != SLOT_ON:
            raise DeviceUnsupported(f"{info.model} has one slot ({SLOT_ON}, Custom); slot {slot} can't be written.")
        if len(eq.bands) > BANDS:
            raise DeviceUnsupported(f"{len(eq.bands)} bands, but {info.model} stores {BANDS}.")
        if self.restoring:
            self.check_restorable(eq)
            return
        for i, b in enumerate(eq.bands, 1):
            if b.type not in TYPE_CODES:
                raise DeviceUnsupported(f"Band {i} is a {b.type} filter, which {info.model} can't store.")
            for what, v, lo, hi in (("gain", b.gain, p.gain_min, p.gain_max), ("Q", b.q, p.q_min, p.q_max),
                                    ("frequency", b.fc, p.fc_min, p.fc_max)):
                if not lo - 1e-9 <= v <= hi + 1e-9:
                    raise DeviceUnsupported(f"Band {i}'s {what} {v:g} is outside {info.model}'s {lo:g}..{hi:g}.")
        lo, hi = info.pregain_range
        if not lo - 1e-9 <= eq.pregain <= hi + 1e-9:
            raise DeviceUnsupported(f"Pre-gain {eq.pregain:g} dB is outside {info.model}'s {lo:g}..{hi:g} dB.")

    def check_restorable(self, eq: HwEq) -> None:
        """Types the chip has but we don't offer, unknown codes and values outside our limits all go back."""
        if len(eq.bands) > BANDS:
            raise DeviceUnsupported(f"{len(eq.bands)} bands, but {self.info.model} stores {BANDS}.")
        span = 32767 / GAIN_SCALE
        for i, b in enumerate(eq.bands, 1):
            if b.code is None and b.type not in CODE_TYPES.values():
                raise DeviceUnsupported(f"Band {i} is a {b.type} filter, which {self.info.model} can't store.")
            if not (-span <= b.gain <= span and 0 <= b.q <= 0xFFFF / Q_SCALE and 0 <= b.fc <= 0xFFFF / FREQ_SCALE):
                raise DeviceUnsupported(f"Band {i} holds a value that can't be sent to {self.info.model}.")
        if not -span <= eq.pregain <= span:
            raise DeviceUnsupported(f"Pre-gain {eq.pregain:g} dB can't be sent to {self.info.model}.")

    def write_band(self, band: int, b: HwBand) -> None:
        if not b.enabled and b.code is None:
            self._set_param(band, FIELD_TYPE, TYPE_BYPASS)
            self._set_param(band, FIELD_FREQ, _clamp(b.fc * FREQ_SCALE, 0, 0xFFFF))
            self._set_param(band, FIELD_GAIN, encode_gain(0.0))
            self._set_param(band, FIELD_Q, _clamp(b.q * Q_SCALE, 0, 0xFFFF))
            return
        code = b.code if b.code is not None else {t: c for c, t in CODE_TYPES.items()}[b.type]
        self._set_param(band, FIELD_TYPE, code)
        self._set_param(band, FIELD_FREQ, _clamp(b.fc * FREQ_SCALE, 0, 0xFFFF))
        self._set_param(band, FIELD_GAIN, encode_gain(b.gain))
        self._set_param(band, FIELD_Q, _clamp(b.q * Q_SCALE, 0, 0xFFFF))

    def write_eq(self, eq: HwEq, slot: int) -> None:
        self._check(eq, slot)
        pads = [HwBand("PK", f, 0.0, PAD_Q) for f in FACTORY_BANDS]
        bands = list(eq.bands) + pads[len(eq.bands):BANDS]   # the unused bands are written flat
        self._clean_refusal = False
        try:
            self._set_param(0, MASTER_FIELD, encode_gain(eq.pregain))
        except DeviceError as e:
            if not self._clean_refusal:
                raise
            raise DeviceUnsupported(f"{e} Nothing was written.") from e     # the first set: nothing changed
        for n, b in enumerate(bands, 1):
            self.write_band(n, b)
        self.select_slot(slot)

    def select_slot(self, slot: int) -> None:
        if slot != SLOT_ON:
            raise DeviceUnsupported(f"{self.info.model} has no slot {slot}.")
        self.set_enabled(True)

    def set_enabled(self, on: bool) -> None:
        self._request(command(CMD_SET_USER_EQ_CONTROL, bytes([1 if on else 0])))


DRIVER = GaiaV1Driver


def match(_candidate) -> DeviceInfo | None:
    """Registry hook: Bluetooth devices are found by name (bluetooth.identify_bluetooth), never from USB."""
    return None
