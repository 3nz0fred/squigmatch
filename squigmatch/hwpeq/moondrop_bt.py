"""Moondrop Bluetooth TWS / Wireless PEQ driver (GAIA v3/v4 over Classic Bluetooth RFCOMM SPP).

The formats are those Moondrop's own app uses. SquigMatch has written to and read back a real Mirage and Sparxie.

All Moondrop Bluetooth PEQ models speak Qualcomm GAIA v3 PDUs over Classic RFCOMM SPP (`00001101` primary,
`00001107` legacy fallback) using RFCOMM Transport v4 (`FF 04 ...`, e.g. Mirage / Jieli / Bluetrum) or v3
(`FF 03 ...`, Qualcomm):

Frame:
    FF <03|04> 00 <len> 00 1D <cmd_hi> <cmd_lo> <payload..>
    Feature 5 (Music Processing):
      - 0x0A02  GET_EQ_SET                  []            -> [preset_id] (0x3F = User EQ)
      - 0x0A03  SET_EQ_SET                  [0x3F]        (select User EQ)
          * Never sent empty or with 0x00: that may be a return to factory settings
      - 0x0A05  GET_USER_EQ_SET_CONFIG      [start, end]  (chunked max 7 bands: [0..6], [7..9])
          * Jieli / Bluetrum (4-byte header, auto-detected when len >= 4 + 7*n):
              [start, end, pregain*60 s16 BE] + n x (freq_hz u16 BE, Q*4096 u16 BE, type u8, gain*60 s16 BE)
          * Qualcomm (2-byte header):
              [start, end] + n x (freq_hz u16 BE, Q*4096 u16 BE, type u8, gain*60 s16 BE)
          * A first-generation Space Travel answers every read with the same dummy
      - 0x0A06  SET_USER_EQ_SET_CONFIG      Moondrop extended full-PEQ payload:
          * Jieli / Bluetrum (max 7 bands per packet):
              [start, end, pregain*60 s16 BE] + n x (freq_hz u16 BE, Q*4096 u16 BE, type u8, gain*60 s16 BE)
          * Qualcomm (1 band per packet):
              [band, band] + (freq_hz u16 BE, Q*4096 u16 BE, type u8, gain*60 s16 BE)

An answer to 0x0A06 proves nothing: some models answer a write they ignored (a value out of range), others store one
without answering. A write counts when the same EQ is read back.

Note: Unlike stock Qualcomm BTR17 GAIA v3 (where freq = Hz * 3), Moondrop stores raw integer Hz
(FREQ_SCALE = 1.0), and Jieli/Bluetrum PK-only firmware encodes Peaking filter type as 0x00.
"""
from __future__ import annotations

import contextlib
import struct
import time
from dataclasses import replace

from ..devices import DeviceProfile
from . import devspec, gaia3
from .driver import Driver
from .model import (BackupStale, DeviceError, DeviceInfo, DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand,
                    HwEq, Slot)

FAMILY = "moondrop_bt"

SLOT_CUSTOM = gaia3.USER_SET  # 0x3F

FREQ_SCALE = 1.0      # Raw integer Hz (checked on a real Mirage)
Q_SCALE = 4096.0      # Q * 4096 u16 BE
GAIN_SCALE = 60.0     # dB * 60 s16 BE
BAND_LEN = 7
MAX_CHUNK_BANDS = 7   # the most Moondrop's own app sends at once

TYPES_ALL = ("PK", "LSC", "HSC", "LPQ", "HPQ")
TYPES_PK_ONLY = ("PK",)
TYPE_TO_CODE = {"PK": 13, "LSC": 10, "HSC": 11, "LPQ": 7, "HPQ": 8}
CODE_TO_TYPE = {0: "PK", 13: "PK", 10: "LSC", 11: "HSC", 7: "LPQ", 8: "HPQ"}

PREGAIN_CHIPS = ("jieli", "bluetrum")   # the others have no field for a pre-gain, so none is offered

