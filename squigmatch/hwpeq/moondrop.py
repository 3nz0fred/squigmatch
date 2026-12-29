"""Moondrop USB HID PEQ driver (FreeDSP v2 and Param-Only v3 protocols).

Covers the 16 Moondrop / ddHiFi USB DAC & DSP IEM products from hub.moondroplab.com that use Moondrop's
`reportId = 0x4B` (75) `[OP, CMD, LEN]` protocol:

- **FreeDSP v2 (`mode="v2"`, 13 products):** DAWN PRO2, MOONRIVER 3, FreeDSP Pro, FreeDSP Mini, Rays, AG Rays,
  Marigold, E.S. combo, DHA15, INN Deco75-DH Audio, Deco Audio System, POSITION, ddHiFi BLUE ROSE.
  Band writes send 33 bytes: `[0, band, 0, 0, 20-byte Q30 IIR coeffs @ 96 kHz, u16_le freq, i16_le q*256,
  i16_le gain*256, u8 filterType, 0, u8 peqIndex]`, followed by `EQ_COEFF` commit `[0, 0, 0xFF, 0xFF]` and
  `EQ_SAVE_FLASH`.
- **Param-Only v3 (`mode="v3"`, 3 products):** Gaming Maestro (10-band), GM01 Pro (10-band), Echo-BP (32-band,
  `peq_payload_offset=20`, `eq_commit_cmd=0x60`).
  Band writes send `11 + offset` bytes with no 20-byte IIR coeffs required.
"""
from __future__ import annotations

import math
import struct
import time
from dataclasses import dataclass

from ..devices import DeviceProfile
from . import catalogue, devspec
from .discovery import UsbCandidate
from .driver import Driver
from .model import (DeviceInfo, DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq, Slot,
                    device_key)

FAMILY = "moondrop"
MOONDROP_VID = 0x35D8
REPORT_ID = 0x4B  # 75

OP_WRITE = 0x01
OP_READ = 0x80

CMD_EQ_SAVE_FLASH = 0x01
CMD_DAC_OFFSET = 0x03
CMD_OFFSET_SAVE_FLASH = 0x04
CMD_EQ_UPDATE = 0x09
CMD_EQ_COEFF = 0x0A
CMD_EQ_ACTIVE = 0x0F
CMD_PRE_GAIN = 0x23
CMD_ECHO_COMMIT = 0x60

TYPE_CODES = {"LSC": 1, "PK": 2, "HSC": 3, "LPQ": 4, "HPQ": 5}
CODE_TYPES = {v: k for k, v in TYPE_CODES.items()}
ALL_TYPES = ("PK", "LSC", "HSC", "LPQ", "HPQ")
NO_SHELF_TYPES = ("PK", "LPQ", "HPQ")

FS_HZ = 96000.0
SCALE = 256.0        # Q, gain and pre-gain are stored in 1/256 steps (as Moondrop's own web app does)
WIRE = (-128.0, 32767 / SCALE)     # what fits in a signed 16-bit number
Q30 = 1073741824.0  # 2**30

WAIT_PEQ_WRITE_S = 0.025
WAIT_OP_S = 0.050
WAIT_WRITE_EQ_S = 0.150
WAIT_FLASH_S = 0.200
READ_TIMEOUT_MS = 1000


