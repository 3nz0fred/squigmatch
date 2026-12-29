"""FiiO packets, model table, and the driver against a simulated device."""
import pytest

from squigmatch.hwpeq import fiio, registry
from squigmatch.hwpeq.driver import driver_for
from squigmatch.hwpeq.fiio import (FiioDriver, band_packet, decode_band, decode_gain, encode_gain, get_packet,
                                    parse_reply, set_packet)
from squigmatch.hwpeq.model import (DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq)
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport, HidapiTransport
from tests.hwpeq_sim import SimFiio, candidate, reply


def hexb(b):
    return bytes(b).hex(" ").upper()


def make(model_candidate=None, **sim_kw):
    info = identify(model_candidate or candidate())
    sim = SimFiio(**sim_kw)
    tr = FakeTransport(sim)
    sleeps = []
    return FiioDriver(info, tr, sleep=sleeps.append), tr, sim, sleeps


# ------------------------------------------------------------------ packets
def test_band_packet_exact_bytes():
    pkt = band_packet(3, HwBand("PK", 1000, -2.5, 0.71))
    assert hexb(pkt) == "AA 0A 00 00 15 08 03 FF E7 03 E8 00 47 00 00 EE"


def test_band_packet_shelf_types():
    assert hexb(band_packet(0, HwBand("LSC", 105, 3.0, 0.7))) == "AA 0A 00 00 15 08 00 00 1E 00 69 00 46 01 00 EE"
    assert band_packet(1, HwBand("HSC", 8000, -1.0, 0.7))[13] == 2


def test_disabled_band_is_sent_as_zero_gain():
    assert band_packet(0, HwBand("PK", 500, 6.0, 1.0, enabled=False))[7:9] == b"\x00\x00"


def test_gain_encoding_signed_big_endian():
    assert encode_gain(-2.5) == b"\xFF\xE7"
    assert encode_gain(12) == b"\x00\x78"
    assert decode_gain(b"\xFF\xE7") == -2.5
    assert hexb(set_packet(0x17, encode_gain(-2.5))) == "AA 0A 00 00 17 02 FF E7 00 EE"


def test_get_and_set_packets():
    assert hexb(get_packet(0x16)) == "BB 0B 00 00 16 00 00 EE"
    assert hexb(get_packet(0x15, b"\x02")) == "BB 0B 00 00 15 01 02 00 EE"
    assert hexb(set_packet(0x18, b"\x0A")) == "AA 0A 00 00 18 01 0A 00 EE"
    assert hexb(set_packet(0x19, b"\x08")) == "AA 0A 00 00 19 01 08 00 EE"


def test_parse_reply_and_decode_band():
    r = bytes.fromhex("BB 0B 00 05 15 08 02 FF E7 03 E8 00 47 00 00 EE 5A".replace(" ", ""))
    cmd, data = parse_reply(r)
    assert cmd == 0x15
    idx, band = decode_band(data)
    assert idx == 2 and band == HwBand("PK", 1000.0, -2.5, 0.71)


def test_decode_band_q_zero_means_one_and_bad_type():
    _, band = decode_band(bytes([0, 0, 10, 0x03, 0xE8, 0, 0, 1]))
    assert band.q == 1.0 and band.type == "LSC"
    with pytest.raises(DeviceProtocolError):
        decode_band(bytes([0, 0, 10, 0x03, 0xE8, 0, 50, 99]))
    with pytest.raises(DeviceProtocolError):
        decode_band(b"\x00\x01")
    with pytest.raises(DeviceProtocolError):
        parse_reply(b"\xBB\x0B")


def test_type_codes_beyond_three():
    assert [fiio.TYPE_CODES[t] for t in ("BP", "LPQ", "HPQ", "AP")] == [3, 4, 5, 6]


# ------------------------------------------------------------------ identify
def test_identify_ka15():
    info = identify(candidate())
    assert info.family == "fiio" and info.model == "FiiO KA15" and info.params["report_id"] == 7
    assert info.profile.max_bands == 10 and info.profile.gain_min == -12 and info.profile.gain_max == 12
    assert [s.id for s in info.slots if s.writable] == [7, 8, 9]
    assert [s.name for s in info.slots if s.writable] == ["USER1", "USER2", "USER3"]
    assert info.disabled_slot == 10
    assert [s.id for s in info.slots if not s.writable] == [0, 1, 2, 3, 4, 5, 6]
    assert info.key == "2972:0104:FiiO KA15"
    assert "BP" in info.types


