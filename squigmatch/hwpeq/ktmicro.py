"""KT Micro USB HID PEQ (Kiwi Ears Allegro/Chorus/S-Link, Tanchjim One/Bunny/Fission, JCally KT02H20, Chu2 DSP ...).

Ported from devicePEQ by Jerome O'Flaherty (0BSD); see docs/device-protocols-research.md section 3a.

Report id 0x4B, every packet 10 bytes after the id: [reg, 0, 0, 0, op, 0, d0, d1, d2, d3]
op R 0x52 (read), W 0x57 (write), S 0x53 (commit). Replies echo reg at [0] and op at [4], so they're matched by
(reg, op).

    gain/freq register   d0..d1 = gain x 10 s16 LE, d2..d3 = freq u16 LE (half the frequency when compensate2X)
    Q/type register      d0..d1 = Q x 1000 u16 LE, d2 = type (0 PK, 3 LSC, 4 HSC)
    slot register 0x24   d0 = 0x03 custom/enabled, 0x02 EQ off
    pre-gain register 0x66  int8 dB in d0, only on models that have no internal pre-gain

Band i is at base + 2i (gain/freq) and base + 2i + 1 (Q/type) with base 0x26, unless a model gives an explicit
register table. Writes are fire-and-forget (many parts send no ACK): they are verified by reading back, which
service.write_with_backup does. After the writes a commit is sent. The JM12, Allegro Mini, AD1, AD1 Pro and CHU II
drop off USB for 1 to 1.5 s after it, so the driver waits a second and then opens a new connection.
"""
from __future__ import annotations

import math
import time
from dataclasses import dataclass

from ..devices import DeviceProfile
from . import catalogue, devspec
from .discovery import UsbCandidate
from .driver import Driver
from .model import (DeviceError, DeviceInfo, DeviceProtocolError, DeviceRestarting, DeviceTimeout, DeviceUnsupported,
                    HwBand, HwEq, Slot, device_key)
from .registry import unsupported

FAMILY = "ktmicro"
KT_VID = 0x31B2
REPORT_ID = 0x4B

OP_READ, OP_WRITE, OP_SAVE = 0x52, 0x57, 0x53
REG_SLOT, REG_PREGAIN, BASE_REG = 0x24, 0x66, 0x26
SLOT_ON, SLOT_OFF = 0x03, 0x02

TYPE_CODES = {"PK": 0, "LSC": 3, "HSC": 4}
CODE_TYPES = {v: k for k, v in TYPE_CODES.items()}

WAIT_COMMIT = 1.0
WAIT_SLOT = 0.1
# Measured to answer with the new values before they are saved, so a bad write can be stopped in time.
READS_BEFORE_SAVE = ("JCally JM12",)
REOPEN_TIMEOUT_MS = 6000   # a KT Micro dongle is back on USB 1 to 1.5 s after a save
WAIT_SETTLE = 0.5   # after the commit and slot select: the chip is still saving and ignores reads for a moment
READ_RETRIES = 1    # a read nobody answered is sent once more before giving up
READ_TIMEOUT_MS = 1000
MAX_PUMPS = 64


def _clamp_int(v: float, lo: int, hi: int) -> int:
    return max(lo, min(hi, int(round(v))))


def packet(reg: int, op: int, d: bytes = b"") -> bytes:
    return bytes([reg, 0, 0, 0, op, 0]) + bytes(d).ljust(4, b"\x00")[:4]


def commit_packet() -> bytes:
    return packet(0, OP_SAVE)


def encode_gain_freq(gain: float, fc: float, compensate2x: bool = False) -> bytes:
    f = fc / 2 if compensate2x else fc
    return (_clamp_int(gain * 10, -32768, 32767).to_bytes(2, "little", signed=True)
            + _clamp_int(f, 0, 65535).to_bytes(2, "little"))


def encode_q_type(q: float, type_: str) -> bytes:
    return _clamp_int(q * 1000, 0, 65535).to_bytes(2, "little") + bytes([TYPE_CODES[type_], 0])


def decode_gain_freq(d: bytes, compensate2x: bool = False) -> tuple[float, float]:
    gain = int.from_bytes(d[0:2], "little", signed=True) / 10
    fc = float(int.from_bytes(d[2:4], "little"))
    return gain, fc * 2 if compensate2x else fc


def decode_q_type(d: bytes) -> tuple[float, str]:
    if d[2] not in CODE_TYPES:
        raise DeviceProtocolError(f"The device reported an unknown filter type code {d[2]}.")
    q = int.from_bytes(d[0:2], "little") / 1000
    return (q if q > 0 else 1.0), CODE_TYPES[d[2]]


