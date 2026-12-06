"""Bluetooth GAIA drivers (Retro Nano v1 over BLE, BTR17 v3 over SPP) on FakeTransport, with the bytes seen on real
hardware on 2026-12-05 (docs/plans/fiio-bluetooth-peq.md section 10). No hardware, no Bluetooth stack."""
import json
import struct

import pytest

from squigmatch import dsp, squig
from squigmatch.dsp import PEQFilter
from squigmatch.hwpeq import bluetooth, gaia1, gaia3, service
from squigmatch.hwpeq.driver import driver_for
from squigmatch.hwpeq.model import (DeviceError, DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand,
                                    HwEq)
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.discovery import UsbCandidate
from squigmatch.hwpeq.transport import FakeTransport

ADDR = "40:ED:98:1D:47:BF"
RETRO = bluetooth.identify_bluetooth("RETRO NANO", ADDR)
BTR17 = bluetooth.identify_bluetooth("FIIO BTR17", "40:ED:98:1D:2B:4B")


def hx(text: str) -> bytes:
    return bytes.fromhex(text.replace(" ", ""))


@pytest.fixture(autouse=True)
def config_dir(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    return tmp_path


# ------------------------------------------------------------------ identify
def test_identify_retro_nano():
    i = bluetooth.identify_bluetooth("RETRO NANO", "40-ed-98-1d-47-bf")
    assert i.family == "gaia1" and i.supported and (i.vid, i.pid) == (0, 0)
    assert i.key == "bt:40ed981d47bf" and i.product == "RETRO NANO"
    assert i.params["bt"] == "ble" and i.params["address"] == ADDR
    assert i.params["needs_audio"] is True and i.params["gaia"] == 1
    assert i.profile.max_bands == 10 and i.types == ("PK", "LSC", "HSC")
    assert [(s.id, s.name, s.writable) for s in i.slots] == [(1, "Custom", True)]
    assert i.pregain_range[1] == 0 and i.pregain_range[0] < 0
    assert "EQ resets when the Retro Nano turns off; SquigMatch can re-send it." in i.note


def test_identify_btr17_and_others():
    i = BTR17
    assert i.family == "gaia3" and i.params["bt"] == "spp" and i.params["needs_audio"] is False
    assert i.params["gaia"] == 3 and i.pregain_range == (0.0, 0.0) and i.types == ("PK",)
    assert [b[0] for b in i.params["fixed_bands"]] == [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]
    assert "USB" in i.note
    j = bluetooth.identify_bluetooth("FIIO BTR11", "40:ED:98:19:03:67")
    assert j.family == "unsupported" and not j.supported and "No Bluetooth EQ channel" in j.note
    assert j.key == "bt:40ed98190367"
    assert bluetooth.identify_bluetooth("Bose QC45", "AA:BB:CC:DD:EE:FF") is None
    assert bluetooth.identify_bluetooth("", "AA:BB:CC:DD:EE:FF") is None
    with pytest.raises(ValueError):
        bluetooth.identify_bluetooth("RETRO NANO", "not an address")


def test_info_round_trips_through_key_fields():
    for info in (RETRO, BTR17, bluetooth.identify_bluetooth("FIIO BTR11", "40:ED:98:19:03:67")):
        d = {"key": info.key, "vid": 0, "pid": 0, "product": info.product, "family": info.family}
        again = bluetooth.info_from_key_fields(json.dumps(d))
        assert again.key == info.key and again.family == info.family and again.params == info.params
    assert bluetooth.info_from_key_fields({"key": "2972:0104:x", "product": "FiiO KA15"}) is None
    assert bluetooth.info_from_key_fields("not json") is None


def test_bridge_serialiser_accepts_bluetooth_info():
    bridge = pytest.importorskip("squigmatch_mobile.bridge")
    d = bridge._hw_info_json(RETRO, {})
    assert d["family"] == "gaia1" and d["key"] == "bt:40ed981d47bf" and d["max_bands"] == 10
    assert bluetooth.info_from_key_fields(d).params == RETRO.params


def test_registry_has_the_bluetooth_families():
    assert driver_for(RETRO, FakeTransport()).__class__ is gaia1.GaiaV1Driver
    assert driver_for(BTR17, FakeTransport()).__class__ is gaia3.GaiaV3Driver
    with pytest.raises(DeviceUnsupported):
        driver_for(bluetooth.identify_bluetooth("FIIO BTR11", ADDR), FakeTransport())
    # USB identification never yields a Bluetooth family
    assert identify(UsbCandidate(0, 0, "RETRO NANO", "", "", "p", 0, 0xFF00)).family == "unsupported"


# ------------------------------------------------------------------ gaia1: a simulated Retro Nano
def s16(v):
    return struct.unpack(">h", struct.pack(">H", v & 0xFFFF))[0]


class SimRetro:
    """Answers GAIA v1 like the real thing: replies `00 0A <cmd|8000> status ...`, band 0 echoes id 0x0103, status 6
    when the DSP is off, and (truncate) rounds stored values slightly down."""

    def __init__(self, dsp_on=True, truncate=False, stray=False):
        self.dsp_on, self.truncate, self.stray = dsp_on, truncate, stray
        self.eq_on = 0
        self.params = {}            # (band, field) -> raw u16
        for b, hz in enumerate(gaia1.FACTORY_BANDS, 1):
            self.params[(b, 0)] = 13
            self.params[(b, 1)] = int(hz * 3)
            self.params[(b, 2)] = 0
            self.params[(b, 3)] = 2908
        self.master_raw = 0xF600     # read scale: 1/256 dB
        self.log = []

    def __call__(self, rid, p):
        assert rid == 0 and p[:2] == b"\x00\x0a"
        cmd = (p[2] << 8) | p[3]
        self.log.append((cmd, bytes(p[4:])))
        out = []

        def rep(*data):
            out.append((0, bytes([0, 0x0A, (cmd | 0x8000) >> 8, (cmd | 0x8000) & 0xFF]) + bytes(data)))
        if self.stray:
            out.append((0, hx("00 0a 02 30 01 02")))        # an unrelated notification first
            out.append((0, hx("00 0a 82 9a 00 01 7f 00 00")))  # a reply for another parameter
        if not self.dsp_on:
            rep(6)
        elif cmd == 0x029A:
            pid = p[5]
            band, field = pid >> 4, pid & 15
            assert band <= 10
            if band == 0:
                raw = self.master_raw
                rep(0, 0x01, 0x03, raw >> 8, raw & 0xFF)
            else:
                raw = self.params[(band, field)]
                rep(0, 0x01, pid, raw >> 8, raw & 0xFF)
        elif cmd == 0x021A:
            pid, raw = p[5], (p[6] << 8) | p[7]
            band, field = pid >> 4, pid & 15
            assert band <= 10 and p[8] == 1
            if band == 0:
                v = s16(raw)
                self.master_raw = int(v * 256 / 60 - (0.5 if v < 0 else 0)) & 0xFFFF   # 1/60 dB in, 1/256 dB out
            else:
                if self.truncate and field == 2:
                    raw = int(s16(raw) * 0.99) & 0xFFFF
                elif self.truncate and field == 1:
                    raw = int(raw * 0.995)
                self.params[(band, field)] = raw
            rep(0)
        elif cmd == 0x0220:
            self.eq_on = p[4]
            rep(0)
        elif cmd == 0x02A0:
            rep(0, self.eq_on)
        else:
            rep(1)
        return out


def retro(**kw):
    sim = SimRetro(**kw)
    return gaia1.GaiaV1Driver(RETRO, FakeTransport(sim), sleep=lambda s: None, timeout_ms=1), sim


def test_gaia1_reads_the_real_band_reply():
    sim = SimRetro()
    sim.params[(3, 2)] = 0x00B2     # +2.97 dB, the bytes of `00 0a 82 9a 00 01 32 00 b2`
    drv = gaia1.GaiaV1Driver(RETRO, FakeTransport(sim), timeout_ms=1)
    eq = drv.read_eq()
    assert len(eq.bands) == 10
    b3 = eq.bands[2]
    assert b3.type == "PK" and b3.fc == 125.0 and abs(b3.gain - 178 / 60) < 1e-9 and abs(b3.q - 0.71) < 0.001
    assert eq.pregain == -10.0     # factory 0xF600 read in 1/256 dB


def test_gaia1_read_packets_are_exact_and_stop_at_band_10():
    drv, sim = retro()
    drv.read_eq()
    sent = [w[1] for w in drv.transport.writes]
    assert sent[0] == hx("00 0a 02 9a 01 10")           # band 1 field 0
    assert sent[1] == hx("00 0a 02 9a 01 11")
    assert sent[-1] == hx("00 0a 02 9a 01 01")          # band 0 field 1: the master gain
    ids = [w[5] >> 4 for w in sent]
    assert max(ids) == 10 and sorted(set(ids)) == list(range(0, 11))


def test_gaia1_never_addresses_band_11_or_band_0_other_fields():
    drv, _ = retro()
    for bad in ((11, 0), (12, 1), (0, 0), (0, 2), (0, 3), (-1, 1)):
        with pytest.raises(DeviceProtocolError):
            gaia1.get_param_packet(*bad)
        with pytest.raises(DeviceProtocolError):
            gaia1.set_param_packet(bad[0], bad[1], 0)
    eq = HwEq(tuple(HwBand("PK", 100.0 * (i + 1), 0.0, 1.0) for i in range(11)), 0.0)
    with pytest.raises(DeviceUnsupported):
        drv.write_eq(eq, 1)
    assert drv.transport.writes == []


def test_gaia1_write_packets_are_exact():
    drv, sim = retro()
    eq = HwEq((HwBand("LSC", 105.0, 4.0, 0.70), HwBand("PK", 1000.0, -2.5, 1.5), HwBand("HSC", 8000.0, 1.0, 0.7)),
              -10.0)
    drv.write_eq(eq, 1)
    sent = [w[1] for w in drv.transport.writes if w[1][2:4] != b"\x02\xa0"]
    assert sent[0] == hx("00 0a 02 1a 01 01 fd a8 01")           # master gain -10 dB = -600 / 60
    assert sent[1:5] == [hx("00 0a 02 1a 01 10 00 0a 01"),       # band 1 type LSC = 10
                         hx("00 0a 02 1a 01 11 01 3b 01"),       # 105 Hz x 3 = 315
                         hx("00 0a 02 1a 01 12 00 f0 01"),       # +4 dB x 60 = 240
                         hx("00 0a 02 1a 01 13 0b 33 01")]       # Q 0.70 x 4096 = 2867
    assert sent[5:9] == [hx("00 0a 02 1a 01 20 00 0d 01"), hx("00 0a 02 1a 01 21 0b b8 01"),
                         hx("00 0a 02 1a 01 22 ff 6a 01"), hx("00 0a 02 1a 01 23 18 00 01")]   # PK, 3000, -150, 6144
    assert sent[9:13][0] == hx("00 0a 02 1a 01 30 00 0b 01")     # HSC = 11
    assert sent[-1] == hx("00 0a 02 20 01")                       # then the EQ is switched on
    assert all(w[2:4] in (b"\x02\x1a", b"\x02\x20") for w in sent)
    ids = [w[5] >> 4 for w in sent[:-1]]
    assert max(ids) == 10 and ids.count(10) == 4                  # the unused bands are written flat, never beyond 10
    assert sim.eq_on == 1
    assert drv.read_slot() == 1


def test_gaia1_master_gain_write_1_60_read_1_256():
    drv, sim = retro()
    assert drv.read_master_gain() == -10.0                       # 0xF600 / 256
    drv.write_eq(HwEq((), -6.0), 1)                               # -360 / 60
    assert abs(drv.read_master_gain() + 6.0) < 0.02
    assert sim.master_raw != (-360 & 0xFFFF)                      # the stored value is in 1/256 dB, not 1/60
    drv.write_eq(HwEq((), 0.0), 1)
    assert drv.read_master_gain() == 0.0
    with pytest.raises(DeviceUnsupported):
        drv.write_eq(HwEq((), 3.0), 1)                            # pre-gain only cuts
    with pytest.raises(DeviceUnsupported):
        drv.write_eq(HwEq((), -40.0), 1)


def test_gaia1_band_zero_reply_echoing_0103_is_accepted_only_for_master_gain():
    drv = gaia1.GaiaV1Driver(RETRO, FakeTransport(lambda r, p: [(0, hx("00 0a 82 9a 00 01 03 f6 00"))]),
                             timeout_ms=1)
    assert drv.read_master_gain() == -10.0
    # a band-1 question is not answered by that reply: no reply at all -> timeout
    with pytest.raises(DeviceTimeout):
        drv.read_band(1)


def test_gaia1_status_6_is_the_audio_message():
    drv, _ = retro(dsp_on=False)
    for call in (drv.read_eq, drv.read_slot, lambda: drv.write_eq(HwEq((), 0.0), 1)):
        with pytest.raises(DeviceError) as e:
            call()
        assert str(e.value) == ("The Retro Nano only accepts EQ changes while audio is playing to it. Start playback "
                                "(silence is fine) and try again.")
        assert type(e.value) is DeviceError


def test_gaia1_waits_for_the_dsp_to_wake_before_giving_up():
    """Right after the silent stream starts the DSP still answers 6 for a moment (seen on the real Retro Nano):
    the driver keeps asking for up to DSP_WAKE_S, then answers normally."""
    answers = {"n": 0}

    def wake_after_three(r, p):
        answers["n"] += 1
        status = 6 if answers["n"] <= 3 else 0
        return [(0, bytes([0, 0x0A, p[2] | 0x80, p[3], status]) + (b"" if status == 0 else b""))]
    slept = []
    drv = gaia1.GaiaV1Driver(RETRO, FakeTransport(wake_after_three), sleep=slept.append, timeout_ms=1)
    assert drv.read_slot() == 1
    assert answers["n"] == 4 and len(slept) == 3


def test_gaia1_profile_q_range_matches_the_dsp():
    p = gaia1.make_profile()
    assert (p.q_min, p.q_max) == (0.25, 8.0)    # the Retro Nano refuses Q outside 0.25..8


def test_gaia1_other_statuses():
    def answer(status):
        return lambda r, p: [(0, bytes([0, 0x0A, p[2] | 0x80, p[3], status]))]
    with pytest.raises(DeviceProtocolError):
        gaia1.GaiaV1Driver(RETRO, FakeTransport(answer(5)), timeout_ms=1).set_enabled(True)
    with pytest.raises(DeviceUnsupported):
        gaia1.GaiaV1Driver(RETRO, FakeTransport(answer(1)), timeout_ms=1).set_enabled(True)


def test_gaia1_skips_stray_notifications_and_stale_data():
    drv, sim = retro(stray=True)
    drv.transport.push(0, hx("00 0a 82 9a 00 01 11 00 05"))     # stale reply left over from before
    eq = drv.read_eq()
    assert [b.fc for b in eq.bands] == list(gaia1.FACTORY_BANDS)
    assert eq.bands[0].type == "PK" and eq.bands[0].gain == 0.0


def test_gaia1_timeout_after_one_resend():
    drv = gaia1.GaiaV1Driver(RETRO, FakeTransport(), timeout_ms=1)
    with pytest.raises(DeviceTimeout):
        drv.read_slot()
    assert len(drv.transport.writes) == 2


def test_gaia1_filter_types_and_bypass_on_read():
    drv, sim = retro()
    sim.params[(1, 0)] = 10
    sim.params[(2, 0)] = 11
    sim.params[(3, 0)] = 0
    sim.params[(4, 0)] = 99
    bands = drv.read_eq().bands
    assert [b.type for b in bands[:4]] == ["LSC", "HSC", "PK", "PK"]
    assert [b.enabled for b in bands[:5]] == [True, True, False, False, True]


def test_gaia1_write_and_verify_through_the_service_with_rounding(config_dir):
    drv, sim = retro(truncate=True)
    fitted, warnings = service.fit_for_device([PEQFilter("LSC", 105, 4.0, 0.7), PEQFilter("PK", 150, 3.0, 2.0),
                                               PEQFilter("PK", 3000, -2.0, 1.5)], RETRO)
    assert fitted.pregain <= 0 and len(fitted.bands) == 3
    res = service.write_with_backup(drv, RETRO, fitted, 1)
    assert res["verified"], res["diffs"]            # +3 dB read back as +2.97, 150 Hz as 149.x: accepted
    got = drv.read_eq()
    assert any(b.gain != w.gain for b, w in zip(got.bands, fitted.bands))   # the device really did round
    # a real error still shows
    bad = HwEq(tuple(HwBand(b.type, b.fc, b.gain + 0.5, b.q) for b in got.bands[:3]), got.pregain)
    assert service.compare_eq(bad, got, RETRO)


def test_gaia1_flat_pads_pass_compare():
    drv, sim = retro()
    eq = HwEq((HwBand("PK", 1000.0, 3.0, 1.0),), -3.0)
    drv.write_eq(eq, 1)
    assert service.compare_eq(eq, drv.read_eq(), RETRO) == []


# ------------------------------------------------------------------ gaia3: frames and a simulated BTR17
REAL_CONFIG = hx("ff 03 00 48 00 1d 0b 05 00 09 00 60 0b 5c 0d 00 00")


def test_gaia3_frame_building_and_parsing():
    assert gaia3.frame(gaia3.CMD_GET_CONFIG, bytes([0, 9])) == hx("ff 03 00 02 00 1d 0a 05 00 09")
    assert gaia3.frame(gaia3.CMD_GET_EQ_SET) == hx("ff 03 00 00 00 1d 0a 02")
    assert gaia3.cmd_id(5, 5) == 0x0A05 and gaia3.cmd_id(5, 5, 2) == 0x0B05 and gaia3.cmd_id(5, 5, 3) == 0x0B85
    vendor, cmd, payload = gaia3.parse_frame(hx("ff 03 00 02 00 1d 0b 02 00 3f"))
    assert (vendor, cmd, payload) == (0x1D, 0x0B02, b"\x00\x3f")
    with pytest.raises(DeviceProtocolError):
        gaia3.parse_frame(hx("ff 03 00 05 00 1d 0b 02 00"))
    with pytest.raises(DeviceProtocolError):
        gaia3.parse_frame(hx("01 02 03"))
    assert gaia3.frame_length(REAL_CONFIG[:4]) == 8 + 0x48
    assert gaia3.frame_length(hx("ff 03 01 02")) == 11


def band_bytes(fc_hz, gain_raw=0, q=2908, t=13):
    return struct.pack(">HHBh", int(fc_hz * 3), q, t, gain_raw)


class SimBtr:
    def __init__(self, active=0x3F, gains=None, stray=False):
        self.active = active
        self.gains = list(gains or [0] * 10)
        self.stray = stray
        self.log = []

    def __call__(self, rid, p):
        assert rid == 0 and p[0] == 0xFF and p[1] == 3
        cmd = (p[6] << 8) | p[7]
        data = bytes(p[8:])
        self.log.append((cmd, data))
        out = []
        if self.stray:
            out.append((0, gaia3.frame(0x0C00 | 0x0100, b"\x01")))

        def rep(payload=b"", err=False):
            out.append((0, gaia3.frame(cmd | (0x0180 if err else 0x0100), payload)))
        if cmd == gaia3.CMD_GET_EQ_SET:
            rep(bytes([self.active]))
        elif cmd == gaia3.CMD_SET_EQ_SET:
            self.active = data[0]
            rep(b"\x00")
        elif cmd == gaia3.CMD_GET_BAND_COUNT:
            rep(b"\x0a")
        elif cmd == gaia3.CMD_GET_CONFIG:
            s, e = data
            body = b"".join(band_bytes(f, self.gains[i]) for i, f in enumerate(
                (g[0] for g in gaia3.FIXED_BANDS)) if s <= i <= e)
            rep(bytes([s, e]) + body)
        elif cmd == gaia3.CMD_SET_CONFIG:
            s, e = data[0], data[1]
            for i in range(s, e + 1):
                self.gains[i] = s16(struct.unpack(">H", data[2 + 2 * (i - s):4 + 2 * (i - s)])[0])
            rep(b"\x00")
        else:
            rep(b"\x01", err=True)
        return out


def btr(**kw):
    sim = SimBtr(**kw)
    return gaia3.GaiaV3Driver(BTR17, FakeTransport(sim), sleep=lambda s: None, timeout_ms=1), sim


def test_gaia3_decodes_the_real_band_reply():
    # the start of the real reply (header, start/end, band 1), then the other nine bands of the flat factory list
    rest = b"".join(band_bytes(f) for f, _q in gaia3.FIXED_BANDS[1:])
    full = REAL_CONFIG + rest
    assert len(full) == gaia3.frame_length(full[:4]) == 8 + 0x48
    _vendor, cmd, payload = gaia3.parse_frame(full)
    assert cmd == 0x0B05 and payload[:2] == b"\x00\x09"
    bands = gaia3.decode_bands(payload)
    assert [x.fc for x in bands] == [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]
    assert all(x.type == "PK" and x.gain == 0.0 and abs(x.q - 0.71) < 0.001 for x in bands)
    drv, _ = btr(gains=[240] + [0] * 9)
    eq = drv.read_eq()
    assert [x.fc for x in eq.bands] == [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]
    assert eq.bands[0].gain == 4.0 and eq.pregain == 0.0
    assert drv.transport.writes[-1][1] == hx("ff 03 00 02 00 1d 0a 05 00 09")


def test_gaia3_gains_only_write_bytes_and_select():
    drv, sim = btr(active=0x01)
    gains = [4.0, 2.0, 0.0, -2.5, 0.0, 1.0, 3.0, -2.0, 1.5, -1.0]
    eq = HwEq(tuple(HwBand("PK", fc, g, q) for (fc, q), g in zip(gaia3.FIXED_BANDS, gains)), 0.0)
    drv.write_eq(eq, 0x3F)
    sets = [w[1] for w in drv.transport.writes if w[1][6:8] == b"\x0a\x06"]
    assert sets == [hx("ff 03 00 16 00 1d 0a 06 00 09 00 f0 00 78 00 00 ff 6a 00 00 00 3c 00 b4 ff 88 00 5a ff c4")]
    assert sim.gains == [round(g * 60) for g in gains]
    assert [w[1] for w in drv.transport.writes if w[1][6:8] == b"\x0a\x03"] == [hx("ff 03 00 01 00 1d 0a 03 3f")]
    assert sim.active == 0x3F and drv.read_slot() == 0x3F


def test_gaia3_does_not_select_when_already_user_set():
    drv, sim = btr(active=0x3F)
    eq = HwEq(tuple(HwBand("PK", fc, 1.0, q) for fc, q in gaia3.FIXED_BANDS), 0.0)
    drv.write_eq(eq, 0x3F)
    assert not [w for w in drv.transport.writes if w[1][6:8] == b"\x0a\x03"]


def test_gaia3_refuses_what_it_cannot_store():
    drv, _ = btr()
    ok = tuple(HwBand("PK", fc, 0.0, q) for fc, q in gaia3.FIXED_BANDS)
    for eq in (HwEq((HwBand("PK", 100.0, 1.0, 1.0),), 0.0),                              # another frequency
               HwEq((HwBand("LSC", 32.0, 1.0, 0.71),), 0.0),                              # a shelf
               HwEq(ok[:3] + (HwBand("PK", 250.0, 20.0, 0.71),), 0.0),                    # gain out of range
               HwEq(ok, -3.0),                                                           # pre-gain
               HwEq(ok + (HwBand("PK", 16000.0, 0.0, 0.71),), 0.0)):                      # an eleventh band
        with pytest.raises(DeviceUnsupported):
            drv.write_eq(eq, 0x3F)
    with pytest.raises(DeviceUnsupported):
        drv.write_eq(HwEq(ok, 0.0), 5)
    with pytest.raises(DeviceUnsupported):
        drv.set_enabled(False)
    assert not [w for w in drv.transport.writes if w[1][6:8] == b"\x0a\x06"]


def test_gaia3_error_frame_and_stray_frames():
    drv, sim = btr(stray=True)
    assert drv.read_slot() == 0x3F
    assert drv._request(gaia3.CMD_GET_EQ_SET) == b"\x3f"
    with pytest.raises(DeviceProtocolError):
        drv._request(gaia3.CMD_GET_PRESETS)     # the sim answers unknown commands with an error frame (type 3)
    with pytest.raises(DeviceTimeout):
        gaia3.GaiaV3Driver(BTR17, FakeTransport(), timeout_ms=1).read_slot()


def test_gaia3_preset_playing_reads_as_off():
    drv, _ = btr(active=0x02)
    assert drv.read_slot() == BTR17.disabled_slot


# ------------------------------------------------------------------ fixed-frequency fit
def test_fixed_fit_bass_shelf_gives_positive_low_bands():
    eq, warnings = service.fit_for_device([PEQFilter("LSC", 105, 4.0, 0.7)], BTR17)
    gains = [b.gain for b in eq.bands]
    assert [b.fc for b in eq.bands] == [g[0] for g in gaia3.FIXED_BANDS] and all(b.type == "PK" for b in eq.bands)
    assert all(abs(b.q - 0.71) < 1e-9 for b in eq.bands) and eq.pregain == 0.0
    assert gains[0] > 2.0 and gains[1] > 1.0 and gains[2] > 0.3       # 32, 64, 125 Hz up
    assert all(abs(g) < 1.0 for g in gains[5:])                        # treble stays near flat
    plan = service.plan_fit([PEQFilter("LSC", 105, 4.0, 0.7)], BTR17)
    assert plan.method == "refit" and plan.rms_db < 1.0 and plan.reasons
    assert len(plan.device.bands) == 10


def test_fixed_fit_respects_limits_and_matches_a_graphic_target():
    target = [PEQFilter("PK", f, g, 0.71) for (f, _q), g in zip(gaia3.FIXED_BANDS, (3, -2, 1, 0, -1, 2, -3, 1, 2, -1))]
    eq, _ = service.fit_for_device(target, BTR17)
    curve = dsp.cascade_db([PEQFilter(b.type, b.fc, b.gain, b.q) for b in eq.bands])
    assert float(max(abs(curve - dsp.cascade_db(target))[dsp.band_mask(20, 16000)])) < 0.6
    big, warnings = service.fit_for_device([PEQFilter("PK", 1000, 30.0, 1.0)], BTR17)
    assert max(b.gain for b in big.bands) <= 12.0 and any("no pre-gain" in w for w in warnings)
    flat, w = service.fit_for_device([], BTR17)
    assert all(b.gain == 0.0 for b in flat.bands) and w == []


def test_fixed_fit_written_and_verified_on_the_sim(config_dir):
    drv, sim = btr(active=0x01)
    fitted, _ = service.fit_for_device([PEQFilter("LSC", 105, 4.0, 0.7), PEQFilter("PK", 3000, -2.0, 1.5)], BTR17)
    res = service.write_with_backup(drv, BTR17, fitted, 0x3F)
    assert res["verified"], res["diffs"]
    assert sim.active == 0x3F and sim.gains[0] > 100


# ------------------------------------------------------------------ Windows transport helpers (no Bluetooth stack)
def test_spp_stream_is_cut_into_frames():
    from squigmatch.hwpeq import bt_windows
    f1, f2 = gaia3.frame(0x0B02, b"\x3f"), gaia3.frame(0x0B05, b"\x00\x01" + b"\x07" * 14)
    buf = bytearray(b"\x01\x02" + f1 + f2[:5])          # junk before a frame, and a frame cut in half
    assert bt_windows.split_frames(buf) == [f1]
    buf += f2[5:]
    assert bt_windows.split_frames(buf) == [f2] and not buf
    checked = hx("ff 03 01 02 00 1d 0b 02 aa bb cc")       # flags & 1: one check byte after the payload
    assert bt_windows.split_frames(bytearray(checked + f1)) == [checked, f1]


def test_sdp_service_name_and_bluetooth_candidates():
    from squigmatch.hwpeq import bt_windows
    assert bt_windows.sdp_service_name(hx("25 04 47 41 49 41")) == "GAIA"
    assert bt_windows.sdp_service_name(hx("26 00 04 47 41 49 41")) == "GAIA"
    assert bt_windows.sdp_service_name(b"") == ""
    c = bt_windows.candidate(RETRO)
    assert bt_windows.is_bluetooth(c) and c.path == f"bt:ble:{ADDR}:1" and c.product == "RETRO NANO"
    assert bt_windows.candidate(BTR17).path == "bt:spp:40:ED:98:1D:2B:4B:0"


def test_connection_pool_reuses_and_expires():
    import time
    from squigmatch.hwpeq import bt_windows

    class T:
        closed = False

        def report(self):
            return ""

        def close(self):
            self.closed = True
    made = []
    pool = bt_windows._Pool(idle_s=0.05)

    def make():
        made.append(T())
        return made[-1]
    a = pool.acquire("k", make)
    a.close()
    b = pool.acquire("k", make)            # within the idle time: the same connection
    assert len(made) == 1 and not made[0].closed
    b.close()
    time.sleep(0.3)
    assert made[0].closed                  # idle: disconnected
    pool.acquire("k", make)
    assert len(made) == 2
    pool.close_all()
    assert made[1].closed


def test_a_late_expiry_never_closes_a_connection_handed_out_again():
    # Timer.cancel() can't stop a callback that has already started: _expire must check it is still the armed
    # timer, or it closes the transport acquire() just returned.
    from squigmatch.hwpeq import bt_windows

    class T:
        closed = False

        def close(self):
            self.closed = True
    pool = bt_windows._Pool(idle_s=3600)
    t = T()
    pool.acquire("k", lambda: t).close()          # released: a timer is armed
    stale_timer = pool._items["k"][1]
    pool.acquire("k", lambda: T())                # handed out again: timer cancelled, item[1] cleared
    pool._expire("k", t, stale_timer)             # the old callback runs anyway
    assert not t.closed and pool._items["k"][0] is t
    pool.close_all()