READ_TIMEOUT_MS = 2000
MAX_PUMPS = 40
RETRIES = 1
STEP_WAIT_S = 0.05
SETTLE_S = 1.0        # after a write, before reading it back
VERIFY_READS = 3
READS = (gaia3.CMD_GET_EQ_SET, gaia3.CMD_GET_CONFIG)

NOTE = "One EQ slot (Custom). The EQ can't be switched off from SquigMatch. Every write is read back and checked."
UNTESTED = " Not tested with SquigMatch on a real one yet."

TESTED = ("MIRAGE", "SPARXIE")                      # SquigMatch wrote to a real one and read the same EQ back
EXACT = TESTED + ("UCTS", "ULTRASONIC")             # real ones store exactly the values they are sent

# Every official Moondrop Bluetooth TWS / Wireless product with PEQ support (from products/all).
# Tuple: (squashed_token, display_name, chip, bands, q_min, gain_max, distinctive_without_brand, custom_filters)
TWS_MODELS: tuple[tuple[str, str, str, int, float, float, bool, bool], ...] = (
    # --- Jieli (10-band / 5-band PEQ, GAIA v4 SPP, 4-byte pregain header, PK-only) ---
    ("MIRAGE", "Moondrop Mirage", "jieli", 10, 0.3, 12.0, True, False),
    ("ENDLESSSUMMER", "Moondrop Endless Summer", "jieli", 10, 0.3, 12.0, True, False),
    ("XIANGXIANG", "Moondrop Xiangxiang", "jieli", 10, 0.3, 5.0, True, False),
    ("SPARXIE", "Moondrop Sparxie", "jieli", 10, 0.1, 12.0, True, False),
    ("DOTS", "Moondrop Dots", "jieli", 10, 0.3, 12.0, False, False),
    ("PUDDING", "Moondrop Pudding", "jieli", 10, 0.3, 12.0, False, False),
    ("NICEBUDSDSP", "Moondrop Nicebuds DSP", "jieli", 10, 0.1, 12.0, True, False),
    ("ELYSIASEARPHONES", "Moondrop Elysia's Earphones", "jieli", 5, 0.1, 12.0, True, False),
    ("NICOLEREEYN", "Moondrop Nicole Reeyn", "bluetrum", 5, 0.1, 12.0, True, False),
    ("MM3A", "Moondrop MM3A", "bluetrum", 8, 0.1, 12.0, True, False),
    # --- Bluetrum (10-band / 5-band PEQ, GAIA v4 SPP, 4-byte pregain header) ---
    ("EVO2", "Moondrop EVO 2", "bluetrum", 10, 0.1, 3.0, False, False),      # +3 dB: a review of the maker's app
    ("SPACETRAVEL2ULTRA", "Moondrop Space Travel 2 Ultra", "bluetrum", 5, 0.1, 12.0, True, False),
    ("PANDAERSPACETRAVEL2", "Moondrop PANDAER Space Travel 2", "bluetrum", 5, 0.1, 12.0, True, False),
    ("SPACETRAVEL2", "Moondrop Space Travel 2", "bluetrum", 5, 0.1, 12.0, True, False),
    ("SPACEFORCE", "Moondrop Space Force", "bluetrum", 5, 0.1, 12.0, True, False),
    ("PILL2", "Moondrop Pill 2", "bluetrum", 5, 0.1, 12.0, False, False),
    ("PANDAEROPENAIRPILL", "Moondrop PANDAER Open Air Pill", "bluetrum", 5, 0.1, 12.0, True, False),
    ("PILLYAMADARYO", "Moondrop Pill Yamada Ryo", "bluetrum", 5, 0.2, 3.0, True, True),
    ("PILLKITAIKUYO", "Moondrop Pill Kita Ikuyo", "bluetrum", 5, 0.1, 12.0, True, False),
    ("PILLIJICHINIJIKA", "Moondrop Pill Ijichi Nijika", "bluetrum", 5, 0.1, 12.0, True, False),
    ("PILLGOTOHHITORI", "Moondrop Pill Gotoh Hitori", "bluetrum", 5, 0.1, 12.0, True, False),
    ("PILL", "Moondrop Pill", "bluetrum", 5, 0.1, 12.0, False, False),
    ("GOLDENAGES2", "Moondrop Golden Ages 2", "bluetrum", 5, 0.1, 12.0, True, False),
    ("GOLDENAGES", "Moondrop Golden Ages", "bluetrum", 5, 0.1, 12.0, True, False),
    ("ULTRASONIC", "Moondrop Ultrasonic", "bluetrum", 5, 0.1, 12.0, True, False),
    ("ME163KOMETMOCA", "Moondrop Me 163 Komet MOCA", "bluetrum", 5, 0.1, 12.0, True, False),
    ("MOCA", "Moondrop Moca", "bluetrum", 5, 0.1, 12.0, False, False),
    ("ROBINSEARPHONES", "Moondrop Robin's Earphones", "bluetrum", 5, 0.1, 12.0, True, False),
    ("ROBIN", "Moondrop Robin", "bluetrum", 5, 0.1, 12.0, False, False),
    ("EDGE", "Moondrop Edge", "bluetrum", 5, 0.1, 12.0, False, False),
    ("SINGERHEADPHONE", "Moondrop Singer", "bluetrum", 5, 0.1, 12.0, True, False),
    ("SINGER", "Moondrop Singer", "bluetrum", 5, 0.1, 12.0, False, False),
    ("SUSANOOTWS", "Moondrop Susanoo TWS", "bluetrum", 5, 0.1, 12.0, True, False),
    ("MOONTRAVEL", "Moondrop Moon Travel", "bluetrum", 5, 0.1, 12.0, True, False),
    ("PUNISHINGGRAYRAVEN", "Moondrop Punishing: Gray Raven", "bluetrum", 5, 0.1, 12.0, True, False),
    ("BIANCASTIGMATA", "Moondrop Bianca: Stigmata", "bluetrum", 5, 0.1, 12.0, True, False),
    ("HIDE404KLUKAI", "Moondrop H.I.D.E.404 Klukai", "bluetrum", 5, 0.1, 12.0, True, False),
    ("LAPLACEOBA", "Moondrop LAPLACE-OBA-II", "bluetrum", 5, 0.1, 12.0, True, False),
    ("UCTS", "Moondrop U.C.T.S.", "bluetrum", 5, 0.1, 12.0, False, False),
    ("ZZZANGELSOWS", "Moondrop ZZZ-ANGELS-OWS", "bluetrum", 5, 0.1, 12.0, True, False),
    ("KCBLUETOOTH", "Moondrop KC Bluetooth", "bluetrum", 5, 0.1, 12.0, True, False),
    ("YASUNOKIYONO", "Moondrop x Yasuno Kiyono", "bluetrum", 5, 0.1, 12.0, True, False),
    ("NEKOCAKE", "Moondrop Nekocake", "bluetrum", 5, 0.1, 12.0, True, False),
    # --- Qualcomm (5-band PEQ, GAIA v3 SPP, 2-byte header) ---
    ("VOYAGER", "Moondrop Voyager", "qualcomm", 5, 0.1, 12.0, False, True),
    ("LITTLEWHITE", "Moondrop Littlewhite", "qualcomm", 5, 0.1, 12.0, False, True),
    ("ALICE", "Moondrop Alice", "qualcomm", 5, 0.1, 12.0, False, True),
    ("SPARKS", "Moondrop Sparks", "qualcomm", 5, 0.1, 12.0, False, True),
)