def test_identify_ka17_slot_map_and_report_id():
    info = identify(candidate(pid=0x0093, product="FiiO KA17"))
    assert info.params["report_id"] == 1
    assert [(s.id, s.name) for s in info.slots if s.writable] == [(4, "USER1"), (8, "USER2"), (9, "USER3")]


def test_identify_style_b_and_ja11_and_others_by_pid():
    qx13 = identify(candidate(pid=0x0128, product=""))
    assert qx13.model == "FiiO QX13" and qx13.profile.gain_min == -24
    assert [s.id for s in qx13.slots if s.writable] == list(range(160, 170)) and qx13.disabled_slot == 240
    ja = identify(candidate(pid=0x0102, product=""))
    assert ja.profile.max_bands == 5 and ja.params["report_id"] == 2
    assert identify(candidate(pid=0x0126, product="")).model == "SnowSky Melody"
    assert identify(candidate(pid=0x4016, product="")).model == "FiiO Oak Nano"


def test_identify_by_product_name():
    retro = identify(candidate(pid=0x9999, product="RETRO NANO"))
    assert retro.model == "FiiO Retro Nano" and retro.disabled_slot == 11
    btr17 = identify(candidate(pid=0x9999, product="FIIO BTR17"))
    assert btr17.params["save_cmd"] == 0x19 and btr17.types == fiio.TYPES_7
    assert not identify(candidate(pid=0x9999, product="FiiO K19")).supported      # another protocol
    assert identify(candidate(pid=0x9999, product="FiiO K13 R2R")).params["switch_cmd"] == 0x1A
    assert identify(candidate(pid=0x4032, product="FIIO BT11")).family == "fiio"
    assert identify(candidate(pid=0x9999, product="FiiO BTR13")).disabled_slot == 11
    assert identify(candidate(pid=0x9999, product="FiiO KA15")).model == "FiiO KA15"
    assert not identify(candidate(pid=0x9999, product="FiiO K15")).supported


def test_identify_btr5_and_btr11_unsupported():
    for product in ("FiiO BTR5", "FIIO BTR11"):
        info = identify(candidate(pid=0x0777, product=product))
        assert info.family == "unsupported" and not info.supported
        assert info.note == "EQ on this model is Bluetooth-only (FiiO Control app); no USB PEQ is known."


def test_identify_unknown_and_topping():
    info = identify(candidate(vid=0x1234, pid=0xABCD, product="Mystery DAC"))
    assert info.family == "unsupported" and "1234:ABCD isn't in the list yet" in info.note
    topping = identify(candidate(vid=0x152A, pid=0x8001, product="TOPPING D90"))
    assert topping.family == "unsupported" and "no PEQ" in topping.note
    # an unknown FiiO-VID product is unknown, not guessed
    assert "2972:FFFF" in identify(candidate(pid=0xFFFF, product="FiiO Mystery")).note


def test_registry_skips_family_modules_that_dont_exist_yet():
    assert [m.FAMILY for m in registry.families()][0] == "fiio"
    assert registry.family_module("walkplay") is None or registry.family_module("walkplay").FAMILY == "walkplay"


def test_driver_for():
    info = identify(candidate())
    assert isinstance(driver_for(info, FakeTransport()), FiioDriver)
    with pytest.raises(DeviceUnsupported):
        driver_for(identify(candidate(pid=0x0777, product="FiiO BTR5")), FakeTransport())


# ------------------------------------------------------------------ driver
EQ = HwEq((HwBand("PK", 100.0, 3.0, 1.0), HwBand("LSC", 105.0, -2.5, 0.7), HwBand("HSC", 8000.0, 1.5, 0.71)), -4.0)


def test_write_then_read_round_trip():
    d, tr, sim, _ = make()
    d.write_eq(EQ, 8)
    assert sim.saved[8] == EQ and sim.active == 8
    assert d.read_slot() == 8
    assert d.read_eq() == EQ


def test_write_sequence_and_waits():
    d, tr, sim, sleeps = make()
    d.write_eq(EQ, 8)
    seq = [(w[1][4], w[1][6:6 + w[1][5]]) for w in tr.writes if w[1][0] == 0xAA]
    assert [c for c, _ in seq] == [0x17, 0x18, 0x15, 0x15, 0x15, 0x19, 0x16]
    assert seq[1][1] == b"\x03" and seq[5][1] == b"\x08" and seq[6][1] == b"\x08"
    # pre-gain, count, three bands, before the save, after the save, after the slot change
    assert sleeps == [0.1, 0.1, 0.1, 0.1, 0.1, 0.1, 0.2, 0.1]
    assert all(rid == 7 for rid, _ in tr.writes)


