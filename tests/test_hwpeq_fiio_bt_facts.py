"""FiiO over Bluetooth: slots, filter types and band formats, as FiiO's own app uses them."""
import struct

import pytest

from squigmatch.hwpeq import bluetooth, fiio, fiio_bt, registry
from squigmatch.hwpeq.model import DeviceUnsupported, HwBand, HwEq

ADDR = "40:ED:98:00:00:01"


def info_of(name):
    return bluetooth.identify_bluetooth(name, ADDR)


class Device:
    """Answers band-by-band reads and keeps what is written, with or without a filter type in each band."""

    def __init__(self, info, typed):
        self.wire = info.params["wire"]
        self.proto, self.typed, self.queue, self.writes = info.params["proto"], typed, [], []
        self.bands = {(s, i): struct.pack(">hHHB", 0, 1000, 100, 0) for s in range(3) for i in range(10)}
        self.gain = {s: 0 for s in range(3)}
        self.slot = info.slots[0].id

    def _reply(self, cmd, payload):
        hi, lo = cmd >> 8, cmd & 0xFF
        if self.proto == "tws1":
            pdu = bytes([0x00, 0x1D, 0xCD, lo]) + payload
        elif self.proto == "legacy":
            pdu = bytes([0x00, 0x0A, 0x80 | hi, lo, 0x00]) + payload
        else:
            head = b"\x00\x1D\xCD" if self.wire == "v3" else b"\x00\x0A\x84"
            pdu = head + bytes([hi, 0x00, lo]) + payload
        self.queue.append(pdu)

    def write(self, _report, data):
        pdu = data[4:] if data[0] == 0xFF else data     # SPP: FF 01 00 <len> before the message
        if self.proto == "tws1":
            cmd, p = pdu[3], pdu[4:]
        elif self.proto == "legacy":
            cmd, p = (pdu[2] << 8) | pdu[3], pdu[4:]
        else:
            cmd, p = (pdu[3] << 8) | pdu[4], pdu[5:]
        self.writes.append((cmd, bytes(p)))
        if cmd in (0x0301, 0x0419, 0x17):
            self._reply(cmd, b"\x01")
        elif cmd in (0x0304, 0x0435, 0x1B):
            self._reply(cmd, bytes([self.slot]))
        elif cmd in (0x0302, 0x041A, 0x19):
            body = self.bands[p[0], p[1]]
            self._reply(cmd, bytes(p[:2]) + (body if self.typed else body[:6]))
        elif cmd in (0x0308, 0x0451, 0x2C):
            self._reply(cmd, bytes([p[0]]) + struct.pack(">h", self.gain[p[0]]))
        else:
            if cmd in (0x1302, 0x0409, 0x18):
                assert len(p) == (9 if self.typed else 8), "a band in a form this device doesn't use"
                self.bands[p[0], p[1]] = bytes(p[2:]) + (b"" if self.typed else b"\x00")
            elif cmd in (0x1308, 0x0452, 0x2B):
                self.gain[p[0]] = struct.unpack(">h", p[1:3])[0]
            elif cmd in (0x1304, 0x0423, 0x1A):
                self.slot = p[0]
            self._reply(cmd, b"")

    def read(self, _timeout=0):
        return (0, self.queue.pop(0)) if self.queue else None

    def close(self):
        pass


def driver(name, typed):
    info = info_of(name)
    dev = Device(info, typed)
    return fiio_bt.FiioBtDriver(info, dev, sleep=lambda _s: None, timeout_ms=1), dev


EQ = HwEq(tuple(HwBand("PK", 100.0 * (i + 1), -1.5, 1.2, True) for i in range(10)), -3.0)


@pytest.mark.parametrize("name, typed, slot, position", [
    ("FIIO K7", False, 8, 1), ("FIIO K9 Pro", False, 9, 2), ("FIIO Q7", False, 4, 0),
    ("FIIO FW3", False, 5, 2), ("FIIO FW3", True, 3, 0), ("FIIO BTR7", True, 8, 1), ("FIIO Q15", False, 9, 2),
    ("FIIO UTWS5", False, 8, 1), ("FIIO UTWS5", True, 9, 2), ("FIIO FW5", False, 4, 1), ("FIIO FW5", True, 5, 2)])