def _biquad_q30_bytes(freq: float, gain_db: float, q: float, ftype: str, fs: float = FS_HZ) -> bytes:
    """20-byte little-endian Q30 fixed-point RBJ biquad coeffs `[b0, b1, b2, -a1, -a2]`, matching Moondrop Hub `Zm()`."""
    if not ftype or ftype == "DISABLED":
        return b"\x00" * 20
    w0 = 2.0 * math.pi * float(freq) / fs
    cos_w0 = math.cos(w0)
    sin_w0 = math.sin(w0)
    q = max(0.05, float(q))

    if ftype == "PK":
        a = math.sqrt(10.0 ** (gain_db / 20.0))
        alpha = sin_w0 / (2.0 * q)
        a0 = 1.0 + alpha / a
        b0, b1, b2 = (1.0 + alpha * a) / a0, (-2.0 * cos_w0) / a0, (1.0 - alpha * a) / a0
        a1, a2 = (-2.0 * cos_w0) / a0, (1.0 - alpha / a) / a0
    elif ftype == "LSC":
        a = 10.0 ** (gain_db / 40.0)
        sqrt_a = math.sqrt(a)
        alpha = (sin_w0 / 2.0) * math.sqrt(max(0.0, (a + 1.0 / a) * (1.0 / q - 1.0) + 2.0))
        a0 = (a + 1.0) + (a - 1.0) * cos_w0 + 2.0 * sqrt_a * alpha
        b0 = (a * ((a + 1.0) - (a - 1.0) * cos_w0 + 2.0 * sqrt_a * alpha)) / a0
        b1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * cos_w0)) / a0
        b2 = (a * ((a + 1.0) - (a - 1.0) * cos_w0 - 2.0 * sqrt_a * alpha)) / a0
        a1 = (-2.0 * ((a - 1.0) + (a + 1.0) * cos_w0)) / a0
        a2 = ((a + 1.0) + (a - 1.0) * cos_w0 - 2.0 * sqrt_a * alpha) / a0
    elif ftype == "HSC":
        a = 10.0 ** (gain_db / 40.0)
        sqrt_a = math.sqrt(a)
        alpha = (sin_w0 / 2.0) * math.sqrt(max(0.0, (a + 1.0 / a) * (1.0 / q - 1.0) + 2.0))
        a0 = (a + 1.0) - (a - 1.0) * cos_w0 + 2.0 * sqrt_a * alpha
        b0 = (a * ((a + 1.0) + (a - 1.0) * cos_w0 + 2.0 * sqrt_a * alpha)) / a0
        b1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cos_w0)) / a0
        b2 = (a * ((a + 1.0) + (a - 1.0) * cos_w0 - 2.0 * sqrt_a * alpha)) / a0
        a1 = (2.0 * ((a - 1.0) - (a + 1.0) * cos_w0)) / a0
        a2 = ((a + 1.0) - (a - 1.0) * cos_w0 - 2.0 * sqrt_a * alpha) / a0
    elif ftype == "LPQ":
        alpha = sin_w0 / (2.0 * q)
        a0 = 1.0 + alpha
        b0, b1, b2 = ((1.0 - cos_w0) / 2.0) / a0, (1.0 - cos_w0) / a0, ((1.0 - cos_w0) / 2.0) / a0
        a1, a2 = (-2.0 * cos_w0) / a0, (1.0 - alpha) / a0
    elif ftype == "HPQ":
        alpha = sin_w0 / (2.0 * q)
        a0 = 1.0 + alpha
        b0, b1, b2 = ((1.0 + cos_w0) / 2.0) / a0, (-(1.0 + cos_w0)) / a0, ((1.0 + cos_w0) / 2.0) / a0
        a1, a2 = (-2.0 * cos_w0) / a0, (1.0 - alpha) / a0
    else:
        raise DeviceProtocolError(f"Unsupported Moondrop filter type {ftype!r}.")

    vals = [int(round(v * Q30)) for v in (b0, b1, b2, -a1, -a2)]
    return struct.pack("<5i", *vals)


@dataclass(frozen=True)
class Model:
    name: str
    pid: int
    vid: int = MOONDROP_VID
    tokens: tuple = ()
    mode: str = "v2"             # "v2" (33B with 20B IIR coeffs) | "v3" (param-only)
    bands: int = 8
    types: tuple = ALL_TYPES
    gain: tuple = (-12.0, 12.0)
    q: tuple = (0.1, 10.0)
    preamp: tuple = (-24.0, 0.0)
    has_preamp: bool = True
    peq_index: int = 7
    payload_offset: int = 0      # Echo-BP uses 20
    commit_cmd: int | None = None  # Echo-BP uses 0x60
    report_id: int = REPORT_ID
    has_index: bool = True       # False: the device plays its custom EQ all the time and has no slot to ask for or set
    always_on: bool = False      # it has a slot number, but no "EQ off" (or slot 0 is a named preset, not "off")
    duck: bool = False           # pull the pre-gain right down while the bands change (a loudspeaker)
    verified: bool = False
    note: str = ""
    spec: object = None