def test_never_sends_reset_commands():
    d, tr, sim, _ = make()
    d.write_eq(EQ, 7)
    d.read_eq()
    assert not {0x1B, 0x1C} & {w[1][4] for w in tr.writes}


def test_read_handles_out_of_order_replies():
    bands = [HwBand("PK", 200.0 * (i + 1), i - 2.0, 1.0 + i / 10) for i in range(5)]
    d, tr, sim, _ = make(bands=bands, pregain=-1.5, out_of_order=True)
    slot, count = d._ask((fiio.CMD_SLOT, b"", fiio.CMD_SLOT, "slot"), (fiio.CMD_COUNT, b"", fiio.CMD_COUNT, "count"))
    assert slot[0] == sim.active and count[0] == 5
    sim.out_of_order = False
    assert d.read_eq() == HwEq(tuple(bands), -1.5)


def test_read_ignores_stale_input():
    d, tr, sim, _ = make(active=9)
    tr.push(7, reply(0x16, [3]))  # a late answer to some earlier request
    tr.push(7, b"\x01\x02")       # junk
    assert d.read_slot() == 9


def test_timeout_raises_device_timeout():
    info = identify(candidate())
    d = FiioDriver(info, FakeTransport(lambda rid, p: []), sleep=lambda s: None)
    with pytest.raises(DeviceTimeout):
        d.read_eq()
    with pytest.raises(DeviceTimeout):
        d.read_slot()


def test_unrelated_reports_dont_count_as_replies():
    info = identify(candidate())
    tr = FakeTransport(lambda rid, p: [(7, b"\x05\x00\x00\x00\x00\x00\x00")])
    with pytest.raises(DeviceTimeout):
        FiioDriver(info, tr, sleep=lambda s: None).read_slot()


def test_write_refusals_send_nothing():
    d, tr, sim, _ = make()
    with pytest.raises(DeviceUnsupported, match="user slot"):
        d.write_eq(EQ, 3)  # factory preset
    with pytest.raises(DeviceUnsupported, match="user slot"):
        d.write_eq(EQ, 99)
    with pytest.raises(DeviceUnsupported, match="Band 1"):
        d.write_eq(HwEq((HwBand("PK", 100, 20.0, 1.0),)), 7)  # gain outside +-12
    with pytest.raises(DeviceUnsupported, match="stores 10"):
        d.write_eq(HwEq(tuple(HwBand("PK", 100 + i, 1.0, 1.0) for i in range(11))), 7)
    j, jtr, _, _ = make(candidate(pid=0x0102, product=""), active=3)
    with pytest.raises(DeviceUnsupported, match="BP"):
        j.write_eq(HwEq((HwBand("BP", 100, 1.0, 1.0),)), 3)
    assert tr.writes == [] and jtr.writes == []


def test_empty_eq_writes_one_flat_band():
    d, tr, sim, _ = make()
    d.write_eq(HwEq(()), 7)
    assert sim.saved[7].bands == (HwBand("PK", 1000.0, 0.0, 1.0),)


def test_fixed_count_device_gets_flat_bands_after_the_written_ones():
    d, tr, sim, _ = make(bands=[HwBand("PK", 500.0, 6.0, 2.0)] * 10, fixed_count=10)
    d.write_eq(EQ, 7)
    saved = sim.saved[7].bands
    assert saved[:3] == EQ.bands and len(saved) == 10
    assert all(b.gain == 0.0 and b.type == "PK" for b in saved[3:])


def test_select_slot_and_enable_toggle():
    d, tr, sim, _ = make(active=8)
    d.set_enabled(False)
    assert sim.active == 10
    d.set_enabled(True)
    assert sim.active == 8
    d.select_slot(9)
    assert sim.active == 9
    with pytest.raises(DeviceUnsupported):
        d.select_slot(55)


def test_enable_without_known_off_slot_is_refused():
    from dataclasses import replace
    info = replace(identify(candidate()), disabled_slot=None)
    d = FiioDriver(info, FakeTransport(SimFiio()), sleep=lambda s: None)
    with pytest.raises(DeviceUnsupported):
        d.set_enabled(False)


