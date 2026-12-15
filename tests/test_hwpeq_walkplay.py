"""WalkPlay packets, scheme table, probing and the driver against a simulated device."""
import math
import struct

import pytest

from squigmatch import squig
from squigmatch.hwpeq import service, walkplay
from squigmatch.hwpeq.driver import driver_for
from squigmatch.hwpeq.model import DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from squigmatch.hwpeq.walkplay import (WalkPlayDriver, band_payload, band_read_payload, biquad_ints, enable_payload,
                                       parse_band, parse_pregain, pregain_payload)
from tests.hwpeq_sim_more import SimWalkPlay, wp_candidate


@pytest.fixture(autouse=True)
def config_dir(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    return tmp_path


def hexb(b):
    return bytes(b).hex(" ").upper()


def make(cand=None, **sim_kw):
    info = identify(cand or wp_candidate())
    sim = SimWalkPlay(**{"real_bands": info.profile.max_bands, **sim_kw})
    tr = FakeTransport(sim)
    sleeps = []
    return WalkPlayDriver(info, tr, sleep=sleeps.append), tr, sim, sleeps


# ------------------------------------------------------------------ packets
def test_band_write_layout():
    p = band_payload(3, HwBand("PK", 1000, -2.5, 0.71))
    assert len(p) == 37
    assert hexb(p[:7]) == "01 09 18 00 03 00 00"
    assert p[27:29] == (1000).to_bytes(2, "little")
    assert p[29:31] == round(0.71 * 256).to_bytes(2, "little")
    assert p[31:33] == round(-2.5 * 256).to_bytes(2, "little", signed=True)
    assert hexb(p[33:]) == "02 00 65 00"  # PK, pad, slot 101, pad


def test_band_write_exact_bytes():
    p = band_payload(0, HwBand("PK", 1000, 0.0, 1.0))
    ints = struct.unpack("<5i", p[7:27])
    assert ints[0] > (1 << 29)
    assert hexb(p[:7] + p[27:]) == "01 09 18 00 00 00 00 E8 03 00 01 00 00 02 00 65 00"


def test_band_type_codes():
    for t, code in (("LSC", 1), ("PK", 2), ("HSC", 3), ("LPQ", 4), ("HPQ", 5)):
        assert band_payload(0, HwBand(t, 500, 1.0, 0.7))[33] == code


def test_biquad_matches_rbj_peak():
    fc, gain, q = 2000.0, 6.0, 1.4
    A = 10 ** (gain / 40)
    w0 = 2 * math.pi * fc / 96000
    al = math.sin(w0) / (2 * q)
    a0 = 1 + al / A
    want = [(1 + al * A) / a0, -2 * math.cos(w0) / a0, (1 - al * A) / a0, 2 * math.cos(w0) / a0, -(1 - al / A) / a0]
    got = struct.unpack("<5i", biquad_ints("PK", fc, gain, q))
    for g, w in zip(got, want):
        assert g == pytest.approx(w * (1 << 30), abs=2)


def test_flat_peak_is_pass_through():
    b0, b1, b2, na1, na2 = (v / (1 << 30) for v in struct.unpack("<5i", biquad_ints("PK", 1000, 0.0, 1.0)))
    assert b0 == pytest.approx(1.0, abs=1e-8)
    assert b1 == pytest.approx(-na1, abs=1e-8) and b2 == pytest.approx(-na2, abs=1e-8)


def test_lowpass_highpass_dc_gain():
    def dc(t):
        b0, b1, b2, na1, na2 = (v / (1 << 30) for v in struct.unpack("<5i", biquad_ints(t, 1000, 0, 0.707)))
        return (b0 + b1 + b2) / (1 - na1 - na2)
    assert dc("LPQ") == pytest.approx(1.0, rel=1e-4)
    assert dc("HPQ") == pytest.approx(0.0, abs=1e-4)


def test_shelf_biquads_use_dsp_helper():
    # a +6 dB low shelf has DC gain 10**(6/20)
    b0, b1, b2, na1, na2 = (v / (1 << 30) for v in struct.unpack("<5i", biquad_ints("LSC", 200, 6.0, 0.7)))
    assert (b0 + b1 + b2) / (1 - na1 - na2) == pytest.approx(10 ** (6 / 20), rel=1e-3)


def test_read_request_and_misc_packets():
    assert hexb(band_read_payload(4)) == "80 09 00 00 04 00"
    assert hexb(pregain_payload(-3)) == "01 03 02 00 FD"
    assert hexb(walkplay.TEMP_WRITE_PAYLOAD) == "01 0A 04 00 00 FF FF 00"
    assert hexb(walkplay.FLASH_PAYLOAD) == "01 01 01 00"
    assert hexb(enable_payload(True)) == "01 01 01 65 00"
    assert hexb(enable_payload(False)) == "01 01 00 65 00"


def test_parse_band_reply_offsets():
    d = bytearray(63)
    d[0], d[1], d[4] = 0x80, 0x09, 7
    d[27:29] = (1234).to_bytes(2, "little")
    d[29:31] = (int(0.7 * 256)).to_bytes(2, "little")
    d[31:33] = (-640).to_bytes(2, "little", signed=True)
    d[33], d[35] = 3, 101
    r = parse_band(bytes(d))
    assert (r.idx, r.fc, r.gain, r.type_code, r.slot) == (7, 1234, -2.5, 3, 101)
    assert r.q == pytest.approx(0.7, abs=0.005) and r.valid
    with pytest.raises(DeviceProtocolError):
        parse_band(b"\x80\x09\x00")


def test_unset_band_is_junk():
    d = bytes([0x80, 0x09, 0xFF, 0xFF, 0x05]) + b"\xFF" * 58
    assert not parse_band(d).valid


# ------------------------------------------------------------------ identify
def test_identify_exact_pids():
    i = identify(wp_candidate(0x3302, 0x43CC))
    assert (i.family, i.model, i.profile.max_bands) == ("walkplay", "CrinEar Protocol Max", 10)
    assert i.types == ("PK", "LSC", "HSC", "LPQ", "HPQ") and i.profile.verified
    assert (i.profile.gain_min, i.profile.gain_max, i.pregain_range) == (-12.0, 12.0, (-30.0, 0.0))
    i = identify(wp_candidate(0x3302, 0x12CA))
    assert i.profile.max_bands == 8 and "HSC" not in i.types and "LPQ" in i.types
    i = identify(wp_candidate(0x35D8, 0x011C, "MOONDROP Marigold"))
    assert i.family == "walkplay" and i.profile.max_bands == 8
    i = identify(wp_candidate(0x0661, 0x0881))
    assert i.types == ("PK",) and not i.profile.verified


def test_identify_ranges_and_exact_beats_range():
    assert identify(wp_candidate(0x3302, 0x2011)).profile.max_bands == 5     # scheme 17
    assert identify(wp_candidate(0x3302, 0x2345)).profile.max_bands == 6     # scheme 19
    assert identify(wp_candidate(0x3302, 0x60C3)).params["probe_max"] == 10  # scheme 13
    assert identify(wp_candidate(0x3302, 0x1323)).types == ("PK",)           # exact scheme 20 beats 0x132x
    assert identify(wp_candidate(0x3302, 0x1322)).params["scheme"] == 13


def test_identify_unknown_is_not_walkplay():
    assert identify(wp_candidate(0x3302, 0x9999)).family == "unsupported"
    assert identify(wp_candidate(0x1234, 0x43CC)).family == "unsupported"


def test_slot_model():
    i = identify(wp_candidate())
    assert [(s.id, s.name, s.writable) for s in i.slots] == [(101, "Custom", True)]
    assert i.disabled_slot is None
    assert isinstance(driver_for(i, FakeTransport()), WalkPlayDriver)


# ------------------------------------------------------------------ driver
NEW = HwEq((HwBand("PK", 200.0, 2.0, 1.0), HwBand("HSC", 6000.0, -3.0, 0.7)), -2.0)


def test_write_sequence_and_pads():
    d, tr, sim, sleeps = make()
    d.write_eq(NEW, 101)
    w = [p for _, p in tr.writes]
    assert [p[1] for p in w[:10]] == [0x09] * 10 and [p[4] for p in w[:10]] == list(range(10))
    assert hexb(w[10]) == "01 03 02 00 FE"
    assert w[11] == walkplay.TEMP_WRITE_PAYLOAD and w[12] == walkplay.FLASH_PAYLOAD
    assert w[13] == enable_payload(True)
    assert sleeps.count(walkplay.WAIT_WRITE) == 11 and walkplay.WAIT_BANDS in sleeps
    assert all(rid == 0x4B for rid, _ in tr.writes)


def test_disabled_band_written_as_zero_gain():
    p = band_payload(0, HwBand("PK", 500, 6.0, 1.0, enabled=False))
    assert p[31:33] == b"\x00\x00"


def test_read_roundtrip_drops_pads():
    d, tr, sim, _ = make()
    d.write_eq(NEW, 101)
    eq = d.read_eq()
    assert [(b.type, b.fc) for b in eq.bands] == [("PK", 200.0), ("HSC", 6000.0)]
    assert eq.bands[0].gain == 2.0 and eq.bands[1].gain == -3.0 and eq.pregain == -2.0


@pytest.mark.parametrize("junk", ["ff", "zero", "copy0"])
def test_read_stops_at_junk_without_probe(junk):
    info = identify(wp_candidate())
    sim = SimWalkPlay(real_bands=4, junk=junk, bands=[HwBand("PK", 300.0 + 100 * i, 1.0, 1.0) for i in range(4)])
    d = WalkPlayDriver(info, FakeTransport(sim), sleep=lambda s: None)
    assert len(d.read_eq().bands) == 4


def test_negative_pregain_signed():
    d, tr, sim, _ = make()
    d.write_eq(HwEq((), -7.0), 101)
    assert sim.pregain == -7 and d.read_eq().pregain == -7.0


@pytest.mark.parametrize("junk", ["ff", "zero", "copy0"])
@pytest.mark.parametrize("real", [8, 10])
def test_band_count_probe(real, junk):
    info = identify(wp_candidate(0x3302, 0x60C3))  # scheme 13: 8 or 10
    sim = SimWalkPlay(real_bands=real, junk=junk)
    d = WalkPlayDriver(info, FakeTransport(sim), sleep=lambda s: None)
    assert d.band_count() == real
    n_reads = len(sim.log)
    assert d.band_count() == real and len(sim.log) == n_reads  # cached


def test_probe_with_nothing_valid_errors():
    info = identify(wp_candidate(0x3302, 0x60C3))
    sim = SimWalkPlay(real_bands=0)
    d = WalkPlayDriver(info, FakeTransport(sim), sleep=lambda s: None)
    with pytest.raises(DeviceProtocolError):
        d.band_count()


def test_probed_ten_band_device_gets_all_ten_written():
    info = identify(wp_candidate(0x3302, 0x60C3))
    sim = SimWalkPlay(real_bands=10)
    d = WalkPlayDriver(info, FakeTransport(sim), sleep=lambda s: None)
    d.write_eq(NEW, 101)
    assert sum(1 for p in sim.log if p[:2] == b"\x01\x09") == 10


def test_timeout_when_no_reply():
    info = identify(wp_candidate())
    d = WalkPlayDriver(info, FakeTransport(lambda r, p: []), sleep=lambda s: None)
    with pytest.raises(DeviceTimeout):
        d.read_eq()


def test_check_refuses_bad_input():
    d, *_ = make()
    with pytest.raises(DeviceUnsupported):
        d.write_eq(NEW, 5)
    with pytest.raises(DeviceUnsupported):
        d.write_eq(HwEq((HwBand("BP", 500, 0, 1),)), 101)
    with pytest.raises(DeviceUnsupported):
        d.write_eq(HwEq((HwBand("PK", 500, 13, 1),)), 101)
    with pytest.raises(DeviceUnsupported):
        d.write_eq(HwEq((), -31.0), 101)
    with pytest.raises(DeviceUnsupported):
        d.write_eq(HwEq(tuple(HwBand("PK", 500, 0, 1) for _ in range(11))), 101)


def test_enable_and_slot():
    d, tr, sim, _ = make()
    assert d.read_slot() == 101
    d.set_enabled(False)
    assert not sim.enabled and tr.writes[-1][1] == enable_payload(False)
    d.set_enabled(True)
    assert sim.enabled
    with pytest.raises(DeviceUnsupported):
        d.select_slot(3)


# ------------------------------------------------------------------ DAC settings
def test_dac_settings_roundtrip_with_settle_wait():
    d, tr, sim, sleeps = make()
    assert d.dac_settings() == {"filter": 3, "gain_mode": 0}
    d.set_dac_setting("filter", 5)
    assert tr.writes[-1][1] == bytes([0x01, 0x11, 0x01, 5]) and sleeps[-1] == walkplay.WAIT_DAC == 0.7
    d.set_dac_setting("gain_mode", 1)
    assert tr.writes[-1][1] == bytes([0x01, 0x19, 0x01, 1])
    assert d.dac_settings() == {"filter": 5, "gain_mode": 1}


def test_dac_setting_validation():
    d, tr, *_ = make()
    for name, v in (("filter", 0), ("filter", 6), ("gain_mode", 2), ("volume", 1)):
        with pytest.raises(DeviceUnsupported):
            d.set_dac_setting(name, v)
    assert tr.writes == []


def test_dac_missing_setting_is_skipped():
    info = identify(wp_candidate())
    d = WalkPlayDriver(info, FakeTransport(lambda r, p: []), sleep=lambda s: None, timeout_ms=1)
    assert d.dac_settings() == {}


# ------------------------------------------------------------------ never erase / restore
def test_forbidden_commands_cannot_be_sent():
    d, tr, *_ = make()
    for cmd in (0x05, 0x17):
        with pytest.raises(DeviceUnsupported):
            d._send(bytes([0x01, cmd, 0x00]))
        with pytest.raises(DeviceUnsupported):
            d._send(bytes([0x80, cmd, 0x00]))
    assert tr.writes == []


def test_no_driver_method_emits_0x05_or_0x17():
    d, tr, sim, _ = make()
    d.read_slot()
    d.read_eq()
    d.write_eq(NEW, 101)
    d.select_slot(101)
    d.set_enabled(False)
    d.set_enabled(True)
    d.dac_settings()
    d.set_dac_setting("filter", 1)
    d.set_dac_setting("gain_mode", 0)
    d.probe_bands(10)
    assert tr.writes and all(p[1] not in (0x05, 0x17) for _, p in tr.writes)


# ------------------------------------------------------------------ service round trip
def test_write_with_backup_verified():
    d, tr, sim, _ = make(bands=[HwBand("PK", 500.0, 4.0, 1.5)])
    res = service.write_with_backup(d, d.info, NEW, 101)
    assert res["verified"] and res["diffs"] == []
    assert len(d.read_eq().bands) == 2


def test_write_with_backup_flags_tampering():
    d, tr, sim, _ = make()
    orig = sim._store

    def bad(p):
        if p[4] == 0:
            p = bytearray(p)
            p[31:33] = (0).to_bytes(2, "little")
        orig(bytes(p))
    sim._store = bad
    res = service.write_with_backup(d, d.info, NEW, 101)
    assert not res["verified"] and any("band 1 gain" in x for x in res["diffs"])


def test_fractional_pregain_rounds_down_to_whole_db_and_verifies():
    """WalkPlay stores pre-gain as whole dB: a +3.7 dB boost needs -3.7 dB, which must become -4 (never -3, which
    would clip) and then read back without a verify mismatch."""
    d, _tr, _sim, _ = make()
    fitted, _warnings = service.fit_for_device([service.dsp.PEQFilter("PK", 1000.0, 3.7, 1.0)], d.info)
    assert fitted.pregain == -4.0
    res = service.write_with_backup(d, d.info, fitted, 101)
    assert res["verified"], res["diffs"]


def test_pregain_reply_is_16_bit_in_256ths_of_a_db():
    """Golden replies from a TTGK TE-C (2026-12-05): factory value, after writing -3, after writing +8."""
    assert parse_pregain(bytes.fromhex("80 03 02 c8 07 00")) == 7.78
    assert parse_pregain(bytes.fromhex("80 03 02 00 fd ff")) == -3.0
    assert parse_pregain(bytes.fromhex("80 03 02 00 08 00")) == 8.0
    assert parse_pregain(bytes.fromhex("80 03 02 00 f9")) == -7.0   # the int8-only form other models send


def test_ttgk_te_c_is_a_scheme_16_device():
    from squigmatch.hwpeq.discovery import UsbCandidate
    c = UsbCandidate(vid=0x3302, pid=0x43E8, product="TE-C", manufacturer="TTGK Technology", serial="1",
                     path="", interface=0, usage_page=0x0C)
    i = walkplay.match(c)
    assert (i.model, i.profile.max_bands, i.types, i.params["scheme"]) == ("TRN Black Pearl v1 (TTGK TE-C)", 10, ("PK", "LSC", "HSC"), 16)


# ------------------------------------------------------------------ TE-C false "didn't answer (band 1)"
def test_first_read_swallowed_after_a_save_is_retried():
    """A TTGK TE-C (3302:43E8, WalkPlay) reported a write that worked as "didn't answer (band 1)": right after the
    flash save the chip ignored the first read-back request. The driver now settles and resends once."""
    drv, tr, sim, sleeps = make()
    swallowed = {"done": False}
    inner = tr.responder

    def swallow_first_band_read(rid, payload):
        if not swallowed["done"] and payload[0] == walkplay.READ and payload[1] == walkplay.CMD_BAND:
            swallowed["done"] = True
            return []
        return inner(rid, payload)
    tr.responder = swallow_first_band_read
    eq = HwEq((HwBand("PK", 1000.0, 3.0, 1.0),), 0.0)
    drv.write_eq(eq, walkplay.CUSTOM_SLOT)
    assert walkplay.WAIT_SETTLE in sleeps
    got = drv.read_eq()
    assert swallowed["done"] and abs(got.bands[0].gain - 3.0) < 0.05


def test_unplugged_walkplay_still_times_out_after_one_retry():
    drv, tr, sim, sleeps = make()
    tr.responder = lambda rid, payload: []
    with pytest.raises(DeviceTimeout, match="band 1"):
        drv.read_eq()


# ------------------------------------------------------------------ phase 2 walkplay hardening
def test_pregain_and_dac_settings_retry_when_first_reply_is_swallowed():
    drv, tr, sim, _ = make()
    swallowed = set()
    inner = tr.responder

    def swallow_once(rid, payload):
        cmd = payload[1]
        if payload[0] == walkplay.READ and cmd in (walkplay.CMD_PREGAIN, walkplay.CMD_FILTER, walkplay.CMD_GAIN_MODE):
            if cmd not in swallowed:
                swallowed.add(cmd)
                return []
        return inner(rid, payload)

    tr.responder = swallow_once
    assert drv._read_pregain() == 0.0
    assert walkplay.CMD_PREGAIN in swallowed
    swallowed.clear()
    eq = drv.read_eq()
    assert eq.pregain == 0.0 and walkplay.CMD_PREGAIN in swallowed
    assert drv.dac_settings() == {"filter": 3, "gain_mode": 0}
    assert {walkplay.CMD_FILTER, walkplay.CMD_GAIN_MODE} <= swallowed


def test_identical_band_0_and_band_1_do_not_truncate_read_or_probe():
    identical = HwBand("PK", 1000.0, 2.0, 1.0)
    third = HwBand("PK", 3000.0, -1.5, 2.0)
    # 1) read_eq with identical band 0 and band 1 followed by distinct band 2 and pads
    d, tr, sim, _ = make()
    eq_in = HwEq((identical, identical, third), -2.0)
    d.write_eq(eq_in, 101)
    got = d.read_eq()
    assert len(got.bands) == 3
    assert [(b.fc, b.gain) for b in got.bands] == [(1000.0, 2.0), (1000.0, 2.0), (3000.0, -1.5)]

    # 2) probe_bands on scheme 13 with junk="copy0" and identical band 0 and band 1
    info = identify(wp_candidate(0x3302, 0x60C3))
    bands8 = [identical, identical] + [walkplay.pad_band(i) for i in range(2, 8)]
    sim8 = SimWalkPlay(real_bands=8, junk="copy0", bands=bands8)
    d8 = WalkPlayDriver(info, FakeTransport(sim8), sleep=lambda s: None)
    assert d8.band_count() == 8


def test_preamp_read_only_checked_before_confirmation_and_backup(config_dir):
    from tests.test_hwpeq_catalogue_v2 import identify_walkplay_with
    info = identify_walkplay_with({"preamp_read_only": True}, preamp=[-12, 0])
    sim = SimWalkPlay(real_bands=10, pregain=-6)
    tr = FakeTransport(sim)
    drv = WalkPlayDriver(info, tr, sleep=lambda s: None)
    filters = [service.dsp.PEQFilter("PK", 1000.0, 3.0, 1.0)]

    # plan_fit refuses when current_eq or driver reports incompatible read-only pre-gain
    with pytest.raises(DeviceUnsupported, match="can't be changed \\(it is -6 dB\\)"):
        service.plan_fit(filters, info, current_eq=HwEq((), -6.0))
    with pytest.raises(DeviceUnsupported, match="can't be changed \\(it is -6 dB\\)"):
        service.plan_fit(filters, info, driver=drv)
    # Within 0.5 dB tolerance succeeds (5.5 dB peak needs -6 dB whole-dB pregain)
    plan_ok = service.plan_fit([service.dsp.PEQFilter("PK", 1000.0, 5.5, 1.0)], info, current_eq=HwEq((), -5.6))
    assert plan_ok.device.pregain == -6.0

    # write_with_backup refuses before creating any backup or sending any write
    tr.writes.clear()
    with pytest.raises(DeviceUnsupported, match="can't be changed \\(it is -6 dB\\)"):
        service.write_with_backup(drv, info, HwEq((HwBand("PK", 1000.0, 3.0, 1.0),), -3.0), 101)
    assert not list((config_dir / "device-backups").rglob("*.json"))
    assert not any(p[0] == walkplay.WRITE for _, p in tr.writes)


def test_hs_via_ls_preamp_rounds_half_away_from_zero_symmetrically():
    from squigmatch.hwpeq import devspec
    from tests.test_hwpeq_catalogue_v2 import identify_walkplay_with
    info = identify_walkplay_with({"fs_hz": 93750, "hs_via_ls_preamp": True}, preamp=[-30, 0])
    eq = HwEq((HwBand("HSC", 8000.0, 2.5, 0.7), HwBand("HSC", 10000.0, -2.5, 0.7)), -4.0)
    dev = devspec.to_device_eq(info, eq)
    assert [b.gain for b in dev.bands] == [-3.0, 3.0]
    assert dev.pregain == -4.0
    fitted, warnings = service.fit_for_device(
        [service.dsp.PEQFilter("HSC", 8000.0, -2.5, 0.7)], info
    )
    assert any("sent as -3 dB" in w for w in warnings)


def test_band_payload_clamps_fc_consistently_with_biquad_ints():
    p_low = band_payload(0, HwBand("PK", 0.0, 2.0, 1.0), fs=96000.0)
    assert int.from_bytes(p_low[27:29], "little") == 1
    assert p_low[7:27] == biquad_ints("PK", 1.0, 2.0, 1.0, fs=96000.0)

    p_high = band_payload(0, HwBand("PK", 60000.0, 2.0, 1.0), fs=96000.0)
    assert int.from_bytes(p_high[27:29], "little") == 47999
    assert p_high[7:27] == biquad_ints("PK", 47999.0, 2.0, 1.0, fs=96000.0)
