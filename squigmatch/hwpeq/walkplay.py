"""WalkPlay-chip USB HID PEQ (Moondrop, CrinEar Protocol Max, EPZ TP13/TP35, Tanchjim, NiceHCK, Truthear KeyX ...).

Ported from devicePEQ by Jerome O'Flaherty (0BSD); see docs/device-protocols-research.md section 2. Nothing from
WalkPlay's own web app is copied.

Report id 0x4B. Payloads (after the id), READ = 0x80, WRITE = 0x01:

    band write   01 09 18 00 idx 00 00 <5 x int32 LE biquad> freq u16 LE, Q*256 u16 LE, gain*256 s16 LE, type, 00, slot, 00
    band read    80 09 00 00 idx 00   -> reply idx d[4], freq d[27..28], Q d[29..30], gain d[31..32], type d[33], slot d[35]
    pregain      01 03 02 00 <int8 dB>   /  80 03 00 -> int8 at d[4]
    temp write   01 0A 04 00 00 FF FF 00
    flash        01 01 01 00        enable + slot: 01 01 <en> <slot> 00
    DAC          01 11 01 <1..5> (filter)    01 19 01 <0|1> (gain mode)

Commands 0x05 (erase flash) and 0x17 (restore factory) are never sent: the driver refuses to (FORBIDDEN_CMDS).
Not done: the SchemeNo11 frequency compensation (firmware realises frequencies ~2.3% low). Replies are matched by
(command, band index), never by order.
"""
from __future__ import annotations

import math
import time
from dataclasses import dataclass

import numpy as np

from .. import dsp
from ..devices import DeviceProfile
from . import catalogue, devspec
from .discovery import UsbCandidate
from .driver import Driver
from .model import (DeviceInfo, DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq, Slot,
                    device_key)
from .registry import unsupported

FAMILY = "walkplay"
REPORT_ID = 0x4B
READ, WRITE = 0x80, 0x01

CMD_FLASH, CMD_PREGAIN, CMD_BAND, CMD_TEMP_WRITE = 0x01, 0x03, 0x09, 0x0A
CMD_FILTER, CMD_GAIN_MODE = 0x11, 0x19
# erase flash, restore factory (0x16 on some chips): they also reset the DAC's settings
FORBIDDEN_CMDS = frozenset({0x05, 0x16, 0x17})

WALKPLAY_VIDS = (0x0104, 0x011B, 0x011D, 0x0661, 0x0663, 0x0666, 0x0762, 0x0909, 0x0C3C, 0x0D8C, 0x2FC6, 0x3302,
                 0x34BE, 0x35D8, 0x36A7, 0x373B, 0x60C1, 0x60E1, 0xB445, 0xB44D)

TYPE_CODES = {"LSC": 1, "PK": 2, "HSC": 3, "LPQ": 4, "HPQ": 5}
CODE_TYPES = {v: k for k, v in TYPE_CODES.items()}
DSP_CODES = {"PK": 0, "LSC": 1, "HSC": 2}

FS = 96000.0
CUSTOM_SLOT = 101
FREQ_RANGE = (10, 24000)  # anything outside this in a band reply is junk

WAIT_WRITE = 0.04    # between band writes (20 ms occasionally drops a band on TTGK TE-C / Black Pearl v1)
WAIT_READ = 0.05     # between band reads
WAIT_BANDS = 0.1     # after the last band, before pregain/TEMP_WRITE
WAIT_APPLY = 0.05    # TEMP_WRITE -> FLASH
WAIT_DAC = 0.7       # the codec drops HID writes for ~600-700 ms after a DAC setting write
WAIT_SETTLE = 0.5    # after FLASH + enable: the chip is still saving and can ignore the first read-back request
READ_RETRIES = 1     # an unanswered read is sent once more before giving up (a TTGK TE-C reported a write that
                     # worked as "didn't answer (band 1)"; re-reading a second later showed the new EQ)
READ_TIMEOUT_MS = 1000
MAX_PUMPS = 64

DAC_FILTERS = {1: "FAST-LL", 2: "FAST-PC", 3: "SLOW-LL", 4: "SLOW-PC", 5: "NON-OS"}