def test_k13_uses_explicit_switch():
    d, tr, sim, _ = make(candidate(pid=0x9999, product="FiiO K13 R2R"), active=160)
    d.set_enabled(False)
    assert tr.writes[-1][1][4] == 0x1A and tr.writes[-1][1][6] == 0


def test_dac_settings_default():
    d, *_ = make()
    assert d.dac_settings() == {}
    with pytest.raises(DeviceUnsupported):
        d.set_dac_setting("filter", 1)


# ------------------------------------------------------------------ transports
def test_packet_log_keeps_last_twenty():
    tr = FakeTransport(lambda rid, p: [(7, reply(0x16, [1]))])
    for i in range(30):
        tr.write(7, bytes([i]))
        tr.read(10)
    assert len(tr.sent) == 20 and len(tr.received) == 20
    assert tr.sent[-1] == "07: 1D" and "Received" in tr.report()


def test_hidapi_transport_without_module_gives_plain_error(monkeypatch):
    import sys
    from squigmatch.hwpeq.model import DeviceError
    monkeypatch.setitem(sys.modules, "hid", None)  # makes `import hid` raise ImportError
    with pytest.raises(DeviceError, match="hidapi"):
        HidapiTransport(b"path")


def test_user_reported_devices_identify():
    """Device reports from the user's own hardware (8.6.0-beta.1 showed all three as unsupported)."""
    from squigmatch.hwpeq.discovery import UsbCandidate
    from squigmatch.hwpeq.registry import identify
    cases = [(UsbCandidate(0x2972, 0x0104, "FIIO KA15", "FIIO", "", "p", 0, 0x000C), "FiiO KA15"),
             (UsbCandidate(0x2972, 0x0126, "SNOWSKY Melody", "FIIO", "", "p", 0, 0x000C), "SnowSky Melody"),
             (UsbCandidate(0x0A12, 0x4007, "RETRO NANO", "FiiO", "ABCDEF0123456789", "p", 2, 0xFFA0), "FiiO Retro Nano"),
             (UsbCandidate(0x2972, 0x0088, "FIIO BTR17", "GuangZhou FiiO Electronics Co.,Ltd", "", "p", 3, 0x0001),
              "FiiO BTR17")]
    for c, model in cases:
        info = identify(c)
        assert (info.family, info.model) == ("fiio", model)


def test_families_are_imported_by_name():
    """PyInstaller only bundles modules it can see imported; a computed importlib name hid every family."""
    import inspect
    from squigmatch.hwpeq import registry
    src = inspect.getsource(registry)
    assert "import_module" not in src
    assert [m.FAMILY for m in registry.families()] == list(registry.FAMILY_MODULES)


def test_generic_conexant_dongle_has_a_reason():
    from squigmatch.hwpeq.discovery import UsbCandidate
    from squigmatch.hwpeq.registry import identify
    info = identify(UsbCandidate(0x3302, 0x3349, "DUYOU CX31993+97220PROMAX", "TTGK Technology Co.,Ltd", "", "p", 2,
                                 0x000C))
    assert info.family == "unsupported" and "Conexant" in info.note



# Replies captured from the user's own devices (8.6.0-beta.1 follow-up), minus the zero padding.
def _hx(s):
    return bytes.fromhex(s.replace(" ", ""))


KA15_REPLIES = [
    "BB 0B 00 39 16 01 07 CA EE", "BB 0B 00 3B 18 01 0A C4 EE",
    "BB 0B 00 3C 15 08 00 00 14 00 17 00 64 00 4B EE", "BB 0B 00 3D 15 08 01 00 00 00 7D 00 64 00 D1 EE",
    "BB 0B 00 3E 15 08 02 FF EC 04 EC 00 64 00 51 EE", "BB 0B 00 3F 15 08 03 00 00 07 D0 00 64 00 81 EE",
    "BB 0B 00 40 15 08 04 00 1E 0A D2 00 64 00 9C EE", "BB 0B 00 41 15 08 05 FF C0 1D 7E 01 2D 00 CF EE",
    "BB 0B 00 42 15 08 06 00 2C 29 CC 00 64 00 B1 EE", "BB 0B 00 43 15 08 07 FF F2 2B 5C 00 C8 00 37 EE",
    "BB 0B 00 44 15 08 08 00 1C 3E 80 00 64 00 F6 EE", "BB 0B 00 45 15 08 09 00 00 46 50 00 64 00 14 EE",
    "BB 0B 00 46 17 02 00 46 28 EE",
]


