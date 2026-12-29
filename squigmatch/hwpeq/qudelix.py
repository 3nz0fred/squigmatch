"""Qudelix-5K (Qualcomm USB HID & BT SPP) and Qudelix-T71 (NXP USB HID) QxPacket PEQ driver.

The format is the one Qudelix's own app uses:

Transport framing
-----------------
* **Qudelix-5K** (VID 0x0A12, usagePage 0xFF00, report_id 8 fallback 7; or BT SPP):
    TX (64 B): [len (= 1 + len(body)), 0x80, cmd_hi, cmd_lo, payload..., 0x00...]
    RX (rid 2 or 9, or BT SPP): [len, cmd_hi, cmd_lo, payload...]  (payload = raw[3 : len + 1])
* **Qudelix-T71** (VID 0x1FC9 NXP, usagePage 0xFF00, report_id 2):
    TX (64 B): [0x00, len_hi, len_lo, cmd_hi, cmd_lo, payload..., 0x00...]
    RX:        [?,    len_hi, len_lo, cmd_hi, cmd_lo, payload...]

EQ commands (v3 protocol)
-------------------------
* ReqEqPreset  (0x0123): [1 << group]  (group: 0=usr 10-band, 1=spk 2x10-band, 2=all 20-band)
* RspEqPreset  (0x0128): [routeId(0, group), (last_idx << 4) | idx, chunk_len_be16, offset_be16, chunk...]
* SetEqPreset  (0x0129): same 6-byte chunk header + LSB-first bit-packed preset bytes (128 B for group 2)
* SetEqEnable  (0x0700): [group, 1|0]
* SetEqType    (0x0701): [group, 1(PEQ)]
* SetEqPreGain (0x0703): [group, ch_mask, 0, val_hi, val_lo]  (signed s16, dB * 10)
* SaveEqPreset (0x0708): [group, slot]   (Custom1 = 22 .. Custom20 = 41)
* LoadEqPreset (0x0709): [group, slot]
* SetEqBandParam (0x070F): [group, ch_mask, band, filter, fc_hi, fc_lo, gain_hi, gain_lo, q_hi, q_lo]

Bit-packed v3 preset layout (LSB-first, `group=2` -> 128 bytes, 20 bands):
  [0..3]   type:1, impedance:14, sensitivity:11, xfeed0:6
  [4..7]   preG[0]:s16, preG[1]:s16   (dB * 10)
  [8..47]  freq[0..19]:u16            (Hz)
  [48..127] 20 x (filter:4, gain:s10 (dB * 10), q:u14 (Q * 1024), rsv:4)
"""
from __future__ import annotations

import struct
import time

from ..devices import DeviceProfile
from . import catalogue, devspec
from .discovery import UsbCandidate
from .driver import Driver
from .model import (DeviceInfo, DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq, Slot,
                    device_key)

FAMILY = "qudelix"

VID_Q5K = 0x0A12
VID_T71 = 0x1FC9

PIDS_Q5K = frozenset({
    0x4003, 0x4004, 0x4005, 0x4006, 0x4007,
    0x4112, 0x4113, 0x4125, 0x4126, 0x4135, 0x4136,
})
PIDS_Q5K_PLUS = frozenset({
    0x5000, 0x5001, 0x5002, 0x5003, 0x5004,
    0x5010, 0x5011, 0x5012, 0x5013, 0x5014,
    0x5020, 0x5021, 0x5030, 0x5031,
})
PIDS_QLINK = frozenset({
    0x6000, 0x6001, 0x6002, 0x6003,
    0x6010, 0x6011, 0x6012, 0x6013,
    0x6020, 0x6021, 0x6030, 0x6031,
})
PIDS_T71 = frozenset({
    0x7100, 0x7101, 0x7102, 0x7110, 0x7111, 0x7112, 0x7130, 0x7131, 0x7132, 0x7200, 0x7201,
    0x7300, 0x7301, 0x7302, 0x7310, 0x7311, 0x7312, 0x7330, 0x7331, 0x7332, 0x7400, 0x7401,
})

REPORT_ID_Q5K = 8
REPORT_ID_Q5K_ALT = 7
REPORT_ID_T71 = 2
REPORT_SIZE = 64
MAX_CHUNK_DATA = 48  # fits safely in 64-byte HID report with 2/3-byte wrapper + 2-byte cmd + 6-byte chunk header