# Known, but not offered: The Garden (Airoha chip) takes its EQ through another command, and expects ready-made filter
# coefficients where the others take bands. Shown as "not supported yet".
NOT_OFFERED = ("THEGARDEN",)
# The first Space Travel answers an EQ read with the same dummy every time: nothing to back up, nothing to check.
NO_READ_BACK = "SPACETRAVEL"
NO_READ_BACK_NOTE = ("This model doesn't let its EQ be read, so SquigMatch couldn't back it up or check a write. "
                     "Its EQ can't be changed from SquigMatch.")


def match(c) -> DeviceInfo | None:
    return None  # Bluetooth-only family (matched in bluetooth.py)


def match_bluetooth(squashed: str, key: str, product: str, address: str) -> DeviceInfo | None:
    norm = "".join(ch for ch in squashed if ch.isalnum())
    has_brand = "MOONDROP" in norm or "SHUIYUEYU" in norm
    if has_brand and any(tok in norm for tok in NOT_OFFERED):
        from .bluetooth import _unsupported
        return _unsupported(product, address)
    for tok, display, chip, bands, q_min, gain_max, distinctive, custom_filters in TWS_MODELS:
        if tok in norm and (has_brand or distinctive):
            types = TYPES_ALL if custom_filters else TYPES_PK_ONLY
            has_pregain = chip in PREGAIN_CHIPS
            note = NOTE if tok in TESTED else NOTE + UNTESTED
            profile = DeviceProfile(display, max_bands=bands, gain_min=-12.0, gain_max=gain_max,
                                    q_min=q_min, q_max=10.0, fc_min=20.0, fc_max=20000.0,
                                    shelves=custom_filters, fc_step=1.0, gain_step=0.1, q_step=0.01,
                                    verified=tok in TESTED, note=note)
            return DeviceInfo(
                key=key, vid=0, pid=0, product=product, family=FAMILY, model=f"{display} (Bluetooth)",
                profile=profile, types=types, slots=(Slot(SLOT_CUSTOM, "Custom", True),),
                disabled_slot=None, pregain_range=(-12.0, 0.0) if has_pregain else (0.0, 0.0), note=note,
                params={"bt": "spp", "address": address, "needs_audio": False, "gaia": 3,
                        "chip": chip, "custom_filters": custom_filters, "can_disable": False,
                        "no_select_back": True, "exact": tok in EXACT,
                        "pregain_step": 0.1, "gain_tol": 0.05, "fc_rel_tol": 0.01,
                        **({} if has_pregain else {"quirks": {"no_preamp": True}})},
            )
    if NO_READ_BACK in norm:
        from .bluetooth import _unsupported
        return replace(_unsupported(product, address), note=NO_READ_BACK_NOTE)
    return None