def _replay(product, pid, replies):
    from squigmatch.hwpeq.discovery import UsbCandidate
    from squigmatch.hwpeq.fiio import FiioDriver, match
    from squigmatch.hwpeq.transport import FakeTransport
    info = match(UsbCandidate(0x2972, pid, product, "FIIO", "", "p", 0, 0x000C))
    by_cmd = {}
    for r in replies:
        b = _hx(r)
        by_cmd[(b[4], b[6]) if b[4] == 0x15 else b[4]] = b

    def responder(rid, payload):
        cmd = payload[4]
        key = (cmd, payload[6]) if cmd == 0x15 else cmd
        return [(7, by_cmd[key])] if key in by_cmd else []

    return FiioDriver(info, FakeTransport(responder), sleep=lambda s: None, timeout_ms=0)


def test_ka15_capture_decodes():
    eq = _replay("FIIO KA15", 0x0104, KA15_REPLIES).read_eq()
    assert len(eq.bands) == 10 and eq.pregain == 7.0
    b = eq.bands[5]
    assert (b.type, b.fc, b.gain, b.q) == ("PK", 7550.0, -6.4, 3.01)
    assert (eq.bands[2].fc, eq.bands[2].gain) == (1260.0, -2.0)


def test_melody_eq_off_slot_has_no_bands():
    replies = ["BB 0B 00 93 16 01 F0 8F EE", "BB 0B 00 95 18 01 0A 78 EE", "BB 0B 00 A0 17 02 00 1E 77 EE"]
    # the band replies as captured (seq 0x96 + index; check bytes of 5..9 straight from the capture)
    checks = ("EA", "7C", "5E", "C8", "7E", "E8", "34", "A2", "3E", "A8")
    replies += [f"BB 0B 00 {0x96 + i:02X} 15 08 {i:02X} 00 00 00 00 00 00 00 {checks[i]} EE" for i in range(10)]
    drv = _replay("SNOWSKY Melody", 0x0126, replies)
    drv.select_slot(240)                     # the Melody's slot answer is only true straight after a select
    assert drv.read_slot() == 240
    eq = drv.read_eq()
    assert eq.bands == () and eq.pregain == 3.0


# ---------------------------------------------------------------- reply check byte and resends (Android, 9.0.1)
# Real replies (PC and Android captures of a KA15 and a SnowSky Melody): every one ends <CRC-8/MAXIM> EE.
GOLDEN_REPLIES = (
    "BB 0B 00 95 18 01 0A 78 EE", "BB 0B 00 03 16 01 0A 64 EE", "BB 0B 00 06 16 01 0A E5 EE",
    "BB 0B 00 00 16 01 00 92 EE", "BB 0B 00 71 16 01 F0 C1 EE", "BB 0B 00 93 16 01 F0 8F EE",
    "BB 0B 00 39 16 01 07 CA EE", "BB 0B 00 3B 18 01 0A C4 EE", "BB 0B 00 A0 17 02 00 1E 77 EE",
    "BB 0B 00 46 17 02 00 46 28 EE", "BB 0B 00 45 15 08 09 00 00 46 50 00 64 00 14 EE",
    "BB 0B 00 3C 15 08 00 00 14 00 17 00 64 00 4B EE", "BB 0B 00 41 15 08 05 FF C0 1D 7E 01 2D 00 CF EE",
)


def test_golden_replies_pass_the_check_byte():
    from squigmatch.hwpeq.fiio import reply_check
    for hexs in GOLDEN_REPLIES:
        frame = bytes.fromhex(hexs) + bytes(40)   # input reports arrive zero-padded
        assert reply_check(frame) is True, hexs


def test_reply_check_flags_damage_and_skips_other_framing():
    from squigmatch.hwpeq.fiio import reply_check
    good = bytearray.fromhex("BB 0B 00 95 18 01 0A 78 EE")
    bad = bytearray(good)
    bad[6] = 0x0B                              # one data bit flipped
    assert reply_check(bytes([0xBB, 0x0B])) is None
    assert reply_check(bytes([0xBB, 0x0B])) is None
    assert reply_check(bytes([0xBB, 0x0B])) is None