# QxPacket command IDs
CMD_REQ_EQ_PRESET = 0x0123
CMD_RSP_EQ_PRESET = 0x0128
CMD_SET_EQ_PRESET = 0x0129
CMD_SET_EQ_ENABLE = 0x0700
CMD_SET_EQ_TYPE = 0x0701
CMD_SET_EQ_PREGAIN = 0x0703
CMD_SAVE_EQ_PRESET = 0x0708
CMD_LOAD_EQ_PRESET = 0x0709
CMD_SET_EQ_PRESET_NAME = 0x070A
CMD_REQ_EQ_PRESET_NAME = 0x070B
CMD_RSP_EQ_PRESET_NAME = 0x070C
CMD_SET_EQ_BAND = 0x070F
SLOT_NAME_MAX_BYTES = 32

GROUP_USR = 0
GROUP_SPK = 1
GROUP_ALL = 2  # 20-band single-channel (linked L+R) PEQ

GAIN_SCALE = 10.0
Q_SCALE = 1024.0
EQ_TYPE_PEQ = 1

# Filter enum (k_)
QX_BYPASS = 0
TYPE_TO_QX = {"LPQ": 1, "HPQ": 2, "LSC": 3, "HSC": 4, "PK": 5}
QX_TO_TYPE = {v: k for k, v in TYPE_TO_QX.items()}
TYPES = ("PK", "LSC", "HSC", "LPQ", "HPQ")

CUSTOM_SLOT_BASE = 22
SLOTS = tuple(Slot(CUSTOM_SLOT_BASE + i, f"Custom {i + 1}", True) for i in range(20))
# What the app offers: the EQ that is playing, to look at. Two things are missing before it may write one:
# - read_slot. The active preset is in the reply to the device-config request (0x0120, the "eq" part: head room, then the
#   preset number), which this driver doesn't ask for yet. A write must confirm the slot it backs up.
# - pack_preset_v3 writes the preset's impedance, sensitivity and crossfeed as 0; it must keep what the preset holds.
LIVE_SLOT = 0
LIVE_SLOTS = (Slot(LIVE_SLOT, "Now playing", False),)

READ_TIMEOUT_MS = 1500
MAX_PUMPS = 60
STEP_WAIT_S = 0.02

NOTE_UNVERIFIED = "SquigMatch can show the EQ of a Qudelix but not change it yet. Not tested on hardware."


# ------------------------------------------------------------------ LSB-first bit-packer (G.bitData*)
def _read_bits(buf: bytes, bit_offset: int, width: int) -> int:
    byte_idx, bit_idx = divmod(bit_offset, 8)
    val = 0
    for n in range(width):
        if buf[byte_idx] & (1 << bit_idx):
            val |= 1 << n
        bit_idx += 1
        if bit_idx == 8:
            bit_idx = 0
            byte_idx += 1
    return val


def _write_bits(buf: bytearray, bit_offset: int, width: int, val: int) -> None:
    byte_idx, bit_idx = divmod(bit_offset, 8)
    for n in range(width):
        mask = 1 << bit_idx
        if (val >> n) & 1:
            buf[byte_idx] |= mask
        else:
            buf[byte_idx] &= ~mask
        bit_idx += 1
        if bit_idx == 8:
            bit_idx = 0
            byte_idx += 1


def _signed(val: int, bits: int) -> int:
    sign = 1 << (bits - 1)
    return val - (1 << bits) if (val & sign) else val


def route_id(data_id: int, group: int) -> int:
    return ((data_id & 0x1F) << 3) | (group & 0x07)


