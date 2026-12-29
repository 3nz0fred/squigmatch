"""Tanchjim Bluetooth TWS PEQ driver (BES Bestechnic BLE & Qualcomm GAIA v4 Classic SPP).

The formats are those Tanchjim's own app uses:

* **Mino family** (`TANCHJIM-MINO`, `MINO AT`, `MINO i`, `FOLA`):
    - BLE GATT (`65786365-6c70-6f69-6e74-2e636f820000/0001/0002`), 5 bands x 14B = 70B:
      Read EQ:  `11 00 00 54 00 00 00 00 00`
      Write EQ: `11 00 00 53 00 46 00 00 00` + 70-byte payload (`filter u16, gain*100 s32, freq u32, Q*100 u32` BE)
* **Revo / Sova family** (`TANCHJIM-REVO`, `SOVA`):
    - BLE GATT, 5 bands x 14B = 70B:
      Read EQ:  `FF A1 01 0B AA`
      Write EQ: `FF A1 3A 2B 08` + 70-byte payload + `AA`
* **Rita family** (`TANCHJIM-RITA`, `RITA AT`, `RITA HATSUNE MIKU`):
    - BLE GATT, 5 bands x 7B = 35B (`filter u8, gain*100 s16, freq u16, Q*100 u16` BE):
      Read EQ:  `FF A1 01 0B AA`
      Write EQ: `FF A1 3A 2B 08` + 35-byte payload + `AA`
* **Echo** (`TANCHJIM-ECHO`):
    - Classic SPP RFCOMM, Qualcomm GAIA v4 (`FF 04 00 <len> 00 1D <cmd16>`), 10 bands, User slot `0x3F`:
      `0x0210` version, `0x0A00` EQ state, `0x0A02/0A03` active slot, `0x0A04` band count,
      `0x0A05/0A06` band config, `0x0A07` pregain.
"""
from __future__ import annotations

import struct
import time

from ..devices import DeviceProfile
from . import devspec, gaia3
from .driver import Driver
from .model import (DeviceInfo, DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq, Slot)

FAMILY = "tanchjim_bt"

BLE_SERVICE_UUID = "65786365-6c70-6f69-6e74-2e636f820000"
BLE_WRITE_UUID = "65786365-6c70-6f69-6e74-2e636f820001"
BLE_NOTIFY_UUID = "65786365-6c70-6f69-6e74-2e636f820002"
BES_SPP_UUID = "A2B55680-6F43-11E0-9A3F-0002A5D5C51B"

MINO_READ_CMD = bytes.fromhex("11 00 00 54 00 00 00 00 00")
MINO_WRITE_HDR = bytes.fromhex("11 00 00 53 00 46 00 00 00")

REVO_READ_CMD = bytes.fromhex("FF A1 01 0B AA")
REVO_WRITE_HDR = bytes.fromhex("FF A1 3A 2B 08")
REVO_WRITE_END = b"\xAA"

BANDS = 5
ECHO_BANDS = 10
SLOT_CUSTOM = 1
ECHO_SLOT_CUSTOM = gaia3.USER_SET  # 0x3F
TYPES = ("PK", "LSC", "HSC")
TYPE_TO_CODE = {"PK": 0, "LSC": 1, "HSC": 2}
CODE_TO_TYPE = {v: k for k, v in TYPE_TO_CODE.items()}

READ_TIMEOUT_MS = 2000
MAX_PUMPS = 20
STEP_WAIT_S = 0.05

NOTE = "Uses the format of Tanchjim's own app. Not tested on a real device yet."

MODELS: tuple[tuple[str, str, str], ...] = (
    # (squashed token, display name, variant: "mino" | "revo" | "rita" | "echo_gaia4")
    ("TANCHJIMMINOAT", "Tanchjim MINO AT", "mino"),
    ("TANCHJIMMINOI", "Tanchjim MINO i", "mino"),
    ("TANCHJIMMINO", "Tanchjim MINO", "mino"),
    ("TANCHJIMFOLA", "Tanchjim FOLA", "mino"),
    ("TANCHJIMECHO", "Tanchjim ECHO", "echo_gaia4"),
    ("TANCHJIMREVO", "Tanchjim REVO", "revo"),
    ("TANCHJIMSOVA", "Tanchjim SOVA", "revo"),
    ("TANCHJIMRITAHATSUNEMIKU", "Tanchjim RITA Hatsune Miku", "rita"),
    ("TANCHJIMRITAAT", "Tanchjim RITA AT", "rita"),
    ("TANCHJIMRITA", "Tanchjim RITA", "rita"),
)