@pytest.mark.parametrize("read_first", [True, False])
def test_an_eq_lands_in_the_chosen_slot_in_the_form_the_device_uses(name, typed, slot, position, read_first):
    drv, dev = driver(name, typed)
    if read_first:
        assert len(drv.read_slot_eq(slot).bands) == 10
    drv.write_eq(EQ, slot)
    assert {s for (s, _i), b in dev.bands.items() if b != struct.pack(">hHHB", 0, 1000, 100, 0)} == {position}
    assert dev.gain == {s: (-30 if s == position else 0) for s in range(3)} and dev.slot == slot
    back = drv.read_slot_eq(slot)
    assert [(b.type, b.fc, b.gain, b.q) for b in back.bands] == [(b.type, b.fc, b.gain, b.q) for b in EQ.bands]
    assert back.pregain == -3.0


def test_a_shelf_is_refused_before_anything_is_sent_when_the_device_has_no_filter_types():
    drv, dev = driver("FIIO FW3", False)
    drv.read_slot_eq(3)
    dev.writes.clear()
    with pytest.raises(DeviceUnsupported):
        drv.write_eq(HwEq((HwBand("LSC", 100.0, 2.0, 0.7, True),) + EQ.bands[1:], 0.0), 3)
    assert dev.writes == []


def test_a_band_reply_of_unknown_length_is_not_turned_into_bands():
    assert fiio_bt.decode_bands_payload(bytes(11)) == ()
    assert fiio_bt.decode_bands_payload(bytes(5)) == ()


@pytest.mark.parametrize("name", [
    "FIIO BTR3", "FIIO BTR3K", "FIIO BTR5", "FIIO BTR5 2021", "FIIO EH3 NC", "FIIO LC-BT1", "FIIO LC-BT2", "FIIO Q5s",
    "FIIO Q5s-TC", "FIIO BR13", "FIIO K15", "FIIO K17", "FIIO K17 R2R", "FIIO K19"])
def test_models_we_would_have_to_guess_at_are_shown_but_not_offered(name):
    assert info_of(name).family == "unsupported"


@pytest.mark.parametrize("name, types, gain", [
    ("FIIO BTR17", {"PK", "LSC", "HSC"}, (-12, 12)), ("FIIO BTR19", set(fiio.TYPES_7), (-12, 12)),
    ("FIIO BTR25", set(fiio.TYPES_7), (-12, 12)), ("FIIO EH11", {"PK", "LSC", "HSC"}, (-12, 12)),
    ("FIIO EH13", set(fiio.TYPES_7), (-12, 12)), ("FIIO K7", {"PK"}, (-12, 12)),
    ("FIIO BR15 R2R", set(fiio.TYPES_7) - {"HPQ"}, (-24, 12)),
    ("FIIO RETRO BOX", set(fiio.TYPES_7) - {"BP", "AP"}, (-12, 12)),
    ("FIIO RETRO NANO", set(fiio.TYPES_7), (-12, 12))])
def test_filters_and_gain_are_what_the_makers_app_offers(name, types, gain):
    info = info_of(name)
    assert set(info.types) == types and (info.profile.gain_min, info.profile.gain_max) == gain
    assert info.profile.shelves is ("LSC" in types)


@pytest.mark.parametrize("product, missing", [
    ("FIIO BR15 R2R", "BP"), ("FIIO BT11", "BP"), ("FIIO AIR LINK", "BP"), ("SNOWSKY MAGE", "HSC"), ("FIIO FG3", "AP"),
    ("FIIO GAME ENGINE", "AP"), ("FIIO GAME ENGINE MINI", "AP"), ("FIIO JD1 GAMING", "AP")])
def test_usb_models_dont_offer_a_filter_the_makers_app_leaves_out(product, missing):
    info = registry.identify(_candidate(product))
    assert set(info.types) == set(fiio.TYPES_7) - {missing}


def _candidate(product):
    from tests.test_hwpeq_moondrop_v4 import _cand
    return _cand(0x2972, {"FIIO BT11": 0x4032, "FIIO AIR LINK": 0x4033}.get(product, 0x7F01), product)


def test_the_garden_is_shown_but_not_offered():
    """Its chip takes the EQ through another command; ours would have landed where it expects filter coefficients."""
    assert info_of("MOONDROP The Garden").family == "unsupported"
    assert info_of("The Garden") is None


@pytest.mark.parametrize("name", ["TANCHJIM-MINO", "TANCHJIM-REVO", "TANCHJIM-SOVA", "TANCHJIM-RITA", "TANCHJIM-ECHO"])
def test_tanchjim_earbuds_are_shown_but_not_offered(name):
    assert info_of(name).family == "unsupported"