def pad_band() -> HwBand:
    return HwBand("PK", 1000.0, 0.0, 1.0)


# ---------------------------------------------------------------------------------------------- models
PK = ("PK",)
SHELVES = ("PK", "LSC", "HSC")


@dataclass(frozen=True)
class Model:
    name: str
    pids: tuple
    bands: int = 5
    types: tuple = SHELVES
    gain: tuple = (-12.0, 12.0)
    q: tuple = (0.1, 5.0)
    regs: tuple | None = None        # explicit ((gain/freq reg, Q/type reg), ...) per band; None = base layout
    base: int = BASE_REG
    compensate2x: bool = False       # older chips store half the frequency
    pregain_reg: bool = False        # no internal pre-gain: write it to 0x66
    pregain: tuple = (0.0, 0.0)
    shelf_gain: tuple | None = None  # shelves may have a narrower gain range than peaks (JM12: +-6 dB)
    shelf_q: tuple | None = None     # and a narrower Q range (JM12: 0.7-1.0)
    freq: tuple = (20.0, 20000.0)
    vid: int | None = None           # None = KT_VID
    verified: bool = False           # real capture exists in devicePEQ
    tokens: tuple = ()               # upper-case words of the product name this variant needs
    blocked: str = ""                # non-empty: listed but not written to, with this reason
    note: str = ""
    spec: object = None              # schema 2: the devspec.Spec (limits, filter types, quirks such as freq_scale)

    def band_regs(self, i: int) -> tuple[int, int]:
        if self.regs is not None:
            return self.regs[i]
        return self.base + 2 * i, self.base + 2 * i + 1


_UNCONFIRMED = "Band registers and filter types for this model haven't been confirmed on hardware. Every write is read back."

# Order matters: a variant with tokens comes before the plain entry sharing its pid.
MODELS = (
    # JM12 (the chip reports KT02H20): five bands, no pre-gain register (0x66 is never written), shelves limited to
    # +-6 dB and Q 0.7-1.0, and the frequency is stored halved. Its AD1 sibling (3302:20E3) speaks the same protocol.
    Model("JCally JM12", (0x0111,), bands=5, types=SHELVES, q=(0.2, 10.0), shelf_gain=(-6.0, 6.0),
          shelf_q=(0.7, 1.0), compensate2x=True, verified=True, tokens=("KT02H20",),
          note="Five bands. Peaks go up to 12 dB, shelves up to 6 dB. It has no pre-gain."),
    Model("Kiwi Ears AD1", (0x20E3,), bands=5, types=SHELVES, q=(0.2, 10.0), shelf_gain=(-6.0, 6.0),
          shelf_q=(0.7, 1.0), compensate2x=True, vid=0x3302,
          note="Five bands. Peaks go up to 12 dB, shelves up to 6 dB. It has no pre-gain."),
    Model("Kiwi Ears Allegro Mini", (0x0111,), bands=5, types=PK, q=(0.1, 10.0), freq=(40.0, 20000.0),
          compensate2x=True, tokens=("ALLEGRO MINI",), note="Five peaking bands. It has no pre-gain."),
    # Some devices with this id store half of every frequency and some may not: a wrong guess puts each band an
    # octave off, and reading back can't show it.
    Model("KT Micro 0111 (Allegro Pro / One DSP)", (0x0111,),
          blocked="It isn't known yet how this model stores frequencies, so SquigMatch can't change its EQ safely."),
    Model("Moondrop CHU II DSP", (0x0113,), bands=5, types=SHELVES, q=(0.1, 10.0), shelf_gain=(-6.0, 6.0),
          shelf_q=(0.7, 1.0), freq=(10.0, 20000.0), verified=True, note="Five bands, no pre-gain."),
    Model("Moondrop Old Fashioned", (0x0122,), bands=5, types=PK, gain=(-12.0, 3.0), q=(0.2, 10.0),
          vid=0x35D8, note="Five peaking bands, no pre-gain (from Moondrop Hub `sd` KT Micro class)."),
    Model("Tanchjim Bunny", (0x1112,), verified=True),
    Model("Tanchjim Fission", (0x1119,), verified=True),
    # Explicit tables: the research doc lists only four pairs of the table, so these two aren't written to yet.
    Model("Kiwi Ears Chorus", (0x1132,), bands=4, regs=((0x35, 0x36), (0x39, 0x3A), (0x3B, 0x3C), (0x3D, 0x3F)),
          blocked="This model's register table is only partly documented, so it is not written to yet.",
          note=_UNCONFIRMED),
    Model("Kiwi Ears S-Link", (0x3016,), bands=4, regs=((0x35, 0x36), (0x39, 0x3A), (0x3B, 0x3C), (0x3D, 0x3F)),
          blocked="This model's register table is only partly documented, so it is not written to yet.",
          note=_UNCONFIRMED),
)