def _pack_band(b: HwBand | None, *, pk_code: int = 0) -> bytes:
    if b is not None and b.enabled:
        fc_raw = max(0, min(65535, int(round(b.fc * FREQ_SCALE))))     # the wire's ranges: write_eq checked ours
        q_raw = max(0, min(65535, int(round(b.q * Q_SCALE))))
        t_code = b.code if b.code is not None else pk_code if b.type == "PK" else TYPE_TO_CODE.get(b.type, pk_code)
        g_raw = max(-32768, min(32767, int(round(b.gain * GAIN_SCALE))))
    else:
        fc_raw = 1000
        q_raw = int(round(0.707 * Q_SCALE))
        t_code = pk_code
        g_raw = 0
    return struct.pack(">HHBh", fc_raw, q_raw, t_code, g_raw)


def encode_gaia_peq_payload(eq: HwEq, max_bands: int, *, bluetrum: bool = True,
                            start: int = 0, end: int | None = None, pk_code: int = 0) -> bytes:
    """Encode Moondrop's extended GAIA 0x0A06 full-PEQ payload."""
    if end is None:
        end = max_bands - 1
    out = bytearray([start & 0xFF, end & 0xFF])
    if bluetrum:
        pg_raw = max(-32768, min(32767, int(round(eq.pregain * GAIN_SCALE))))
        out += struct.pack(">h", pg_raw)
    for i in range(start, end + 1):
        b = eq.bands[i] if i < len(eq.bands) else None
        out += _pack_band(b, pk_code=pk_code)
    return bytes(out)