def test_damaged_reply_is_dropped_once_the_device_is_known_to_send_checks():
    # The first slot reply proves the device sends check bytes. The next one arrives damaged (0xA0 -> 0xA1 without
    # a new check byte): it is dropped and, as nothing else arrives, the GET goes out again and gets a good reply.
    good = [bytes.fromhex("BB 0B 00 71 16 01 F0 C1 EE"), None, bytes.fromhex("BB 0B 00 73 16 01 A0 00 EE")]
    good[2] = good[2][:7] + bytes([fiio.crc8_maxim(good[2][:7]), 0xEE])
    damaged = good[2][:6] + bytes([0xA1]) + good[2][7:]
    queue = [good[0], damaged, good[2]]

    def responder(rid, payload):
        return [(7, queue.pop(0))] if payload[0] == 0xBB and queue else []
    tr = FakeTransport(responder)
    drv = FiioDriver(fiio.match(candidate()), tr, sleep=lambda s: None)
    assert drv.read_slot() == 0xF0
    assert drv.read_slot() == 0xA0
    assert sum(1 for _rid, p in tr.writes if p[0] == 0xBB) == 3     # one GET resent after the damaged reply


def test_unchecked_framing_is_still_accepted():
    # a model whose replies don't carry the check byte (all zero here) must keep working
    tr = FakeTransport(lambda rid, p: [(7, bytes([0xBB, 0x0B, 0x00, 0x01, 0x16, 0x01, 0xA0, 0x00, 0xEE]))]
                       if p[0] == 0xBB else [])
    drv = FiioDriver(fiio.match(candidate()), tr, sleep=lambda s: None)
    assert drv.read_slot() == 0xA0


def test_a_lost_reply_is_asked_for_again():
    sim = SimFiio(bands=[HwBand("PK", 100.0, 3.0, 1.0)], lose_replies=1)
    tr = FakeTransport(sim)
    drv = FiioDriver(fiio.match(candidate()), tr, sleep=lambda s: None)
    eq = drv.read_eq()
    assert [b.gain for b in eq.bands] == [3.0]
    gets = [p[4] for _rid, p in tr.writes if p[0] == 0xBB]
    assert gets[:3] == [0x16, 0x16, 0x18]      # only the lost slot GET is resent


def test_two_lost_replies_in_a_row_fail_cleanly():
    sim = SimFiio(lose_replies=2)
    drv = FiioDriver(fiio.match(candidate()), FakeTransport(sim), sleep=lambda s: None)
    with pytest.raises(DeviceTimeout):
        drv.read_slot()


# ------------------------------------------------------------------ phase 2 protocol hardening
def test_parse_reply_slices_strictly_by_length_byte():
    r = _hx("BB 0B 00 00 16 01 04 00 EE 3E 00 00 00")
    cmd, data = parse_reply(r)
    assert cmd == 0x16 and data == b"\x04"
    with pytest.raises(DeviceProtocolError):
        parse_reply(_hx("BB 0B 00 00 15 08 00 01"))


def test_unchecked_zero_crc_match_cannot_latch_crc_checking():
    # Regression from logs/hw_tests/20261214_214946_test.json (Retro Nano USB): band 7 (idx 6) had
    # crc8_maxim == 0x00, matching the 0x00 trailer byte before 0xEE; that must NOT latch _checked=True
    # and cause band 8 (idx 7, crc8_maxim == 0x09 != 0x00) to be dropped.
    from squigmatch.hwpeq.discovery import UsbCandidate
    retro = fiio.match(UsbCandidate(0x0A12, 0x4007, "RETRO NANO", "FiiO", "S", "p", 3, 0xFF00))
    band6 = _hx("BB 0B 00 00 15 08 06 00 2F 07 D0 00 47 00 00 EE") + bytes(48)
    band7 = _hx("BB 0B 00 00 15 08 07 00 2B 0F A0 00 47 00 00 EE") + bytes(48)
    assert fiio.reply_check(band6) is True and fiio.reply_check(band7) is False

    replies = {
        0x16: _hx("BB 0B 00 00 16 01 04 00 EE") + bytes(55),
        0x18: _hx("BB 0B 00 00 18 01 0A 00 EE") + bytes(55),
        (0x15, 6): band6,
        (0x15, 7): band7,
    }
    # Fill bands 0..5 and 8..9 with 00 EE unchecked frames too
    for idx in (0, 1, 2, 3, 4, 5, 8, 9):
        replies[(0x15, idx)] = bytes([0xBB, 0x0B, 0x00, 0x00, 0x15, 0x08, idx, 0, 0, 0x03, 0xE8, 0, 0x47, 0, 0, 0xEE])

    def responder(rid, payload):
        cmd = payload[4]
        key = (cmd, payload[6]) if cmd == 0x15 else cmd
        return [(7, replies[key])] if key in replies else []

    drv = FiioDriver(retro, FakeTransport(responder), sleep=lambda s: None)
    eq = drv.read_eq()
    assert len(eq.bands) == 10
    assert eq.bands[6].fc == 2000.0 and eq.bands[7].fc == 4000.0
    assert drv._checked is False