def _find_model(c: UsbCandidate) -> Model | None:
    up = c.product.upper()
    cands = [m for m in MODELS if c.pid in m.pids and (m.vid or KT_VID) == c.vid]
    for m in cands:
        if m.tokens and any(t in up or (t == "KT02H20" and "JCALLY" in up) for t in m.tokens):
            return m
    return next((m for m in cands if not m.tokens), None)


def _info(c: UsbCandidate, m: Model) -> DeviceInfo:
    note = m.note
    if not m.verified and not m.blocked and note != _UNCONFIRMED:
        note = (note + " " if note else "") + _UNCONFIRMED
    profile = DeviceProfile(m.name, max_bands=m.bands, gain_min=m.gain[0], gain_max=m.gain[1], q_min=m.q[0],
                            q_max=m.q[1], fc_min=m.freq[0], fc_max=m.freq[1], shelves="LSC" in m.types, fc_step=1.0,
                            gain_step=0.1, q_step=0.01, verified=m.verified, note=note,
                            shelf_gain_min=None if m.shelf_gain is None else m.shelf_gain[0],
                            shelf_gain_max=None if m.shelf_gain is None else m.shelf_gain[1],
                            shelf_q_min=None if m.shelf_q is None else m.shelf_q[0],
                            shelf_q_max=None if m.shelf_q is None else m.shelf_q[1])
    info = DeviceInfo(key=device_key(c.vid, c.pid, c.serial, c.product), vid=c.vid, pid=c.pid, product=c.product,
                      family=FAMILY, model=m.name, profile=profile, types=m.types,
                      slots=(Slot(SLOT_ON, "Custom", True),), disabled_slot=SLOT_OFF, pregain_range=m.pregain,
                      note=note, params={"model": m, "pregain_step": 1.0})
    return devspec.apply(info, m.spec) if m.spec is not None else info


def from_spec(spec, entry: dict) -> Model:
    """A schema-2 entry as a Model. The frequency compensation of the older chips is the `freq_scale` quirk
    (0.5 = v1's compensate2x); the register layout comes from the entry. ValueError when it isn't valid."""
    devspec.require_types(spec, TYPE_CODES)
    bands = spec.bands
    if bands > 10:
        raise ValueError("ktmicro holds at most 10 bands")
    base = catalogue.get_int(entry, "base", 0, 255, BASE_REG)
    regs = entry.get("regs")
    if regs is None:
        if base + 2 * bands > 256:
            raise ValueError("'base' leaves no room for that many bands")
    else:
        if (not isinstance(regs, list) or len(regs) != bands
                or not all(isinstance(r, list) and len(r) == 2 and all(catalogue._is_int(x) and 0 <= x <= 255 for x in r)
                           for r in regs)):
            raise ValueError("'regs' must be one [reg, reg] pair per band, each 0-255, or null")
        regs = tuple((r[0], r[1]) for r in regs)
    pregain_reg = catalogue.get_bool(entry, "pregain_reg", False)
    if pregain_reg and spec.quirks.get("no_preamp"):
        raise ValueError("'pregain_reg' and the no_preamp quirk contradict each other")
    if spec.preamp != (0.0, 0.0) and spec.preamp_writable:
        if not pregain_reg:
            raise ValueError("a writable 'preamp' range needs 'pregain_reg': without it the pre-gain is never sent")
        if spec.preamp_step != 1.0:
            raise ValueError("ktmicro writes the pre-gain in whole dB: 'preamp_step' must be 1.0")
    if catalogue.get_bool(entry, "compensate2x", False) and "freq_scale" in spec.quirks:
        raise ValueError("'compensate2x' and 'freq_scale' cannot both be set")
    return Model(spec.name, (spec.pid,), bands=bands, types=tuple(spec.filters), gain=spec.gain, q=spec.q, regs=regs,
                 base=base, pregain_reg=pregain_reg, pregain=spec.preamp, verified=spec.verified, tokens=spec.tokens,
                 note=spec.note, spec=spec)