# Which variants are offered to the user: none yet. The band counts and band sizes below don't match what Tanchjim's own
# app sends (MINO 10 bands, REVO 8, SOVA 9, RITA 12, all 7 bytes a band; ECHO 5 bands), so nothing may be written.
# A variant goes in here once its format is corrected and tested on a real device.
OFFERED: frozenset[str] = frozenset()


def match(c) -> DeviceInfo | None:
    return None  # Bluetooth-only family (matched in bluetooth.py)


def match_bluetooth(squashed: str, key: str, product: str, address: str) -> DeviceInfo | None:
    for tok, display, variant in MODELS:
        if tok in squashed and variant not in OFFERED:
            from .bluetooth import _unsupported
            return _unsupported(product, address)
        if tok in squashed:
            is_echo = (variant == "echo_gaia4")
            nb = ECHO_BANDS if is_echo else BANDS
            slot_id = ECHO_SLOT_CUSTOM if is_echo else SLOT_CUSTOM
            profile = DeviceProfile(display, max_bands=nb, gain_min=-10.0, gain_max=10.0,
                                    q_min=0.1, q_max=10.0, fc_min=20.0, fc_max=20000.0,
                                    shelves=True, fc_step=1.0, gain_step=0.1, q_step=0.01,
                                    verified=False, note=NOTE)
            return DeviceInfo(
                key=key, vid=0, pid=0, product=product, family=FAMILY, model=f"{display} (Bluetooth)",
                profile=profile, types=TYPES, slots=(Slot(slot_id, "Custom", True),),
                disabled_slot=0 if is_echo else None, pregain_range=(0.0, 0.0), note=NOTE,
                params={"bt": "spp" if is_echo else "ble", "address": address, "needs_audio": False,
                        "gaia": 3 if is_echo else 0, "variant": variant,
                        "ble_write_uuid": BLE_WRITE_UUID, "ble_notify_uuid": BLE_NOTIFY_UUID,
                        "spp_uuid": BES_SPP_UUID, "quirks": {"no_preamp": True}},
            )
    return None


def encode_bands(bands: tuple[HwBand, ...]) -> bytes:
    """Encode up to 5 bands into the 70-byte Tanchjim Mino/Revo BES EQ payload (14 bytes per band)."""
    out = bytearray()
    for i in range(BANDS):
        if i < len(bands) and bands[i].enabled:
            b = bands[i]
            fcode = TYPE_TO_CODE.get(b.type, 0)
            g_raw = max(-32768, min(32767, int(round(b.gain * 100))))
            fc_raw = max(0, min(65535, int(round(b.fc))))
            q_raw = max(0, min(65535, int(round(b.q * 100))))
        else:
            fcode, g_raw, fc_raw, q_raw = 0, 0, 1000, 100
        out += struct.pack(">HiII", fcode, g_raw, fc_raw, q_raw)
    return bytes(out)


def decode_bands(payload: bytes) -> tuple[HwBand, ...]:
    """Decode a 70-byte Tanchjim Mino/Revo BES EQ payload into HwBand tuples."""
    if len(payload) < BANDS * 14:
        raise DeviceProtocolError(f"Tanchjim BT EQ reply too short ({len(payload)} bytes).")
    bands: list[HwBand] = []
    for i in range(BANDS):
        fcode, g_raw, fc_raw, q_raw = struct.unpack_from(">HiII", payload, i * 14)
        if fcode not in CODE_TO_TYPE:
            raise DeviceProtocolError(f"The device reported an unknown filter type code {fcode}.")
        ftype = CODE_TO_TYPE[fcode]
        gain = round(g_raw / 100.0, 2)
        q = round(q_raw / 100.0, 2) if q_raw > 0 else 1.0
        fc = float(fc_raw)
        bands.append(HwBand(ftype, fc, gain, q, True))
    return tuple(bands)