def decode_moondrop_bands(payload: bytes) -> tuple[list[HwBand], float, bool]:
    """Decode a Moondrop GAIA 0x0A05 reply payload -> (bands, pregain_db, has_pregain_header).

    Two layouts:
      - 4-byte header (`[start, end, pregain_s16_be]`) when `len(payload) >= 4 + 7 * count` (Jieli & Bluetrum)
      - 2-byte header (`[start, end]`) when `len(payload) >= 2 + 7 * count` (Qualcomm)
      - Raw Hz u16 BE (no x3 scaling), Q u16 BE / 4096, type u8 (0 or 13 -> PK), gain s16 BE / 60.
    """
    if len(payload) < 2:
        raise DeviceProtocolError("The earbud's band list is empty.")
    start, end = payload[0], payload[1]
    count = end - start + 1
    if count < 1:
        raise DeviceProtocolError("The earbud's band range is invalid.")
    if len(payload) >= 4 + 7 * count:
        pregain = round(struct.unpack_from(">h", payload, 2)[0] / GAIN_SCALE, 2)
        off = 4
        has_pg = True
    elif len(payload) >= 2 + 7 * count:
        pregain = 0.0
        off = 2
        has_pg = False
    else:
        raise DeviceProtocolError("The earbud's band list is shorter than it says.")
    bands: list[HwBand] = []
    for i in range(count):
        fc_raw, q_raw, t_code, g_raw = struct.unpack_from(">HHBh", payload, off + 7 * i)
        ftype = CODE_TO_TYPE.get(t_code, "PK")
        bands.append(HwBand(
            ftype,
            float(fc_raw) / FREQ_SCALE,
            round(g_raw / GAIN_SCALE, 2),
            round(q_raw / Q_SCALE, 3),
            True,
            None if t_code in CODE_TO_TYPE else t_code,
        ))
    return bands, pregain, has_pg