# ---------------------------------------------------------------------------------------------- encoding
def _clamp_int(v: float, lo: int, hi: int) -> int:
    return max(lo, min(hi, int(round(v))))


def _clamp_fc(fc: float, fs: float) -> float:
    return min(max(fc, 1.0), fs / 2 - 1.0)


def biquad_ints(type_: str, fc: float, gain: float, q: float, fs: float = FS) -> bytes:
    """The 20 biquad bytes: b0, b1, b2, -a1, -a2 divided by a0, x 2^30, int32 LE (RBJ cookbook at `fs`, 96 kHz
    unless the device's `fs_hz` quirk says otherwise: the Protocol Micro and Echo-A run at 93 750 Hz)."""
    fc = _clamp_fc(fc, fs)
    q = max(q, 0.01)
    if type_ in DSP_CODES:
        b0, b1, b2, a0, a1, a2 = (float(np.asarray(x)) for x in dsp.biquad_coeffs(fc, gain, q, DSP_CODES[type_], fs))
    else:
        w0 = 2.0 * math.pi * fc / fs
        cw, alpha = math.cos(w0), math.sin(w0) / (2.0 * q)
        a0, a1, a2 = 1.0 + alpha, -2.0 * cw, 1.0 - alpha
        if type_ == "LPQ":
            b0, b1, b2 = (1.0 - cw) / 2.0, 1.0 - cw, (1.0 - cw) / 2.0
        else:  # HPQ
            b0, b1, b2 = (1.0 + cw) / 2.0, -(1.0 + cw), (1.0 + cw) / 2.0
    vals = (b0 / a0, b1 / a0, b2 / a0, -a1 / a0, -a2 / a0)
    return b"".join(_clamp_int(v * (1 << 30), -(1 << 31), (1 << 31) - 1).to_bytes(4, "little", signed=True)
                    for v in vals)


def band_payload(idx: int, band: HwBand, slot: int = CUSTOM_SLOT, fs: float = FS) -> bytes:
    """The 37-byte band write. A disabled band is sent as 0 dB: the old gain would stay active otherwise."""
    gain = band.gain if band.enabled else 0.0
    fc = _clamp_fc(band.fc, fs)
    return (bytes([WRITE, CMD_BAND, 0x18, 0x00, idx, 0x00, 0x00]) + biquad_ints(band.type, fc, gain, band.q, fs)
            + _clamp_int(fc, 0, 65535).to_bytes(2, "little")
            + _clamp_int(band.q * 256, 0, 65535).to_bytes(2, "little")
            + _clamp_int(gain * 256, -32768, 32767).to_bytes(2, "little", signed=True)
            + bytes([TYPE_CODES[band.type], 0x00, slot & 0xFF, 0x00]))


def band_read_payload(idx: int) -> bytes:
    return bytes([READ, CMD_BAND, 0x00, 0x00, idx, 0x00])


def pregain_payload(db: float) -> bytes:
    # Whole dB, rounded DOWN (more attenuation): rounding up could bring back the clipping the pre-gain removes.
    return bytes([WRITE, CMD_PREGAIN, 0x02, 0x00, _clamp_int(math.floor(db + 1e-9), -128, 127) & 0xFF])


def pregain_read_payload() -> bytes:
    return bytes([READ, CMD_PREGAIN, 0x00])


TEMP_WRITE_PAYLOAD = bytes([WRITE, CMD_TEMP_WRITE, 0x04, 0x00, 0x00, 0xFF, 0xFF, 0x00])
FLASH_PAYLOAD = bytes([WRITE, CMD_FLASH, 0x01, 0x00])


def enable_payload(on: bool, slot: int = CUSTOM_SLOT) -> bytes:
    return bytes([WRITE, CMD_FLASH, 1 if on else 0, slot & 0xFF, 0x00])


def _reply_ok(d: bytes, n: int, what: str) -> bytes:
    if len(d) < n:
        raise DeviceProtocolError(f"The {what} reply was too short ({len(d)} of {n} bytes).")
    return d