def encode_rita_bands(bands: tuple[HwBand, ...]) -> bytes:
    """Encode up to 5 bands into the 35-byte Tanchjim Rita EQ payload (7B/band: filter u8, gain*100 s16, fc u16, Q*100 u16 BE)."""
    out = bytearray()
    for i in range(BANDS):
        if i < len(bands) and bands[i].enabled:
            b = bands[i]
            fcode = TYPE_TO_CODE.get(b.type, 0)
            g_raw = max(-32768, min(32767, int(round(b.gain * 100))))
            fc_raw = max(0, min(65535, int(round(b.fc))))
            q_raw = max(0, min(65535, int(round(b.q * 100))))
        else:
            fcode, g_raw, fc_raw, q_raw = 0, 0, 1000, 100
        out += struct.pack(">BhHH", fcode, g_raw, fc_raw, q_raw)
    return bytes(out)


def decode_rita_bands(payload: bytes) -> tuple[HwBand, ...]:
    """Decode a 35-byte Tanchjim Rita EQ payload into HwBand tuples."""
    if len(payload) < BANDS * 7:
        raise DeviceProtocolError(f"Tanchjim RITA EQ reply too short ({len(payload)} bytes).")
    bands: list[HwBand] = []
    for i in range(BANDS):
        fcode, g_raw, fc_raw, q_raw = struct.unpack_from(">BhHH", payload, i * 7)
        if fcode not in CODE_TO_TYPE:
            raise DeviceProtocolError(f"The device reported an unknown filter type code {fcode}.")
        ftype = CODE_TO_TYPE[fcode]
        gain = round(g_raw / 100.0, 2)
        q = round(q_raw / 100.0, 2) if q_raw > 0 else 1.0
        fc = float(fc_raw)
        bands.append(HwBand(ftype, fc, gain, q, True))
    return tuple(bands)