def test_unchecked_nonzero_trailer_after_unchecked_reply_does_not_latch():
    # First reply is unchecked (ok is False), second happens to match crc8_maxim accidentally,
    # third is unchecked again: _checked must stay False.
    r0 = _hx("BB 0B 00 01 16 01 04 99 EE")  # wrong CRC
    r1_body = _hx("BB 0B 00 02 16 01 05")
    r1 = r1_body + bytes([fiio.crc8_maxim(r1_body), 0xEE])
    r2 = _hx("BB 0B 00 03 16 01 06 99 EE")  # wrong CRC
    q = [r0, r1, r2]
    drv = FiioDriver(fiio.match(candidate()), FakeTransport(lambda rid, p: [(7, q.pop(0))] if q else []),
                     sleep=lambda s: None)
    assert drv.read_slot() == 4
    assert drv.read_slot() == 5
    assert drv.read_slot() == 6
    assert drv._checked is False


def test_await_enforces_wall_clock_deadline_on_chatty_non_bb_reports():
    import time

    class ChattyTransport:
        def write(self, rid, payload):
            pass

        def read(self, timeout_ms):
            time.sleep(0.015)
            return (7, b"\x05\x00\x00\x00\x00\x00\x00")

    drv = FiioDriver(fiio.match(candidate()), ChattyTransport(), sleep=lambda s: None, timeout_ms=50)
    t0 = time.monotonic()
    with pytest.raises(DeviceTimeout, match="unrelated data"):
        drv._await(fiio.CMD_SLOT, "active slot", timeout_s=0.05)
    elapsed = time.monotonic() - t0
    assert elapsed < 0.3


def test_find_model_matches_0a12_models_by_pid():
    from squigmatch.hwpeq.discovery import UsbCandidate
    retro = identify(UsbCandidate(0x0A12, 0x4007, "", "", "", "p", 0, 0xFF00))
    oak = identify(UsbCandidate(0x0A12, 0x4016, "", "", "", "p", 0, 0xFF00))
    other = identify(UsbCandidate(0x0A12, 0x0001, "CSR8510", "", "", "p", 0, 0xFF00))
    assert (retro.family, retro.model) == ("fiio", "FiiO Retro Nano")
    assert (oak.family, oak.model) == ("fiio", "FiiO Oak Nano")
    assert other.family == "unsupported"


def test_from_catalogue_supports_all_fiio_schema_fields():
    m = fiio.from_catalogue({
        "vid": 0x2972, "pid": 0x9999, "name": "Test FiiO",
        "switch": True, "preamp": [-24, 0], "preamp_offset": 12.0,
        "pregain": False, "post_save_wait_s": 2.2,
    })
    assert m.switch_cmd == fiio.CMD_SWITCH
    assert m.preamp == (-24.0, 0.0)
    assert m.preamp_offset == 12.0
    assert m.pregain is False
    assert m.post_save_wait_s == 2.2
    for bad in ({"vid": 1, "pid": 1, "name": "x", "post_save_wait_s": -1},
                {"vid": 1, "pid": 1, "name": "x", "preamp_offset": 99},
                {"vid": 1, "pid": 1, "name": "x", "pregain": "yes"}):
        with pytest.raises(ValueError):
            fiio.from_catalogue(bad)


def test_ja11_uses_post_save_wait_s_and_k13_switch_cmd_clean():
    ja_info = identify(candidate(pid=0x0102, product="JadeAudio JA11"))
    assert ja_info.params["post_save_wait_s"] == 2.2
    sim = SimFiio(active=3)
    sleeps = []
    drv = FiioDriver(ja_info, FakeTransport(sim), sleep=sleeps.append)
    drv.write_eq(HwEq((HwBand("PK", 1000.0, 2.0, 1.0),), -3.0), 3)
    assert 2.2 in sleeps

    k13_info = identify(candidate(pid=0x9999, product="FiiO K13 R2R"))
    k13_sim = SimFiio(active=160)
    k13_sleeps = []
    k13_tr = FakeTransport(k13_sim)
    k13 = FiioDriver(k13_info, k13_tr, sleep=k13_sleeps.append)
    k13.set_enabled(False)
    k13.set_enabled(True)
    k13.select_slot(240)
    k13.select_slot(160)
    switches = [(p[4], p[6]) for _, p in k13_tr.writes if p[4] == fiio.CMD_SWITCH]
    assert switches == [(0x1A, 0), (0x1A, 1), (0x1A, 0), (0x1A, 1)]
    # Enabling a real slot sends CMD_SWITCH=1 BEFORE CMD_SLOT so EQ is on before preset switch
    tail_cmds = [(p[4], p[6]) for _, p in k13_tr.writes[-2:]]
    assert tail_cmds == [(fiio.CMD_SWITCH, 1), (fiio.CMD_SLOT, 160)]
    assert k13_sleeps == [fiio.WAIT_BANDS] * 2 + [fiio.WAIT_SLOT] * 2     # the switch twice, then two slot changes