def parse_pregain(d: bytes) -> float:
    """Pre-gain from a `80 03 ...` reply: signed 16-bit little-endian at d[3..4] in 1/256 dB. Writes are whole dB
    (`01 03 02 00 <int8>`, so d[3] = 0 and this is just d[4]), but a TTGK TE-C (3302:43E8) came from the factory at
    `c8 07` = 1992/256 = +7.78 dB, which reading d[4] alone showed as +7. Measured 2026-12-05: writing -3 dB read
    back `00 fd`, and writing `c8 07` read back `00 08` (the device rounds what it is sent to whole dB)."""
    return round(int.from_bytes(bytes(d[3:5]), "little", signed=True) / 256.0, 2)


@dataclass(frozen=True)
class RawBand:
    idx: int
    fc: int
    q: float
    gain: float
    type_code: int
    slot: int

    @property
    def key(self):
        return (self.fc, self.q, self.gain, self.type_code)

    @property
    def valid(self) -> bool:
        return FREQ_RANGE[0] <= self.fc <= FREQ_RANGE[1] and self.q > 0 and self.type_code in CODE_TYPES


def parse_band(d: bytes) -> RawBand:
    """A band reply (report id stripped): idx d[4], freq d[27..28], Q d[29..30], gain d[31..32], type d[33], slot d[35]."""
    _reply_ok(d, 36, "band")
    return RawBand(d[4], int.from_bytes(d[27:29], "little"), int.from_bytes(d[29:31], "little") / 256,
                   int.from_bytes(d[31:33], "little", signed=True) / 256, d[33], d[35])


def pad_band(idx: int) -> HwBand:
    """Filler for the bands a smaller EQ leaves unused: a valid flat peak (the device keeps all its bands, and an
    all-zero record looks like junk to the band-count probe). Each pad has its own frequency so no pad equals band 0."""
    return HwBand("PK", 1000.0 + idx, 0.0, 1.0)


def _is_pad(idx: int, b: HwBand) -> bool:
    return b.type == "PK" and b.gain == 0.0 and b.q == 1.0 and b.fc == 1000.0 + idx


# ---------------------------------------------------------------------------------------------- models
PK = ("PK",)
SHELVES = ("PK", "LSC", "HSC")
SCHEME11 = ("PK", "LSC", "LPQ", "HPQ")


@dataclass(frozen=True)
class Scheme:
    no: int
    bands: int
    types: tuple
    probe_max: int | None = None   # probe up to this many bands at connect (band count uncertain)
    pregain: tuple = (-10.0, 10.0)
    note: str = ""


SCHEMES = {s.no: s for s in (
    Scheme(10, 8, PK),
    Scheme(11, 8, SCHEME11, pregain=(-12.0, 6.0), note="Scheme 11 realises frequencies about 2% low; not compensated."),
    Scheme(13, 8, SHELVES, probe_max=10, note="Band count (8 or 10) is probed at connect; 8 are used."),
    Scheme(15, 8, SHELVES),
    Scheme(16, 10, SHELVES),
    Scheme(18, 10, SHELVES),
    Scheme(20, 10, PK),
    Scheme(21, 8, PK),
)}