def pack_preset_v3(eq: HwEq, *, group: int = GROUP_ALL, n_bands: int = 20) -> bytes:
    """Pack an HwEq into Qudelix's v3 LSB-first bit-packed preset buffer (128 B for group=2, 88 B for group=0)."""
    size = 88 if group == GROUP_USR else 128
    buf = bytearray(size)
    pos = 0
    # Header: type:1, impedance:14, sensitivity:11, xfeed0:6
    _write_bits(buf, pos, 1, EQ_TYPE_PEQ); pos += 1
    _write_bits(buf, pos, 14, 0); pos += 14
    _write_bits(buf, pos, 11, 0); pos += 11
    _write_bits(buf, pos, 6, 0); pos += 6
    # Pre-gain for L and R (2 x s16, dB * 10)
    pre_raw = max(-120, min(120, int(round(eq.pregain * GAIN_SCALE)))) & 0xFFFF
    _write_bits(buf, pos, 16, pre_raw); pos += 16
    _write_bits(buf, pos, 16, pre_raw); pos += 16
    # 20 x u16 frequencies
    bands = list(eq.bands[:n_bands])
    for i in range(20):
        fc = int(round(bands[i].fc)) if i < len(bands) else 1000
        _write_bits(buf, pos, 16, max(20, min(20000, fc))); pos += 16
    # Bands: filter:4, gain:s10, q:u14, rsv:4
    ch_count = 2 if group == GROUP_SPK else 1
    per_ch = 20 if group == GROUP_ALL else 10
    for _ch in range(ch_count):
        for i in range(per_ch):
            if i < len(bands) and bands[i].enabled:
                b = bands[i]
                fcode = TYPE_TO_QX.get(b.type, 5)
                g_raw = max(-120, min(120, int(round(b.gain * GAIN_SCALE)))) & 0x3FF
                q_raw = max(1, min(0x3FFF, int(round(b.q * Q_SCALE))))
            else:
                fcode, g_raw, q_raw = QX_BYPASS, 0, int(round(0.707 * Q_SCALE))
            _write_bits(buf, pos, 4, fcode); pos += 4
            _write_bits(buf, pos, 10, g_raw); pos += 10
            _write_bits(buf, pos, 14, q_raw); pos += 14
            _write_bits(buf, pos, 4, 0); pos += 4
    return bytes(buf)


def unpack_preset_v3(buf: bytes, *, group: int = GROUP_ALL) -> HwEq:
    """Decode Qudelix's v3 LSB-first bit-packed preset buffer into an HwEq."""
    need = 88 if group == GROUP_USR else 128
    if len(buf) < need:
        raise DeviceProtocolError(f"Qudelix preset buffer too short ({len(buf)} < {need}).")
    pos = 32  # skip type(1)+impedance(14)+sensitivity(11)+xfeed0(6)
    pre_l = _signed(_read_bits(buf, pos, 16), 16) / GAIN_SCALE; pos += 16
    pos += 16  # pre_r
    freqs = []
    for _ in range(20):
        freqs.append(_read_bits(buf, pos, 16)); pos += 16
    per_ch = 20 if group == GROUP_ALL else 10
    bands: list[HwBand] = []
    for i in range(per_ch):
        fcode = _read_bits(buf, pos, 4); pos += 4
        gain = _signed(_read_bits(buf, pos, 10), 10) / GAIN_SCALE; pos += 10
        q = _read_bits(buf, pos, 14) / Q_SCALE; pos += 14
        pos += 4  # rsv
        if fcode == QX_BYPASS:
            continue
        ftype = QX_TO_TYPE.get(fcode, "PK")
        bands.append(HwBand(ftype, float(freqs[i]), round(gain, 2), round(q, 4), True))
    return HwEq(tuple(bands), round(pre_l, 2))


# ------------------------------------------------------------------ framing
def encode_qx_frame(cmd: int, payload: bytes = b"", *, nxp: bool = False, pad: bool = True) -> bytes:
    """Wrap (cmd, payload) into a Q5K or T71 NXP frame (64-byte padded for USB HID, exact length for BT SPP)."""
    body = struct.pack(">H", cmd) + bytes(payload)
    if nxp:
        hdr = bytes([0x00, (len(body) >> 8) & 0xFF, len(body) & 0xFF])
    else:
        hdr = bytes([(len(body) + 1) & 0xFF, 0x80])
    pkt = hdr + body
    if pad and len(pkt) < REPORT_SIZE:
        pkt += b"\x00" * (REPORT_SIZE - len(pkt))
    return pkt


def decode_qx_frame(raw: bytes, *, nxp: bool = False) -> tuple[int, bytes] | None:
    """Extract (cmd, payload) from a Q5K or T71 RX packet, or None if malformed."""
    raw = bytes(raw)
    if nxp:
        if len(raw) < 5:
            return None
        n = (raw[1] << 8) | raw[2]
        if n < 2 or 3 + n > len(raw):
            return None
        body = raw[3:3 + n]
        return (body[0] << 8) | body[1], body[2:]
    if len(raw) < 3:
        return None
    length = raw[0]
    end = min(len(raw), length + 1)
    if end < 3:
        return None
    cmd = (raw[1] << 8) | raw[2]
    return cmd, raw[3:end]