def test_k13_enable_disable_roundtrip_updates_read_slot_and_resumes():
    from squigmatch.hwpeq import service

    k13_info = identify(candidate(pid=0x9999, product="FiiO K13 R2R"))
    k13_sim = SimFiio(active=161)
    k13 = FiioDriver(k13_info, FakeTransport(k13_sim), sleep=lambda _s: None)
    assert k13.read_slot() == 161
    k13.set_enabled(False)
    assert k13.read_slot() == k13_info.disabled_slot == 240
    assert k13._resume_slot == 161
    k13.set_enabled(True)
    assert k13.read_slot() == 161

    # Resuming when CMD_SLOT itself was set to off (240) switches back to resume_slot or first writable slot
    k13.select_slot(240)
    assert k13.read_slot() == 240
    k13.set_enabled(True, resume_slot=162)
    assert k13.read_slot() == 162

    # Ephemeral driver roundtrip through service.set_enabled
    service.set_enabled(k13, k13_info, False)
    k13_b = FiioDriver(k13_info, FakeTransport(k13_sim), sleep=lambda _s: None)
    assert k13_b.read_slot() == 240
    service.set_enabled(k13_b, k13_info, True)
    assert k13_b.read_slot() == 162


def test_from_spec_rejects_alt_users_colliding_with_factory_or_off():
    from squigmatch.hwpeq import devspec

    spec = devspec.parse_spec({
        "family": "fiio", "vid": 0x2972, "pid": 0x0104, "name": "Test Dual Bank",
        "bands": 10, "filters": ["PK", "LSC", "HSC"], "gain": [-12, 12], "q": [0.1, 10],
        "freq": [20, 20000], "preamp": [-12, 0], "slots": 2, "tested": ["developer"],
    })
    with pytest.raises(ValueError, match="alt_users"):
        fiio.from_spec(spec, {"users": [[7, "USER1"], [8, "USER2"]], "alt_users": [[0, "USER1"], [160, "USER2"]],
                              "off": 10})
    with pytest.raises(ValueError, match="alt_users"):
        fiio.from_spec(spec, {"users": [[7, "USER1"], [8, "USER2"]], "alt_users": [[10, "USER1"], [160, "USER2"]],
                              "off": 10})


def test_btr17_read_eq_reads_slot_before_count_and_write_eq_paces():
    from squigmatch.hwpeq.model import HwBand, HwEq
    btr = identify(candidate(pid=0x0088, product="FIIO BTR17"))
    assert btr.profile.verified and btr.params.get("write_pacing_s") == 0.1
    sim = SimFiio(active=160)
    sleeps = []
    sent_order = []

    class RecordingTransport(FakeTransport):
        def write(self, rid, payload):
            sent_order.append((payload[0], payload[4], len(sim.log)))
            super().write(rid, payload)

    tr = RecordingTransport(sim)
    drv = FiioDriver(btr, tr, sleep=sleeps.append)
    drv.read_eq()
    # CMD_SLOT (0x16) and CMD_COUNT (0x18) must not be burst back-to-back before CMD_SLOT is read
    slot_idx = next(i for i, (h, c, _) in enumerate(sent_order) if h == 0xBB and c == fiio.CMD_SLOT)
    count_idx = next(i for i, (h, c, _) in enumerate(sent_order) if h == 0xBB and c == fiio.CMD_COUNT)
    assert count_idx == slot_idx + 1 and sent_order[count_idx][2] > sent_order[slot_idx][2]

    sleeps.clear()
    drv.write_eq(HwEq((HwBand("PK", 1000.0, 1.5, 1.41),), -2.0), 160)
    # 1 sleep after CMD_PREGAIN + 1 sleep per band packet
    assert sleeps.count(0.1) >= 2