# Exact (vid or None for any WalkPlay vid, pid) -> (scheme, model name, verified). Exact entries beat ranges.
EXACT = {
    (0x0661, 0x0881): (10, "JM98 MAX", False),
    (0x3302, 0x12CA): (11, "Hi-MAX", True),
    (0x3302, 0x13D4): (11, "EPZ TP13", True),
    (0x3302, 0x51C0): (11, "CS43131 HiFi Audio DSP", True),
    (0x3302, 0x12DB): (11, "JCally Quark2", True),
    (0x3302, 0x4357): (15, "ddHiFi DSP Cable", True),
    (0x3302, 0x43D4): (15, "Tanchjim Stargate II", True),      # 8 bands, and a second id: Tanchjim's app
    (0x3302, 0xF3D4): (15, "Tanchjim Stargate II", False),
    (0x3302, 0xC226): (15, "Tanchjim Bunny G DSP", True),
    (0x3302, 0x43CC): (16, "CrinEar Protocol Max", True),
    (0x3302, 0x4367): (16, "Tanchjim Space Pro", True),
    (0x3302, 0x43E6): (16, "EPZ TP35 Pro", True),
    (0x3302, 0x43E8): (16, "TRN Black Pearl v1 (TTGK TE-C)", True),   # scheme 16; probed and written on hardware 2026-12-05.
    # The chip reports "TTGK TE-C"; TRN sells it as the Black Pearl. The v2 Black Pearl (different electronics,
    # same id) is the catalogue entry matched by its "BLACK PEARL" product string.
    (0x3302, 0x4333): (16, "CS43198-SGM8262-TFT-BLE", True),
    (0x3302, 0x39C3): (18, "NiceHCK Octave", False),
    (None, 0x0883): (20, "WalkPlay (scheme 20)", False),
    (None, 0x1323): (20, "WalkPlay (scheme 20)", False),
    (None, 0x0880): (21, "WalkPlay (scheme 21)", False),
}
# (low pid, high pid, scheme)
RANGES = (
    (0x60C0, 0x60CF, 13),
    (0x1320, 0x132F, 13),
    (0xB301, 0xB301, 13),
    (0x3DC0, 0x3DCF, 21),
)

# WalkPlay's own app calls these schemes 17 and 19: a different chip, with a different protocol from this module's.
OTHER_CHIP_RANGES = ((0x2000, 0x20FF), (0x2300, 0x23FF))
OTHER_CHIP = "This DAC uses another protocol than the other WalkPlay DACs, so SquigMatch can't change its EQ yet."

# Ids inside a range above that belong to another family (ktmicro.py claims them).
EXCLUDED = {(0x3302, 0x20E3)}

# Built-in per-device limits that differ from the scheme's: (vid, pid) -> {"gain", "pregain", "types", "q"}.
_STARGATE_II = {"gain": (-10.0, 10.0), "pregain": (-8.0, 4.0), "q": (0.1, 5.0)}    # the limits in Tanchjim's app
OVERRIDES = {
    (0x3302, 0x43D4): _STARGATE_II, (0x3302, 0xF3D4): _STARGATE_II,
    # CrinEar Protocol Max: gain +-12 dB, whole-dB pre-gain down to -30, and low/high-pass filters.
    (0x3302, 0x43CC): {"gain": (-12.0, 12.0), "pregain": (-30.0, 0.0), "types": ("PK", "LSC", "HSC", "LPQ", "HPQ")},
}


def _lookup(vid: int, pid: int):
    """(scheme, name, verified) or None."""
    if (vid, pid) in EXCLUDED:
        return None
    hit = EXACT.get((vid, pid)) or EXACT.get((None, pid))
    if hit:
        return SCHEMES[hit[0]], hit[1], hit[2]
    for lo, hi, no in RANGES:
        if lo <= pid <= hi:
            return SCHEMES[no], f"WalkPlay scheme {no}", False
    return None


@dataclass(frozen=True)
class CatalogueDevice:
    """A device defined by the downloaded catalogue: one of the built-in schemes under a name."""
    scheme: Scheme
    name: str
    verified: bool = False
    note: str = ""
    spec: object = None   # schema 2: the devspec.Spec


def from_spec(spec, entry: dict) -> CatalogueDevice:
    """A schema-2 entry as a device: one of the built-in schemes (the encoding) with the entry's own limits."""
    no = catalogue.get_int(entry, "scheme", 0, 255)
    if no not in SCHEMES:
        raise ValueError(f"unknown scheme {no}")
    devspec.require_types(spec, TYPE_CODES)
    if spec.preamp != (0.0, 0.0) and spec.preamp_step != 1.0:
        raise ValueError("walkplay writes the pre-gain in whole dB: 'preamp_step' must be 1.0")
    if spec.quirks.get("hs_via_ls_preamp"):
        # A high shelf of g dB is stored as a low shelf of -g dB (devspec.to_device_eq): that needs a low shelf, an
        # unscaled shelf gain, and a shelf gain range that holds -g whenever it holds g.
        if "HSC" not in spec.filters or "LSC" not in spec.filters:
            raise ValueError("'hs_via_ls_preamp' needs both LSC and HSC in 'filters'")
        if spec.quirks.get("shelf_gain_scale", 1.0) != 1.0:
            raise ValueError("'hs_via_ls_preamp' can't be combined with 'shelf_gain_scale'")
        glo, ghi = spec.shelf_gain or spec.gain
        if abs(glo + ghi) > 1e-9:
            raise ValueError("'hs_via_ls_preamp' needs a symmetric shelf gain range (like [-10, 10])")
    # schema 2 allows tokens here: they tell apart WalkPlay products sharing one id (3302:43E8 is both the
    # Black Pearl v1, which reports "TTGK TE-C", and the Black Pearl v2). The id still has to match; tokens narrow it.
    return CatalogueDevice(SCHEMES[no], spec.name, spec.verified, spec.note, spec)