_UNVERIFIED = "Uses the format of Moondrop's own app. Not tested on a real device yet. Every write is read back and checked."

MODELS = (
    Model("Moondrop DAWN PRO2", 0x011D, tokens=("DAWN PRO2",), gain=(-18.0, 12.0), note=_UNVERIFIED),
    Model("Moondrop MOONRIVER 3", 0x43DA, tokens=("MOONRIVER 3",), note=_UNVERIFIED),
    Model("Moondrop FreeDSP Pro", 0x98D3, tokens=("FREEDSP PRO",), has_preamp=False, preamp=(0.0, 0.0), note=_UNVERIFIED),
    Model("Moondrop FreeDSP Mini", 0x98D4, tokens=("FREEDSP MINI",), note=_UNVERIFIED),
    Model("Moondrop Rays", 0x011B, tokens=("RAYS",), types=NO_SHELF_TYPES, has_preamp=False, preamp=(0.0, 0.0), note=_UNVERIFIED),
    Model("Moondrop AG Rays", 0x011E, tokens=("AG RAYS",), types=NO_SHELF_TYPES, always_on=True, note=_UNVERIFIED),
    Model("Moondrop Marigold", 0x011C, tokens=("MARIGOLD",), types=NO_SHELF_TYPES, note=_UNVERIFIED),
    Model("Moondrop E.S. combo", 0x98D5, tokens=("E.S. COMBO",), types=NO_SHELF_TYPES, peq_index=4, always_on=True, note=_UNVERIFIED),
    Model("Moondrop DHA15", 0x0120, tokens=("DHA15",), has_index=False, has_preamp=False,
          preamp=(0.0, 0.0), note=_UNVERIFIED),
    Model("Moondrop INN Deco75-DH Audio", 0x012A, tokens=("INN DECO75",), note=_UNVERIFIED),
    Model("Moondrop Deco Audio System", 0x012B, tokens=("DECO AUDIO",), note=_UNVERIFIED),
    Model("Moondrop POSITION", 0x0123, tokens=("POSITION",), types=NO_SHELF_TYPES, note=_UNVERIFIED),
    Model("ddHiFi BLUE ROSE", 0x0131, tokens=("BLUE ROSE",), gain=(-15.0, 12.0), peq_index=0,
          has_index=False, note=_UNVERIFIED),
    Model("Moondrop Gaming Maestro", 0x012D, tokens=("GAMING MAESTRO",), mode="v3", bands=10, peq_index=99,
          always_on=True, note=_UNVERIFIED),
    Model("Moondrop MM3A", 0x012E, tokens=("MM3A",), mode="v3", bands=8, peq_index=63, always_on=True, duck=True, note=_UNVERIFIED),
    Model("Moondrop GM01 Pro", 0x0133, tokens=("GM01 PRO",), mode="v3", bands=10, peq_index=99,
          always_on=True, note=_UNVERIFIED),
    Model("Moondrop Echo-BP", 0x0F05, tokens=("ECHO-BP",), mode="v3", bands=32, preamp=(-80.0, 0.0),
          peq_index=0, payload_offset=20, commit_cmd=CMD_ECHO_COMMIT, has_index=False, note=_UNVERIFIED),
)
DUCK_DB = -128      # as low as the pre-gain goes
BY_VP = {(m.vid, m.pid): m for m in MODELS}