# ------------------------------------------------------------------ discovery / matching
def make_info_bt(key: str, product: str, address: str) -> DeviceInfo:
    """Bluetooth SPP DeviceInfo for Qudelix-5K."""
    profile = DeviceProfile("Qudelix-5K (Bluetooth)", max_bands=20, gain_min=-12.0, gain_max=12.0,
                            q_min=0.1, q_max=10.0, fc_min=20.0, fc_max=20000.0, shelves=True,
                            fc_step=1.0, gain_step=0.1, q_step=0.01, verified=False, note=NOTE_UNVERIFIED)
    return DeviceInfo(
        key=key, vid=0, pid=0, product=product, family=FAMILY, model="Qudelix-5K (Bluetooth)",
        profile=profile, types=TYPES, slots=LIVE_SLOTS, disabled_slot=None, pregain_range=(-12.0, 12.0),
        note=NOTE_UNVERIFIED,
        params={"bt": "spp", "address": address, "needs_audio": False, "gaia": 0,
                "nxp": False, "report_id": 0, "group": GROUP_ALL, "pregain_step": 0.1,
                "hw_slot_name_limit": SLOT_NAME_MAX_BYTES, "hw_slot_name_charset": "utf8"},
    )


def _builtin_match(c: UsbCandidate) -> tuple[str, bool, int] | None:
    # These vendor ids belong to the chip makers (Qualcomm, NXP), so many other products use them: the name decides.
    up = (c.product or "").upper()
    if "QUDELIX" not in up:
        return None
    if c.vid == VID_Q5K:
        if c.pid in PIDS_Q5K_PLUS:
            return "Qudelix-5K Plus", False, REPORT_ID_Q5K
        if c.pid in PIDS_QLINK:
            return "Qudelix Link", False, REPORT_ID_Q5K
        if c.pid in PIDS_Q5K:
            return "Qudelix-5K", False, REPORT_ID_Q5K
    if c.vid == VID_T71 and c.pid in PIDS_T71:
        return "Qudelix-T71", True, REPORT_ID_T71
    return None


def match(c: UsbCandidate) -> DeviceInfo | None:
    cat = catalogue.match(FAMILY, c)
    if cat is not None:
        spec = cat["spec"]
        nxp = bool(cat.get("nxp", c.vid == VID_T71))
        rid = int(cat.get("report_id", REPORT_ID_T71 if nxp else REPORT_ID_Q5K))
        group = int(cat.get("group", GROUP_ALL))
        info = DeviceInfo(
            key=device_key(c.vid, c.pid, c.serial, c.product), vid=c.vid, pid=c.pid, product=c.product,
            family=FAMILY, model=spec.name,
            profile=DeviceProfile(spec.name, max_bands=spec.bands, gain_min=spec.gain[0], gain_max=spec.gain[1],
                                  q_min=spec.q[0], q_max=spec.q[1], fc_min=spec.freq[0], fc_max=spec.freq[1],
                                  shelves=True, fc_step=1.0, gain_step=0.1, q_step=0.01, verified=spec.verified,
                                  note=spec.note or NOTE_UNVERIFIED),
            types=spec.filters, slots=LIVE_SLOTS, disabled_slot=None, pregain_range=spec.preamp,
            note=spec.note or NOTE_UNVERIFIED,
            params={"nxp": nxp, "report_id": rid, "group": group, "usage_page": 0xFF00, "pregain_step": spec.preamp_step,
                    "hw_slot_name_limit": SLOT_NAME_MAX_BYTES, "hw_slot_name_charset": "utf8"},
        )
        return devspec.apply(info, spec)
    hit = _builtin_match(c)
    if hit is None:
        return None
    name, nxp, rid = hit
    profile = DeviceProfile(name, max_bands=20, gain_min=-12.0, gain_max=12.0, q_min=0.1, q_max=10.0,
                            fc_min=20.0, fc_max=20000.0, shelves=True, fc_step=1.0, gain_step=0.1,
                            q_step=0.01, verified=False, note=NOTE_UNVERIFIED)
    return DeviceInfo(
        key=device_key(c.vid, c.pid, c.serial, c.product), vid=c.vid, pid=c.pid, product=c.product,
        family=FAMILY, model=name, profile=profile, types=TYPES, slots=LIVE_SLOTS, disabled_slot=None,
        pregain_range=(-12.0, 12.0), note=NOTE_UNVERIFIED,
        params={"nxp": nxp, "report_id": rid, "group": GROUP_ALL, "usage_page": 0xFF00, "pregain_step": 0.1,
                "hw_slot_name_limit": SLOT_NAME_MAX_BYTES, "hw_slot_name_charset": "utf8"},
    )