def from_catalogue(entry: dict) -> CatalogueDevice:
    """A catalogue entry as a device. ValueError with the reason when it isn't valid."""
    c = catalogue.common(entry)
    if c["tokens"]:
        raise ValueError("'tokens' aren't used for walkplay")
    no = catalogue.get_int(entry, "scheme", 0, 255)
    if no not in SCHEMES:
        raise ValueError(f"unknown scheme {no}")
    return CatalogueDevice(SCHEMES[no], c["name"], c["verified"], c["note"])


def match(c: UsbCandidate) -> DeviceInfo | None:
    """Registry hook: a WalkPlay-chip device from the catalogue or the scheme table, or None when it isn't one."""
    extra = ""
    cat = catalogue.match(FAMILY, c)
    spec = None
    if cat is not None:
        sch, name, verified, extra, spec = cat.scheme, cat.name, cat.verified, cat.note, cat.spec
    else:
        if c.vid not in WALKPLAY_VIDS:
            return None
        hit = _lookup(c.vid, c.pid)
        if hit is None:
            if (c.vid, c.pid) not in EXCLUDED and any(lo <= c.pid <= hi for lo, hi in OTHER_CHIP_RANGES):
                return unsupported(c, "WalkPlay DAC (other chip)", OTHER_CHIP, audio=True)
            return None
        sch, name, verified = hit
    note = sch.note
    if not verified:
        note = (note + " " if note else "") + "This model's band count and filter types come from its firmware " \
                                              "scheme, not a capture. Every write is read back and checked."
    if extra:
        note = (note + " " if note else "") + extra
    lo, hi = sch.pregain
    over = OVERRIDES.get((c.vid, c.pid), {}) if cat is None else {}
    lo, hi = over.get("pregain", (lo, hi))
    types = over.get("types", sch.types)
    glo, ghi = over.get("gain", (-10.0, 10.0))
    qlo, qhi = over.get("q", (0.1, 10.0))
    profile = DeviceProfile(name, max_bands=sch.bands, gain_min=glo, gain_max=ghi, q_min=qlo, q_max=qhi,
                            fc_min=20.0, fc_max=20000.0, shelves="LSC" in types, fc_step=1.0, gain_step=0.1,
                            q_step=0.01, verified=verified, note=note)
    info = DeviceInfo(key=device_key(c.vid, c.pid, c.serial, c.product), vid=c.vid, pid=c.pid, product=c.product,
                      family=FAMILY, model=name, profile=profile, types=types,
                      slots=(Slot(CUSTOM_SLOT, "Custom", True),), disabled_slot=None, pregain_range=(lo, hi),
                      note=note, params={"scheme": sch.no, "probe_max": sch.probe_max, "pregain_step": 1.0})
    return devspec.apply(info, spec) if spec is not None else info