def _info(c: UsbCandidate, m: Model) -> DeviceInfo:
    profile = DeviceProfile(
        m.name, max_bands=m.bands, gain_min=m.gain[0], gain_max=m.gain[1], q_min=m.q[0], q_max=m.q[1],
        fc_min=20.0, fc_max=20000.0, shelves=("LSC" in m.types or "HSC" in m.types),
        fc_step=1.0, gain_step=0.1, q_step=0.01, verified=m.verified, note=m.note,
    )
    info = DeviceInfo(
        key=device_key(c.vid, c.pid, c.serial, c.product), vid=c.vid, pid=c.pid, product=c.product,
        family=FAMILY, model=m.name, profile=profile, types=m.types,
        slots=(Slot(m.peq_index, "Custom PEQ", True),), disabled_slot=None,
        pregain_range=m.preamp if m.has_preamp else (0.0, 0.0), note=m.note,
        params={
            "mode": m.mode, "report_id": m.report_id, "peq_index": m.peq_index,
            "payload_offset": m.payload_offset, "commit_cmd": m.commit_cmd,
            "has_index": m.has_index, "always_on": m.always_on or not m.has_index, "duck": m.duck,
            **({} if m.has_preamp else {"has_preamp": False, "preamp_writable": False, "preamp_fixed": 0.0}),
        },
    )
    return devspec.apply(info, m.spec) if m.spec is not None else info


def _builtin_flags(builtin: Model | None) -> dict:
    return {k: getattr(builtin, k) for k in ("has_index", "always_on", "duck")} if builtin else {}


def from_catalogue(entry: dict) -> Model:
    c = catalogue.common(entry)
    mode = catalogue.get_choice(entry, "mode", ("v2", "v3"), "v2")
    builtin = BY_VP.get((c["vid"], c["pid"]))
    return Model(
        c["name"], pid=c["pid"], vid=c["vid"], tokens=c["tokens"], mode=mode,
        bands=catalogue.get_int(entry, "bands", 1, 32, builtin.bands if builtin else 8),
        types=builtin.types if builtin else ALL_TYPES,
        gain=catalogue.get_range(entry, "gain", -30.0, 30.0, builtin.gain if builtin else (-12.0, 12.0)),
        q=catalogue.get_range(entry, "q", 0.05, 128.0, builtin.q if builtin else (0.1, 10.0)),
        preamp=catalogue.get_range(entry, "preamp", -80.0, 30.0, builtin.preamp if builtin else (-24.0, 0.0), allow_equal=True),
        has_preamp=catalogue.get_bool(entry, "has_preamp", builtin.has_preamp if builtin else True),
        peq_index=catalogue.get_int(entry, "peq_index", 0, 255, builtin.peq_index if builtin else 7),
        payload_offset=catalogue.get_int(entry, "payload_offset", 0, 64, builtin.payload_offset if builtin else 0),
        commit_cmd=entry.get("commit_cmd", builtin.commit_cmd if builtin else None),
        report_id=catalogue.get_int(entry, "report_id", 0, 255, REPORT_ID),
        **_builtin_flags(builtin), verified=c["verified"], note=c["note"] or _UNVERIFIED,
    )


def from_spec(spec, entry: dict) -> Model:
    devspec.require_types(spec, TYPE_CODES)
    mode = catalogue.get_choice(entry, "mode", ("v2", "v3"), "v2")
    builtin = BY_VP.get((spec.vid, spec.pid))
    has_preamp = not spec.quirks.get("no_preamp", False) and (spec.preamp[0] != 0.0 or spec.preamp[1] != 0.0)
    return Model(
        spec.name, pid=spec.pid, vid=spec.vid, tokens=spec.tokens, mode=mode, bands=spec.bands,
        types=spec.filters, gain=spec.gain, q=spec.q, preamp=spec.preamp, has_preamp=has_preamp,
        peq_index=catalogue.get_int(entry, "peq_index", 0, 255, builtin.peq_index if builtin else (7 if mode == "v2" else 0)),
        payload_offset=catalogue.get_int(entry, "payload_offset", 0, 64, builtin.payload_offset if builtin else 0),
        commit_cmd=entry.get("commit_cmd", builtin.commit_cmd if builtin else None),
        report_id=catalogue.get_int(entry, "report_id", 0, 255, REPORT_ID),
        **_builtin_flags(builtin), verified=spec.verified, note=spec.note or _UNVERIFIED, spec=spec,
    )