def from_spec(spec: devspec.Spec, entry: dict) -> dict:
    devspec.require_types(spec, TYPES)
    nxp = bool(entry.get("nxp", spec.vid == VID_T71))
    rid = catalogue.get_int(entry, "report_id", 0, 255, REPORT_ID_T71 if nxp else REPORT_ID_Q5K)
    group = catalogue.get_int(entry, "group", 0, 2, GROUP_ALL)
    return {"nxp": nxp, "report_id": rid, "group": group, "spec": spec}


# ------------------------------------------------------------------ driver
class QudelixDriver(Driver):
    def __init__(self, info: DeviceInfo, transport, sleep=time.sleep, timeout_ms: int = READ_TIMEOUT_MS):
        super().__init__(info, transport)
        self._sleep = sleep
        self._timeout_ms = timeout_ms
        self._nxp = bool(info.params.get("nxp", False))
        self._spp = str(info.params.get("bt", "")).lower() == "spp"
        self._rid = int(info.params.get("report_id", REPORT_ID_T71 if self._nxp else REPORT_ID_Q5K))
        self._group = int(info.params.get("group", GROUP_ALL))

    def _send(self, cmd: int, payload: bytes = b"") -> None:
        self.transport.write(self._rid, encode_qx_frame(cmd, payload, nxp=self._nxp, pad=not self._spp))

    def _drain(self) -> None:
        for _ in range(MAX_PUMPS):
            if self.transport.read(0) is None:
                break

    def read_slot(self) -> int | None:
        if self.info.slots == LIVE_SLOTS:
            return LIVE_SLOT
        return None  # not asked for yet (see LIVE_SLOTS), so write_with_backup refuses

    def read_eq(self) -> HwEq:
        self._drain()
        self._send(CMD_REQ_EQ_PRESET, bytes([1 << self._group]))
        need = 88 if self._group == GROUP_USR else 128
        buf = bytearray(need)
        rx_stream = bytearray()
        received = 0
        for _ in range(MAX_PUMPS):
            r = self.transport.read(self._timeout_ms)
            if r is None:
                break
            packets: list[bytes] = []
            if self._spp and not self._nxp:
                rx_stream += bytes(r[1])
                while len(rx_stream) >= 3:
                    plen = rx_stream[0]
                    if plen < 2:
                        del rx_stream[0]
                        continue
                    total = plen + 1
                    if len(rx_stream) < total:
                        break
                    packets.append(bytes(rx_stream[:total]))
                    del rx_stream[:total]
            else:
                packets.append(bytes(r[1]))
            for raw_pkt in packets:
                parsed = decode_qx_frame(raw_pkt, nxp=self._nxp)
                if parsed is None:
                    continue
                cmd, data = parsed
                if cmd != CMD_RSP_EQ_PRESET or len(data) < 6:
                    continue
                hdr_route, seq = data[0], data[1]
                if (hdr_route & 0x07) != self._group:
                    continue
                chunk_len = (data[2] << 8) | data[3]
                offset = (data[4] << 8) | data[5]
                chunk = data[6:6 + chunk_len]
                end = min(need, offset + len(chunk))
                buf[offset:end] = chunk[:end - offset]
                received += len(chunk)
                last_idx, idx = seq >> 4, seq & 0x0F
                if idx == last_idx and received >= need:
                    return unpack_preset_v3(bytes(buf), group=self._group)
        raise DeviceTimeout(f"The {self.info.model} didn't answer the EQ preset read.")

    def _check(self, eq: HwEq, slot: int) -> None:
        valid_slots = {s.id for s in self.info.slots if s.writable}
        if slot not in valid_slots:
            raise DeviceUnsupported(f"Slot {slot} isn't a writable custom slot on {self.info.model}.")
        devspec.check_limits(self.info, eq)

    def write_eq(self, eq: HwEq, slot: int) -> None:
        self._check(eq, slot)
        raw = pack_preset_v3(eq, group=self._group, n_bands=self.info.profile.max_bands)
        chunks = [raw[i:i + MAX_CHUNK_DATA] for i in range(0, len(raw), MAX_CHUNK_DATA)]
        last_idx = len(chunks) - 1
        offset = 0
        for idx, chunk in enumerate(chunks):
            hdr = bytes([
                route_id(0, self._group),
                ((last_idx & 0x0F) << 4) | (idx & 0x0F),
                (len(chunk) >> 8) & 0xFF, len(chunk) & 0xFF,
                (offset >> 8) & 0xFF, offset & 0xFF,
            ])
            self._send(CMD_SET_EQ_PRESET, hdr + chunk)
            offset += len(chunk)
            self._sleep(STEP_WAIT_S)
        self._send(CMD_SET_EQ_ENABLE, bytes([self._group, 1]))
        self._sleep(STEP_WAIT_S)
        self._send(CMD_SAVE_EQ_PRESET, bytes([self._group, slot & 0xFF]))
        self._sleep(STEP_WAIT_S)

    def select_slot(self, slot: int) -> None:
        if slot == LIVE_SLOT:
            return
        self._send(CMD_LOAD_EQ_PRESET, bytes([self._group, slot & 0xFF]))
        self._sleep(STEP_WAIT_S)

    def set_enabled(self, enabled: bool) -> None:
        self._send(CMD_SET_EQ_ENABLE, bytes([self._group, 1 if enabled else 0]))
        self._sleep(STEP_WAIT_S)

    def slot_name_limit(self) -> int:
        return SLOT_NAME_MAX_BYTES

    def read_slot_names(self) -> dict[int, str]:
        out: dict[int, str] = {}
        writable = [s for s in self.info.slots if s.writable]
        req_timeout = min(self._timeout_ms, 400)
        for s in writable:
            idx = s.id - CUSTOM_SLOT_BASE
            if not 0 <= idx < 20:
                continue
            self._drain()
            self._send(CMD_REQ_EQ_PRESET_NAME, bytes([self._group, idx & 0xFF]))
            rx_stream = bytearray()
            got_reply = False
            for _ in range(MAX_PUMPS):
                r = self.transport.read(req_timeout)
                if r is None:
                    break
                packets: list[bytes] = []
                if self._spp and not self._nxp:
                    rx_stream += bytes(r[1])
                    while len(rx_stream) >= 3:
                        plen = rx_stream[0]
                        if plen < 2:
                            del rx_stream[0]
                            continue
                        total = plen + 1
                        if len(rx_stream) < total:
                            break
                        packets.append(bytes(rx_stream[:total]))
                        del rx_stream[:total]
                else:
                    packets.append(bytes(r[1]))
                for raw_pkt in packets:
                    parsed = decode_qx_frame(raw_pkt, nxp=self._nxp)
                    if parsed is None:
                        continue
                    cmd, data = parsed
                    if cmd != CMD_RSP_EQ_PRESET_NAME or len(data) < 3:
                        continue
                    if data[0] == self._group and data[1] == idx:
                        nlen = min(data[2], len(data) - 3, SLOT_NAME_MAX_BYTES)
                        raw_bytes = data[3:3 + nlen].split(b"\x00", 1)[0]
                        txt = raw_bytes.decode("utf-8", "ignore").strip()
                        if txt:
                            out[s.id] = txt
                        got_reply = True
                        break
                if got_reply:
                    break
            if not got_reply:
                break
        return out

    def write_slot_name(self, slot: int, name: str) -> str:
        idx = slot - CUSTOM_SLOT_BASE
        if not 0 <= idx < 20 or self.info.slot(slot) is None:
            raise DeviceUnsupported(f"Slot {slot} isn't a writable custom slot on {self.info.model}.")
        clean = " ".join(str(name or "").split()).strip()
        raw = clean.encode("utf-8")
        if len(raw) > SLOT_NAME_MAX_BYTES:
            # Trim cleanly on UTF-8 character boundary
            while len(raw) > SLOT_NAME_MAX_BYTES and clean:
                clean = clean[:-1]
                raw = clean.encode("utf-8")
        self._send(CMD_SET_EQ_PRESET_NAME, bytes([self._group, idx & 0xFF, len(raw)]) + raw)
        self._sleep(STEP_WAIT_S)
        return clean


DRIVER = QudelixDriver


def make_driver(info: DeviceInfo, transport, **kw) -> Driver:
    return QudelixDriver(info, transport, **kw)