class TanchjimBtDriver(Driver):
    def __init__(self, info: DeviceInfo, transport, sleep=time.sleep, timeout_ms: int = READ_TIMEOUT_MS):
        super().__init__(info, transport)
        self._sleep = sleep
        self._timeout_ms = timeout_ms
        self._variant = str(info.params.get("variant", "mino"))

    def _slot_id(self) -> int:
        return ECHO_SLOT_CUSTOM if self._variant == "echo_gaia4" else SLOT_CUSTOM

    def _drain(self) -> None:
        for _ in range(MAX_PUMPS):
            if self.transport.read(0) is None:
                break

    def _echo_req(self, cmd: int, payload: bytes = b"") -> bytes:
        self._drain()
        self.transport.write(0, gaia3.frame(cmd, payload, version=gaia3.VERSION_V4))
        want = cmd | 0x0100
        for _ in range(MAX_PUMPS):
            r = self.transport.read(self._timeout_ms)
            if r is None:
                break
            try:
                vendor, rcmd, rpl = gaia3.parse_frame(r[1])
            except DeviceProtocolError:
                continue
            if vendor == gaia3.VENDOR and rcmd == want:
                return rpl
        raise DeviceTimeout(f"The {self.info.model} didn't answer GAIA v4 command 0x{cmd:04X}.")

    def read_slot(self) -> int | None:
        if self._variant == "echo_gaia4":
            pl = self._echo_req(gaia3.CMD_GET_EQ_SET, b"\x00")
            return pl[0] if pl else ECHO_SLOT_CUSTOM
        return SLOT_CUSTOM

    def read_eq(self) -> HwEq:
        if self._variant == "echo_gaia4":
            pl = self._echo_req(gaia3.CMD_GET_CONFIG, bytes([0, ECHO_BANDS - 1]))
            if len(pl) < 2:
                raise DeviceProtocolError("Tanchjim ECHO band list is empty.")
            start, end = pl[0], pl[1]
            cnt = max(0, end - start + 1)
            off = 4 if len(pl) >= 4 + 7 * cnt else 2
            bands: list[HwBand] = []
            if cnt < 1 or off + 7 * cnt > len(pl):
                raise DeviceProtocolError("Tanchjim ECHO's band list is shorter than it says.")
            for i in range(cnt):
                fc_raw, q_raw, t_code, g_raw = struct.unpack_from(">HHBh", pl, off + 7 * i)
                if t_code not in gaia3.CODE_TYPES:
                    raise DeviceProtocolError(f"The device reported an unknown filter type code {t_code}.")
                ftype = gaia3.CODE_TYPES[t_code]
                bands.append(HwBand(ftype, float(fc_raw), round(g_raw / 60.0, 2), round(q_raw / 4096.0, 3), True))
            return HwEq(tuple(bands), 0.0)

        self._drain()
        cmd = REVO_READ_CMD if self._variant in ("revo", "rita") else MINO_READ_CMD
        self.transport.write(0, cmd)
        for _ in range(MAX_PUMPS):
            r = self.transport.read(self._timeout_ms)
            if r is None:
                break
            data = bytes(r[1])
            if self._variant == "rita":
                if len(data) >= 5 + BANDS * 7 and data[0] == 0xFF and data[1] == 0xA1:
                    return HwEq(decode_rita_bands(data[5:5 + BANDS * 7]), 0.0)
            elif self._variant == "revo":
                if len(data) >= 5 + BANDS * 14 and data[0] == 0xFF and data[1] == 0xA1:
                    return HwEq(decode_bands(data[5:5 + BANDS * 14]), 0.0)
            else:
                if len(data) >= 9 + BANDS * 14 and data[0] == 0x11 and data[3] in (0x54, 0x53):
                    return HwEq(decode_bands(data[9:9 + BANDS * 14]), 0.0)
        raise DeviceTimeout(f"The {self.info.model} didn't answer the EQ read.")

    def check_restorable(self, eq: HwEq) -> None:
        devspec.check_wire(self.info, eq, TYPE_TO_CODE, gain=(-327.0, 327.0), fc=(0.0, 65535.0),
                           q=(0.0, 15.999) if self._variant == "echo_gaia4" else (0.0, 655.35))

    def write_eq(self, eq: HwEq, slot: int) -> None:
        want_slot = self._slot_id()
        if slot != want_slot:
            raise DeviceUnsupported(f"{self.info.model} only has one custom slot ({want_slot}).")
        if self.restoring:
            self.check_restorable(eq)
        else:
            devspec.check_limits(self.info, eq)
        if self._variant == "echo_gaia4":
            self._echo_req(gaia3.CMD_SET_EQ_SET, bytes([ECHO_SLOT_CUSTOM]))
            out = bytearray([0, ECHO_BANDS - 1])
            for i in range(ECHO_BANDS):
                b = eq.bands[i] if i < len(eq.bands) and eq.bands[i].enabled else HwBand("PK", 1000.0, 0.0, 1.0, True)
                t_code = {"PK": 13, "LSC": 10, "HSC": 11}.get(b.type, 13)
                out += struct.pack(">HHBh", max(0, min(65535, int(round(b.fc)))),
                                   max(1, min(65535, int(round(b.q * 4096.0)))),
                                   t_code, max(-32768, min(32767, int(round(b.gain * 60.0)))))
            self._echo_req(gaia3.CMD_SET_CONFIG, bytes(out))
            return
        if self._variant == "rita":
            pkt = REVO_WRITE_HDR + encode_rita_bands(eq.bands) + REVO_WRITE_END
        elif self._variant == "revo":
            pkt = REVO_WRITE_HDR + encode_bands(eq.bands) + REVO_WRITE_END
        else:
            pkt = MINO_WRITE_HDR + encode_bands(eq.bands)
        self.transport.write(0, pkt)
        self._sleep(STEP_WAIT_S)

    def select_slot(self, slot: int) -> None:
        if self._variant == "echo_gaia4":
            self._echo_req(gaia3.CMD_SET_EQ_SET, bytes([slot & 0xFF]))
            return
        if slot != SLOT_CUSTOM:
            raise DeviceUnsupported(f"{self.info.model} only has one custom slot ({SLOT_CUSTOM}).")

    def set_enabled(self, on: bool) -> None:
        if self._variant == "echo_gaia4":
            self._echo_req(gaia3.CMD_SET_EQ_SET, bytes([ECHO_SLOT_CUSTOM if on else 0]))
            return
        raise DeviceUnsupported(f"{self.info.model} doesn't have a separate EQ on/off toggle over Bluetooth.")


DRIVER = TanchjimBtDriver
