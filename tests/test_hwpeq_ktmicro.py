"""KT Micro packets, model table and the driver against a simulated device."""
import dataclasses

import pytest

from squigmatch import squig
from squigmatch.hwpeq import ktmicro, service
from squigmatch.hwpeq.driver import driver_for
from squigmatch.hwpeq.ktmicro import (KtMicroDriver, commit_packet, decode_gain_freq, decode_q_type,
                                      encode_gain_freq, encode_q_type, packet)
from squigmatch.hwpeq.model import DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from tests.hwpeq_sim_more import SimKt, kt_candidate


@pytest.fixture(autouse=True)
def config_dir(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    return tmp_path


def hexb(b):
    return bytes(b).hex(" ").upper()


def make(cand=None, model=None, **sim_kw):
    info = identify(cand or kt_candidate())
    m = model or info.params["model"]
    if model:
        info = dataclasses.replace(info, params={"model": m})
    sim = SimKt(m, **sim_kw)
    sleeps = []
    return KtMicroDriver(info, FakeTransport(sim), sleep=sleeps.append), sim, sleeps


# ------------------------------------------------------------------ packets
def test_packet_layouts():
    assert hexb(packet(0x24, 0x52, b"\x03")) == "24 00 00 00 52 00 03 00 00 00"
    assert hexb(packet(0x24, 0x57, b"\x03")) == "24 00 00 00 57 00 03 00 00 00"
    assert hexb(packet(0x24, 0x57, b"\x02")) == "24 00 00 00 57 00 02 00 00 00"
    assert hexb(commit_packet()) == "00 00 00 00 53 00 00 00 00 00"
    assert hexb(packet(0x66, 0x57, bytes([0xFD]))) == "66 00 00 00 57 00 FD 00 00 00"


def test_band_register_encoding():
    assert hexb(encode_gain_freq(-2.5, 1000)) == "E7 FF E8 03"      # -25 s16 LE, 1000 u16 LE
    assert hexb(encode_gain_freq(12.0, 20000)) == "78 00 20 4E"
    assert hexb(encode_q_type(0.71, "PK")) == "C6 02 00 00"         # 710 LE, type 0
    assert encode_q_type(1.0, "LSC")[2] == 3 and encode_q_type(1.0, "HSC")[2] == 4


def test_band_register_decoding():
    assert decode_gain_freq(bytes.fromhex("E7FFE803")) == (-2.5, 1000.0)
    assert decode_q_type(bytes.fromhex("C6020000")) == (0.71, "PK")
    assert decode_q_type(bytes.fromhex("00000400"))[0] == 1.0  # Q of 0 means 1
    with pytest.raises(DeviceProtocolError):
        decode_q_type(bytes.fromhex("C6020900"))


def test_compensate2x_halves_the_frequency():
    assert encode_gain_freq(1.0, 2000, True)[2:] == (1000).to_bytes(2, "little")
    assert decode_gain_freq(encode_gain_freq(1.0, 2000, True), True) == (1.0, 2000.0)


# ------------------------------------------------------------------ identify
def test_identify_products():
    i = identify(kt_candidate(0x0113, "Chu2 DSP"))
    assert (i.family, i.profile.max_bands, i.disabled_slot) == ("ktmicro", 5, 2) and i.profile.verified
    assert i.types == ("PK", "LSC", "HSC")
    assert identify(kt_candidate(0x1112, "Tanchjim Bunny")).model == "Tanchjim Bunny"
    assert identify(kt_candidate(0x1119, "Fission")).model == "Tanchjim Fission"
    assert identify(kt_candidate(0x0111, "Kiwi Ears Allegro Pro")).profile.max_bands == 5


def test_identify_kt02h20_variant_is_the_five_band_jm12_without_pregain():
    for name in ("JCally KT02H20 HIFI Audio", "JCally Something"):
        i = identify(kt_candidate(0x0111, name))
        p = i.profile
        assert i.model == "JCally JM12" and p.max_bands == 5 and i.types == ("PK", "LSC", "HSC")
        assert i.pregain_range == (0.0, 0.0) and not i.params["model"].pregain_reg and i.params["model"].compensate2x
        assert (p.limits("PK"), p.limits("LSC")) == ((-12.0, 12.0, 0.2, 10.0), (-6.0, 6.0, 0.7, 1.0))


def test_other_0111_devices_keep_working_and_allegro_mini_is_five_peaks_halved():
    assert identify(kt_candidate(0x0111, "Kiwi Ears Allegro Pro")).model == "KT Micro 0111 (Allegro / One DSP)"
    i = identify(kt_candidate(0x0111, "ALLEGRO MINI"))
    assert (i.model, i.profile.max_bands, i.types, i.pregain_range) == ("Kiwi Ears Allegro Mini", 5, ("PK",), (0.0, 0.0))
    assert i.params["model"].compensate2x and not i.params["model"].pregain_reg


def test_ad1_is_a_ktmicro_with_the_jm12_protocol_not_walkplay():
    c = dataclasses.replace(kt_candidate(0x20E3, "AD1"), vid=0x3302)
    i = identify(c)
    assert (i.family, i.model, i.profile.max_bands, i.pregain_range) == ("ktmicro", "Kiwi Ears AD1", 5, (0.0, 0.0))
    assert i.profile.limits("HSC") == (-6.0, 6.0, 0.7, 1.0) and i.params["model"].compensate2x
    d, sim, _ = make(c)
    d.write_eq(HwEq((HwBand("PK", 1000.0, 2.0, 1.0),), 0.0), 3)
    assert hexb(sim.log[0]) == "26 00 00 00 57 00 14 00 F4 01"   # report 0x4B, base 0x26, 1000 Hz written as 500
    assert all(p[0] != ktmicro.REG_PREGAIN for p in sim.log)
    assert identify(dataclasses.replace(kt_candidate(0x0113, "x"), vid=0x3302)).family == "unsupported"


def test_chu2_has_five_bands_wider_peak_q_shelf_limits_and_no_halving():
    i = identify(kt_candidate(0x0113, ""))
    m = i.params["model"]
    assert i.profile.max_bands == 5 and not m.compensate2x and not m.pregain_reg and i.pregain_range == (0.0, 0.0)
    assert i.profile.limits("PK") == (-12.0, 12.0, 0.1, 10.0) and i.profile.limits("HSC") == (-6.0, 6.0, 0.7, 1.0)
    assert (i.profile.fc_min, i.profile.fc_max) == (10.0, 20000.0)


def test_unconfirmed_register_table_models_are_listed_but_blocked():
    for pid in (0x1132, 0x3016):
        i = identify(kt_candidate(pid, "Kiwi Ears"))
        assert i.family == "unsupported" and "register table" in i.note


def test_identify_unknown():
    assert identify(kt_candidate(0x9999)).family == "unsupported"
    c = kt_candidate(0x0113)
    assert identify(dataclasses.replace(c, vid=0x1234)).family == "unsupported"


def test_slot_model_and_driver_lookup():
    i = identify(kt_candidate())
    assert [(s.id, s.name, s.writable) for s in i.slots] == [(3, "Custom", True)] and i.disabled_slot == 2
    assert isinstance(driver_for(i, FakeTransport()), KtMicroDriver)


# ------------------------------------------------------------------ driver
NEW = HwEq((HwBand("PK", 200.0, 2.0, 1.0), HwBand("HSC", 6000.0, -3.0, 0.7)), 0.0)


def test_write_packets_in_order():
    d, sim, sleeps = make()
    d.write_eq(NEW, 3)
    w = [hexb(p) for p in sim.log]
    assert w[0] == "26 00 00 00 57 00 14 00 C8 00"   # band 1 gain 2.0 -> 20, 200 Hz
    assert w[1] == "27 00 00 00 57 00 E8 03 00 00"   # Q 1.0, PK
    assert w[2] == "28 00 00 00 57 00 E2 FF 70 17"   # band 2 gain -3.0, 6000 Hz
    assert w[3] == "29 00 00 00 57 00 BC 02 04 00"   # Q 0.7, HSC
    assert len(sim.log) == 5 * 2 + 1 + 1             # 10 band regs, commit, slot
    assert w[10] == hexb(commit_packet()) and sim.commits == 1
    assert w[11] == "24 00 00 00 57 00 03 00 00 00"
    assert ktmicro.WAIT_COMMIT == 1.0 and ktmicro.WAIT_COMMIT in sleeps


def test_no_pregain_written_on_internal_pregain_models():
    d, sim, _ = make()
    d.write_eq(NEW, 3)
    assert all(p[0] != ktmicro.REG_PREGAIN for p in sim.log)


def test_kt02h20_jm12_never_writes_the_pregain_register_and_refuses_a_pregain():
    d, sim, _ = make(kt_candidate(0x0111, "JCally KT02H20"))
    d.write_eq(HwEq((HwBand("PK", 1000.0, 1.0, 1.0),), 0.0), 3)
    assert all(p[0] != ktmicro.REG_PREGAIN for p in sim.log)
    assert len(sim.log) == 5 * 2 + 1 + 1
    assert hexb(sim.log[0]) == "26 00 00 00 57 00 0A 00 F4 01"   # 1000 Hz is stored as 500
    assert d.read_eq().bands[0].fc == 1000.0 and d.read_eq().pregain == 0.0
    with pytest.raises(DeviceUnsupported):
        d.write_eq(HwEq((HwBand("PK", 1000.0, 1.0, 1.0),), -4.0), 3)
    with pytest.raises(DeviceUnsupported):   # shelves stop at 6 dB and Q 1.0
        d.write_eq(HwEq((HwBand("LSC", 100.0, 7.0, 0.7),), 0.0), 3)
    with pytest.raises(DeviceUnsupported):
        d.write_eq(HwEq((HwBand("HSC", 8000.0, 3.0, 1.5),), 0.0), 3)


def test_read_roundtrip_drops_pads():
    d, sim, _ = make()
    d.write_eq(NEW, 3)
    eq = d.read_eq()
    assert [(b.type, b.fc, b.gain, b.q) for b in eq.bands] == [("PK", 200.0, 2.0, 1.0), ("HSC", 6000.0, -3.0, 0.7)]
    # read requests: reg, op 0x52
    reads = [p for p in sim.log if p[4] == 0x52]
    assert reads and hexb(reads[0]) == "26 00 00 00 52 00 00 00 00 00"


def test_read_slot_and_enable():
    d, sim, _ = make(slot=0x02)
    assert d.read_slot() == 2
    d.set_enabled(True)
    assert d.read_slot() == 3
    d.set_enabled(False)
    assert d.read_slot() == 2
    d.select_slot(3)
    assert d.read_slot() == 3
    with pytest.raises(DeviceUnsupported):
        d.select_slot(7)


def test_acks_to_writes_are_ignored():
    d, sim, _ = make(ack_writes=True)
    d.write_eq(NEW, 3)
    assert len(d.read_eq().bands) == 2


def test_timeout_when_no_reply():
    info = identify(kt_candidate())
    d = KtMicroDriver(info, FakeTransport(lambda r, p: []), sleep=lambda s: None)
    with pytest.raises(DeviceTimeout):
        d.read_slot()


def test_check_refuses_bad_input():
    d, *_ = make(kt_candidate(0x0111, "Kiwi Ears Allegro Mini"))
    with pytest.raises(DeviceUnsupported):
        d.write_eq(NEW, 3)  # HSC on a peak-only model
    with pytest.raises(DeviceUnsupported):
        d.write_eq(HwEq(()), 9)
    with pytest.raises(DeviceUnsupported):
        d.write_eq(HwEq((HwBand("PK", 500, 13, 1),)), 3)
    with pytest.raises(DeviceUnsupported):
        d.write_eq(HwEq((), -13.0), 3)
    with pytest.raises(DeviceUnsupported):
        d.write_eq(HwEq(tuple(HwBand("PK", 500, 0, 1) for _ in range(11))), 3)


def test_explicit_register_table_and_2x_model():
    base = identify(kt_candidate(0x0113)).params["model"]
    m = dataclasses.replace(base, bands=3, regs=((0x35, 0x36), (0x39, 0x3A), (0x3B, 0x3C)), compensate2x=True)
    d, sim, _ = make(model=m)
    d.write_eq(NEW, 3)
    assert [p[0] for p in sim.log[:6]] == [0x35, 0x36, 0x39, 0x3A, 0x3B, 0x3C]
    assert sim.log[0][8:10] == (100).to_bytes(2, "little")  # 200 Hz stored as 100
    assert [b.fc for b in d.read_eq().bands] == [200.0, 6000.0]


# ------------------------------------------------------------------ service round trip
def test_write_with_backup_verified_even_without_acks():
    d, sim, _ = make(slot=0x02, bands=[HwBand("PK", 500.0, 4.0, 1.5)])
    res = service.write_with_backup(d, d.info, NEW, 3)
    assert res["verified"] and res["diffs"] == []
    assert d.read_slot() == 3


def test_write_with_backup_flags_dropped_write():
    d, sim, _ = make()
    orig = sim.__call__

    class Deaf(SimKt):
        def __call__(self, rid, p):
            if p[4] == 0x57 and p[0] == 0x26:  # the device ignores band 1's gain/freq register
                return []
            return super().__call__(rid, p)
    deaf = Deaf(sim.m)
    d.transport = FakeTransport(deaf)
    res = service.write_with_backup(d, d.info, NEW, 3)
    assert not res["verified"] and any("band 1" in x for x in res["diffs"])


# ------------------------------------------------------------------ a read right after a save
class _BusyAfterSave(SimKt):
    """Like the TTGK TE-C: right after a commit/slot select the chip swallows the next read (band 1's), then answers."""

    def __init__(self, *a, swallow=1, **kw):
        super().__init__(*a, **kw)
        self.swallow = swallow

    def __call__(self, rid, p):
        if p[4] == 0x53:
            self.busy = True
        if p[4] == 0x52 and p[0] == self.m.band_regs(0)[0] and getattr(self, "busy", False) and self.swallow > 0:
            self.swallow -= 1
            self.log.append(bytes(p))
            return []
        return super().__call__(rid, p)


def test_first_read_swallowed_after_a_save_is_retried():
    info = identify(kt_candidate())
    sim = _BusyAfterSave(info.params["model"])
    sleeps = []
    d = KtMicroDriver(info, FakeTransport(sim), sleep=sleeps.append)
    diffs, got = service._write_and_verify(d, info, NEW, 3)
    assert diffs == [] and len(got.bands) == 2
    assert sim.swallow == 0
    assert ktmicro.WAIT_SETTLE in sleeps


def test_unplugged_device_still_times_out_after_retry():
    info = identify(kt_candidate())
    t = FakeTransport(lambda r, p: [])
    d = KtMicroDriver(info, t, sleep=lambda s: None)
    with pytest.raises(DeviceTimeout, match="band 1"):
        d.read_eq()
    assert len(t.writes) == 1 + ktmicro.READ_RETRIES


# ------------------------------------------------------------------ phase 2 ktmicro hardening
def test_pad_band_strips_cleanly_under_fractional_freq_scale_and_peak_q_scale():
    from squigmatch.hwpeq import devspec
    base_info = identify(kt_candidate(0x0113, "Chu2 DSP"))
    info = dataclasses.replace(
        base_info,
        params={**base_info.params, "quirks": {"freq_scale": 0.9775, "peak_q_scale": 0.7075}},
    )
    sim = SimKt(info.params["model"])
    d = KtMicroDriver(info, FakeTransport(sim), sleep=lambda s: None)
    eq = HwEq((HwBand("PK", 500.0, 2.5, 1.5),), 0.0)
    d.write_eq(eq, 3)
    got = d.read_eq()
    assert len(got.bands) == 1
    assert got.bands[0].gain == 2.5


def test_freq_scale_and_compensate2x_do_not_double_scale():
    base = identify(kt_candidate(0x0111, "JCally KT02H20"))
    assert base.params["model"].compensate2x is True
    # Even if a Model has compensate2x=True AND a schema-2 freq_scale quirk, only freq_scale applies.
    info = dataclasses.replace(base, params={**base.params, "quirks": {"freq_scale": 0.5}})
    sim = SimKt(dataclasses.replace(base.params["model"], compensate2x=False))
    tr = FakeTransport(sim)
    d = KtMicroDriver(info, tr, sleep=lambda s: None)
    d.write_eq(HwEq((HwBand("PK", 1000.0, 2.0, 1.0),), 0.0), 3)
    gf_write = next(p for p in sim.log if p[4] == ktmicro.OP_WRITE and p[0] == 0x26)
    assert int.from_bytes(gf_write[8:10], "little") == 500
    got = d.read_eq()
    assert len(got.bands) == 1 and got.bands[0].fc == 1000.0

    # Schema-2 entry refusing both compensate2x and freq_scale
    from squigmatch.hwpeq import devspec
    spec = devspec.parse_spec({
        "family": "ktmicro", "vid": 0x31B2, "pid": 0x0111, "name": "Bad KT",
        "bands": 5, "quirks": {"freq_scale": 0.5},
    })
    with pytest.raises(ValueError, match="compensate2x"):
        ktmicro.from_spec(spec, {"compensate2x": True})
