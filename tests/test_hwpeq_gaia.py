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

ADDR = "40:ED:98:00:00:01"
RETRO = gaia1.make_info(bluetooth.key_for(ADDR), "RETRO NANO", ADDR)
BTR17 = gaia3.make_info(bluetooth.key_for("40:ED:98:00:00:02"), "FIIO BTR17", "40:ED:98:00:00:02")


def hx(text: str) -> bytes:
    return bytes.fromhex(text.replace(" ", ""))


@pytest.fixture(autouse=True)
def config_dir(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    return tmp_path


# ------------------------------------------------------------------ identify
def test_identify_retro_nano():
    i = bluetooth.identify_bluetooth("RETRO NANO", "40-ed-98-00-00-01")
    assert i.family == "fiio_bt" and i.supported and (i.vid, i.pid) == (0, 0)
    assert i.key == "bt:40ed98000001" and i.product == "RETRO NANO"
    assert i.params["bt"] == "ble" and i.params["address"] == ADDR
    assert i.params["fiio_feature"] == 0x66 and i.params["gaia"] == 1
    assert i.profile.max_bands == 10 and "PK" in i.types and "LSC" in i.types
    assert [(s.id, s.name, s.writable) for s in i.slots] == [(160, "USER1", True), (161, "USER2", True), (162, "USER3", True)]


def test_identify_btr17_and_others():
    i = bluetooth.identify_bluetooth("FIIO BTR17", "40:ED:98:00:00:02")
    assert i.family == "fiio_bt" and i.params["bt"] == "spp" and i.params["needs_audio"] is False
    assert i.params["gaia"] == 3 and i.params["fiio_feature"] == 0x66 and len(i.slots) == 10
    assert [s.id for s in i.slots] == list(range(160, 170))
    j = bluetooth.identify_bluetooth("FIIO BTR11", "40:ED:98:00:00:03")
    assert j.family == "unsupported" and not j.supported and "No Bluetooth EQ channel" in j.note
    assert j.key == "bt:40ed98000003"
    assert bluetooth.identify_bluetooth("Bose QC45", "AA:BB:CC:DD:EE:FF") is None
    assert bluetooth.identify_bluetooth("", "AA:BB:CC:DD:EE:FF") is None
    with pytest.raises(ValueError):
        bluetooth.identify_bluetooth("RETRO NANO", "not an address")


def test_info_round_trips_through_key_fields():
    for info in (bluetooth.identify_bluetooth("RETRO NANO", ADDR),
                 bluetooth.identify_bluetooth("FIIO BTR17", "40:ED:98:00:00:02"),
                 bluetooth.identify_bluetooth("FIIO BTR11", "40:ED:98:00:00:03")):
        d = {"key": info.key, "vid": 0, "pid": 0, "product": info.product, "family": info.family}
        again = bluetooth.info_from_key_fields(json.dumps(d))
        assert again.key == info.key and again.family == info.family and again.params == info.params
    assert bluetooth.info_from_key_fields({"key": "2972:0104:x", "product": "FiiO KA15"}) is None
    assert bluetooth.info_from_key_fields("not json") is None


def test_bridge_serialiser_accepts_bluetooth_info():
    bridge = pytest.importorskip("squigmatch_mobile.bridge")
    retro_bt = bluetooth.identify_bluetooth("RETRO NANO", ADDR)
    d = bridge._hw_info_json(retro_bt, {})
    assert d["family"] == "fiio_bt" and d["key"] == "bt:40ed98000001" and d["max_bands"] == 10
    assert bluetooth.info_from_key_fields(d).params == retro_bt.params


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
        self.slot = 160
        self.fiio_pg = {0: 0, 1: 0, 2: 0}
        self.fiio_bands = {
            s: [(0, int(hz), 71, 0) for hz in gaia1.FACTORY_BANDS]
            for s in (0, 1, 2)
        }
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
        # FiiO GAIA v1 custom prefix `00 0A 04 <cmd16>` (Retro Nano f66_2 BLE protocol)
        if len(p) >= 5 and p[2] == 0x04:
            fcmd = (p[3] << 8) | p[4]
            pl = bytes(p[5:])
            self.log.append((fcmd, pl))

            def frep(body: bytes = b"", status: int = 0):
                return [(0, bytes([0x00, 0x0A, 0x84, p[3], status, p[4]]) + body)]

            if fcmd == 0x0301:
                return frep(bytes([self.eq_on]))
            if fcmd == 0x1301 and pl:
                self.eq_on = pl[0]
                return frep()
            if fcmd == 0x0304:
                return frep(bytes([self.slot]))
            if fcmd == 0x1304 and pl:
                # Real Retro Nano refuses SET_SLOT with status 0x05 while EQ is off
                if not self.eq_on:
                    return frep(status=0x05)
                self.slot = pl[0]
                return frep()
            if fcmd == 0x0308 and pl:
                sidx = pl[0]
                return frep(struct.pack(">Bh", sidx, self.fiio_pg.get(sidx, 0)))
            if fcmd == 0x1308 and len(pl) >= 3:
                sidx, pg = struct.unpack_from(">Bh", pl, 0)
                self.fiio_pg[sidx] = pg
                return frep()
            if fcmd == 0x0302 and len(pl) >= 2:
                sidx, bidx = pl[0], pl[1]
                g, fc, qv, t = self.fiio_bands.get(sidx, self.fiio_bands[0])[bidx]
                return frep(struct.pack(">BBhHHB", sidx, bidx, g, fc, qv, t))
            if fcmd == 0x1302 and len(pl) >= 9:
                sidx, bidx, g, fc, qv, t = struct.unpack_from(">BBhHHB", pl, 0)
                self.fiio_bands.setdefault(sidx, [(0, 1000, 71, 0)] * 10)[bidx] = (g, fc, qv, t)
                self.params[(bidx + 1, 1)] = fc * 3
                self.params[(bidx + 1, 2)] = int(round((g / 10.0) * 60))
                return frep()
            return frep()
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
    assert len(eq.bands) == 3       # bands 4..10 match FACTORY_BANDS at 0.0 dB and are stripped as pads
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
    message = ("The Retro Nano only accepts EQ changes while audio is playing to it. Start playback "
               "(silence is fine) and try again.")
    for call in (drv.read_eq, drv.read_slot):
        with pytest.raises(DeviceError) as e:
            call()
        assert str(e.value) == message
        assert type(e.value) is DeviceError
    with pytest.raises(DeviceUnsupported) as e:     # refused at the first set: a plain refusal
        drv.write_eq(HwEq((), 0.0), 1)
    assert str(e.value) == message + " Nothing was written."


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
        gaia1.GaiaV1Driver(RETRO, FakeTransport(answer(1)), timeout_ms=1).read_slot()
    with pytest.raises(DeviceProtocolError):     # a refused set is never "nothing was sent"
        gaia1.GaiaV1Driver(RETRO, FakeTransport(answer(1)), timeout_ms=1).set_enabled(True)


def test_gaia1_skips_stray_notifications_and_stale_data():
    drv, sim = retro(stray=True)
    drv.transport.push(0, hx("00 0a 82 9a 00 01 11 00 05"))     # stale reply left over from before
    eq = drv.read_eq()
    assert eq.bands == () and eq.pregain == -10.0
    assert len(sim.log) == 10 * 4 + 1                           # all 10 bands + master gain were read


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
    sim.params[(5, 2)] = 60         # +1.0 dB so band 5 isn't stripped as an unused factory pad
    bands = drv.read_eq().bands
    assert [b.type for b in bands[:4]] == ["LSC", "HSC", "PK", "PK"]
    assert [b.enabled for b in bands[:5]] == [True, True, False, False, True]


def test_gaia1_write_band_uses_type_bypass_and_read_strips_trailing_pads_only():
    drv, sim = retro()
    eq = HwEq((HwBand("PK", 32.0, 0.0, 0.71), HwBand("PK", 125.0, 0.0, 0.71, enabled=False)), -2.0)
    drv.write_eq(eq, 1)
    assert sim.params[(2, 0)] == gaia1.TYPE_BYPASS
    assert sim.params[(2, 2)] == 0
    got = drv.read_eq()
    assert len(got.bands) == 2
    assert got.bands[1].enabled is False and got.bands[1].fc == 125.0

    # A trailing band at FACTORY_BANDS frequency with custom Q is NOT stripped as a pad
    drv2, sim2 = retro()
    drv2.write_eq(HwEq((HwBand("PK", 32.0, 0.0, 2.0),), 0.0), 1)
    got2 = drv2.read_eq()
    assert len(got2.bands) == 1 and abs(got2.bands[0].q - 2.0) < 0.01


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


def test_gaia3_preset_playing_reads_as_off_and_separates_factory_presets():
    assert BTR17.params["can_disable"] is False
    drv_off, _ = btr(active=0x00)
    assert drv_off.read_slot() == BTR17.disabled_slot == 0
    for preset in (1, 2, 3, 8, 9):
        drv, _ = btr(active=preset)
        assert drv.read_slot() == preset and drv.read_slot() != BTR17.disabled_slot


def test_gaia3_verifies_check_byte_and_vendor_id():
    raw = gaia3.frame(gaia3.CMD_GET_EQ_SET | 0x0100, b"\x3f")
    with_flag = bytearray(raw)
    with_flag[2] = 0x01
    good = bytes(with_flag) + bytes([gaia3.frame_check(with_flag)])
    assert gaia3.parse_frame(good) == (gaia3.VENDOR, gaia3.CMD_GET_EQ_SET | 0x0100, b"\x3f")
    bad = good[:-1] + bytes([good[-1] ^ 0xFF])
    with pytest.raises(DeviceProtocolError, match="check byte"):
        gaia3.parse_frame(bad)

    # Non-0x001D vendor frame (e.g. standard 0x000A) is ignored by _request
    other_vendor = gaia3.frame(gaia3.CMD_GET_EQ_SET | 0x0100, b"\x00", vendor=0x000A)
    real_reply = gaia3.frame(gaia3.CMD_GET_EQ_SET | 0x0100, b"\x3f", vendor=0x001D)
    drv = gaia3.GaiaV3Driver(
        BTR17,
        FakeTransport(lambda rid, p: [(0, other_vendor), (0, real_reply)]),
        sleep=lambda s: None,
        timeout_ms=1,
    )
    assert drv.read_slot() == 0x3F


def test_gaia3_protects_usb_written_parametric_eq_from_gains_only_overwrite():
    class SimParametricBtr(SimBtr):
        def __init__(self, custom_bands):
            super().__init__(active=0x3F)
            self.custom_bands = custom_bands

        def __call__(self, rid, p):
            cmd = (p[6] << 8) | p[7]
            if cmd == gaia3.CMD_GET_CONFIG:
                s, e = p[8], p[9]
                body = b"".join(
                    struct.pack(">HHBh", int(b.fc * 3), round(b.q * 4096), gaia3.TYPE_PEAKING if b.type == "PK" else 10,
                                round(b.gain * 60))
                    for i, b in enumerate(self.custom_bands) if s <= i <= e
                )
                return [(0, gaia3.frame(cmd | 0x0100, bytes([s, e]) + body))]
            return super().__call__(rid, p)

    fixed_eq = HwEq(tuple(HwBand("PK", fc, 1.0, q) for fc, q in gaia3.FIXED_BANDS), 0.0)
    custom_cases = [
        # custom frequency (e.g. 2500 Hz instead of 2000 Hz)
        [HwBand("PK", 2500.0 if i == 6 else fc, 0.0, q) for i, (fc, q) in enumerate(gaia3.FIXED_BANDS)],
        # custom Q (e.g. Q=3.5 instead of 0.71)
        [HwBand("PK", fc, 0.0, 3.5 if i == 4 else q) for i, (fc, q) in enumerate(gaia3.FIXED_BANDS)],
        # shelf filter type
        [HwBand("LSC" if i == 0 else "PK", fc, 0.0, q) for i, (fc, q) in enumerate(gaia3.FIXED_BANDS)],
    ]
    for custom in custom_cases:
        sim = SimParametricBtr(custom)
        tr = FakeTransport(sim)
        drv = gaia3.GaiaV3Driver(BTR17, tr, sleep=lambda s: None, timeout_ms=1)
        with pytest.raises(DeviceError, match="parametric EQ"):
            drv.write_eq(fixed_eq, 0x3F)
        assert not any(w[1][6:8] == b"\x0a\x06" for w in tr.writes)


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
    assert bt_windows.candidate(BTR17).path == "bt:spp:40:ED:98:00:00:02:0"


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


def test_split_frames_validates_gaia3_version_byte():
    from squigmatch.hwpeq import bt_windows
    f1 = gaia3.frame(0x0B02, b"\x3f")
    # Stray 0xFF with non-0x03 version byte (even with huge length 0x99) must not stall syncing
    buf = bytearray(b"\xff\x01\x00\x99" + f1)
    assert bt_windows.split_frames(buf) == [f1] and not buf
    # A lone trailing 0xFF is preserved until the 0x03 byte arrives in the next chunk
    buf = bytearray(b"\x01\xff")
    assert bt_windows.split_frames(buf) == []
    assert buf == bytearray(b"\xff")
    buf += f1[1:]
    assert bt_windows.split_frames(buf) == [f1] and not buf


def test_silent_stream_token_matching_prefers_headphones_and_stereo_over_hands_free(monkeypatch):
    import sys
    import types
    from squigmatch.hwpeq import bt_windows, discovery

    hostapis = {0: {"name": "MME"}, 1: {"name": "Windows WASAPI"}}
    devices = [
        {"name": "Headphones (RETRO NANO Stereo)", "max_output_channels": 2, "hostapi": 0, "default_samplerate": 48000},
        {"name": "Headset (RETRO NANO Hands-Free)", "max_output_channels": 1, "hostapi": 1, "default_samplerate": 16000},
        {"name": "Speakers (RETRO NANO)", "max_output_channels": 2, "hostapi": 1, "default_samplerate": 48000},
        {"name": "Headphones (RETRO NANO)", "max_output_channels": 2, "hostapi": 1, "default_samplerate": 48000},
    ]
    assert bt_windows._pick_wasapi_output(devices, lambda i: hostapis[i]["name"], "RETRO NANO") == 3
    assert bt_windows._pick_wasapi_output(devices, lambda i: hostapis[i]["name"], "FiiO Retro Nano") == 3
    # If only Hands-Free is available over WASAPI, it still falls back to it rather than MME
    hf_only = devices[:2]
    assert bt_windows._pick_wasapi_output(hf_only, lambda i: hostapis[i]["name"], "RETRO NANO") == 1
    assert bt_windows._pick_wasapi_output(devices, lambda i: hostapis[i]["name"], "NONEXISTENT") is None

    # Verify SilentStream acquires SD_LOCK when refreshing PortAudio via _terminate/_initialize
    calls = []

    class FakeStream:
        def __init__(self, **kw):
            calls.append(("stream", kw["device"]))

        def start(self):
            pass

        def write(self, _z):
            pass

        def stop(self):
            pass

        def close(self):
            pass

    refreshed = {"done": False}

    def query_devices(idx=None):
        assert discovery.SD_LOCK.locked()
        if idx is not None:
            return devices[idx]
        return [] if not refreshed["done"] else devices

    def terminate():
        assert discovery.SD_LOCK.locked()
        calls.append("terminate")

    def initialize():
        assert discovery.SD_LOCK.locked()
        refreshed["done"] = True
        calls.append("initialize")

    fake_sd = types.SimpleNamespace(
        query_devices=query_devices,
        query_hostapis=lambda i: hostapis[i],
        _terminate=terminate,
        _initialize=initialize,
        OutputStream=FakeStream,
    )
    monkeypatch.setitem(sys.modules, "sounddevice", fake_sd)
    s = bt_windows.SilentStream("RETRO NANO")
    try:
        assert s.running and s.error == ""
        assert calls == ["terminate", "initialize", ("stream", 3)]
    finally:
        s.close()


def test_ble_transport_connect_defaults_stop_silence_order_and_disconnect(monkeypatch):
    import sys
    import types
    from squigmatch.hwpeq import bt_windows

    assert bt_windows.CONNECT_TIMEOUT_S == 10.0 and bt_windows.CONNECT_TRIES == 2

    events = []

    class FakeClient:
        def __init__(self, addr, timeout=0, disconnected_callback=None, winrt=None):
            self.addr = addr
            self.cb = disconnected_callback
            events.append(("init", addr, timeout))

        async def connect(self):
            events.append("connect")
            if state["fail"]:
                raise OSError("offline")

        async def start_notify(self, _uuid, _handler):
            events.append("notify")

        async def disconnect(self):
            events.append("disconnect")
            if self.cb is not None:
                self.cb(self)

    class FakeSilence:
        def __init__(self, name):
            events.append(("silence", name))
            self.error = "no WASAPI endpoint"

        def close(self):
            events.append("silence_close")

    monkeypatch.setitem(sys.modules, "bleak", types.SimpleNamespace(BleakClient=FakeClient))
    monkeypatch.setattr(bt_windows, "SilentStream", FakeSilence)
    monkeypatch.setattr(bt_windows, "SETTLE_S", 0.0)
    monkeypatch.setattr(bt_windows, "CONNECT_WAIT_S", 0.0)

    # Failed connect must NOT start SilentStream, and stop() halts retries
    state = {"fail": True}
    checks = {"n": 0}

    def stop_after_one():
        checks["n"] += 1
        return checks["n"] >= 2

    with pytest.raises(DeviceError, match="cancelled"):
        bt_windows.BleGaiaTransport(ADDR, "RETRO NANO", needs_audio=True, tries=2, stop=stop_after_one)
    assert not any(e[0] == "silence" for e in events if isinstance(e, tuple))

    # Successful connect starts SilentStream AFTER connect/notify and stores silence_error
    events.clear()
    state["fail"] = False
    tr = bt_windows.BleGaiaTransport(ADDR, "RETRO NANO", needs_audio=True, tries=2)
    assert events.index("notify") < events.index(("silence", "RETRO NANO"))
    assert tr.silence_error == "no WASAPI endpoint"

    # Remote disconnect marks closed=True, and close() still cleans up loop & silence once
    tr._client.cb(tr._client)
    assert tr.closed is True
    tr.close()
    assert "silence_close" in events
    assert not tr._loop._thread.is_alive()

    # GaiaV1Driver surfaces transport.silence_error on status 6 (and keeps exact DSP_OFF_TEXT when empty)
    sim = SimRetro(dsp_on=False)
    fake_tr = FakeTransport(sim)
    fake_tr.silence_error = "Windows has no audio output called 'RETRO NANO'."
    drv = gaia1.GaiaV1Driver(RETRO, fake_tr, sleep=lambda s: None, timeout_ms=1)
    with pytest.raises(DeviceError) as exc:
        drv.read_slot()
    assert "Windows has no audio output called 'RETRO NANO'." in str(exc.value)
    assert gaia1.DSP_OFF_TEXT in str(exc.value)


def test_lease_read_discards_on_device_timeout_and_pool_serializes_acquire():
    import threading
    import time
    from squigmatch.hwpeq import bt_windows

    class BrokenRead:
        closed = False

        def read(self, _timeout_ms):
            raise DeviceTimeout("timed out")

        def close(self):
            self.closed = True

    pool = bt_windows._Pool(idle_s=3600)
    t = BrokenRead()
    lease = pool.acquire("k", lambda: t)
    with pytest.raises(DeviceTimeout):
        lease.read(100)
    assert t.closed and "k" not in pool._items

    # Concurrent acquire() on the same key must create only one transport
    made = []
    barrier = threading.Barrier(2)

    class SlowT:
        closed = False

        def close(self):
            self.closed = True

    def slow_make():
        time.sleep(0.05)
        obj = SlowT()
        made.append(obj)
        return obj

    leases = []

    def worker():
        barrier.wait()
        leases.append(pool.acquire("same", slow_make))

    threads = [threading.Thread(target=worker), threading.Thread(target=worker)]
    for th in threads:
        th.start()
    for th in threads:
        th.join()
    assert len(made) == 1 and leases[0]._t is leases[1]._t
    pool.close_all()


def test_spp_read_loop_eof_sets_closed_and_shutdown_awaits_task():
    import asyncio
    from squigmatch.hwpeq import bt_windows

    tr = bt_windows.SppGaiaTransport.__new__(bt_windows.SppGaiaTransport)
    tr._q = bt_windows.Queue()
    tr.closed = False
    tr._closed_once = False
    closed_objs = []

    class FakeReader:
        async def load_async(self, _n):
            return 0  # EOF immediately

        def close(self):
            closed_objs.append("reader")

    class FakeObj:
        def __init__(self, label):
            self.label = label

        def close(self):
            closed_objs.append(self.label)

    tr._reader = FakeReader()
    tr._writer = FakeObj("writer")
    tr._sock = FakeObj("sock")

    async def run():
        tr._reader_task = asyncio.ensure_future(tr._read_loop())
        await tr._reader_task
        assert tr.closed is True
        # Now test _shutdown with a pending task that waits on an Event
        blocker = asyncio.Event()

        async def pending():
            await blocker.wait()

        tr._reader = FakeReader()
        tr._writer = FakeObj("writer")
        tr._sock = FakeObj("sock")
        tr._reader_task = asyncio.ensure_future(pending())
        await asyncio.sleep(0)
        await tr._shutdown()
        assert tr._reader_task is None
        assert set(closed_objs) == {"reader", "writer", "sock"}

    asyncio.run(run())


def test_bluetooth_discovery_connected_le_paired_and_retro_hint(monkeypatch):
    from squigmatch.hwpeq import bt_windows

    # Retro Nano over Classic SPP (fiio_bt) works even without separate LE pairing
    no_le = bluetooth.identify_bluetooth("RETRO NANO", ADDR, connected=True, le_paired=False, bt_name="RETRO NANO")
    assert no_le.supported and no_le.family == "fiio_bt"
    assert no_le.params["connected"] is True and no_le.params["le_paired"] is False
    assert no_le.params["bt_name"] == "RETRO NANO"

    # Retro Nano offline (connected=False)
    offline = bluetooth.identify_bluetooth("RETRO NANO", ADDR, connected=False, le_paired=True, bt_name="RETRO NANO")
    assert offline.supported and offline.family == "fiio_bt"
    assert offline.params["connected"] is False and offline.params["le_paired"] is True
    assert offline.params["bt_name"] == "RETRO NANO"

    # list_bluetooth passes classic_connected / le_paired / le_connected through to info.params
    bt_windows._cache = None
    monkeypatch.setattr(
        bt_windows,
        "_paired_states",
        lambda: [
            {
                "name": "RETRO NANO",
                "address": ADDR,
                "classic_paired": True,
                "classic_connected": True,
                "le_paired": True,
                "le_connected": False,
            },
            {
                "name": "FIIO BTR17",
                "address": "40:ED:98:00:00:02",
                "classic_paired": True,
                "classic_connected": False,
                "le_paired": True,
                "le_connected": False,
            },
        ],
    )
    listed = bt_windows.list_bluetooth(force=True)
    by_key = {info.key: (cand, info) for cand, info in listed}
    rc, rinfo = by_key["bt:40ed98000001"]
    assert rc.product == "RETRO NANO"
    assert rinfo.params["connected"] is True and rinfo.params["le_paired"] is True
    assert rinfo.params["bt_name"] == "RETRO NANO"
    _bc, binfo = by_key["bt:40ed98000002"]
    assert binfo.params["connected"] is False and binfo.params["le_paired"] is True
    bt_windows._cache = None


def test_gaia1_bypassed_shelf_verifies_cleanly(config_dir):
    drv, _sim = retro()
    eq = HwEq((HwBand("LSC", 105.0, 4.0, 0.71, enabled=False),
               HwBand("HSC", 8000.0, -3.0, 0.71, enabled=False)), -1.0)
    res = service.write_with_backup(drv, RETRO, eq, 1)
    assert res["verified"], res["diffs"]


def test_pool_close_all_and_discard_serialize_with_acquire():
    import threading
    import time
    from squigmatch.hwpeq import bt_windows

    class SlowT:
        def __init__(self, close_gate=None):
            self.closed = False
            self.close_gate = close_gate

        def close(self):
            if self.close_gate is not None:
                self.close_gate.wait(2.0)
            self.closed = True

    # 1. close_all() while acquire() is in make() closes the new transport and rejects acquire()
    pool = bt_windows._Pool(idle_s=3600)
    entered = threading.Event()
    proceed = threading.Event()
    made = []

    def slow_make():
        entered.set()
        proceed.wait(2.0)
        obj = SlowT()
        made.append(obj)
        return obj

    err = []

    def acq():
        try:
            pool.acquire("k", slow_make)
        except DeviceError as exc:
            err.append(exc)

    th = threading.Thread(target=acq)
    th.start()
    assert entered.wait(2.0)
    close_th = threading.Thread(target=pool.close_all)
    close_th.start()
    time.sleep(0.03)
    proceed.set()
    th.join(2.0)
    close_th.join(2.0)
    assert len(made) == 1 and made[0].closed
    assert err and "Shutting down" in str(err[0])
    with pytest.raises(DeviceError, match="Shutting down"):
        pool.acquire("k", lambda: SlowT())

    # 2. discard() holds _lock_for(key) while closing, so a reconnect cannot start before old close finishes
    pool2 = bt_windows._Pool(idle_s=3600)
    close_gate = threading.Event()
    closing_started = threading.Event()

    class BlockingCloseT:
        closed = False

        def close(self):
            closing_started.set()
            close_gate.wait(2.0)
            self.closed = True

    old_t = BlockingCloseT()
    pool2.acquire("k", lambda: old_t)
    events = []
    t_disc = threading.Thread(target=lambda: (pool2.discard("k", old_t), events.append("discard_done")))
    t_disc.start()
    assert closing_started.wait(2.0)

    def make_new():
        events.append("new_make")
        return SlowT()

    t_acq = threading.Thread(target=lambda: pool2.acquire("k", make_new))
    t_acq.start()
    time.sleep(0.05)
    assert events == []
    close_gate.set()
    t_disc.join(2.0)
    t_acq.join(2.0)
    assert events == ["discard_done", "new_make"]
    pool2.close_all()


def test_silent_stream_close_is_idempotent_and_thread_safe(monkeypatch):
    import sys
    import threading
    import types
    from squigmatch.hwpeq import bt_windows, discovery

    hostapis = {0: {"name": "Windows WASAPI"}}
    devices = [{"name": "Headphones (RETRO NANO)", "max_output_channels": 2, "hostapi": 0, "default_samplerate": 48000}]
    counts = {"stop": 0, "close": 0}

    class FakeStream:
        def __init__(self, **_kw):
            pass

        def start(self):
            pass

        def write(self, _z):
            pass

        def stop(self):
            assert discovery.SD_LOCK.locked()
            counts["stop"] += 1

        def close(self):
            assert discovery.SD_LOCK.locked()
            counts["close"] += 1

    fake_sd = types.SimpleNamespace(
        query_devices=lambda idx=None: devices[idx] if idx is not None else devices,
        query_hostapis=lambda i: hostapis[i],
        OutputStream=FakeStream,
    )
    monkeypatch.setitem(sys.modules, "sounddevice", fake_sd)
    s = bt_windows.SilentStream("RETRO NANO")
    assert s.running
    barrier = threading.Barrier(3)
    threads = [threading.Thread(target=lambda: (barrier.wait(), s.close())) for _ in range(3)]
    for th in threads:
        th.start()
    for th in threads:
        th.join(2.0)
    assert counts == {"stop": 1, "close": 1}


def test_spp_stop_cancellation_and_bt_fast_disconnect_wakeup(monkeypatch):
    import sys
    import threading
    import time
    import types
    from squigmatch.hwpeq import bt_windows

    # 1. SppGaiaTransport respects stop() during _connect retries
    monkeypatch.setitem(sys.modules, "winrt", types.ModuleType("winrt"))
    monkeypatch.setitem(sys.modules, "winrt.windows", types.ModuleType("winrt.windows"))
    monkeypatch.setitem(sys.modules, "winrt.windows.devices", types.ModuleType("winrt.windows.devices"))
    monkeypatch.setitem(sys.modules, "winrt.windows.devices.bluetooth", types.ModuleType("winrt.windows.devices.bluetooth"))

    opens = []
    checks = {"n": 0}

    def stop_immediately():
        checks["n"] += 1
        return checks["n"] >= 2

    async def fake_open(_self):
        opens.append(1)
        raise OSError("fail")

    monkeypatch.setattr(bt_windows.SppGaiaTransport, "_open", fake_open)
    with pytest.raises(DeviceError, match="cancelled"):
        bt_windows.SppGaiaTransport("AA:BB:CC:DD:EE:FF", "FIIO BTR17", tries=3, stop=stop_immediately)
    assert len(opens) == 1

    # 2. Both BleGaiaTransport and SppGaiaTransport wake read() immediately when closed/disconnected
    for cls in (bt_windows.BleGaiaTransport, bt_windows.SppGaiaTransport):
        tr = cls.__new__(cls)
        bt_windows.PacketLog.__init__(tr)
        tr._q = bt_windows.Queue()
        tr.closed = False
        tr._closed_once = True

        def trigger_disconnect(target=tr):
            time.sleep(0.03)
            target.closed = True
            target._q.put(None)

        th = threading.Thread(target=trigger_disconnect)
        th.start()
        t0 = time.monotonic()
        with pytest.raises(DeviceError, match="disconnected"):
            tr.read(5000)
        assert time.monotonic() - t0 < 0.5
        th.join(2.0)