def from_catalogue(entry: dict) -> Model:
    """A catalogue entry as a Model. ValueError with the reason when it isn't valid."""
    c = catalogue.common(entry)
    bands = catalogue.get_int(entry, "bands", 1, 10, 5)
    base = catalogue.get_int(entry, "base", 0, 255, BASE_REG)
    regs = entry.get("regs")
    if regs is None:
        if base + 2 * bands > 256:
            raise ValueError("'base' leaves no room for that many bands")
    else:
        if (not isinstance(regs, list) or len(regs) != bands
                or not all(isinstance(r, list) and len(r) == 2 and all(catalogue._is_int(x) and 0 <= x <= 255 for x in r)
                           for r in regs)):
            raise ValueError("'regs' must be one [reg, reg] pair per band, each 0-255, or null")
        regs = tuple((r[0], r[1]) for r in regs)
    types = {"PK": PK, "SHELVES": SHELVES}[catalogue.get_choice(entry, "types", ("PK", "SHELVES"), "SHELVES")]
    return Model(c["name"], (c["pid"],), bands=bands, types=types,
                 gain=catalogue.get_range(entry, "gain", -24.0, 24.0, (-12.0, 12.0)),
                 q=catalogue.get_range(entry, "q", 0.01, 50.0, (0.1, 5.0)), regs=regs, base=base,
                 compensate2x=catalogue.get_bool(entry, "compensate2x", False),
                 pregain_reg=catalogue.get_bool(entry, "pregain_reg", False),
                 pregain=catalogue.get_range(entry, "pregain", -24.0, 24.0, (0.0, 0.0)) if "pregain" in entry
                 else (0.0, 0.0), verified=c["verified"], tokens=c["tokens"], note=c["note"])


def match(c: UsbCandidate) -> DeviceInfo | None:
    """Registry hook: a KT Micro device from the catalogue or the table, or None when it isn't one."""
    m = catalogue.match(FAMILY, c)
    if m is None:
        m = _find_model(c)   # by (vid, pid): KT_VID unless the model names another vendor id
    if m is None:
        return None
    if m.blocked:
        return unsupported(c, m.name, m.blocked, audio=True)
    return _info(c, m)