# ---------------------------------------------------------------------------------------------- driver
class WalkPlayDriver(Driver):
    def __init__(self, info: DeviceInfo, transport, sleep=time.sleep, timeout_ms: int = READ_TIMEOUT_MS):
        super().__init__(info, transport)
        self._sleep = sleep
        self._timeout_ms = timeout_ms
        self._got: dict = {}
        self._count: int | None = None   # real band count once known
        self._fs = float(devspec.quirks_of(info).get("fs_hz", FS))

    # -- plumbing
    def _send(self, payload: bytes) -> None:
        if payload[1] in FORBIDDEN_CMDS:
            raise DeviceUnsupported(f"Command 0x{payload[1]:02X} erases or resets the device; SquigMatch never sends it.")
        self.transport.write(REPORT_ID, payload)

    def _drain(self) -> None:
        for _ in range(MAX_PUMPS):
            if self.transport.read(0) is None:
                break
        self._got.clear()

    def _await(self, key, what: str, resend=None) -> bytes:
        """The reply stored under `key`. If nothing answers and `resend` is given, the request is sent again
        (READ_RETRIES times) before giving up; a device that is gone still times out."""
        tries = READ_RETRIES if resend is not None else 0
        for _ in range(MAX_PUMPS):
            if key in self._got:
                return self._got.pop(key)
            r = self.transport.read(self._timeout_ms)
            if r is None:
                if tries > 0:
                    tries -= 1
                    resend()
                    continue
                raise DeviceTimeout(f"{self.info.model} didn't answer ({what}). Is it still plugged in, and not in "
                                    "use by another program?")
            d = r[1]
            if len(d) < 3 or d[0] != READ:
                continue
            self._got[(d[1], d[4]) if d[1] == CMD_BAND and len(d) > 4 else d[1]] = bytes(d)
        raise DeviceTimeout(f"{self.info.model} kept sending unrelated data while waiting for {what}.")

    def _request_band(self, idx: int) -> RawBand:
        pkt = band_read_payload(idx)
        self._send(pkt)
        raw = parse_band(self._await((CMD_BAND, idx), f"band {idx + 1}", resend=lambda: self._send(pkt)))
        self._sleep(WAIT_READ)
        return raw

    # -- band count
    def band_count(self) -> int:
        """Bands on the device: the scheme table's count, or (schemes with an uncertain count) probed once."""
        if self._count is not None:
            return self._count
        probe_max = self.info.params.get("probe_max")
        self._count = self.probe_bands(probe_max) if probe_max else self.info.profile.max_bands
        return self._count

    @staticmethod
    def _strip_copy0(raws: list[RawBand]) -> None:
        # Firmware that repeats band 0 for out-of-range indices leaves trailing copies of raws[0] at the end;
        # only strip a trailing suffix when bands aren't all identical, so legitimately identical band 0 and band 1
        # (followed by distinct bands or pads) never truncate reads early.
        if len({r.key for r in raws}) > 1:
            while len(raws) > 2 and raws[-1].key == raws[0].key:
                raws.pop()

    def probe_bands(self, limit: int) -> int:
        """Read bands 0.. until one is junk (frequency outside 10..24000, Q 0, type outside 1..5, or trailing copies
        of band 0); the number of good ones before that is the real count."""
        self._drain()
        raws: list[RawBand] = []
        for idx in range(limit):
            raw = self._request_band(idx)
            if not raw.valid:
                break
            raws.append(raw)
        self._strip_copy0(raws)
        n = len(raws)
        if n == 0:
            raise DeviceProtocolError(f"{self.info.model} sent no usable band, so its band count is unknown.")
        return n

    # -- reading
    def read_slot(self) -> int | None:
        return CUSTOM_SLOT

    def read_eq(self) -> HwEq:
        count = self.band_count()
        self._drain()
        raws: list[RawBand] = []
        for idx in range(count):
            raw = self._request_band(idx)
            if not raw.valid:
                break
            raws.append(raw)
        self._strip_copy0(raws)
        bands = [HwBand(CODE_TYPES[r.type_code], float(r.fc), r.gain, r.q) for r in raws]
        while bands and _is_pad(len(bands) - 1, bands[-1]):
            bands.pop()
        bands = [devspec.decode_band(self.info, b) for b in bands]
        pkt = pregain_read_payload()
        self._send(pkt)
        d = _reply_ok(self._await(CMD_PREGAIN, "pre-gain", resend=lambda: self._send(pkt)), 5, "pre-gain")
        return HwEq(tuple(bands), parse_pregain(d))

    # -- writing
    def _check(self, eq: HwEq, slot: int) -> None:
        info = self.info
        if slot != CUSTOM_SLOT:
            raise DeviceUnsupported(f"{info.model} has one slot ({CUSTOM_SLOT}, Custom); slot {slot} can't be written.")
        if self.restoring:
            self.check_restorable(eq)
        else:
            devspec.check_limits(info, eq)

    def check_restorable(self, eq: HwEq) -> None:
        devspec.check_wire(self.info, eq, TYPE_CODES, gain=(-128.0, 127.996), q=(0.0, 255.996), fc=(0.0, 65535.0),
                           pregain=(-128.0, 127.99) if devspec.preamp_writable(self.info) else None,
                           bands=self._count or 0)    # a probed unit may hold more bands than its scheme writes

    def _read_pregain(self) -> float:
        self._drain()
        pkt = pregain_read_payload()
        self._send(pkt)
        return parse_pregain(_reply_ok(self._await(CMD_PREGAIN, "pre-gain", resend=lambda: self._send(pkt)), 5,
                                        "pre-gain"))

    def _pace(self) -> None:
        self._sleep(max(WAIT_WRITE, devspec.pacing_s(self.info)))

    def write_eq(self, eq: HwEq, slot: int) -> None:
        self._check(eq, slot)
        eq = devspec.to_device_eq(self.info, eq)   # no high shelf on some DSPs: a low shelf plus pre-gain
        if devspec.quirks_of(self.info).get("preamp_read_only"):
            now = self._read_pregain()
            if abs(now - eq.pregain) > 0.5 + 1e-9:
                raise DeviceUnsupported(f"{self.info.model}'s pre-gain can't be changed (it is {now:g} dB), so a "
                                        f"profile with a pre-gain of {eq.pregain:g} dB can't be sent. Set the "
                                        f"pre-gain to {now:g} dB, or use cuts instead of boosts.")
        count = max(self.band_count(), len(eq.bands))
        wire = [devspec.encode_band(self.info, b) for b in eq.bands]
        bands = wire + [pad_band(i) for i in range(len(eq.bands), count)]
        packets = [band_payload(i, b, fs=self._fs) for i, b in enumerate(bands)]  # encode everything before sending
        self._drain()
        for pkt in packets:
            self._send(pkt)
            self._pace()
        self._sleep(WAIT_BANDS)
        if devspec.preamp_writable(self.info):
            self._send(pregain_payload(eq.pregain))
            self._pace()
        self._send(TEMP_WRITE_PAYLOAD)
        self._sleep(WAIT_APPLY)
        self._send(FLASH_PAYLOAD)
        self._sleep(WAIT_BANDS)
        self.select_slot(slot)
        self._sleep(WAIT_SETTLE)

    def select_slot(self, slot: int) -> None:
        if slot != CUSTOM_SLOT:
            raise DeviceUnsupported(f"{self.info.model} has no slot {slot}.")
        self._send(enable_payload(True))
        self._sleep(WAIT_APPLY)

    def set_enabled(self, on: bool) -> None:
        self._send(enable_payload(on))
        self._sleep(WAIT_APPLY)

    # -- DAC settings
    def dac_settings(self) -> dict:
        out = {}
        self._drain()
        for name, cmd in (("filter", CMD_FILTER), ("gain_mode", CMD_GAIN_MODE)):
            pkt = bytes([READ, cmd, 0x00])
            self._send(pkt)
            try:
                d = _reply_ok(self._await(cmd, f"DAC {name}", resend=lambda p=pkt: self._send(p)), 4, name)
            except DeviceTimeout:
                continue  # firmware without this setting
            out[name] = d[3]
        return out

    def set_dac_setting(self, name: str, value) -> None:
        value = int(value)
        if name == "filter" and value in DAC_FILTERS:
            cmd = CMD_FILTER
        elif name == "gain_mode" and value in (0, 1):
            cmd = CMD_GAIN_MODE
        elif name in ("filter", "gain_mode"):
            raise DeviceUnsupported(f"{value} isn't a valid DAC {name.replace('_', ' ')} value.")
        else:
            raise DeviceUnsupported(f"{self.info.model} has no DAC setting '{name}'.")
        self._send(bytes([WRITE, cmd, 0x01, value]))
        self._sleep(WAIT_DAC)


DRIVER = WalkPlayDriver