def match(c: UsbCandidate) -> DeviceInfo | None:
    cat = catalogue.match(FAMILY, c)
    if cat is not None:
        return _info(c, cat)
    m = BY_VP.get((c.vid, c.pid))
    if m is not None:
        return _info(c, m)
    return None


class MoondropDriver(Driver):
    """HID driver for Moondrop FreeDSP v2 (`bt`) and Param-Only v3 (`Mm`/`uo`) USB DACs & DSP IEMs."""

    def _report_id(self) -> int:
        return int(self.info.params.get("report_id", REPORT_ID))

    def _mode(self) -> str:
        return str(self.info.params.get("mode", "v2"))

    def _send(self, op: int, cmd: int, payload: bytes = b"") -> None:
        pkt = bytes([op, cmd, len(payload)]) + payload
        self.transport.write(self._report_id(), pkt)

    def _drain(self) -> None:
        for _ in range(32):
            if self.transport.read(0) is None:
                break

    def _query(self, op: int, cmd: int, payload: bytes = b"") -> bytes:
        self._drain()
        self._send(op, cmd, payload)
        deadline = time.monotonic() + READ_TIMEOUT_MS / 1000.0
        while time.monotonic() < deadline:
            rem = max(50, int((deadline - time.monotonic()) * 1000))
            got = self.transport.read(rem)
            if got is None:
                break
            _rid, data = got
            if len(data) >= 3 and data[1] == cmd:
                return data
        raise DeviceTimeout(f"No reply from {self.info.model} for command 0x{cmd:02X}.")

    def read_slot(self) -> int | None:
        peq_idx = int(self.info.params.get("peq_index", 7))
        if not self.info.params.get("has_index", True):
            return peq_idx
        try:
            data = self._query(OP_READ, CMD_EQ_ACTIVE)
        except DeviceTimeout:
            return None     # not known: a write then selects its slot before the backup is read
        return int(data[3]) if len(data) > 3 else None

    def read_eq(self) -> HwEq:
        mode = self._mode()
        offset = int(self.info.params.get("payload_offset", 0))
        read_off = 27 if mode == "v2" else (7 + offset)
        n_bands = self.info.profile.max_bands
        bands = []
        for idx in range(n_bands):
            data = self._query(OP_READ, CMD_EQ_UPDATE, bytes([0, idx]))
            if len(data) < read_off + 7:
                raise DeviceProtocolError(f"Short Moondrop band {idx} reply ({len(data)} bytes).")
            freq = float(struct.unpack_from("<H", data, read_off)[0])
            q = struct.unpack_from("<h", data, read_off + 2)[0] / SCALE
            gain = struct.unpack_from("<h", data, read_off + 4)[0] / SCALE
            code = data[read_off + 6]
            if code != 0 and freq > 0:
                if code not in CODE_TYPES:
                    raise DeviceProtocolError(f"The device reported an unknown filter type code {code}.")
                ftype = CODE_TYPES[code]
                b = HwBand(ftype, freq, gain, q if q > 0 else 1.0, True)
                bands.append(devspec.decode_band(self.info, b))
            time.sleep(WAIT_OP_S)

        pregain = 0.0
        if self.info.params.get("has_preamp", True):
            pg = self._query(OP_READ, CMD_PRE_GAIN)     # never a made-up 0 dB: it would be backed up as the real one
            if len(pg) < 5:
                raise DeviceProtocolError(f"The {self.info.model} didn't say what its pre-gain is.")
            pregain = struct.unpack_from("<h", pg, 3)[0] / SCALE
        return HwEq(tuple(bands), pregain)

    def check_restorable(self, eq: HwEq) -> None:
        sent = self.info.params.get("has_preamp", True) and self.info.params.get("preamp_writable", True)
        devspec.check_wire(self.info, eq, TYPE_CODES, gain=WIRE, q=(0.0, WIRE[1]), fc=(1.0, 65535.0),
                           pregain=WIRE if sent else None)

    def write_eq(self, eq: HwEq, slot: int) -> None:
        if self.restoring:
            self.check_restorable(eq)
        else:
            devspec.check_limits(self.info, eq)
        mode = self._mode()
        offset = int(self.info.params.get("payload_offset", 0))
        peq_idx = int(self.info.params.get("peq_index", slot))
        n_bands = self.info.profile.max_bands
        pacing = self.info.params.get("write_pacing_s", WAIT_PEQ_WRITE_S)

        active = [b for b in eq.bands if b.enabled][:n_bands]
        padded = active + [HwBand("PK", 1000.0, 0.0, 1.0, False)] * (n_bands - len(active))

        has_preamp = self.info.params.get("has_preamp", True) and self.info.params.get("preamp_writable", True)
        if has_preamp and self.info.params.get("duck"):
            self._send(OP_WRITE, CMD_PRE_GAIN, struct.pack("<h", int(DUCK_DB * SCALE)))
            time.sleep(WAIT_OP_S)

        for idx, band in enumerate(padded):
            if band.enabled:
                b = devspec.encode_band(self.info, band)
                code = TYPE_CODES.get(b.type, 2)
                freq_i = max(1, min(65535, int(round(b.fc))))
                q_i = int(round(b.q * SCALE))
                g_i = int(round(b.gain * SCALE))
            else:
                code, freq_i, q_i, g_i = 0, 1000, int(SCALE), 0
                b = band

            if mode == "v2":
                coeffs = _biquad_q30_bytes(freq_i, g_i / SCALE, q_i / SCALE, b.type if band.enabled else "DISABLED")
                body = bytes([0, idx, 0, 0]) + coeffs + struct.pack("<HhhBB", freq_i, q_i, g_i, code, 0) + bytes([peq_idx])
            else:
                body = bytes([0, idx, 0, 0]) + (b"\x00" * offset) + struct.pack("<HhhB", freq_i, q_i, g_i, code)
            self._send(OP_WRITE, CMD_EQ_UPDATE, body)
            if pacing > 0:
                time.sleep(pacing)

        # Commit / enable
        commit_cmd = self.info.params.get("commit_cmd")
        if commit_cmd is not None:
            self._send(OP_WRITE, int(commit_cmd))
        elif mode == "v2":
            self._send(OP_WRITE, CMD_EQ_COEFF, bytes([0, 0, 0xFF, 0xFF]))
        time.sleep(WAIT_OP_S)

        if has_preamp:
            pg_i = int(round(eq.pregain * SCALE))
            self._send(OP_WRITE, CMD_PRE_GAIN, struct.pack("<h", pg_i))
            time.sleep(WAIT_OP_S)
            self._send(OP_WRITE, CMD_OFFSET_SAVE_FLASH)
            time.sleep(WAIT_FLASH_S)

        if self.info.params.get("has_index", True):
            self._send(OP_WRITE, CMD_EQ_ACTIVE, bytes([peq_idx]))
            time.sleep(WAIT_WRITE_EQ_S)
        self._send(OP_WRITE, CMD_EQ_SAVE_FLASH)     # every model: without it the EQ is gone when it is unplugged
        time.sleep(WAIT_FLASH_S)

    def select_slot(self, slot: int) -> None:
        if self.info.params.get("has_index", True):
            self._send(OP_WRITE, CMD_EQ_ACTIVE, bytes([int(slot)]))
            time.sleep(WAIT_WRITE_EQ_S)

    def set_enabled(self, on: bool) -> None:
        if not self.info.params.get("always_on"):
            target = int(self.info.params.get("peq_index", 7)) if on else 0
            self._send(OP_WRITE, CMD_EQ_ACTIVE, bytes([target]))
            time.sleep(WAIT_WRITE_EQ_S)
        else:
            raise DeviceUnsupported(f"{self.info.model} is always in PEQ mode.")


DRIVER = MoondropDriver