# ---------------------------------------------------------------------------------------------- driver
class KtMicroDriver(Driver):
    def __init__(self, info: DeviceInfo, transport, sleep=time.sleep, timeout_ms: int = READ_TIMEOUT_MS):
        super().__init__(info, transport)
        self._sleep = sleep
        self._timeout_ms = timeout_ms
        self._m: Model = info.params["model"]
        # Prevent multiplicative double scaling if a model has both compensate2x and a schema-2 freq_scale quirk.
        self._compensate2x = bool(self._m.compensate2x and "freq_scale" not in devspec.quirks_of(info))
        self._got: dict = {}

    # -- plumbing
    def _send(self, pkt: bytes) -> None:
        self.transport.write(REPORT_ID, pkt)

    def _drain(self) -> None:
        for _ in range(MAX_PUMPS):
            if self.transport.read(0) is None:
                break
        self._got.clear()

    def _read_reg(self, reg: int, what: str) -> bytes:
        """The 4 data bytes of register `reg`. A request that gets no answer is sent again (READ_RETRIES times):
        right after a save the chip can swallow the first read and answer the next, which is how a write that
        worked used to be reported as "didn't answer (band 1)". A device that is gone still times out."""
        req = packet(reg, OP_READ, bytes([SLOT_ON]) if reg == REG_SLOT else b"")
        for attempt in range(READ_RETRIES + 1):
            self._send(req)
            for _ in range(MAX_PUMPS):
                if (reg, OP_READ) in self._got:
                    return self._got.pop((reg, OP_READ))
                r = self.transport.read(self._timeout_ms)
                if r is None:
                    break
                d = r[1]
                if len(d) >= 10:
                    self._got[(d[0], d[4])] = bytes(d[6:10])
            else:
                raise DeviceTimeout(f"{self.info.model} kept sending unrelated data while waiting for {what}.")
            if (reg, OP_READ) in self._got:
                return self._got.pop((reg, OP_READ))
        raise DeviceTimeout(f"{self.info.model} didn't answer ({what}). Is it still plugged in, and not in "
                            "use by another program?")

    # -- reading
    def read_slot(self) -> int | None:
        self._drain()
        return self._read_reg(REG_SLOT, "active slot")[0]

    def read_eq(self) -> HwEq:
        m = self._m
        self._drain()
        bands = []
        for i in range(m.bands):
            gf_reg, qt_reg = m.band_regs(i)
            gain, fc = decode_gain_freq(self._read_reg(gf_reg, f"band {i + 1}"), self._compensate2x)
            q, type_ = decode_q_type(self._read_reg(qt_reg, f"band {i + 1}"))
            bands.append(devspec.decode_band(self.info, HwBand(type_, fc, gain, q)))
        wire_pad = devspec.encode_band(self.info, pad_band())
        pad_gain, pad_fc = decode_gain_freq(
            encode_gain_freq(wire_pad.gain, wire_pad.fc, self._compensate2x), self._compensate2x
        )
        pad_q, pad_type = decode_q_type(encode_q_type(wire_pad.q, wire_pad.type))
        pad = devspec.decode_band(self.info, HwBand(pad_type, pad_fc, pad_gain, pad_q))
        while bands and bands[-1] == pad:
            bands.pop()
        pregain = 0.0
        if m.pregain_reg:
            b = self._read_reg(REG_PREGAIN, "pre-gain")[0]
            pregain = float(b - 256 if b > 127 else b)
        return HwEq(tuple(bands), pregain)

    # -- writing
    def _check(self, eq: HwEq, slot: int) -> None:
        info = self.info
        if slot != SLOT_ON:
            raise DeviceUnsupported(f"{info.model} has one slot ({SLOT_ON}, Custom); slot {slot} can't be written.")
        if self.restoring:
            self.check_restorable(eq)
        else:
            devspec.check_limits(info, eq)

    def check_restorable(self, eq: HwEq) -> None:
        devspec.check_wire(self.info, eq, TYPE_CODES, gain=(-3276.8, 3276.7), q=(0.0, 65.535),
                           fc=(0.0, 65535.0 * (2 if self._compensate2x else 1)),
                           pregain=(-128.0, 127.0) if self._m.pregain_reg else None)

    def write_eq(self, eq: HwEq, slot: int) -> None:
        self._check(eq, slot)
        m = self._m
        bands = list(eq.bands) + [pad_band()] * (m.bands - len(eq.bands))
        packets = []
        for i, b in enumerate(bands):
            b = devspec.encode_band(self.info, b)   # quirks: freq_scale, shelf/peak Q ...
            gf_reg, qt_reg = m.band_regs(i)
            gain = b.gain if b.enabled else 0.0  # a disabled band is sent as 0 dB
            packets.append(packet(gf_reg, OP_WRITE, encode_gain_freq(gain, b.fc, self._compensate2x)))
            packets.append(packet(qt_reg, OP_WRITE, encode_q_type(b.q, b.type)))
        if m.pregain_reg:
            # whole dB, rounded down (more attenuation, never less), like walkplay
            packets.append(packet(REG_PREGAIN, OP_WRITE,
                                  bytes([_clamp_int(math.floor(eq.pregain + 1e-9), -128, 127) & 0xFF])))
        self._drain()
        pace = devspec.pacing_s(self.info)
        for pkt in packets:  # no ACK is waited for; service.write_with_backup verifies by reading back
            self._send(pkt)
            if pace:
                self._sleep(pace)
        if self.info.model in READS_BEFORE_SAVE:
            self._sleep(WAIT_SETTLE)
            self._check_registers(packets)
        self._send(commit_packet())
        self._sleep(WAIT_COMMIT)
        self._reconnect()
        self.select_slot(slot)
        self._sleep(WAIT_SETTLE)

    def _check_registers(self, packets) -> None:
        """Before the save: does the device hold what was sent? Nothing is stored for good when it doesn't."""
        m = self._m
        sent = {p[0]: p[6:10] for p in packets}
        decode = {}
        for i in range(m.bands):
            gf_reg, qt_reg = m.band_regs(i)
            decode[gf_reg] = (i, decode_gain_freq)
            decode[qt_reg] = (i, decode_q_type)
        for reg, (i, fn) in decode.items():
            what = f"band {i + 1}"
            if fn(self._read_reg(reg, what)) != fn(sent[reg]):
                raise DeviceError(f"{self.info.model} didn't take {what}, so the EQ was not saved on it. Try again.")

    def _reconnect(self) -> None:
        """A save restarts these devices: the old connection is dead, so a new one is opened."""
        reopen = getattr(self.transport, "reopen", None)
        if reopen is None:
            return
        if not reopen(REOPEN_TIMEOUT_MS):
            raise DeviceRestarting(f"The EQ was sent and saved. {self.info.model} restarts after a save and isn't back "
                                   "yet. Read it again to check the EQ. If it doesn't show up, unplug it and plug it "
                                   "back in.")
        self._got.clear()

    def select_slot(self, slot: int) -> None:
        if slot != SLOT_ON:
            raise DeviceUnsupported(f"{self.info.model} has no slot {slot}.")
        self._send(packet(REG_SLOT, OP_WRITE, bytes([SLOT_ON])))
        self._sleep(WAIT_SLOT)

    def set_enabled(self, on: bool) -> None:
        self._send(packet(REG_SLOT, OP_WRITE, bytes([SLOT_ON if on else SLOT_OFF])))
        self._sleep(WAIT_SLOT)


DRIVER = KtMicroDriver