class MoondropBtDriver(Driver):
    def __init__(self, info: DeviceInfo, transport, sleep=time.sleep, timeout_ms: int = READ_TIMEOUT_MS):
        super().__init__(info, transport)
        self._sleep = sleep
        self._timeout_ms = timeout_ms
        self._chip = str(info.params.get("chip", "jieli"))
        self._custom_filters = bool(info.params.get("custom_filters", False))
        # Jieli and Bluetrum TWS speak GAIA Transport v4 (0x04) with the 4-byte pregain header;
        # Qualcomm models default to GAIA Transport v3 (0x03) with the 2-byte header.
        self._tx_version = gaia3.VERSION_V4 if self._chip in ("jieli", "bluetrum") else gaia3.VERSION
        self._has_pregain_header = self._chip in PREGAIN_CHIPS
        self._selected = False                  # Custom was selected here: what was playing may have been a preset
        self._expected: bytes | None = None     # the EQ that was backed up, and the ones last sent and read, as bytes
        self._sent: bytes | None = None
        self._seen: bytes | None = None

    # -- sending
    def _allowed(self, cmd: int, payload: bytes) -> bool:
        """The closed list. In particular 0A03 only ever selects Custom: empty or 00 means factory on some models."""
        if cmd == gaia3.CMD_GET_EQ_SET:
            return not payload
        if cmd == gaia3.CMD_SET_EQ_SET:
            return payload == bytes([SLOT_CUSTOM])
        if cmd not in (gaia3.CMD_GET_CONFIG, gaia3.CMD_SET_CONFIG) or len(payload) < 2:
            return False
        first, last = payload[0], payload[1]
        if not first <= last < self.info.profile.max_bands:
            return False
        head = 4 if self._has_pregain_header else 2
        return len(payload) == (2 if cmd == gaia3.CMD_GET_CONFIG else head + BAND_LEN * (last - first + 1))

    def _send(self, cmd: int, payload: bytes, version: int) -> None:
        """The only place a frame leaves."""
        if not self._allowed(cmd, payload):
            raise DeviceUnsupported(f"SquigMatch never sends command {cmd:04X} like that. Nothing was sent.")
        self.transport.write(0, gaia3.frame(cmd, payload, version=version))

    def _drain(self) -> None:
        for _ in range(MAX_PUMPS):
            if self.transport.read(0) is None:
                break

    def _request(self, cmd: int, payload: bytes = b"") -> bytes:
        want_ok, want_err = cmd | 0x0100, cmd | 0x0180
        payload = bytes(payload)
        self._drain()
        versions = [self._tx_version]
        if cmd in READS:        # a write is never sent twice
            versions += [gaia3.VERSION if self._tx_version == gaia3.VERSION_V4 else gaia3.VERSION_V4] * RETRIES
        for tx_ver in versions:
            self._send(cmd, payload, tx_ver)
            for _ in range(MAX_PUMPS):
                r = self.transport.read(self._timeout_ms)
                if r is None:
                    break
                raw = bytes(r[1])
                try:
                    vendor, got, data = gaia3.parse_frame(raw)
                except DeviceProtocolError:
                    continue
                if vendor != gaia3.VENDOR:
                    continue
                if len(raw) >= 2 and raw[1] in gaia3.VERSIONS:
                    self._tx_version = raw[1]
                if got == want_ok:
                    return data
                if got == want_err:
                    status = data[0] if data else -1
                    raise DeviceProtocolError(f"The {self.info.model} refused command {cmd:04X} (status {status}).")
        raise DeviceTimeout(f"The {self.info.model} didn't answer (command {cmd:04X}). Is it still connected?")

    # -- reading
    def read_slot(self) -> int | None:
        data = self._request(gaia3.CMD_GET_EQ_SET)
        if not data:
            return None
        return data[-1]

    def _read_part(self, first: int, last: int) -> tuple[list[HwBand], float, bool, bytes]:
        """(bands, pre-gain, has a pre-gain, the bands as sent) of one reply, which must be about these bands."""
        data = self._request(gaia3.CMD_GET_CONFIG, bytes([first, last]))
        bands, pregain, has_pg = decode_moondrop_bands(data)
        if data[0] != first or data[1] > last:
            raise DeviceProtocolError(f"The {self.info.model} answered with other bands than the ones asked for.")
        if not any(b.fc and b.q for b in bands):
            raise DeviceProtocolError(f"The {self.info.model} answered with an empty EQ, so it can't be read.")
        head = 4 if has_pg else 2
        return bands, pregain, has_pg, data[2:head + BAND_LEN * len(bands)]

    def read_eq(self) -> HwEq:
        n = self.info.profile.max_bands
        # Request full range [0, n-1] in one packet first: avoids a Jieli firmware bug
        # (observed on Sparxie) where non-zero start in 0x0A05 returns bands 0..count-1.
        # Fall back to 7-band chunks if the device truncates or rejects the full range.
        try:
            all_bands, pregain, has_pg, raw = self._read_part(0, max(0, n - 1))
        except (DeviceTimeout, DeviceProtocolError):
            if n <= MAX_CHUNK_BANDS:
                raise
            all_bands, pregain, has_pg, raw = self._read_part(0, MAX_CHUNK_BANDS - 1)
        self._has_pregain_header = has_pg
        while len(all_bands) < n:
            start = len(all_bands)
            more, _pre, tail_pg, tail = self._read_part(start, min(n - 1, start + MAX_CHUNK_BANDS - 1))
            all_bands.extend(more)
            raw += tail[2 if tail_pg else 0:]
        self._seen = raw
        return HwEq(tuple(all_bands), pregain)

    # -- writing
    def check_restorable(self, eq: HwEq) -> None:
        devspec.check_wire(self.info, eq, TYPE_TO_CODE, gain=(-546.1, 546.1), q=(0.0, 15.999), fc=(0.0, 65535.0),
                           pregain=(-546.1, 546.1) if self._has_pregain_header else None)

    def _check_slot(self, slot: int) -> None:
        if slot != SLOT_CUSTOM:
            raise DeviceUnsupported(f"{self.info.model} only has one custom slot ({SLOT_CUSTOM}).")

    def check_write(self, eq: HwEq, slot: int) -> None:
        self._check_slot(slot)
        if self.restoring:
            self.check_restorable(eq)
        else:
            devspec.check_limits(self.info, eq)

    def check_current(self, current: HwEq) -> None:
        self._expected = self._seen         # what is being backed up

    def _packets(self, eq: HwEq) -> list[bytes]:
        n = self.info.profile.max_bands
        size = MAX_CHUNK_BANDS if self._has_pregain_header else 1
        return [encode_gaia_peq_payload(eq, n, bluetrum=self._has_pregain_header, start=i, end=min(n, i + size) - 1,
                                        pk_code=13 if self._custom_filters else 0) for i in range(0, n, size)]

    def _still_as_backed_up(self, expected: bytes) -> bool:
        if self.read_slot() != SLOT_CUSTOM:
            return False
        self.read_eq()
        return self._seen == expected

    def write_eq(self, eq: HwEq, slot: int) -> None:
        self.check_write(eq, slot)
        expected, self._expected = self._expected, None
        self._sent = None
        if expected is not None:
            try:
                same = self._still_as_backed_up(expected)
            except (DeviceError, OSError) as e:
                raise BackupStale(f"{e} Nothing was written.") from e
            if not same:
                raise BackupStale(f"The {self.info.model}'s EQ changed while it was being backed up (was another "
                                  "preset picked?). Nothing was written.")
        self._select_custom()
        packets = self._packets(eq)
        head = 4 if self._has_pregain_header else 2
        self._sent = packets[0][2:head] + b"".join(p[head:] for p in packets)
        for p in packets:
            # U.C.T.S. and Ultrasonic store a write without ever answering it, and others answer one they ignore:
            # only the read-back below counts
            with contextlib.suppress(DeviceTimeout):
                self._request(gaia3.CMD_SET_CONFIG, p)
            self._sleep(STEP_WAIT_S)
        for attempt in range(VERIFY_READS):
            self._sleep(SETTLE_S)
            try:
                self.read_eq()
            except DeviceError:
                if attempt == VERIFY_READS - 1:
                    raise
                continue
            if self._seen == self._sent:
                return
        # still different: service.py reads once more and says what

    def exact_diffs(self) -> list[str]:
        if not self.info.params.get("exact") or self._sent is None or self._seen == self._sent:
            return []
        count = self.info.profile.max_bands
        head = 2 if self._has_pregain_header else 0
        diffs = []
        if self._seen[:head] != self._sent[:head]:
            diffs.append("pre-gain: not exactly what was written")
        for i in range(count):
            at = head + BAND_LEN * i
            if self._seen[at:at + BAND_LEN] != self._sent[at:at + BAND_LEN]:
                diffs.append(f"band {i + 1}: not exactly what was written")
        return diffs

    def _select_custom(self) -> None:
        with contextlib.suppress(DeviceTimeout):
            self._request(gaia3.CMD_SET_EQ_SET, bytes([SLOT_CUSTOM]))
        for _ in range(VERIFY_READS):
            self._sleep(STEP_WAIT_S)
            if self.read_slot() == SLOT_CUSTOM:
                return
            self._sleep(SETTLE_S)
        raise DeviceProtocolError(f"The {self.info.model} didn't switch to its Custom EQ.")

    def select_slot(self, slot: int) -> None:
        self._check_slot(slot)
        self._selected = True
        self._select_custom()

    def put_back(self, slot: int) -> None:
        if self._selected:
            raise DeviceUnsupported("The preset that was playing can't be selected safely from SquigMatch: pick it "
                                    "again in the MOONDROP app or on the device.")

    def set_enabled(self, on: bool) -> None:
        if not on:
            raise DeviceUnsupported(f"{self.info.model} can't switch its EQ off from SquigMatch.")
        self.select_slot(SLOT_CUSTOM)


DRIVER = MoondropBtDriver


def make_driver(info: DeviceInfo, transport, **kw) -> Driver:
    return MoondropBtDriver(info, transport, **kw)
